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
import org.robolectric.shadows.ShadowAudioRecord
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowLog
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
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

    // 鯨魚鍵盤 v1.0.27-5: 靜音麥克風——read() 永遠回 0 幀，錄音迴圈只能靠停錄
    // 結束（被測的錄音列點按）；不用它時 Robolectric 預設來源謊報滿幀，迴圈會
    // 洪水般往主執行緒貼音量更新。
    private val silentAudioSource = object : ShadowAudioRecord.AudioRecordSource {
        override fun readInByteArray(audioData: ByteArray, offsetInBytes: Int, sizeInBytes: Int, blocking: Boolean): Int = 0
        override fun readInShortArray(audioData: ShortArray, offsetInShorts: Int, sizeInShorts: Int, blocking: Boolean): Int = 0
        override fun readInFloatArray(audioData: FloatArray, offsetInFloats: Int, sizeInFloats: Int, blocking: Boolean): Int = 0
        override fun readInDirectBuffer(buffer: ByteBuffer, sizeInBytes: Int, blocking: Boolean): Int = 0
    }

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
        recordingStartedCount.set(0)
        recognizedCount.set(0)
        rowVisibleDuringRecording = false
    }

    @AfterTest
    fun cleanup() {
        // stop any recording still spinning: the silent-source loop only ends
        // on a stop, and its thread is non-daemon — leaving it running would
        // hang the test worker. Give it a moment to see the stop, then reset.
        OfflineVoiceInput.stopRecording()
        Thread.sleep(100)
        OfflineVoiceInput.resetForTest()
        ShadowAudioRecord.clearSource()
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

    @Test fun voiceRowTapStopsRecordingAndKeyStaysUsable() {
        // 鯨魚鍵盤 v1.0.27-5: 錄音列就是停錄鍵。修法前它沒有 click listener，點了
        // 沒反應，「說完再點一下麥克風結束」根本點不到，只能等 3 秒靜音或 60 秒
        // 上限。這裡走真錄音迴圈（不用 audioSamplesOverride）：靜音來源餵 0 幀，
        // 迴圈唯一出口就是停錄——點列若沒接上，第二下按鍵只會停錄而不會開新錄音。
        seedBuiltinModel()
        grantMicPermission()
        ShadowAudioRecord.setSource(silentAudioSource)
        OfflineVoiceInput.onVoiceRecordingStarted = { recordingStartedCount.incrementAndGet() }

        pressVoiceKey()
        assertTrue(
            awaitCondition { recordingStartedCount.get() >= 1 },
            "recording did not start",
        )
        val row = inputView.findViewById<View>(R.id.voice_recording_row)
        assertNotNull(row, "recording row missing from the IME window")
        assertTrue(row!!.isVisible, "recording row must be visible while recording")
        assertTrue(row.hasOnClickListeners(), "recording row must be tappable to stop")
        assertTrue(row.performClick(), "recording row tap must reach its click listener")
        // 點列停了錄音：一幀都沒聽到，「沒聽清」Toast
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(
            awaitCondition { ShadowToast.getTextOfLatestToast() == app.getString(R.string.voice_not_heard) },
            "tapping the recording row must end the recording",
        )

        // 鍵立刻可再用：再點一次馬上開新錄音
        pressVoiceKey()
        assertTrue(
            awaitCondition { recordingStartedCount.get() >= 2 },
            "second voice tap did not start a recording after stopping via the row",
        )

        // 再點一次列、停掉第二段錄音，別留一條空轉的錄音執行緒給下一個測試
        val row2 = inputView.findViewById<View>(R.id.voice_recording_row)
        assertNotNull(row2, "recording row missing for the second recording")
        assertTrue(row2!!.performClick(), "second recording row tap must reach its click listener")
        assertTrue(
            awaitCondition { ShadowToast.getTextOfLatestToast() == app.getString(R.string.voice_not_heard) },
            "second recording must stop via the row too",
        )
    }

    @Test fun voiceKeyTenSecondUtteranceCommitsWithoutCrash() {
        // 鯨魚鍵盤 v1.0.27-5: 驗收「連續說 10 秒不崩」——10 秒假音訊餵進同一條
        // 管線（真狀態機、真提交路），出字、進輸入框、狀態機回 IDLE 後能再錄。
        seedBuiltinModel()
        grantMicPermission()
        OfflineVoiceInput.audioSamplesOverride = FloatArray(160000) { 0.1f } // 10 s at 16 kHz
        OfflineVoiceInput.recognizeOverride = { "你好世界這是一個很長的句子" }
        OfflineVoiceInput.onVoiceRecordingStarted = { recordingStartedCount.incrementAndGet() }
        OfflineVoiceInput.onRecognitionCompleted = { recognizedCount.incrementAndGet() }

        pressVoiceKey()
        assertTrue(
            awaitCondition { recognizedCount.get() >= 1 },
            "10 s utterance never completed recognition",
        )
        assertEquals("你好世界這是一個很長的句子", ShadowInputMethodService.text)

        pressVoiceKey()
        assertTrue(
            awaitCondition { recognizedCount.get() >= 2 },
            "second 10 s recognition not reached",
        )
        assertEquals("你好世界這是一個很長的句子你好世界這是一個很長的句子", ShadowInputMethodService.text)
    }

    @Test fun offlineEngineCreateReturnsNullWithoutNativeLib() {
        // 鯨魚鍵盤 v1.0.27-5: 單測裡沒有 native sherpa-onnx 庫；建引擎必須退化
        // 成 null（辨識走 voice_recognition_failed Toast），絕不能拋出來。
        seedBuiltinModel()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(VoiceModels.isInstalled(ctx, VoiceModels.BUILTIN))
        assertNull(ParaformerVoiceEngine.create(ctx, VoiceModels.dir(ctx, VoiceModels.BUILTIN)))
    }
}
