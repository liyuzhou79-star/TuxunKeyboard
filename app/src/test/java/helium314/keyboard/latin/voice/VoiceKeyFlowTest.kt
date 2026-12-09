// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import androidx.core.view.isVisible
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Voice-key flow tests (v1.0.25-6).
 *
 * The user's report: tapping the mic key dropped the keyboard and voice
 * never started — because the permission activity (NEW_TASK, default
 * taskAffinity) dragged the settings task (left on Appearance) to the
 * front, where the ButtonGroup crash killed the process before the
 * permission result came back.
 *
 * These tests drive the REAL entry point (`LatinIME.onEvent` with a
 * voice-key event, the same path a toolbar mic tap takes) through the
 * real state machine, with only the microphone and the ONNX engine
 * faked (see the test hooks in [OfflineVoiceInput] — production behavior
 * is unchanged when they are null). They assert the whole flow: the
 * recording row appears in the IME window, recognition is reached, and
 * the text lands in the input connection. No device, no microphone,
 * no model download needed: the model is seeded as exact-size sparse
 * files, the way [VoiceCrashFixTest] does it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodService::class,
    ShadowLooper::class,
])
class VoiceKeyFlowTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val keyboardSwitcher = KeyboardSwitcher.getInstance()
    private val inputView: View

    private val recordingStartedCount = AtomicInteger(0)
    private val recognizedCount = AtomicInteger(0)
    @Volatile
    private var rowVisibleDuringRecording = false

    init {
        ShadowLog.setupLogging()
        inputView = keyboardSwitcher.onCreateInputView(latinIME, true)
        latinIME.updateSuggestionStripView(inputView)
        keyboardSwitcher.reloadMainKeyboard()
    }

    @BeforeTest
    fun reset() {
        keyboardSwitcher.reloadMainKeyboard()
        ShadowInputMethodService.reset()
        OfflineVoiceInput.resetForTest()
        recordingStartedCount.set(0)
        recognizedCount.set(0)
        rowVisibleDuringRecording = false
    }

    @AfterTest
    fun cleanup() {
        OfflineVoiceInput.resetForTest()
        File(latinIME.filesDir, VoiceModels.BUILTIN_DIR_NAME).deleteRecursively()
    }

    private fun seedBuiltinModel() {
        val dir = File(latinIME.filesDir, VoiceModels.BUILTIN_DIR_NAME)
        dir.mkdirs()
        RandomAccessFile(File(dir, ParaformerVoiceEngine.MODEL_FILE), "rw").use {
            it.setLength(ParaformerVoiceEngine.MODEL_FILE_SIZE)
        }
        RandomAccessFile(File(dir, ParaformerVoiceEngine.TOKENS_FILE), "rw").use {
            it.setLength(ParaformerVoiceEngine.TOKENS_FILE_SIZE)
        }
    }

    private fun grantMicPermission() {
        Shadows.shadowOf(ApplicationProvider.getApplicationContext<Application>())
            .grantPermissions(Manifest.permission.RECORD_AUDIO)
    }

    private fun pressVoiceKey() {
        latinIME.onEvent(Event.createSoftwareKeypressEvent(KeyCode.VOICE_INPUT, 0, 0, 0, false))
    }

    private fun awaitCondition(timeoutMs: Long = 10_000, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            ShadowLooper.idleMainLooper()
            if (condition()) return true
            Thread.sleep(50)
        }
        ShadowLooper.idleMainLooper()
        return condition()
    }

    @Test fun voiceKeyRecordsRecognizesAndCommits() {
        seedBuiltinModel()
        grantMicPermission()
        OfflineVoiceInput.audioSamplesOverride = FloatArray(16000) { 0.1f }
        OfflineVoiceInput.recognizeOverride = { "你好" }
        OfflineVoiceInput.onVoiceRecordingStarted = {
            recordingStartedCount.incrementAndGet()
            rowVisibleDuringRecording =
                inputView.findViewById<View>(R.id.voice_recording_row)?.isVisible == true
        }
        OfflineVoiceInput.onRecognitionCompleted = { recognizedCount.incrementAndGet() }

        pressVoiceKey()

        assertTrue(
            awaitCondition { recognizedCount.get() >= 1 },
            "recognition callback not reached after pressing the voice key",
        )
        assertTrue(rowVisibleDuringRecording, "recording row never appeared in the IME window")
        assertEquals("你好", ShadowInputMethodService.text)

        // the key is usable again: a second tap starts a new recording
        // (proves the state machine is back to IDLE, not stuck)
        pressVoiceKey()
        assertTrue(
            awaitCondition { recordingStartedCount.get() >= 2 },
            "second voice tap did not start a recording",
        )
        assertTrue(
            awaitCondition { recognizedCount.get() >= 2 },
            "second recognition not reached",
        )
        assertEquals("你好你好", ShadowInputMethodService.text)
    }

    @Test fun voiceKeyWithoutPermissionAsksThenDenialLeavesKeyUsable() {
        seedBuiltinModel()
        // permission deliberately NOT granted: the tap must ask for it
        pressVoiceKey()
        val app = ApplicationProvider.getApplicationContext<Application>()
        val first = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(first, "mic tap without permission must launch the permission activity")
        assertEquals(VoicePermissionActivity::class.java.name, first!!.component?.className)
        assertTrue(first.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)

        // the user denies in the system dialog
        OfflineVoiceInput.onMicrophonePermissionResult(false)
        assertEquals(
            app.getString(R.string.voice_no_permission),
            ShadowToast.getTextOfLatestToast(),
        )

        // the key stays usable: a second tap asks again instead of being stuck
        pressVoiceKey()
        val second = Shadows.shadowOf(app).nextStartedActivity
        assertNotNull(second, "second mic tap must ask again")
    }

    @Test fun voicePermissionActivityHasOwnTaskAffinity() {
        // v1.0.25-6: a named affinity of its own keeps the permission
        // activity out of the app's task, so a mic tap can never drag
        // SettingsActivity (and its ButtonGroup) to the front again.
        // (An empty string was tried first, but PackageManager reads it
        // back as null, so it can neither be asserted nor trusted to
        // take effect on a real device.)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val info = ctx.packageManager.getActivityInfo(
            ComponentName(ctx, VoicePermissionActivity::class.java),
            0,
        )
        assertEquals("com.tuxun.keyboard.voice", info.taskAffinity)
    }

    @Test fun noUsableModelWithoutInstalledFiles() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertNull(VoiceModels.getUsable(ctx))
    }
}
