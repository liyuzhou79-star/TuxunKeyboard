// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig
import java.io.File

/**
 * Streaming offline speech recognition, backed by Sherpa-ONNX 2.0.1
 * (Apache-2.0, `sherpa-onnx-2.0.1.aar`, onnxruntime 1.28.2) and the streaming
 * Zipformer small CTC Chinese int8 model (25 MB).
 *
 * The model is NOT bundled in the APK yet: the model package published by
 * k2-fsa carries no license file at all (the tarball contains only
 * model.int8.onnx / bbpe.model / tokens.txt / test_wavs), so its redistribution
 * terms are unconfirmed and it must not be shipped inside the app until that
 * is cleared — see OfflineVoiceInput. This class only runs a model that is
 * already present in [MODEL_DIR_NAME] under the app's private files dir
 * (placed there by a future first-run download, or by bundling the model in
 * assets once its license is confirmed — [prepareModelFromAssets] copies it
 * from assets when it is there).
 *
 * All recognizer calls must happen on one single background thread (the
 * caller, OfflineVoiceInput, owns that thread). Audio is 16 kHz mono.
 */
class SherpaVoiceEngine private constructor(
    private val recognizer: OnlineRecognizer,
) {
    companion object {
        const val MODEL_DIR_NAME = "voice-model"
        private const val ASSETS_MODEL_DIR = "voice-model"
        private const val MODEL_FILE = "model.int8.onnx"
        private const val TOKENS_FILE = "tokens.txt"
        private const val BPE_FILE = "bbpe.model"

        /** True when all three model files are in the app's private files dir. */
        fun isModelInstalled(context: Context): Boolean {
            val dir = File(context.filesDir, MODEL_DIR_NAME)
            return File(dir, MODEL_FILE).isFile
                && File(dir, TOKENS_FILE).isFile
                && File(dir, BPE_FILE).isFile
        }

        /**
         * Copy the model from APK assets into the private files dir, on the
         * calling thread (call from a background thread: ~25 MB, about a second).
         * Returns true when the model is installed afterwards. No-op true when it
         * is already installed; false when assets hold no model (the normal case
         * until the model license is cleared and the model is bundled).
         */
        fun prepareModelFromAssets(context: Context): Boolean {
            if (isModelInstalled(context)) return true
            val assets: AssetManager = context.assets
            val names = try {
                assets.list(ASSETS_MODEL_DIR)?.toSet() ?: emptySet()
            } catch (_: Exception) {
                return false
            }
            if (MODEL_FILE !in names || TOKENS_FILE !in names || BPE_FILE !in names) return false
            val dir = File(context.filesDir, MODEL_DIR_NAME).apply { mkdirs() }
            return try {
                for (name in listOf(MODEL_FILE, TOKENS_FILE, BPE_FILE)) {
                    assets.open("$ASSETS_MODEL_DIR/$name").use { input ->
                        File(dir, name).outputStream().use { output -> input.copyTo(output) }
                    }
                }
                isModelInstalled(context)
            } catch (_: Exception) {
                false
            }
        }

        /** Create a recognizer for the installed model, or null when it fails. */
        fun create(context: Context): SherpaVoiceEngine? {
            if (!isModelInstalled(context)) return null
            val dir = File(context.filesDir, MODEL_DIR_NAME)
            return try {
                val featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80)
                val modelConfig = OnlineModelConfig(
                    zipformer2Ctc = OnlineZipformer2CtcModelConfig(
                        model = File(dir, MODEL_FILE).absolutePath,
                    ),
                    tokens = File(dir, TOKENS_FILE).absolutePath,
                    numThreads = 2,
                    modelingUnit = "cjkchar",
                    bpeVocab = File(dir, BPE_FILE).absolutePath,
                )
                val config = OnlineRecognizerConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                )
                SherpaVoiceEngine(OnlineRecognizer(context.assets, config))
            } catch (_: Exception) {
                null
            }
        }
    }

    fun createStream(): OnlineStream = recognizer.createStream()

    /** Feed one chunk of 16 kHz mono samples and decode; returns the current partial text. */
    fun decode(stream: OnlineStream, samples: FloatArray): String {
        stream.acceptWaveform(samples, 16000)
        if (recognizer.isReady(stream)) {
            recognizer.decode(stream)
        }
        return recognizer.getResult(stream).text.trim()
    }

    fun isEndpoint(stream: OnlineStream): Boolean = recognizer.isEndpoint(stream)

    /** End the stream and return the final text (may be empty when nothing was heard). */
    fun finish(stream: OnlineStream): String {
        stream.inputFinished()
        if (recognizer.isReady(stream)) {
            recognizer.decode(stream)
        }
        return recognizer.getResult(stream).text.trim()
    }

    fun release() {
        try {
            recognizer.release()
        } catch (_: Exception) {
            // best effort; the native side is already gone in the worst case
        }
    }
}
