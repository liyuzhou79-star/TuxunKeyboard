// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import kotlin.math.ln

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

    /**
     * Whether each ASCII letter in [raw] was typed uppercase, in order
     * (v1.0.8-10 caps lock). The raw buffer itself stays lowercase so
     * dictionary lookup is untouched; the case is only re-applied when the
     * input is shown or committed as plain text (see [applyCase]).
     * Apostrophes and non-letters (e.g. zhuyin) have no entry.
     */
    private val rawUpper = ArrayList<Boolean>()

    /** Pinyin feature options (fuzzy, correction, ...); defaults are all on. */
    var options: PinyinOptions = PinyinOptions.DEFAULT

    /** User words, consulted before the system dictionary so custom words rank first. */
    var userWords: UserWordSource? = null

    /** Learned-frequency stores (v1.0.43): null in tests / zhuyin, so no boost there. */
    var userPickStore: UserPickStore? = null
    var historyBigram: HistoryBigram? = null

    /** Word committed just before this composition, for bigram scoring (set by the handler). */
    var prevWord: String? = null

    /** Called with (dictionary key, word) for every word picked from the candidates. */
    var onPick: ((key: String, word: String) -> Unit)? = null

    /**
     * "typed → corrected" hint when the shown candidates came from a corrected input, else null.
     * Computed on demand (v1.0.7-1.3): reading it first triggers the candidate computation, so a
     * direct read always returns the fresh value instead of the stale value left by the previous
     * input. When candidates are already cached this costs nothing.
     */
    val correctionHint: String?
        get() {
            candidates
            return correctionHintBacking
        }

    private var correctionHintBacking: String? = null

    val isComposing get() = raw.isNotEmpty()
    val rawInput: String get() = raw.toString()

    val syllables: List<Syllable>
        get() = cachedSyllables ?: engine.segment(raw.toString()).also { cachedSyllables = it }

    /** Text shown underlined in the editor while composing. */
    val composingText: String get() = applyCase(engine.display(syllables))

    val candidates: List<Candidate>
        get() {
            cachedCandidates?.let { return it }
            // v1.0.8-1.3: computeCandidates itself never reads candidates or
            // correctionHint, so there is no re-entrancy path in current
            // code — but it does call out to userWords, an external
            // callback, and an implementation that reads the composer back
            // would recurse without bound (each re-entry recomputing from
            // scratch). A re-entrant read therefore gets an empty list
            // instead of a new computation; the outer computation still
            // finishes and caches normally. Normal reads are unaffected:
            // the flag is only set during the computation itself, and
            // try/finally resets it even if the computation throws.
            if (computingCandidates) return emptyList()
            computingCandidates = true
            try {
                return computeCandidates().also { cachedCandidates = it }
            } finally {
                computingCandidates = false
            }
        }

    /** True while [computeCandidates] is running (v1.0.8-1.3 guard above). */
    private var computingCandidates = false

    /** Appends [codePoint] if it belongs to the composition. Returns false if the caller should handle it. */
    fun type(codePoint: Int): Boolean {
        if (!engine.accepts(codePoint, raw)) return false
        raw.appendCodePoint(engine.normalize(codePoint))
        // v1.0.8-10: remember the typed case per letter. The buffer stays
        // lowercase for lookup (PinyinEngine.normalize lowercases), so a
        // caps-locked 'A' would otherwise come back out as 'a'.
        if (codePoint in 'A'.code..'Z'.code || codePoint in 'a'.code..'z'.code)
            rawUpper.add(Character.isUpperCase(codePoint))
        invalidate()
        return true
    }

    /** Removes the last raw character. Returns false if nothing was composing. */
    fun backspace(): Boolean {
        if (raw.isEmpty()) return false
        val removed = raw.codePointBefore(raw.length)
        raw.setLength(raw.length - Character.charCount(removed))
        // v1.0.8-10: keep the case record aligned with the raw buffer
        if ((removed in 'a'.code..'z'.code || removed in 'A'.code..'Z'.code) && rawUpper.isNotEmpty())
            rawUpper.removeAt(rawUpper.lastIndex)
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
        val text = applyCase(engine.rawText(raw.toString()))
        reset()
        return text
    }

    fun reset() = replaceRaw("")

    private fun replaceRaw(s: String) {
        // v1.0.8-10: the remaining text is the suffix of the old buffer's
        // letters (syllables partition the raw input in order), so drop the
        // case entries of the consumed leading letters.
        val lettersLeft = s.count { it in 'a'..'z' || it in 'A'..'Z' }
        val consumed = (rawUpper.size - lettersLeft).coerceIn(0, rawUpper.size)
        if (consumed > 0) rawUpper.subList(0, consumed).clear()
        raw.setLength(0)
        raw.append(s)
        invalidate()
    }

    /**
     * Re-applies the typed case (v1.0.8-10) to [text]: its ASCII letters are
     * the raw buffer's letters in order, so the i-th letter takes the case
     * the user typed for it. Non-letters (apostrophes, tones, Chinese) pass
     * through, and a text with no typed case (e.g. zhuyin) is unchanged.
     */
    private fun applyCase(text: String): String {
        if (rawUpper.isEmpty()) return text
        val out = StringBuilder(text.length)
        var letter = 0
        for (ch in text) {
            if ((ch in 'a'..'z' || ch in 'A'..'Z') && letter < rawUpper.size) {
                out.append(if (rawUpper[letter]) ch.uppercaseChar() else ch)
                letter++
            } else {
                out.append(ch)
            }
        }
        return out.toString()
    }

    /**
     * Copy another composer's typed-case record into this one (v1.0.53 §1附:
     * fallback trial composers are built fresh, so their rawUpper is empty and
     * raw candidates come back lowercase; the live composer passes itself in
     * via composeWithFallback's caseSource and the trial copies its case).
     */
    fun copyCaseFrom(other: ChineseComposer) {
        rawUpper.clear()
        rawUpper.addAll(other.rawUpper)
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

    /**
     * Whether a whole-key fuzzy variant changed only the finals of its
     * syllables (an~ang, en~eng, in~ing, un~ong), never an initial
     * (v1.0.20 final-only cap). At least one syllable must have changed.
     */
    private fun isFinalOnlyVariant(base: List<String>, variantKey: String): Boolean {
        val parts = variantKey.split(" ")
        if (parts.size != base.size) return false
        var changed = false
        for (i in base.indices) {
            val b = base[i]; val v = parts[i]
            if (b == v) continue
            changed = true
            if (initialOf(b) != initialOf(v)) return false
        }
        return changed
    }

    /**
     * v1.0.54 §C (M-C1): whether a variant key sequence is the COMPLETE ng<->n
     * conversion of the typed syllable keys, in ONE direction only: either
     * every changed syllable deletes a final g (ng->n) or every changed
     * syllable adds one (n->ng), never mixed. Completeness is directional:
     * a deletion variant must convert EVERY typed -ng syllable to -n (an
     * unchanged -n syllable is fine — it never had a g); an insertion variant
     * must flip EXACTLY ONE syllable, and that syllable must occur only once
     * in the typed key. The two clauses are both load-bearing (measured):
     * without deletion-completeness, [xin, xing] for typed [xing, xing]
     * passes and its 新型 500306 beats the intended 信心 480305; without the
     * insertion clauses, [shang, bang] for typed [shan, ban] passes and its
     * 上榜 outranks the intended 上班, and [xin, xing] for typed [xin, xin]
     * passes and breaks the xinxin control. It is stricter than the typo
     * model in one corner (a co-occurring correct -ng, e.g. [huan, ying]
     * for huangying, disqualifies the deletion variant — 欢迎 keeps #1 on
     * baseline scoring without the lift, verified by the battery), accepted
     * because no battery item needs a mixed -ng reading. un<->ong never
     * qualifies — the vowel changes too ("un"+"g" = "ung", not "ong").
     * [variant] is a split key list for the fuzzy loop, or the full result
     * key list for the per-syllable loop.
     */
    private fun isExtraGVariant(base: List<String>, variant: List<String>): Boolean {
        if (base.size != variant.size) return false
        var deletions = 0
        var insertions = 0
        var flippedBase: String? = null
        for (i in base.indices) {
            val b = base[i]; val v = variant[i]
            if (b == v) continue
            if (b + "g" == v) { insertions++; flippedBase = b }
            else if (v + "g" == b) deletions++
            else return false
        }
        if (deletions == 0 && insertions == 0) return false
        if (deletions > 0 && insertions > 0) return false
        if (deletions > 0) {
            // Deletion direction: every typed -ng syllable must have converted.
            for (i in base.indices) {
                if (base[i] == variant[i] && base[i].endsWith("ng")) return false
            }
            return true
        }
        // Insertion direction: exactly one flip, of a syllable that occurs
        // only once in the typed key (flipping one of two identical -n
        // syllables is cherry-picking, not the typo reading).
        if (insertions != 1) return false
        return base.count { it == flippedBase } == 1
    }

    // v1.0.55 §1.1 (M-C1′ v5): the direction of an ng<->n-only variant —
    // DEL when the variant deletes a final g (typed -ng -> -n), ADD when it
    // adds one (-n -> -ng). Null when the variant is not an extra-g variant
    // at all (same test as isExtraGVariant, returning the direction instead
    // of a boolean). The two functions must stay in sync: isExtraGVariant
    // is the predicate, this is the direction.
    private enum class ParityDir { DEL, ADD }
    // v1.0.56 §1.2: [flipped] is the list of positions where the variant key
    // differs from the typed key by exactly a final g (same test as
    // extraGDirection). ADD candidates flip exactly one position; DEL
    // candidates may flip several. The first-collected variant key wins
    // (fuzzy loop runs before the per-syllable loop).
    private data class ParityCand(val entry: ConversionDictionary.Entry, val dir: ParityDir, val flipped: List<Int>)
    /** One R0 entry: the parity-free ranking's word, effective score and raw dictionary frequency. */
    private data class R0Word(val word: String, val score: Long, val rawFreq: Long)

    /** Positions where [variant] differs from [base] by exactly a final g. Empty when not a pure extra-g variant (never fires when extraGDirection already returned non-null). */
    private fun flippedPositions(base: List<String>, variant: List<String>): List<Int> {
        if (base.size != variant.size) return emptyList()
        val out = ArrayList<Int>()
        for (i in base.indices) {
            val b = base[i]; val v = variant[i]
            if (b == v) continue
            if (b + "g" == v || v + "g" == b) out.add(i) else return emptyList()
        }
        return out
    }

    private fun extraGDirection(base: List<String>, variant: List<String>): ParityDir? {
        if (base.size != variant.size) return null
        var deletions = 0
        var insertions = 0
        var flippedBase: String? = null
        for (i in base.indices) {
            val b = base[i]; val v = variant[i]
            if (b == v) continue
            if (b + "g" == v) { insertions++; flippedBase = b }
            else if (v + "g" == b) deletions++
            else return null
        }
        if (deletions == 0 && insertions == 0) return null
        if (deletions > 0 && insertions > 0) return null
        if (deletions > 0) {
            for (i in base.indices) {
                if (base[i] == variant[i] && base[i].endsWith("ng")) return null
            }
            return ParityDir.DEL
        }
        if (insertions != 1) return null
        return if (base.count { it == flippedBase } == 1) ParityDir.ADD else null
    }

    /**
     * v1.0.56 §1.2 (v6 admission — finer D). [r0] is the v5 parity-free ranking
     * (exact + prefix + fuzzy, no per-syllable, no assembly); [r0prime] is the
     * fuller parity-free ranking WITH the per-syllable layer at plain /16
     * rates (snapshotted just before this block, no assembly yet). [base] is
     * the typed syllable keys; [cands] the parity candidates.
     *
     * For each candidate w with raw frequency f:
     * - rW' = rank w would take at full frequency in R0' (1 + R0' entries,
     *   other than w itself, scoring above f); D' = the word at rW' in R0'
     *   minus w itself — the word w would displace in the fuller ranking.
     * - D' counts as D (the reference) iff it is a TRUE incumbent: it has a
     *   per-syllable-correction key differing from [base] in exactly one
     *   position i, i in w's flipped positions, AND w's direction is ADD
     *   (see trueIncumbentKey). A DEL flip's syllable-layer reading stays on
     *   the typed g-side (sang->dang) and is a ghost, not an incumbent; a
     *   correction on any other syllable (jing tian -> jing yan, xin fu ->
     *   xin gu) is a different typo, not the parity reading.
     * - Otherwise D falls back to the v5 definition on R0 (rW, D = R0 word at
     *   rW). Incumbency is judged on R0' (a candidate already at rank <= t
     *   there, with f not above the word over it, is admitted outright and
     *   does not count as a challenger).
     * - Uniqueness / DEL / ADD gates are v4′-on-v6 (v1.0.58 §1.3): only
     *   THETA_DEL moves 1.0 → 1.2 (window (1.0011, 1.537]); the DEL branch
     *   keeps the uniqueness clause (F_DEL 50000, THETA_ADD 5.0), now
     *   against the (possibly new) D_raw.
     * - No D anywhere (both rankings shorter than the target rank): v5 NOD
     *   handling (ADD admitted, DEL needs F_DEL).
     * Rejected candidates keep their plain fuzzy / per-syllable scores.
     */
    private fun parityAdmission(
        r0: List<R0Word>, r0prime: List<R0Word>, base: List<String>,
        cands: Map<String, ParityCand>
    ): Map<String, Boolean> {
        val incumbent = HashSet<String>()
        val dRawOf = HashMap<String, Long>()
        for ((word, cand) in cands) {
            val f = cand.entry.freq.toLong()
            val rWPrime = 1 + r0prime.count { it.word != word && it.score > f }
            val rankWPrime = r0prime.indexOfFirst { it.word == word } // -1 when absent
            if (rankWPrime >= 0 && rankWPrime + 1 <= rWPrime) {
                val aboveScore = if (rankWPrime == 0) null else r0prime[rankWPrime - 1].score
                if (aboveScore == null || f <= aboveScore) incumbent.add(word)
            }
            val dPrime = r0prime.filter { it.word != word }.getOrNull(rWPrime - 1)
            val qual = dPrime?.let { trueIncumbentKey(it.word, base, cand.flipped, cand.dir) }
            if (dPrime != null && qual != null) {
                dRawOf[word] = dPrime.rawFreq
            } else {
                val rW = 1 + r0.count { it.word != word && it.score > f }
                val d = r0.getOrNull(rW - 1)
                if (d != null) dRawOf[word] = d.rawFreq
            }
        }
        val challengers = cands.filterKeys { it !in incumbent }
        val out = HashMap<String, Boolean>()
        for ((word, cand) in cands) {
            if (word in incumbent) { out[word] = true; continue }
            val f = cand.entry.freq.toLong()
            val dRaw = dRawOf[word]
            if (dRaw == null) {
                out[word] = cand.dir == ParityDir.ADD || f >= PARITY_F_DEL
                continue
            }
            val overWords = challengers.entries
                .filter { it.value.entry.freq.toLong() > dRaw }.map { it.key }.toSet()
            out[word] = when (cand.dir) {
                ParityDir.DEL -> overWords == setOf(word) && f >= PARITY_F_DEL &&
                    f >= PARITY_THETA_DEL * dRaw
                ParityDir.ADD -> overWords == setOf(word) && f >= PARITY_THETA_ADD * dRaw
            }
        }
        return out
    }

    /**
     * v1.0.56 §1.2: does [word] have a per-syllable-correction key that makes
     * it a TRUE incumbent for a parity candidate flipping [flipped] positions
     * in direction [dir]? The key must differ from [base] in exactly one
     * position i, i in [flipped], via correctSyllable — the same enumeration
     * as the per-syllable loop (every spelling of base[i], dictKey-mapped,
     * exact() top VARIANT_LIMIT, freq >= CORRECTED_MIN_FREQ). Returns the
     * qualifying key + the (spelling, alt) that produced it, or null.
     * dir must be ADD: a DEL flip's syllable-layer reading keeps the typed
     * g-side (sang->dang, jing->jin is the flip itself) and is a ghost.
     */
    private fun trueIncumbentKey(
        word: String, base: List<String>, flipped: List<Int>, dir: ParityDir
    ): Triple<List<String>, String, String>? {
        if (dir != ParityDir.ADD) return null
        val dict = engine.dictionary
        for (i in flipped) {
            for (spelling in engine.spellings(base[i])) {
                for (alt in engine.correctSyllable(spelling, options.correction)) {
                    val resultKeys = base.mapIndexed { j, s -> if (j == i) engine.dictKey(alt) else s }
                    if (resultKeys[i] == base[i]) continue
                    val key = resultKeys.joinToString(" ")
                    val hit = dict.exact(key, VARIANT_LIMIT)
                        .firstOrNull { it.word == word && it.freq >= CORRECTED_MIN_FREQ }
                        ?: continue
                    return Triple(resultKeys, spelling, alt)
                }
            }
        }
        return null
    }

    // (flippableNg removed with the insertion-completeness clause: the
    // insertion rule below counts flips instead of testing flippability.)

    /** The initial consonant of a pinyin syllable ("" for a vowel-initial syllable). */
    private fun initialOf(syllable: String): String = when {
        syllable.startsWith("zh") || syllable.startsWith("ch") || syllable.startsWith("sh") -> syllable.substring(0, 2)
        syllable.isNotEmpty() && syllable[0] in 'b'..'z' && syllable[0] !in "aeiou" -> syllable.substring(0, 1)
        else -> ""
    }

    private fun invalidate() {
        cachedSyllables = null
        cachedCandidates = null
        // the backing field is cleared too, though the getter recomputes it
        // on the next read anyway, so a stale hint can never be observed
        correctionHintBacking = null
    }

    /**
     * Whether [corrected] is a tail edit of [typed] (v1.0.32): it differs
     * only inside its last syllable — a substitution or transposition
     * there ("woaichifam" -> "woaichifan", "woaizhonggio" ->
     * "woaizhongguo") — or it drops the typed input's last letter. An
     * insertion in the middle ("nihaoo" -> "niahaoo", "hello" ->
     * "helalo") or a change to an earlier syllable ("nihaoo" ->
     * "bihaoo") is a different word, not a mistyped tail. Both strings
     * are apostrophe-stripped; the last syllable's span is measured on
     * its raw spelling, not its dictionary key ("in" -> "yin").
     */
    private fun isTailEdit(typed: String, corrected: String, correctedSyl: List<Syllable>): Boolean {
        if (correctedSyl.isEmpty()) return false
        val lastStart = corrected.length - correctedSyl.last().raw.length
        if (lastStart < 0) return false
        if (corrected.length == typed.length - 1 && corrected == typed.dropLast(1)) return true
        if (corrected.length != typed.length) return false
        for (i in typed.indices) {
            if (typed[i] != corrected[i] && i < lastStart) return false
        }
        return true
    }

    /**
     * Assembles a phrase from a full syllable-key sequence [keys] (v1.0.32):
     * splits the keys into consecutive dictionary words covering every
     * syllable — e.g. [wo, ai, zhong, guo] -> 我爱 + 中国 = 我爱中国,
     * a phrase no single dictionary word spells. Returns the phrase and
     * its weakest component frequency, or null when no split qualifies.
     *
     * The split is chosen by fewest chunks first, then highest total log
     * frequency: real multi-syllable words pin their characters down
     * (意思, not 一四; 吃饭, not 吃翻), while single characters take
     * their most frequent reading, which is often the wrong one — so
     * fewest chunks is the disambiguator, and the tie-break only orders
     * splits with the same shape. Each chunk takes its highest-frequency
     * word; a chunk below [ASSEMBLY_MIN_FREQ] kills the split.
     *
     * Shape gate: at least two chunks, at most [maxSingles]
     * single-syllable chunks (1 by default; 0 when the assembly is used
     * as a convertibility proof for a correction — a trailing particle
     * like 哦 must not prove a phrase).
     * An all-singles split is just concatenation guessing ("woaizhonggu"
     * mid-typing would read 我爱中谷). The caller also gates on the full key
     * having no exact word at all: a real word for the key is already
     * shown in the pass, and a composed guess must not displace it
     * ("henjiumeijian": 很久每件 outranked the real word 很久没见).
     *
     * After the split is rebuilt, [rerankAssemblyChunks] may swap a
     * multi-syllable chunk's top word for a lower-frequency one when the
     * two-character word across the seam is a real dictionary word
     * (v1.0.35: "he bei shui" reaches 喝杯水 because 杯水 is a word and
     * 北水 is not). The split itself never changes, and single-syllable
     * chunks always keep their top word.
     */
    private fun assemblePhrase(keys: List<String>, exact: (String) -> List<ConversionDictionary.Entry>, maxSingles: Int = 1): Pair<String, Long>? {
        val n = keys.size
        if (n < 2) return null
        // best[i]: (chunks, total log freq) of the best split of keys[i..n), null = no cover.
        val best = arrayOfNulls<Pair<Int, Double>>(n + 1)
        val choice = IntArray(n + 1) { -1 }
        best[n] = 0 to 0.0
        for (i in n - 1 downTo 0) {
            var bestHere: Pair<Int, Double>? = null
            var bestJ = -1
            for (j in i + 1..n) {
                val suffix = best[j] ?: continue
                val key = keys.subList(i, j).joinToString(" ")
                val word = exact(key).firstOrNull() ?: continue
                if (word.freq < ASSEMBLY_MIN_FREQ) continue
                val cand = (suffix.first + 1) to (suffix.second + ln(word.freq.toDouble()))
                if (bestHere == null || cand.first < bestHere.first ||
                    (cand.first == bestHere.first && cand.second > bestHere.second)
                ) {
                    bestHere = cand
                    bestJ = j
                }
            }
            best[i] = bestHere
            choice[i] = bestJ
        }
        if (best[0] == null) return null
        val words = ArrayList<ConversionDictionary.Entry>()
        val chunkLengths = ArrayList<Int>()
        var i = 0
        while (i < n) {
            val j = choice[i]
            if (j <= i) return null // unreachable: best[0] non-null implies a chain
            val key = keys.subList(i, j).joinToString(" ")
            val word = exact(key).firstOrNull() ?: return null
            words.add(word)
            chunkLengths.add(j - i)
            i = j
        }
        if (words.size < 2) return null
        val rankedWords = rerankAssemblyChunks(keys, chunkLengths, words, exact)
        if (chunkLengths.count { it == 1 } > maxSingles) return null
        return rankedWords.joinToString("") { it.word } to rankedWords.minOf { it.freq }.toLong()
    }

    /**
     * Re-ranks the DP split's per-chunk words (v1.0.35): the split from
     * [assemblePhrase] stands, but each multi-syllable chunk may trade
     * its top word for one of its top [ASSEMBLY_TOP_WORDS] words (still
     * at or above [ASSEMBLY_MIN_FREQ]). A combination scores
     * sum(ln(chunk word freq)) + sum(ln(boundary word freq)), where a
     * boundary word is the two-character word spelled by the last
     * character of one chunk and the first character of the next
     * ("he bei shui" -> 喝杯 + 水: the seam 杯+水 spells 杯水, a real
     * word, while 河北 + 水 spells 北水, which is not). A boundary word
     * counts only at or above [ASSEMBLY_MIN_FREQ]; the seam key is the
     * two syllables around the seam, looked up with the same [exact].
     * Single-syllable chunks keep their top word — a lone character's
     * reading is set by frequency, not by its neighbour — so the
     * re-rank is word-level disambiguation, not character guessing.
     * The DP top-word combination is enumerated first and only a
     * strictly better score displaces it, so ties keep the DP result;
     * with no boundary word at all the top-word combination wins
     * outright (its per-chunk log sum is maximal), and the re-rank is
     * then a no-op. Over [ASSEMBLY_MAX_COMBOS] combinations the DP
     * words are returned unchanged (deterministic fallback).
     */
    private fun rerankAssemblyChunks(
        keys: List<String>,
        chunkLengths: List<Int>,
        words: List<ConversionDictionary.Entry>,
        exact: (String) -> List<ConversionDictionary.Entry>
    ): List<ConversionDictionary.Entry> {
        // Per-chunk candidate tables, dictionary order (top word first);
        // the all-zero combination is the DP top-word combination.
        val tables = ArrayList<List<ConversionDictionary.Entry>>(words.size)
        var pos = 0
        for ((index, length) in chunkLengths.withIndex()) {
            val key = keys.subList(pos, pos + length).joinToString(" ")
            tables.add(
                if (length >= 2) exact(key).take(ASSEMBLY_TOP_WORDS).filter { it.freq >= ASSEMBLY_MIN_FREQ }
                else listOf(words[index])
            )
            pos += length
        }
        var totalCombos = 1L
        for (table in tables) {
            totalCombos *= table.size
            if (totalCombos > ASSEMBLY_MAX_COMBOS) return words
        }
        // Chunk start offsets, for the seam syllable of each boundary.
        val starts = IntArray(chunkLengths.size)
        var at = 0
        for (i in chunkLengths.indices) {
            starts[i] = at
            at += chunkLengths[i]
        }
        // One boundary bonus lookup per (boundary, last char, first char).
        val bonusCache = HashMap<Triple<Int, String, String>, Double>()
        fun boundaryBonus(boundary: Int, lastChar: String, firstChar: String): Double =
            bonusCache.getOrPut(Triple(boundary, lastChar, firstChar)) {
                val seamKey = keys[starts[boundary] + chunkLengths[boundary] - 1] + " " + keys[starts[boundary + 1]]
                val boundaryWord = lastChar + firstChar
                val entry = exact(seamKey).firstOrNull { it.word == boundaryWord }
                if (entry != null && entry.freq >= ASSEMBLY_MIN_FREQ) ln(entry.freq.toDouble()) else 0.0
            }
        val picks = IntArray(tables.size)
        var bestCombo: List<ConversionDictionary.Entry> = words
        var bestScore = Double.NEGATIVE_INFINITY
        while (true) {
            val combo = List(tables.size) { i -> tables[i][picks[i]] }
            var score = 0.0
            for (entry in combo) score += ln(entry.freq.toDouble())
            for (b in 0 until combo.size - 1) {
                score += boundaryBonus(b, combo[b].word.last().toString(), combo[b + 1].word.first().toString())
            }
            if (score > bestScore) {
                bestScore = score
                bestCombo = combo
            }
            var p = tables.size - 1
            while (p >= 0) {
                picks[p]++
                if (picks[p] < tables[p].size) break
                picks[p] = 0
                p--
            }
            if (p < 0) break
        }
        return bestCombo
    }

    /**
     * Assembles [keys] (the segmenter's split); if that fails, tries the
     * alternative full-syllable splits of [raw] (v1.0.32). The segmenter
     * picks one split and a phrase can hide behind another
     * ("wananshuijiao": the segmenter reads wa+nan, but wan+an+shui+jiao
     * is 晚安睡觉). Alternatives are a fallback only: when the primary
     * split assembles, it stands — an alternative like [xi, huan, a] for
     * "xihuna" would otherwise add 喜欢啊 noise above the exact reading
     * 西湖那. Fewest pieces first, at most 8 splits.
     */
    private fun assembleWithFallback(keys: List<String>, raw: String, exact: (String) -> List<ConversionDictionary.Entry>): Pair<String, Long>? {
        assemblePhrase(keys, exact)?.let { return it }
        val alternatives = engine.mixedSegmentations(raw)
            .filter { segs -> segs.all { !it.isInitial } }
            .sortedBy { it.size }
            .take(8)
        for (segs in alternatives) {
            val altKeys = segs.map { engine.dictKey(it.key) }
            if (altKeys == keys) continue
            assemblePhrase(altKeys, exact)?.let { return it }
        }
        return null
    }

    /**
     * Learned-frequency boost for one exact-layer word (v1.0.43): the
     * unigram half counts how often this system word was picked, the bigram
     * half counts whether it directly followed the previously committed word.
     * score = F x (1 + 0.1 x min(U, 10)) x (1 + w_pool), capped at 3F.
     * Only the exact layer is boosted — fuzzy (freq/8), correction (1/16)
     * and prefix-completion (1/2, 1/16) scores are untouched, so a learned
     * word never climbs above an exact match through a fuzzy path, and the
     * boost never creates a candidate (a word not in the exact list scores
     * nothing here). User-word pins (Long.MAX_VALUE - i) always win: put()
     * keeps the higher score, so a boosted system score can never displace
     * a pin. Integer arithmetic throughout (no float sorting): the bigram
     * factor is (3,2) / (5,4) / (9,8) by pool, i.e. x1.5 / x1.25 / x1.125.
     * With no learning data the result is exactly F, so clean-data probes
     * are byte-identical to the pre-1.0.43 baseline; with the switch off the
     * stores are never even consulted.
     */
    private fun boostedScore(word: String, freq: Long): Long {
        if (!options.historyBigramEnabled) return freq
        val pickStore = userPickStore
        val bigram = historyBigram
        if (pickStore == null && bigram == null) return freq
        val m = pickStore?.count(word)?.coerceIn(0, 10) ?: 0
        val (bNum, bDen) = when (bigram?.poolOf(prevWord, word)) {
            0 -> 3 to 2
            1 -> 5 to 4
            2 -> 9 to 8
            else -> 1 to 1
        }
        if (m == 0 && bNum == 1) return freq
        return minOf(freq * (10 + m) * bNum / (10 * bDen), freq * 3)
    }

    // v1.0.50 route1: correction type of [corrected] against the typed
    // [rawText] (apostrophes stripped), for the bestFreq tie-break only.
    // Substitution 0 > transposition 1 > deletion 2 > insertion 3;
    // anything that is not a single edit returns 99 and falls back to
    // list order. K corrections never reach genericRanked, so they never
    // go through here.
    private fun typeRank(corrected: String, rawText: String): Int {
        val c = corrected.replace("'", "")
        val r = rawText.replace("'", "")
        if (c.length == r.length) {
            val diffs = ArrayList<Int>()
            for (i in r.indices) if (c[i] != r[i]) diffs.add(i)
            if (diffs.size == 1) return 0 // substitution
            // transposition: exactly two diffs, adjacent, swapped
            if (diffs.size == 2 && diffs[1] == diffs[0] + 1 &&
                c[diffs[0]] == r[diffs[1]] && c[diffs[1]] == r[diffs[0]]) return 1
            return 99
        }
        if (c.length == r.length - 1) return 2 // deletion
        if (c.length == r.length + 1) return 3 // insertion
        return 99
    }

    private fun computeCandidates(): List<Candidate> {
        val syl = syllables
        if (syl.isEmpty()) {
            correctionHintBacking = null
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
        // v1.0.32: words the main loop assembled (not dictionary words) —
        // the correction tier inserts ahead of them, like ahead of shorter
        // partials: a correction comes from the fixed input, an assembly
        // from the raw typo'd one ("xihuna": 喜欢 beats 西湖那).
        val assembledWords = HashSet<String>()
        // v1.0.37-0: weakest-chunk frequency of each assembled phrase
        // (assemblePhrase's second value) — the assembly-strength gate
        // in the insertAt block below reads it, not the set above.
        val assembledMinFreq = HashMap<String, Long>()
        // v1.0.41 (P1): dictionary frequency of each word the main loop
        // and the correction tier put in the list (assembled phrases are
        // not dictionary words, so they are deliberately left out — a
        // promotion against an assembled #1 fails closed). The promotion
        // below compares dictionary frequencies, not scores.
        val dictFreq = HashMap<String, Long>()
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
            // v1.0.55 §1: parity candidates for this pass + its parity-free
            // ranking R0 (snapshotted after the prefix block, before the
            // per-syllable loop). Only the full-length multi-syllable pass
            // fills them; shorter passes leave them empty.
            val parityCands = LinkedHashMap<String, ParityCand>()
            var r0snapshot: List<R0Word>? = null
            // v1.0.56 §1: R0' — the parity-free ranking WITH the per-syllable
            // layer (snapshotted after the per-syllable loop, before the
            // admission block). Only the full-length multi-syllable pass
            // fills it; shorter passes leave it empty.
            var r0primeSnapshot: List<R0Word>? = null
            // v1.0.3-4.1: whole-syllable fuzzy exact matches (a word whose pinyin
            // is a fuzzy variant of the typed syllables, e.g. "sa" fuzzy "sha" ->
            // 沙), for the top-10 floor below. Only the full-length pass fills it.
            val fuzzyExact = HashSet<String>()
            // v1.0.20: words returned by the prefix-completion loop for the
            // typed key, for the completion rescue below (fan -> 方).
            val completionWords = HashSet<String>()
            fun put(entry: ConversionDictionary.Entry, score: Long) {
                if (entry.word in seen) return
                val prev = scored[entry.word]
                if (prev == null || score > prev.score) scored[entry.word] = Scored(entry, score)
            }
            // v1.0.2 merge (opt + accuracy): cached lookups from opt, order-preserving
            // user-word pinning + prefix completions (incl. fuzzy final syllable) from accuracy.
            userWords?.let { for ((i, e) in it.exact(baseKey, limit).withIndex()) put(e, Long.MAX_VALUE - i) }
            // v1.0.43: learned-frequency boost, exact layer only (see boostedScore).
            for (e in exactCached(baseKey).take(limit)) put(e, boostedScore(e.word, e.freq.toLong()))
            val variants = fuzzyCached(base.map { it.key })
            // v1.0.20 final-only cap: a whole-key variant whose every changed
            // syllable changed only in its final (an~ang, en~eng, in~ing,
            // un~ong) scores at most the second-highest exact-match
            // frequency: a very common final-only word (zhun -> 中, freq
            // 7.7M / 8 = 960k) would otherwise outrank the exact matches,
            // while the nasal tests (lun -> 龙, long -> 论, guan -> 光/广)
            // all sit below their caps and are untouched. Initial changes
            // (si -> 是) are never capped. The cap is smooth, not flat:
            // a word above the cap scores cap*freq/(freq+cap), just under
            // the cap in frequency order — a flat cap would tie the whole
            // family at one score and let HashMap order scramble it
            // (gun -> 公/工/功/攻, run -> 龙/容/荣, zhun -> 中/种/重).
            val exactFreqs = exactCached(baseKey).take(limit).map { it.freq.toLong() }
            val finalOnlyCap = when {
                exactFreqs.size >= 2 -> exactFreqs.sortedDescending()[1]
                exactFreqs.size == 1 -> exactFreqs[0]
                else -> Long.MAX_VALUE
            }
            for (variant in variants) {
                // v1.0.55 §1 (M-C1′ v5): an ng<->n-only variant is only a
                // CANDIDATE for full-frequency scoring — it scores at the
                // plain fuzzy rate here (R0 must be parity-free, §1.1) and is
                // upgraded to full frequency below, after the pre-pass (see
                // the admission block after the per-syllable loop), iff the
                // v5 gates admit it. Multi-syllable full pass only (single
                // syllables stay fuzzy: a one-syllable variant spans a whole
                // syllable family).
                val parityDir = if (count == syl.size && syl.size >= 2)
                    extraGDirection(base.map { it.key }, variant.split(" ")) else null
                for (e in exactCached(variant).take(VARIANT_LIMIT)) {
                    // A word that is already an exact match of what was typed is
                    // not a fuzzy match, even if it also matches a variant.
                    if (count == syl.size && e.word !in scored) fuzzyExact.add(e.word)
                    if (parityDir != null && e.word !in parityCands) parityCands[e.word] = ParityCand(e, parityDir, flippedPositions(base.map { it.key }, variant.split(" ")))
                    var score = e.freq.toLong() / FUZZY_PENALTY
                    if (isFinalOnlyVariant(base.map { it.key }, variant) && score > finalOnlyCap)
                        score = finalOnlyCap * e.freq.toLong() / (e.freq.toLong() + finalOnlyCap)
                    put(e, score)
                }
            }
            if (count == syl.size) {
                // user words whose pinyin starts with what was typed, still pinned first
                userWords?.let { for ((i, e) in it.prefix(baseKey, FULL_LIMIT).withIndex()) put(e, Long.MAX_VALUE - i) }
                if (lastIncomplete) {
                    val completions = dict.prefix(baseKey, PREFIX_LIMIT)
                    fullPrefix = completions
                    for (e in completions) {
                        completionWords.add(e.word)
                        put(e, e.freq.toLong() / PREFIX_PENALTY)
                    }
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
                    // Keys already looked up in this pass, so the double-swap
                    // loop below never repeats a trie walk: the exact prefix,
                    // the whole-key variant prefixes, and the tail keys.
                    val queriedTailKeys = HashSet<String>()
                    queriedTailKeys.add(baseKey)
                    queriedTailKeys.addAll(variants)
                    for (tail in engine.fuzzyPrefixVariants(syl.last().key, options)) {
                        val tailKey = (base.dropLast(1).map { it.key } + tail).joinToString(" ")
                        // v1.0.5 opt: skip a tail whose key the whole-key variant
                        // prefix loop above already looked up (same key, same
                        // limit 8, same 1/16 penalty) — e.g. "zha" -> tail "za"
                        // is also a whole-key fuzzy variant of "zha". put()
                        // would dedupe the results anyway; this just skips the
                        // redundant trie walk. No behaviour change.
                        if (tailKey in variants) continue
                        queriedTailKeys.add(tailKey)
                        for (e in dict.prefix(tailKey, VARIANT_PREFIX_LIMIT))
                            put(e, e.freq.toLong() / FUZZY_PREFIX_PENALTY)
                    }
                    // v1.0.7-1.1: double swap — a whole-key variant of an
                    // earlier syllable combined with a fuzzy tail: "sah" needs
                    // "sha f" (沙发), which neither the whole-key variant
                    // "sha h" (沙皇) nor the tail key "sa f" reaches alone.
                    // Same 1/16 fuzzy-prefix score and same limit 8 per key,
                    // and it never feeds exactlyConvertible's continuation
                    // check (fullPrefix stays exact-only), so a mistype still
                    // corrects the same way. New tail keys are capped at
                    // DOUBLE_SWAP_LIMIT in total, fewest-changed variants
                    // first; the probe measured at most 2 new keys on 27
                    // representative inputs, so 16 is 8x headroom.
                    // A single-syllable input has no earlier syllable, so the
                    // "double swap" would chain two substitutions onto the one
                    // syllable ("na" -> "la" -> "ra") — a combination the engine
                    // never builds elsewhere, and one that crowds the v1.0.3
                    // floor word 蜡 out of the list entirely. The first tail
                    // loop above already covers the tail variants of a single
                    // syllable, so nothing is lost by skipping it here.
                    if (base.size >= 2) {
                        var doubleSwaps = 0
                        for (variant in variants) {
                            if (doubleSwaps >= DOUBLE_SWAP_LIMIT) break
                            val parts = variant.split(" ")
                            for (tail in engine.fuzzyPrefixVariants(parts.last(), options)) {
                                if (doubleSwaps >= DOUBLE_SWAP_LIMIT) break
                                val tailKey = (parts.dropLast(1) + tail).joinToString(" ")
                                if (tailKey in queriedTailKeys) continue
                                queriedTailKeys.add(tailKey)
                                doubleSwaps++
                                for (e in dict.prefix(tailKey, VARIANT_PREFIX_LIMIT)) {
                                    // v1.0.8-1.1: a double swap is two fuzzy
                                    // steps at once, so a very common word
                                    // matching a doubly-swapped key is usually
                                    // a coincidence of the huge dictionary,
                                    // not the user's word — Probe108 showed
                                    // all eight intruders that pushed 你从 /
                                    // 司法 / 你俩 out of the top 10 sit at
                                    // freq 260015–501736, while the rescue
                                    // this rule exists for, 沙发, is 235615.
                                    // Admit only words below half the
                                    // dictionary's frequency ceiling (~500k:
                                    // 中国 500000, 是否 501736). Words
                                    // already reachable through a
                                    // less-swapped key (e.g. 立场 via the
                                    // whole-key variant prefix "li ch") are
                                    // unaffected: the gate applies only here,
                                    // in the double-swap loop.
                                    if (e.freq < DOUBLE_SWAP_MAX_FREQ)
                                        put(e, e.freq.toLong() / FUZZY_PREFIX_PENALTY)
                                }
                            }
                        }
                    }
                }
                // v1.0.55 §1: snapshot R0 — the parity-free ranking for this
                // pass (exact + prefix completions + fuzzy, no per-syllable
                // corrections, no assembly yet). Same score-then-frequency
                // order as the main list below. Only the full-length
                // multi-syllable pass needs it.
                if (count == syl.size && syl.size >= 2) {
                    r0snapshot = scored.values
                        .sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.entry.freq })
                        .map { R0Word(it.entry.word, it.score, it.entry.freq.toLong()) }
                }
                // v1.0.20 per-syllable correction: each syllable of a
                // multi-syllable input may have one wrong letter
                // (substitute / transpose / delete / insert — the last
                // one is new: correctRaw has no insertion, so "zhonguo"
                // could never be corrected). A corrected syllable that
                // spells a real phrase joins at 1/16, below fuzzy
                // matches, so a typo only lowers the rank and never
                // empties the strip. Only multi-syllable input: a
                // single syllable (zao -> zai would push 在 into the
                // top 10) is already covered by the whole-input
                // correction, and a lone letter has its own tiering.
                // Each syllable is tried in every spelling the user may
                // have typed, not just its dictionary key: the segmenter
                // normalises aliases ("uo" -> "wo"), and a typo hides
                // behind the alias — "zhonguo" reads as [zhong, wo],
                // and "wo" can never become "guo" in one edit, but the
                // typed "uo" can (insert 'g'), so 中国 surfaces. The
                // corrected syllable is mapped back to its dictionary
                // key before the lookup.
                if (options.correction != CorrectionStrength.OFF && syl.size >= 2) {
                    for (i in base.indices) {
                        for (spelling in engine.spellings(base[i].key)) {
                            for (alt in engine.correctSyllable(spelling, options.correction)) {
                                val resultKeys = base.mapIndexed { j, s ->
                                    if (j == i) engine.dictKey(alt) else s.key
                                }
                                val key = resultKeys.joinToString(" ")
                                // v1.0.55 §1 (M-C1′ v5): an ng<->n-only alt is only a
                                // candidate here — plain /16 scoring (R0 must stay
                                // parity-free); upgrade after the loop iff admitted.
                                // Full pass only; the loop itself is multi-syllable only.
                                // The check runs on the FULL result key: a one-syllable
                                // fix that leaves a flippable sibling unflipped is a
                                // mixed reading, not the typo reading (see helper).
                                val parityDir = if (count == syl.size)
                                    extraGDirection(base.map { it.key }, resultKeys) else null
                                for (e in exactCached(key).take(VARIANT_LIMIT))
                                    // v1.0.31: a per-syllable correction must
                                    // be a real, reasonably common word.
                                    // Without the floor a ghost (金伊娜,
                                    // freq 153, via "ti" -> "yi") enters
                                    // the count-3 pass and, being 3
                                    // characters long, blocks the
                                    // whole-input correction's 今天 from
                                    // the top slot ("jintina"). The
                                    // battery's legitimate targets are all
                                    // >= 100k, so 10k sits 65x above the
                                    // observed ghost and 10x below them.
                                    if (e.freq >= CORRECTED_MIN_FREQ) {
                                        // v1.0.33-5: and it must never
                                        // outrank the best exact reading
                                        // of what was typed — unless it is
                                        // overwhelmingly more common. A
                                        // diagonal correction joins the main
                                        // pass at 1/16 with no tier
                                        // discipline, so a common corrected
                                        // word ("xingqiji" -> 星期一,
                                        // 99145/16 = 6196) displaces the
                                        // exact word (星期几, 5415). Same
                                        // smooth cap as the fuzzy final-only
                                        // rule above (finalOnlyCap): just
                                        // under the best exact frequency,
                                        // keeping frequency order among
                                        // corrections. But the cap must not
                                        // crush a correction that is clearly
                                        // the user's word: "xituan" ->
                                        // 喜欢 (501039) is 460x the only
                                        // literal reading 戏团 (1090), and
                                        // "henbao" -> 很好 (500592) is 176x
                                        // 很饱 (2845) — capping those to
                                        // ~1090/~2845 drops them to #2/#5.
                                        // So the cap applies only when the
                                        // correction is within
                                        // PER_SYLLABLE_CAP_RATIO of the cap
                                        // (its penalised score at most 2x
                                        // the literal reading); a correction
                                        // more common than that wins
                                        // outright, as in v1.0.20. No exact
                                        // word for the typed key ("katei"
                                        // -> 咖啡, "ka tei" has none) means
                                        // no cap at all.
                                        if (parityDir != null && e.word !in parityCands) parityCands[e.word] = ParityCand(e, parityDir, flippedPositions(base.map { it.key }, resultKeys))
                                        var score = e.freq.toLong() / CORRECTED_PENALTY
                                        if (score > finalOnlyCap && finalOnlyCap != Long.MAX_VALUE &&
                                            e.freq / finalOnlyCap <= PER_SYLLABLE_CAP_RATIO)
                                            score = finalOnlyCap * e.freq.toLong() / (e.freq.toLong() + finalOnlyCap)
                                        put(e, score)
                                    }
                            }
                        }
                    }
                }
                // v1.0.56 §1: snapshot R0' — the parity-free ranking for this
                // pass WITH the per-syllable layer (exact + prefix + fuzzy +
                // per-syllable at plain rates, no assembly yet). Same
                // score-then-frequency order as R0. Only the full-length
                // multi-syllable pass needs it.
                if (count == syl.size && syl.size >= 2) {
                    r0primeSnapshot = scored.values
                        .sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.entry.freq })
                        .map { R0Word(it.entry.word, it.score, it.entry.freq.toLong()) }
                }
                // v1.0.55 §1 (M-C1′ v5): capped-parity admission. The pre-pass
                // (R0, snapshotted above) ranks this input with exact + prefix
                // + fuzzy only; each parity candidate collected from the fuzzy
                // and per-syllable loops is admitted iff the v5 gates admit
                // it (see parityAdmission). Admitted words are upgraded to
                // full dictionary frequency here, before the pass list is
                // built; rejected ones keep the plain fuzzy / per-syllable
                // scores already in `scored` — the original rule, untouched.
                // v1.0.56 §1.2 (M-C1'' v6): the gates now read the finer D
                // (R0' true-incumbent D' if it qualifies, else the v5 D from
                // R0) and incumbency is judged on R0'.
                if (count == syl.size && syl.size >= 2 && parityCands.isNotEmpty() && r0snapshot != null) {
                    val r0 = r0snapshot
                    val r0prime = r0primeSnapshot ?: r0
                    val decisions = parityAdmission(r0, r0prime, base.map { it.key }, parityCands)
                    for ((word, admitted) in decisions) {
                        if (admitted) {
                            val cand = parityCands.getValue(word)
                            put(cand.entry, cand.entry.freq.toLong())
                        }
                    }
                }
                // v1.0.32 phrase assembly: the typed syllables may spell
                // a phrase that is not one dictionary word ("woaizhongguo"
                // -> 我爱中国 = 我爱 + 中国). Only when the dictionary has
                // no word at all for the full key: a real word for the key
                // is already shown in this pass, and a composed guess must
                // not displace it ("henjiumeijian": the assembly 很久每件
                // outranked the real word 很久没见, freq 1445 — a ghost
                // floor of 10k was the wrong gate, the word itself is the
                // reading). And not when the input minus its last letter
                // is already an exact word: a trailing extra letter
                // ("nihaoo" -> "nihao" = 你好, "zhongguoo" -> 中国) is a
                // deletion typo, not a phrase ending in 哦 — the shorter
                // reading wins and no phrase is assembled here (the
                // correction tier still handles the typo itself). The
                // phrase is scored at the correction penalty (weakest
                // component /16): it is a composed guess, not a dictionary
                // word, so it must not outrank a typo correction. It still
                // joins this full-length pass, ahead of the shorter
                // leading-prefix words. A still-typing tail may assemble a
                // wrong-but-real phrase for one keystroke ("woaichifa" ->
                // 我爱吃法); the next letter corrects it, and no hint ever
                // fires here.
                val minusLastSyl = engine.segment(raw.toString().dropLast(1))
                val minusLastIsWord = minusLastSyl.isNotEmpty() && minusLastSyl.all { it.complete } &&
                    exactCached(minusLastSyl.joinToString(" ") { it.key }).any { it.freq >= ASSEMBLY_MIN_FREQ }
                if (!minusLastIsWord && exactCached(baseKey).isEmpty()) {
                    val assembled = assembleWithFallback(base.map { it.key }, raw.toString(), ::exactCached)
                    if (assembled != null) {
                        assembledWords.add(assembled.first)
                        assembledMinFreq[assembled.first] = assembled.second
                        put(ConversionDictionary.Entry(assembled.first, assembled.second.toInt()), assembled.second / CORRECTED_PENALTY)
                    }
                }
                // v1.0.20 mixed segmentation (replaces the v1.0.8-8.1
                // all-initials DFS): the input may mix full syllables and
                // single initials at any position ("nhao" -> 你好 via
                // [n][hao], which the old DFS never tried — it only
                // enumerated [n][h][a][o]). Same gate as before: only when
                // nothing else can explain the input — no exact match, no
                // fuzzy variant, no prefix completion — so a valid input
                // like "sa" or a prefix like "zh" never reaches this.
                // Each segmentation is expanded depth-first (an Initial
                // piece tries every syllable starting with that letter, a
                // Full piece is fixed), pruned with dict.hasPrefix: a
                // partial key that no real word starts with is abandoned
                // at that depth, so the search touches only keys that can
                // still spell a real word (the "qiao ke" in "qkl" ->
                // 巧克力 proves pruning must check prefix existence, not
                // word existence — "qiao ke" is not a word, but 巧克力
                // is). The last piece decides the lookup: a Full last
                // piece is an exact key, an Initial last piece is a
                // prefix (nha -> 你好 via prefix "ni ha"). Only real
                // words enter, at the same 1/8 fuzzy score, ranked by
                // frequency; words below INITIALS_MIN_FREQ never show (a
                // gibberish string like "qqq" or "zxw" tops out at 34170
                // / 59525, well under the 100k line, so it stays empty).
                // At most INITIALS_LIMIT words join the list. User words
                // are not consulted here: a user word is keyed by full
                // syllables, and typing its initials is a bonus lookup,
                // not the main path.
                if (options.fuzzyEnabled) {
                    // v1.0.20 gate fix: the old gate measured the DP
                    // segmentation ("jtian" segments as [ji, tian], six
                    // letters, over the four-letter cap), so every mixed
                    // input whose raw string happens to segment into valid
                    // syllables never reached the search at all — "jtian"
                    // (今天), "mtian" (明天), "zyang" (这样), "xhuan"
                    // (喜欢), "sjian" (时间) all silently failed. Gate on
                    // the raw input instead: 2-8 typed letters, and at
                    // least one segmentation of 2-4 pieces with an initial
                    // in it (the piece count, not the letter count, bounds
                    // the search — a 2-piece [initial][6-letter syllable]
                    // input is 7 letters and cheap, while a 5-initial
                    // input has 5 pieces and stays out, as before).
                    val rawText = raw.toString()
                    val segs = engine.mixedSegmentations(rawText)
                    if (rawText.length in INITIALS_MIN_LETTERS..INITIALS_MAX_RAW_LETTERS
                        && segs.any { it.size in 2..4 && it.any { s -> s.isInitial } }
                        && exactCached(baseKey).isEmpty() && variants.isEmpty()
                        && (fullPrefix == null || fullPrefix.isEmpty()) && scored.isEmpty()
                    ) {
                        val topFirst = engine.commonSingleChars(rawText[0]).take(5).map { it.first[0] }.toSet()
                        val initialsWords = ArrayList<ConversionDictionary.Entry>()
                        for (segmentation in segs) {
                            if (segmentation.isEmpty()) continue
                            fun mixedDfs(depth: Int, keySoFar: String) {
                                if (depth == segmentation.size) {
                                    val last = segmentation.last()
                                    if (last.isInitial) initialsWords.addAll(dict.prefix(keySoFar, INITIALS_PER_KEY))
                                    else initialsWords.addAll(dict.exact(keySoFar, INITIALS_PER_KEY))
                                    return
                                }
                                val piece = segmentation[depth]
                                if (piece.isInitial) {
                                    for (s in engine.syllablesStartingWith(piece.key[0])) {
                                        val key = if (keySoFar.isEmpty()) s else "$keySoFar $s"
                                        if (dict.hasPrefix(key)) mixedDfs(depth + 1, key)
                                    }
                                } else {
                                    // v1.0.20: a full piece is a typed
                                    // spelling, not a dictionary key
                                    // ("in" is stored as "yin").
                                    val key = if (keySoFar.isEmpty()) engine.dictKey(piece.key) else "$keySoFar ${engine.dictKey(piece.key)}"
                                    if (dict.hasPrefix(key)) mixedDfs(depth + 1, key)
                                }
                            }
                            mixedDfs(0, "")
                        }
                        // v1.0.20: prefix() at the leaf returns a word from every
                        // leaf whose key prefixes the word's key (中国 from both
                        // "zhong gu" and "zhong guo"), so the same word enters
                        // several times and crowds the take(8) below with
                        // duplicates — zg lost 中国 and xm lost 厦门 to it.
                        // Dedup by word first (same word, same frequency).
                        initialsWords.distinctBy { it.word }.filter { it.freq >= INITIALS_MIN_FREQ }
                            .map { e ->
                                val boost = if (e.word.isNotEmpty() && e.word[0] in topFirst)
                                    INITIALS_FIRST_CHAR_BOOST else 1.0
                                e to (e.freq.toLong() * boost / FUZZY_PENALTY).toLong()
                            }
                            .sortedByDescending { it.second }
                            .take(INITIALS_LIMIT)
                            .forEach { (e, score) -> put(e, score) }
                    }
                }
            }
            // v1.0.20: ties break by dictionary frequency, so two words
            // with the same score (e.g. a capped family) still order
            // deterministically instead of by HashMap bucket order.
            val taken = scored.values.sortedWith(compareByDescending<Scored> { it.score }.thenByDescending { it.entry.freq }).take(limit).toMutableList()
            if (count == syl.size && taken.size > FLOOR_TOP) {
                // v1.0.20 completion rescue (fan -> 方): a prefix
                // completion of the typed key that is a very common word
                // (freq >= 300k) but sits just outside the top 10
                // (ranks 13-20) is moved to 9th place. The 1/2 prefix
                // penalty buries it under exact matches; without the
                // rescue 方 (347k) sits 14th for "fan". Ranks 11-12 stay
                // in frequency order (the floor's own rule — one swipe
                // away), so zha's 掌 and zhe's 證 are not touched. Only
                // the highest-frequency qualifying completion moves. Runs
                // before the floor, so the floor's 10th-place rescue
                // (杭) is not displaced.
                val rescueAt = taken.withIndex()
                    .filter { (i, s) -> i in (FLOOR_TOP + 2) until (FLOOR_TOP + 10) && s.entry.word in completionWords }
                    .maxByOrNull { (_, s) -> s.entry.freq }
                if (rescueAt != null && rescueAt.value.entry.freq >= COMPLETION_RESCUE_MIN_FREQ) {
                    taken.removeAt(rescueAt.index)
                    taken.add(FLOOR_TOP - 2, rescueAt.value)
                }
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
                // v1.0.10-2.1: the most-buried match is rescued only if it
                // is a real word, not a dictionary ghost. Before this gate
                // the floor rescued the lowest-score match unconditionally,
                // which put ghosts in the top 10 (zhun -> 噂 freq 3,
                // rank 29, pushing 尊 freq 260962 out; ran -> 瀼 freq 22;
                // san -> 磉 freq 12; 10/50 battery inputs, Probe110c).
                // When the most-buried match scores below the line there
                // is no rescue at all — the natural order stands —
                // instead of promoting the next candidate up (that would
                // rescue 樽 freq 2441 for zhun and still push 尊 out).
                if (buried != null && buried.value.score >= FLOOR_MIN_SCORE) {
                    taken.removeAt(buried.index)
                    taken.add(FLOOR_TOP - 1, buried.value)
                }
            }
            // v1.0.8-8.3 a lone letter ("n" -> 你/呢, "w" -> 我/王, "s" -> 是/三):
            // the normal pass leaves only prefix completions of that letter,
            // in dictionary file order — 你 sits 7th and 呢 37th for "n".
            // Positional insertion, after the floor and before the list is
            // built: the tier-B characters (the engine's common-single-
            // characters table, literatelanguages.com top-1000 characters,
            // every entry verified in the dictionary) are removed from
            // wherever the prefix pass put them and re-inserted in table
            // order right after the exact-match entries (tier A; empty for
            // consonants, e.g. 啊/阿 for "a"). A tier-B character that is
            // itself an exact match stays in tier A — it is not moved.
            // Tier D adds up to 4 two-character words starting with this
            // letter's syllables (freq >= 500k, fetched with the
            // trailing-space trick dict.prefix("$syllable ", 4), which
            // returns exactly two-syllable words), placed after tier B,
            // before the prefix completions. Both tiers only ever yield
            // high-frequency words, never rare ones, and both are gated on
            // fuzzyEnabled: with fuzzy off, a lone letter behaves exactly
            // as before. The list is re-capped to `limit` after insertion.
            if (options.fuzzyEnabled && count == syl.size && syl.size == 1 && syl[0].key.length == 1) {
                val letter = syl[0].key[0]
                val tierB = engine.commonSingleChars(letter)
                if (tierB.isNotEmpty()) {
                    val exactWords = exactCached(baseKey).map { it.word }.toSet()
                    val tierBNew = tierB.filter { (word, _) -> word !in exactWords }
                    val tierBNewSet = tierBNew.map { it.first }.toSet()
                    taken.removeAll { it.entry.word in tierBNewSet }
                    val tierBOrdered = tierBNew.mapNotNull { (word, syllable) ->
                        exactCached(syllable).firstOrNull { it.word == word }
                            ?.let { Scored(it, it.freq.toLong()) }
                    }
                    var insertAt = taken.indexOfFirst { it.entry.word !in exactWords }
                    if (insertAt == -1) insertAt = taken.size
                    taken.addAll(insertAt, tierBOrdered)
                    val takenWords = taken.map { it.entry.word }.toSet()
                    val tierD = ArrayList<ConversionDictionary.Entry>()
                    for (s in engine.syllablesStartingWith(letter)) {
                        for (e in dict.prefix("$s ", SINGLE_LETTER_WORD_LIMIT)) {
                            if (e.freq >= SINGLE_LETTER_WORD_MIN_FREQ) tierD.add(e)
                        }
                    }
                    val tierDTop = tierD.sortedByDescending { it.freq }
                        .filter { it.word !in takenWords }
                        .take(SINGLE_LETTER_WORD_LIMIT)
                        .map { Scored(it, it.freq.toLong()) }
                    taken.addAll(insertAt + tierBOrdered.size, tierDTop)
                    while (taken.size > limit) taken.removeAt(taken.size - 1)
                }
            }
            taken.forEach {
                result.add(Candidate(it.entry.word, count))
                seen.add(it.entry.word)
                // v1.0.41 (P1): record the dictionary frequency (assembled
                // phrases excluded — see dictFreq above).
                if (it.entry.word !in assembledWords) dictFreq[it.entry.word] = it.entry.freq.toLong()
            }
        }
        // Correction (fallback): only when the typed input cannot be converted at
        // all by exact matches — e.g. a mistyped key like "nihap". A valid input
        // whose full phrase just isn't in the dictionary (e.g. "woaizhongguo" ->
        // 我爱中国) converts fine through shorter exact matches and must not be
        // "corrected". Correct input is untouched for the same reason.
        var hint: String? = null
        // v1.0.32: a one-letter unfinished tail ("zaijiam", "xiexienim")
        // may be a typo'd whole syllable (m -> n), not the start of the
        // next one — the prefix continuation ("zai jia m" -> 在家吗)
        // cannot tell the two apart, so the correction tier arbitrates.
        // The gate is narrow on purpose: the tail must have no fuzzy
        // reading under the current options (a fuzzy tail — "nir" r->l
        // = 你来, "sih"/"dah" h->f — is a hint, not a mistake) and
        // swapping it for a same-row neighbour must still spell full
        // pinyin ("zaijiam" m->n = "zaijian"). A merely-typing input
        // whose tier then adds nothing stays hint-free ("shijiew",
        // "xiexien", "nihaoh", "woaih") via the pending-promotion rule.
        val lastSyl = syl.last()
        val tailTypo = lastSyl.key.length == 1 && !lastSyl.complete &&
            engine.fuzzyPrefixVariants(lastSyl.key, options).isEmpty() &&
            engine.hasTailSubstitution(raw.toString(), options.correction == CorrectionStrength.STRONG)
        // v1.0.33-5: caps-lock input is Latin, not pinyin — the correction
        // tier must not turn it into Chinese ("HELLO" -> "heilo" -> 黑 via
        // the l->i diagonal). Exact conversion is untouched ("NIHAO" still
        // gives 你好: the tier never runs for exactly-convertible input),
        // only corrections are suppressed. Mixed case ("Ni'Hao") keeps the
        // tier: a casual capital is not caps lock.
        val allCaps = rawUpper.isNotEmpty() && rawUpper.all { it }
        // v1.0.41 (G1b): a K (Rime-style normalization) correction bypasses
        // the exactlyConvertible gate — a K hit means the input is almost
        // certainly a mistyped canonical spelling, not a still-typing
        // prefix. Generic corrections still need the gate.
        // Credibility floor (added in implementation, see NOTES §2): a K
        // correction only opens the gate when its best reading is at least
        // CORRECTED_MIN_FREQ — the same floor the codebase already demands
        // of per-syllable corrections. Without it, the mid-typing prefix
        // "woa" (of 我爱中国) opened the tier via K4 "wao" and flashed a
        // wrong hint "woa → wao" for one keystroke, for a single rare word
        // (哇哦 9999 — one below the floor). Opening the gate is a bigger
        // deal than admitting one word once it is open, so it takes the
        // stricter bar. All six F items clear it easily (lowest: 你周
        // 20000); a user word for the corrected key counts as credible.
        val keyCorrectionList = engine.keyCorrections(raw.toString())
        val keyOpensGate = keyCorrectionList.any { corrected ->
            val key = engine.segment(corrected).joinToString(" ") { it.key }
            val userHit = userWords?.exact(key, 1)?.isNotEmpty() == true
            userHit || (exactCached(key).firstOrNull()?.freq ?: 0) >= CORRECTED_MIN_FREQ
        }
        // v1.0.59 (M0): per-word correction bookkeeping for the block sort
        // below and for the single-syllable branch (M2). wordCorrection /
        // wordCorrectionRank record which correction added each block word
        // and the word's index inside that correction's taken entries
        // (assembled words count as rank 0, their correction's first word);
        // corrBestFreqByCorrection records each correction's bestFreq from
        // the ranked list. First adder wins, same guard as `seen`.
        val wordCorrection = HashMap<String, String>()
        val wordCorrectionRank = HashMap<String, Int>()
        val corrBestFreqByCorrection = HashMap<String, Int>()
        // v1.0.59 (M0): block-internal band + first-word-first ordering.
        // topBest is the highest corrBestFreq among corrections that
        // contributed words to this block; a correction is a comparable
        // rival (in-band) when its bestFreq is within PROMOTION_RATIO of
        // topBest (the same 5x "overwhelming" line P1 already uses, in
        // reverse: beyond 5x is the long tail and does not join the
        // first-word race). Within one syllable count, in-band words come
        // first, ordered by rank inside their correction then by correction
        // bestFreq; out-of-band words keep their insertion order untouched
        // (their sort keys are all equal, so the stable sort never moves
        // them — that is what keeps dianbua byte-identical).
        // v1.0.61 (M0''): the band's absolute floor moves 500,000 ->
        // 800,000 — VARIANT_LIMIT * CONFIRM_MIN_FREQ (8 x 100,000, a
        // derived floor from existing constants, no gate value changed).
        // 500,000 was a v1.0.60 draft floor that never shipped: xhuan's
        // xihuan (501,039) cleared it by 0.2%, so xhuan's 3-member band
        // still started and its chuan words interleaved into the zhuan
        // group (12th-24th places of the full table). 800,000 kills
        // xihuan (-37.4%) and keeps fong's rong (1,038,318, +29.8%):
        // the window (501,039, 1,038,318) is 2.07x wide and 800,000 sits
        // 10.9% off its geometric midpoint. The floor may live in this
        // shared function: it cannot hurt miu (iu / jiu are far above
        // it) — only the count gate (F2) must stay out of here.
        // v1.0.62 (S1): the syllable-count key is demoted to a WITHIN-band
        // key — band status (in-band / out-of-band, same definition as
        // above) is now the primary key, syllable count only applies inside
        // one band class. Provable invariant: within the in-band group the
        // order is exactly today's (syllables desc, rank, bestFreq desc),
        // and within the out-of-band group it is exactly today's (syllables
        // desc + stable insertion order); the ONLY change is the in-band
        // group as a whole moving ahead of the out-of-band group. So fong's
        // 从/动/同/公/容 order and miu's 有/就 interleave (both inside the
        // in-band group, keys unchanged) cannot move, and the original
        // purpose of the syllable key (a correction's full-key words ahead
        // of its partials, e.g. zhongvuo's 中国 ahead of zhong's singles)
        // still holds inside each group. What this fixes: an out-of-band
        // multi-syllable word (xhuo's 熄火/喜获/细活/虚火, fong's 富翁)
        // no longer jumps an in-band first word (shuo's 说, rong's 容 and
        // its four band-mate first words).
        fun sortCorrectedBlock(block: ArrayList<Candidate>) {
            val topBest = block.maxOfOrNull { corrBestFreqByCorrection[wordCorrection[it.text]] ?: 0 } ?: 0
            val bandFloor = topBest.toLong() / PROMOTION_RATIO
            val bandAbsFloor = VARIANT_LIMIT * CONFIRM_MIN_FREQ
            fun inBand(cand: Candidate): Boolean {
                val bf = corrBestFreqByCorrection[wordCorrection[cand.text]] ?: 0
                return bf.toLong() >= bandFloor && bf.toLong() >= bandAbsFloor
            }
            block.sortWith(
                compareBy<Candidate> { if (inBand(it)) 0 else 1 }
                    .thenByDescending { it.syllables }
                    .thenBy { if (inBand(it)) wordCorrectionRank[it.text] ?: 0 else 0 }
                    .thenByDescending { if (inBand(it)) corrBestFreqByCorrection[wordCorrection[it.text]] ?: 0 else 0 }
            )
        }
        // v1.0.61 (M0''): band member count — distinct corrections in this
        // block that are in-band (ratio floor AND absolute floor, same
        // definition as inBand above, floor now 800,000 = 8 x 100,000).
        // Used ONLY by the main-tier call site (F2 below); the M2 branch
        // must NOT apply it (miu's band {iu, jiu} has just 2 members and
        // still has to reorder).
        fun bandMemberCount(block: ArrayList<Candidate>): Int {
            val topBest = block.maxOfOrNull { corrBestFreqByCorrection[wordCorrection[it.text]] ?: 0 } ?: 0
            val bandFloor = topBest.toLong() / PROMOTION_RATIO
            val bandAbsFloor = VARIANT_LIMIT * CONFIRM_MIN_FREQ
            return block.mapNotNull { wordCorrection[it.text] }.toSet().count { corr ->
                val bf = corrBestFreqByCorrection[corr] ?: 0
                bf.toLong() >= bandFloor && bf.toLong() >= bandAbsFloor
            }
        }
        if (options.correction != CorrectionStrength.OFF && !allCaps && (!exactlyConvertible(syl, dict, ::exactCached, fullPrefix) || tailTypo || keyOpensGate)) {
            val correctedResults = ArrayList<Candidate>()
            // v1.0.36-0: words of the correction block that cover their
            // whole corrected key (count == that correction's
            // correctedSyl.size). A block is "complete" when it holds at
            // least one such word; otherwise it is a partial block and
            // ranks behind a phrase assembled from the complete raw
            // input (see insertAt below). Tracked as a set, not a flag:
            // words dropped later (non-confirmation) simply are not in
            // correctedResults any more, so the check below stays exact.
            val fullKeyWords = HashSet<String>()
            // v1.0.53-1: per-word privilege — whether this block word's
            // correction covers the whole raw input (stripped length >=
            // raw stripped length). A deletion correction is shorter than
            // raw and defers behind a complete raw assembly; substitution /
            // transposition / insertion cover raw and keep the v1.0.32
            // privilege. First adder wins, same guard as `seen`.
            val wordCoversRaw = HashMap<String, Boolean>()
            val rawLenStripped = raw.toString().replace("'", "").length
            // v1.0.33-5: pending-confirmation rule — a pending promotion is
            // only confirmed by a correction that adds a word for its FULL
            // corrected key, or a partial-count word that is genuinely
            // common (freq >= CONFIRM_MIN_FREQ). A marginal partial word
            // ("woaih" -> "woaiu" -> 我啊, 67120) must not confirm the
            // pending "woaih -> woai": the input is still being typed,
            // and the hint would fire for a word nobody wants. A common
            // partial word ("shijiee" -> "zhijiee" -> 直接, 501807) still
            // confirms, as does any full-key word ("xiexienim" -> 谢谢您,
            // 42360). Tracked here per correction, reset each iteration.
            var confirmCommon = false
            var confirmFullCount = -1
            fun addCorrected(entries: List<ConversionDictionary.Entry>, count: Int, corrected: String) {
                for ((rank, e) in entries.withIndex()) if (seen.add(e.word)) {
                    wordCoversRaw[e.word] = corrected.replace("'", "").length >= rawLenStripped
                    wordCorrection[e.word] = corrected // v1.0.59 (M0)
                    wordCorrectionRank[e.word] = rank // v1.0.59 (M0)
                    correctedResults.add(Candidate(e.word, count))
                    dictFreq[e.word] = e.freq.toLong() // v1.0.41 (P1)
                    if (count == confirmFullCount) fullKeyWords.add(e.word)
                    if (count < confirmFullCount && e.freq >= CONFIRM_MIN_FREQ) confirmCommon = true
                }
            }
            // Rank corrections by how well the whole corrected input matches the dictionary:
            // a correction whose full pinyin is a real phrase (nihao -> 你好) wins over
            // one that only matches part of the input (niano -> 年).
            // v1.0.41 (R1): K corrections first, in correctRaw order; generic
            // corrections after, still by bestFreq descending. correctRaw
            // already puts K first, but the bestFreq sort below used to undo
            // that priority (a high-frequency deletion like zhu buried the
            // K9 zhua for "zhau"). Only the order changes — admission,
            // floors and VARIANT_LIMIT are untouched.
            val keySet = keyCorrectionList.toSet()
            val rankedAll = engine.corrections(raw.toString(), options.correction).map { corrected ->
                val key = engine.segment(corrected).joinToString(" ") { it.key }
                val userHit = userWords?.exact(key, 1)?.isNotEmpty() == true
                val bestFreq = if (userHit) Int.MAX_VALUE
                    else exactCached(key).firstOrNull()?.freq ?: 0
                corrected to bestFreq
            }
            val (keyRanked, genericRanked) = rankedAll.partition { (corrected, _) -> corrected in keySet }
            // v1.0.41 (G1b, second half): when the gate opened ONLY because
            // a K correction exists — the input is exactly convertible and
            // there is no tail typo — generic corrections still face the
            // closed gate ("门对它们照旧", card v1.0.41-2): only the K
            // corrections run. Otherwise a generic insertion rides the K
            // opening and buries the true reading: for "din" the K8 "ding"
            // adds nothing (all its words are already listed), while the
            // insertion "dain" -> 打印/大印 and "diyin" -> 低温/地温 filled
            // the whole top 12 and pushed 顶/丁/盯/订 out of it.
            val keyOnly = keySet.isNotEmpty() &&
                exactlyConvertible(syl, dict, ::exactCached, fullPrefix) && !tailTypo
            // v1.0.59 (M1): in keyOnly mode a generic correction is admitted
            // when its bestFreq is at least PROMOTION_RATIO times the best K
            // bestFreq (same 5x line P1 uses, borrowed not retuned): for
            // "aing" only qing (8,563,750 >= 5 x 1,019,753) passes, so the
            // admitted set is the trigger list — any other input showing up
            // here is a red. keyBestFreq is 0 only when there is no K
            // correction at all, and then nothing is admitted (fail-closed).
            // v1.0.60 (M1'): admission gains an absolute floor — a generic
            // correction is admitted only when its bestFreq is ALSO at
            // least 10 * CONFIRM_MIN_FREQ (10 x 100,000 = 1,000,000, a
            // derived floor from an existing constant, no gate value
            // changed). The 5xK line alone follows K down: with a weak K
            // (nizho, K 20,000, 5x bar just 100,000) an ordinary generic
            // (nizhi 169,005) walked in and reddened core. qing
            // (8,563,750) clears both bars; nizhi does not.
            val keyBestFreq = keyRanked.maxOfOrNull { it.second } ?: 0
            val (admittedGeneric, restGeneric) = genericRanked.partition { (_, bestFreq) ->
                keyOnly && keyBestFreq > 0 && bestFreq.toLong() >= PROMOTION_RATIO * keyBestFreq.toLong() &&
                    bestFreq.toLong() >= (10 * CONFIRM_MIN_FREQ).toLong()
            }
            val admittedSet = admittedGeneric.map { it.first }.toSet()
            // v1.0.50 route1: tie-break only — when two generic corrections
            // share bestFreq, the correction TYPE decides (substitution >
            // transposition > deletion > insertion); bestFreq stays the
            // primary key. Stable sort keeps list order for full ties.
            val rawText = raw.toString()
            // v1.0.59 (M1): in keyOnly mode the admitted generics sort in the
            // same field as the K corrections, by bestFreq (no longer two
            // concatenated runs) — qing (8,563,750) lands ahead of iang
            // (1,019,753) on frequency alone, not by fiat. Outside keyOnly
            // mode the construction is exactly today's: K in correctRaw
            // order, generics after, by bestFreq.
            val ranked = if (keyOnly) {
                (keyRanked + admittedGeneric).sortedWith(
                    compareByDescending<Pair<String, Int>> { it.second }
                        .thenBy { typeRank(it.first, rawText) }
                ) + restGeneric.sortedWith(
                    compareByDescending<Pair<String, Int>> { it.second }
                        .thenBy { typeRank(it.first, rawText) }
                )
            } else {
                keyRanked + genericRanked.sortedWith(
                    compareByDescending<Pair<String, Int>> { it.second }
                        .thenBy { typeRank(it.first, rawText) }
                )
            }
            // v1.0.7-1.2: the best-ranked correction may add no new word while
            // its best word is already shown — e.g. "shijiee" -> "shijie":
            // 世界 is already in the list, so the old rule fell through to
            // "shijier" (实际), a worse correction that displaces it. The
            // best-ranked correction wins instead: its best word (user word
            // for the full corrected key if there is one, else the first exact
            // match) is promoted to first place as the original Candidate
            // object — text and syllable count unchanged, only the order
            // moves — and the hint names it.
            //
            // The promotion is pending, not immediate: it only replaces a
            // correction that would otherwise fire. The probe showed why the
            // two naive readings both fail an acceptance:
            // - "already first, keep looking" leaves strong "shijiee" at
            //   "shijiee → shijier" with 实际 first (世界 is already first in
            //   the main-loop list, so the promotion never triggers).
            // - "take it at once" also fires for "shijiew" ("shijiew →
            //   shijie"), which must stay hint-free while it is still being
            //   typed — "shi jie w" is a prefix of 世界卫生, and the loop only
            //   runs for it at all because dict.prefix matches same syllable
            //   counts, so the continuation check cannot see it.
            // The two inputs are indistinguishable to the promotion branch
            // (same best word, same rank); they differ only in what comes
            // after: "shijiee" has a later correction ("shijier") that would
            // add words, "shijiew" has none. So a pending promotion is applied
            // only when a later correction adds words, and dropped otherwise.
            // If there is no best word at all (the full corrected phrase is
            // not in the dictionary — e.g. "woaizhongguo"), there is nothing
            // to promote, so the loop just keeps looking; that is what keeps
            // "woaizhonggup" hint-free.
            var pendingHint: String? = null
            var pendingWord: String? = null
            // v1.0.33-5 (insertAt R4): where the promoted word sat before
            // the promotion moved it to index 0 (0 = it was already first,
            // no move). Only one promotion can fire (later pending
            // branches are guarded by hint == null).
            var promotedFrom = 0
            // v1.0.54 §C (M-C2): the word a confirmed pending promotion put (or
            // kept) at index 0 — the insert guard below must not let the block
            // land ahead of it. Null until a promotion confirms.
            var promotedWord: String? = null
            var firstValidCorrection = true
            var addedCorrection = false
            for ((corrected, corrBestFreq) in ranked) {
                // v1.0.41 (G1b): in key-only mode a generic correction never
                // runs at all — it must not consume the first-valid slot,
                // set a pending hint, or add words.
                // v1.0.59 (M1): except an admitted generic (see above): it
                // runs exactly like a K correction.
                if (keyOnly && corrected !in keySet && corrected !in admittedSet) continue
                val correctedSyl = engine.segment(corrected)
                if (correctedSyl.isEmpty()) continue
                // v1.0.20: a corrected syllable counts as real when it is
                // a syllable, not when the typing-state marker calls it
                // complete — the segmenter marks a final syllable
                // incomplete whenever it is a strict prefix of a longer
                // one ("men" of "meng"), which threw away the whole
                // correction: "womem" -> "women" never surfaced because
                // "men" was marked incomplete. A half-typed correction
                // ("woaiz" -> "woaix", trailing "z" is no syllable at all)
                // is still rejected, because "z" is not a syllable.
                if (!correctedSyl.all { engine.isSyllable(it.key) }) continue
                // v1.0.32: a correction is also convertible when it is a
                // tail edit of the typed input AND its syllables assemble
                // into a phrase of multi-syllable words ("woaichifam" ->
                // "woaichifan" -> 我爱吃饭): the plain check demands a
                // dictionary continuation for a last syllable that is a
                // strict prefix ("fan" of "fang"), and no continuation
                // exists for a phrase that is not a dictionary word at
                // all. Both halves are needed: the assembly alone admits
                // word salad ("nihaoo" -> "niahaoo" -> 你啊好哦), and the
                // tail edit alone admits junk substitutions ("nihaoo" ->
                // "bihaoo" -> 必好) — either one fires hints for inputs
                // that must stay hint-free ("nihaoo") or converts plain
                // English ("hello" -> "helalo" -> 赫拉). Single words never
                // need this path — they pass the plain check already.
                val correctedKeys = correctedSyl.map { it.key }
                val tailEdit = isTailEdit(engine.rawText(raw.toString()), engine.rawText(corrected), correctedSyl)
                if (!exactlyConvertible(correctedSyl, dict, ::exactCached) &&
                    !(tailEdit && assemblePhrase(correctedKeys, ::exactCached, maxSingles = 0) != null)) continue
                // v1.0.32: only the first correction that passes the
                // validity checks may assemble a phrase — the tier's
                // contract is "the best correction wins", and an assembled
                // phrase from a worse-ranked correction ("shijiew" ->
                // "shijiee" -> 世界额) would confirm a pending promotion
                // for a merely-typing input.
                val allowAssembly = firstValidCorrection
                firstValidCorrection = false
                corrBestFreqByCorrection[corrected] = corrBestFreq // v1.0.59 (M0): band arithmetic reads this
                val before = correctedResults.size
                // v1.0.33-5: the tier is no longer single-winner — a later
                // correction still contributes its full-key words
                // ("meiyuo": "meiguo" -> 美国 wins, but "meiyou" -> 没有
                // must still surface; "zhongvuo": "zhongguo" -> 中国 behind
                // "zhongduo" -> 众多). Partial-count words stay with the
                // first correction (the shijiee pin: "zhijiee"'s 直接, two
                // of three syllables, confirms the pending promotion and
                // is dropped as a partial, leaving 世界 first).
                val counts = if (addedCorrection) listOf(correctedSyl.size)
                    else (correctedSyl.size downTo 1).toList()
                // v1.0.33-5: reset the pending-confirmation trackers for
                // this correction (see the declaration above addCorrected).
                confirmCommon = false
                confirmFullCount = correctedSyl.size
                for (count in counts) {
                    val key = correctedSyl.subList(0, count).joinToString(" ") { it.key }
                    userWords?.let { addCorrected(it.exact(key, VARIANT_LIMIT), count, corrected) }
                    // v1.0.34-1: a whole-input correction contributes its
                    // full-key dictionary words only when its best reading
                    // is reasonably common (corrBestFreq >=
                    // CORRECTION_TIER_MIN_FREQ). The gate is on the
                    // correction, not the word: rare readings of a trusted
                    // correction (田契 240, 果荚 321) stay, while a ghost
                    // correction whose best reading is itself rare
                    // (jinyina -> 金伊娜, 153) adds nothing. Partial-count
                    // words are never gated: they confirm pending
                    // promotions (shijiee -> zhijiee -> 直接).
                    if (count == correctedSyl.size && corrBestFreq < CORRECTION_TIER_MIN_FREQ) continue
                    addCorrected(exactCached(key).take(VARIANT_LIMIT), count, corrected)
                }
                // v1.0.32: the corrected phrase may be a phrase, not a
                // word ("woaizhonggup" -> "woaizhongguo" -> 我爱中国) —
                // the counts above can add nothing for it, so assemble
                // the corrected syllables the same way the main loop does
                // and let it count as this correction's candidate (with
                // the hint). Same gate as the main loop: no exact word for
                // the corrected full key at all. And only when the typed
                // input has a tail-typo shape — a one-letter incomplete
                // tail ("woaizhonggup", "woaichifam") or a single
                // unparseable syllable whose typo broke segmentation
                // ("woaizhonggio"). A mid-typing input ("woaichifa", tail
                // "fa") never assembles here: its first insertion
                // correction ("woaichifang") would otherwise add 我爱吃房
                // and fire a wrong hint while the user is still typing.
                // Mid-typing phrases come from the main loop once the
                // input is complete.
                val typedTailTypoShape = !lastSyl.complete &&
                    (lastSyl.key.length == 1 || syl.size == 1)
                if (allowAssembly && typedTailTypoShape && correctedResults.size == before) {
                    val fullKey = correctedSyl.joinToString(" ") { it.key }
                    if (exactCached(fullKey).isEmpty()) {
                        val assembled = assembleWithFallback(correctedSyl.map { it.key }, corrected, ::exactCached)
                        if (assembled != null && seen.add(assembled.first)) {
                            wordCoversRaw[assembled.first] = corrected.replace("'", "").length >= rawLenStripped
                            wordCorrection[assembled.first] = corrected // v1.0.59 (M0): assembled counts as its correction's first word
                            wordCorrectionRank[assembled.first] = 0 // v1.0.59 (M0)
                            correctedResults.add(Candidate(assembled.first, correctedSyl.size))
                            fullKeyWords.add(assembled.first)
                        }
                    }
                }
                if (correctedResults.size > before) {
                    // v1.0.33-5: no break — later corrections still add their
                    // full-key words (see the counts above). The hint is set
                    // once, by the first correction that adds words (or by
                    // the pending promotion it confirms); a later pending
                    // must never overwrite it.
                    // Pending-confirmation rule: this correction confirms
                    // the pending promotion only if it adds a word for its
                    // full corrected key (any frequency — the any{} below,
                    // including an assembled phrase) or a partial-count
                    // word that is genuinely common (confirmCommon, set by
                    // addCorrected). A marginal partial word ("woaih" ->
                    // "woaiu" -> 我啊, 67120) confirms nothing: its words
                    // are dropped, the pending stays pending, and the hint
                    // stays unset — a later correction may still confirm.
                    val confirms = confirmCommon ||
                        correctedResults.subList(before, correctedResults.size)
                            .any { it.syllables == correctedSyl.size }
                    // A correction whose words were dropped for not
                    // confirming the pending promotion does not count as
                    // "added": later corrections may still add partial
                    // words, including a common one that confirms.
                    val droppedForNonConfirmation = pendingHint != null && hint == null && !confirms
                    if (pendingHint != null && hint == null) {
                        if (!confirms) {
                            correctedResults.subList(before, correctedResults.size).clear()
                        } else {
                        val word = pendingWord!!
                        val at = result.indexOfFirst { it.text == word }
                        if (at >= 0) {
                            if (at > 0) {
                                val moved = result.removeAt(at)
                                result.add(0, moved)
                                promotedFrom = at
                            }
                            hint = pendingHint
                            promotedWord = word // v1.0.54 §C (M-C2): confirmed at 0 (moved or already there)
                            // v1.0.32: a later correction may still add a word
                            // for its FULL corrected key ("xiexienim" ->
                            // "xiexienin" -> 谢谢您, "zaijiam" -> "zaijian" ->
                            // 再见) — a genuine alternative reading of the
                            // whole input, not a shorter-prefix distractor
                            // ("shijiee" -> "shijier" -> 实际 is only
                            // "shi ji", two of three syllables, and still
                            // gives way). Keep the full-key words; the
                            // partial ones are dropped as before.
                            val kept = correctedResults.subList(before, correctedResults.size)
                                .filter { it.syllables == correctedSyl.size }
                            correctedResults.subList(before, correctedResults.size).clear()
                            correctedResults.addAll(kept)
                        } else {
                            // cannot happen (the word was in the list when the
                            // promotion was recorded, and the list is untouched
                            // until here) — fall back to this correction rather
                            // than dropping its words for nothing.
                            hint = "${engine.rawText(raw.toString())} → ${engine.rawText(corrected)}"
                        }
                        }
                    } else if (hint == null) {
                        hint = "${engine.rawText(raw.toString())} → ${engine.rawText(corrected)}"
                    }
                    if (!droppedForNonConfirmation) addedCorrection = true
                }
                if (pendingHint == null && hint == null) {
                    val fullKey = correctedSyl.joinToString(" ") { it.key }
                    val bestWord = userWords?.exact(fullKey, 1)?.firstOrNull()?.word
                        ?: exactCached(fullKey).firstOrNull()?.word
                    if (bestWord != null && result.any { it.text == bestWord }) {
                        pendingHint = "${engine.rawText(raw.toString())} → ${engine.rawText(corrected)}"
                        pendingWord = bestWord
                        // no break and no move yet (see the NOTE above): only
                        // a later correction that adds words confirms this one.
                    }
                }
            }
            if (correctedResults.isNotEmpty()) {
                // v1.0.34-2: longest correction words first (stable sort
                // by syllable count): a later correction's full reading
                // must not sit behind the first correction's shorter
                // partials ("zhongvuo": 中国 #10 behind eight
                // one-character "zhong" words). Stable, so equal-length
                // words keep their order (correction rank, then frequency
                // within a key). Sorted once, before insertAt is computed.
                // v1.0.62 (S1): inside sortCorrectedBlock the syllable count
                // is no longer the primary key — band status is (see
                // sortCorrectedBlock above the tier); syllable count still
                // rules inside each band class, and the plain-sort else
                // branch below is unchanged. Out-of-band words keep
                // insertion order within their class.
                // v1.0.60 (M0'): the count gate lives ONLY here, at the
                // main-tier call site — never inside sortCorrectedBlock
                // itself. A band of 1-2 corrections keeps the whole block
                // in its original insertion order (today's plain syllable
                // sort): two corrections' first words swapping seats is
                // exactly what flipped xje / hisi / nihai / vuojia in
                // v1.0.59, while fong's 5-member band still starts. The M2
                // branch calls sortCorrectedBlock directly (no gate):
                // miu's band {iu, jiu} has only 2 members and must still
                // reorder, or 就 would fall to #11.
                // v1.0.62 (S1): a SINGLE-member band also runs
                // sortCorrectedBlock. The count gate's whole reason (v1.0.60
                // note above) is to stop TWO corrections' first words
                // swapping seats — a singleton band has no second first word
                // to swap with, so nothing can interleave; what the plain
                // syllable sort did there was only let out-of-band
                // multi-syllable words jump the single in-band correction's
                // first word (xhuo: 熄火/喜获/细活/虚火 ahead of 说).
                // A 2-member band stays on the plain syllable sort: xhuan's
                // {zhuan, chuan} keeps its grouped order exactly as v1.0.61
                // set it. Count 0 keeps the plain sort (no in-band word to
                // promote). The gate value (>= 3) is unchanged.
                val bandCount = bandMemberCount(correctedResults)
                if (bandCount >= 3 || bandCount == 1) {
                    sortCorrectedBlock(correctedResults)
                } else {
                    correctedResults.sortByDescending { it.syllables }
                }
                // Correction is the fallback tier: it goes after the full-length
                // exact/fuzzy/prefix candidates, ahead of shorter partial matches,
                // never ahead of a full exact match (v1.0.2-4.3).
                // v1.0.20: the tier is the longer of the typed input and the
                // corrected phrase — when the segmenter cannot split the
                // input ("zhonguo" reads as one incomplete syllable),
                // syl.size is 1 and the old threshold (< 1) matched
                // nothing, so the correction (中国, two syllables) fell to
                // the very end of the list instead of ahead of the
                // one-syllable partials. The comparison uses the word's
                // character count, not Candidate.syllables: syllables is
                // how many DP syllables the candidate consumed, which
                // understates initials-path words (谢谢 consumed one DP
                // syllable "xxie" but is a two-syllable word — comparing
                // by syllables would put the "xixie" correction ahead of
                // it). One Chinese character is one syllable, so the
                // code-point count is the word's true syllable count.
                val tier = maxOf(syl.size, correctedResults.maxOf { it.syllables })
                // v1.0.32: corrections insert ahead of shorter partials —
                // and ahead of assembled phrases, which rank with
                // corrections, not with exact matches ("xihuna": the
                // correction 喜欢 lands ahead of the assembled 西湖那).
                // v1.0.33-5 (R5): which rule depends on whether a pending
                // promotion moved a word SHORTER THAN THE CORRECTION BLOCK
                // ITSELF to index 0. A promotion breaks count-ordering
                // only then: the old "first short item" rule would put
                // the whole block at 0, ahead of the longer prefix words
                // that should precede it, and push the real reading out
                // of the top ranks — so for a promoted short word,
                // insert after the LAST full-length candidate instead.
                // When the promoted word is as long as the block's words
                // ("xiexienim": 谢谢你, 3 chars, promoted from index 1;
                // the block is 谢谢您, 3 chars), the block belongs ahead
                // of it anyway and the old rule is exact (谢谢您 #1).
                // Comparing against tier alone was wrong: 谢谢你 (3) is
                // shorter than tier (4) but not shorter than the block.
                // (The shape that motivated this — "nih" promoting 你
                // while the tier held eight one-character 牛-words — is
                // now also kept out by the tail gate in the engine, which
                // no longer opens the tier for a two-piece valid prefix;
                // this branch is the guard for the same shape when the
                // tier does run.)
                // v1.0.36-0: a correction block is "complete" when at
                // least one of its words covers its whole corrected key
                // (see fullKeyWords above); otherwise it is a partial
                // block. A complete raw assembly outranks a partial
                // block ("faweixin": 发微信 is the complete reading of
                // the raw input, while 他为 covers only 2 of taweixin's
                // 3 syllables), so a partial block no longer inserts
                // ahead of assembled phrases. A complete block keeps
                // the v1.0.32 rule exactly ("xihuna": the complete
                // correction 喜欢 still lands ahead of the assembled
                // 西湖那) — the predicate splits on complete/partial,
                // never on raw/corrected, or xihuna flips.
                val blockComplete = correctedResults.any { it.text in fullKeyWords }
                // v1.0.37-0: assembly-strength gate. A partial correction
                // block steps aside only for a STRONG assembly (weakest
                // chunk >= ASSEMBLY_STRONG_MIN_FREQ: 发微信／看微信／做点心
                // keep their v1.0.36 #1); a weak assembly (和倍数／生晚饭)
                // no longer outranks the block, so the block inserts ahead
                // of it exactly as in v1.0.32 (合肥／成 back to #1). An
                // assembled word whose frequency was never recorded counts
                // as weak (fail-closed). One predicate, used identically in
                // all three places below.
                fun assemblyStrong(word: String): Boolean =
                    (assembledMinFreq[word] ?: 0L) >= ASSEMBLY_STRONG_MIN_FREQ
                val maxCorrectedChars = correctedResults.maxOf {
                    it.text.codePointCount(0, it.text.length)
                }
                val promotedShort = promotedFrom > 0 &&
                    result[0].text.codePointCount(0, result[0].text.length) < maxCorrectedChars
                val firstAssembled = result.indexOfFirst {
                    it.text in assembledWords && (blockComplete || !assemblyStrong(it.text))
                }.takeIf { it >= 0 } ?: result.size
                val insertAt = if (promotedShort) {
                    val afterLastFull = result.indexOfLast {
                        val chars = it.text.codePointCount(0, it.text.length)
                        if (blockComplete) chars >= tier && it.text !in assembledWords
                        else chars >= tier || (it.text in assembledWords && assemblyStrong(it.text))
                    }.let { if (it >= 0) it + 1 else 0 }
                    minOf(firstAssembled, afterLastFull)
                } else {
                    result.indexOfFirst {
                        it.text.codePointCount(0, it.text.length) < tier ||
                            (it.text in assembledWords && (blockComplete || !assemblyStrong(it.text)))
                    }.takeIf { it >= 0 } ?: result.size
                }
                // v1.0.54-A (S3): split the block by per-word privilege
                // ONLY when the split rescues a real assembly into the
                // top-10 floor. The privileged (raw-covering) words go at
                // insertAt exactly as before; deferred (deletion) words go
                // one past the first assembled word's final position.
                // Otherwise (no assembly at all, or the assembly would
                // still land at #11 or worse after the split — meiyuo
                // #12, tainqi #13) the split is pure list-shuffling: the
                // assembly jump rescues nothing, and the partition itself
                // reorders privileged singles ahead of deferred doubles
                // (tainqi's 8 singles, dianbua's diangua words) even with
                // no assembly. Those cases keep today's single addAll, so
                // they are byte-identical to v1.0.52. The gate reuses the
                // existing FLOOR_TOP = 10; no frequency gate is added or
                // changed (an assembly-strength gate cannot separate
                // xihuna from tainqi: ta yin qi 139430 > xi hu na 136290).
                // Partial blocks (blockComplete == false) keep today's
                // single addAll, as in v1.0.53. tier / blockComplete /
                // insertAt / firstAssembled above are all computed on the
                // whole block, untouched.
                // v1.0.54 §C (M-C2): a confirmed promotion sitting at #1 must not be
                // undone by the block insert (nangren: tier=3 via 那女人 makes
                // insertAt=0 and would push 男人 to #5). Only fires when the
                // promoted word was ALREADY at index 0 in the main loop
                // (promotedFrom == 0) — the promotion did not move it there.
                // Refined 2026-12-11 (v154 C red, Diag154g + tier trace): a
                // promotion that MOVED a word to #1 from elsewhere
                // (promotedFrom > 0) is only a stepping stone — the block's
                // reading is the real #1 and the old rule is exact
                // ("xiexienim": 谢谢你 promoted from index 1, block 谢谢您
                // belongs ahead; "zaijiam": 在家 from index 1, block 再见
                // ahead). Guarding those flips 谢谢您／再见 to #2 and reds
                // the core phraseAssemblyTailTypos test. The block keeps all
                // its words, just behind #1, only in the already-first case.
                // With the v1.0.54-A (S3) split below, the floor applies to
                // the whole block: privileged and deferred words alike go
                // behind #1 (insertAt -> finalInsertAt at every addAll).
                val finalInsertAt = if (promotedWord != null && promotedFrom == 0 && result.firstOrNull()?.text == promotedWord) maxOf(insertAt, 1) else insertAt
                if (!blockComplete) {
                    result.addAll(finalInsertAt, correctedResults)
                } else {
                    val (privileged, deferred) = correctedResults.partition { wordCoversRaw[it.text] == true }
                    val origSize = result.size
                    // The assembly sits at firstAssembled, which is >=
                    // insertAt whenever one exists (insertAt stops at the
                    // first assembled word), so inserting the privileged
                    // words shifts it to firstAssembled + privileged.size.
                    val rescueLandsInTop10 = firstAssembled < origSize &&
                        firstAssembled + privileged.size < FLOOR_TOP
                    if (!rescueLandsInTop10) {
                        result.addAll(finalInsertAt, correctedResults)
                    } else {
                        result.addAll(finalInsertAt, privileged)
                        if (deferred.isNotEmpty()) {
                            val deferredAt = firstAssembled + privileged.size + 1
                            result.addAll(deferredAt, deferred)
                        }
                    }
                }
            }
            // v1.0.41 (P1): overwhelming-correction promotion. Runs whenever
            // the tier ran — NOT only when it added words: for "zeh" every
            // top-8 word of exact("zhe") is already in the main list (via
            // the count-1 fuzzy pass), so the tier adds nothing and the
            // block above never runs, yet 这 must still be promotable from
            // its main-list seat (#20) — the card's "词已在列表里就移动"
            // case. If the first K correction's best word is at least
            // PROMOTION_RATIO times as frequent (dictionary frequency)
            // as the word currently at #1, move it to #1 with the hint
            // naming that K correction; the other correction words stay
            // at their insert position. The comparison is by dictionary
            // frequency, not by score (/8, /16, /2 differ per path).
            // Fail-closed: no promotion when the best word is not in
            // the list at all (its words were gated or dropped), or
            // when the #1 word has no recorded dictionary frequency
            // (assembled phrase, raw fallback). Battery decides the
            // threshold (card v1.0.41-2): 5 repairs tain (305x), zeh
            // (160x) and dain (7.95x); 10 leaves dain at #25.
            val firstKey = ranked.firstOrNull { (corrected, _) -> corrected in keySet }
            if (firstKey != null) {
                val (firstCorrected, firstBestFreq) = firstKey
                val firstKeyStr = engine.segment(firstCorrected).joinToString(" ") { it.key }
                val bestWord = userWords?.exact(firstKeyStr, 1)?.firstOrNull()?.word
                    ?: exactCached(firstKeyStr).firstOrNull()?.word
                val topWord = result.firstOrNull()?.text
                val topFreq = topWord?.let { dictFreq[it] }
                if (bestWord != null && topWord != null && topFreq != null &&
                    firstBestFreq.toLong() >= PROMOTION_RATIO * topFreq) {
                    val at = result.indexOfFirst { it.text == bestWord }
                    if (at >= 0) {
                        if (at > 0) {
                            val moved = result.removeAt(at)
                            result.add(0, moved)
                        }
                        hint = "${engine.rawText(raw.toString())} → ${engine.rawText(firstCorrected)}"
                    }
                }
            }
            // v1.0.59 (M1, step 3): keyOnly-generic promotion, AFTER P1 (the
            // order is load-bearing: P1 first moves the K best word — 养 —
            // to #1, and only then is the generic judged against it. The
            // other way round P1's 5x test would read against 请's
            // 8,563,750 and go out, leaving 养 buried). Same move, same
            // ratio as P1: if the best admitted generic's best word is at
            // least PROMOTION_RATIO times as frequent as the current #1
            // word, move it to #1 and rename the hint after it.
            if (keyOnly) {
                val bestAdmitted = admittedGeneric.maxByOrNull { it.second }
                if (bestAdmitted != null) {
                    val (genCorrected, genBestFreq) = bestAdmitted
                    val genKeyStr = engine.segment(genCorrected).joinToString(" ") { it.key }
                    val genBestWord = userWords?.exact(genKeyStr, 1)?.firstOrNull()?.word
                        ?: exactCached(genKeyStr).firstOrNull()?.word
                    val genTopWord = result.firstOrNull()?.text
                    val genTopFreq = genTopWord?.let { dictFreq[it] }
                    if (genBestWord != null && genTopWord != null && genTopFreq != null &&
                        genBestFreq.toLong() >= PROMOTION_RATIO * genTopFreq) {
                        val at = result.indexOfFirst { it.text == genBestWord }
                        if (at >= 0) {
                            if (at > 0) {
                                val moved = result.removeAt(at)
                                result.add(0, moved)
                            }
                            hint = "${engine.rawText(raw.toString())} → ${engine.rawText(genCorrected)}"
                        }
                    }
                }
            }
        }
        // v1.0.59 (M2): single-syllable correction branch. Runs ONLY when the
        // whole-string tier above did not run at all — the input reads fine
        // as typed (exactlyConvertible), has no tail typo, and no K
        // correction opened the gate — AND the raw input is a single
        // complete syllable ("miu" -> 谬/缪). Multi-syllable readable input
        // (你好/中国/我爱吃饭...) never enters here, and neither does input
        // the tier already handled: the two branches are mutually
        // exclusive, this is not a widening of the tier's gate (widening
        // it would run generic corrections for every readable input).
        // Same admission as the tier, plus one 5x bar against the raw
        // reading: a correction must be exactly convertible, its bestFreq
        // at least CORRECTION_TIER_MIN_FREQ, and at least PROMOTION_RATIO
        // times the raw bestFreq (miu: 5 x 15,676 = 78,380 — iu and jiu
        // pass, the long tail does not).
        // v1.0.60 (M2'): the branch gate gains a raw rarity cap — it opens
        // only when the raw syllable itself is rare, rawBestFreq <=
        // 1 * CONFIRM_MIN_FREQ (1 x 100,000 = 100,000, a derived cap from
        // an existing constant, no gate value changed). miu's raw (谬
        // 15,676) is 6.38x under the cap; the 16 common single syllables
        // that fired in v1.0.59 (chi / shui / yue / dou / neng / zao /
        // sun / cun / dun / gun / hun / kun / run / tun / xun / chun)
        // are all common readings and stay shut. Branch-internal
        // admission, ranking and insertion are untouched.
        // Only same-syllable-count
        // corrections count (an insertion like mibu spells two syllables
        // and belongs to the whole-string tier, not here). Words land in
        // the same M0-sorted block, inserted right after the raw exact
        // words (same insertAt rule as the tier — a correction never
        // overtakes a full exact match), with the hint named after the
        // first correction that adds words. No P1 promotion runs here:
        // there is no K correction for firstKey to point at, and 就's
        // seat comes from the M0 sort alone.
        // v1.0.60 (M2'): raw bestFreq for the rarity cap above. A local
        // fun so the lookups only run when every earlier gate condition
        // already passed (&& short-circuits); the branch body below still
        // computes the same value the v1.0.59 way. Declared before use:
        // local funs cannot be forward-referenced.
        fun m2RawBestFreq(): Int {
            val key = syl.joinToString(" ") { it.key }
            return maxOf(
                userWords?.exact(key, 1)?.firstOrNull()?.freq ?: 0,
                exactCached(key).firstOrNull()?.freq ?: 0
            )
        }
        // v1.0.61 (M2''): best-correction ratio gate — the branch opens
        // only when the best single-syllable exactly-convertible
        // correction towers over the raw reading by at least
        // PROMOTION_RATIO * VARIANT_LIMIT * FLOOR_TOP (5 x 8 x 10 =
        // 400x, a derived bar from existing constants, no gate value
        // changed). The raw cap alone could not tell miu (15,676) from
        // neng (59,336): both sit under 100,000. The ratio can: miu's
        // best (iu 17,847,013) is 1,138.49x its raw, neng's best (eng
        // 9,179,528) only 154.70x. gateMax is the max bestFreq over the
        // candidate set the admission step sees BEFORE the 5x raw bar —
        // single-syllable and exactlyConvertible corrections only, same
        // bestFreq definition as the branch body below (a user hit counts
        // as Int.MAX_VALUE). This gate lives ONLY here, at the branch
        // mouth: it decides whether the branch opens, never which
        // correction is admitted — hanging it on per-correction
        // admission would drop miu's fullN 49 to 18 and push 目/母 out
        // of the top 12. Declared before use: local funs cannot be
        // forward-referenced. It runs only when the raw cap already
        // passed (&& short-circuits).
        fun m2GateMax(): Int {
            var best = 0
            for (corrected in engine.corrections(raw.toString(), options.correction)) {
                val correctedSyl = engine.segment(corrected)
                if (correctedSyl.size != 1) continue
                if (!correctedSyl.all { engine.isSyllable(it.key) }) continue
                if (!exactlyConvertible(correctedSyl, dict, ::exactCached)) continue
                val key = correctedSyl.joinToString(" ") { it.key }
                val userHit = userWords?.exact(key, 1)?.isNotEmpty() == true
                val bf = if (userHit) Int.MAX_VALUE
                    else exactCached(key).firstOrNull()?.freq ?: 0
                if (bf > best) best = bf
            }
            return best
        }
        if (options.correction != CorrectionStrength.OFF && !allCaps &&
            exactlyConvertible(syl, dict, ::exactCached, fullPrefix) && !tailTypo && !keyOpensGate &&
            syl.size == 1 && lastSyl.complete && m2RawBestFreq() <= 1 * CONFIRM_MIN_FREQ &&
            m2GateMax().toLong() >= PROMOTION_RATIO * VARIANT_LIMIT * FLOOR_TOP * m2RawBestFreq().toLong()) {
            val rawKey = syl.joinToString(" ") { it.key }
            val rawBestFreq = maxOf(
                userWords?.exact(rawKey, 1)?.firstOrNull()?.freq ?: 0,
                exactCached(rawKey).firstOrNull()?.freq ?: 0
            )
            val m2Block = ArrayList<Candidate>()
            fun addM2(entries: List<ConversionDictionary.Entry>, corrected: String) {
                for ((rank, e) in entries.withIndex()) if (seen.add(e.word)) {
                    wordCorrection[e.word] = corrected
                    wordCorrectionRank[e.word] = rank
                    m2Block.add(Candidate(e.word, 1))
                    dictFreq[e.word] = e.freq.toLong()
                }
            }
            // Same ranking as the tier's generic list: bestFreq first
            // (typeRank breaks ties), so the insertion order — and the
            // first correction that adds words, which names the hint — is
            // the tier's order, not the generator's.
            val m2Ranked = engine.corrections(raw.toString(), options.correction).map { corrected ->
                val key = engine.segment(corrected).joinToString(" ") { it.key }
                val userHit = userWords?.exact(key, 1)?.isNotEmpty() == true
                val bestFreq = if (userHit) Int.MAX_VALUE
                    else exactCached(key).firstOrNull()?.freq ?: 0
                corrected to bestFreq
            }.sortedWith(
                compareByDescending<Pair<String, Int>> { it.second }
                    .thenBy { typeRank(it.first, raw.toString()) }
            )
            for ((corrected, corrBestFreq) in m2Ranked) {
                val correctedSyl = engine.segment(corrected)
                if (correctedSyl.isEmpty()) continue
                if (!correctedSyl.all { engine.isSyllable(it.key) }) continue
                if (correctedSyl.size != 1) continue
                if (!exactlyConvertible(correctedSyl, dict, ::exactCached)) continue
                if (corrBestFreq < CORRECTION_TIER_MIN_FREQ) continue
                if (rawBestFreq <= 0 || corrBestFreq.toLong() < PROMOTION_RATIO * rawBestFreq.toLong()) continue
                corrBestFreqByCorrection[corrected] = corrBestFreq
                val fullKey = correctedSyl.joinToString(" ") { it.key }
                val before = m2Block.size
                userWords?.let { addM2(it.exact(fullKey, VARIANT_LIMIT), corrected) }
                addM2(exactCached(fullKey).take(VARIANT_LIMIT), corrected)
                if (m2Block.size > before && hint == null) {
                    hint = "${engine.rawText(raw.toString())} → ${engine.rawText(corrected)}"
                }
            }
            if (m2Block.isNotEmpty()) {
                sortCorrectedBlock(m2Block)
                val m2Tier = maxOf(syl.size, m2Block.maxOf { it.syllables })
                val m2InsertAt = result.indexOfFirst {
                    it.text.codePointCount(0, it.text.length) < m2Tier ||
                        (it.text in assembledWords)
                }.takeIf { it >= 0 } ?: result.size
                result.addAll(m2InsertAt, m2Block)
            }
        }
        // v1.0.20 never empty: while typing, the candidate strip must never
        // be blank — a mistype only lowers the rank, it never clears the
        // strip. When nothing matched at all, show the raw letters
        // themselves plus the best single characters for the first letter.
        // (A partial that converts would already have populated the list
        // above, so there is no separate partial step here.) Only with
        // fuzzy on: with fuzzy off the user asked for strict matching
        // (initialsOffWhenFuzzyOff must stay empty).
        if (options.fuzzyEnabled && result.isEmpty() && syl.isNotEmpty()) {
            result.add(Candidate(applyCase(engine.rawText(raw.toString())), syl.size))
            val firstLetter = syl.first().key.firstOrNull()
            if (firstLetter != null) {
                for ((word, _) in engine.commonSingleChars(firstLetter).take(3)) {
                    if (result.none { it.text == word }) result.add(Candidate(word, 1))
                }
            }
        }
        correctionHintBacking = hint
        return result
    }

    companion object {
        // v1.0.58 §1.3 (v4′: only the θ_DEL window, uniqueness kept): THETA_DEL
        // = 1.2 (v155 §4 design value, not a retune: window (1.0011, 1.537];
        // lower edge 完善 1.0011 has 20% headroom, upper edge 玩玩 1.537 has
        // 28% headroom); the DEL branch keeps the uniqueness clause
        // (overWords == setOf(word)); THETA_ADD = 5.0 (window (2.077, 19.92])
        // and F_DEL = 50000 unchanged.
        private const val PARITY_F_DEL = 50_000L
        private const val PARITY_THETA_DEL = 1.2
        private const val PARITY_THETA_ADD = 5.0
        private const val FULL_LIMIT = 40
        private const val PARTIAL_LIMIT = 8
        private const val VARIANT_LIMIT = 8
        private const val FUZZY_PENALTY = 8L
        private const val PREFIX_LIMIT = 40
        private const val VARIANT_PREFIX_LIMIT = 8
        /** Cap on new double-swap tail keys per pass (v1.0.7-1.1). */
        private const val DOUBLE_SWAP_LIMIT = 16
        /** Max dictionary frequency a double-swap candidate may have (v1.0.8-1.1). */
        private const val DOUBLE_SWAP_MAX_FREQ = 250_000
        private const val PREFIX_PENALTY = 2L
        private const val FUZZY_PREFIX_PENALTY = 16L
        /** Per-syllable correction penalty (v1.0.20): below fuzzy /8, so a typo only lowers the rank. */
        private const val CORRECTED_PENALTY = 16L
        /** Minimum dictionary frequency a per-syllable correction may have (v1.0.31): see the loop. */
        private const val CORRECTED_MIN_FREQ = 10_000
        /** Minimum best frequency for a whole-input correction to contribute full-key dictionary words
         * (v1.0.34-1): see the counts loop. 1000 sits mid-gap: the highest blocked bestFreq in the
         * battery is 350 (yanhei -> 烟黑), the lowest admitted is 2950 (ranhei -> 染黑), the lowest
         * must-keep is 4525 (mingtianjian -> 明天见). */
        private const val CORRECTION_TIER_MIN_FREQ = 1_000

        // v1.0.33-5: the per-syllable cap (see the loop) applies only when
        // the corrected word's frequency is within this factor of the cap:
        // 星期一 99145 is 18x 星期几 5415, so it is capped; 喜欢 501039
        // is 460x 戏团 1090 and 很好 500592 is 176x 很饱 2845, so they win
        // outright. The gap between 18x and 176x is wide; 32 sits in it.
        private const val PER_SYLLABLE_CAP_RATIO = 32L

        // v1.0.41 (P1): a K correction whose best word is at least this many
        // times as frequent (dictionary frequency) as the current #1 word is
        // promoted to #1 outright. 5 repairs tain (305x), zeh (160x) and
        // dain (7.95x); 10 would leave dain at #25 (see card v1.0.41-2).
        // 5 is far more aggressive than the existing "overwhelming" line
        // PER_SYLLABLE_CAP_RATIO (32x) above — the battery decides, and a
        // 10x fallback is the only permitted move (never lower the bar
        // to rescue dain).
        private const val PROMOTION_RATIO = 5L

        // v1.0.33-5: a partial-count word confirms a pending promotion
        // only if it is at least this common (the floor is between 我啊
        // 67120, which must not confirm "woaih -> woai", and 直接 501807,
        // which must confirm "shijiee -> shijie"; full-key words confirm
        // at any frequency, e.g. 谢谢您 42360).
        private const val CONFIRM_MIN_FREQ = 100_000
        /** Minimum dictionary frequency a phrase-assembly component word may have (v1.0.32): same line
         * as CORRECTED_MIN_FREQ, same rationale — the battery's legitimate components are all >= 100k,
         * the observed ghosts sit in the 100s (中古 5137 is already below the line). */
        private const val ASSEMBLY_MIN_FREQ = 10_000
        /** Minimum weakest-chunk frequency for an assembled phrase to count
         * as "strong" (v1.0.37-0): a strong assembly still outranks a
         * partial correction block (发微信／看微信／做点心 keep #1); a weak
         * one (和倍数 102170, 生晚饭 75725) steps back to the v1.0.35
         * ordering. 160,000 is a fitted value: assembly score
         * (weakest chunk /16) >= 10,000, inside the measured gap
         * (102170...345920), 1.57x above its lower edge and 2.16x below
         * its upper edge — biased toward the lower edge so a real phrase
         * is rarely killed by mistake. */
        private const val ASSEMBLY_STRONG_MIN_FREQ = 160_000
        /** How many top words of a multi-syllable chunk the v1.0.35 re-rank tries (喝杯 is #2). */
        private const val ASSEMBLY_TOP_WORDS = 4
        /** Combination cap for the v1.0.35 re-rank; over it the DP top-word combination stands. */
        private const val ASSEMBLY_MAX_COMBOS = 256
        /** Minimum dictionary frequency for the v1.0.20 completion rescue (fan -> 方, 347176). */
        private const val COMPLETION_RESCUE_MIN_FREQ = 300_000
        /** Top-10 window for the v1.0.3-4.1 fuzzy-exact floor (0-based index 9). */
        private const val FLOOR_TOP = 10
        /** Only a fuzzy exact match buried at or beyond this rank is rescued (2x the window). */
        private const val FLOOR_DEEP = 2 * FLOOR_TOP
        /**
         * Minimum score a rescued floor word must have (v1.0.10-2.1): a
         * fuzzy exact match scores freq/8, so 100 means freq >= 800.
         * Measured on Probe110c (50-input battery, real composer top-12s,
         * this dictionary): the rescued rank-10 words cluster at score
         * 0-18 (10 inputs, all ghosts) and at 211+ (18 inputs, all real
         * words); 100 sits mid-gap (~5x above the ghost max, ~2x below
         * the legit min). If the dictionary is re-versioned, re-run
         * Probe110c before trusting the number.
         */
        private const val FLOOR_MIN_SCORE = 100L
        /** Initials input (v1.0.8-8.1): fewest / most letters the whole input may have. */
        private const val INITIALS_MIN_LETTERS = 2
        // v1.0.20: the mixed gate measures the raw typed letters, not the
        // DP segmentation (see the gate comment) — 8 covers a 2-piece
        // [initial][6-letter syllable] input, the longest realistic mix.
        private const val INITIALS_MAX_RAW_LETTERS = 8
        /** Initials words below this raw word frequency never show (qqq tops out at 34170, zxw at 59525). */
        private const val INITIALS_MIN_FREQ = 100_000
        /** At most this many initials words join the candidate list. */
        // v1.0.20: raised from 8 to 10 — 谢谢 (freq 500835) sits 9th for
        // "xx", one slot below 学习 (502296), a 0.3% gap; the strip shows
        // up to 40, so two more initials words cost nothing.
        private const val INITIALS_LIMIT = 10
        /** Words per enumerated initials key (most keys have 1-4 words). */
        private const val INITIALS_PER_KEY = 4
        /**
         * Score multiplier for an initials word whose first character is among
         * the top 5 common single characters for its first letter (the
         * tier-B table's first 5). Word frequencies plateau near ~500k, so
         * inside the plateau the first character's general frequency is a
         * legitimate secondary signal: it lifts 你好 to 4th for "nh" (from
         * 8th) while leaving 中国 7th and 什么/上面 2nd/3rd; the factor is
         * stable across a 1.51-2.5x band.
         */
        private const val INITIALS_FIRST_CHAR_BOOST = 1.6
        /** At most this many two-character words follow the tier-B characters of a lone letter (v1.0.8-8.3). */
        private const val SINGLE_LETTER_WORD_LIMIT = 4
        /** Two-character words below this raw frequency never join a lone letter's list. */
        private const val SINGLE_LETTER_WORD_MIN_FREQ = 500_000
        private const val MAX_ROUNDS = 64
    }

    private data class Scored(val entry: ConversionDictionary.Entry, val score: Long)
}

// ---------------------------------------------------------------------------
// v1.0.52 §1: composeWithFallback — runtime-restoration generic hint
// fallback.
//
// Entry wraps the operation the restore experiment ran: engine
// corrections + a fresh ChineseComposer + type each code point + read
// top1/hint. Pass 1 is that operation unchanged (allowOne = null). Only
// when pass 1 has no hint AND the filter dropped at least one deletion
// candidate does the trial loop run: each dropped deletion is restored
// (allowOne = cand), a full compose is re-run on a fresh composer, and
// the uniqueness rule decides — exactly one restorer adopts that trial's
// complete result (candidates + top1 + hint); zero or >= 2 restorers keep
// pass 1 untouched (the ambiguous set goes to diag only, never to the
// user). Production rule: stop as soon as 2 restorers are found;
// countAll mode (probe diagnosis) runs all trials (max 16) and reports
// the complete restorer list. No frequency threshold is used anywhere:
// the experiment itself is the decision.
//
// Threading note: the composer has no allowOne input of its own (card §5:
// other composer code untouched), so each trial builds a fresh composer
// on AllowOneEngine, a delegating engine whose corrections() passes
// allowOne down the specified parameter path. This uses only the §1
// parameter API — no companion global mutable state (the probe hook
// PinyinEngine.restoreOne proved the semantics, not the shape).
// The mechanism is defined on PinyinEngine's correctChunk loops; a
// non-PinyinEngine keeps pass-1 behaviour.
//
// Production wiring (card §1 / probe REPORT.md §8 item 2): the IME calls
// this from ChineseInputHandler.refresh() on every keypress whose live
// composer shows no hint (Pinyin only). The handler passes quiet = true
// (the FB diag line is test/probe output, never logcat spam on a real
// keypress) and a setup that copies the live composer's options stores
// (userWords / userPickStore / historyBigram / prevWord) onto every
// trial composer, so a trial result is what the live composer would
// have shown with that one candidate restored. The adopted outcome's
// candidates are full Candidate objects, so the strip can show them and
// the live composer can pick them (pick() only reads the candidate's
// syllable count and text, and the trial typed the same raw input).
// ---------------------------------------------------------------------------

/** One full compose run: the corrections list, the candidate words, top1 and hint. */
data class ComposeOutcome(
    val corrections: List<String>,
    val candidates: List<Candidate>,
    val top1: String?,
    val hint: String?
)

/** One fallback trial: which deletion was restored and what it produced. */
data class FallbackTrial(val cand: String, val outcome: ComposeOutcome)

/** Fallback diagnosis for one input (card §1 diag fields + §3 census). */
data class FallbackDiag(
    val triggered: Boolean,
    val trialsRun: Int,
    val productionTrials: Int,
    val restorers: List<String>,
    val trials: List<FallbackTrial>,
    val dropped: PinyinEngine.DroppedCandidates
)

/** Delegating engine that threads allowOne into the composer's internal
 * corrections() call through the §1 parameter (never global state). */
private class AllowOneEngine(val base: ChineseEngine, val allowOne: String?) : ChineseEngine by base {
    override fun corrections(raw: String, strength: CorrectionStrength, allowOne: String?): List<String> =
        base.corrections(raw, strength, this.allowOne)
}

fun composeWithFallback(
    rawText: String,
    engine: ChineseEngine,
    options: PinyinOptions? = null,
    countAll: Boolean = false,
    quiet: Boolean = true,
    caseSource: ChineseComposer? = null,
    setup: ((ChineseComposer) -> Unit)? = null
): Pair<ComposeOutcome, FallbackDiag> {
    fun runOnce(eng: ChineseEngine): ComposeOutcome {
        val c = ChineseComposer(eng)
        if (options != null) c.options = options
        setup?.invoke(c)
        rawText.codePoints().forEach { c.type(it) }
        if (caseSource != null) c.copyCaseFrom(caseSource)
        val std = eng.corrections(rawText, c.options.correction)
        return ComposeOutcome(std, c.candidates, c.candidates.firstOrNull()?.text, c.correctionHint)
    }
    val emptyDropped = PinyinEngine.DroppedCandidates(emptyList(), emptyList(), 0, 0)
    fun diagLine(pass1: ComposeOutcome, dropped: PinyinEngine.DroppedCandidates, triggered: Boolean, trials: List<FallbackTrial>, restorers: List<String>, adopted: String): String {
        val restorerIdx = trials.mapIndexedNotNull { idx, t -> if (t.cand in restorers) idx else null }
        val prodTrials = if (restorerIdx.size >= 2) restorerIdx[1] + 1 else trials.size
        val lists = if (dropped.deletions.isNotEmpty() || dropped.transpositions.isNotEmpty())
            " delList=${dropped.deletions} transList=${dropped.transpositions}" else ""
        return "FB $rawText pass1hint=${pass1.hint ?: "NONE"} del=${dropped.deletions.size} trans=${dropped.transpositions.size} unsegDel=${dropped.unsegmentableDeletionCount} unsegTrans=${dropped.unsegmentableTranspositionCount} triggered=$triggered trials=${trials.size} prodTrials=$prodTrials restorers=${if (restorers.isEmpty()) "-" else restorers.joinToString(",")} adopted=$adopted$lists"
    }
    val pass1 = runOnce(engine)
    if (engine !is PinyinEngine) {
        val d = FallbackDiag(false, 0, 0, emptyList(), emptyList(), emptyDropped)
        if (!quiet) println(diagLine(pass1, emptyDropped, false, emptyList(), emptyList(), "PASS1"))
        return pass1 to d
    }
    val dropped = PinyinEngine.droppedCorrections(rawText, engine.dictionary)
    if (pass1.hint != null || dropped.deletions.isEmpty()) {
        val d = FallbackDiag(false, 0, 0, emptyList(), emptyList(), dropped)
        if (!quiet) println(diagLine(pass1, dropped, false, emptyList(), emptyList(), "PASS1"))
        return pass1 to d
    }
    val trials = ArrayList<FallbackTrial>()
    val restorers = ArrayList<String>()
    var i = 0
    while (i < dropped.deletions.size && i < 16) {
        val cand = dropped.deletions[i]
        val t = runOnce(AllowOneEngine(engine, cand))
        trials.add(FallbackTrial(cand, t))
        // §2: a trial counts as a restorer only if the hint comes back
        // AND top1 is unchanged from pass 1.
        if (t.hint != null && t.top1 == pass1.top1) restorers.add(cand)
        i++
        if (!countAll && restorers.size >= 2) break
    }
    val adopted: ComposeOutcome
    val adoptedTag: String
    if (restorers.size == 1) {
        adopted = trials.first { it.cand == restorers[0] }.outcome
        adoptedTag = "trial:${restorers[0]}"
    } else {
        adopted = pass1
        adoptedTag = "PASS1"
    }
    val restorerIdx = trials.mapIndexedNotNull { idx, t -> if (t.cand in restorers) idx else null }
    val prodTrials = if (restorerIdx.size >= 2) restorerIdx[1] + 1 else trials.size
    val d = FallbackDiag(true, trials.size, prodTrials, restorers.toList(), trials.toList(), dropped)
    if (!quiet) println(diagLine(pass1, dropped, true, trials, restorers, adoptedTag))
    return adopted to d
}
