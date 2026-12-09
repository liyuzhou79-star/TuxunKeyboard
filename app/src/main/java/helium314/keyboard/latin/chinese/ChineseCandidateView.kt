// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Paint
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import kotlin.math.ceil

/**
 * Sogou/Gboard-style candidate bar for Chinese input: every candidate in a horizontally scrolling row,
 * and an expand button that shows all of them as a grid over the keyboard.
 */
@SuppressLint("ViewConstructor")
class ChineseCandidateView(context: Context, private val onPick: (Int) -> Unit) : LinearLayout(context) {
    private var words: List<String> = emptyList()
    // 鯨魚鍵盤 v1.0.20-4: 中文候選字 18dp -> 24dp（專用 dimen；共用的 config_suggestion_text_size
    // 保持 18dp，拉丁候選條不動）。條高 40dp 不變，24sp 單行字高約 29dp 不截斷。
    private val textSize = resources.getDimension(R.dimen.config_chinese_candidate_text_size)
    private val cellPadding = (12 * resources.displayMetrics.density).toInt()
    private val paint = Paint().apply { textSize = this@ChineseCandidateView.textSize }

    private val row = RecyclerView(context).apply {
        layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        adapter = WordAdapter(grid = false)
        overScrollMode = OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        itemAnimator = null
    }

    /** Small "typed → corrected" note at the start of the row, shown only when a correction produced the candidates. */
    private val hintTextSize = textSize * 0.7f
    private val hintView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, hintTextSize)
        gravity = Gravity.CENTER
        maxLines = 1
        visibility = GONE
        setPadding(cellPadding / 2, 0, cellPadding / 2, 0)
    }

    private val expandButton = ImageView(context).apply {
        setImageResource(R.drawable.ic_arrow_left_rounded)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = context.getString(R.string.chinese_more_candidates)
        setOnClickListener { setExpanded(!expanded) }
    }

    /** The grid covering the keyboard; added to the keyboard frame while expanded. */
    private val grid = RecyclerView(context).apply {
        val spans = GRID_SPANS
        layoutManager = GridLayoutManager(context, spans).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int): Int {
                    val cell = (this@apply.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) / spans.toFloat()
                    val needed = paint.measureText(words.getOrElse(position) { "" }) + 2 * cellPadding
                    return ceil(needed / cell).toInt().coerceIn(MIN_GRID_SPAN, spans)
                }
            }
        }
        adapter = WordAdapter(grid = true)
        itemAnimator = null
        clipToPadding = false
        isClickable = true // don't let touches fall through to the keyboard
    }

    /** Frame the grid is shown in, typically the keyboard wrapper. */
    var gridParent: ViewGroup? = null

    var expanded = false
        private set

    init {
        orientation = HORIZONTAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        addView(hintView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        addView(row, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        addView(expandButton, LayoutParams((40 * resources.displayMetrics.density).toInt(), LayoutParams.MATCH_PARENT))
        expandButton.rotation = 270f
        applyColors()
    }

    private fun applyColors() {
        val colors = Settings.getValues().mColors
        colors.setColor(expandButton, ColorType.TOOL_BAR_EXPAND_KEY)
        colors.setBackground(grid, ColorType.MAIN_BACKGROUND)
    }

    @SuppressLint("NotifyDataSetChanged")
    fun setCandidates(candidates: List<String>) {
        words = candidates
        row.adapter?.notifyDataSetChanged()
        row.scrollToPosition(0)
        grid.adapter?.notifyDataSetChanged()
        grid.scrollToPosition(0)
        expandButton.visibility = if (candidates.size > 1) VISIBLE else GONE
        if (candidates.isEmpty()) setExpanded(false)
    }

    /** Shows the "typed → corrected" note, or hides it when [hint] is null. */
    fun setCorrectionHint(hint: String?) {
        hintView.text = hint
        hintView.visibility = if (hint.isNullOrEmpty()) GONE else VISIBLE
        if (!hint.isNullOrEmpty())
            hintView.setTextColor(Settings.getValues().mColors.get(ColorType.SUGGESTED_WORD))
    }

    fun setExpanded(expand: Boolean) {
        val parent = gridParent
        if (expand && parent == null) return
        expanded = expand
        expandButton.rotation = if (expand) 90f else 270f // the left arrow, turned up or down
        if (expand) {
            applyColors()
            // the navigation bar (gesture handle, IME switcher) is drawn over the bottom of the keyboard
            val navBar = ViewCompat.getRootWindowInsets(parent!!)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
            grid.setPadding(0, 0, 0, navBar)
            (grid.parent as? ViewGroup)?.removeView(grid)
            parent!!.addView(grid, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            (grid.parent as? ViewGroup)?.removeView(grid)
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        setExpanded(false)
    }

    private inner class WordAdapter(private val grid: Boolean) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = words.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val tv = TextView(parent.context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_PX, textSize)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(cellPadding, 0, cellPadding, 0)
                isClickable = true
                setBackgroundResource(R.drawable.btn_suggestion_lxx_base)
                val height = if (grid) (resources.displayMetrics.density * GRID_ROW_DP).toInt() else ViewGroup.LayoutParams.MATCH_PARENT
                layoutParams = RecyclerView.LayoutParams(
                    if (grid) ViewGroup.LayoutParams.MATCH_PARENT else ViewGroup.LayoutParams.WRAP_CONTENT, height)
            }
            return object : RecyclerView.ViewHolder(tv) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val tv = holder.itemView as TextView
            val colors = Settings.getValues().mColors
            tv.text = words[position]
            tv.setTextColor(colors.get(if (position == 0) ColorType.SUGGESTION_AUTO_CORRECT else ColorType.SUGGESTED_WORD))
            tv.typeface = if (position == 0) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            tv.setOnClickListener {
                val index = holder.bindingAdapterPosition
                if (index == RecyclerView.NO_POSITION) return@setOnClickListener
                setExpanded(false)
                onPick(index)
            }
        }
    }

    companion object {
        private const val GRID_SPANS = 12
        private const val MIN_GRID_SPAN = 2
        private const val GRID_ROW_DP = 48
    }
}
