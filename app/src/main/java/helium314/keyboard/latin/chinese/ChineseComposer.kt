// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

/** Extra word source consulted before the system dictionary, e.g. the user dictionary. */
interface UserWordSource {
    fun exact(key: String, limit: Int): List<ConversionDictionary.Entry>
    fun prefix(prefix: String, limit: Int): List<ConversionDictionary.Entry>
}

/**
 * Composing state of a Chinese input method: raw input buffer, its syllables and conversion candidates.
 * Free of Android dependencies; [ChineseInputHandler] connects it to the editor.
 */
class ChineseComposer(val engine: ChineseEngine) {
    private val raw = StringBuilder()
    private var cachedSyllables: List<Syllable>? = null
    private var cachedCandidates: List<Candidate>? = null

    /** Pinyin feature options (fuzzy, correction, ...); defaults are all on. */
    var options: PinyinOptions = PinyinOptions.DEFAULT

    /** User words, consulted before the system dictionary so custom words rank first. */
    var userWords: UserWordSource? = null

    /** Called with (dictionary key, word) for every word picked from the candidates. */
    var onPick: ((key: String, word: String) -> Unit)? = null

    /** "typed → corrected" hint when the shown candidates came from a corrected input, else null. */
    var correctionHint: String? = null
        private set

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
        // v1.0.2 opt (stability): a correction candidate is built from the
        // corrected syllables, which can in principle be longer than the typed
        // ones — never index past the syllables actually typed. Clamping only
        // drops input that is already converted, so the committed text is unchanged.
        val count = candidate.syllables.coerceIn(0, syllables.size)
        val key = syllables.subList(0, count).joinToString(" ") { it.key }
        onPick?.invoke(key, candidate.text)
        val remaining = engine.remainingRaw(syllables, count)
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

    /**
     * Whether the syllables can be converted using exact dictionary matches only.
     * Complete syllables must be fully covered by exact matches (user words count):
     * "woaizhongguo" converts as 我爱 + 中国 even though the whole phrase isn't
     * in the dictionary. A trailing incomplete syllable is still being typed, so
     * it converts only when some real phrase continues the typed key ("nih" ->
     * 你好); otherwise the input is a mistype ("nihap") and correction may fire.
     */
    private fun exactlyConvertible(syl: List<Syllable>, dict: ConversionDictionary, exact: (String) -> List<ConversionDictionary.Entry>, fullPrefix: List<ConversionDictionary.Entry>? = null): Boolean {
        val complete = if (syl.last().complete) syl.size else syl.size - 1
        val ok = BooleanArray(complete + 1) { it == complete }
        for (i in complete - 1 downTo 0) {
            for (count in 1..(complete - i)) {
                val key = syl.subList(i, i + count).joinToString(" ") { it.key }
                val hit = userWords?.exact(key, 1)?.isNotEmpty() == true || exact(key).isNotEmpty()
                if (hit && ok[i + count]) { ok[i] = true; break }
            }
        }
        if (!ok[0]) return false
        if (complete < syl.size) {
            val fullKey = syl.joinToString(" ") { it.key }
            // v1.0.3 opt: the caller passes the main loop's already-computed
            // prefix completions for this same full key when it has them, so
            // this existence check does not rescan the whole matching range.
            // A non-empty top-40 list and a top-1 lookup agree on emptiness,
            // so the check is identical; corrected syllables pass nothing and
            // keep the direct lookup.
            val continued = (fullPrefix ?: dict.prefix(fullKey, 1)).isNotEmpty()
                || userWords?.prefix(fullKey, 1)?.isNotEmpty() == true
            if (!continued) return false
        }
        return true
    }

    private fun invalidate() {
        cachedSyllables = null
        cachedCandidates = null
    }

    private fun computeCandidates(): List<Candidate> {
        val syl = syllables
        if (syl.isEmpty()) {
            correctionHint = null
            return emptyList()
        }
        val dict = engine.dictionary
        // v1.0.2 opt: one keystroke recomputes candidates from scratch, and the
        // same dictionary keys are looked up several times in that one pass —
        // the main loop looks a key up, then exactlyConvertible's DP looks it up
        // again, then each correction candidate looks it up once more — and the
        // fuzzy variants of a shared prefix are rebuilt for every count. Both
        // are pure functions of this input, so memoize them for this pass only:
        // no behaviour change, just fewer redundant lookups. The cache dies with
        // the call, so a dictionary change can never go stale. The cached list
        // is capped at FULL_LIMIT, which covers every lookup in this pass (main
        // loop at most FULL_LIMIT, variants and corrections at most
        // VARIANT_LIMIT, the DP only checks presence), and dict.exact returns
        // entries in the same file order for any limit, so .take(limit) on the
        // cached list is exactly the limited lookup.
        val exactCache = HashMap<String, List<ConversionDictionary.Entry>>()
        fun exactCached(key: String): List<ConversionDictionary.Entry> =
            exactCache.getOrPut(key) { dict.exact(key, FULL_LIMIT) }
        val fuzzyCache = HashMap<String, List<String>>()
        fun fuzzyCached(keys: List<String>): List<String> =
            fuzzyCache.getOrPut(keys.joinToString(" ")) { engine.fuzzyVariants(keys, options) }
        // v1.0.3 opt: the main loop's prefix completions for the full key,
        // reused by exactlyConvertible's continuation check below (see there).
        var fullPrefix: List<ConversionDictionary.Entry>? = null
        val seen = HashSet<String>()
        val result = ArrayList<Candidate>()
        val lastIncomplete = !syl.last().complete
        for (count in syl.size downTo 1) {
            val base = syl.subList(0, count)
            val baseKey = base.joinToString(" ") { it.key }
            val limit = if (count == syl.size || count == 1) FULL_LIMIT else PARTIAL_LIMIT
            // Rank this count's entries by frequency: user words are pinned first,
            // exact matches keep their frequency, fuzzy matches count at 1/8 so an
            // exact match still wins but a much more common fuzzy word surfaces
            // (e.g. "si" -> 是, while "zhao" still keeps 找 first).
            // When the last syllable is still being typed, prefix completions join
            // the same ranking instead of being appended after it: a very common
            // completion (e.g. "zha" -> 找/照) would otherwise sit behind 40
            // exact matches for the shorter key. A completion is less certain than
            // an exact match of what was typed, so it counts at 1/2; a fuzzy
            // prefix completion counts at 1/16 (fuzzy and incomplete at once).
            val scored = HashMap<String, Scored>()
            // v1.0.3-4.1: whole-syllable fuzzy exact matches (a word whose pinyin
            // is a fuzzy variant of the typed syllables, e.g. "sa" fuzzy "sha" ->
            // 沙), for the top-10 floor below. Only the full-length pass fills it.
            val fuzzyExact = HashSet<String>()
            fun put(entry: ConversionDictionary.Entry, score: Long) {
                if (entry.word in seen) return
                val prev = scored[entry.word]
                if (prev == null || score > prev.score) scored[entry.word] = Scored(entry, score)
            }
            // v1.0.2 merge (opt + accuracy): cached lookups from opt, order-preserving
            // user-word pinning + prefix completions (incl. fuzzy final syllable) from accuracy.
            userWords?.let { for ((i, e) in it.exact(baseKey, limit).withIndex()) put(e, Long.MAX_VALUE - i) }
            for (e in exactCached(baseKey).take(limit)) put(e, e.freq.toLong())
            val variants = fuzzyCached(base.map { it.key })
            for (variant in variants)
                for (e in exactCached(variant).take(VARIANT_LIMIT)) {
                    // A word that is already an exact match of what was typed is
                    // not a fuzzy match, even if it also matches a variant.
                    if (count == syl.size && e.word !in scored) fuzzyExact.add(e.word)
                    put(e, e.freq.toLong() / FUZZY_PENALTY)
                }
            if (count == syl.size) {
                // user words whose pinyin starts with what was typed, still pinned first
                userWords?.let { for ((i, e) in it.prefix(baseKey, FULL_LIMIT).withIndex()) put(e, Long.MAX_VALUE - i) }
                if (lastIncomplete) {
                    val completions = dict.prefix(baseKey, PREFIX_LIMIT)
                    fullPrefix = completions
                    for (e in completions) put(e, e.freq.toLong() / PREFIX_PENALTY)
                    // fuzzy variants of the unfinished last syllable, as prefixes:
                    // "sa" also completes to 上/商 (via fuzzy "sha" -> shang), not just 沙
                    for (variant in variants)
                        for (e in dict.prefix(variant, VARIANT_PREFIX_LIMIT))
                            put(e, e.freq.toLong() / FUZZY_PREFIX_PENALTY)
                    // v1.0.4-4.1: fuzzy variants of the unfinished last syllable
                    // itself, as prefixes. The whole-key variants above only swap
                    // complete syllables, so a one-letter tail ("nih" -> "h") or a
                    // tail that is a syllable prefix, not a syllable ("nizh" ->
                    // "zh", "nizho" -> "zho"), never got a fuzzy form:
                    // fuzzyAlternates drops length-1 tails and any alternate
                    // that is not a whole syllable. A fuzzy tail still counts
                    // at 1/16, like any other fuzzy prefix completion, and it
                    // never feeds exactlyConvertible's continuation check
                    // (fullPrefix stays exact-only), so a mistype still
                    // corrects the same way.
                    for (tail in engine.fuzzyPrefixVariants(syl.last().key, options)) {
                        val tailKey = (base.dropLast(1).map { it.key } + tail).joinToString(" ")
                        // v1.0.5 opt: skip a tail whose key the whole-key variant
                        // prefix loop above already looked up (same key, same
                        // limit 8, same 1/16 penalty) — e.g. "zha" -> tail "za"
                        // is also a whole-key fuzzy variant of "zha". put()
                        // would dedupe the results anyway; this just skips the
                        // redundant trie walk. No behaviour change.
                        if (tailKey in variants) continue
                        for (e in dict.prefix(tailKey, VARIANT_PREFIX_LIMIT))
                            put(e, e.freq.toLong() / FUZZY_PREFIX_PENALTY)
                    }
                }
            }
            val taken = scored.values.sortedByDescending { it.score }.take(limit).toMutableList()
            if (count == syl.size && taken.size > FLOOR_TOP) {
                // v1.0.3-4.1 floor: a whole-syllable fuzzy exact match is guaranteed
                // into the top 10 — but only when it is buried deep (natural rank
                // 21+, past the second page of the candidate grid, effectively
                // invisible). The most-buried one moves to 10th place, e.g. "sa"
                // fuzzy "sha" -> 沙, rank ~32, buried under high-frequency prefix
                // completions like 三/上/散. Matches sitting just outside the
                // top 10 (ranks 11-20) are one swipe away and stay in frequency
                // order: without this gate the floor would promote 屎 over 事
                // for "si" (both fuzzy "shi", 屎 merely the rarest of the set),
                // which would make a very common input worse. The top 9 entries
                // never move, so exact matches and high-frequency completions
                // keep their places and the strip's first 3 slots are untouched.
                // Promoting every fuzzy exact match would displace exact matches
                // (撒/洒) and, for "zha", push 找/照 out of the top 10 — hence
                // one slot, not a block.
                val buried = taken.withIndex()
                    .filter { (i, s) -> i >= FLOOR_DEEP && s.entry.word in fuzzyExact }
                    .minByOrNull { (_, s) -> s.score }
                if (buried != null) {
                    taken.removeAt(buried.index)
                    taken.add(FLOOR_TOP - 1, buried.value)
                }
            }
            taken.forEach {
                result.add(Candidate(it.entry.word, count))
                seen.add(it.entry.word)
            }
        }
        // Correction (fallback): only when the typed input cannot be converted at
        // all by exact matches — e.g. a mistyped key like "nihap". A valid input
        // whose full phrase just isn't in the dictionary (e.g. "woaizhongguo" ->
        // 我爱中国) converts fine through shorter exact matches and must not be
        // "corrected". Correct input is untouched for the same reason.
        var hint: String? = null
        if (options.correction != CorrectionStrength.OFF && !exactlyConvertible(syl, dict, ::exactCached, fullPrefix)) {
            val correctedResults = ArrayList<Candidate>()
            fun addCorrected(entries: List<ConversionDictionary.Entry>, count: Int) {
                for (e in entries) if (seen.add(e.word)) correctedResults.add(Candidate(e.word, count))
            }
            // Rank corrections by how well the whole corrected input matches the dictionary:
            // a correction whose full pinyin is a real phrase (nihao -> 你好) wins over
            // one that only matches part of the input (niano -> 年).
            val ranked = engine.corrections(raw.toString(), options.correction).map { corrected ->
                val key = engine.segment(corrected).joinToString(" ") { it.key }
                val userHit = userWords?.exact(key, 1)?.isNotEmpty() == true
                val bestFreq = if (userHit) Int.MAX_VALUE
                    else exactCached(key).firstOrNull()?.freq ?: 0
                corrected to bestFreq
            }.sortedByDescending { it.second }
            for ((corrected, _) in ranked) {
                val correctedSyl = engine.segment(corrected)
                if (correctedSyl.isEmpty()) continue
                // only accept a correction that is itself a fully convertible word:
                // a half-typed correction (e.g. "woaiz" for "woaix") would otherwise
                // surface with a bogus hint while the user is still typing
                if (!correctedSyl.all { it.complete }) continue
                if (!exactlyConvertible(correctedSyl, dict, ::exactCached)) continue
                val before = correctedResults.size
                for (count in correctedSyl.size downTo 1) {
                    val key = correctedSyl.subList(0, count).joinToString(" ") { it.key }
                    userWords?.let { addCorrected(it.exact(key, VARIANT_LIMIT), count) }
                    addCorrected(exactCached(key).take(VARIANT_LIMIT), count)
                }
                if (correctedResults.size > before) {
                    // one correction only: the best one that produced candidates
                    hint = "${engine.rawText(raw.toString())} → ${engine.rawText(corrected)}"
                    break
                }
            }
            if (correctedResults.isNotEmpty()) {
                // Correction is the fallback tier: it goes after the full-length
                // exact/fuzzy/prefix candidates, ahead of shorter partial matches,
                // never ahead of a full exact match (v1.0.2-4.3).
                val insertAt = result.indexOfFirst { it.syllables < syl.size }.takeIf { it >= 0 } ?: result.size
                result.addAll(insertAt, correctedResults)
            }
        }
        correctionHint = hint
        return result
    }

    companion object {
        private const val FULL_LIMIT = 40
        private const val PARTIAL_LIMIT = 8
        private const val VARIANT_LIMIT = 8
        private const val FUZZY_PENALTY = 8L
        private const val PREFIX_LIMIT = 40
        private const val VARIANT_PREFIX_LIMIT = 8
        private const val PREFIX_PENALTY = 2L
        private const val FUZZY_PREFIX_PENALTY = 16L
        /** Top-10 window for the v1.0.3-4.1 fuzzy-exact floor (0-based index 9). */
        private const val FLOOR_TOP = 10
        /** Only a fuzzy exact match buried at or beyond this rank is rescued (2x the window). */
        private const val FLOOR_DEEP = 2 * FLOOR_TOP
        private const val MAX_ROUNDS = 64
    }

    private data class Scored(val entry: ConversionDictionary.Entry, val score: Long)
}
