// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

/** One syllable of the composing input. [key] is the dictionary form, [raw] what the user typed. */
data class Syllable(val raw: String, val key: String, val complete: Boolean)

/** A conversion candidate that replaces the first [syllables] syllables of the composing input. */
data class Candidate(val text: String, val syllables: Int)

/** Converts raw keyboard input of one Chinese input method into syllables for dictionary lookup. */
interface ChineseEngine {
    val dictionary: ConversionDictionary

    /** Whether [codePoint] continues the composition, given the current [raw] input. */
    fun accepts(codePoint: Int, raw: CharSequence): Boolean

    /** Normalized form of [codePoint] that is stored in the raw buffer. */
    fun normalize(codePoint: Int): Int = codePoint

    fun segment(raw: String): List<Syllable>

    /** Corrected forms of [raw] (apostrophes kept), best first. Empty when correction is off or nothing plausible. */
    fun corrections(raw: String, strength: CorrectionStrength): List<String> = emptyList()

    /** Fuzzy variant keys for [syllables] (dictionary forms), fewest changes first. Empty by default. */
    fun fuzzyVariants(syllables: List<String>, options: PinyinOptions): List<String> = emptyList()

    /**
     * Fuzzy variant prefixes of an unfinished syllable [partial], for prefix lookup.
     * Unlike [fuzzyVariants] the results need not be whole syllables: a one-letter
     * tail ("nih" -> "h") or a tail that is a syllable prefix, not a syllable
     * ("nizh" -> "zh"), still has a confusable form worth completing from.
     * Empty by default.
     */
    fun fuzzyPrefixVariants(partial: String, options: PinyinOptions): List<String> = emptyList()

    /** New raw input if a space press is part of the input (e.g. zhuyin first tone), or null if space means "convert". */
    fun absorbSpace(raw: String): String? = null

    /** Raw input as it should be shown in the editor while composing. */
    fun display(syllables: List<Syllable>): String

    /** Raw input as plain text when the user commits without converting. */
    fun rawText(raw: String): String = raw

    /** Raw input that remains after the first [count] syllables were converted. */
    fun remainingRaw(syllables: List<Syllable>, count: Int): String
}

/** QWERTY Hanyu Pinyin (toneless, ü typed as v) to Simplified Chinese. */
class PinyinEngine(override val dictionary: ConversionDictionary) : ChineseEngine {
    override fun accepts(codePoint: Int, raw: CharSequence): Boolean = when {
        codePoint in 'a'.code..'z'.code || codePoint in 'A'.code..'Z'.code -> true
        codePoint == '\''.code -> raw.isNotEmpty() && raw.last() != '\''
        else -> false
    }

    override fun normalize(codePoint: Int) = Character.toLowerCase(codePoint)

    override fun segment(raw: String): List<Syllable> = segmentPinyin(raw)

    override fun corrections(raw: String, strength: CorrectionStrength): List<String> = correctRaw(raw, strength)

    override fun fuzzyVariants(syllables: List<String>, options: PinyinOptions): List<String> =
        fuzzyKeyVariants(syllables, options)

    override fun fuzzyPrefixVariants(partial: String, options: PinyinOptions): List<String> =
        fuzzyPrefixAlternates(partial, options)

    override fun display(syllables: List<Syllable>) = syllables.joinToString("'") { it.raw }

    override fun remainingRaw(syllables: List<Syllable>, count: Int) = syllables.drop(count).joinToString("'") { it.raw }

    override fun rawText(raw: String) = raw.replace("'", "")

    companion object {
        private val SYLLABLES: Set<String> = ("a ai an ang ao ba bai ban bang bao bei ben beng bi bian biang biao bie bin bing bo bu " +
            "ca cai can cang cao ce cei cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai chuan chuang " +
            "chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den deng di dia dian diao die ding diu dong " +
            "dou du duan dui dun duo e ei en eng er fa fan fang fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong " +
            "gou gu gua guai guan guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui hun huo " +
            "ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao ke kei ken keng kong kou ku kua kuai " +
            "kuan kuang kui kun kuo la lai lan lang lao le lei leng li lia lian liang liao lie lin ling liu lo long lou lu luan lun " +
            "luo lv lve ma mai man mang mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen " +
            "neng ni nian niang niao nie nin ning niu nong nou nu nuan nuo nv nve o ou pa pai pan pang pao pei pen peng pi pian piao " +
            "pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong qiu qu quan que qun ran rang rao re ren reng ri rong " +
            "rou ru rua ruan rui run ruo sa sai san sang sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu " +
            "shua shuai shuan shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian tiao tie " +
            "ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian xiang xiao xie xin xing xiong xiu xu " +
            "xuan xue xun ya yan yang yao ye yi yin ying yo yong you yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai " +
            "zhan zhang zhao zhe zhei zhen zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui " +
            "zun zuo lue nue").split(' ').toSet()

        /** Spellings accepted on input that the dictionary stores differently. */
        private val ALIASES = mapOf("lue" to "lve", "nue" to "nve")

        private val MAX_SYLLABLE_LENGTH = SYLLABLES.maxOf { it.length }
        private val SYLLABLE_PREFIXES: Set<String> = SYLLABLES.flatMap { s -> (1..s.length).map { s.substring(0, it) } }.toSet()
        /** Strings that are a proper prefix of some longer syllable. */
        private val SYLLABLE_PREFIXES_STRICT: Set<String> = SYLLABLES.flatMap { s -> (1 until s.length).map { s.substring(0, it) } }.toSet()

        /** Segments raw pinyin (apostrophes separate syllables) without needing a dictionary. */
        fun segmentPinyin(raw: String): List<Syllable> {
            val chunks = raw.split('\'').filter { it.isNotEmpty() }
            return chunks.flatMapIndexed { i, chunk -> segmentChunk(chunk, isLast = i == chunks.lastIndex && !raw.endsWith('\'')) }
        }

        private fun segmentChunk(chunk: String, isLast: Boolean): List<Syllable> {
            val n = chunk.length
            // best[i]: fewest complete syllables covering chunk[0, i)
            val best = IntArray(n + 1) { Int.MAX_VALUE }
            val parent = IntArray(n + 1) { -1 }
            best[0] = 0
            for (i in 0 until n) {
                if (best[i] == Int.MAX_VALUE) continue
                for (len in minOf(MAX_SYLLABLE_LENGTH, n - i) downTo 1) {
                    if (chunk.substring(i, i + len) !in SYLLABLES) continue
                    if (best[i] + 1 < best[i + len]) { best[i + len] = best[i] + 1; parent[i + len] = i }
                }
            }
            val result = ArrayList<Syllable>()
            var end = n
            var lastPartial: String? = null
            if (best[n] == Int.MAX_VALUE) {
                // the input ends in an incomplete syllable: pick the earliest reachable start that leaves a valid prefix
                val start = (0 until n).firstOrNull { best[it] != Int.MAX_VALUE && chunk.substring(it) in SYLLABLE_PREFIXES }
                if (start == null) return listOf(Syllable(chunk, chunk, complete = !isLast)) // unparseable, keep as-is
                lastPartial = chunk.substring(start)
                end = start
            }
            while (end > 0) {
                val start = parent[end]
                val s = chunk.substring(start, end)
                result.add(Syllable(s, ALIASES[s] ?: s, true))
                end = start
            }
            result.reverse()
            if (lastPartial != null) result.add(Syllable(lastPartial, lastPartial, complete = false))
            // a complete final syllable may still be the prefix of a longer one while the user keeps typing
            if (isLast && lastPartial == null && result.isNotEmpty()) {
                val last = result.last()
                if (last.raw in SYLLABLE_PREFIXES_STRICT) result[result.lastIndex] = last.copy(complete = false)
            }
            return result
        }

        /** Whether [chunk] can be fully covered by dictionary syllables (typing state ignored). */
        fun canSegmentFully(chunk: String): Boolean {
            if (chunk.isEmpty()) return false
            val ok = BooleanArray(chunk.length + 1)
            ok[0] = true
            for (i in 0 until chunk.length) {
                if (!ok[i]) continue
                for (len in 1..minOf(MAX_SYLLABLE_LENGTH, chunk.length - i)) {
                    if (chunk.substring(i, i + len) in SYLLABLES) ok[i + len] = true
                }
            }
            return ok[chunk.length]
        }

        /**
         * Normalizes user-typed pinyin (syllables separated by spaces, apostrophes, or nothing)
         * to the space-joined dictionary key, or null if it is not valid pinyin.
         * Used to validate the pinyin field when adding a word to the user dictionary.
         */
        fun parsePinyinKey(input: String): String? {
            val trimmed = input.trim().lowercase()
            if (trimmed.isEmpty()) return null
            val tokens = trimmed.split(' ', '\'').filter { it.isNotEmpty() }
            if (tokens.size > 1) {
                val keys = tokens.map { ALIASES[it] ?: it }
                if (keys.any { it !in SYLLABLES }) return null
                return keys.joinToString(" ")
            }
            val single = tokens.single()
            if (single in SYLLABLES) return ALIASES[single] ?: single
            val seg = segmentPinyin(single)
            if (seg.any { it.key !in SYLLABLES }) return null
            return seg.joinToString(" ") { it.key }
        }

        /**
         * Fuzzy alternates of one dictionary syllable: same syllable with its initial and/or
         * final swapped for a confusable sound, keeping only results that are real syllables.
         * Single-sound changes come first, then combined initial+final changes.
         */
        fun fuzzyAlternates(syllable: String, options: PinyinOptions): List<String> {
            if (!options.fuzzyEnabled || syllable.length < 2) return emptyList()
            fun enabled(pair: FuzzyPair) = options.fuzzyPairEnabled(pair)
            // (matched initial, replacements)
            val initial: Pair<String, List<String>>? = when {
                syllable.startsWith("zh") -> "zh" to listOfNotNull("z".takeIf { enabled(FuzzyPair.Z_ZH) })
                syllable.startsWith("ch") -> "ch" to listOfNotNull("c".takeIf { enabled(FuzzyPair.C_CH) })
                syllable.startsWith("sh") -> "sh" to listOfNotNull("s".takeIf { enabled(FuzzyPair.S_SH) })
                syllable.startsWith("z") -> "z" to listOfNotNull("zh".takeIf { enabled(FuzzyPair.Z_ZH) })
                syllable.startsWith("c") -> "c" to listOfNotNull("ch".takeIf { enabled(FuzzyPair.C_CH) })
                syllable.startsWith("s") -> "s" to listOfNotNull("sh".takeIf { enabled(FuzzyPair.S_SH) })
                syllable.startsWith("n") -> "n" to listOfNotNull("l".takeIf { enabled(FuzzyPair.N_L) })
                syllable.startsWith("l") -> "l" to listOfNotNull(
                    "n".takeIf { enabled(FuzzyPair.N_L) },
                    "r".takeIf { enabled(FuzzyPair.R_L) })
                syllable.startsWith("r") -> "r" to listOfNotNull("l".takeIf { enabled(FuzzyPair.R_L) })
                syllable.startsWith("f") -> "f" to listOfNotNull("h".takeIf { enabled(FuzzyPair.F_H) })
                syllable.startsWith("h") -> "h" to listOfNotNull("f".takeIf { enabled(FuzzyPair.F_H) })
                else -> null
            }
            // (matched final, replacement)
            val final: Pair<String, String>? = when {
                syllable.endsWith("ang") -> if (enabled(FuzzyPair.AN_ANG)) "ang" to "an" else null
                syllable.endsWith("an") -> if (enabled(FuzzyPair.AN_ANG)) "an" to "ang" else null
                syllable.endsWith("eng") -> if (enabled(FuzzyPair.EN_ENG)) "eng" to "en" else null
                syllable.endsWith("en") -> if (enabled(FuzzyPair.EN_ENG)) "en" to "eng" else null
                syllable.endsWith("ing") -> if (enabled(FuzzyPair.IN_ING)) "ing" to "in" else null
                syllable.endsWith("in") -> if (enabled(FuzzyPair.IN_ING)) "in" to "ing" else null
                else -> null
            }
            val result = ArrayList<String>()
            val initialAlts = ArrayList<String>()
            if (initial != null) for (rep in initial.second) {
                val cand = rep + syllable.substring(initial.first.length)
                if (cand != syllable && cand in SYLLABLES) initialAlts.add(cand)
            }
            val finalAlts = ArrayList<String>()
            if (final != null) {
                val cand = syllable.dropLast(final.first.length) + final.second
                if (cand != syllable && cand in SYLLABLES) finalAlts.add(cand)
            }
            result.addAll(initialAlts)
            result.addAll(finalAlts)
            if (final != null && finalAlts.isNotEmpty()) for (i in initialAlts) {
                // apply the final change on top of the initial change
                val base = i.dropLast(final.first.length) + final.second
                if (base != syllable && base in SYLLABLES && base !in result) result.add(base)
            }
            return result
        }

        /**
         * Fuzzy alternates of an unfinished syllable [partial], as prefixes for
         * prefix lookup. Same confusable pairs and order as [fuzzyAlternates],
         * but two guards are relaxed because the tail is not a whole syllable
         * yet: a one-letter tail ("nih" -> "h", "nizh" -> "zh" via the "z"
         * form) is allowed, and the result only has to be a prefix of some
         * real syllable ("nizh" -> "z", "nizho" -> "zo", "nih" -> "f"),
         * not a syllable itself. A result that is a whole syllable just
         * duplicates what [fuzzyAlternates] already produced for the same
         * tail, which the caller's scoring map dedupes.
         */
        fun fuzzyPrefixAlternates(partial: String, options: PinyinOptions): List<String> {
            if (!options.fuzzyEnabled || partial.isEmpty()) return emptyList()
            fun enabled(pair: FuzzyPair) = options.fuzzyPairEnabled(pair)
            // (matched initial, replacements)
            val initial: Pair<String, List<String>>? = when {
                partial.startsWith("zh") -> "zh" to listOfNotNull("z".takeIf { enabled(FuzzyPair.Z_ZH) })
                partial.startsWith("ch") -> "ch" to listOfNotNull("c".takeIf { enabled(FuzzyPair.C_CH) })
                partial.startsWith("sh") -> "sh" to listOfNotNull("s".takeIf { enabled(FuzzyPair.S_SH) })
                partial.startsWith("z") -> "z" to listOfNotNull("zh".takeIf { enabled(FuzzyPair.Z_ZH) })
                partial.startsWith("c") -> "c" to listOfNotNull("ch".takeIf { enabled(FuzzyPair.C_CH) })
                partial.startsWith("s") -> "s" to listOfNotNull("sh".takeIf { enabled(FuzzyPair.S_SH) })
                partial.startsWith("n") -> "n" to listOfNotNull("l".takeIf { enabled(FuzzyPair.N_L) })
                partial.startsWith("l") -> "l" to listOfNotNull(
                    "n".takeIf { enabled(FuzzyPair.N_L) },
                    "r".takeIf { enabled(FuzzyPair.R_L) })
                partial.startsWith("r") -> "r" to listOfNotNull("l".takeIf { enabled(FuzzyPair.R_L) })
                partial.startsWith("f") -> "f" to listOfNotNull("h".takeIf { enabled(FuzzyPair.F_H) })
                partial.startsWith("h") -> "h" to listOfNotNull("f".takeIf { enabled(FuzzyPair.F_H) })
                else -> null
            }
            // (matched final, replacement)
            val final: Pair<String, String>? = when {
                partial.endsWith("ang") -> if (enabled(FuzzyPair.AN_ANG)) "ang" to "an" else null
                partial.endsWith("an") -> if (enabled(FuzzyPair.AN_ANG)) "an" to "ang" else null
                partial.endsWith("eng") -> if (enabled(FuzzyPair.EN_ENG)) "eng" to "en" else null
                partial.endsWith("en") -> if (enabled(FuzzyPair.EN_ENG)) "en" to "eng" else null
                partial.endsWith("ing") -> if (enabled(FuzzyPair.IN_ING)) "ing" to "in" else null
                partial.endsWith("in") -> if (enabled(FuzzyPair.IN_ING)) "in" to "ing" else null
                else -> null
            }
            val result = ArrayList<String>()
            val initialAlts = ArrayList<String>()
            if (initial != null) for (rep in initial.second) {
                val cand = rep + partial.substring(initial.first.length)
                if (cand != partial && cand in SYLLABLE_PREFIXES) initialAlts.add(cand)
            }
            val finalAlts = ArrayList<String>()
            if (final != null) {
                val cand = partial.dropLast(final.first.length) + final.second
                if (cand != partial && cand in SYLLABLE_PREFIXES) finalAlts.add(cand)
            }
            result.addAll(initialAlts)
            result.addAll(finalAlts)
            if (final != null && finalAlts.isNotEmpty()) for (i in initialAlts) {
                // apply the final change on top of the initial change
                val base = i.dropLast(final.first.length) + final.second
                if (base != partial && base in SYLLABLE_PREFIXES && base !in result) result.add(base)
            }
            return result
        }

        /**
         * Fuzzy variant keys for a whole syllable sequence, fewest changed syllables first.
         * The original key itself is not included. Capped so lookup stays fast.
         */
        fun fuzzyKeyVariants(syllables: List<String>, options: PinyinOptions): List<String> {
            if (!options.fuzzyEnabled) return emptyList()
            val per = syllables.map { fuzzyAlternates(it, options) }
            if (per.all { it.isEmpty() }) return emptyList()
            val result = ArrayList<String>()
            fun build(changed: Map<Int, String>): String =
                syllables.mapIndexed { i, s -> changed[i] ?: s }.joinToString(" ")
            for (i in syllables.indices) for (alt in per[i]) {
                result.add(build(mapOf(i to alt)))
                if (result.size >= 16) return result
            }
            for (i in syllables.indices) for (j in i + 1 until syllables.size)
                for (a in per[i]) for (b in per[j]) {
                    result.add(build(mapOf(i to a, j to b)))
                    if (result.size >= 24) return result
                }
            return result
        }

        /** QWERTY neighbours of [c]: same-row neighbours, plus the key above/below when [strong]. */
        private fun neighbors(c: Char, strong: Boolean): List<Char> {
            val row = when (c) {
                in "qwertyuiop" -> "qwertyuiop"
                in "asdfghjkl" -> "asdfghjkl"
                in "zxcvbnm" -> "zxcvbnm"
                else -> return emptyList()
            }
            val i = row.indexOf(c)
            val out = ArrayList<Char>()
            if (i > 0) out.add(row[i - 1])
            if (i < row.length - 1) out.add(row[i + 1])
            if (strong) {
                // key in the row above / below, same column (staggered rows approximated)
                val above = mapOf('a' to 'q', 's' to 'w', 'd' to 'e', 'f' to 'r', 'g' to 't', 'h' to 'y', 'j' to 'u', 'k' to 'i', 'l' to 'o',
                    'z' to 'a', 'x' to 's', 'c' to 'd', 'v' to 'f', 'b' to 'g', 'n' to 'h', 'm' to 'j')
                val below = above.entries.associate { (k, v) -> v to k }
                above[c]?.let { out.add(it) }
                below[c]?.let { out.add(it) }
            }
            return out
        }

        /**
         * Corrected forms of raw pinyin [raw] (apostrophes kept), best first.
         * Standard: one letter replaced by a same-row QWERTY neighbour.
         * Strong: also transposition of adjacent letters and deletion of one letter,
         * plus neighbours in the row above/below. A correction only counts if the
         * whole result is valid pinyin.
         */
        fun correctRaw(raw: String, strength: CorrectionStrength): List<String> {
            if (strength == CorrectionStrength.OFF) return emptyList()
            val chunks = raw.split('\'').filter { it.isNotEmpty() }
            if (chunks.isEmpty()) return emptyList()
            val out = ArrayList<String>()
            fun segmentsFully(r: String) = r.split('\'').filter { it.isNotEmpty() }.all { canSegmentFully(it) }
            for (k in chunks.indices) {
                val chunk = chunks[k]
                if (chunk.length < 3) continue
                val variants = correctChunk(chunk, strength)
                for (v in variants) {
                    val rejoined = chunks.mapIndexed { i, c -> if (i == k) v else c }.joinToString("'")
                    if (rejoined != raw && rejoined !in out && segmentsFully(rejoined)) out.add(rejoined)
                    if (out.size >= 8) return out
                }
            }
            return out
        }

        private fun correctChunk(chunk: String, strength: CorrectionStrength): List<String> {
            val out = ArrayList<String>()
            fun accept(cand: String) {
                if (cand != chunk && cand !in out && canSegmentFully(cand)) out.add(cand)
            }
            for (i in chunk.indices) {
                for (nb in neighbors(chunk[i], strong = strength == CorrectionStrength.STRONG)) {
                    accept(chunk.substring(0, i) + nb + chunk.substring(i + 1))
                    if (out.size >= 8) return out
                }
            }
            if (strength == CorrectionStrength.STRONG) {
                for (i in 0 until chunk.length - 1) { // transposition
                    accept(chunk.substring(0, i) + chunk[i + 1] + chunk[i] + chunk.substring(i + 2))
                    if (out.size >= 8) return out
                }
                for (i in chunk.indices) { // deletion
                    accept(chunk.removeRange(i, i + 1))
                    if (out.size >= 8) return out
                }
            }
            return out
        }
    }
}

/** Standard (Dachen) Zhuyin / Bopomofo to Traditional Chinese, as used in Taiwan. Space types the first tone. */
class ZhuyinEngine(override val dictionary: ConversionDictionary) : ChineseEngine {
    override fun accepts(codePoint: Int, raw: CharSequence): Boolean = when (category(codePoint)) {
        INITIAL, MEDIAL, FINAL -> true
        TONE -> raw.isNotEmpty() && category(raw.last().code) != TONE
        else -> false
    }

    override fun segment(raw: String): List<Syllable> {
        val result = ArrayList<Syllable>()
        val current = StringBuilder()
        var lastCategory = -1
        fun close(complete: Boolean) {
            if (current.isEmpty()) return
            val s = current.toString()
            result.add(Syllable(s, s.replace(FIRST_TONE.toString(), ""), complete))
            current.setLength(0)
            lastCategory = -1
        }
        for (ch in raw) {
            val cat = category(ch.code)
            if (cat == TONE) {
                current.append(ch)
                close(true)
                continue
            }
            if (cat <= lastCategory) close(true) // untoned syllable in the middle: implicit first tone
            current.append(ch)
            lastCategory = cat
        }
        close(false)
        return result
    }

    override fun absorbSpace(raw: String): String? {
        if (raw.isEmpty() || category(raw.last().code) == TONE) return null
        return raw + FIRST_TONE
    }

    override fun display(syllables: List<Syllable>) = syllables.joinToString("") { it.raw.replace(FIRST_TONE.toString(), "") }

    override fun remainingRaw(syllables: List<Syllable>, count: Int) = syllables.drop(count).joinToString("") { it.raw }

    override fun rawText(raw: String) = raw.replace(FIRST_TONE.toString(), "")

    companion object {
        /** Stored in the raw buffer for an explicit first tone (space); dictionary keys leave it out. */
        const val FIRST_TONE = 'ˉ'
        private const val NONE = -1
        private const val INITIAL = 0
        private const val MEDIAL = 1
        private const val FINAL = 2
        private const val TONE = 3

        fun category(cp: Int): Int = when (cp) {
            in 0x3105..0x3119 -> INITIAL // ㄅ..ㄙ
            in 0x3127..0x3129 -> MEDIAL // ㄧㄨㄩ
            in 0x311A..0x3126 -> FINAL // ㄚ..ㄦ
            0x02CA, 0x02C7, 0x02CB, 0x02D9, FIRST_TONE.code -> TONE // ˊ ˇ ˋ ˙ ˉ
            else -> NONE
        }
    }
}
