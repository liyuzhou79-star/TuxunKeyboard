// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.content.res.AssetManager
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import helium314.keyboard.latin.utils.Log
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
        private const val TAG = "ParaformerVoiceEngine"

        /**
         * Exact sizes of the bundled model files, verified against the
         * official sherpa-onnx-paraformer-zh-small-2024-03-09 tarball
         * (v1.0.8: model.int8.onnx 81,828,675 bytes, tokens.txt 75,352
         * bytes). Bump these together with the model if it is ever
         * replaced: [isModelInstalled] is a size check, so stale sizes
         * would report the model as not installed.
         */
        const val MODEL_FILE_SIZE = 81_828_675L
        const val TOKENS_FILE_SIZE = 75_352L

        /** Serializes assets-copy runs: two prepares (e.g. an old one still copying when the IME is recreated) must not write the same files at once. */
        private val prepareLock = Any()

        /**
         * True when both model files are in [dir] (the app's private files dir)
         * with their exact expected sizes. v1.0.8 only checked existence, so
         * a copy interrupted by the process dying mid-copy (IME killed while
         * copying 82 MB) left partial files behind that counted as
         * "installed" forever — every later voice tap then failed in the
         * recognizer instead of re-copying. A truncated file never counts now.
         */
        fun isModelInstalled(dir: File): Boolean =
            File(dir, MODEL_FILE).let { it.isFile && it.length() == MODEL_FILE_SIZE } &&
                File(dir, TOKENS_FILE).let { it.isFile && it.length() == TOKENS_FILE_SIZE }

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
            // Two prepares must never write the same files at once (an old
            // prepare can still be copying when the IME is recreated and a
            // new voice tap starts another one). The second caller waits,
            // then sees the finished, size-verified install above.
            synchronized(prepareLock) {
                return prepareModelFromAssetsLocked(context, dir, onProgress, isCancelled)
            }
        }

        private fun prepareModelFromAssetsLocked(
            context: Context,
            dir: File,
            onProgress: ((Float) -> Unit)? = null,
            isCancelled: (() -> Boolean)? = null,
        ): Boolean {
            // Re-check inside the lock: another prepare may have finished while this one waited.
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
            // Expected size per file, from the asset itself when known
            // (openFd length), else from the pinned sizes above. A copy
            // whose bytes do not add up is not installed, never renamed.
            fun expectedSize(name: String): Long {
                val assetSize = runCatching { assets.openFd("$ASSETS_MODEL_DIR/$name").length }.getOrDefault(0L)
                if (assetSize > 0) return assetSize
                return if (name == MODEL_FILE) MODEL_FILE_SIZE else TOKENS_FILE_SIZE
            }
            var copied = 0L
            // Files are copied to a temp name first and only renamed into
            // place once complete and size-verified: if the process dies
            // mid-copy, the finished files are either the old complete ones
            // or absent — never a partial file that looks installed.
            fun tempFile(name: String) = File(dir, "$name.tmp")
            fun cleanupTemp() {
                files.forEach { tempFile(it).delete() }
            }
            return try {
                files.forEachIndexed { index, name ->
                    if (isCancelled?.invoke() == true) {
                        cleanupTemp()
                        return false
                    }
                    val tmp = tempFile(name)
                    tmp.delete()
                    assets.open("$ASSETS_MODEL_DIR/$name").use { input ->
                        tmp.outputStream().use { output ->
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
                                    cleanupTemp()
                                    return false
                                }
                            }
                        }
                    }
                    if (total <= 0) onProgress?.invoke((index + 1).toFloat() / files.size)
                    if (tmp.length() != expectedSize(name)) {
                        Log.e(TAG, "assets copy size mismatch for $name: got ${tmp.length()}, expected ${expectedSize(name)}")
                        cleanupTemp()
                        return false
                    }
                    if (!tmp.renameTo(File(dir, name))) {
                        tmp.copyTo(File(dir, name), overwrite = true)
                        tmp.delete()
                    }
                }
                val ready = isModelInstalled(dir)
                if (ready) onProgress?.invoke(1f)
                if (!ready) {
                    Log.e(TAG, "assets copy finished but model not installed (dir=$dir)")
                    cleanupTemp()
                }
                ready
            } catch (t: Throwable) {
                // v1.0.9 crash fix: an Error (e.g. OutOfMemoryError while
                // copying 82 MB) must not kill the preparing thread without
                // a trace, or the voice key sticks in PREPARING. Log it
                // (state: which file, how far) and report not-ready.
                Log.e(TAG, "assets copy failed (dir=$dir, copied=$copied bytes)", t)
                cleanupTemp()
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
                // sherpa-onnx #2562: absolute paths in filesDir + non-null assetManager
                // makes native ReadFile call AAssetManager_open on an absolute path,
                // which always returns NULL and ends in exit(-1). Pass null here.
                ParaformerVoiceEngine(OfflineRecognizer(null, config))
            } catch (t: Throwable) {
                // v1.0.9 crash fix: loading the 82 MB model can fail with an
                // Error, not just an Exception (OutOfMemoryError, or
                // UnsatisfiedLinkError if the native library failed to load)
                // — catching only Exception let those crash the IME. Log the
                // state (model dir, file sizes) so a repeat report is diagnosable.
                val modelSize = runCatching { File(dir, MODEL_FILE).length() }.getOrDefault(-1L)
                val tokensSize = runCatching { File(dir, TOKENS_FILE).length() }.getOrDefault(-1L)
                Log.e(TAG, "create recognizer failed (dir=$dir, modelBytes=$modelSize, tokensBytes=$tokensSize)", t)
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
        return try {
            val stream = recognizer.createStream()
            try {
                stream.acceptWaveform(samples, 16000)
                recognizer.decode(stream)
                recognizer.getResult(stream).text.trim()
            } finally {
                runCatching { stream.release() }
            }
        } catch (t: Throwable) {
            // v1.0.9 crash fix: decode can fail with an Error (e.g.
            // OutOfMemoryError on a long utterance) — catching only
            // Exception let it kill the recording thread and stick the
            // voice key in RECOGNIZING. Log the state (utterance length).
            Log.e(TAG, "recognize failed (samples=${samples.size})", t)
            ""
        }
    }

    fun release() {
        try {
            recognizer.release()
        } catch (_: Throwable) {
            // best effort; the native side is already gone in the worst case
        }
    }
}
