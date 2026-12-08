// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

/**
 * Composing state of a Chinese input method: raw input buffer, its syllables and conversion candidates.
 * Free of Android dependencies; [ChineseInputHandler] connects it to the editor.
 */
class ChineseComposer(val engine: ChineseEngine) {
    private val raw = StringBuilder()
    private var cachedSyllables: List<Syllable>? = null
    private var cachedCandidates: List<Candidate>? = null

    val isComposing get() = raw.isNotEmpty()
    val rawInput: String get() = raw.toString()

    val syllables: List<Syllable>
        get() = cachedSyllables ?: engine.segment(raw.toString()).also { cachedSyllables = it }

    /** Text shown underlined in the editor while composing. */
    val composingText: String get() = engine.display(syllables)

    val candidates: List<Candidate>
        get() = cachedCandidates ?: computeCandidates().also { cachedCandidates = it }

    /** Appends [codePoint] if it belongs to the composition. Returns false if the caller should handle it. */
    fun type(codePoint: Int): Boolean {
        if (!engine.accepts(codePoint, raw)) return false
        raw.appendCodePoint(engine.normalize(codePoint))
        invalidate()
        return true
    }

    /** Removes the last raw character. Returns false if nothing was composing. */
    fun backspace(): Boolean {
        if (raw.isEmpty()) return false
        raw.setLength(raw.length - Character.charCount(raw.codePointBefore(raw.length)))
        invalidate()
        return true
    }

    /**
     * Handles a space press while composing. Returns null if the space was consumed as input
     * (e.g. zhuyin first tone), otherwise the text to commit (best candidate, or raw input if none).
     */
    fun space(): String? {
        engine.absorbSpace(raw.toString())?.let { replaceRaw(it); return null }
        return commitBest()
    }

    /** Commits the best conversion of the whole input, falling back to the raw text for unconvertible parts. */
    fun commitBest(): String {
        val out = StringBuilder()
        var guard = 0
        while (isComposing && guard++ < MAX_ROUNDS) {
            val best = candidates.firstOrNull()
            if (best == null) { out.append(commitRaw()); break }
            out.append(pick(best))
        }
        return out.toString()
    }

    /** Converts the leading syllables covered by [candidate]; the rest stays composing. Returns the text to commit. */
    fun pick(candidate: Candidate): String {
        val remaining = engine.remainingRaw(syllables, candidate.syllables)
        replaceRaw(remaining)
        return candidate.text
    }

    /** Ends composition without conversion, returning the raw input as text. */
    fun commitRaw(): String {
        val text = engine.rawText(raw.toString())
        reset()
        return text
    }

    fun reset() = replaceRaw("")

    private fun replaceRaw(s: String) {
        raw.setLength(0)
        raw.append(s)
        invalidate()
    }

    private fun invalidate() {
        cachedSyllables = null
        cachedCandidates = null
    }

    private fun computeCandidates(): List<Candidate> {
        val syl = syllables
        if (syl.isEmpty()) return emptyList()
        val dict = engine.dictionary
        val seen = HashSet<String>()
        val result = ArrayList<Candidate>()
        fun add(entries: List<ConversionDictionary.Entry>, count: Int) {
            for (e in entries) if (seen.add(e.word)) result.add(Candidate(e.word, count))
        }
        for (count in syl.size downTo 1) {
            val key = syl.subList(0, count).joinToString(" ") { it.key }
            val limit = if (count == syl.size || count == 1) FULL_LIMIT else PARTIAL_LIMIT
            add(dict.exact(key, limit), count)
            if (count == syl.size && !syl.last().complete)
                add(dict.prefix(key, limit), count)
        }
        return result
    }

    companion object {
        private const val FULL_LIMIT = 40
        private const val PARTIAL_LIMIT = 8
        private const val MAX_ROUNDS = 64
    }
}
