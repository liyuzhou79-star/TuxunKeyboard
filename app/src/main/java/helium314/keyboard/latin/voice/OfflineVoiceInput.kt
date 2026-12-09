// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.content.Intent
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.permissions.PermissionsUtil
import helium314.keyboard.latin.utils.Haptics
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Entry point for the voice key: built-in offline voice input.
 *
 * Replaces the old system shortcut IME route (Google voice input, which needs
 * Google servers). State machine: tap the mic to start listening, tap again
 * to stop; partial results show as composing text live, the final result is
 * committed into the text field. Silence for a few seconds, or the endpoint
 * detector, stops recording automatically.
 *
 * Where the model stands (v1.0.1): the recognition engine (Sherpa-ONNX 2.0.1)
 * is wired and the whole pipeline is implemented, but NO model is shipped in
 * this version — the model package published by k2-fsa carries no license
 * file at all (the tarball holds only model.int8.onnx / bbpe.model /
 * tokens.txt / test_wavs), so its redistribution terms are unconfirmed and
 * bundling it would be shipping an asset we have no right to redistribute.
 * Until that is cleared (first-run download + attribution, or switching to
 * Vosk whose model is explicitly Apache-2.0), tapping the mic shows
 * "离线语音输入即将推出" and nothing else. The settings page says the same.
 * No audio is ever recorded in that state, and no INTERNET permission exists
 * for this app — recognition, once a model is present, runs fully on-device.
 */
object OfflineVoiceInput {
    private const val SAMPLE_RATE = 16000
    private const val SILENCE_TIMEOUT_MS = 3000L
    private const val MAX_RECORD_MS = 60_000L

    private enum class State { IDLE, PREPARING, RECORDING }

    @Volatile
    private var state = State.IDLE
    @Volatile
    private var permissionPending = false
    private val stopRequested = AtomicBoolean(false)
    private var engine: SherpaVoiceEngine? = null
    // True while the recording thread is using the cached engine; a release
    // requested in that window is deferred until the thread finishes.
    @Volatile
    private var engineInUse = false
    @Volatile
    private var releasePending = false
    // v1.0.3 opt: true once LatinIME.onDestroy ran. A model-preparation
    // thread started before that can otherwise post back afterwards and
    // start a fresh recording on the dead IME — holding the microphone for
    // up to a minute and caching an engine nobody releases. Set in
    // onImeDestroyed, cleared on the next voice tap (which implies a live IME).
    @Volatile
    private var imeDestroyed = false
    private var imeRef: WeakReference<LatinIME>? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    /** Called from LatinIME when the voice key is pressed. Toggles recording. */
    fun onVoiceKeyPressed(latinIME: LatinIME) {
        when (state) {
            State.RECORDING -> {
                stopRequested.set(true)
            }
            State.PREPARING -> {
                // model copy already running; the "preparing" toast is showing
            }
            State.IDLE -> {
                imeRef = WeakReference(latinIME)
                start()
            }
        }
    }

    /** Stop a recording in flight, if any (e.g. the IME is being destroyed). */
    fun stopRecording() {
        stopRequested.set(true)
    }

    /**
     * v1.0.3 opt: called from LatinIME.onDestroy instead of [stopRecording]
     * alone. Besides stopping a recording in flight it records that the IME
     * is gone, so the model-preparation thread (see [start]) cannot start a
     * new recording afterwards. No-op today when no model is installed (the
     * preparation returns "not ready" before any recording starts); it guards
     * the path for when a model exists.
     */
    fun onImeDestroyed() {
        imeDestroyed = true
        stopRecording()
    }

    /**
     * v1.0.2 opt: release the cached recognizer (native ONNX session + model)
     * when the IME is destroyed, instead of holding it for the life of the
     * process. If a recording is using the engine right now the release is
     * deferred — the recording thread releases it when it finishes (see
     * releaseEngineIfPending). The next voice tap simply creates a new engine.
     * No-op today when no model is installed (the engine is never created).
     */
    fun releaseEngine() {
        if (state == State.RECORDING || engineInUse) {
            releasePending = true
            return
        }
        releasePending = false
        engine?.release()
        engine = null
    }

    /** Releases the cached engine if a release was requested while it was busy. Runs on the main thread. */
    private fun releaseEngineIfPending() {
        if (!releasePending) return
        releasePending = false
        engine?.release()
        engine = null
    }

    /** Result of the runtime microphone permission request. */
    fun onMicrophonePermissionResult(granted: Boolean) {
        permissionPending = false
        val ime = imeRef?.get()
        if (!granted) {
            state = State.IDLE
            ime?.let { toast(it, R.string.voice_no_permission) }
            return
        }
        if (ime != null && state == State.IDLE) {
            startRecording(ime)
        }
    }

    private fun start() {
        imeDestroyed = false // a voice tap implies a live IME (see onImeDestroyed)
        val ime = imeRef?.get() ?: return
        if (!SherpaVoiceEngine.isModelInstalled(ime)) {
            state = State.PREPARING
            toast(ime, R.string.voice_preparing)
            thread(name = "voice-model-prepare") {
                // M3E (v1.0.2, S14): preparation runs through VoiceModelDownload
                // so the settings page can show its progress; the no-model
                // outcome is unchanged (the "coming soon" toast below).
                val ready = VoiceModelDownload.prepare(ime.applicationContext)
                mainHandler.post {
                    state = State.IDLE
                    // v1.0.3 opt: the IME was destroyed while preparing — do
                    // not start a recording on it (see onImeDestroyed).
                    if (imeDestroyed) return@post
                    if (!ready) {
                        // No model in assets either: offline voice is not
                        // available yet. Say so plainly, don't pretend.
                        toast(ime, R.string.voice_offline_coming_toast)
                        return@post
                    }
                    startAfterModelCheck(ime)
                }
            }
            return
        }
        startAfterModelCheck(ime)
    }

    private fun startAfterModelCheck(ime: LatinIME) {
        if (!PermissionsUtil.checkAllPermissionsGranted(ime, Manifest.permission.RECORD_AUDIO)) {
            if (permissionPending) return
            permissionPending = true
            // An IME service cannot show the permission dialog itself; a tiny
            // transparent activity does the asking and reports back here.
            val intent = Intent(ime, VoicePermissionActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ime.startActivity(intent)
            return
        }
        startRecording(ime)
    }

    private fun startRecording(ime: LatinIME) {
        if (imeDestroyed) return // the IME is gone; never start on it
        if (state == State.RECORDING) return
        state = State.RECORDING
        stopRequested.set(false)
        toast(ime, R.string.voice_listening)
        thread(name = "voice-recording") {
            runRecording(ime.applicationContext)
        }
    }

    private fun runRecording(appContext: android.content.Context) {
        val ime = imeRef?.get()
        val engine = try {
            this.engine ?: SherpaVoiceEngine.create(appContext)?.also { this.engine = it }
        } catch (_: Exception) {
            null
        }
        if (engine == null) {
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        val minBufferSize = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            android.media.AudioFormat.CHANNEL_IN_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufferSize <= 0) {
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        val audioRecord = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                SAMPLE_RATE,
                android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
                minBufferSize * 2,
            )
        } catch (_: Exception) {
            null
        }
        if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord?.release()
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        val stream = try {
            engine.createStream()
        } catch (_: Exception) {
            audioRecord.release()
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        engineInUse = true
        val shorts = ShortArray(SAMPLE_RATE / 10) // 100 ms per read
        var lastPartial = ""
        var lastChangeTime = System.currentTimeMillis()
        val startTime = lastChangeTime
        var finalText = ""
        try {
            audioRecord.startRecording()
            while (!stopRequested.get()) {
                val read = audioRecord.read(shorts, 0, shorts.size)
                if (read < 0) break
                if (read == 0) continue
                val samples = FloatArray(read) { shorts[it] / 32768f }
                val partial = try {
                    engine.decode(stream, samples)
                } catch (_: Exception) {
                    break
                }
                if (partial != lastPartial) {
                    lastPartial = partial
                    lastChangeTime = System.currentTimeMillis()
                    val shown = partial
                    mainHandler.post { ime?.currentInputConnection?.setComposingText(shown, 1) }
                }
                val now = System.currentTimeMillis()
                if (now - startTime > MAX_RECORD_MS) break
                if (now - lastChangeTime > SILENCE_TIMEOUT_MS) break
                if (runCatching { engine.isEndpoint(stream) }.getOrDefault(false)) break
            }
        } catch (_: Exception) {
            // fall through to finishing the stream; a failure here just means
            // whatever was heard so far is all we commit
        } finally {
            try {
                audioRecord.stop()
            } catch (_: Exception) {
            }
            audioRecord.release()
        }
        finalText = runCatching { engine.finish(stream) }.getOrDefault("")
        // v1.0.2 opt: the stream holds native decoder state — release it after
        // the final result, it is never reused. Then mark the engine free, so a
        // release requested during the recording can go ahead.
        runCatching { stream.release() }
        engineInUse = false
        if (finalText.isEmpty()) finalText = lastPartial
        val text = finalText
        mainHandler.post {
            state = State.IDLE
            releaseEngineIfPending()
            val ic = ime?.currentInputConnection
            if (text.isNotEmpty()) {
                ic?.commitText(text, 1)
                Haptics.success()
            } else {
                ic?.finishComposingText()
                ime?.let { toast(it, R.string.voice_not_heard) }
                Haptics.error()
            }
        }
    }

    private fun finishWithError(messageRes: Int) {
        mainHandler.post {
            state = State.IDLE
            releaseEngineIfPending()
            imeRef?.get()?.let { toast(it, messageRes) }
            Haptics.error()
        }
    }

    private fun toast(latinIME: LatinIME, messageRes: Int) {
        Toast.makeText(latinIME.applicationContext, messageRes, Toast.LENGTH_SHORT).show()
    }
}
