// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineParaformerModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineZipformer2CtcModelConfig
import helium314.keyboard.latin.utils.Log
import java.io.File

/**
 * Streaming offline speech recognition, backed by Sherpa-ONNX 2.0.1
 * (Apache-2.0, `sherpa-onnx-2.0.1.aar`, onnxruntime 1.28.2).
 *
 * This engine runs the *downloadable* streaming models (see [VoiceModels]):
 * the streaming Paraformer bilingual (OnlineParaformerModelConfig, encoder +
 * decoder) and the streaming Zipformer small CTC Chinese int8
 * (OnlineZipformer2CtcModelConfig). The model dir is passed in — each model
 * lives in its own dir under the app's private files dir, placed there by
 * the download center ([VoiceModelDownloader]). Nothing here is bundled in
 * the APK, and the Zipformer model in particular is never bundled: its
 * package carries no license file and its redistribution terms are
 * unconfirmed (see v1.0.1 checkpoint).
 *
 * The built-in non-streaming Paraformer small model has its own engine,
 * [ParaformerVoiceEngine] (OfflineRecognizer), including the assets-copy
 * path that used to live here.
 *
 * All recognizer calls must happen on one single background thread (the
 * caller, OfflineVoiceInput, owns that thread). Audio is 16 kHz mono.
 */
class SherpaVoiceEngine private constructor(
    private val recognizer: OnlineRecognizer,
) {
    companion object {
        private const val TAG = "SherpaVoiceEngine"
        private const val ZIPFORMER_MODEL_FILE = "model.int8.onnx"
        private const val TOKENS_FILE = "tokens.txt"
        private const val BPE_FILE = "bbpe.model"
        private const val PARAFORMER_ENCODER_FILE = "encoder.int8.onnx"
        private const val PARAFORMER_DECODER_FILE = "decoder.int8.onnx"

        /** True when all files of [descriptor] are in its private dir. */
        fun isModelInstalled(context: Context, descriptor: VoiceModels.Descriptor): Boolean =
            VoiceModels.isInstalled(context, descriptor)

        /** Create a recognizer for the installed model [descriptor], or null when it fails. */
        fun create(context: Context, descriptor: VoiceModels.Descriptor): SherpaVoiceEngine? {
            val dir = VoiceModels.dir(context, descriptor)
            if (!VoiceModels.isInstalled(context, descriptor)) return null
            return try {
                val featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80)
                val modelConfig = when (descriptor.id) {
                    VoiceModels.STREAMING_PARAFORMER_ID -> OnlineModelConfig(
                        paraformer = OnlineParaformerModelConfig(
                            encoder = File(dir, PARAFORMER_ENCODER_FILE).absolutePath,
                            decoder = File(dir, PARAFORMER_DECODER_FILE).absolutePath,
                        ),
                        tokens = File(dir, TOKENS_FILE).absolutePath,
                        numThreads = 2,
                        modelingUnit = "cjkchar",
                    )
                    // STREAMING_ZIPFORMER_ID (and any future Zipformer CTC model).
                    else -> OnlineModelConfig(
                        zipformer2Ctc = OnlineZipformer2CtcModelConfig(
                            model = File(dir, ZIPFORMER_MODEL_FILE).absolutePath,
                        ),
                        tokens = File(dir, TOKENS_FILE).absolutePath,
                        numThreads = 2,
                        modelingUnit = "cjkchar",
                        bpeVocab = File(dir, BPE_FILE).absolutePath,
                    )
                }
                val config = OnlineRecognizerConfig(
                    featConfig = featConfig,
                    modelConfig = modelConfig,
                )
                // sherpa-onnx #2562: absolute paths in filesDir + non-null assetManager
                // makes native ReadFile call AAssetManager_open on an absolute path,
                // which always returns NULL and ends in exit(-1). Pass null here.
                SherpaVoiceEngine(OnlineRecognizer(null, config))
            } catch (t: Throwable) {
                // v1.0.9 crash fix: creating the recognizer loads up to
                // 237 MB of model (streaming Paraformer encoder + decoder)
                // and can fail with an Error (OutOfMemoryError,
                // UnsatisfiedLinkError), not just an Exception — catching
                // only Exception let those crash the IME. Log the state
                // (which model, which files are present) for diagnosis.
                val present = descriptor.files.joinToString(",") { name ->
                    val f = File(dir, name)
                    "$name=${if (f.isFile) f.length() else "missing"}"
                }
                Log.e(TAG, "create recognizer failed (model=${descriptor.id}, dir=$dir, files: $present)", t)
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
        } catch (_: Throwable) {
            // best effort; the native side is already gone in the worst case
        }
    }
}
