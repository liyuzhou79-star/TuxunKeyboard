// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

/** One syllable of the composing input. [key] is the dictionary form, [raw] what the user typed. */
data class Syllable(val raw: String, val key: String, val complete: Boolean)

/** A conversion candidate that replaces the first [syllables] syllables of the composing input. */
data class Candidate(val text: String, val syllables: Int)

/** One piece of a mixed segmentation: a full syllable, or a single initial letter (v1.0.20). */
data class Segment(val key: String, val isInitial: Boolean)

/** Converts raw keyboard input of one Chinese input method into syllables for dictionary lookup. */
interface ChineseEngine {
    val dictionary: ConversionDictionary

    /** Whether [codePoint] continues the composition, given the current [raw] input. */
    fun accepts(codePoint: Int, raw: CharSequence): Boolean

    /** Normalized form of [codePoint] that is stored in the raw buffer. */
    fun normalize(codePoint: Int): Int = codePoint

    fun segment(raw: String): List<Syllable>

    /** Corrected forms of [raw] (apostrophes kept), best first. Empty when correction is off or nothing plausible. */
    // v1.0.52 §1 item B: allowOne restores exactly one filter-dropped
    // candidate (see PinyinEngine.acceptIfTargeted); null is the combo
    // baseline behaviour. Declared here so the parameter is callable
    // through a ChineseEngine reference.
    fun corrections(raw: String, strength: CorrectionStrength, allowOne: String? = null): List<String> = emptyList()

    /**
     * v1.0.41 (G1b): only the K (Rime-style normalization) corrections of
     * [raw] — the K1–K11 part of [corrections], in the same order. Empty by
     * default. The composer gate asks for this alone: a K hit means the
     * input is almost certainly a mistyped canonical spelling, not a
     * still-typing prefix, so it bypasses the exactlyConvertible gate
     * that generic corrections still need.
     */
    fun keyCorrections(raw: String): List<String> = emptyList()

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

    /**
     * Real syllables starting with [letter], for initials input
     * ("nh" -> "你好"): the search tries each in turn, pruned by whether any
     * real word can still start with the partial key. Empty by default.
     * The returned strings are dictionary keys: an accepted spelling is
     * mapped to the form the dictionary stores ("lue" -> "lve",
     * "in" -> "yin", v1.0.20).
     */
    fun syllablesStartingWith(letter: Char): List<String> = emptyList()

    /** Dictionary key for a [syllable] the user typed ("in" -> "yin"). Identity by default. */
    fun dictKey(syllable: String): String = syllable

    /**
     * Spellings the user may have typed for a dictionary [key] — the key
     * itself, plus any accepted spelling that maps to it ("wo" -> ["wo",
     * "uo"], "yin" -> ["yin", "in"]). The per-syllable correction tries
     * each: a typo hides behind the alias ("zhonguo" reads as [zhong, wo],
     * and "wo" can never become "guo" in one edit, but the typed "uo"
     * can — insert 'g'). Identity by default.
     */
    fun spellings(key: String): List<String> = listOf(key)

    /** Whether [key] is a complete syllable (not a fragment). Empty by default (v1.0.20). */
    fun isSyllable(key: String): Boolean = false

    /**
     * All ways to cut [raw] into full syllables and single initial letters,
     * initials at any position ("nhao" -> [n][hao], [ni][hao], ...).
     * Empty by default (v1.0.20).
     */
    fun mixedSegmentations(raw: String): List<List<Segment>> = emptyList()

    /**
     * One-edit variants of a single complete [syllable] that are real
     * syllables (substitute / transpose / delete / insert one letter).
     * Empty by default (v1.0.20).
     */
    fun correctSyllable(syllable: String, strength: CorrectionStrength): List<String> = emptyList()

    /** Whether replacing the last letter of [raw] with a same-row QWERTY
     * neighbour (rows above/below too when [strong]) still spells full
     * pinyin (v1.0.32): the tail letter is a mistyped whole syllable,
     * not an extra letter or the start of the next syllable. */
    fun hasTailSubstitution(raw: String, strong: Boolean): Boolean = false

    /**
     * Most common single characters spelled by [letter] alone, most frequent
     * first, with the syllable each is read as — the tier-B list for a lone
     * letter ("n" -> 你/那/年/能/奶/拿/呢/娘/女/哪). Empty by default.
     * Source: literatelanguages.com "The 1,000 Most Common Chinese Characters"
     * (958 graded stories, counted November 2026); every entry was verified
     * to exist in the dictionary. Letters with no common character map to
     * an empty list.
     */
    fun commonSingleChars(letter: Char): List<Pair<String, String>> = emptyList()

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

    override fun corrections(raw: String, strength: CorrectionStrength, allowOne: String?): List<String> = correctRaw(raw, strength, dictionary, allowOne)

    override fun keyCorrections(raw: String): List<String> = Companion.keyCorrections(raw)

    override fun fuzzyVariants(syllables: List<String>, options: PinyinOptions): List<String> =
        fuzzyKeyVariants(syllables, options)

    override fun fuzzyPrefixVariants(partial: String, options: PinyinOptions): List<String> =
        fuzzyPrefixAlternates(partial, options)

    override fun syllablesStartingWith(letter: Char): List<String> =
        // v1.0.20: dictionary keys, not typed spellings — "lue" is stored
        // as "lve", "in" as "yin", so the search must use the mapped form
        // or its keys never match a word.
        SYLLABLES_BY_INITIAL[letter]?.map { ALIASES[it] ?: it } ?: emptyList()

    override fun dictKey(syllable: String): String = ALIASES[syllable] ?: syllable

    override fun spellings(key: String): List<String> = SPELLINGS_BY_KEY[key] ?: listOf(key)

    override fun isSyllable(key: String): Boolean = key in SYLLABLES

    override fun mixedSegmentations(raw: String): List<List<Segment>> =
        Companion.mixedSegmentations(raw)

    override fun correctSyllable(syllable: String, strength: CorrectionStrength): List<String> =
        Companion.correctSyllable(syllable, strength)

    override fun hasTailSubstitution(raw: String, strong: Boolean): Boolean =
        Companion.tailSubstitutionSegments(raw, strong)

    override fun commonSingleChars(letter: Char): List<Pair<String, String>> =
        SINGLE_LETTER_COMMON[letter] ?: emptyList()

    override fun display(syllables: List<Syllable>) = syllables.joinToString("'") { it.raw }

    override fun remainingRaw(syllables: List<Syllable>, count: Int) = syllables.drop(count).joinToString("'") { it.raw }

    override fun rawText(raw: String) = raw.replace("'", "")

    /** v1.0.52 §1 item A: the candidates the route-3 filter dropped for a
     * raw input — fully segmentable, but bestFreq < 1_000, and not in the
     * accepted corrections list. [deletions] in chunk order, deletion
     * position left to right; [transpositions] in transposition position
     * order. Unsegmentable candidates were never admittable (they cannot
     * produce words), so they are only counted, never listed. */
    data class DroppedCandidates(
        val deletions: List<String>,
        val transpositions: List<String>,
        val unsegmentableDeletionCount: Int,
        val unsegmentableTranspositionCount: Int
    )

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
            "zun zuo lue nue ia ian iang iao ie in ing iong iu ua uai uan uang ue uen ui un uo ong").split(' ').toSet()

        /** Spellings accepted on input that the dictionary stores differently.
         * v1.0.20: bare-vowel syllables (no initial consonant) are typed
         * without the y/w the dictionary stores ("in" -> 因 is "yin"),
         * so they are accepted here and mapped to the dictionary key —
         * the same pattern as "lue" -> "lve". Without the mapping, typing
         * "in"/"ing"/"un"/"ong" could never match anything. */
        private val ALIASES = mapOf("lue" to "lve", "nue" to "nve",
            "ia" to "ya", "ian" to "yan", "iang" to "yang", "iao" to "yao",
            "ie" to "ye", "in" to "yin", "ing" to "ying", "iong" to "yong",
            "iu" to "you", "ua" to "wa", "uai" to "wai", "uan" to "wan",
            "uang" to "wang", "ue" to "yue", "uen" to "wen", "ui" to "wei",
            "un" to "wen", "uo" to "wo", "ong" to "weng")

        /** Dictionary key -> spellings the user may have typed for it
         * (the key itself first, then its aliases): the reverse of
         * ALIASES, for the per-syllable correction (v1.0.20). */
        private val SPELLINGS_BY_KEY: Map<String, List<String>> =
            ALIASES.entries.groupBy({ it.value }, { it.key })
                .mapValues { (key, aliases) -> listOf(key) + aliases }

        private val MAX_SYLLABLE_LENGTH = SYLLABLES.maxOf { it.length }
        private val SYLLABLE_PREFIXES: Set<String> = SYLLABLES.flatMap { s -> (1..s.length).map { s.substring(0, it) } }.toSet()
        /** Strings that are a proper prefix of some longer syllable. */
        private val SYLLABLE_PREFIXES_STRICT: Set<String> = SYLLABLES.flatMap { s -> (1 until s.length).map { s.substring(0, it) } }.toSet()

        /** Real syllables grouped by their first letter, for initials input. */
        private val SYLLABLES_BY_INITIAL: Map<Char, List<String>> = SYLLABLES.groupBy { it[0] }

        /** Most common single characters per starting letter, most frequent first, with the syllable
         * each is read as. One data source serves two uses: the tier-B list for a lone letter, and
         * the first-character boost for initials words (see ChineseComposer). Letters 'i', 'u',
         * 'v' have no entry: no syllable starts with them, so a lone 'i'/'u'/'v' has no tier-B
         * characters. At most 10 entries per letter, by construction. */
        private val SINGLE_LETTER_COMMON: Map<Char, List<Pair<String, String>>> = mapOf(
    'a' to listOf("安" to "an", "爱" to "ai", "啊" to "a"),
    'b' to listOf("不" to "bu", "爸" to "ba", "把" to "ba", "边" to "bian", "别" to "bie", "比" to "bi", "板" to "ban", "包" to "bao", "白" to "bai", "变" to "bian"),
    'c' to listOf("吃" to "chi", "出" to "chu", "车" to "che", "从" to "cong", "成" to "cheng", "常" to "chang", "菜" to "cai", "才" to "cai", "茶" to "cha", "城" to "cheng"),
    'd' to listOf("的" to "de", "大" to "da", "到" to "dao", "都" to "dou", "多" to "duo", "点" to "dian", "得" to "de", "地" to "di", "对" to "dui", "道" to "dao"),
    'e' to listOf("二" to "er", "儿" to "er", "而" to "er"),
    'f' to listOf("饭" to "fan", "房" to "fang", "放" to "fang", "方" to "fang", "发" to "fa", "服" to "fu", "分" to "fen", "法" to "fa", "飞" to "fei", "非" to "fei"),
    'g' to listOf("个" to "ge", "过" to "guo", "给" to "gei", "公" to "gong", "果" to "guo", "高" to "gao", "跟" to "gen", "工" to "gong", "更" to "geng", "哥" to "ge"),
    'h' to listOf("很" to "hen", "好" to "hao", "会" to "hui", "后" to "hou", "还" to "hai", "和" to "he", "回" to "hui", "话" to "hua", "候" to "hou", "孩" to "hai"),
    'j' to listOf("家" to "jia", "就" to "jiu", "今" to "jin", "见" to "jian", "叫" to "jiao", "机" to "ji", "间" to "jian", "觉" to "jue", "几" to "ji", "经" to "jing"),
    'k' to listOf("看" to "kan", "可" to "ke", "开" to "kai", "快" to "kuai", "口" to "kou", "客" to "ke", "空" to "kong"),
    'l' to listOf("了" to "le", "来" to "lai", "里" to "li", "老" to "lao", "两" to "liang", "路" to "lu", "亮" to "liang", "力" to "li", "楼" to "lou", "脸" to "lian"),
    'm' to listOf("们" to "men", "没" to "mei", "面" to "mian", "么" to "me", "妈" to "ma", "门" to "men", "米" to "mi", "明" to "ming", "买" to "mai", "马" to "ma"),
    'n' to listOf("你" to "ni", "那" to "na", "年" to "nian", "能" to "neng", "奶" to "nai", "拿" to "na", "呢" to "ne", "娘" to "niang", "女" to "nv", "哪" to "na"),
    'p' to listOf("朋" to "peng", "跑" to "pao", "怕" to "pa", "片" to "pian"),
    'q' to listOf("去" to "qu", "起" to "qi", "前" to "qian", "钱" to "qian", "轻" to "qing", "期" to "qi", "全" to "quan", "球" to "qiu"),
    'r' to listOf("人" to "ren", "然" to "ran", "让" to "rang", "日" to "ri", "热" to "re", "肉" to "rou", "如" to "ru"),
    's' to listOf("是" to "shi", "上" to "shang", "时" to "shi", "十" to "shi", "生" to "sheng", "什" to "shen", "事" to "shi", "手" to "shou", "三" to "san", "声" to "sheng"),
    't' to listOf("他" to "ta", "天" to "tian", "她" to "ta", "太" to "tai", "听" to "ting", "头" to "tou", "同" to "tong"),
    'w' to listOf("我" to "wo", "问" to "wen", "晚" to "wan", "为" to "wei", "五" to "wu", "外" to "wai", "完" to "wan", "玩" to "wan", "王" to "wang"),
    'x' to listOf("小" to "xiao", "想" to "xiang", "下" to "xia", "笑" to "xiao", "心" to "xin", "学" to "xue", "现" to "xian", "新" to "xin", "先" to "xian", "写" to "xie"),
    'y' to listOf("一" to "yi", "有" to "you", "也" to "ye", "要" to "yao", "以" to "yi", "又" to "you", "友" to "you", "样" to "yang", "月" to "yue", "医" to "yi"),
    'z' to listOf("在" to "zai", "子" to "zi", "这" to "zhe", "着" to "zhe", "走" to "zou", "做" to "zuo", "最" to "zui", "只" to "zhi", "真" to "zhen", "早" to "zao"),
        )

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
         * Length of the longest prefix of [chunk] fully covered by
         * dictionary syllables (v1.0.32: the deletion gate's widened
         * condition — a chunk that is one bad tail letter away from
         * full pinyin still counts as a typo, not as Latin text).
         */
        fun longestSegmentablePrefix(chunk: String): Int {
            for (len in chunk.length downTo 0) {
                if (canSegmentFully(chunk.substring(0, len))) return len
            }
            return 0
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
            // v1.0.39: longest suffix first, first match wins — and a branch
            // whose gate is off returns null instead of falling through to
            // the generic an/ang branch below. That shadowing is what makes
            // the ian_iang / uan_uang switches real: with ian_iang off,
            // "xian" matches the ian branch, gets null, and never reaches
            // the an branch (before v1.0.39 it rode on AN_ANG).
            // The four bare-syllable mappings are needed because "yang"
            // ends in "ang", not "iang", and "yan" ends in "an", not "ian":
            // suffix matching alone would send yan<->yang down AN_ANG
            // forever. Results must still be real syllables (checked below),
            // so juang/miang/yuang and the like are filtered by SYLLABLES,
            // no extra allowlist needed.
            val final: Pair<String, String>? = when {
                syllable == "yang" -> if (enabled(FuzzyPair.IAN_IANG)) "yang" to "yan" else null
                syllable == "yan" -> if (enabled(FuzzyPair.IAN_IANG)) "yan" to "yang" else null
                syllable == "wang" -> if (enabled(FuzzyPair.UAN_UANG)) "wang" to "wan" else null
                syllable == "wan" -> if (enabled(FuzzyPair.UAN_UANG)) "wan" to "wang" else null
                syllable.endsWith("iang") -> if (enabled(FuzzyPair.IAN_IANG)) "iang" to "ian" else null
                syllable.endsWith("ian") -> if (enabled(FuzzyPair.IAN_IANG)) "ian" to "iang" else null
                syllable.endsWith("uang") -> if (enabled(FuzzyPair.UAN_UANG)) "uang" to "uan" else null
                syllable.endsWith("uan") -> if (enabled(FuzzyPair.UAN_UANG)) "uan" to "uang" else null
                syllable.endsWith("ang") -> if (enabled(FuzzyPair.AN_ANG)) "ang" to "an" else null
                syllable.endsWith("an") -> if (enabled(FuzzyPair.AN_ANG)) "an" to "ang" else null
                syllable.endsWith("eng") -> if (enabled(FuzzyPair.EN_ENG)) "eng" to "en" else null
                syllable.endsWith("en") -> if (enabled(FuzzyPair.EN_ENG)) "en" to "eng" else null
                syllable.endsWith("ing") -> if (enabled(FuzzyPair.IN_ING)) "ing" to "in" else null
                syllable.endsWith("in") -> if (enabled(FuzzyPair.IN_ING)) "in" to "ing" else null
                // un/ong is the one genuinely new nasal pair (v1.0.8): üan
                // has no real -ang syllable at all (juang/quang/xuang/yuang
                // are not syllables). It is gated on AN_ANG, the de-facto
                // front/back-nasal family gate, so it is coverage, not a 12th pair.
                // (v1.0.39: ian/iang and uan/uang no longer ride on an/ang —
                // they have their own pairs above.)
                syllable.endsWith("ong") -> if (enabled(FuzzyPair.AN_ANG)) "ong" to "un" else null
                syllable.endsWith("un") -> if (enabled(FuzzyPair.AN_ANG)) "un" to "ong" else null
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
            // v1.0.39: same longest-suffix-first order as fuzzyAlternates,
            // so the new switches gate the prefix path too. The four bare
            // mappings only fire for exactly those whole partials ("ya"
            // never triggers them).
            val final: Pair<String, String>? = when {
                partial == "yang" -> if (enabled(FuzzyPair.IAN_IANG)) "yang" to "yan" else null
                partial == "yan" -> if (enabled(FuzzyPair.IAN_IANG)) "yan" to "yang" else null
                partial == "wang" -> if (enabled(FuzzyPair.UAN_UANG)) "wang" to "wan" else null
                partial == "wan" -> if (enabled(FuzzyPair.UAN_UANG)) "wan" to "wang" else null
                partial.endsWith("iang") -> if (enabled(FuzzyPair.IAN_IANG)) "iang" to "ian" else null
                partial.endsWith("ian") -> if (enabled(FuzzyPair.IAN_IANG)) "ian" to "iang" else null
                partial.endsWith("uang") -> if (enabled(FuzzyPair.UAN_UANG)) "uang" to "uan" else null
                partial.endsWith("uan") -> if (enabled(FuzzyPair.UAN_UANG)) "uan" to "uang" else null
                partial.endsWith("ang") -> if (enabled(FuzzyPair.AN_ANG)) "ang" to "an" else null
                partial.endsWith("an") -> if (enabled(FuzzyPair.AN_ANG)) "an" to "ang" else null
                partial.endsWith("eng") -> if (enabled(FuzzyPair.EN_ENG)) "eng" to "en" else null
                partial.endsWith("en") -> if (enabled(FuzzyPair.EN_ENG)) "en" to "eng" else null
                partial.endsWith("ing") -> if (enabled(FuzzyPair.IN_ING)) "ing" to "in" else null
                partial.endsWith("in") -> if (enabled(FuzzyPair.IN_ING)) "in" to "ing" else null
                // un/ong, same as fuzzyAlternates: gated on AN_ANG, coverage not a 12th pair.
                partial.endsWith("ong") -> if (enabled(FuzzyPair.AN_ANG)) "ong" to "un" else null
                partial.endsWith("un") -> if (enabled(FuzzyPair.AN_ANG)) "un" to "ong" else null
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

        /**
         * QWERTY neighbours of [c]: same-row neighbours, plus the key
         * above/below, plus diagonal neighbours (adjacent row, index
         * +/-1) at both tiers. Direct neighbours entered STANDARD in
         * v1.0.48 (they were STRONG-only since v1.0.20): a direct
         * neighbour is geometrically closer than a diagonal, which has
         * been in both tiers since v1.0.33 ("buhaoyisj" can only
         * correct by substituting j->i, a diagonal; deletion and
         * transposition cannot reach "buhaoyisi"). [strong] is kept
         * for signature compatibility; it no longer changes the result.
         */
        private fun neighbors(c: Char, strong: Boolean): List<Char> {
            val rows = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")
            val r = rows.indexOfFirst { c in it }
            if (r < 0) return emptyList()
            val row = rows[r]
            val i = row.indexOf(c)
            val out = ArrayList<Char>()
            if (i > 0) out.add(row[i - 1])
            if (i < row.length - 1) out.add(row[i + 1])
            // key in the row above / below, same column (staggered rows approximated).
            // Both tiers (v1.0.48): the STRONG-only gate is gone, so the
            // direct neighbours join the default STANDARD tier.
            val above = mapOf('a' to 'q', 's' to 'w', 'd' to 'e', 'f' to 'r', 'g' to 't', 'h' to 'y', 'j' to 'u', 'k' to 'i', 'l' to 'o',
                'z' to 'a', 'x' to 's', 'c' to 'd', 'v' to 'f', 'b' to 'g', 'n' to 'h', 'm' to 'j')
            val below = above.entries.associate { (k, v) -> v to k }
            above[c]?.let { out.add(it) }
            below[c]?.let { out.add(it) }
            // diagonal neighbours: the keys in the row above / below at
            // index i-1 and i+1 (e.g. i sits up-right of j, u sits
            // up-left of k). Both tiers: the reported miss "buhaoyisj"
            // must correct at the default STANDARD tier.
            for (dr in listOf(-1, 1)) {
                val nr = r + dr
                if (nr !in rows.indices) continue
                val nrow = rows[nr]
                // both bounds: the neighbour row may be shorter (bottom
                // row has 7 keys; home-row 'l' at i=8 has no down-left
                // neighbour — i-1=7 is past its end).
                if (i - 1 >= 0 && i - 1 < nrow.length) out.add(nrow[i - 1])
                if (i + 1 < nrow.length) out.add(nrow[i + 1])
            }
            return out
        }

        /**
         * v1.0.39 key_correction (Rime / libime, report §3.3): deterministic
         * typo normalizations for one apostrophe-separated chunk of the
         * ORIGINAL raw input, in rule order K1–K11. The Rime rules are
         * written correct-form -> accepted-typo, so each one is transcribed
         * here in reverse (typo -> correct form); the libime CommonTypo /
         * AdvancedTypo rules are already typo -> correct form.
         * No chaining: every rule reads the original chunk, never another
         * rule's output — otherwise ong->on and on->ong would ping-pong
         * (zhong -> zhon -> zhong...). K8 is the single special case
         * din -> ding on purpose: it is NOT generalized to in -> ing,
         * which would bypass the IN_ING fuzzy switch. Candidates are not
         * validated here; [correctRaw] admits each one only if the whole
         * rejoined input still segments fully.
         */
        private fun keyCorrectionChunk(chunk: String): List<String> {
            val out = ArrayList<String>()
            fun accept(cand: String) { if (cand != chunk && cand !in out) out.add(cand) }
            // K1: ([aeiou])gn$ -> $1ng (dagn -> dang, yign -> ying).
            if (chunk.length >= 3 && chunk.endsWith("gn") && chunk[chunk.length - 3] in "aeiou")
                accept(chunk.dropLast(2) + "ng")
            // K2: ([dtngkhrzcs])o$ -> $1ou / $1ong (nizho -> nizhou / nizhong).
            if (chunk.length >= 2 && chunk.endsWith("o") && chunk[chunk.length - 2] in "dtngkhrzcs") {
                accept(chunk.dropLast(1) + "ou")
                accept(chunk.dropLast(1) + "ong")
            }
            // K3: ong followed by more letters -> the separator was dropped
            // AND the next syllable's initial 'g' was elided with it
            // (zhonguo -> zhong'guo): duplicate the 'g' as the next
            // syllable's initial, with a separator in between. A bare "'"
            // would read zhong'uo (wrong words); the card's candidate form
            // is zhong'guo, which segments as zhong guo.
            val ongAt = chunk.indexOf("ong")
            if (ongAt >= 0 && ongAt + 3 < chunk.length)
                accept(chunk.substring(0, ongAt + 3) + "'g" + chunk.substring(ongAt + 3))
            // K4: oa$ -> ao (hoa -> hao).
            if (chunk.endsWith("oa")) accept(chunk.dropLast(2) + "ao")
            // K5: a([iu])(o|n|ng)$ -> $1a$2 (tain -> tian, dain -> dian).
            // Strip the tail first, then swap a trailing ai/au in the stem.
            val k5 = when {
                chunk.endsWith("ng") -> chunk.dropLast(2) to "ng"
                chunk.endsWith("n") -> chunk.dropLast(1) to "n"
                chunk.endsWith("o") -> chunk.dropLast(1) to "o"
                else -> null to null
            }
            if (k5.first != null) {
                when {
                    k5.first!!.endsWith("ai") -> accept(k5.first!!.dropLast(2) + "ia" + k5.second)
                    k5.first!!.endsWith("au") -> accept(k5.first!!.dropLast(2) + "ua" + k5.second)
                }
            }
            // K6: jv/qv/xv/yv -> ju/qu/xu/yu (v read as ü; whole chunk only).
            if (chunk.length == 2 && chunk[0] in "jqxy" && chunk[1] == 'v')
                accept(chunk[0] + "u")
            // K7: on$ -> ong, per syllable end (zon -> zong, zhon -> zhong).
            if (chunk.endsWith("on")) accept(chunk.dropLast(2) + "ong")
            // K8: din -> ding, special case only (never in -> ing in general).
            if (chunk == "din") accept("ding")
            // K9/K10: agn$ -> ang (xiagn -> xiang, zhuagn -> zhuang);
            // eu$ -> ue (xeu -> xue); au$ -> ua (zhau -> zhua).
            // (The gn$ -> ng part of K9 is K1 above; it is not repeated here.)
            if (chunk.endsWith("agn")) accept(chunk.dropLast(3) + "ang")
            if (chunk.endsWith("eu")) accept(chunk.dropLast(2) + "ue")
            if (chunk.endsWith("au")) accept(chunk.dropLast(2) + "ua")
            // K11: eh$ -> he (zeh -> zhe); nu$ -> un (snu -> sun).
            if (chunk.endsWith("eh")) accept(chunk.dropLast(2) + "he")
            if (chunk.endsWith("nu")) accept(chunk.dropLast(2) + "un")
            return out
        }

        /**
         * v1.0.41 (G1b): the K (Rime-style normalization) corrections of [raw],
         * in [correctRaw] order — keyCorrectionChunk outputs per chunk,
         * rejoined, admitted only when the whole rejoined input still
         * segments fully, sharing correctRaw's cap of 16. [correctRaw]
         * reuses this, so the two can never drift apart; the composer gate
         * calls this alone to decide the K bypass.
         */
        fun keyCorrections(raw: String): List<String> {
            val chunks = raw.split('\'').filter { it.isNotEmpty() }
            if (chunks.isEmpty()) return emptyList()
            val out = ArrayList<String>()
            fun segmentsFully(r: String) = r.split('\'').filter { it.isNotEmpty() }.all { canSegmentFully(it) }
            for (k in chunks.indices) {
                val chunk = chunks[k]
                for (v in keyCorrectionChunk(chunk)) {
                    val rejoined = chunks.mapIndexed { i, c -> if (i == k) v else c }.joinToString("'")
                    if (rejoined != raw && rejoined !in out && segmentsFully(rejoined)) out.add(rejoined)
                    if (out.size >= 16) return out
                }
            }
            return out
        }

        /**
         * Corrected forms of raw pinyin [raw] (apostrophes kept), best first.
         * Standard: one letter replaced by a same-row QWERTY neighbour or
         * a diagonal neighbour (v1.0.33), transposition of adjacent
         * letters, or deletion of one letter
         * (v1.0.31: the two most common touch-keyboard typos moved out of
         * the strong tier — at the default tier "niaho" never corrected
         * at all, and "shijiee" corrected to the wrong word).
         * Strong: also neighbours in the row above/below. A correction
         * only counts if the whole result is valid pinyin.
         */
        fun correctRaw(raw: String, strength: CorrectionStrength, dict: ConversionDictionary? = null, allowOne: String? = null): List<String> {
            if (strength == CorrectionStrength.OFF) return emptyList()
            val chunks = raw.split('\'').filter { it.isNotEmpty() }
            if (chunks.isEmpty()) return emptyList()
            val out = ArrayList<String>()
            fun segmentsFully(r: String) = r.split('\'').filter { it.isNotEmpty() }.all { canSegmentFully(it) }
            // v1.0.39 key_correction first: normalized candidates go ahead
            // of the neighbour / transposition / deletion / insertion ones
            // below and share the same cap of 16 and the same correction
            // tier (CORRECTED_PENALTY). Each rule reads the original raw,
            // so nothing chains and nothing is fed back in.
            // v1.0.41: the K section is keyCorrections() above; correctRaw
            // reuses it, behaviour unchanged (the early return keeps the
            // shared cap: a full K list leaves no room for generic ones).
            out.addAll(keyCorrections(raw))
            if (out.size >= 16) return out
            for (k in chunks.indices) {
                val chunk = chunks[k]
                if (chunk.length < 3) continue
                val variants = correctChunk(chunk, strength, dict, allowOne)
                for (v in variants) {
                    val rejoined = chunks.mapIndexed { i, c -> if (i == k) v else c }.joinToString("'")
                    if (rejoined != raw && rejoined !in out && segmentsFully(rejoined)) out.add(rejoined)
                    if (out.size >= 16) return out
                }
            }
            return out
        }

        /**
         * v1.0.52 §1 item A: the candidates the route-3 filter dropped for
         * [raw] — see [DroppedCandidates]. Pure query: changes no
         * behaviour, takes no cap slot. This version only collects; the
         * fallback trial itself lives in composeWithFallback (probe file
         * Probe152fallback.kt / ChineseComposer.kt entry).
         */
        fun droppedCorrections(raw: String, dict: ConversionDictionary? = null): DroppedCandidates {
            val accepted = correctRaw(raw, CorrectionStrength.STANDARD, dict).toSet()
            val deletions = ArrayList<String>()
            val transpositions = ArrayList<String>()
            var unsegDel = 0
            var unsegTrans = 0
            val chunks = raw.split('\'').filter { it.isNotEmpty() }
            fun bestFreqOf(cand: String): Int {
                val d = dict ?: return Int.MAX_VALUE
                val key = segmentPinyin(cand).joinToString(" ") { it.key }
                return d.exact(key, 1).firstOrNull()?.freq ?: 0
            }
            for (k in chunks.indices) {
                val chunk = chunks[k]
                if (chunk.length < 3) continue
                fun rejoin(v: String) = chunks.mapIndexed { i, c -> if (i == k) v else c }.joinToString("'")
                for (i in 0 until chunk.length - 1) { // transposition, same order as correctChunk
                    val cand = chunk.substring(0, i) + chunk[i + 1] + chunk[i] + chunk.substring(i + 2)
                    // Same cand != chunk gate as acceptIfTargeted: swapping
                    // two identical letters yields the chunk itself, which
                    // is never a candidate (caught 2026-12-11: without
                    // this gate "woaizhongguo" listed itself as dropped).
                    if (cand == chunk) continue
                    if (!canSegmentFully(cand)) { unsegTrans++; continue }
                    val joined = rejoin(cand)
                    if (joined in accepted || joined in transpositions || joined in deletions) continue
                    if (bestFreqOf(cand) < 1_000) transpositions.add(joined)
                }
                // deletion, same gate as correctChunk
                if (segmentPinyin(chunk).any { it.complete } || longestSegmentablePrefix(chunk) >= chunk.length - 1) {
                    for (i in chunk.indices) {
                        val cand = chunk.removeRange(i, i + 1)
                        if (!canSegmentFully(cand)) { unsegDel++; continue }
                        val joined = rejoin(cand)
                        if (joined in accepted || joined in deletions || joined in transpositions) continue
                        if (bestFreqOf(cand) < 1_000) deletions.add(joined)
                    }
                }
            }
            return DroppedCandidates(deletions, transpositions, unsegDel, unsegTrans)
        }

        private fun correctChunk(chunk: String, strength: CorrectionStrength, dict: ConversionDictionary? = null, allowOne: String? = null): List<String> {
            val out = ArrayList<String>()
            fun accept(cand: String) {
                if (cand != chunk && cand !in out && canSegmentFully(cand)) out.add(cand)
            }
            // v1.0.50 route 3: a transposition/deletion candidate only
            // counts when its target is clear — bestFreq >= 1_000
            // (CORRECTION_TIER_MIN_FREQ, reused, value unchanged).
            // bestFreq is the composer's calibre (ChineseComposer
            // :1126-1128): segment the corrected chunk, join the keys
            // with " ", exact(key, 1).firstOrNull()?.freq ?: 0. A
            // candidate that fails takes no cap slot, so the freed
            // slots go to substitutions. dict is null only on the
            // companion direct call (FuzzyPinyin139Test); there the
            // filter is inactive (MAX) and acceptIfTargeted behaves
            // exactly like accept().
            fun bestFreqOf(cand: String): Int {
                val d = dict ?: return Int.MAX_VALUE
                val key = segmentPinyin(cand).joinToString(" ") { it.key }
                return d.exact(key, 1).firstOrNull()?.freq ?: 0
            }
            fun acceptIfTargeted(cand: String) {
                // v1.0.52 §1 item B: "pretend the filter let this one
                // candidate through" — it enters at its generation
                // position and takes a cap slot like any other.
                if (cand != chunk && cand !in out && canSegmentFully(cand) && (bestFreqOf(cand) >= 1_000 || cand == allowOne)) out.add(cand)
            }
            // v1.0.31: transposition and deletion run at both tiers (see
            // correctRaw): the most common touch typos must correct at the
            // default tier. v1.0.49: they run BEFORE substitutions now —
            // the direct neighbours that entered STANDARD in v1.0.48 grew
            // the substitution pool (a 6-letter chunk: 14 -> 17), so
            // substitutions first filled the shared cap of 16 and the
            // transposition/deletion fixes never generated (v1.0.48
            // revert). Transposition/deletion candidates are few (at most
            // len-1 / len, and only fully segmentable ones are admitted),
            // so running them first costs substitutions only the exact
            // slots they need; insertions still run last. Deletion alone
            // is gated on the chunk
            // containing a complete syllable: an unparseable Latin string
            // ("hello") would otherwise "correct" to pinyin ("helo",
            // deleting a doubled letter) and hijack the raw commit
            // (caps-lock HELLO must stay HELLO). Transposition needs no
            // such gate — it preserves the letters, so a foreign word one
            // swap from pinyin is far rarer, and no worse than the
            // substitution/insertion paths that already run ungated
            // ("xiexei" has no complete syllable as segmented, yet its
            // transposition to "xiexie" is exactly the fix).
            for (i in 0 until chunk.length - 1) { // transposition
                acceptIfTargeted(chunk.substring(0, i) + chunk[i + 1] + chunk[i] + chunk.substring(i + 2))
                if (out.size >= 16) return out
            }
            // v1.0.32: the gate is widened — a chunk whose tail garbage
            // makes the whole chunk unparseable ("buhaoyisj": the tail
            // "sj" is no syllable prefix, so segmentPinyin yields no
            // complete syllable at all) still has a long fully
            // segmentable prefix, and deleting the one bad tail letter
            // is exactly the fix. The widening is bounded: the
            // unsegmentable tail may be at most one letter, so "hello"
            // (segmentable prefix "he", tail "llo") stays blocked and
            // caps-lock HELLO still commits as-is. The old condition is
            // kept (OR): every chunk it admitted is still admitted.
            if (segmentPinyin(chunk).any { it.complete } || longestSegmentablePrefix(chunk) >= chunk.length - 1) {
                for (i in chunk.indices) { // deletion
                    acceptIfTargeted(chunk.removeRange(i, i + 1))
                    if (out.size >= 16) return out
                }
            }
            // v1.0.49: substitution runs after transposition/deletion
            // (see the order note above): the direct-neighbour pool is
            // the largest, so it takes whatever cap slots are left.
            for (i in chunk.indices) {
                for (nb in neighbors(chunk[i], strong = strength == CorrectionStrength.STRONG)) {
                    accept(chunk.substring(0, i) + nb + chunk.substring(i + 1))
                    if (out.size >= 16) return out
                }
            }
            // v1.0.20 insertion (a letter was missed): correctRaw had no
            // insertion at all, so "zhonguo" (missing g) could never be
            // corrected — the per-syllable correction cannot fix it either,
            // because the segmenter reads the whole string as one
            // incomplete syllable. Insertion runs at both strengths: it is
            // a new operation, not a strong-tier one, and the cap (16,
            // raised from 8 with the extra operation) keeps it from
            // crowding out the substitutions above.
            for (i in 0..chunk.length) {
                for (c in 'a'..'z') {
                    accept(chunk.substring(0, i) + c + chunk.substring(i))
                    if (out.size >= 16) return out
                }
            }
            return out
        }

        /**
         * Whether replacing the last letter of [raw] (apostrophes stripped)
         * with a same-row QWERTY neighbour or a diagonal neighbour
         * (v1.0.33; rows above/below too when [strong]) still spells full
         * pinyin (v1.0.32): the tail letter is a mistyped whole syllable
         * ("zaijiam" m->n = "zaijian"), not an extra letter ("dah" -> "da")
         * or the start of the next syllable.
         * v1.0.33-5: the substitution must only repair the tail — the
         * segmentation before the tail must not change. A diagonal made
         * "woaih" -> "woaiu" segment fully, but it re-splits "ai" into
         * "a"+"iu", so it is not a tail repair: the input's last two
         * pieces (previous syllable + lone tail letter) collapse into
         * the substituted string's last syllable, and everything before
         * must match. When the input itself does not segment at all
         * ("buhaoyisj" is one unparseable piece) there is no prefix to
         * protect, and the old fully-segmentable test applies.
         * A two-piece input [syllable, lone letter] never counts: a
         * merge ("nih" -> "niu", "nag" -> "nan", both diagonal) re-reads
         * the whole input as one syllable, and even a clean replacement
         * ("nag" -> "nae") would open the correction tier for an input
         * that is already a valid prefix — the tier's block (eight
         * one-character words) then buries the real reading (你好 / 那个).
         * A real tail repair needs an intact syllable before the repaired
         * pair, so three or more pieces are required. (The tier still runs
         * for a two-piece input that is not convertible at all — the gate
         * only decides the "also a valid prefix" case.)
         */
        fun tailSubstitutionSegments(raw: String, strong: Boolean): Boolean {
            val clean = raw.replace("'", "")
            if (clean.isEmpty()) return false
            val tail = clean.last()
            if (tail !in 'a'..'z') return false
            val inSeg = segmentPinyin(clean)
            if (inSeg.size == 2) return false
            for (nb in neighbors(tail, strong = strong)) {
                val sub = clean.dropLast(1) + nb
                if (!canSegmentFully(sub)) continue
                if (inSeg.size >= 3) {
                    val subSeg = segmentPinyin(sub)
                    if (inSeg.dropLast(2).map { it.key } != subSeg.dropLast(1).map { it.key }) continue
                }
                return true
            }
            return false
        }

        /**
         * All ways to cut [raw] (apostrophes stripped) into full syllables
         * and single initial letters, initials at any position
         * ("nhao" -> [n][hao], [ni][h][a][o], [ni][hao], ...). A one-letter
         * syllable ("a") counts as Full, not Initial. At most 64
         * segmentations, most full syllables first, then fewest pieces.
         * The composer's mixed-segmentation lookup (v1.0.20) expands each
         * segmentation and prunes with dict.hasPrefix, the same pruning
         * the old initials DFS used for all-initials input.
         */
        fun mixedSegmentations(raw: String): List<List<Segment>> {
            val clean = raw.replace("'", "")
            if (clean.isEmpty()) return emptyList()
            val out = ArrayList<List<Segment>>()
            fun dfs(pos: Int, acc: ArrayList<Segment>) {
                if (out.size >= 64) return
                if (pos == clean.length) { out.add(acc.toList()); return }
                for (len in minOf(MAX_SYLLABLE_LENGTH, clean.length - pos) downTo 1) {
                    val sub = clean.substring(pos, pos + len)
                    if (sub in SYLLABLES) {
                        acc.add(Segment(sub, false))
                        dfs(pos + len, acc)
                        acc.removeAt(acc.size - 1)
                        if (out.size >= 64) return
                    }
                }
                if (SYLLABLES_BY_INITIAL.containsKey(clean[pos])) {
                    acc.add(Segment(clean[pos].toString(), true))
                    dfs(pos + 1, acc)
                    acc.removeAt(acc.size - 1)
                }
            }
            dfs(0, ArrayList())
            return out.sortedWith(
                compareByDescending<List<Segment>> { it.count { s -> !s.isInitial } }.thenBy { it.size }
            )
        }

        /**
         * One-edit variants of a single [syllable] that are real syllables:
         * substitute one letter (QWERTY neighbours — same-row and diagonal
         * at both tiers, rows above/below when STRONG), transpose adjacent
         * letters, delete one letter, insert one letter. The insertion is
         * the new one: [correctChunk] has no insertion, so a missing letter
         * ("zhonguo" -> "zhongguo") could never be corrected. At most 16
         * variants, substitutions first. Unlike [correctChunk] this does
         * not require the whole input to segment — it corrects one syllable
         * at a time (v1.0.20). v1.0.33-5: diagonals stay in here — the
         * per-syllable path is the only way "katei" reaches 咖啡
         * ("tei" -> "fei", t->f diagonal; the whole-string tier never
         * runs for it, the input being exactly convertible). A diagonal
         * correction displacing an exact word ("xingqiji" -> 星期一 ahead
         * of 星期几) is fixed in the composer by capping per-syllable
         * scores below the best exact reading, not by dropping
         * diagonals here.
         */
        fun correctSyllable(syllable: String, strength: CorrectionStrength): List<String> {
            if (strength == CorrectionStrength.OFF) return emptyList()
            val out = ArrayList<String>()
            fun accept(cand: String) {
                if (cand != syllable && cand !in out && cand in SYLLABLES) out.add(cand)
            }
            for (i in syllable.indices) {
                for (nb in neighbors(syllable[i], strong = strength == CorrectionStrength.STRONG)) {
                    accept(syllable.substring(0, i) + nb + syllable.substring(i + 1))
                    if (out.size >= 16) return out
                }
            }
            for (i in 0 until syllable.length - 1) { // transposition
                accept(syllable.substring(0, i) + syllable[i + 1] + syllable[i] + syllable.substring(i + 2))
                if (out.size >= 16) return out
            }
            for (i in syllable.indices) { // deletion
                accept(syllable.removeRange(i, i + 1))
                if (out.size >= 16) return out
            }
            for (i in 0..syllable.length) { // insertion (a letter was missed)
                for (c in 'a'..'z') {
                    accept(syllable.substring(0, i) + c + syllable.substring(i))
                    if (out.size >= 16) return out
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
