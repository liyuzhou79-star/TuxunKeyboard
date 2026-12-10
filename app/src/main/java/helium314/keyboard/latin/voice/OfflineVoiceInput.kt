// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import helium314.keyboard.latin.BuildConfig
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import helium314.keyboard.latin.permissions.PermissionsUtil
import helium314.keyboard.latin.utils.Haptics
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlin.math.sqrt

/**
 * Entry point for the voice key: built-in offline voice input.
 *
 * The active model comes from [VoiceModels] (default: the built-in Paraformer
 * small model). Two recognition paths:
 *
 * - OFFLINE (built-in Paraformer small, non-streaming): tap the mic to start
 *   recording, tap again to stop (or 3 s of silence, or the 60 s cap); the
 *   whole utterance is then decoded at once and the text committed. There
 *   are no partial results while recording — Paraformer small only decodes
 *   complete audio. Silence is measured from the audio level (RMS), not
 *   from partial-text changes.
 * - ONLINE (downloadable streaming models: streaming Paraformer bilingual,
 *   streaming Zipformer small CTC): the v1.0.1 loop — partial results show
 *   as composing text live, the final result is committed, the endpoint
 *   detector can stop recording early.
 *
 * State machine: tap the mic to start listening, tap again to stop; while
 * the offline model is decoding (RECOGNIZING) a tap does nothing. Silence
 * for a few seconds, or the endpoint detector (streaming only), stops
 * recording automatically.
 *
 * Where the model stands (v1.0.8): the built-in Paraformer small model IS
 * bundled now (CI downloads the official tarball, checks sha256 and extracts
 * it into assets/voice-model). Recognition runs fully on-device; no audio is
 * ever recorded except while the user is holding a recording, and no audio
 * is ever uploaded. The download center (VoiceModel screen) is the only
 * place that uses the network, only when the user taps download.
 */
object OfflineVoiceInput {
    private const val TAG = "OfflineVoiceInput"
    private const val SAMPLE_RATE = 16000
    private const val SILENCE_TIMEOUT_MS = 3000L
    private const val MAX_RECORD_MS = 60_000L
    // RMS (0..1 of full scale) above this counts as speech for the offline
    // silence timeout. Normal speech at the phone mic is far above it;
    // a quiet room sits well below it.
    private const val SPEECH_RMS_THRESHOLD = 0.01f

    private enum class State { IDLE, PREPARING, RECORDING, RECOGNIZING }

    @Volatile
    private var state = State.IDLE
    @Volatile
    private var permissionPending = false
    private val stopRequested = AtomicBoolean(false)
    private var onlineEngine: SherpaVoiceEngine? = null
    private var onlineModelId: String? = null
    private var offlineEngine: ParaformerVoiceEngine? = null
    private var offlineModelId: String? = null
    // True while the recording thread is using a cached engine; a release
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
    // 鯨魚鍵盤 v1.0.20-3: 在 IME 退下期間識別出的文字——不丟，LatinIME 下次 onStartInput
    // 時自動提交進輸入框（見 consumePendingText）。
    @Volatile
    private var pendingText: String? = null

    // 鯨魚鍵盤 v1.0.47: 語音階段落盤——每一步先寫進
    // no_backup/voice-diagnostic.log 再往下走，每步 fsync；native 崩死
    // 進程，檔案還在，最後一行就是死在哪一步的證據。只記階段、模型、
    // 字數、耗時、錯誤類名，絕不記辨識出的文字。寫入器本身永不拋，
    // 診斷絕不能拖垮語音。
    @Volatile
    private var diagnosticLog: VoiceDiagnosticLog? = null
    @Volatile
    private var diagContext: Context? = null
    // 錄音開始的時間（startRecording），供 recording-stopped 的 ms 用；
    // 假音訊路不走錄音迴圈，也能報出真耗時。
    @Volatile
    private var recordingStartMs = 0L

    @VisibleForTesting
    internal var diagnosticLogOverride: VoiceDiagnosticLog? = null

    private fun diag(context: Context): VoiceDiagnosticLog {
        diagnosticLogOverride?.let { return it }
        var log = diagnosticLog
        if (log == null) {
            log = VoiceDiagnosticLog(
                File(context.noBackupFilesDir, VoiceDiagnosticLog.FILE_NAME),
                "[${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}]",
            )
            diagnosticLog = log
        }
        return log
    }

    // 鯨魚鍵盤 v1.0.25-6: 測試縫（只供單測用，平時全是 null，生產行為一行不改）。
    // 沒有真麥克風／真 ONNX 引擎的 CI 環境測不了錄音硬體，但能測整條接線：
    // 麥克風鍵 → 狀態機 → 錄音 → 辨識回調 → 提交進輸入框。假音訊代替
    // AudioRecord，假辨識代替 Paraformer 引擎，兩個回調讓測試能等到流程
    // 的關鍵點（錄音列出現、辨識完成）。真機上這三個全是 null，走原路。
    @VisibleForTesting
    internal var audioSamplesOverride: FloatArray? = null
    @VisibleForTesting
    internal var recognizeOverride: ((FloatArray) -> String)? = null
    @VisibleForTesting
    internal var onVoiceRecordingStarted: (() -> Unit)? = null
    @VisibleForTesting
    internal var onRecognitionCompleted: ((String) -> Unit)? = null

    /** Test-only reset: state machine back to IDLE, hooks cleared. Call it before each test. */
    @VisibleForTesting
    internal fun resetForTest() {
        state = State.IDLE
        permissionPending = false
        stopRequested.set(false)
        engineInUse = false
        releasePending = false
        imeDestroyed = false
        pendingText = null
        imeRef = null
        diagnosticLog = null
        diagnosticLogOverride = null
        diagContext = null
        recordingStartMs = 0L
        audioSamplesOverride = null
        recognizeOverride = null
        onVoiceRecordingStarted = null
        onRecognitionCompleted = null
    }

    /** Called from LatinIME when the voice key is pressed. Toggles recording. */
    fun onVoiceKeyPressed(latinIME: LatinIME) {
        when (state) {
            State.RECORDING -> {
                stopRequested.set(true)
            }
            State.PREPARING, State.RECOGNIZING -> {
                // model copy already running / decoding in flight; a tap does nothing
            }
            State.IDLE -> {
                imeRef = WeakReference(latinIME)
                // v1.0.47: session-start —— 按鍵就是一次語音的開始，先寫再走。
                diag(latinIME.applicationContext).write(
                    "session-start",
                    "model=${VoiceModels.getUsable(latinIME.applicationContext)?.id ?: "none"} state=IDLE",
                )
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
     * 鯨魚鍵盤 v1.0.20-3: the IME (re)appeared — refresh the reference and clear the
     * destroyed flag, so a permission result that arrives after the IME hid and
     * came back can still start a recording on the live instance.
     * Called from LatinIME.onStartInputInternal on every input start.
     */
    fun onImeAlive(latinIME: LatinIME) {
        imeRef = WeakReference(latinIME)
        imeDestroyed = false
    }

    /** Text recognized while the IME was hidden; LatinIME commits it on the next input start. */
    fun consumePendingText(): String? {
        val text = pendingText
        pendingText = null
        return text
    }

    /**
     * v1.0.2 opt: release the cached recognizers (native ONNX sessions +
     * models) when the IME is destroyed, instead of holding them for the
     * life of the process. If a recording is using an engine right now the
     * release is deferred — the recording thread releases it when it
     * finishes (see releaseEngineIfPending). The next voice tap simply
     * creates a new engine. A model switch in the VoiceModel screen also
     * calls this so a stale engine is never reused for another model.
     */
    fun releaseEngine() {
        if (state == State.RECORDING || state == State.RECOGNIZING || engineInUse) {
            releasePending = true
            return
        }
        releasePending = false
        onlineEngine?.release()
        onlineEngine = null
        onlineModelId = null
        offlineEngine?.release()
        offlineEngine = null
        offlineModelId = null
    }

    /** Releases the cached engines if a release was requested while one was busy. Runs on the main thread. */
    private fun releaseEngineIfPending() {
        if (!releasePending) return
        releasePending = false
        onlineEngine?.release()
        onlineEngine = null
        onlineModelId = null
        offlineEngine?.release()
        offlineEngine = null
        offlineModelId = null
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
        if (VoiceModels.getUsable(ime) == null) {
            state = State.PREPARING
            toast(ime, R.string.voice_preparing)
            // v1.0.47: prepare-start —— 拷貝 82MB 模型之前先寫。
            diag(ime.applicationContext).write("prepare-start", "model=none")
            thread(name = "voice-model-prepare") {
                // M3E (v1.0.2, S14): preparation runs through VoiceModelDownload
                // so the settings page can show its progress; the no-model
                // outcome is unchanged (the "coming soon" toast below).
                // v1.0.9 crash fix: catch Throwable, not just what prepare()
                // itself catches — an Error here used to kill this thread
                // without posting back, sticking the voice key in PREPARING
                // until the IME restarted. Log the state (which model was
                // usable) so a repeat report is diagnosable.
                val prepareStartMs = System.currentTimeMillis()
                val ready = try {
                    VoiceModelDownload.prepare(ime.applicationContext)
                } catch (t: Throwable) {
                    // v1.0.47: prepare-failed —— 寫在 Log.e 同處。
                    diag(ime.applicationContext).write("prepare-failed", "model=none error=${t.javaClass.simpleName}")
                    Log.e(TAG, "voice model prepare failed", t)
                    false
                }
                // v1.0.47: prepare-done —— 回來就寫，ready=false 也寫。
                diag(ime.applicationContext).write("prepare-done", "ready=$ready ms=${System.currentTimeMillis() - prepareStartMs}")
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
        if (imeDestroyed) {
            // 鯨魚鍵盤 v1.0.20-3: 不再靜默 return——明示用戶再點一次麥克風
            // （下一按會清掉 imeDestroyed 並正常起錄）。
            toast(ime, R.string.voice_recognition_failed)
            return
        }
        if (state == State.RECORDING) return
        val descriptor = VoiceModels.getUsable(ime.applicationContext)
        if (descriptor == null) {
            toast(ime, R.string.voice_offline_coming_toast)
            return
        }
        state = State.RECORDING
        stopRequested.set(false)
        recordingStartMs = System.currentTimeMillis()
        toast(ime, R.string.voice_listening)
        // 鯨魚鍵盤 v1.0.20-3: 錄音列長在輸入法窗口裡（SuggestionStripView），鍵盤保持彈著。
        ime.showVoiceRecording()
        onVoiceRecordingStarted?.invoke()
        // 鯨魚鍵盤 v1.0.27-5: 階段日誌——進程若死在 native 辨識裡，logcat 最後一行
        // 能指出死在哪一段（錄音／建引擎／辨識／提交），不再是黑盒。只記階段和
        // 字數，不記辨識出的文字內容。
        Log.i(TAG, "voice recording started (model=${descriptor.id})")
        // v1.0.47: recording-started —— 與現有 Log.i 同處，並排多寫一行。
        diag(ime.applicationContext).write("recording-started", "model=${descriptor.id}")
        thread(name = "voice-recording") {
            runRecording(ime.applicationContext, descriptor)
        }
    }

    private fun runRecording(appContext: android.content.Context, descriptor: VoiceModels.Descriptor) {
        diagContext = appContext
        // 鯨魚鍵盤 v1.0.25-6: 測試縫——有假音訊時跳過麥克風，直接解碼它。
        val overrideSamples = audioSamplesOverride
        if (overrideSamples != null && descriptor.kind == VoiceModels.Kind.OFFLINE) {
            // v1.0.47: 假音訊不走錄音迴圈，recording-stopped 在這裡補寫，
            // 否則接線測試裡這一步永遠缺席；ms 從 startRecording 起算。
            diag(appContext).write(
                "recording-stopped",
                "model=${descriptor.id} samples=${overrideSamples.size} ms=${System.currentTimeMillis() - recordingStartMs}",
            )
            decodeOfflineSamples(appContext, descriptor, overrideSamples)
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
        } catch (t: Throwable) {
            // v1.0.9 crash fix: an Error (e.g. OutOfMemoryError) used to
            // escape here, killing the recording thread with the state stuck
            // in RECORDING. Log it (state: which model was requested).
            Log.e(TAG, "AudioRecord create failed (model=${descriptor.id})", t)
            // v1.0.47: audiorecord-failed —— 寫在 Log.e 同處。
            diag(appContext).write("audiorecord-failed", "model=${descriptor.id} error=${t.javaClass.simpleName}")
            null
        }
        if (audioRecord == null || audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord?.release()
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        when (descriptor.kind) {
            VoiceModels.Kind.OFFLINE -> runRecordingOffline(appContext, descriptor, audioRecord)
            VoiceModels.Kind.ONLINE -> runRecordingOnline(appContext, descriptor, audioRecord)
        }
    }

    /**
     * Offline path (built-in Paraformer small): record the whole utterance
     * first — this model has no partial results — then decode it at once.
     * Silence is measured from the audio level. The user stops by tapping
     * the mic again; 3 s of silence or the 60 s cap stop automatically.
     */
    private fun runRecordingOffline(
        appContext: android.content.Context,
        descriptor: VoiceModels.Descriptor,
        audioRecord: AudioRecord,
    ) {
        // 鯨魚鍵盤 v1.0.20-3: 先錄音、後建引擎——以前先建 82MB 引擎（冷啟動數秒）才
        // startRecording，開頭的話根本沒錄進去。離線解碼只需要整段錄音，不需要引擎在場。
        val chunks = ArrayList<FloatArray>()
        var totalSamples = 0
        var lastSpeechTime = System.currentTimeMillis()
        val startTime = lastSpeechTime
        try {
            audioRecord.startRecording()
            val shorts = ShortArray(SAMPLE_RATE / 10) // 100 ms per read
            while (!stopRequested.get()) {
                val read = audioRecord.read(shorts, 0, shorts.size)
                if (read < 0) break
                if (read == 0) continue
                val samples = FloatArray(read) { shorts[it] / 32768f }
                chunks.add(samples)
                totalSamples += read
                var sumSq = 0.0
                for (s in samples) sumSq += s * s
                val rms = sqrt(sumSq / read).toFloat()
                if (rms > SPEECH_RMS_THRESHOLD) {
                    lastSpeechTime = System.currentTimeMillis()
                }
                val now = System.currentTimeMillis()
                // 鯨魚鍵盤 v1.0.20-3: 錄音列的秒數／音量條（長在輸入法窗口裡）。
                // 每次取最新的 IME 引用，免得錄音中途 IME 重建後還去碰舊實例。
                val seconds = ((now - startTime) / 1000).toInt()
                mainHandler.post { imeRef?.get()?.updateVoiceRecording(seconds, rms) }
                if (now - startTime > MAX_RECORD_MS) break
                if (now - lastSpeechTime > SILENCE_TIMEOUT_MS) break
            }
        } catch (t: Throwable) {
            // v1.0.9 crash fix: catch Throwable, not just Exception — an
            // Error (e.g. from startRecording) used to escape with the
            // AudioRecord released by the finally below but the state stuck
            // in RECORDING, since nothing posted back. Log the state
            // (how much was heard) and fall through to finishing, so
            // whatever was heard so far is all we decode.
            Log.e(TAG, "offline recording failed (model=${descriptor.id}, samples=$totalSamples)", t)
            // v1.0.47: offline-recording-failed —— 寫在 Log.e 同處。
            diag(appContext).write("offline-recording-failed", "model=${descriptor.id} samples=$totalSamples error=${t.javaClass.simpleName}")
            // fall through to finishing; a failure here just means whatever
            // was heard so far is all we decode
        } finally {
            try {
                audioRecord.stop()
            } catch (_: Throwable) {
            }
            audioRecord.release()
        }
        Log.i(TAG, "voice recording stopped (model=${descriptor.id}, samples=$totalSamples)")
        // v1.0.47: recording-stopped —— 與現有 Log.i 同處。
        diag(appContext).write("recording-stopped", "model=${descriptor.id} samples=$totalSamples ms=${System.currentTimeMillis() - startTime}")
        if (totalSamples == 0) {
            finishWithNoResult()
            return
        }
        // Concatenate the chunks into one utterance and decode it whole.
        val allSamples = FloatArray(totalSamples)
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(allSamples, offset)
            offset += chunk.size
        }
        decodeOfflineSamples(appContext, descriptor, allSamples)
    }

    /**
     * Decode one complete utterance (offline model only). Split out of
     * [runRecordingOffline] so the test hook in [runRecording] can feed
     * canned samples straight here without a microphone.
     */
    private fun decodeOfflineSamples(
        appContext: android.content.Context,
        descriptor: VoiceModels.Descriptor,
        allSamples: FloatArray,
    ) {
        mainHandler.post {
            state = State.RECOGNIZING
            imeRef?.get()?.let {
                toast(it, R.string.voice_recognizing)
                it.showVoiceRecognizing()
            }
        }
        // 鯨魚鍵盤 v1.0.47: creating-engine —— 建引擎之前先寫，死在建引擎裡
        // 檔案最後一行就是它。假辨識路也寫（接線測試要看到同一串步驟）。
        val createStartMs = System.currentTimeMillis()
        diag(appContext).write("creating-engine", "model=${descriptor.id} dir=${descriptor.dirName}")
        // 鯨魚鍵盤 v1.0.25-6: 測試縫——有假辨識時跳過建引擎，直接拿它的結果。
        val text: String
        val override = recognizeOverride
        if (override != null) {
            // 假辨識就是測試替身的引擎：沒有 native 載入，建引擎耗時 0，
            // 但步驟名與真路一致，接線測試才能核對同一串順序。
            diag(appContext).write("engine-created", "model=${descriptor.id} ms=0")
            diag(appContext).write("recognizing", "model=${descriptor.id} samples=${allSamples.size}")
            text = try {
                override.invoke(allSamples)
            } catch (t: Throwable) {
                // 假辨識拋錯：寫下失敗行就停在這裡，不進 finishWithText，
                // 讓檔尾就是這一行（設計卡 §7.2）。只走測試縫，真機走不到。
                diag(appContext).write("offline-recognize-failed", "model=${descriptor.id} error=${t.javaClass.simpleName}")
                return
            }
        } else {
            // 鯨魚鍵盤 v1.0.27-5: 階段日誌（見 startRecording）：建引擎是 native 載入
            // 82MB 模型那一步，死在這裡 logcat 最後一行就是它。
            Log.i(TAG, "voice creating engine (model=${descriptor.id}, dir=${VoiceModels.dir(appContext, descriptor)})")
            val engine = try {
                if (offlineEngine == null || offlineModelId != descriptor.id) {
                    offlineEngine?.release()
                    offlineEngine = ParaformerVoiceEngine.create(appContext, VoiceModels.dir(appContext, descriptor))
                    offlineModelId = descriptor.id
                }
                offlineEngine
            } catch (t: Throwable) {
                // v1.0.9 crash fix: engine creation can fail with an Error
                // (see ParaformerVoiceEngine.create) — log the state (which
                // model, whether a previous engine was cached).
                diag(appContext).write("offline-engine-create-failed", "model=${descriptor.id} error=${t.javaClass.simpleName} hadCached=${offlineEngine != null}")
                Log.e(TAG, "offline engine create failed (model=${descriptor.id}, hadCached=${offlineEngine != null})", t)
                null
            }
            if (engine == null) {
                finishWithError(R.string.voice_recognition_failed)
                return
            }
            // v1.0.47: engine-created —— create 回來非 null 後、recognize 之前。
            diag(appContext).write("engine-created", "model=${descriptor.id} ms=${System.currentTimeMillis() - createStartMs}")
            engineInUse = true
            // v1.0.47: recognizing —— recognize 之前先寫，死在解碼裡檔尾就是它。
            diag(appContext).write("recognizing", "model=${descriptor.id} samples=${allSamples.size}")
            text = try {
                engine.recognize(allSamples)
            } catch (t: Throwable) {
                // v1.0.9 crash fix: recognize() already catches Throwable
                // itself; this is belt-and-braces so an Error can never stick
                // the voice key in RECOGNIZING.
                diag(appContext).write("offline-recognize-failed", "model=${descriptor.id} error=${t.javaClass.simpleName}")
                Log.e(TAG, "offline recognize call failed (model=${descriptor.id}, samples=${allSamples.size})", t)
                ""
            }
            engineInUse = false
        }
        // v1.0.47: recognized —— 與現有 Log.i 同處。
        diag(appContext).write("recognized", "model=${descriptor.id} chars=${text.length}")
        Log.i(TAG, "voice recognized (model=${descriptor.id}, chars=${text.length})")
        finishWithText(text)
    }

    /** Streaming path (downloadable streaming models): the v1.0.1 loop, unchanged in shape. */
    private fun runRecordingOnline(
        appContext: android.content.Context,
        descriptor: VoiceModels.Descriptor,
        audioRecord: AudioRecord,
    ) {
        val ime = imeRef?.get()
        // v1.0.47: creating-engine —— 建引擎之前先寫（串流路同款）。
        val onlineCreateStartMs = System.currentTimeMillis()
        diag(appContext).write("creating-engine", "model=${descriptor.id} dir=${descriptor.dirName}")
        val engine = try {
            if (onlineEngine == null || onlineModelId != descriptor.id) {
                onlineEngine?.release()
                onlineEngine = SherpaVoiceEngine.create(appContext, descriptor)
                onlineModelId = descriptor.id
            }
            onlineEngine
        } catch (t: Throwable) {
            diag(appContext).write("online-engine-create-failed", "model=${descriptor.id} error=${t.javaClass.simpleName} hadCached=${onlineEngine != null}")
            Log.e(TAG, "online engine create failed (model=${descriptor.id}, hadCached=${onlineEngine != null})", t)
            null
        }
        if (engine == null) {
            audioRecord.release()
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        // v1.0.47: engine-created —— create 回來之後、createStream 之前。
        diag(appContext).write("engine-created", "model=${descriptor.id} ms=${System.currentTimeMillis() - onlineCreateStartMs}")
        val stream = try {
            engine.createStream()
        } catch (t: Throwable) {
            diag(appContext).write("online-stream-create-failed", "model=${descriptor.id} error=${t.javaClass.simpleName}")
            Log.e(TAG, "online stream create failed (model=${descriptor.id})", t)
            audioRecord.release()
            finishWithError(R.string.voice_recognition_failed)
            return
        }
        // v1.0.47: stream-created —— createStream 回來後；decode 迴圈太吵不逐次寫。
        diag(appContext).write("stream-created", "model=${descriptor.id}")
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
                var sumSq = 0.0
                for (s in samples) sumSq += s * s
                val rms = sqrt(sumSq / read).toFloat()
                // 鯨魚鍵盤 v1.0.20-3: 錄音列的秒數／音量條（長在輸入法窗口裡）。
                val seconds = ((System.currentTimeMillis() - startTime) / 1000).toInt()
                mainHandler.post { imeRef?.get()?.updateVoiceRecording(seconds, rms) }
                val partial = try {
                    engine.decode(stream, samples)
                } catch (t: Throwable) {
                    diag(appContext).write("online-decode-failed", "model=${descriptor.id} error=${t.javaClass.simpleName}")
                    Log.e(TAG, "online decode failed (model=${descriptor.id})", t)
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
        } catch (t: Throwable) {
            // v1.0.9 crash fix: catch Throwable, not just Exception — an
            // Error used to escape with the state stuck in RECORDING.
            // Log the state and fall through to finishing the stream.
            Log.e(TAG, "online recording failed (model=${descriptor.id})", t)
            diag(appContext).write("online-recording-failed", "model=${descriptor.id} error=${t.javaClass.simpleName}")
            // fall through to finishing the stream; a failure here just means
            // whatever was heard so far is all we commit
        } finally {
            try {
                audioRecord.stop()
            } catch (_: Throwable) {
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
        // v1.0.47: finished —— engine.finish 回來後（已含 lastPartial 兜底）。
        diag(appContext).write("finished", "model=${descriptor.id} chars=${finalText.length}")
        finishWithText(finalText)
    }

    private fun finishWithNoResult() {
        mainHandler.post {
            state = State.IDLE
            releaseEngineIfPending()
            imeRef?.get()?.hideVoiceRecording()
            imeRef?.get()?.let { toast(it, R.string.voice_not_heard) }
            Haptics.error()
        }
    }

    private fun finishWithText(text: String) {
        mainHandler.post {
            state = State.IDLE
            releaseEngineIfPending()
            val ime = imeRef?.get()
            ime?.hideVoiceRecording()
            val ic = ime?.currentInputConnection
            if (text.isNotEmpty()) {
                if (ic != null) {
                    ic.commitText(text, 1)
                    Log.i(TAG, "voice text committed (chars=${text.length})")
                    // v1.0.47: committed —— 與現有 Log.i 同處。
                    diagContext?.let { diag(it).write("committed", "chars=${text.length}") }
                    Haptics.success()
                } else {
                    // 鯨魚鍵盤 v1.0.20-3: IME 退下去了，文字不丟——存起來，LatinIME 下次
                    // onStartInput 時自動提交；同時 Toast 明示，不靜默吞。
                    pendingText = text
                    Log.i(TAG, "voice text pending (chars=${text.length}, no input connection)")
                    // v1.0.47: pending —— 與現有 Log.i 同處。
                    diagContext?.let { diag(it).write("pending", "chars=${text.length}") }
                    ime?.let {
                        Toast.makeText(
                            it.applicationContext,
                            it.getString(R.string.voice_pending_text, text),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    Haptics.success()
                }
            } else {
                ic?.finishComposingText()
                Log.i(TAG, "voice no text recognized")
                // v1.0.47: no-text —— 與現有 Log.i 同處。
                diagContext?.let { diag(it).write("no-text") }
                ime?.let { toast(it, R.string.voice_not_heard) }
                Haptics.error()
            }
            // 鯨魚鍵盤 v1.0.25-6: 測試縫——辨識走完（無論有字沒字）通知測試。
            onRecognitionCompleted?.invoke(text)
        }
    }

    private fun finishWithError(messageRes: Int) {
        mainHandler.post {
            state = State.IDLE
            releaseEngineIfPending()
            imeRef?.get()?.hideVoiceRecording()
            imeRef?.get()?.let { toast(it, messageRes) }
            Haptics.error()
        }
    }

    private fun toast(latinIME: LatinIME, messageRes: Int) {
        Toast.makeText(latinIME.applicationContext, messageRes, Toast.LENGTH_SHORT).show()
    }
}
