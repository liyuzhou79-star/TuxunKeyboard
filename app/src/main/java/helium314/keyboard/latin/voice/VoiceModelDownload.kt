// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Voice model preparation pipeline (v1.0.2, M3E S14).
 *
 * The model is still NOT bundled (its license is unconfirmed, see
 * [OfflineVoiceInput]): there is nothing to download yet, and this object
 * never pretends otherwise. What it wires up is the real preparation path
 * — copying the model from APK assets into the private files dir — with a
 * progress value the settings UI can show as a LinearWavyProgressIndicator
 * and a cancel that actually stops the copy.
 *
 * [progress] is null while idle, 0..1 while a copy is running. Call [prepare]
 * from a background thread; it is blocking.
 */
object VoiceModelDownload {
    private val _progress = MutableStateFlow<Float?>(null)
    val progress: StateFlow<Float?> = _progress.asStateFlow()

    private val cancelRequested = AtomicBoolean(false)

    /** True while a preparation is running. */
    val isRunning: Boolean get() = _progress.value != null

    /** Asks a running preparation to stop; partial files are removed. */
    fun cancel() {
        cancelRequested.set(true)
    }

    /**
     * Blocking: copies the model from assets (see
     * [SherpaVoiceEngine.prepareModelFromAssets]). Returns true when the
     * model is installed afterwards, false when assets hold no model (the
     * normal case until the model is bundled), when it is cancelled, or when
     * the copy fails.
     */
    fun prepare(context: Context): Boolean {
        cancelRequested.set(false)
        _progress.value = 0f
        // v1.0.3 opt (stability): the progress must always clear again, and
        // this must never throw. Without the finally, an unexpected failure
        // inside the copy would leave isRunning true forever (the settings
        // row would show progress forever and the voice row would refuse to
        // start), and in OfflineVoiceInput the preparing thread would die
        // before posting back, leaving the voice key stuck in PREPARING until
        // the IME restarts. prepareModelFromAssets already catches its own
        // copy errors, so this only guards the unexpected path.
        return try {
            SherpaVoiceEngine.prepareModelFromAssets(
                context,
                onProgress = { _progress.value = it },
                isCancelled = { cancelRequested.get() },
            )
        } catch (_: Exception) {
            false
        } finally {
            _progress.value = null
        }
    }
}
