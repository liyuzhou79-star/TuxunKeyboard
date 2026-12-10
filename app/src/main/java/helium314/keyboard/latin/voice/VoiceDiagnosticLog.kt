// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.voice

import java.io.File
import java.io.FileOutputStream
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/**
 * Voice diagnostic log (v1.0.47): one line per voice step, written to disk
 * BEFORE the step runs, fsync'd, so the file survives a native crash that
 * kills the process outright.
 *
 * Why a file, not [helium314.keyboard.latin.utils.Log]: that log lives in
 * a memory list and dies with the process; a sherpa `exit(-1)` or SIGSEGV
 * never gives it a chance to flush. This writer opens (append) → writes →
 * flushes → fsyncs → closes on EVERY line and never buffers across calls,
 * so the last line in the file is the last step reached before the death.
 *
 * - File: `voice-diagnostic.log` in `noBackupFilesDir` (never backed up —
 *   the manifest has allowBackup=true and filesDir would ride to the cloud).
 * - Format: `2026-12-11T02:53:07+08:00 [1.0.47/10047] step key=value ...`
 *   One line per step; only stage, model, char counts, timings and error
 *   class names — NEVER the recognized text or audio.
 * - Rotation: current file > 256 KB → renamed to `voice-diagnostic.log.1`
 *   (old `.1` deleted first); total cap 512 KB. No cleanup thread.
 * - Never throws: every write is wrapped in runCatching and silently
 *   dropped — a diagnostic must never break voice itself.
 *
 * Pure JVM (takes a [File], no Context) so the writer itself is unit
 * testable; production passes `File(context.noBackupFilesDir, FILE_NAME)`.
 */
class VoiceDiagnosticLog(
    private val file: File,
    private val versionTag: String,
) {
    companion object {
        const val FILE_NAME = "voice-diagnostic.log"
        const val ROTATED_FILE_NAME = "voice-diagnostic.log.1"

        /** Current file cap; the rotated file has the same cap (512 KB total). */
        const val MAX_FILE_BYTES = 256L * 1024L

        // Lowercase xxx: a zero offset prints as +00:00, never as Z, so the
        // line always looks like the card's example (...+08:00).
        private val TIMESTAMP_FORMAT: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssxxx")

        /**
         * Last [n] lines of the diagnostic history (rotated file first, then
         * the current file), for the About > Debug dialog. Empty when no
         * voice run has been recorded yet.
         */
        fun lastLines(file: File, rotatedFile: File, n: Int): String {
            val rotated = runCatching { rotatedFile.readLines() }.getOrDefault(emptyList())
            val current = runCatching { file.readLines() }.getOrDefault(emptyList())
            return (rotated + current).takeLast(n).joinToString("\n")
        }

        /**
         * Export text: rotated file first, then the current file, with a
         * `--- rotated ---` divider between them. Either side may be absent.
         */
        fun exportText(file: File, rotatedFile: File): String {
            val rotated = runCatching { rotatedFile.readText() }.getOrDefault("")
            val current = runCatching { file.readText() }.getOrDefault("")
            return when {
                rotated.isEmpty() -> current
                current.isEmpty() -> rotated
                else -> rotated.trimEnd('\n') + "\n--- rotated ---\n" + current
            }
        }
    }

    /** One line: timestamp + version + step + params, fsync'd. Never throws. */
    @Synchronized
    fun write(step: String, params: String = "") {
        try {
            rotateIfNeeded()
            FileOutputStream(file, true).use { out ->
                val line = buildString {
                    append(OffsetDateTime.now().format(TIMESTAMP_FORMAT))
                    append(' ')
                    append(versionTag)
                    append(' ')
                    append(step)
                    if (params.isNotEmpty()) {
                        append(' ')
                        append(params)
                    }
                    append('\n')
                }
                out.write(line.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        } catch (_: Throwable) {
            // A diagnostic must never break voice: disk full, directory
            // gone, strange permissions — swallow silently, no Toast, no Log.
        }
    }

    private fun rotateIfNeeded() {
        if (!file.exists() || file.length() <= MAX_FILE_BYTES) return
        val rotated = File(file.parentFile, ROTATED_FILE_NAME)
        try {
            if (rotated.exists()) rotated.delete()
            file.renameTo(rotated)
        } catch (_: Throwable) {
            // Rotation is best-effort; the append below still proceeds.
        }
    }
}
