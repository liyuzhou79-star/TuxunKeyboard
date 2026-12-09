// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.MultiContentMeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import helium314.keyboard.settings.coerceMinWidthToMaxWidth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * ButtonGroup crash regression tests (v1.0.25-8) — PURE JVM, no Compose rule.
 *
 * Why there is no `createComposeRule()` here any more (v1.0.25-6 wrote the
 * three tests below that way, and they never ran a single time):
 *
 * 1. `createComposeRule()` launches `androidx.activity.ComponentActivity`
 *    through `ActivityScenario`, and Robolectric refuses it in this project:
 *    "Unable to resolve activity for Intent { ... ComponentActivity }" at
 *    `RoboMonitoringInstrumentation.startActivitySyncInternal`. The failure
 *    happens in `ActivityScenarioRule.before`, before any content is set —
 *    so `@GraphicsMode(NATIVE)` (rendering only) cannot fix it, and removing
 *    the annotation cannot fix it either.
 * 2. First fix tried (v1.0.25-6): declare ComponentActivity in
 *    `src/test/AndroidManifest.xml` — CI run 48327361209 still failed
 *    identically: AGP does not merge the test manifest into the unit-test
 *    manifest (its inputs are the main manifest plus the app variant's
 *    libraries).
 * 3. Second fix tried (v1.0.25-7): `testImplementation ui-test-manifest` —
 *    CI run 48330549960 on main b08bdea4 still failed identically: test-only
 *    dependencies do not enter the unit-test manifest merge either
 *    (`testBuildType = "runTests"`; the manifest Robolectric reads comes
 *    from the app variant). Both "should work" channels are dead.
 * 4. There is no passing compose-rule test anywhere in this repo to copy
 *    from — ButtonGroupCrashTest was the only one; the other 327 tests pass
 *    without ever launching an Activity. `VoiceKeyFlowTest` cannot lend a
 *    host either: it drives the real `LatinIME` service with
 *    `Robolectric.setupService` and never launches an Activity at all.
 * 5. `createAndroidComposeRule<SettingsActivity>` was considered and NOT
 *    taken: SettingsActivity is in the main manifest and is a
 *    ComponentActivity, but its onCreate is heavy (`runBlocking` +
 *    lifecycleScope jobs + `Settings.loadSettings` + a real
 *    InputMethodManager) and whether it launches under Robolectric is
 *    unverifiable without a CI round. After two failed "should work"
 *    rounds, this round takes no more unverified gambles.
 *
 * What these tests pin instead — the measurement layer, with the REAL
 * material3 1.5.0 policy: `ButtonGroupMeasurePolicy` is a `private class`
 * (and its overflow state a private interface), so the only way to hold
 * the real thing is reflection; `MultiContentMeasurePolicy.measure`
 * itself is public (it is a `MeasureScope` member, so it is called
 * inside `FakeMeasureScope().run {}` — the scope is the receiver,
 * never an argument). One Kotlin gotcha, verified locally with
 * kotlinc 2.4.0 before this round: `policy.measure(...)` with the
 * policy as an explicit dispatch receiver does NOT resolve
 * ("Unresolved reference 'measure'" / "receiver type mismatch") —
 * the policy must be the implicit receiver via
 * `with(policy) { measure(...) }`, exactly how Compose's own
 * `MultiContentMeasurePolicyImpl` calls it. Do not "simplify" the
 * `with(...)` away; CI run 48336785070 proved it breaks the build. Fake `Measurable`s carry the real widths (4 capsules
 * x 268 px = 1072 px, overflow indicator 48 px) and a fake `MeasureScope`
 * at density 1; `ButtonGroupDefaults.HorizontalArrangement` (spacedBy
 * 12.dp) and `ExpandedRatio` are the real defaults, so the arithmetic
 * below is the policy's own: at incoming minWidth = maxWidth = 900 the
 * first three capsules fit (12 px left), the overflow copy asks for
 * maxWidth 60 < minWidth 900 and throws — the same line as the real
 * crash ("maxWidth(95) must be >= than minWidth(900)"; the phone's
 * leftover was 95 px, this density-1 reconstruction's is 60 px).
 *
 * Honest scope: these tests pin measurement, not the composed settings
 * UI — whether the four labels are reachable on screen after the fix can
 * only be checked on a real device (see the acceptance checklist in
 * DESIGN.md). They do prove the crash is gone at the layer where it
 * happened, and that both guards keep it gone.
 */
class ButtonGroupCrashTest {

    /** The Appearance style group: 4 capsules (1072 px intrinsic) + overflow indicator. */
    private fun styleGroupMeasurables(): Pair<List<Measurable>, List<Measurable>> {
        val items = List(4) { FakeMeasurable(intrinsicWidth = 268) }
        val overflow = listOf(FakeMeasurable(intrinsicWidth = 48))
        return items to overflow
    }

    /** The constraints a `fillMaxWidth()` group arrives with on the user's phone. */
    private val crashConstraints =
        Constraints(minWidth = 900, maxWidth = 900, minHeight = 0, maxHeight = 100)

    @Test fun policyThrowsOnLeftoverBelowMinWidth() {
        // The crash itself, without the fix: the 4 capsules (1072 px) do not
        // fit in 900 px, so the policy takes the overflow branch; after
        // fitting 3 capsules 12 px are left, and it measures the overflow
        // indicator with constraints.copy(maxWidth = 12 + 48 = 60) — 60 is
        // below the incoming minWidth 900, so the copy throws.
        val (items, overflow) = styleGroupMeasurables()
        val error = assertFailsWith<IllegalArgumentException> {
            FakeMeasureScope().run {
                with(realButtonGroupMeasurePolicy()) {
                    measure(listOf(items, overflow), crashConstraints)
                }
            }
        }
        val message = error.message ?: ""
        assertTrue(message.contains("maxWidth(60)"), "unexpected message: $message")
        assertTrue(message.contains("minWidth(900)"), "unexpected message: $message")
    }

    @Test fun policyDoesNotThrowAfterCoerceMinWidth() {
        // Guard one: coerceMinWidthToMaxWidth presses minWidth to 0, so the
        // very same measurement no longer throws. The row lays out 3 capsules
        // plus the overflow indicator: 48 + 268 x 3 + 12 x 3 = 888 px wide.
        val safe = coerceMinWidthToMaxWidth(crashConstraints)
        assertEquals(0, safe.minWidth)
        val (items, overflow) = styleGroupMeasurables()
        val result = FakeMeasureScope().run {
            with(realButtonGroupMeasurePolicy()) {
                measure(listOf(items, overflow), safe)
            }
        }
        assertEquals(888, result.width)
    }

    @Test fun policyDoesNotThrowWithNarrowSafeRowConstraints() {
        // Guard two (NarrowSafeRow's constraint contract): a horizontal scroll
        // measures its content with minWidth 0 and maxWidth Infinity, so the
        // policy takes the "everything fits" branch and the overflow copy
        // never runs at all. All 4 capsules are laid out: 1072 + 12 x 3 = 1108 px.
        val (items, overflow) = styleGroupMeasurables()
        val result = FakeMeasureScope().run {
            with(realButtonGroupMeasurePolicy()) {
                measure(
                    listOf(items, overflow),
                    Constraints(minWidth = 0, maxWidth = Constraints.Infinity, minHeight = 0, maxHeight = 100),
                )
            }
        }
        assertEquals(1108, result.width)
    }
}

/** A `Measurable` with a fixed intrinsic width; `measure` returns an empty `Placeable`. */
private class FakeMeasurable(private val intrinsicWidth: Int) : Measurable {
    override val parentData: Any? = null
    override fun measure(constraints: Constraints): Placeable = FakePlaceable()
    override fun minIntrinsicWidth(height: Int): Int = intrinsicWidth
    override fun maxIntrinsicWidth(height: Int): Int = intrinsicWidth
    override fun minIntrinsicHeight(width: Int): Int = 0
    override fun maxIntrinsicHeight(width: Int): Int = 0
}

/**
 * An empty `Placeable`: the policy only reads `height` (0 here) and never
 * places anything, because these tests never run the placement block.
 * `Placeable` leaves two abstract members (`get` and `placeAt`), both
 * stubbed out below.
 */
private class FakePlaceable : Placeable() {
    override operator fun get(alignmentLine: AlignmentLine): Int = 0

    override fun placeAt(
        position: IntOffset,
        zIndex: Float,
        layerBlock: (GraphicsLayerScope.() -> Unit)?,
    ) {
        // never called: placement is not part of these tests
    }
}

/** A `MeasureScope` at density 1; `layout` keeps the framework default (placement never runs here). */
private class FakeMeasureScope : MeasureScope {
    override val density: Float = 1f
    override val fontScale: Float = 1f
    override val layoutDirection: LayoutDirection = LayoutDirection.Ltr
}

/**
 * The REAL material3 1.5.0 `ButtonGroupMeasurePolicy`, via reflection.
 *
 * It is a `private class` in `ButtonGroup.kt` (its constructor also takes
 * the private `ButtonGroupOverflowState` interface, implemented by the
 * private `OverflowStateImpl`), so no import can reach it — but Kotlin
 * `private` top-level classes are public in bytecode, and the
 * `MultiContentMeasurePolicy` interface it implements is public. If a
 * future material3 renames or reshapes it, this fails loudly with
 * `ClassNotFoundException` / `NoSuchMethodException` instead of silently
 * passing — which is the correct behaviour for a regression test.
 */
private fun realButtonGroupMeasurePolicy(): MultiContentMeasurePolicy {
    val stateClass = Class.forName("androidx.compose.material3.ButtonGroupOverflowState")
    val state = Class.forName("androidx.compose.material3.OverflowStateImpl")
        .getDeclaredConstructor().apply { isAccessible = true }.newInstance()
    val policyClass = Class.forName("androidx.compose.material3.ButtonGroupMeasurePolicy")
    val ctor = policyClass.getDeclaredConstructor(
        stateClass,
        Arrangement.Horizontal::class.java,
        Alignment.Vertical::class.java,
        java.lang.Float.TYPE,
    ).apply { isAccessible = true }
    return ctor.newInstance(
        state,
        ButtonGroupDefaults.HorizontalArrangement,
        Alignment.Top,
        ButtonGroupDefaults.ExpandedRatio,
    ) as MultiContentMeasurePolicy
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
