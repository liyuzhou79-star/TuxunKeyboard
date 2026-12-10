// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.content.Context
import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * History bigram (v1.0.43): the word pairs (prev, cur) the user actually typed,
 * in three pools by recency — the libime HistoryBigram shape, numbers copied
 * from it, not re-invented: Pool 0 (most recent) holds at most 128 pairs at
 * weight 0.5, Pool 1 at most 8192 at 0.25, Pool 2 at most 65536 at 0.125.
 * A new pair enters Pool 0; a full pool demotes its oldest pair one level
 * down; a full Pool 2 drops its oldest pair for good (= total forgetting).
 * Re-picking a pair promotes it back to Pool 0, so "just used" is always
 * strongest. No clock decay: the keyboard process comes and goes, so a
 * wall-clock decay would make the user feel "it knew this yesterday and
 * forgot it today"; capacity demotion is the decay, and it is reproducible.
 *
 * Only pairs whose both ends are dictionary words are recorded (a system word
 * for the picked key, or a user-dictionary word); assembled phrases and raw
 * text never enter, and single characters never enter. The store only boosts
 * candidates the composer already found — it never creates a candidate and
 * never learns a new word (that stays with [UserDictionary]).
 *
 * File format (one pair per line): prev<TAB>cur<TAB>pool<TAB>lastSeenSeq.
 * The file lives with the other learned data in noBackupFilesDir/chinese/
 * and is never uploaded or backed up. A corrupt file starts empty; a failed
 * save is swallowed — learning data must never crash typing.
 */
class HistoryBigram(private val dir: File) {
    /** System dictionary, used only to tell dictionary words apart from assembled phrases. */
    var systemDict: ConversionDictionary? = null

    /** User dictionary, used only for the same membership check. */
    var userDictionary: UserDictionary? = null

    private val pools = Array(POOL_COUNT) { ArrayDeque<Pair<String, String>>() } // head = most recent
    private val poolOfPair = HashMap<Pair<String, String>, Int>()
    private val seqOfPair = HashMap<Pair<String, String>, Long>()
    private var seq = 0L

    private val saver = Executors.newSingleThreadExecutor { r ->
        Thread(r, "history-bigram-save").apply { isDaemon = true }
    }
    // At most one save in flight: a burst of typing must not rewrite a file
    // of up to 73,856 pairs once per word. The snapshot is taken under the
    // lock and the file is written outside it, so a save never blocks a
    // keystroke for the whole write (see saveAsync).
    private val savePending = AtomicBoolean(false)

    init {
        load()
    }

    /** Which pool (prev, cur) sits in: 0, 1, 2, or -1 when the pair was never recorded (or forgotten). */
    @Synchronized fun poolOf(prev: String?, cur: String): Int {
        if (prev.isNullOrEmpty()) return -1
        return poolOfPair[prev to cur] ?: -1
    }

    @Synchronized fun totalPairs(): Int = poolOfPair.size

    @Synchronized fun poolSize(pool: Int): Int = pools[pool].size

    /**
     * Records that [word] directly followed [prev] in the user's typing.
     * [key] is the pinyin key [word] was picked with (null when the word came
     * from a next-word suggestion, which has no key); with a key, the word
     * must be a dictionary word for that key, or the pair is dropped.
     * [prevKnown] tells whether [prev] itself is a dictionary word — the
     * handler tracks it, because prev has no key of its own to check.
     */
    @Synchronized fun noteCommit(prev: String?, word: String, key: String? = null, prevKnown: Boolean = true) {
        if (prev.isNullOrEmpty() || prev == word) return
        if (!prevKnown) return
        if (prev.length < 2 || word.length < 2) return
        if (!prev.any { it.isCjk() } || !word.any { it.isCjk() }) return
        if (key != null && !isKnownWord(word, key)) return
        val pair = prev to word
        val old = poolOfPair[pair]
        if (old != null) pools[old].remove(pair)
        pools[0].addFirst(pair)
        poolOfPair[pair] = 0
        seqOfPair[pair] = ++seq
        demote()
        saveAsync()
    }

    /** Clears all three pools (settings "clear learned data"); the user dictionary is untouched. */
    @Synchronized fun clear() {
        pools.forEach { it.clear() }
        poolOfPair.clear()
        seqOfPair.clear()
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

    private fun isKnownWord(word: String, key: String): Boolean {
        if (userDictionary?.contains(word) == true) return true
        return systemDict?.exact(key)?.any { it.word == word } == true
    }

    private fun demote() {
        // One noteCommit adds at most one pair to Pool 0, so at most one
        // demotion per level per call; the pools are already within cap.
        if (pools[0].size > POOL0_CAP) {
            val old = pools[0].removeLast()
            pools[1].addFirst(old)
            poolOfPair[old] = 1
        }
        if (pools[1].size > POOL1_CAP) {
            val old = pools[1].removeLast()
            pools[2].addFirst(old)
            poolOfPair[old] = 2
        }
        if (pools[2].size > POOL2_CAP) {
            val old = pools[2].removeLast()
            poolOfPair.remove(old)
            seqOfPair.remove(old)
        }
    }

    private fun Char.isCjk() = this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF'

    private fun saveAsync() {
        if (!savePending.compareAndSet(false, true)) return
        saver.execute {
            // Clear first, then snapshot: a noteCommit landing anywhere in
            // this window either joins this snapshot or schedules a fresh
            // save, so no update is ever lost (see NOTES §save-race).
            savePending.set(false)
            val snapshot = synchronized(this) { snapshotLines() }
            writeSnapshot(snapshot)
        }
    }

    /** File lines, Pool 0 first, most recent first within each pool. */
    private fun snapshotLines(): List<String> {
        val out = ArrayList<String>(poolOfPair.size)
        for (pool in 0 until POOL_COUNT) {
            for (pair in pools[pool]) {
                out.add("${pair.first}\t${pair.second}\t$pool\t${seqOfPair[pair] ?: 0}")
            }
        }
        return out
    }

    private fun file() = File(dir, FILE_NAME)

    private fun writeSnapshot(lines: List<String>) {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.bufferedWriter().use { w ->
                // Hard 2 MB file cap: lines are Pool 0, 1, 2 in order and
                // most-recent-first inside each pool, so truncating the tail
                // drops the oldest Pool 2 pairs first (memory is untouched).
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
            // never crash typing over a learned-pairs save
        }
    }

    private fun load() {
        try {
            dir.mkdirs()
            val perPool = Array(POOL_COUNT) { ArrayList<Pair<Long, Pair<String, String>>>() }
            file().takeIf { it.isFile }?.readLines()?.forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 4) return@forEach
                val pool = parts[2].toIntOrNull() ?: return@forEach
                if (pool !in 0 until POOL_COUNT) return@forEach
                val seqNo = parts[3].toLongOrNull() ?: return@forEach
                val pair = parts[0] to parts[1]
                if (pair.first.isEmpty() || pair.second.isEmpty()) return@forEach
                perPool[pool].add(seqNo to pair)
                if (seqNo > seq) seq = seqNo
            }
            for (pool in 0 until POOL_COUNT) {
                // Most recent first; a hand-edited file that reorders lines
                // still rebuilds the same pools via the sequence numbers.
                // Over-cap input (hand-edited) trims the oldest pairs.
                val sorted = perPool[pool].sortedByDescending { it.first }
                val cap = POOL_CAPS[pool]
                for ((seqNo, pair) in sorted.take(cap)) {
                    if (pair in poolOfPair) continue
                    pools[pool].addLast(pair)
                    poolOfPair[pair] = pool
                    seqOfPair[pair] = seqNo
                }
            }
        } catch (_: Exception) {
            // corrupt file: start empty, never crash typing
        }
    }

    companion object {
        const val POOL0_CAP = 128
        const val POOL1_CAP = 8192
        const val POOL2_CAP = 65536
        const val POOL_COUNT = 3
        private val POOL_CAPS = intArrayOf(POOL0_CAP, POOL1_CAP, POOL2_CAP)

        /** Bigram score factor (numerator, denominator) per pool: 1.5 / 1.25 / 1.125. */
        val POOL_WEIGHTS = arrayOf(3 to 2, 5 to 4, 9 to 8)

        private const val FILE_NAME = "history_bigram.txt"
        private const val MAX_FILE_BYTES = 2 * 1024 * 1024

        @Volatile private var instance: HistoryBigram? = null

        /** Shared instance backed by the app's private files dir. */
        fun get(context: Context): HistoryBigram =
            instance ?: synchronized(this) {
                instance ?: HistoryBigram(File(context.applicationContext.noBackupFilesDir, "chinese"))
                    .also { instance = it }
            }
    }
}
