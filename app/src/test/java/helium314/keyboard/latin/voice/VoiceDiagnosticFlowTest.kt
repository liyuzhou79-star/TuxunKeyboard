// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.app.Application
import android.view.View
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowLog
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Voice diagnostic wiring tests (v1.0.47): one voice-key press must leave
 * the whole step sequence in `voice-diagnostic.log`, in order, before the
 * text is committed — and a fake recognizer that throws, or returns no
 * text, must leave its failure as the file's tail.
 *
 * The diagnostic file is redirected to a temp file through
 * [OfflineVoiceInput.diagnosticLogOverride]; production writes to
 * `no_backup/voice-diagnostic.log` instead. Same writer, same steps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowInputMethodService::class,
    ShadowLooper::class,
])
class VoiceDiagnosticFlowTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val keyboardSwitcher = KeyboardSwitcher.getInstance()
    private val inputView: View

    private val recognizedCount = AtomicInteger(0)
    private lateinit var diagFile: File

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
        ShadowAudioRecord.clearSource()
        OfflineVoiceInput.resetForTest()
        recognizedCount.set(0)
        val dir = Files.createTempDirectory("voice-diag-flow").toFile()
        diagFile = File(dir, VoiceDiagnosticLog.FILE_NAME)
        OfflineVoiceInput.diagnosticLogOverride = VoiceDiagnosticLog(diagFile, "[1.0.47/10047]")
    }

    @AfterTest
    fun cleanup() {
        OfflineVoiceInput.stopRecording()
        Thread.sleep(100)
        OfflineVoiceInput.resetForTest()
        ShadowAudioRecord.clearSource()
        File(latinIME.filesDir, VoiceModels.BUILTIN_DIR_NAME).deleteRecursively()
        diagFile.parentFile?.deleteRecursively()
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

    private fun steps(): List<String> =
        if (!diagFile.exists()) emptyList()
        else diagFile.readLines().map { it.split(" ")[2] }

    @Test fun voiceKeyWritesFullStepSequenceInOrder() {
        seedBuiltinModel()
        grantMicPermission()
        OfflineVoiceInput.audioSamplesOverride = FloatArray(16000) { 0.1f }
        OfflineVoiceInput.recognizeOverride = { "你好" }
        OfflineVoiceInput.onRecognitionCompleted = { recognizedCount.incrementAndGet() }

        pressVoiceKey()

        assertTrue(
            awaitCondition { recognizedCount.get() >= 1 },
            "recognition callback not reached after pressing the voice key",
        )
        assertEquals(
            listOf(
                "session-start",
                "recording-started",
                "recording-stopped",
                "creating-engine",
                "engine-created",
                "recognizing",
                "recognized",
                "committed",
            ),
            steps(),
            "diagnostic file must hold the whole step sequence, in order",
        )
    }

    @Test fun fakeRecognitionThrowLeavesRecognizeFailedTail() {
        seedBuiltinModel()
        grantMicPermission()
        OfflineVoiceInput.audioSamplesOverride = FloatArray(16000) { 0.1f }
        OfflineVoiceInput.recognizeOverride = { throw RuntimeException("fake recognizer boom") }

        pressVoiceKey()

        assertTrue(
            awaitCondition { steps().lastOrNull()?.endsWith("recognize-failed") == true },
            "diagnostic tail must be the recognize failure, was: ${steps().lastOrNull()}",
        )
        assertEquals("offline-recognize-failed", steps().last())
        assertTrue("committed" !in steps(), "a thrown recognition must not reach committed")
    }

    @Test fun fakeRecognitionEmptyLeavesNoTextTail() {
        seedBuiltinModel()
        grantMicPermission()
        OfflineVoiceInput.audioSamplesOverride = FloatArray(16000) { 0.1f }
        OfflineVoiceInput.recognizeOverride = { "" }
        OfflineVoiceInput.onRecognitionCompleted = { recognizedCount.incrementAndGet() }

        pressVoiceKey()

        assertTrue(
            awaitCondition { recognizedCount.get() >= 1 },
            "recognition callback not reached after pressing the voice key",
        )
        assertEquals("no-text", steps().last())
        assertEquals(
            listOf(
                "session-start",
                "recording-started",
                "recording-stopped",
                "creating-engine",
                "engine-created",
                "recognizing",
                "recognized",
                "no-text",
            ),
            steps(),
        )
    }
}
