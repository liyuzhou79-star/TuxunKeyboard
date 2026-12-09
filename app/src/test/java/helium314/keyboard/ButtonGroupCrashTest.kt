// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Theme
import helium314.keyboard.settings.coerceMinWidthToMaxWidth
import helium314.keyboard.settings.screens.createAppearanceSettings
import helium314.keyboard.settings.screens.createCorrectionSettings
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * ButtonGroup crash regression tests (v1.0.25-6).
 *
 * The real crash: `ButtonGroupMeasurePolicy.measure` (material3 1.5.0,
 * ButtonGroup.kt:712) measures the overflow indicator with
 * `constraints.copy(maxWidth = remainingSpace + overflowWidth)`, which
 * throws when the leftover (95 px on the user's phone) is below the
 * incoming minWidth (900 px, from `fillMaxWidth()`). The Appearance
 * style group (4 capsules, ~1072 px intrinsic in ~900 px) crashed
 * deterministically on every composition; the voice key only surfaced it
 * by bringing the settings task (left on Appearance) to the front.
 *
 * These tests compose the REAL setting contents (not a replica) at the
 * widths that matter and assert they measure without crashing and keep
 * every option reachable. They run under Robolectric with the Compose
 * test rule; no device needed.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ButtonGroupCrashTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun styleLabels() = listOf("Flat", "Material", "Holo", "Rounded")
    private fun themeModeLabels() = listOf("Light", "Dark", "Follow system")
    private fun correctionLabels() = listOf("Off", "Standard", "Strong")

    @Composable
    private fun StyleGroup(width: androidx.compose.ui.unit.Dp) {
        val ctx = LocalContext.current
        val setting = remember(ctx) {
            createAppearanceSettings(ctx).first { it.key == Settings.PREF_THEME_STYLE }
        }
        Box(Modifier.requiredWidth(width)) {
            setting.Preference()
        }
    }

    @Composable
    private fun ThemeModeGroup(width: androidx.compose.ui.unit.Dp) {
        val ctx = LocalContext.current
        val setting = remember(ctx) {
            createAppearanceSettings(ctx).first { it.key == Settings.PREF_THEME_MODE }
        }
        Box(Modifier.requiredWidth(width)) {
            setting.Preference()
        }
    }

    @Composable
    private fun CorrectionGroup(width: androidx.compose.ui.unit.Dp) {
        val ctx = LocalContext.current
        val setting = remember(ctx) {
            createCorrectionSettings(ctx).first { it.key == Settings.PREF_PINYIN_CORRECTION_STRENGTH }
        }
        Box(Modifier.requiredWidth(width)) {
            setting.Preference()
        }
    }

    @Test fun styleGroupDoesNotCrashAtPhoneWidth() {
        // The user's crash, reproduced at phone width: the 4 capsules
        // overflow the available width, so without the fix the policy's
        // leftover-space copy throws during this very composition.
        composeTestRule.setContent {
            Theme(dark = false) { StyleGroup(360.dp) }
        }
        styleLabels().forEach { label ->
            composeTestRule.onNodeWithText(label).assertExists()
        }
        composeTestRule.onNodeWithText("Flat").assertIsDisplayed()
    }

    @Test fun styleGroupDoesNotCrashAt95px() {
        // The literal 95 px from the crash report, as a container width:
        // without the fix 0 of the 4 capsules fit, so all 4 labels vanish
        // behind the empty overflow indicator; with the fix the row
        // scrolls and every label is still there.
        composeTestRule.setContent {
            Theme(dark = false) { StyleGroup(95.dp) }
        }
        styleLabels().forEach { label ->
            composeTestRule.onNodeWithText(label).assertExists()
        }
    }

    @Test fun segmentedRowsDoNotCrashAt95px() {
        // The other two groups, same narrow width: every option stays reachable.
        composeTestRule.setContent {
            Theme(dark = false) { ThemeModeGroup(95.dp) }
        }
        themeModeLabels().forEach { label ->
            composeTestRule.onNodeWithText(label).assertExists()
        }
        composeTestRule.setContent {
            Theme(dark = false) { CorrectionGroup(95.dp) }
        }
        correctionLabels().forEach { label ->
            composeTestRule.onNodeWithText(label).assertExists()
        }
    }
}

/**
 * The library bug itself, pinned without any Compose runtime: the exact
 * copy the policy does at ButtonGroup.kt:712 throws on the user's
 * numbers, and the [coerceMinWidthToMaxWidth] guard keeps it valid.
 */
class ButtonGroupConstraintsTest {

    @Test fun libraryCopyThrowsOnLeftoverBelowMinWidth() {
        assertFailsWith<IllegalArgumentException> {
            Constraints(minWidth = 900, maxWidth = 900).copy(maxWidth = 95)
        }
    }

    @Test fun coerceKeepsCopyValid() {
        val safe = coerceMinWidthToMaxWidth(Constraints(minWidth = 900, maxWidth = 900))
        assertEquals(0, safe.minWidth)
        assertEquals(900, safe.maxWidth)
        // the policy's copy, on the coerced constraints: no throw
        val copied = safe.copy(maxWidth = 95)
        assertEquals(0, copied.minWidth)
        assertEquals(95, copied.maxWidth)
    }
}
