// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints

/**
 * Narrow-width guard for M3E button groups (v1.0.25-6).
 *
 * Root cause (verified against the material3 1.5.0 source and three real
 * crash reports, all `maxWidth(95) must be >= than minWidth(900)` at
 * `ButtonGroupMeasurePolicy.measure`, ButtonGroup.kt:712): the policy
 * measures the overflow indicator with
 * `constraints.copy(maxWidth = remainingSpace + overflowWidth)`. A group
 * with `fillMaxWidth()` arrives with minWidth == maxWidth == the available
 * width; when its items do not all fit, the leftover space after fitting
 * whole items is smaller than that minWidth, and `Constraints.copy` throws.
 * On the user's phone the Appearance style group (4 capsules, ~1072 px
 * intrinsic in ~900 px) crashed deterministically on every composition.
 *
 * [NarrowSafeRow] removes both ingredients: the horizontal scroll measures
 * the group with minWidth = 0 and maxWidth = Infinity, so the policy always
 * takes the "everything fits" branch and never runs the overflowing copy.
 * Items that do not fit stay reachable by scrolling instead of being hidden
 * behind the (here empty) overflow indicator. The official M3E group is
 * used unchanged — same component, same look at normal widths.
 *
 * [coerceMinWidth] is belt-and-braces on top: it measures the group with
 * minWidth forced to 0. The incoming constraints are always valid already
 * (minWidth <= maxWidth), so clamping minWidth to maxWidth would be a
 * no-op — the danger is the policy's *internal* copy, which only stays
 * valid when the incoming minWidth is 0. Forcing 0 is the only coerce
 * that helps, and 0 <= maxWidth always holds, so the group can never see
 * minWidth > maxWidth even if it is ever used outside a [NarrowSafeRow].
 */
@Composable
fun NarrowSafeRow(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
    ) {
        content()
    }
}

/** Pure form of the clamp, so a plain JVM unit test can pin it. */
internal fun coerceMinWidthToMaxWidth(constraints: Constraints): Constraints =
    constraints.copy(minWidth = 0)

/** Measure with minWidth coerced to 0, so minWidth can never exceed maxWidth. */
fun Modifier.coerceMinWidth(): Modifier = this.then(
    layout { measurable, constraints ->
        val safe = coerceMinWidthToMaxWidth(constraints)
        val placeable = measurable.measure(safe)
        layout(placeable.width, placeable.height) { placeable.placeRelative(0, 0) }
    }
)
