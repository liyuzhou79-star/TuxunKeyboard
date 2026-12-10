// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.content.Context
import android.os.SystemClock
import android.util.Log
import android.view.inputmethod.InputMethodManager
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import helium314.keyboard.event.Event
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.LatinIME
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * T3b — full-flow proof (v1.0.45, ATTEMPT): the same wav, from
 * `LatinIME.onEvent(VOICE_INPUT)` in, through the REAL OfflineVoiceInput
 * state machine and the REAL Paraformer engine, to `commitText` in a REAL
 * EditText. `recognizeOverride` stays null throughout — a fake recognizer
 * here would be a fabricated test, not a diagnosis.
 *
 * How the test reaches the live IME: the workflow sets this keyboard as the
 * device's current input method (`adb shell ime enable/set`) before the
 * run; focusing the test activity's EditText makes the system bind the REAL
 * LatinIME, whose instance is then read out of KeyboardSwitcher's private
 * `latinIME` field (reflection — test code only, production untouched).
 * That instance's `currentInputConnection` is the EditText's, so
 * `finishWithText` commits into it for real.
 *
 * This is the flakiest part of the version by design (IME binding timing,
 * see design card §6.3): if it flakes twice, CUT T3b and diagnose on
 * T1 + T2 + T3a + the existing Robolectric commit tests instead. Never
 * reinstall `recognizeOverride` to make it pass.
 */
@RunWith(AndroidJUnit4::class)
class VoiceFullFlowTest {
    companion object {
        private const val TAG = "VOICE145"
        private const val IME_ID = "com.tuxun.keyboard/helium314.keyboard.latin.LatinIME"
    }

    @get:Rule
    val permissionRule: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.RECORD_AUDIO)

    private lateinit var scenario: ActivityScenario<VoiceTestActivity>
    private val recognizedText = AtomicReference<String?>(null)
    private lateinit var completedLatch: CountDownLatch

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val dir = File(ctx.filesDir, VoiceModels.BUILTIN_DIR_NAME)
        val t0 = SystemClock.elapsedRealtime()
        assertTrue(
            ParaformerVoiceEngine.prepareModelFromAssets(ctx),
            "prepareModelFromAssets failed in $dir",
        )
        Log.i(TAG, "VOICE145 fullFlow prepare-copy ${SystemClock.elapsedRealtime() - t0}ms last=prepare-copy")
        OfflineVoiceInput.resetForTest()
        // Real audio (tarball 0.wav), real engine — recognizeOverride stays null.
        OfflineVoiceInput.audioSamplesOverride = VoiceTestUtil.readWav("0.wav")
        completedLatch = CountDownLatch(1)
        OfflineVoiceInput.onRecognitionCompleted = { text ->
            recognizedText.set(text)
            completedLatch.countDown()
        }
    }

    @After
    fun tearDown() {
        OfflineVoiceInput.stopRecording()
        OfflineVoiceInput.resetForTest()
        if (::scenario.isInitialized) scenario.close()
    }

    /**
     * Polls for the system-bound LatinIME: the keyboard view must exist
     * (KeyboardSwitcher got its instance) and the IME must hold a live
     * input connection to our EditText. Returns null on timeout.
     */
    private fun awaitLiveIme(timeoutMs: Long): LatinIME? {
        val field = KeyboardSwitcher::class.java.getDeclaredField("latinIME").apply {
            isAccessible = true
        }
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val ime = runCatching {
                field.get(KeyboardSwitcher.getInstance()) as? LatinIME
            }.getOrNull()
            if (ime != null && ime.currentInputConnection != null) return ime
            Thread.sleep(500)
        }
        return null
    }

    @Test(timeout = 180_000)
    fun wavCommitsIntoEditText() {
        scenario = ActivityScenario.launch(VoiceTestActivity::class.java)
        val t0 = SystemClock.elapsedRealtime()
        // Focus the EditText and ask the system to show the (our) keyboard.
        scenario.onActivity { activity ->
            activity.editText.requestFocus()
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(activity.editText, 0)
            Log.i(TAG, "VOICE145 fullFlow edit focused, current IME=${imm.currentInputMethodSubtype}")
        }
        val ime = awaitLiveIme(30_000)
        assertNotNull(ime, "system never bound LatinIME ($IME_ID) with a live input connection — is it enabled and set as the current IME?")
        Log.i(TAG, "VOICE145 fullFlow ime-bound ${SystemClock.elapsedRealtime() - t0}ms last=ime-bound")
        // Drive the REAL entry point, the same call a toolbar mic tap makes.
        val pressT0 = SystemClock.elapsedRealtime()
        scenario.onActivity {
            ime.onEvent(Event.createSoftwareKeypressEvent(KeyCode.VOICE_INPUT, 0, 0, 0, false))
        }
        assertTrue(
            completedLatch.await(60, TimeUnit.SECONDS),
            "onRecognitionCompleted never fired within 60 s after the voice key",
        )
        Log.i(TAG, "VOICE145 fullFlow decode+commit ${SystemClock.elapsedRealtime() - pressT0}ms last=commit")
        val text = recognizedText.get()?.trim()
        assertNotNull(text, "recognition completed with null text")
        assertTrue(
            text.length >= VoiceTestUtil.MIN_CHARS,
            "decoded only ${text.length} chars (min ${VoiceTestUtil.MIN_CHARS}): '$text'",
        )
        VoiceTestUtil.EXPECTED["0.wav"]?.let {
            Log.i(TAG, "VOICE145 fullFlow text=$text expected=$it (human reference only)")
        }
        // The commit itself: read the EditText the system-bound IME wrote into.
        var committed = ""
        scenario.onActivity { activity ->
            committed = activity.editText.text.toString()
        }
        Log.i(TAG, "VOICE145 fullFlow committed=$committed")
        assertEquals(text, committed, "recognized text did not land in the EditText")
        Log.i(TAG, "VOICE145 fullFlow done ${SystemClock.elapsedRealtime() - t0}ms last=done")
    }
}
