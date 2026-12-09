// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import android.content.SharedPreferences
import java.io.File

/**
 * Voice model registry (v1.0.8).
 *
 * Three models, one active at a time (stored in a dedicated SharedPreferences
 * file, "voice_models", key "active_model"):
 *
 * - Built-in Paraformer small (OFFLINE, non-streaming): sherpa-onnx-paraformer-
 *   zh-small-2024-03-09, int8, Chinese + English. Bundled in the APK (CI
 *   downloads the tarball, verifies sha256 and extracts model.int8.onnx +
 *   tokens.txt into assets/voice-model; see app/build.gradle.kts
 *   downloadParaformerModel). License: Apache-2.0 as declared on the original
 *   FunASR model card (iic/speech_paraformer_asr_nat-zh-cn-16k-common-
 *   vocab8358-tensorflow1); the sherpa tarball itself carries no license file,
 *   only a README pointing at its ModelScope source — the full chain is in
 *   assets/voice-model/NOTICE.txt and on the VoiceModelScreen.
 * - Streaming Paraformer bilingual (ONLINE, streaming): encoder.int8.onnx +
 *   decoder.int8.onnx + tokens.txt, ~226 MB int8. Downloaded by the user from
 *   Hugging Face (csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en),
 *   per file, sha256-checked. Never bundled.
 * - Streaming Zipformer small CTC (ONLINE, streaming): the v1.0.1 model
 *   (model.int8.onnx + bbpe.model + tokens.txt, ~26 MB). Downloaded by the
 *   user from Hugging Face, per file, sha256-checked. Never bundled: its
 *   package carries no license file at all and its redistribution terms are
 *   unconfirmed (see v1.0.1 checkpoint).
 *
 * All models live under the app's private files dir; recognition always runs
 * on-device and audio is never uploaded. Only the download center uses the
 * network, only when the user taps download (see VoiceModelDownloader).
 */
object VoiceModels {
    const val BUILTIN_ID = "paraformer-zh-small"
    const val STREAMING_PARAFORMER_ID = "paraformer-bilingual-streaming"
    const val STREAMING_ZIPFORMER_ID = "zipformer-small-ctc"

    /** Built-in model dir under filesDir (also the assets dir name). */
    const val BUILTIN_DIR_NAME = "voice-model"

    private const val DOWNLOADS_DIR_NAME = "voice-models"
    private const val PREFS_NAME = "voice_models"
    private const val PREF_ACTIVE_MODEL = "active_model"

    enum class Kind { OFFLINE, ONLINE }

    /** One file of a downloadable model: where to fetch it, what it must hash to. */
    data class FileSpec(
        val name: String,
        val url: String,
        val sha256: String,
        val sizeBytes: Long,
    )

    data class Descriptor(
        val id: String,
        val kind: Kind,
        /** Dir relative to filesDir; the built-in model uses [BUILTIN_DIR_NAME]. */
        val dirName: String,
        /** Files that must all be present for the model to count as installed. */
        val files: List<String>,
        /** Files to download (empty for the built-in model). */
        val downloadFiles: List<FileSpec>,
        val downloadSizeBytes: Long,
    )

    private const val HF_STREAMING_PARAFORMER =
        "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-paraformer-bilingual-zh-en/resolve/main"
    private const val HF_STREAMING_ZIPFORMER =
        "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-small-ctc-zh-int8-2025-04-01/resolve/main"

    val BUILTIN = Descriptor(
        id = BUILTIN_ID,
        kind = Kind.OFFLINE,
        dirName = BUILTIN_DIR_NAME,
        files = listOf("model.int8.onnx", "tokens.txt"),
        downloadFiles = emptyList(),
        downloadSizeBytes = 0L,
    )

    val STREAMING_PARAFORMER = Descriptor(
        id = STREAMING_PARAFORMER_ID,
        kind = Kind.ONLINE,
        dirName = "$DOWNLOADS_DIR_NAME/paraformer-bilingual",
        files = listOf("encoder.int8.onnx", "decoder.int8.onnx", "tokens.txt"),
        downloadFiles = listOf(
            FileSpec(
                "encoder.int8.onnx",
                "$HF_STREAMING_PARAFORMER/encoder.int8.onnx",
                "81a70226a8934e6ed92aa1d4fc486b428b5398e2f2619ed4897b7294cab90e9a",
                165462184L,
            ),
            FileSpec(
                "decoder.int8.onnx",
                "$HF_STREAMING_PARAFORMER/decoder.int8.onnx",
                "f3cca9f77bb9d93c8fcbfb63ae617b6b1ee96818df3aa3b151c40658fe38594f",
                71664561L,
            ),
            FileSpec(
                "tokens.txt",
                "$HF_STREAMING_PARAFORMER/tokens.txt",
                "59aba8873a2ed1e122c25fee421e25f283b63290efbde85c1f01a853d83cb6e6",
                75756L,
            ),
        ),
        // 165,462,184 + 71,664,561 + 75,756 = 237,202,501 bytes (~226 MiB).
        downloadSizeBytes = 237202501L,
    )

    val STREAMING_ZIPFORMER = Descriptor(
        id = STREAMING_ZIPFORMER_ID,
        kind = Kind.ONLINE,
        dirName = "$DOWNLOADS_DIR_NAME/zipformer-small-ctc",
        files = listOf("model.int8.onnx", "bbpe.model", "tokens.txt"),
        downloadFiles = listOf(
            FileSpec(
                "model.int8.onnx",
                "$HF_STREAMING_ZIPFORMER/model.int8.onnx",
                "68c9c943840f7d9cf3e8a4970ba50f404feb5277f611fa82b7e72267786fa84a",
                26342340L,
            ),
            FileSpec(
                "bbpe.model",
                "$HF_STREAMING_ZIPFORMER/bbpe.model",
                "503204e0690eff065e30d0e01898c9ab06d0e6dc376a741eb6846198f95b2f82",
                255180L,
            ),
            FileSpec(
                "tokens.txt",
                "$HF_STREAMING_ZIPFORMER/tokens.txt",
                "6fed8c6c248516f38e7faa19404b57413e8ce259f1cbc1fa4aebc86eac32fdfd",
                13366L,
            ),
        ),
        // 26,342,340 + 255,180 + 13,366 = 26,610,886 bytes (~25 MiB).
        downloadSizeBytes = 26610886L,
    )

    val ALL = listOf(BUILTIN, STREAMING_PARAFORMER, STREAMING_ZIPFORMER)

    fun byId(id: String): Descriptor = ALL.firstOrNull { it.id == id } ?: BUILTIN

    fun dir(context: Context, descriptor: Descriptor): File =
        File(context.filesDir, descriptor.dirName)

    fun isInstalled(context: Context, descriptor: Descriptor): Boolean {
        val dir = dir(context, descriptor)
        // Built-in model: size-checked, not just existence — a truncated
        // assets-copy from a killed v1.0.8 prepare must report as not
        // installed so the next voice tap re-copies it (see
        // ParaformerVoiceEngine.isModelInstalled). Downloaded models keep
        // the existence check: their files are sha256-verified on download
        // and partial files stay ".part", so existence implies verified.
        if (descriptor.id == BUILTIN_ID) return ParaformerVoiceEngine.isModelInstalled(dir)
        return descriptor.files.all { File(dir, it).isFile }
    }

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getActiveId(context: Context): String =
        prefs(context).getString(PREF_ACTIVE_MODEL, BUILTIN_ID) ?: BUILTIN_ID

    fun getActive(context: Context): Descriptor = byId(getActiveId(context))

    fun setActiveId(context: Context, id: String) {
        prefs(context).edit().putString(PREF_ACTIVE_MODEL, byId(id).id).apply()
    }

    /** The model the voice key will actually use: the active one when installed, else the built-in one when installed, else null. */
    fun getUsable(context: Context): Descriptor? {
        val active = getActive(context)
        if (isInstalled(context, active)) return active
        if (active != BUILTIN && isInstalled(context, BUILTIN)) return BUILTIN
        return null
    }
}
