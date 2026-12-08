// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji.kitchen

import java.io.DataInputStream
import java.io.InputStream

/** One published Emoji Kitchen image: [left] and [right] are emoji indices, as used in the gstatic URL. */
data class KitchenCombo(val left: Int, val right: Int, val date: Int, val isLatest: Boolean)

/**
 * All known Emoji Kitchen pairs, read from assets/emoji_kitchen/index.bin (see tools/emoji_kitchen/build_index.py).
 * Pairs work in both orders, and older published versions are kept as well.
 */
class EmojiKitchenIndex private constructor(
    /** Codepoint strings like "1f32a-fe0f", in Gboard order. */
    private val codepoints: Array<String>,
    private val dates: IntArray,
    private val recLeft: ShortArray,
    private val recRight: ShortArray,
    private val recDate: ByteArray,
    private val recFlags: ByteArray,
) {
    val emojiCount get() = codepoints.size
    val comboCount get() = recLeft.size
    val latestComboCount: Int by lazy { recFlags.count { it.toInt() and FLAG_LATEST != 0 } }

    private val emojiTexts: Array<String> = Array(codepoints.size) { codepointsToText(codepoints[it]) }
    private val byText: Map<String, Int> = HashMap<String, Int>().apply {
        emojiTexts.forEachIndexed { i, t -> put(t, i); put(normalize(t), i) }
    }

    /**
     * Record indices per emoji (as left or right), latest versions first, each list in Gboard order of the partner,
     * then newest first. Built with primitive arrays only: there are ~165k records, and boxing them took seconds.
     */
    private val byEmoji: Array<IntArray> by lazy {
        val counts = IntArray(codepoints.size)
        for (r in recLeft.indices) {
            counts[left(r)]++
            if (right(r) != left(r)) counts[right(r)]++
        }
        val keys = Array(codepoints.size) { LongArray(counts[it]) }
        val fill = IntArray(codepoints.size)
        for (r in recLeft.indices) {
            val l = left(r); val rr = right(r)
            keys[l][fill[l]++] = sortKey(r, rr)
            if (rr != l) keys[rr][fill[rr]++] = sortKey(r, l)
        }
        Array(keys.size) { e ->
            val k = keys[e]
            k.sort()
            IntArray(k.size) { (k[it] and RECORD_MASK).toInt() }
        }
    }

    /** Sorts by (not latest, partner, newest date first), and keeps the record index in the low bits. */
    private fun sortKey(r: Int, partner: Int): Long {
        val notLatest = if (latest(r)) 0L else 1L
        val dateRank = 0xffL - (recDate[r].toLong() and 0xff)
        return (notLatest shl 50) or (partner.toLong() shl 34) or (dateRank shl 24) or r.toLong()
    }

    /** Builds the lookup tables now (call off the main thread), instead of on first use. */
    fun warmUp() { byEmoji }

    private fun left(r: Int) = recLeft[r].toInt() and 0xffff
    private fun right(r: Int) = recRight[r].toInt() and 0xffff
    private fun latest(r: Int) = recFlags[r].toInt() and FLAG_LATEST != 0
    private fun partner(r: Int, e: Int) = if (left(r) == e) right(r) else left(r)
    private fun combo(r: Int) = KitchenCombo(left(r), right(r), dates[recDate[r].toInt() and 0xff], latest(r))

    fun emojiText(index: Int): String = emojiTexts[index]
    fun codepoints(index: Int): String = codepoints[index]

    /** Index of [emoji] (with or without variation selectors), or -1 if it has no kitchen combinations. */
    fun indexOf(emoji: String): Int = byText[emoji] ?: byText[normalize(emoji)] ?: -1

    /** All combinations containing [emoji], latest versions first, then older versions. */
    fun combosFor(emoji: Int, includeOlder: Boolean = true): List<KitchenCombo> =
        byEmoji[emoji].filter { includeOlder || latest(it) }.map { combo(it) }

    /** The latest combination of [a] and [b] in either order, or null if Google never published one. */
    fun combine(a: Int, b: Int): KitchenCombo? {
        var best: KitchenCombo? = null
        for (r in byEmoji[a]) {
            if (partner(r, a) != b) continue
            val c = combo(r)
            if (c.isLatest) return c
            if (best == null || c.date > best.date) best = c
        }
        return best
    }

    /**
     * Sticker suggestions for [emoji]. If [previous] (the kitchen emoji typed just before) is given, the user is
     * combining two emoji, so only their mashup is returned (or nothing if Google never published that pair).
     * Otherwise combinations with [preferred] partners (e.g. recently used emoji) come first in that order,
     * then all other latest combinations in Gboard order. Only the latest version of each pair is included.
     */
    fun suggestions(emoji: Int, previous: Int = -1, preferred: List<Int> = emptyList()): List<KitchenCombo> {
        if (emoji !in codepoints.indices) return emptyList()
        if (previous >= 0) return listOfNotNull(combine(emoji, previous))
        val latestByPartner = LinkedHashMap<Int, KitchenCombo>()
        for (r in byEmoji[emoji]) {
            val p = partner(r, emoji)
            if (latest(r) && p !in latestByPartner) latestByPartner[p] = combo(r)
        }
        val result = ArrayList<KitchenCombo>(latestByPartner.size)
        for (p in preferred) latestByPartner.remove(p)?.let { result.add(it) }
        result.addAll(latestByPartner.values)
        return result
    }

    /**
     * Kitchen emoji at the end of [text]: the last grapheme as `first` and the one directly before it as `second`,
     * each -1 if it is not a kitchen emoji. `first` is -1 if the text does not end in a kitchen emoji.
     */
    fun lastEmojis(text: CharSequence?): Pair<Int, Int> {
        val (last, previous) = lastGraphemes(text)
        val lastIndex = last?.let { indexOf(it) } ?: -1
        if (lastIndex < 0) return -1 to -1
        return lastIndex to (previous?.let { indexOf(it) } ?: -1)
    }

    /** The last two characters (grapheme clusters, so whole emoji) of [text], exactly as written; null if missing. */
    fun lastGraphemes(text: CharSequence?): Pair<String?, String?> {
        if (text.isNullOrEmpty()) return null to null
        val s = text.toString()
        val it = java.text.BreakIterator.getCharacterInstance()
        it.setText(s)
        val start = it.preceding(s.length)
        if (start == java.text.BreakIterator.DONE) return null to null
        val last = s.substring(start)
        if (start == 0) return last to null
        val prevStart = it.preceding(start)
        if (prevStart == java.text.BreakIterator.DONE) return last to null
        return last to s.substring(prevStart, start)
    }

    /** Emoji (indices) that can be combined with [emoji], in Gboard order. */
    fun partners(emoji: Int): List<Int> = byEmoji[emoji].map { partner(it, emoji) }.distinct().sorted()

    fun url(c: KitchenCombo): String {
        val l = urlPart(codepoints[c.left])
        val r = urlPart(codepoints[c.right])
        return "$BASE_URL/${c.date}/$l/${l}_$r.png"
    }

    /** Relative storage path of the image for [c]. */
    fun relativePath(c: KitchenCombo): String {
        val l = urlPart(codepoints[c.left])
        return "${c.date}/$l/${l}_${urlPart(codepoints[c.right])}.png"
    }

    companion object {
        const val BASE_URL = "https://www.gstatic.com/android/keyboard/emojikitchen"
        private const val FLAG_LATEST = 1
        private const val RECORD_MASK = (1L shl 24) - 1

        private fun urlPart(cp: String) = "u" + cp.replace("-", "-u")

        private fun codepointsToText(cp: String): String =
            cp.split('-').joinToString("") { String(Character.toChars(it.toInt(16))) }

        /** Strips variation selectors and skin-tone modifiers, which do not change the kitchen emoji. */
        fun normalize(emoji: String): String = buildString {
            var i = 0
            while (i < emoji.length) {
                val cp = emoji.codePointAt(i)
                if (cp != 0xFE0F && cp != 0xFE0E && cp !in 0x1F3FB..0x1F3FF) appendCodePoint(cp)
                i += Character.charCount(cp)
            }
        }

        fun read(input: InputStream): EmojiKitchenIndex {
            val d = DataInputStream(input.buffered())
            val magic = ByteArray(4).also { d.readFully(it) }
            require(String(magic, Charsets.US_ASCII) == "HBEK") { "bad emoji kitchen index" }
            require(d.readInt() == 1) { "unsupported emoji kitchen index version" }
            val dates = IntArray(d.readInt()) { d.readInt() }
            val codepoints = Array(d.readInt()) {
                val bytes = ByteArray(d.readUnsignedByte()).also { b -> d.readFully(b) }
                String(bytes, Charsets.US_ASCII)
            }
            val n = d.readInt()
            require(n <= RECORD_MASK) { "too many emoji kitchen records" }
            // read all records at once, field-by-field stream reads are slow for ~165k records
            val bytes = ByteArray(n * 6).also { d.readFully(it) }
            val l = ShortArray(n); val r = ShortArray(n); val dt = ByteArray(n); val f = ByteArray(n)
            for (i in 0 until n) {
                val o = i * 6
                l[i] = ((bytes[o].toInt() shl 8) or (bytes[o + 1].toInt() and 0xff)).toShort()
                r[i] = ((bytes[o + 2].toInt() shl 8) or (bytes[o + 3].toInt() and 0xff)).toShort()
                dt[i] = bytes[o + 4]; f[i] = bytes[o + 5]
            }
            return EmojiKitchenIndex(codepoints, dates, l, r, dt, f)
        }
    }
}
