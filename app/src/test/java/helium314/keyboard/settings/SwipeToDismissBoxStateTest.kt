// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.settings

import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.runtime.saveable.SaverScope
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream

/**
 * v1.0.38 crash-fix regression tests (DESIGN.md v1.0.38-1).
 *
 * The crash: a [SwipeToDismissBoxValue] saved in a Bundle by
 * `SwipeToDismissBoxState.Saver` failed to deserialize on SettingsActivity
 * restore, because R8 had stripped the synthetic `values()` that
 * `Enum.valueOf` calls reflectively
 * (`NoSuchMethodException: SwipeToDismissBoxValue.values []`).
 *
 * Honest scope (per the design card): unit tests cannot reproduce the crash
 * — the local classpath never went through R8, so `values()` is present
 * here by construction. These tests nail the deserialization path instead:
 * the Saver round-trip and the Java-serialization round-trip that the crash
 * stack walks (`readEnum → valueOf → values()`). The machine proof that the
 * keep rule works is the mapping.txt check in CI; the real proof is the
 * on-device restore / upgrade path.
 */
class SwipeToDismissBoxStateTest {

    // NOTE: the design card writes the Saver call as
    // `SwipeToDismissBoxState.Saver(SwipeToDismissBoxDefaults.positionalThreshold)`,
    // but `SwipeToDismissBoxDefaults.positionalThreshold` is a @Composable getter
    // (material3 1.5.0 source: `with(LocalDensity.current) { { 56.dp.toPx() } }`),
    // so a plain unit test has no Composer to call it with. The Saver only
    // threads the lambda through to the restored state's constructor, so this
    // test passes the same value the getter returns at mdpi (56f) as a plain
    // lambda. Production code is unaffected: it reads the Defaults getter
    // inside `remember { }`, which is a @Composable context.
    private val positionalThreshold: (Float) -> Float = { 56f }

    // NOTE: `Saver.save` takes a SaverScope (runtime-saveable 1.12.0) — and it is
    // declared as an *extension* member on the scope (`SaverScope.save(value)`),
    // so the call site is `saver.run { scope.save(value) }` (dispatch receiver
    // `saver`, extension receiver `scope`). The scope is only consulted for
    // nested values, which this Saver has none of, so a trivial scope is enough.
    private val saverScope = object : SaverScope {
        override fun canBeSaved(value: Any): Boolean = true
    }

    @Test
    fun swipeToDismissBoxStateSaverRoundTrip() {
        val saver = SwipeToDismissBoxState.Saver(positionalThreshold)
        val state = SwipeToDismissBoxState(SwipeToDismissBoxValue.EndToStart, positionalThreshold)
        val restored = saver.restore(saver.run { saverScope.save(state) }!!)
        assertEquals(SwipeToDismissBoxValue.EndToStart, restored?.currentValue)
    }

    @Test
    fun swipeToDismissBoxValueJavaSerializationRoundTrip() {
        val bytes = ByteArrayOutputStream().also { out ->
            ObjectOutputStream(out).use { it.writeObject(SwipeToDismissBoxValue.EndToStart) }
        }.toByteArray()
        val restored = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() }
        assertEquals(SwipeToDismissBoxValue.EndToStart, restored)
    }
}
