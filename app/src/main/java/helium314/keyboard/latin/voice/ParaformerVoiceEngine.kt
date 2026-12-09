// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import java.io.File

/**
 * Non-streaming offline speech recognition, backed by Sherpa-ONNX 2.0.1
 * (Apache-2.0, `sherpa-onnx-2.0.1.aar`, onnxruntime 1.28.2) and the built-in
 * Paraformer small Chinese+English int8 model
 * (sherpa-onnx-paraformer-zh-small-2024-03-09, ~78 MB).
 *
 * Unlike the streaming Zipformer engine ([SherpaVoiceEngine]), Paraformer
 * small is NOT streaming: it decodes a whole utterance at once, after the
 * user finishes speaking. [recognize] takes the complete 16 kHz mono audio
 * and returns the text; there are no partial results while recording.
 *
 * API signatures verified against the 2.0.1 AAR with javap (v1.0.8):
 * OfflineRecognizer(AssetManager, OfflineRecognizerConfig),
 * OfflineRecognizerConfig(featConfig, modelConfig) with the rest defaulted
 * (decodingMethod "greedy_search"), OfflineModelConfig(paraformer, tokens,
 * numThreads, modelingUnit), OfflineParaformerModelConfig(model),
 * OfflineStream.acceptWaveform(float[], sampleRate) / release(),
 * OfflineRecognizer.decode(stream) / getResult(stream).text / release().
 * The model config values match the effective config sherpa prints for this
 * model (feat 16 kHz / 80 dim, num_threads 2, modeling_unit "cjkchar").
 *
 * The model is bundled in the APK (CI downloads the official tarball, checks
 * sha256 and extracts model.int8.onnx + tokens.txt into assets/voice-model;
 * see app/build.gradle.kts downloadParaformerModel). [prepareModelFromAssets]
 * copies it into the app's private files dir on first use, like the old
 * streaming engine did for its model. All recognizer calls must happen on
 * one single background thread (the caller, OfflineVoiceInput, owns it).
 * Audio is 16 kHz mono; nothing ever leaves the phone.
 */
class ParaformerVoiceEngine private constructor(
    private val recognizer: OfflineRecognizer,
) {
    companion object {
        const val MODEL_FILE = "model.int8.onnx"
        const val TOKENS_FILE = "tokens.txt"
        private const val ASSETS_MODEL_DIR = "voice-model"

        /** True when both model files are in [dir] (the app's private files dir). */
        fun isModelInstalled(dir: File): Boolean =
            File(dir, MODEL_FILE).isFile && File(dir, TOKENS_FILE).isFile

        /**
         * Copy the built-in model from APK assets into the private files dir,
         * on the calling thread (call from a background thread: ~78 MB).
         * Returns true when the model is installed afterwards. No-op true
         * when it is already installed; false when assets hold no model.
         *
         * [onProgress] reports 0..1 while copying (per file when the asset
         * sizes are unknown); [isCancelled] is polled between chunks, and a
         * cancelled or failed copy leaves no partial files behind.
         */
        fun prepareModelFromAssets(
            context: Context,
            onProgress: ((Float) -> Unit)? = null,
            isCancelled: (() -> Boolean)? = null,
        ): Boolean {
            val dir = File(context.filesDir, VoiceModels.BUILTIN_DIR_NAME)
            if (isModelInstalled(dir)) {
                onProgress?.invoke(1f)
                return true
            }
            val assets: AssetManager = context.assets
            val names = try {
                assets.list(ASSETS_MODEL_DIR)?.toSet() ?: emptySet()
            } catch (_: Exception) {
                return false
            }
            if (MODEL_FILE !in names || TOKENS_FILE !in names) return false
            dir.mkdirs()
            val files = listOf(MODEL_FILE, TOKENS_FILE)
            // total size for a real percentage; asset lengths are unknown for
            // compressed assets, then fall back to per-file fractions
            val total = files.sumOf { name ->
                runCatching { assets.openFd("$ASSETS_MODEL_DIR/$name").length }.getOrDefault(0L)
            }
            var copied = 0L
            fun cleanupPartial() {
                dir.listFiles()?.forEach { it.delete() }
            }
            return try {
                files.forEachIndexed { index, name ->
                    if (isCancelled?.invoke() == true) {
                        cleanupPartial()
                        return false
                    }
                    assets.open("$ASSETS_MODEL_DIR/$name").use { input ->
                        File(dir, name).outputStream().use { output ->
                            // v1.0.9-opt: 64 KB chunks (same as the download
                            // center) instead of 8 KB — ~8x fewer read/write
                            // syscalls on the ~78 MB first-use copy; the
                            // cancel check still runs after every chunk.
                            val buffer = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                copied += read
                                if (total > 0) onProgress?.invoke((copied.toFloat() / total).coerceIn(0f, 1f))
                                if (isCancelled?.invoke() == true) {
                                    cleanupPartial()
                                    return false
                                }
                            }
                        }
                    }
                    if (total <= 0) onProgress?.invoke((index + 1).toFloat() / files.size)
                }
                val ready = isModelInstalled(dir)
                if (ready) onProgress?.invoke(1f)
                if (!ready) cleanupPartial()
                ready
            } catch (_: Exception) {
                cleanupPartial()
                false
            }
        }

        /** Create a recognizer for the model in [dir], or null when it fails. */
        fun create(context: Context, dir: File): ParaformerVoiceEngine? {
            if (!isModelInstalled(dir)) return null
            return try {
                val featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80)
                val modelConfig = OfflineModelConfig(
                    paraformer = OfflineParaformerModelConfig(
                        model = File(dir, MODEL_FILE).absolutePath,
                    ),
                    tokens = File(dir, TOKENS_FILE).absolutePath,
                    numThreads = 2,
                    modelingUnit = "cjkchar",
                )
                val config = OfflineRecognizerConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                )
                ParaformerVoiceEngine(OfflineRecognizer(context.assets, config))
            } catch (_: Exception) {
                null
            }
        }
    }

    /**
     * Decode one whole utterance: [samples] is the complete 16 kHz mono
     * recording. Returns the recognized text (may be empty when nothing was
     * heard). Runs on the calling thread; a 60 s utterance takes a few
     * seconds on a phone, so call it off the main thread.
     */
    fun recognize(samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            stream.acceptWaveform(samples, 16000)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } catch (_: Exception) {
            ""
        } finally {
            runCatching { stream.release() }
        }
    }

    fun release() {
        try {
            recognizer.release()
        } catch (_: Exception) {
            // best effort; the native side is already gone in the worst case
        }
    }
}
