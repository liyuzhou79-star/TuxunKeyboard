// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.PriorityQueue

/**
 * Read-only syllable-key -> word dictionary in the format written by tools/chinese/build_dicts.py:
 * magic "HBZD", int version, int count, int[count] offsets, then UTF-8 entries "key\tword\tfreq\n"
 * sorted by key bytes (then freq descending).
 *
 * Works directly on a (typically memory-mapped) [ByteBuffer], so nothing is loaded into the heap.
 */
class ConversionDictionary(buffer: ByteBuffer) {
    class Entry(val word: String, val freq: Int)

    private val buf: ByteBuffer = buffer.duplicate().order(ByteOrder.BIG_ENDIAN)
    val size: Int
    private val dataStart: Int

    init {
        require(buf.capacity() >= 12) { "dictionary too small" }
        val magic = ByteArray(4).also { buf.position(0); buf.get(it) }
        require(String(magic, Charsets.US_ASCII) == "HBZD") { "bad dictionary magic" }
        require(buf.getInt(4) == 1) { "unsupported dictionary version ${buf.getInt(4)}" }
        size = buf.getInt(8)
        dataStart = 12 + 4 * size
        require(size >= 0 && dataStart <= buf.capacity()) { "corrupt dictionary header" }
    }

    private fun entryStart(i: Int) = dataStart + buf.getInt(12 + 4 * i)

    /** Compares the key of entry [i] with [query] as unsigned bytes. */
    private fun compareKey(i: Int, query: ByteArray): Int {
        var p = entryStart(i)
        var q = 0
        while (true) {
            val b = buf.get(p).toInt() and 0xff
            val keyEnded = b == TAB
            if (q == query.size) return if (keyEnded) 0 else 1
            if (keyEnded) return -1
            val c = query[q].toInt() and 0xff
            if (b != c) return b - c
            p++; q++
        }
    }

    /** Whether the key of entry [i] starts with [prefix] and contains no further space after it. */
    private fun prefixState(i: Int, prefix: ByteArray): Int {
        var p = entryStart(i)
        for (c in prefix) {
            val b = buf.get(p)
            if (b == TAB.toByte() || b != c) return PREFIX_OUT
            p++
        }
        while (true) {
            val b = buf.get(p).toInt()
            if (b == TAB) return PREFIX_MATCH
            if (b == SPACE) return PREFIX_OTHER_LENGTH
            p++
        }
    }

    private fun lowerBound(query: ByteArray): Int {
        var lo = 0
        var hi = size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (compareKey(mid, query) < 0) lo = mid + 1 else hi = mid
        }
        return lo
    }

    private fun readEntry(i: Int): Entry {
        var p = entryStart(i)
        while (buf.get(p).toInt() != TAB) p++
        val wordStart = ++p
        while (buf.get(p).toInt() != TAB) p++
        val word = utf8(wordStart, p)
        val freqStart = ++p
        var freq = 0
        while (true) {
            val b = buf.get(p).toInt()
            if (b == NEWLINE) break
            freq = freq * 10 + (b - '0'.code)
            p++
        }
        if (p == freqStart) freq = 0
        return Entry(word, freq)
    }

    private fun utf8(start: Int, end: Int): String {
        val bytes = ByteArray(end - start)
        for (j in bytes.indices) bytes[j] = buf.get(start + j)
        return String(bytes, Charsets.UTF_8)
    }

    /** All words with exactly this [key], highest frequency first. */
    fun exact(key: String, limit: Int = Int.MAX_VALUE): List<Entry> {
        val q = key.toByteArray(Charsets.UTF_8)
        val result = ArrayList<Entry>()
        var i = lowerBound(q)
        while (i < size && result.size < limit && compareKey(i, q) == 0) {
            result.add(readEntry(i))
            i++
        }
        return result
    }

    /**
     * Words whose key starts with [prefix] and has the same number of syllables
     * (i.e. the last syllable of [prefix] may be incomplete). Highest frequency first.
     * At most [scanLimit] entries are inspected to bound latency for very short prefixes.
     */
    fun prefix(prefix: String, limit: Int, scanLimit: Int = 30000): List<Entry> {
        val q = prefix.toByteArray(Charsets.UTF_8)
        val heap = PriorityQueue<Pair<Int, Int>>(limit + 1, compareBy { it.first }) // (freq, index), min-heap
        var i = lowerBound(q)
        var scanned = 0
        while (i < size && scanned < scanLimit) {
            when (prefixState(i, q)) {
                PREFIX_OUT -> break
                PREFIX_MATCH -> {
                    val freq = readFreq(i)
                    if (heap.size < limit) heap.add(freq to i)
                    // v1.0.2 opt (stability): peek() is non-null once the heap
                    // reached `limit`, but never crash on it if limit is 0.
                    else if (freq > (heap.peek()?.first ?: 0)) { heap.poll(); heap.add(freq to i) }
                }
            }
            i++; scanned++
        }
        return heap.sortedWith(compareByDescending<Pair<Int, Int>> { it.first }.thenBy { it.second }).map { readEntry(it.second) }
    }

    /**
     * Whether any entry key starts with [prefix], regardless of how many more
     * syllables follow it. Only answers existence, so it stops at the first
     * entry at the lower bound — the cheap probe that lets the initials search
     * ([ChineseComposer]) prune a syllable branch that cannot spell any real
     * word, instead of enumerating every combination to the end. An entry
     * counts when its key starts with the prefix bytes: either the prefix
     * covers the whole key except possibly the tail of its last syllable
     * ([PREFIX_MATCH]), or the key continues with more syllables
     * ([PREFIX_OTHER_LENGTH]).
     */
    fun hasPrefix(prefix: String): Boolean {
        val q = prefix.toByteArray(Charsets.UTF_8)
        val i = lowerBound(q)
        if (i >= size) return false
        return prefixState(i, q) != PREFIX_OUT
    }

    private fun readFreq(i: Int): Int {
        var p = entryStart(i)
        var tabs = 0
        while (tabs < 2) { if (buf.get(p).toInt() == TAB) tabs++; p++ }
        var freq = 0
        while (true) {
            val b = buf.get(p).toInt()
            if (b == NEWLINE) return freq
            freq = freq * 10 + (b - '0'.code)
            p++
        }
    }

    companion object {
        private const val TAB = '\t'.code
        private const val SPACE = ' '.code
        private const val NEWLINE = '\n'.code
        private const val PREFIX_OUT = 0
        private const val PREFIX_MATCH = 1
        private const val PREFIX_OTHER_LENGTH = 2
    }
}
