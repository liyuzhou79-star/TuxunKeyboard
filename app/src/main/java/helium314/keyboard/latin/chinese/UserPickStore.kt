// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.content.Context
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * User pick frequency (v1.0.43): how many times the user picked each *system*
 * word. The unigram half of "learn from your picks": a system word picked
 * U times scores F x (1 + 0.1 x min(U, 10)) in the exact layer, at most x2.
 *
 * One word, one unigram line (card v1.0.43-4): a word in the user dictionary
 * takes the [UserDictionary.notePick] line instead and never lands here —
 * the handler only calls this for words outside the user dictionary, and
 * this store itself only records words the system dictionary has for the
 * picked key. Single characters are never recorded, and neither are
 * assembled phrases or raw text (they are not system words for the key).
 * The count is capped at [MAX_COUNT] (scoring only reads min(U, 10), so
 * storing more is useless); the file is capped at 2 MB.
 *
 * File format (one word per line): word<TAB>count, most-picked first.
 * Lives with the other learned data in noBackupFilesDir/chinese/ and is
 * never uploaded or backed up. A corrupt file starts empty; a failed save
 * is swallowed — learning data must never crash typing.
 */
class UserPickStore(private val dir: File) {
    /** System dictionary, used only to tell system words apart from custom/assembled words. */
    var systemDict: ConversionDictionary? = null

    private val counts = HashMap<String, Int>()

    private val saver = Executors.newSingleThreadExecutor { r ->
        Thread(r, "user-pick-save").apply { isDaemon = true }
    }
    // Same coalesced saver as HistoryBigram: at most one save in flight, the
    // snapshot is taken under the lock and the file is written outside it.
    private val savePending = AtomicBoolean(false)

    init {
        load()
    }

    /** Times [word] was picked (0 when never picked). */
    @Synchronized fun count(word: String): Int = counts[word] ?: 0

    @Synchronized fun distinctWords(): Int = counts.size

    /** Records that the system word [word] (pinyin [key]) was picked. */
    @Synchronized fun notePick(key: String, word: String) {
        if (word.length < 2) return
        if (!word.any { it.isCjk() }) return
        val dict = systemDict ?: return
        if (dict.exact(key).none { it.word == word }) return
        if (counts.size >= MAX_WORDS && word !in counts) {
            // Bound memory: drop the least-picked word to make room.
            val least = counts.minByOrNull { it.value }?.key ?: return
            counts.remove(least)
        }
        counts[word] = minOf((counts[word] ?: 0) + 1, MAX_COUNT)
        saveAsync()
    }

    /** Clears all pick counts (settings "clear learned data"); the user dictionary is untouched. */
    @Synchronized fun clear() {
        counts.clear()
        saveAsync()
    }

    /** Writes the current state synchronously (tests; production uses the coalesced async saver).
     * Runs on the saver thread and waits, so every save queued before this call has
     * finished first and the file ends up holding exactly the current state. */
    fun flush() {
        try {
            saver.submit {
                val snapshot = synchronized(this) { snapshotLines() }
                writeSnapshot(snapshot)
            }.get()
        } catch (_: Exception) {
            // tests only; a failed flush leaves the previous file in place
        }
    }

    private fun Char.isCjk() = this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF'

    private fun saveAsync() {
        if (!savePending.compareAndSet(false, true)) return
        saver.execute {
            savePending.set(false)
            val snapshot = synchronized(this) { snapshotLines() }
            writeSnapshot(snapshot)
        }
    }

    /** File lines, most-picked first. */
    private fun snapshotLines(): List<String> =
        counts.entries.sortedByDescending { it.value }.map { "${it.key}\t${it.value}" }

    private fun file() = File(dir, FILE_NAME)

    private fun writeSnapshot(lines: List<String>) {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.bufferedWriter().use { w ->
                // Hard 2 MB file cap: most-picked first, so truncation drops
                // the least-picked words (memory is untouched).
                var bytes = 0
                for (line in lines) {
                    val n = line.toByteArray(Charsets.UTF_8).size + 1
                    if (bytes > 0 && bytes + n > MAX_FILE_BYTES) break
                    w.write(line)
                    w.write("\n")
                    bytes += n
                }
            }
            tmp.renameTo(file())
        } catch (_: Exception) {
            // never crash typing over a learned-counts save
        }
    }

    private fun load() {
        try {
            dir.mkdirs()
            file().takeIf { it.isFile }?.readLines()?.forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 2) return@forEach
                val count = parts[1].toIntOrNull() ?: return@forEach
                if (parts[0].isNotEmpty() && count > 0) {
                    counts[parts[0]] = minOf(count, MAX_COUNT)
                }
            }
        } catch (_: Exception) {
            // corrupt file: start empty, never crash typing
        }
    }

    companion object {
        /** Stored count cap (scoring only reads min(U, 10)). */
        const val MAX_COUNT = 1000
        private const val MAX_WORDS = 32768
        private const val FILE_NAME = "user_pick_freq.txt"
        private const val MAX_FILE_BYTES = 2 * 1024 * 1024

        @Volatile private var instance: UserPickStore? = null

        /** Shared instance backed by the app's private files dir. */
        fun get(context: Context): UserPickStore =
            instance ?: synchronized(this) {
                instance ?: UserPickStore(File(context.applicationContext.noBackupFilesDir, "chinese"))
                    .also { instance = it }
            }
    }
}
