// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChineseComposerTest {
    private fun dict(name: String): ConversionDictionary {
        val channel = RandomAccessFile("src/main/assets/chinese/$name", "r").channel
        return ConversionDictionary(channel.map(FileChannel.MapMode.READ_ONLY, 0, channel.size()))
    }

    private val pinyinDict by lazy { dict("pinyin_simp.dict") }
    private val zhuyinDict by lazy { dict("zhuyin_trad.dict") }

    private fun ChineseComposer.typeAll(s: String) = s.codePoints().forEach { assertTrue(type(it), "rejected ${String(Character.toChars(it))}") }

    @Test fun dictionaryExactAndPrefix() {
        assertEquals("你好", pinyinDict.exact("ni hao").first().word)
        assertTrue(pinyinDict.exact("not a key").isEmpty())
        val prefix = pinyinDict.prefix("ni h", 20).map { it.word }
        assertTrue("你好" in prefix, prefix.toString())
        assertTrue(prefix.all { it.length == 2 }, "prefix lookup must keep syllable count: $prefix")
    }

    @Test fun pinyinSegmentation() {
        val e = PinyinEngine(pinyinDict)
        assertEquals(listOf("ni", "hao"), e.segment("nihao").map { it.raw })
        assertEquals(listOf("xian"), e.segment("xian").map { it.raw })
        assertEquals(listOf("xi", "an"), e.segment("xi'an").map { it.raw })
        assertEquals(listOf("zhong", "guo", "r"), e.segment("zhongguor").map { it.raw })
        assertFalse(e.segment("zhongguor").last().complete)
        assertEquals("lve", e.segment("lue").single().key)
    }

    @Test fun pinyinNihao() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihao")
        assertEquals("ni'hao", c.composingText)
        assertEquals("你好", c.candidates.first().text)
        assertEquals(2, c.candidates.first().syllables)
        assertEquals("你好", c.space())
        assertFalse(c.isComposing)
    }

    @Test fun pinyinPartialLastSyllable() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nih")
        assertTrue(c.candidates.take(5).any { it.text == "你好" }, c.candidates.take(10).toString())
    }

    @Test fun pinyinPartialPickKeepsRest() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woshixuesheng")
        val wo = c.candidates.first { it.syllables == 1 && it.text == "我" }
        assertEquals("我", c.pick(wo))
        assertEquals("shi'xue'sheng", c.composingText)
        assertEquals(3, c.candidates.first().syllables)
        assertTrue(c.candidates.any { it.text == "学" || it.text == "是" })
    }

    @Test fun commitBestChainsPhrases() {
        // no single dictionary phrase covers the whole input, so conversion is assembled from several picks
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woaizhongguo")
        val text = c.commitBest()
        assertTrue(text.endsWith("中国"), text)
        assertTrue(text.startsWith("我"), text)
        assertFalse(c.isComposing)
    }

    @Test fun pinyinUppercaseAndRaw() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("Ni'Hao")
        assertEquals("你好", c.candidates.first().text)
        assertEquals("nihao", c.commitRaw())
        assertFalse(c.type('\''.code), "apostrophe must not start a composition")
        assertFalse(c.type('1'.code))
    }

    @Test fun pinyinBackspace() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("ni")
        assertTrue(c.backspace())
        assertTrue(c.backspace())
        assertFalse(c.isComposing)
        assertFalse(c.backspace())
    }

    @Test fun zhuyinSegmentation() {
        val e = ZhuyinEngine(zhuyinDict)
        // ㄋㄧˇ ㄏㄠˇ
        val s = e.segment("ㄋㄧˇㄏㄠˇ")
        assertEquals(listOf("ㄋㄧˇ", "ㄏㄠˇ"), s.map { it.key })
        assertTrue(s.all { it.complete })
        // untoned syllable followed by an initial gets an implicit first tone
        assertEquals(listOf("ㄊㄚ", "ㄇㄣ˙"), e.segment("ㄊㄚㄇㄣ˙").map { it.key })
        assertFalse(e.segment("ㄋㄧ").single().complete)
    }

    @Test fun zhuyinNihaoTraditional() {
        val c = ChineseComposer(ZhuyinEngine(zhuyinDict))
        c.typeAll("ㄋㄧˇㄏㄠˇ")
        assertEquals("ㄋㄧˇㄏㄠˇ", c.composingText)
        assertEquals("你好", c.candidates.first().text)
        assertEquals("你好", c.space())
    }

    @Test fun zhuyinSpaceIsFirstTone() {
        val c = ChineseComposer(ZhuyinEngine(zhuyinDict))
        c.typeAll("ㄊㄞˊㄨㄢ") // 臺灣 / 台灣: ㄊㄞˊ ㄨㄢ (first tone)
        assertNull(c.space(), "space after an untoned syllable types the first tone")
        val top = c.candidates.take(3).map { it.text }
        assertTrue(top.any { it == "臺灣" || it == "台灣" }, top.toString())
        assertTrue(c.space()!!.endsWith("灣"))
        assertFalse(c.isComposing)
    }

    @Test fun zhuyinToneNeedsSyllable() {
        val c = ChineseComposer(ZhuyinEngine(zhuyinDict))
        assertFalse(c.type('ˇ'.code))
        c.typeAll("ㄇㄚˇ")
        assertFalse(c.type('ˋ'.code), "two tones in a row")
        assertEquals("馬", c.candidates.first { it.text == "馬" }.text)
    }

    @Test fun commitBestFallsBackToRaw() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("iii")
        assertEquals("iii", c.commitBest())
        assertFalse(c.isComposing)
    }

    @Test fun commonSingleCharactersAreCandidates() {
        // 课 (class) is the 6th candidate for "ke": the candidate bar must offer more than the 3 strip slots
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("ke")
        val words = c.candidates.map { it.text }
        assertTrue("课" in words.take(10), words.take(10).toString())
        assertTrue(words.size > 30, "only ${words.size} candidates")
    }

    @Test fun fuzzySiGivesShi() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("si")
        assertTrue(c.candidates.take(10).any { it.text == "是" }, c.candidates.take(10).toString())
    }

    @Test fun fuzzyOffSiHasNoShi() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("si")
        assertFalse(c.candidates.any { it.text == "是" })
    }

    @Test fun fuzzyZaoGivesZhao() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zao")
        assertTrue(c.candidates.take(12).any { it.text == "找" }, c.candidates.take(12).toString())
        assertTrue(c.candidates.take(12).any { it.text == "照" }, c.candidates.take(12).toString())
    }

    @Test fun fuzzyPairSwitch() {
        // only s~sh off: "si" loses 是, "zao" still gains 找
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyPairs = FuzzyPair.ALL_BITS and FuzzyPair.S_SH.bit.inv())
        c.typeAll("si")
        assertFalse(c.candidates.any { it.text == "是" })
        val c2 = ChineseComposer(PinyinEngine(pinyinDict))
        c2.options = PinyinOptions.DEFAULT.copy(fuzzyPairs = FuzzyPair.ALL_BITS and FuzzyPair.S_SH.bit.inv())
        c2.typeAll("zao")
        assertTrue(c2.candidates.take(12).any { it.text == "找" })
    }

    @Test fun fuzzyExactFloorSaGivesShaTop10() {
        // v1.0.3-4.1 floor: the whole-syllable fuzzy exact match 沙 (fuzzy
        // "sha", freq 42765) was buried at rank ~32 under high-frequency
        // prefix completions (三/上/散…); the floor guarantees it into the
        // top 10 without moving the top 9 (上/啥 stay, 三 stays first).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sa")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("沙" in top10, top10.toString())
        assertTrue("上" in top10, top10.toString())
        assertTrue("啥" in top10, top10.toString())
        assertEquals("三", c.candidates.first().text)
    }

    @Test fun fuzzyExactFloorNaGivesLaTop10() {
        // same floor, second witness: 蜡 (fuzzy "la", the most-buried fuzzy
        // exact match for "na", natural rank ~36) lands in the top 10;
        // 啦 stays near the top and 喇 stays in the list, unpromoted.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("na")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("蜡" in top10, top10.toString())
        assertTrue("啦" in top10, top10.toString())
        assertEquals("那", c.candidates.first().text)
        assertTrue("喇" in c.candidates.map { it.text })
    }

    @Test fun fuzzyExactFloorLeavesNearMissAlone() {
        // the floor only rescues matches buried past rank 20: 爪 (fuzzy
        // "zhao" for "zao", natural rank 20) is one short of the gate, so
        // the top 10 stays in frequency order — 找/照 keep their places
        // and 躁 stays 10th.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zao")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("找" in top10, top10.toString())
        assertTrue("照" in top10, top10.toString())
        assertEquals("躁", c.candidates[9].text)
        assertTrue("爪" !in top10, top10.toString())
    }

    @Test fun fuzzyExactFloorLeavesSiAlone() {
        // same gate, the other side: for "si" the most-buried fuzzy exact
        // match is 屎 at rank 16 — one swipe away, not deeply buried — so
        // the floor must not promote it over 事 (rank 10).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("si")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("事" in top10, top10.toString())
        assertTrue("屎" !in top10, top10.toString())
        assertEquals("是", c.candidates.first().text)
    }

    @Test fun fuzzyPrefixZhaGivesZhao() {
        // unfinished last syllable: "zha" is still short of "zhao", but 找/照
        // must already surface near the top (v1.0.2-4.1), not behind 40 exact matches
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zha")
        assertTrue(c.candidates.take(10).any { it.text == "找" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.take(10).any { it.text == "照" }, c.candidates.take(10).toString())
    }

    @Test fun fuzzyPrefixSaGivesShang() {
        // unfinished last syllable with a fuzzy initial: "sa" completes to 上/商
        // via fuzzy "sha" -> shang, while the fuzzy exact match 啥 stays near the top.
        // (沙 itself is a rare word in this dictionary, so it sits further down;
        // what matters here is that the fuzzy prefix path adds 上 without pushing
        // the fuzzy exact matches out of the list.)
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sa")
        assertTrue(c.candidates.take(10).any { it.text == "上" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.take(10).any { it.text == "啥" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.any { it.text == "沙" })
    }

    @Test fun fuzzyPrefixNihaGivesNihaoTop() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("niha")
        assertTrue(c.candidates.take(3).any { it.text == "你好" }, c.candidates.take(5).toString())
    }

    @Test fun fuzzyTailNihGivesNiFang() {
        // v1.0.4-4.1: the one-letter tail "h" of "nih" never got a fuzzy form
        // (fuzzyAlternates drops length-1 tails), so 你放/你发 via fuzzy "f"
        // were missing even though 你好 itself was already rank 4 via the
        // exact prefix. The tail now completes at the 1/16 fuzzy-prefix
        // penalty, and the exact-prefix top 5 does not move.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nih")
        assertTrue(c.candidates.take(5).any { it.text == "你好" }, c.candidates.take(5).toString())
        assertTrue(c.candidates.any { it.text == "你放" })
        assertTrue(c.candidates.any { it.text == "你发" })
    }

    @Test fun fuzzyTailNizhGivesNiZai() {
        // v1.0.4-4.1: tail "zh" is a syllable prefix, not a syllable, so its
        // fuzzy form "z" was dropped too; 你在 via "ni z" was missing.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nizh")
        assertTrue(c.candidates.take(10).any { it.text == "你在" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.take(10).any { it.text == "你这" }, c.candidates.take(10).toString())
    }

    @Test fun fuzzyTailNizhoGivesNiZou() {
        // v1.0.4-4.1: tail "zho" -> fuzzy "zo" completes to 你走/你总;
        // the exact prefix "ni zho" alone only reached 你中/泥中.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nizho")
        assertTrue(c.candidates.take(5).any { it.text == "你走" }, c.candidates.take(5).toString())
        assertTrue(c.candidates.take(10).any { it.text == "你总" }, c.candidates.take(10).toString())
    }

    @Test fun fuzzyTailOffNihHasNoNiFang() {
        // tail fuzzy completions follow the fuzzy switch like every other
        // fuzzy path: with fuzzy off, "nih" keeps its exact-prefix 你好
        // and loses the fuzzy-tail 你放/你发.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("nih")
        assertTrue(c.candidates.take(5).any { it.text == "你好" }, c.candidates.take(5).toString())
        assertFalse(c.candidates.any { it.text == "你放" })
        assertFalse(c.candidates.any { it.text == "你发" })
    }

    @Test fun fuzzyTailLaGivesRanRangFloorKeepsNa() {
        // v1.0.4-4.2 re-run of the v1.0.3 floor probes: "la" gains 然/让
        // via the new tail variant "ra" (l ~ r), while the v1.0.3 floor
        // still holds 纳 at rank 10 and 哪/拿 stay in the list (ranks 11/12).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("la")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("然" in top10, top10.toString())
        assertTrue("让" in top10, top10.toString())
        assertTrue("纳" in top10, top10.toString())
        assertTrue(c.candidates.any { it.text == "哪" })
        assertTrue(c.candidates.any { it.text == "拿" })
    }

    @Test fun fuzzyTailSihGivesSiFaTop10() {
        // v1.0.5-4.1: tail "h" of "sih" gets fuzzy "f", so 司法 via "si f"
        // reaches the top 10; the exact prefix keeps 似乎 first and 四海 top 4.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sih")
        assertEquals("似乎", c.candidates.first().text)
        assertTrue(c.candidates.take(10).any { it.text == "四海" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.take(10).any { it.text == "司法" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.any { it.text == "四方" })
        assertNull(c.correctionHint)
    }

    @Test fun fuzzyTailSihOffLosesSiFa() {
        // same tail, fuzzy off: 似乎/四海 stay, 司法 drops out of the list.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("sih")
        assertEquals("似乎", c.candidates.first().text)
        assertTrue(c.candidates.take(10).any { it.text == "四海" })
        assertFalse(c.candidates.any { it.text == "司法" })
    }

    @Test fun fuzzyTailShihGivesShiFenInList() {
        // v1.0.5-4.1: tail "h" of "shih" -> fuzzy "f": 十分/是非/释放 via
        // "shi f" enter the list (below the top 10, so the exact-prefix
        // top 10 does not move); 时候 stays first.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("shih")
        assertEquals("时候", c.candidates.first().text)
        assertTrue(c.candidates.any { it.text == "十分" })
        assertTrue(c.candidates.any { it.text == "是非" })
        assertTrue(c.candidates.any { it.text == "释放" })
        assertNull(c.correctionHint)
    }

    @Test fun fuzzyTailChihGivesChiFanFirst() {
        // v1.0.5-4.1: tail "h" of "chih" -> fuzzy "f": 吃饭 via "chi f"
        // takes first place, 吃货 stays in the top 10.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("chih")
        assertEquals("吃饭", c.candidates.first().text)
        assertTrue(c.candidates.take(10).any { it.text == "吃货" }, c.candidates.take(10).toString())
        assertNull(c.correctionHint)
    }

    @Test fun fuzzyTailRenhGivesRenFaInList() {
        // v1.0.5-4.1: tail "h" of "renh" -> fuzzy "f": 人和/人发 via
        // "ren f" enter the list.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("renh")
        assertTrue(c.candidates.any { it.text == "人和" })
        assertTrue(c.candidates.any { it.text == "人发" })
        assertNull(c.correctionHint)
    }

    @Test fun fuzzyTailUnfinishedNeverCorrects() {
        // v1.0.5-4.3: an unfinished last syllable is not a complete-syllable
        // input, so the fuzzy tail must never produce a correction hint —
        // exactlyConvertible is untouched by the tail variants.
        val engine = PinyinEngine(pinyinDict)
        for (input in listOf("nih", "nizh", "sih", "shih", "zha", "nizho")) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertNull(c.correctionHint, input)
        }
    }

    @Test fun correctionStandardNiahoNoCorrection() {
        // transposition needs the strong tier: standard must not correct "niaho"
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("niaho")
        assertFalse(c.candidates.any { it.text == "你好" })
        assertNull(c.correctionHint)
    }

    @Test fun correctionLeavesLongPhraseAlone() {
        // a valid long input assembled from shorter exact matches must not be "corrected"
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woaizhongguo")
        assertNull(c.correctionHint)
        assertTrue(c.commitBest().startsWith("我"))
    }

    @Test fun correctionLeavesShijieAlone() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("shijie")
        assertEquals("世界", c.candidates.first().text)
        assertNull(c.correctionHint)
    }

    @Test fun correctionNihap() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihap")
        assertEquals("你好", c.candidates.first().text)
        assertEquals("nihap → nihao", c.correctionHint)
    }

    @Test fun correctionOffNihapHasNoNihao() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(correction = CorrectionStrength.OFF)
        c.typeAll("nihap")
        assertFalse(c.candidates.any { it.text == "你好" })
        assertNull(c.correctionHint)
    }

    @Test fun correctionStrongTransposition() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(correction = CorrectionStrength.STRONG)
        c.typeAll("niaho")
        assertEquals("你好", c.candidates.first().text)
    }

    @Test fun correctionLeavesCorrectInputAlone() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihao")
        assertEquals("你好", c.candidates.first().text)
        assertNull(c.correctionHint)
    }

    @Test fun userDictionaryWordFirst() {
        val dir = java.nio.file.Files.createTempDirectory("user-dict-test").toFile()
        val userDict = UserDictionary(dir)
        userDict.systemDict = pinyinDict
        assertTrue(userDict.add("李小明", "li xiao ming", true))
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.userWords = userDict
        c.typeAll("lixiaoming")
        assertEquals("李小明", c.candidates.first().text)
        // typing only the first two syllables already offers it
        val c2 = ChineseComposer(PinyinEngine(pinyinDict))
        c2.userWords = userDict
        c2.typeAll("lixiao")
        assertTrue(c2.candidates.take(10).any { it.text == "李小明" }, c2.candidates.take(10).toString())
    }

    @Test fun userDictionaryAutoLearn() {
        val dir = java.nio.file.Files.createTempDirectory("user-dict-test").toFile()
        val userDict = UserDictionary(dir)
        userDict.systemDict = pinyinDict
        assertFalse(userDict.contains("李小明"))
        userDict.noteCommit("li xiao ming", "李小明")
        assertFalse(userDict.contains("李小明"), "one occurrence must not auto-add yet")
        userDict.noteCommit("li xiao ming", "李小明")
        assertTrue(userDict.contains("李小明"))
        // system words are never auto-learned
        userDict.noteCommit("ni hao", "你好")
        userDict.noteCommit("ni hao", "你好")
        assertFalse(userDict.contains("你好"))
    }

    @Test fun nextWordBuiltinAndLearned() {
        val store = NextWordStore(java.nio.file.Files.createTempDirectory("next-word-test").toFile())
        assertTrue("吗" in store.suggest("你好"), store.suggest("你好").toString())
        assertTrue(store.suggest("火锅").isEmpty())
        store.noteCommit("火锅", "真好吃")
        assertFalse("真好吃" in store.suggest("火锅"), "one occurrence must not surface yet")
        store.noteCommit("火锅", "真好吃")
        assertTrue("真好吃" in store.suggest("火锅"))
    }

    @Test fun nextWordStrongLearnedBeatsBuiltin() {
        // seen twice: still behind the built-in continuations; seen a third
        // time: a real habit, ranked first (v1.0.2-4.4)
        val store = NextWordStore(java.nio.file.Files.createTempDirectory("next-word-test").toFile())
        store.noteCommit("你好", "在吗")
        store.noteCommit("你好", "在吗")
        assertEquals("吗", store.suggest("你好").first())
        assertTrue("在吗" in store.suggest("你好"))
        store.noteCommit("你好", "在吗")
        assertEquals("在吗", store.suggest("你好").first())
    }

    @Test fun nextWordLearnedOrderIsStable() {
        // equal counts break alphabetically, so the order does not depend on HashMap order
        val store = NextWordStore(java.nio.file.Files.createTempDirectory("next-word-test").toFile())
        store.noteCommit("火锅", "真好吃")
        store.noteCommit("火锅", "真好吃")
        store.noteCommit("火锅", "很辣")
        store.noteCommit("火锅", "很辣")
        assertEquals(listOf("很辣", "真好吃"), store.suggest("火锅"))
    }

    @Test fun nextWordLearnedOrderStableThreeWays() {
        // v1.0.3-4.2 recheck: three pairs with equal counts sort alphabetically
        // no matter the order they were learned in (HashMap order is not stable).
        val store = NextWordStore(java.nio.file.Files.createTempDirectory("next-word-test").toFile())
        for (w in listOf("真好吃", "很辣", "好香")) {
            store.noteCommit("火锅", w)
            store.noteCommit("火锅", w)
        }
        assertEquals(listOf("好香", "很辣", "真好吃"), store.suggest("火锅"))
    }

    @Test fun nextWordPersistsAcrossRestart() {
        // v1.0.3-4.2 recheck: learned pairs survive a restart through the
        // prev\tword\tcount file, with their counts intact (2 = shows,
        // 3 = outranks built-in).
        val dir = java.nio.file.Files.createTempDirectory("next-word-test").toFile()
        val store = NextWordStore(dir)
        store.noteCommit("你好", "在吗")
        store.noteCommit("你好", "在吗")
        waitForFile(java.io.File(dir, "next_words.txt"), "你好\t在吗\t2")
        val reloaded = NextWordStore(dir)
        assertTrue("在吗" in reloaded.suggest("你好"))
        assertEquals("吗", reloaded.suggest("你好").first())
        reloaded.noteCommit("你好", "在吗")
        waitForFile(java.io.File(dir, "next_words.txt"), "你好\t在吗\t3")
        assertEquals("在吗", NextWordStore(dir).suggest("你好").first())
    }

    /** Polls for the async next-word save to land (single-thread executor). */
    private fun waitForFile(file: java.io.File, expectedLine: String) {
        val deadline = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < deadline) {
            if (file.isFile && expectedLine in file.readText()) return
            Thread.sleep(50)
        }
        error("timed out waiting for $file to contain $expectedLine")
    }

    @Test fun pinyinKeyParsing() {
        assertEquals("li xiao ming", PinyinEngine.parsePinyinKey("li xiao ming"))
        assertEquals("li xiao ming", PinyinEngine.parsePinyinKey("lixiaoming"))
        assertEquals("li xiao ming", PinyinEngine.parsePinyinKey("li'xiao'ming"))
        assertEquals("lve", PinyinEngine.parsePinyinKey("lue"))
        assertNull(PinyinEngine.parsePinyinKey("zzzz"))
        assertNull(PinyinEngine.parsePinyinKey(""))
    }
}
