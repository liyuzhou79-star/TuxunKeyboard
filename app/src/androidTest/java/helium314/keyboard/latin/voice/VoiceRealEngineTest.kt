// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import helium314.keyboard.latin.BuildConfig
import java.io.File
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Voice end-to-end test (v1.0.47) — REAL sherpa-onnx engine + REAL wav on an
 * x86_64 emulator. No fakes: no `recognizeOverride`, no silence, no synthetic
 * noise. The wav files (tarball `test_wavs/0.wav` + `1.wav`, real recorded
 * speech) ride in the TEST apk's assets only — never in the repo, never in
 * the shipping APK (see app/build.gradle.kts `copyVoiceTestWav`).
 *
 * v1.0.47: T2 also writes the diagnostic markers (`creating-engine` /
 * `engine-created`) to no_backup/voice-diagnostic.log around engine
 * creation, so run_e2e.sh can assert the file's last line even if the
 * process dies inside the recognizer.
 *
 * Runs on the `runTests` variant with `-PvoiceTestX86` (test-only x86_64
 * ABI; shipping builds stay arm64-v8a). Requires the emulator workflow
 * `.github/workflows/voice-e2e-test.yml` — never run under Robolectric
 * (the Bionic arm64 .so cannot load on a glibc JVM; see design card §2(a)).
 *
 * Three tests, in this order — T2 LAST and ALONE (see its header):
 * - T1 [controlNullAssetManagerDecodes]: direct sherpa, assetManager=null,
 *   absolute model paths. Green = the x86_64 engine + model + wav can
 *   produce text on Android at all.
 * - T3a [appEngineDecodes]: the app's own path — prepareModelFromAssets →
 *   ParaformerVoiceEngine.create → recognize(wav). Green = the app's engine
 *   wrapper produces text on Android.
 * - T2 [appShapeDecodes]: direct sherpa, assetManager=null — the exact
 *   call shape the app uses since v1.0.46 (absolute paths + null
 *   assetManager; H1 fix, sherpa-onnx #2562). Pass = it returns with text;
 *   death in engine creation = fail (the H1 signature: three absolute-path
 *   warnings + `Read binary file: Load ... failed` FATAL, then `_Exit(-1)`).
 *   Before v1.0.46 this test was `appShapeDiesOrDecodes` with
 *   assetManager=assets, and death was the H1-confirmed signal.
 *
 * "Decodes" means the trimmed text is non-empty and >= 10 characters
 * (design card §6.2: 0.wav is ~7 s of speech, official expectation 30
 * chars; an empty string or a one-char leftover is not "decodes"). The
 * official expected text is logged for a human to compare — never
 * hard-asserted as an exact match (cross-ORT builds may differ by one
 * character; the sherpa docs themselves show "楼缸" vs "楼高" between
 * the small and large int8 models).
 *
 * Every stage prints a `VOICE145` logcat line (`VOICE145 <test> <stage>
 * <ms> last=<stage>`); the workflow greps logcat for them.
 */
@RunWith(AndroidJUnit4::class)
class VoiceRealEngineTest {
    companion object {
        private const val TAG = "VOICE145"
        private const val MIN_CHARS = VoiceTestUtil.MIN_CHARS
        private const val SAMPLE_RATE = VoiceTestUtil.SAMPLE_RATE

        private val appContext: Context
            get() = ApplicationProvider.getApplicationContext()

        private fun log(test: String, stage: String, ms: Long, last: String = stage) {
            Log.i(TAG, "VOICE145 $test $stage ${ms}ms last=$last")
        }

        /** Copies the bundled model from APK assets into filesDir (once per class). */
        @BeforeClass
        @JvmStatic
        fun ensureModelInstalled() {
            val ctx = appContext
            val dir = File(ctx.filesDir, VoiceModels.BUILTIN_DIR_NAME)
            if (ParaformerVoiceEngine.isModelInstalled(dir)) {
                Log.i(TAG, "VOICE145 setup model already installed dir=$dir")
                return
            }
            val t0 = SystemClock.elapsedRealtime()
            val ok = ParaformerVoiceEngine.prepareModelFromAssets(ctx)
            val ms = SystemClock.elapsedRealtime() - t0
            log("setup", "prepare-copy", ms, if (ok) "prepare-copy" else "failed-at=prepare-copy")
            assertTrue(ok, "prepareModelFromAssets failed — model not installed in $dir")
            assertTrue(
                ParaformerVoiceEngine.isModelInstalled(dir),
                "model files present but size check failed in $dir",
            )
        }

        private fun modelDir(): File = File(appContext.filesDir, VoiceModels.BUILTIN_DIR_NAME)

        /**
         * Rebuilds the recognizer config the way ParaformerVoiceEngine.create
         * does (feat 16 kHz / 80 dim, numThreads 2, modelingUnit cjkchar,
         * decodingMethod defaults to greedy_search) — absolute model paths in
         * filesDir. Production code is untouched; this is a copy for the
         * direct-sherpa probes (T1/T2).
         */
        private fun buildConfig(dir: File): OfflineRecognizerConfig {
            return OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 80),
                modelConfig = OfflineModelConfig(
                    paraformer = OfflineParaformerModelConfig(
                        model = File(dir, ParaformerVoiceEngine.MODEL_FILE).absolutePath,
                    ),
                    tokens = File(dir, ParaformerVoiceEngine.TOKENS_FILE).absolutePath,
                    numThreads = 2,
                    modelingUnit = "cjkchar",
                ),
            )
        }
    }

    /** T1 — control: direct sherpa, assetManager=null, absolute paths. */
    @Test(timeout = 120_000)
    fun controlNullAssetManagerDecodes() {
        val dir = modelDir()
        val t0 = SystemClock.elapsedRealtime()
        val recognizer = OfflineRecognizer(assetManager = null, config = buildConfig(dir))
        log("controlNullAssetManagerDecodes", "engine-create", SystemClock.elapsedRealtime() - t0)
        try {
            for (wav in VoiceTestUtil.WAVS) {
                val samples = VoiceTestUtil.readWav(wav)
                Log.i(TAG, "VOICE145 controlNullAssetManagerDecodes wav=$wav samples=${samples.size} duration=${samples.size / SAMPLE_RATE.toFloat()}s")
                val d0 = SystemClock.elapsedRealtime()
                val stream = recognizer.createStream()
                try {
                    stream.acceptWaveform(samples, SAMPLE_RATE)
                    recognizer.decode(stream)
                    val text = recognizer.getResult(stream).text.trim()
                    log("controlNullAssetManagerDecodes", "decode", SystemClock.elapsedRealtime() - d0)
                    Log.i(TAG, "VOICE145 controlNullAssetManagerDecodes wav=$wav text=$text")
                    VoiceTestUtil.EXPECTED[wav]?.let {
                        Log.i(TAG, "VOICE145 controlNullAssetManagerDecodes wav=$wav expected=$it (human reference only)")
                    }
                    assertTrue(
                        text.length >= MIN_CHARS,
                        "$wav decoded only ${text.length} chars (min $MIN_CHARS): '$text'",
                    )
                } finally {
                    stream.release()
                }
            }
            log("controlNullAssetManagerDecodes", "done", SystemClock.elapsedRealtime() - t0, "done")
        } finally {
            recognizer.release()
        }
    }

    /**
     * T2 — discrimination: direct sherpa, assetManager=null, absolute
     * paths — the exact call shape the app uses since the v1.0.46 H1 fix
     * (sherpa-onnx #2562). RUN LAST, ALONE:
     * `./gradlew connectedRunTestsAndroidTest --tests
     * "*VoiceRealEngineTest.appShapeDecodes*"`.
     *
     * Pass = engine creation returns and 0.wav decodes (>= MIN_CHARS).
     * If the process `_Exit(-1)`s inside engine creation (three
     * absolute-path warnings + `Read binary file: Load ... failed` FATAL
     * in logcat), the fix did not take and the test fails.
     */
    @Test(timeout = 120_000)
    fun appShapeDecodes() {
        val dir = modelDir()
        val t0 = SystemClock.elapsedRealtime()
        Log.i(TAG, "VOICE145 appShapeDecodes creating engine with assetManager=null (app call shape)")
        // v1.0.47: diagnostic evidence — the same two markers the app writes
        // around engine creation, so a death inside the recognizer still
        // leaves a trace in no_backup/voice-diagnostic.log (run_e2e.sh
        // asserts its last line is creating-engine or engine-created).
        val diagLog = VoiceDiagnosticLog(
            File(appContext.noBackupFilesDir, VoiceDiagnosticLog.FILE_NAME),
            "[${BuildConfig.VERSION_NAME}/${BuildConfig.VERSION_CODE}]",
        )
        diagLog.write("creating-engine", "model=${VoiceModels.BUILTIN_ID} dir=${VoiceModels.BUILTIN_DIR_NAME}")
        val recognizer = OfflineRecognizer(assetManager = null, config = buildConfig(dir))
        diagLog.write("engine-created", "model=${VoiceModels.BUILTIN_ID} ms=${SystemClock.elapsedRealtime() - t0}")
        log("appShapeDecodes", "engine-create", SystemClock.elapsedRealtime() - t0)
        try {
            val samples = VoiceTestUtil.readWav("0.wav")
            val d0 = SystemClock.elapsedRealtime()
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, SAMPLE_RATE)
                recognizer.decode(stream)
                val text = recognizer.getResult(stream).text.trim()
                log("appShapeDecodes", "decode", SystemClock.elapsedRealtime() - d0)
                Log.i(TAG, "VOICE145 appShapeDecodes DECODED wav=0.wav text=$text")
                assertTrue(
                    text.length >= MIN_CHARS,
                    "decoded only ${text.length} chars: '$text'",
                )
            } finally {
                stream.release()
            }
            log("appShapeDecodes", "done", SystemClock.elapsedRealtime() - t0, "done")
            // v1.0.47: leave the diagnostic tail in logcat too — if the file
            // cannot be pulled, the script can still read this line.
            val diagTail = VoiceDiagnosticLog.lastLines(
                File(appContext.noBackupFilesDir, VoiceDiagnosticLog.FILE_NAME),
                File(appContext.noBackupFilesDir, VoiceDiagnosticLog.ROTATED_FILE_NAME),
                1,
            )
            Log.i(TAG, "VOICE147 appShapeDecodes diagnostic-last=$diagTail")
        } finally {
            recognizer.release()
        }
    }

    /** T3a — the app's own path: prepare → ParaformerVoiceEngine.create → recognize. */
    @Test(timeout = 120_000)
    fun appEngineDecodes() {
        val dir = modelDir()
        val p0 = SystemClock.elapsedRealtime()
        assertTrue(
            ParaformerVoiceEngine.prepareModelFromAssets(appContext),
            "prepareModelFromAssets failed in $dir",
        )
        log("appEngineDecodes", "prepare-copy", SystemClock.elapsedRealtime() - p0)
        val t0 = SystemClock.elapsedRealtime()
        val engine = ParaformerVoiceEngine.create(appContext, dir)
        log("appEngineDecodes", "engine-create", SystemClock.elapsedRealtime() - t0)
        assertNotNull(engine, "ParaformerVoiceEngine.create returned null (dir=$dir)")
        try {
            for (wav in VoiceTestUtil.WAVS) {
                val samples = VoiceTestUtil.readWav(wav)
                Log.i(TAG, "VOICE145 appEngineDecodes wav=$wav samples=${samples.size} duration=${samples.size / SAMPLE_RATE.toFloat()}s")
                val d0 = SystemClock.elapsedRealtime()
                val text = engine.recognize(samples).trim()
                log("appEngineDecodes", "decode", SystemClock.elapsedRealtime() - d0)
                Log.i(TAG, "VOICE145 appEngineDecodes wav=$wav text=$text")
                VoiceTestUtil.EXPECTED[wav]?.let {
                    Log.i(TAG, "VOICE145 appEngineDecodes wav=$wav expected=$it (human reference only)")
                }
                assertTrue(
                    text.length >= MIN_CHARS,
                    "$wav decoded only ${text.length} chars (min $MIN_CHARS): '$text'",
                )
            }
            log("appEngineDecodes", "done", SystemClock.elapsedRealtime() - t0, "done")
        } finally {
            engine.release()
        }
    }
}
