// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import android.content.Context
import helium314.keyboard.latin.utils.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Download center backend (v1.0.8): user-initiated downloads of the extra
 * voice models (see [VoiceModels]). Only this object ever touches the
 * network for voice models, and only while the user is on the VoiceModel
 * screen and tapped Download — recognition itself never goes online, and
 * audio is never uploaded (there is no upload code anywhere in the app).
 *
 * Each model is a few files, downloaded one after another from Hugging Face
 * (csukuangfj/.../resolve/main/<file>) with:
 * - progress 0..1 across the whole model (known file sizes),
 * - resume via HTTP Range on the per-file ".part" file (a server that
 *   answers 200 instead of 206 restarts that file from zero),
 * - sha256 verification of every file against the value recorded in
 *   [VoiceModels] (checked against the official GitHub release tarball and
 *   the Hugging Face files themselves, v1.0.8) — a file that fails the check
 *   is deleted and the download reports failure, it never becomes usable,
 * - cancel that stops between chunks and keeps the ".part" file so a retry
 *   resumes instead of starting over.
 *
 * Files land in the app's private files dir
 * (filesDir/voice-models/<model>); nothing is written to shared storage.
 * Call [download] from a background dispatcher; it is blocking. [states]
 * is observed by the VoiceModel screen.
 */
object VoiceModelDownloader {
    private const val TAG = "VoiceModelDownloader"
    enum class Status { IDLE, DOWNLOADING, VERIFYING, DONE, FAILED, CANCELLED }

    data class DownloadState(
        val status: Status = Status.IDLE,
        /** 0..1 while downloading, null otherwise. */
        val progress: Float? = null,
        /** Last failure message (plain words for the screen), null otherwise. */
        val error: String? = null,
    )

    private val _states = MutableStateFlow<Map<String, DownloadState>>(emptyMap())
    val states: StateFlow<Map<String, DownloadState>> = _states.asStateFlow()

    private val lastProgress = ConcurrentHashMap<String, Float>()

    private val cancelFlags = ConcurrentHashMap<String, AtomicBoolean>()

    // v1.0.9 crash fix: models currently downloading. A second download()
    // for the same model must never run concurrently with the first: the
    // two would write the same ".part" file, overwrite each other's cancel
    // flag, and the first one's finally would remove the second one's flag
    // (so cancel stopped working). The screen already guards double taps,
    // but two taps in the same frame can both pass it before the first
    // DOWNLOADING state publishes — the guard belongs here.
    private val runningIds = ConcurrentHashMap<String, Boolean>()

    // v1.0.9-opt: downloads run on this application-owned scope, not on the
    // settings screen's composition scope — leaving the VoiceModel screen
    // (back press, or a rotation recreating the settings activity) used to
    // cancel the screen's rememberCoroutineScope and kill a download in
    // flight, which for the ~226 MB streaming Paraformer meant starting
    // over from the .part resume point again and again. The scope lives as
    // long as the app process; the screen observes [states] when it comes
    // back, and cancel still works through [cancel]. Never cancelled.
    private val downloadScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Starts [download] on the application-owned scope (see [downloadScope]).
     * [onFinished] runs on the main thread afterwards with the result; the
     * caller must guard any screen UI inside it — the screen may be gone by
     * then (check that its composition scope is still active first).
     */
    fun launchDownload(
        context: Context,
        descriptor: VoiceModels.Descriptor,
        onFinished: ((Boolean) -> Unit)? = null,
    ) {
        downloadScope.launch {
            val ok = download(context.applicationContext, descriptor)
            withContext(Dispatchers.Main) { onFinished?.invoke(ok) }
        }
    }

    fun stateFor(id: String): DownloadState = _states.value[id] ?: DownloadState()

    /** True while a download for [id] is running (downloading or verifying its hash). */
    fun isRunning(id: String): Boolean {
        val status = stateFor(id).status
        return status == Status.DOWNLOADING || status == Status.VERIFYING
    }

    /** Asks a running download for [id] to stop; the partial file is kept for resume. */
    fun cancel(id: String) {
        cancelFlags[id]?.set(true)
    }

    private fun setState(id: String, state: DownloadState) {
        // progress ticks arrive per 64 KB chunk; only publish when the
        // visible percentage actually moves, so the screen is not recomposed
        // thousands of times per download.
        if (state.status == Status.DOWNLOADING && state.progress != null) {
            val last = lastProgress[id]
            // publish when the visible percentage moves — or moves backwards
            // (a file restarted from zero), so the bar never looks stuck.
            if (last != null && state.progress >= last && state.progress - last < 0.005f) return
            lastProgress[id] = state.progress
        } else {
            lastProgress.remove(id)
        }
        _states.value = _states.value + (id to state)
    }

    private class CancelledException : Exception("cancelled")

    /**
     * Blocking: downloads all files of [descriptor] (skipping files that
     * already exist with the right hash), verifies each sha256, and returns
     * true when the model is installed afterwards. Returns false on failure
     * or cancel; the screen reads [states] for the reason. Throws nothing.
     */
    fun download(context: Context, descriptor: VoiceModels.Descriptor): Boolean {
        val id = descriptor.id
        if (runningIds.putIfAbsent(id, true) != null) {
            Log.w(TAG, "download already running for $id, ignoring duplicate start")
            return false
        }
        val dir = VoiceModels.dir(context, descriptor).apply { mkdirs() }
        val cancelFlag = AtomicBoolean(false)
        cancelFlags[id] = cancelFlag
        return try {
            val total = descriptor.downloadSizeBytes.coerceAtLeast(1L)
            var completedBytes = 0L
            for (spec in descriptor.downloadFiles) {
                val target = File(dir, spec.name)
                // v1.0.9 crash fix: a file that disappears or fails to read
                // between the isFile check and the hash must count as
                // "not downloaded" (re-download it), not throw out of the
                // whole download.
                if (target.isFile && runCatching { sha256(target) }.getOrNull() == spec.sha256) {
                    completedBytes += spec.sizeBytes
                    continue
                }
                try {
                    // onProgress gets this file's downloaded bytes so far
                    // (including any resumed part), so progress stays right
                    // even when the server restarts the file.
                    downloadOneFile(spec, target, cancelFlag) { fileDownloaded ->
                        val progress = (completedBytes + fileDownloaded).toFloat() / total
                        setState(id, DownloadState(Status.DOWNLOADING, progress.coerceIn(0f, 1f)))
                    }
                } catch (e: CancelledException) {
                    setState(id, DownloadState(Status.CANCELLED, null))
                    return false
                }
                setState(id, DownloadState(Status.VERIFYING, (completedBytes + spec.sizeBytes).toFloat() / total))
                val hash = runCatching { sha256(target) }.getOrNull()
                if (hash != spec.sha256) {
                    target.delete()
                    setState(id, DownloadState(Status.FAILED, null, "checksum mismatch for ${spec.name}"))
                    return false
                }
                completedBytes += spec.sizeBytes
            }
            val installed = VoiceModels.isInstalled(context, descriptor)
            setState(
                id,
                if (installed) DownloadState(Status.DONE, 1f)
                else DownloadState(Status.FAILED, null, "download finished but files are missing"),
            )
            installed
        } catch (t: Throwable) {
            // v1.0.9 crash fix: download() promises to throw nothing (the
            // screen only reads states) — an Error (e.g. OutOfMemoryError
            // while hashing a 237 MB model) must land in FAILED the same
            // way an Exception does. Log the state (which model, how far).
            Log.e(TAG, "download failed (model=$id)", t)
            setState(id, DownloadState(Status.FAILED, null, t.message ?: "download failed"))
            false
        } finally {
            cancelFlags.remove(id)
            runningIds.remove(id)
        }
    }

    /**
     * Downloads one file into [target], resuming [target].part. Reports this
     * file's downloaded bytes so far through [onProgress]. Throws
     * [CancelledException] when [cancelFlag] is set, or any other Exception
     * on failure.
     */
    private fun downloadOneFile(
        spec: VoiceModels.FileSpec,
        target: File,
        cancelFlag: AtomicBoolean,
        onProgress: (Long) -> Unit,
    ) {
        val part = File(target.parentFile, target.name + ".part")
        var downloaded = if (part.isFile) part.length() else 0L
        // the server's file must be at least as big as what we have; else restart
        if (downloaded > spec.sizeBytes) {
            part.delete()
            downloaded = 0L
        }
        // interrupted right after the last chunk, before the rename: the part
        // is already complete, just move it into place (a Range for the full
        // size would come back 416 instead).
        if (downloaded == spec.sizeBytes && downloaded > 0) {
            if (!part.renameTo(target)) {
                part.copyTo(target, overwrite = true)
                part.delete()
            }
            onProgress(downloaded)
            return
        }
        val url = URL(spec.url)
        val connection = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            setRequestProperty("User-Agent", "TuxunKeyboard")
            if (downloaded > 0) setRequestProperty("Range", "bytes=$downloaded-")
        }
        try {
            connection.connect()
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_OK) {
                // server ignored Range (e.g. after a redirect): restart this file
                part.delete()
                downloaded = 0L
            } else if (code != HttpURLConnection.HTTP_PARTIAL) {
                throw IllegalStateException("server returned HTTP $code")
            }
            val expectedTotal = connection.contentLengthLong.takeIf { it > 0 }
                ?.let { it + downloaded } ?: spec.sizeBytes
            if (expectedTotal < downloaded) {
                part.delete()
                downloaded = 0L
            }
            RandomAccessFile(part, "rw").use { out ->
                out.seek(downloaded)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelFlag.get()) throw CancelledException()
                        val read = input.read(buffer)
                        if (read <= 0) break
                        out.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        if (downloaded != spec.sizeBytes) {
            throw IllegalStateException("incomplete download for ${spec.name}")
        }
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
    }

    /** Deletes a downloaded model (its whole dir). Returns true when gone. */
    fun delete(context: Context, descriptor: VoiceModels.Descriptor): Boolean {
        // v1.0.9 crash fix: never delete a model dir while its download is
        // still writing into it — the writer would recreate files in a
        // deleted dir or fail its rename, and the install state would lie.
        if (isRunning(descriptor.id)) {
            Log.w(TAG, "refusing to delete ${descriptor.id} while it is downloading")
            return false
        }
        val dir = VoiceModels.dir(context, descriptor)
        var ok = true
        dir.listFiles()?.forEach { if (!it.deleteRecursively()) ok = false }
        if (dir.exists() && !dir.delete()) ok = false
        if (VoiceModels.getActiveId(context) == descriptor.id) {
            VoiceModels.setActiveId(context, VoiceModels.BUILTIN_ID)
        }
        setState(descriptor.id, DownloadState(Status.IDLE, null))
        return ok && !VoiceModels.isInstalled(context, descriptor)
    }

    fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(1024 * 1024)
            var read: Int
            while (input.read(buffer).also { read = it } != -1) digest.update(buffer, 0, read)
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}
