// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji.kitchen

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.view.inputmethod.EditorInfoCompat
import androidx.core.view.inputmethod.InputContentInfoCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.latin.R
import java.io.File
import java.util.concurrent.Executors

/**
 * Gboard-style Emoji Kitchen stickers: a horizontally scrolling row of combinations for the emoji just typed,
 * with its combination with the emoji typed before it first. Tap inserts a sticker, long-press shares it.
 * Shown above the emoji grid and in the suggestion strip.
 */
@SuppressLint("ViewConstructor")
class KitchenStickerRow(context: Context) : RecyclerView(context) {
    private val index by lazy { EmojiKitchenStore.index(context) }
    private var combos: List<KitchenCombo> = emptyList()
    private var base = -1
    private var previous = -1
    // fork: the source emoji exactly as they are in the text, deleted when their sticker is used
    private var baseText = ""
    private var previousText = ""
    private var editorInfo: EditorInfo? = null
    private var listener: KeyboardActionListener = KeyboardActionListener.EMPTY_LISTENER
    private val stickerAdapter = StickerAdapter()

    /** Called after a sticker was inserted or copied, e.g. to hide the row. */
    var onStickerUsed: (() -> Unit)? = null

    init {
        layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        adapter = stickerAdapter
        setHasFixedSize(true)
        overScrollMode = OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
    }

    fun setup(editorInfo: EditorInfo?, listener: KeyboardActionListener) {
        this.editorInfo = editorInfo
        this.listener = listener
    }

    /**
     * Shows stickers for the kitchen emoji at the end of [textBeforeCursor], preferring [recentEmojis] as partners.
     * Returns whether there is anything to show (the caller decides about visibility).
     */
    fun showFor(textBeforeCursor: CharSequence?, recentEmojis: List<String> = emptyList()): Boolean {
        val (last, previous) = index.lastGraphemes(textBeforeCursor)
        return showFor(last ?: "", previous, recentEmojis)
    }

    /** Shows stickers for [emoji], or only its mashup with [previousEmoji] if that is a kitchen emoji. */
    fun showFor(emoji: String, previousEmoji: String?, recentEmojis: List<String> = emptyList()): Boolean {
        val emojiIndex = index.indexOf(emoji)
        val previousIndex = if (emojiIndex < 0) -1 else previousEmoji?.let { index.indexOf(it) } ?: -1
        baseText = emoji
        previousText = if (previousIndex < 0) "" else previousEmoji!!
        this.previous = previousIndex
        return showFor(emojiIndex, previousIndex, recentEmojis)
    }

    private fun showFor(emoji: Int, previous: Int, recentEmojis: List<String>): Boolean {
        if (emoji < 0) { clearStickers(); return false }
        val preferred = recentEmojis.asSequence().map { index.indexOf(it) }.filter { it >= 0 }.distinct().take(MAX_PREFERRED).toList()
        val newCombos = index.suggestions(emoji, previous, preferred)
        if (emoji != base || newCombos != combos) {
            base = emoji
            combos = newCombos
            @SuppressLint("NotifyDataSetChanged")
            stickerAdapter.notifyDataSetChanged()
            scrollToPosition(0)
            EmojiKitchenStore.prefetchEmoji(context, emoji)
        }
        return combos.isNotEmpty()
    }

    fun clearStickers() {
        if (combos.isEmpty()) return
        base = -1
        combos = emptyList()
        @SuppressLint("NotifyDataSetChanged")
        stickerAdapter.notifyDataSetChanged()
    }

    val hasStickers get() = combos.isNotEmpty()

    // ---- inserting ----

    private fun insert(combo: KitchenCombo) {
        EmojiKitchenStore.fetch(context, combo) { file ->
            if (file == null) {
                Toast.makeText(context, R.string.emoji_kitchen_download_failed, Toast.LENGTH_SHORT).show()
                return@fetch
            }
            val uri = EmojiKitchenStore.contentUri(context, file)
            val description = ClipDescription(index.emojiText(combo.left) + index.emojiText(combo.right), arrayOf("image/png"))
            val mimeTypes = editorInfo?.let { EditorInfoCompat.getContentMimeTypes(it) } ?: emptyArray()
            // fork: the sticker replaces the emoji it was made from: both if it combines the last two, else the last one
            val usesBoth = previous >= 0 && setOf(combo.left, combo.right) == setOf(base, previous)
            if (!(usesBoth && listener.onDeleteTextBeforeCursor(previousText + baseText)) && (combo.left == base || combo.right == base))
                listener.onDeleteTextBeforeCursor(baseText)
            if (mimeTypes.any { ClipDescription.compareMimeTypes("image/png", it) }) {
                listener.onContent(InputContentInfoCompat(uri, description, null))
            } else {
                // the app does not accept images from keyboards: offer it via clipboard (paste) instead
                val clipboard = ContextCompat.getSystemService(context, ClipboardManager::class.java) ?: return@fetch
                clipboard.setPrimaryClip(ClipData(description, ClipData.Item(uri)))
                Toast.makeText(context, R.string.emoji_kitchen_copied, Toast.LENGTH_SHORT).show()
            }
            onStickerUsed?.invoke()
        }
    }

    private fun share(combo: KitchenCombo) {
        EmojiKitchenStore.fetch(context, combo) { file ->
            if (file == null) return@fetch
            val uri = EmojiKitchenStore.contentUri(context, file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "image/png"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri(null, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }
    }

    private inner class StickerAdapter : Adapter<ViewHolder>() {
        override fun getItemCount() = combos.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val iv = SquareImageView(parent.context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                val pad = (3 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
                layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
                isClickable = true
                isLongClickable = true
            }
            return object : ViewHolder(iv) {}
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val combo = combos[position]
            val iv = holder.itemView as ImageView
            iv.contentDescription = index.emojiText(combo.left) + index.emojiText(combo.right)
            iv.tag = combo
            iv.setOnClickListener { insert(combo) }
            iv.setOnLongClickListener { share(combo); true }
            val path = EmojiKitchenStore.file(context, combo).path
            val cached = thumbnails.get(path)
            if (cached != null) { iv.setImageBitmap(cached); return }
            iv.setImageDrawable(null)
            val size = height.coerceAtLeast(64)
            EmojiKitchenStore.fetch(context, combo) { file ->
                if (file != null) loadThumbnail(file, size) { bmp -> if (iv.tag == combo) iv.setImageBitmap(bmp) }
            }
        }
    }

    /** Cell as wide as the row is high. */
    private class SquareImageView(context: Context) : ImageView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            setMeasuredDimension(measuredHeight, measuredHeight)
        }
    }

    companion object {
        private const val MAX_PREFERRED = 30
        private val thumbnails = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
            override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        }
        private val decoder = Executors.newSingleThreadExecutor { r -> Thread(r, "emoji-kitchen-decode").apply { isDaemon = true } }
        private val main = Handler(Looper.getMainLooper())

        private fun loadThumbnail(file: File, size: Int, onLoaded: (Bitmap) -> Unit) {
            decoder.execute {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= size) sample *= 2
                val bmp = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return@execute
                thumbnails.put(file.path, bmp)
                main.post { onLoaded(bmp) }
            }
        }
    }
}
