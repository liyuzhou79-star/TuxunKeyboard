// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.latin

import android.content.Context
import android.os.Build
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.dpToPx

// 鯨魚鍵盤 v1.0.8 (DESIGN.md v1.0.8-13): the Gboard-style features panel, opened
// from the leftmost key of the suggestion strip. Only features that really exist
// in this keyboard are shown — no dead entries for stickers or GIFs, which we
// do not have. Colors come from the theme (Settings colors / ColorType), no
// hard-coded color values or corner radii.
class FeaturesPanelView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : LinearLayout(context, attrs, defStyle) {

    enum class Feature {
        THEME, EMOJI, ONE_HANDED, TEXT_EDITING, CLIPBOARD
    }

    interface Listener {
        fun onFeatureSelected(feature: Feature)
        fun onCloseRequested()
    }

    var listener: Listener? = null

    private val features = listOf(
        Feature.THEME,
        Feature.EMOJI,
        Feature.ONE_HANDED,
        Feature.TEXT_EDITING,
        Feature.CLIPBOARD
    )

    init {
        orientation = VERTICAL
        val colors = Settings.getValues().mColors
        colors.setBackground(this, ColorType.STRIP_BACKGROUND)

        // top row: close button, same height as the suggestion strip
        val stripHeight = resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height)
        val closeButton = ImageButton(context, null, R.attr.suggestionWordStyle).apply {
            scaleType = ImageView.ScaleType.CENTER
            layoutParams = LayoutParams(stripHeight, stripHeight)
            setImageDrawable(context.getDrawable(R.drawable.ic_close))
            contentDescription = context.getString(R.string.features_panel_close)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                tooltipText = contentDescription
            }
            setOnClickListener { listener?.onCloseRequested() }
        }
        colors.setColor(closeButton, ColorType.TOOL_BAR_EXPAND_KEY)
        colors.setBackground(closeButton, ColorType.STRIP_BACKGROUND)
        addView(closeButton)

        // 2-column grid of cards, in Gboard's panel order (minus stickers / GIF).
        // The last item spans both columns so the grid does not end half-empty.
        val grid = GridLayout(context).apply {
            columnCount = 2
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        }
        val gap = 8.dpToPx(resources)
        features.forEachIndexed { index, feature ->
            val row = index / 2
            val col = index % 2
            val item = makeItem(feature)
            val params = GridLayout.LayoutParams(
                GridLayout.spec(row, 1, 1f),
                GridLayout.spec(col, if (index == features.lastIndex) 2 else 1, 1f)
            ).apply {
                width = 0
                height = LayoutParams.WRAP_CONTENT
                setMargins(gap, gap, gap, gap)
            }
            item.layoutParams = params
            grid.addView(item)
        }
        addView(grid)
    }

    private fun makeItem(feature: Feature): View {
        val colors = Settings.getValues().mColors
        val labelRes = when (feature) {
            Feature.THEME -> R.string.features_panel_theme
            Feature.EMOJI -> R.string.emoji
            Feature.ONE_HANDED -> R.string.one_handed
            Feature.TEXT_EDITING -> R.string.features_panel_text_editing
            Feature.CLIPBOARD -> R.string.clipboard
        }
        val label = context.getString(labelRes)
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = 56.dpToPx(resources)
            val selectable = TypedValue()
            context.theme.resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)
            setBackgroundResource(selectable.resourceId)
            val padH = 16.dpToPx(resources)
            val padV = 12.dpToPx(resources)
            setPadding(padH, padV, padH, padV)
            isClickable = true
            isFocusable = true
            contentDescription = label
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                tooltipText = label
            }
            setOnClickListener { listener?.onFeatureSelected(feature) }
        }
        val iconDrawable = when (feature) {
            Feature.THEME -> context.getDrawable(R.drawable.ic_settings_appearance)
            Feature.EMOJI -> KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.EMOJI.name, context)
            Feature.ONE_HANDED -> KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.ONE_HANDED.name, context)
            Feature.TEXT_EDITING -> KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.DPAD.name, context)
            Feature.CLIPBOARD -> KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.CLIPBOARD.name, context)
        }
        val icon = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(iconDrawable)
        }
        colors.setColor(icon, ColorType.TOOL_BAR_EXPAND_KEY)
        row.addView(icon)
        val labelView = TextView(context, null, R.attr.suggestionWordStyle).apply {
            text = label
            setTextColor(colors.get(ColorType.KEY_TEXT))
        }
        val labelParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = 12.dpToPx(resources)
            marginEnd = 8.dpToPx(resources)
        }
        row.addView(labelView, labelParams)
        val arrow = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER
            setImageDrawable(context.getDrawable(R.drawable.ic_arrow_right))
        }
        colors.setColor(arrow, ColorType.TOOL_BAR_EXPAND_KEY)
        row.addView(arrow)
        return row
    }
}
