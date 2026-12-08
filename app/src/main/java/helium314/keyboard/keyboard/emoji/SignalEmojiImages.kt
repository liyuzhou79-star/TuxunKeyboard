// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.Executors

/**
 * Optional emoji artwork in the style used by Signal (Apple-style), drawn instead of the system emoji font in the
 * keyboard. The images are not part of the app: [SignalEmojiDownloader] fetches them from Signal's update server
 * into the app's private files when the user asks for it in the emoji settings. Without them, emoji are drawn as text.
 */
object SignalEmojiImages {
    private const val TAG = "SignalEmojiImages"
    private const val DIR = "signal_emoji"
    const val NAMES_FILE = "names.txt"
    /** The artwork fills its square, while font glyphs leave some room: draw slightly larger than the text size. */
    private const val SIZE_FACTOR = 1.12f
    /** Signal's images are 256 px, half of that is plenty for keys and keeps memory low. */
    private const val SAMPLE_SIZE = 2

    @Volatile private var names: Set<String>? = null
    /** 128 px images take 64 KiB each; a few category pages should fit, so switching back does not decode again. */
    private val bitmaps = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).coerceIn(12L shl 20, 48L shl 20).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val missing = HashSet<String>()
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val rect = RectF()
    private val decodeOptions = BitmapFactory.Options().apply { inSampleSize = SAMPLE_SIZE }

    fun dir(context: Context, partial: Boolean = false) = File(context.filesDir, if (partial) "$DIR.part" else DIR)

    private fun names(context: Context): Set<String> = names ?: synchronized(this) {
        names ?: runCatching {
            File(dir(context), NAMES_FILE).bufferedReader().useLines { lines ->
                lines.filter { it.isNotBlank() && !it.startsWith("#") }.toHashSet()
            }
        }.getOrElse { emptySet() }.also { names = it; if (it.isNotEmpty()) Log.i(TAG, "using ${it.size} Signal emoji images") }
    }

    /** Reads the list of images on a background thread. */
    @JvmStatic
    fun preload(context: Context) {
        if (names != null) return
        val appContext = context.applicationContext
        Thread({ names(appContext) }, "signal-emoji-names").apply { isDaemon = true }.start()
    }

    /** Whether Signal emoji images have been downloaded. */
    @JvmStatic
    fun isAvailable(context: Context) = names(context).isNotEmpty()

    /** Number of images and their size on disk. */
    fun stats(context: Context): Pair<Int, Long> {
        val files = dir(context).listFiles()?.filter { it.name.endsWith(".webp") }.orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /** Replaces the current images with the completely downloaded set in [downloaded]. */
    fun install(context: Context, downloaded: File) {
        val current = dir(context)
        current.deleteRecursively()
        if (!downloaded.renameTo(current)) throw java.io.IOException("cannot move $downloaded to $current")
        onChanged()
    }

    /** Back to the system emoji. */
    fun remove(context: Context) {
        dir(context).deleteRecursively()
        onChanged()
    }

    private fun onChanged() = Handler(Looper.getMainLooper()).post {
        names = null
        missing.clear()
        pending.clear()
        bitmaps.evictAll()
        KeyboardSwitcher.getInstance().setThemeNeedsReload() // redraw all keys with the new emoji
    }

    /** File name for [emoji]: hex code points without variation selectors, joined by '-'. */
    @JvmStatic
    fun nameOf(emoji: CharSequence): String = buildString {
        var i = 0
        while (i < emoji.length) {
            val cp = Character.codePointAt(emoji, i)
            if (cp != 0xFE0F && cp != 0xFE0E) {
                if (isNotEmpty()) append('-')
                append(Integer.toHexString(cp))
            }
            i += Character.charCount(cp)
        }
    }

    /** Images being decoded, and the views to redraw once they are ready. Main thread only. */
    private val pending = HashMap<String, MutableSet<View>>()
    /** Decoding on the main thread made scrolling stutter whenever a page of emoji appeared for the first time. */
    private val decoder by lazy { Executors.newFixedThreadPool(2) { r -> Thread(r, "signal-emoji-decode").apply { isDaemon = true } } }
    private val main by lazy { Handler(Looper.getMainLooper()) }

    /** Whether there is an image for [emoji] (decoded or not). Main thread only. */
    private fun nameIfAvailable(context: Context, emoji: CharSequence): String? {
        val all = names(context)
        if (all.isEmpty()) return null
        val name = nameOf(emoji)
        return if (name !in all || name in missing) null else name
    }

    /** Starts decoding the image of [emoji] in the background if it is not in memory; [view] is redrawn when done. */
    private fun request(context: Context, name: String, view: View?) {
        val waiting = pending[name]
        if (waiting != null) { view?.let { waiting.add(it) }; return }
        pending[name] = HashSet<View>().apply { view?.let { add(it) } }
        val file = File(dir(context), "$name.webp")
        decoder.execute {
            val bmp = runCatching { BitmapFactory.decodeFile(file.path, decodeOptions) }.getOrNull()
            bmp?.prepareToDraw() // start the GPU upload early
            main.post {
                if (bmp == null) missing.add(name) else bitmaps.put(name, bmp)
                pending.remove(name)?.forEach { it.invalidate() }
            }
        }
    }

    /** Decodes the images of [emojis] in the background, e.g. for a page that is about to be shown. Main thread only. */
    @JvmStatic
    fun prefetch(context: Context, emojis: Iterable<CharSequence>) {
        for (emoji in emojis) {
            val name = nameIfAvailable(context, emoji) ?: continue
            if (bitmaps.get(name) == null) request(context, name, null)
        }
    }

    /**
     * Draws [emoji] centered at ([centerX], [centerY]) at about the size it would have as text of [textSize],
     * with the alpha of [paint]. Returns false if there is no image, so the caller draws text instead.
     * An image that is still being decoded is left blank for a moment, and [view] is redrawn when it is ready.
     */
    @JvmStatic
    fun draw(view: View, canvas: Canvas, emoji: CharSequence, centerX: Float, centerY: Float, textSize: Float, paint: Paint): Boolean {
        val context = view.context
        val name = nameIfAvailable(context, emoji) ?: return false
        val bmp = bitmaps.get(name)
        if (bmp == null) { request(context, name, view); return true }
        val half = textSize * SIZE_FACTOR / 2
        rect.set(centerX - half, centerY - half, centerX + half, centerY + half)
        bitmapPaint.alpha = paint.alpha
        canvas.drawBitmap(bmp, null, rect, bitmapPaint)
        return true
    }
}
