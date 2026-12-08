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

    @Test fun pinyinKeyParsing() {
        assertEquals("li xiao ming", PinyinEngine.parsePinyinKey("li xiao ming"))
        assertEquals("li xiao ming", PinyinEngine.parsePinyinKey("lixiaoming"))
        assertEquals("li xiao ming", PinyinEngine.parsePinyinKey("li'xiao'ming"))
        assertEquals("lve", PinyinEngine.parsePinyinKey("lue"))
        assertNull(PinyinEngine.parsePinyinKey("zzzz"))
        assertNull(PinyinEngine.parsePinyinKey(""))
    }
}
