// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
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
        assertEquals("Ni'Hao", c.composingText)
        assertEquals("你好", c.candidates.first().text)
        // v1.0.8-10: the typed case survives into the raw commit (was "nihao")
        assertEquals("NiHao", c.commitRaw())
        assertFalse(c.type('\''.code), "apostrophe must not start a composition")
        assertFalse(c.type('1'.code))
    }

    @Test fun pinyinCapsLockHelloCommitsUppercase() {
        // v1.0.8-10: caps lock + unconvertible English commits as uppercase
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("HELLO")
        assertEquals("HELLO", c.composingText)
        assertEquals("HELLO", c.commitBest())
        assertFalse(c.isComposing)
    }

    @Test fun pinyinCapsLockSingleLetter() {
        // v1.0.8-10: caps lock, single letter, raw commit
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("A")
        assertEquals("A", c.commitRaw())
        assertFalse(c.isComposing)
        c.typeAll("a")
        assertEquals("a", c.commitRaw())
    }

    @Test fun pinyinMixedCaseRaw() {
        // v1.0.8-10: case is remembered per letter, not all-or-nothing
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("HeLLo")
        assertEquals("HeLLo", c.composingText)
        assertEquals("HeLLo", c.commitRaw())
    }

    @Test fun pinyinCapsLockKeepsCandidates() {
        // v1.0.8-10: caps lock must not touch Chinese candidates
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("NIHAO")
        assertEquals("NI'HAO", c.composingText)
        assertEquals("你好", c.candidates.first().text)
        assertEquals("你好", c.space())
        assertFalse(c.isComposing)
    }

    @Test fun pinyinCapsLockBackspaceKeepsCase() {
        // v1.0.8-10: deleting a letter drops its case entry, the rest stay aligned
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("HE")
        assertTrue(c.backspace())
        c.typeAll("LLO")
        assertEquals("HLLO", c.commitRaw())
    }

    @Test fun pinyinCapsLockPickKeepsRemainingCase() {
        // v1.0.8-10: picking a candidate keeps the case of the remaining input
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("WOSHIXUESHENG")
        val wo = c.candidates.first { it.syllables == 1 && it.text == "我" }
        assertEquals("我", c.pick(wo))
        assertEquals("SHI'XUE'SHENG", c.composingText)
    }

    @Test fun fallbackCopiesLiveCaseFromCapsLock() {
        // v1.0.54 B: fallback trials are built fresh, so without caseSource
        // their raw candidates come back lowercase; the live composer passes
        // itself in via caseSource and the trial copies its case.
        val engine = PinyinEngine(pinyinDict)
        val live = ChineseComposer(engine)
        live.typeAll("QQQ")
        assertEquals("QQQ", live.candidates.first().text)
        val (withCase, _) = composeWithFallback("qqq", engine, caseSource = live)
        assertEquals("QQQ", withCase.candidates.first().text)
        val (withoutCase, _) = composeWithFallback("qqq", engine)
        assertEquals("qqq", withoutCase.candidates.first().text)
    }

    @Test fun fallbackCopiesLiveCaseForCapsLockXihuna() {
        // v1.0.54 B: caps-lock XIHUNA — the fallback result with caseSource
        // must match the live composer exactly; without it the bug returns
        // (correction fires and 喜欢 goes #1 in lowercase context).
        val engine = PinyinEngine(pinyinDict)
        val live = ChineseComposer(engine)
        live.typeAll("XIHUNA")
        val (withCase, _) = composeWithFallback("xihuna", engine, caseSource = live)
        assertEquals(live.candidates.take(12).map { it.text }, withCase.candidates.take(12).map { it.text })
        val (withoutCase, _) = composeWithFallback("xihuna", engine)
        assertEquals("喜欢", withoutCase.candidates.first().text)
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

    @Test fun fuzzyExactFloorMinScoreZhunKeepsZun() {
        // v1.0.10-2.1 floor min-score gate, rewritten v1.0.20: the
        // final-only cap now holds 中 (fuzzy "zhong", freq 7.7M) at about
        // rank 10 instead of first — it is no longer the most-buried
        // floor case at all. 准 stays first, 尊 (fuzzy "zun", an initial
        // change, never capped) stays in the top 10, and the ghost 噂
        // (freq 3) stays out of it.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zhun")
        val top10 = c.candidates.take(10).map { it.text }
        assertEquals("准", c.candidates.first().text)
        assertTrue("中" !in c.candidates.take(3).map { it.text }, top10.toString())
        assertTrue("尊" in top10, top10.toString())
        assertTrue("噂" !in top10, top10.toString())
    }

    @Test fun fuzzyExactFloorMinScoreGhostRescuesGone() {
        // same gate, the rest of the real ghost-rescue set (Probe110c,
        // real composer top-12s, not the uncapped simulation): each of
        // these inputs used to show a freq<=136 ghost at rank 10 and now
        // shows its natural rank-10 word instead.
        val cases = mapOf(
            "ran" to ("郎" to "瀼"), "san" to ("桑" to "磉"),
            "can" to ("产" to "鸧"), "zan" to ("掌" to "驵"),
            "cen" to ("臣" to "嶒"), "wen" to ("蚊" to "滃"),
            "sun" to ("隼" to "楯"), "kun" to ("琨" to "硿"),
            "chun" to ("匆" to "蹲")
        )
        for ((input, keepAndGhost) in cases) {
            val (keep, ghost) = keepAndGhost
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            val top10 = c.candidates.take(10).map { it.text }
            assertEquals(keep, c.candidates[9].text, "$input: ${top10}")
            assertTrue(ghost !in top10, "$input: ${top10}")
        }
    }

    @Test fun fuzzyExactFloorMinScoreKeepsLegitRescues() {
        // the gate only drops rescues below the line: every legitimate
        // rescue (most-buried match scoring >= 100) is untouched.
        // sa -> 沙 (5345), na -> 蜡 (3287), fan -> 杭 (4254),
        // shi -> 司 (113973), fen -> 亨 (3353).
        val cases = mapOf(
            "sa" to "沙", "na" to "蜡", "fan" to "杭",
            "shi" to "司", "fen" to "亨"
        )
        for ((input, rescued) in cases) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            val top10 = c.candidates.take(10).map { it.text }
            assertTrue(rescued in top10, "$input: ${top10}")
        }
    }

    @Test fun fanKeepsFangInTop10() {
        // v1.0.26-3: v1.0.20 核准打 fan 方在前 10（#9）；與杭同款釘子，
        // 守住不退化，不動引擎、不調閾值。
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("fan")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("方" in top10, top10.toString())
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

    @Test fun fuzzyTailSihDoubleSwapFreqGate() {
        // v1.0.5-4.1, rewritten v1.0.7-1.1 (was fuzzyTailSihGivesSiFaTop10),
        // rewritten v1.0.8-1.1 (was fuzzyTailSihDoubleSwapShiFen): the
        // double swap used to add "shi f" words at full 1/16 score, so
        // 十分 (rank 7) and 是否 (rank 6) took top-10 slots and 司法 fell
        // to rank 14. Probe108 showed all four "shi f" intruders sit at
        // freq 311600–501736, so the v1.0.8 frequency gate (freq < 250000)
        // keeps them out of the double-swap loop entirely — they are not
        // reachable through any less-swapped key either. 司法 is back at
        // rank 10, 似乎 stays first and 四海 stays in the top 10.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sih")
        assertEquals("似乎", c.candidates.first().text)
        assertTrue(c.candidates.take(10).any { it.text == "四海" }, c.candidates.take(10).toString())
        assertEquals(10, c.candidates.indexOfFirst { it.text == "司法" } + 1, c.candidates.take(15).toString())
        assertFalse(c.candidates.any { it.text == "十分" }, c.candidates.toString())
        assertFalse(c.candidates.any { it.text == "是否" }, c.candidates.toString())
        assertFalse(c.candidates.any { it.text == "示范" }, c.candidates.toString())
        assertFalse(c.candidates.any { it.text == "释放" }, c.candidates.toString())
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
        // v1.0.7-1.3: correctionHint is computed on demand now, so the hint
        // is asserted directly, with no candidates read before it.
        val engine = PinyinEngine(pinyinDict)
        for (input in listOf("nih", "nizh", "sih", "shih", "zha", "nizho")) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertNull(c.correctionHint, input)
            assertTrue(c.candidates.isNotEmpty(), input)
        }
    }

    @Test fun correctionStandardNiahoCorrects() {
        // v1.0.31: transposition moved into the standard tier (was
        // strong-only, pinned by the old correctionStandardNiahoNoCorrection):
        // at the default tier "niaho" now corrects to 你好.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("niaho")
        assertEquals("你好", c.candidates.first().text)
        assertEquals("niaho → nihao", c.correctionHint)
    }

    @Test fun correctionLeavesLongPhraseAlone() {
        // a valid long input assembled from shorter exact matches must not be "corrected"
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woaizhongguo")
        // v1.0.7-1.3: correctionHint is computed on demand — assert it
        // directly, before commitBest, instead of reading candidates first.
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

    @Test fun fuzzyTailHToFCommonWords() {
        // v1.0.6-4.1: more one-letter "h" tails get fuzzy "f" — the common
        // words surface at the top and the exact-prefix first place does
        // not move (撒谎/麻烦/各方/地方 were already first via "sa h" etc.).
        val engine = PinyinEngine(pinyinDict)
        fun check(input: String, first: String, top10: String) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertEquals(first, c.candidates.first().text, input)
            assertTrue(c.candidates.take(10).any { it.text == top10 }, "$input: ${c.candidates.take(10)}")
            assertNull(c.correctionHint, input)
        }
        check("sah", "撒谎", "沙皇")
        check("mah", "麻烦", "马虎")
        check("geh", "各方", "各方")
        check("dih", "地方", "地方")
        // keh: 客服 is rank 3, first is 客户 (exact "ke h" completion)
        val keh = ChineseComposer(engine)
        keh.typeAll("keh")
        assertEquals("客户", keh.candidates.first().text)
        assertTrue(keh.candidates.take(10).any { it.text == "客服" }, keh.candidates.take(10).toString())
        assertNull(keh.correctionHint)
    }

    @Test fun fuzzyTailSahGivesShaFa() {
        // v1.0.7-1.1: the v1.0.6 gap is closed (was fuzzyTailSahShaFaGap) —
        // the double swap combines the whole-key variant "sha h" with the
        // fuzzy tail h->f into "sha f", so 沙发 now surfaces from "sah".
        // 撒谎 stays first, 沙皇 stays in the top 10.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sah")
        assertEquals("撒谎", c.candidates.first().text)
        assertTrue(c.candidates.take(10).any { it.text == "沙皇" }, c.candidates.take(10).toString())
        assertTrue(c.candidates.any { it.text == "沙发" }, c.candidates.toString())
        assertNull(c.correctionHint)
    }

    @Test fun fuzzyTailSahOffLosesShaHuang() {
        // fuzzy off: 沙皇 drops out (it only came via fuzzy "sha h"),
        // 撒谎 stays first via the exact prefix "sa h". v1.0.7-1.1: the
        // double swap needs fuzzy too, so 沙发 drops out as well.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("sah")
        assertEquals("撒谎", c.candidates.first().text)
        assertFalse(c.candidates.any { it.text == "沙皇" })
        assertFalse(c.candidates.any { it.text == "沙发" })
    }

    @Test fun fuzzyTailHToFMidWords() {
        // v1.0.6-4.1: mid-frequency "h" tails — the fuzzy word lands in
        // the top 10 (nah/zah/xih/lih/mih/jih/qih/pih/wuh).
        val engine = PinyinEngine(pinyinDict)
        fun check(input: String, top10: String) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertTrue(c.candidates.take(10).any { it.text == top10 }, "$input: ${c.candidates.take(10)}")
            assertNull(c.correctionHint, input)
        }
        check("nah", "那份")
        check("nah", "那好")
        check("zah", "杂费")
        check("xih", "西方")
        check("lih", "立法")
        check("mih", "米饭")
        check("jih", "积分")
        check("qih", "气氛")
        check("pih", "批发")
        check("wuh", "无法")
        // xih: 喜欢 stays first via the exact prefix "xi h"; wuh: 武汉 first.
        val xih = ChineseComposer(engine)
        xih.typeAll("xih")
        assertEquals("喜欢", xih.candidates.first().text)
        assertTrue(xih.candidates.any { it.text == "媳妇" })
        val wuh = ChineseComposer(engine)
        wuh.typeAll("wuh")
        assertEquals("武汉", wuh.candidates.first().text)
        assertTrue(wuh.candidates.any { it.text == "五分" })
    }

    @Test fun fuzzyTailHToFBuriedWords() {
        // v1.0.6-4.1: the fuzzy word is real but buried under the exact
        // "X h" completions, so it only enters the list, not the top 10 —
        // same 8-slot cap as v1.0.4/v1.0.5, unchanged.
        val engine = PinyinEngine(pinyinDict)
        fun check(input: String, word: String) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertTrue(c.candidates.any { it.text == word }, "$input: $word missing")
            assertFalse(c.candidates.take(10).any { it.text == word }, "$input: $word must stay buried")
            assertNull(c.correctionHint, input)
        }
        check("dah", "大方")
        check("dah", "打发")
        check("tah", "他发")
        check("heh", "何方")
        check("heh", "和风")
        check("bih", "比方")
        check("tih", "提法")
        check("zih", "自发")
        check("zih", "资费")
        check("cih", "词法")
        check("cih", "此番")
        // tih: 体罚 does reach the top 10 (rank 8); jih: 几分 stays in list.
        val tih = ChineseComposer(engine)
        tih.typeAll("tih")
        assertTrue(tih.candidates.take(10).any { it.text == "体罚" }, tih.candidates.take(10).toString())
        val jih = ChineseComposer(engine)
        jih.typeAll("jih")
        assertTrue(jih.candidates.any { it.text == "几分" })
        assertTrue(jih.candidates.take(10).any { it.text == "机会" }, jih.candidates.take(10).toString())
        // qih: 起伏 stays in the list (rank 30).
        val qih = ChineseComposer(engine)
        qih.typeAll("qih")
        assertTrue(qih.candidates.any { it.text == "起伏" })
    }

    @Test fun fuzzyTailReverseSingleLetters() {
        // v1.0.6-4.1: the reverse direction of the v1.0.4/v1.0.5 single-letter
        // tails — f->h, s->sh, z->zh, c->ch, l->n/r, r->l — each completes
        // through the tail key the exact prefix cannot reach.
        val engine = PinyinEngine(pinyinDict)
        fun check(input: String, first: String, top10: String) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertEquals(first, c.candidates.first().text, input)
            assertTrue(c.candidates.take(10).any { it.text == top10 }, "$input: ${c.candidates.take(10)}")
            assertNull(c.correctionHint, input)
        }
        // nif: "ni h" via tail f->h — the mirror of nih ("ni f" via h->f).
        check("nif", "你会", "你好")
        // nis: "ni sh" via tail s->sh; 你死 stays top 10 via exact "ni s".
        check("nis", "你是", "你死")
        // niz: "ni zh" via tail z->zh — the mirror of nizh ("ni z" via zh->z).
        check("niz", "你在", "你这")
        // nil: exact "ni l" keeps 你来 first; fuzzy "ni n" adds 你能.
        // (你俩's top-10 slot is checked in the separate v1.0.7 block below:
        // the double swap displaces it to rank 12.)
        val nil = ChineseComposer(engine)
        nil.typeAll("nil")
        assertEquals("你来", nil.candidates.first().text)
        assertTrue(nil.candidates.any { it.text == "你能" })
        assertNull(nil.correctionHint)
        // nir: "ni l" via tail r->l.
        val nir = ChineseComposer(engine)
        nir.typeAll("nir")
        assertTrue(nir.candidates.take(10).any { it.text == "你来" }, nir.candidates.take(10).toString())
        assertTrue(nir.candidates.any { it.text == "你俩" })
        assertTrue(nir.candidates.any { it.text == "你了" })
        assertNull(nir.correctionHint)
        // v1.0.7-1.1: "nil" keeps 你来 first and 你能 in the list, but the
        // double swap adds "li r" words, so 例如 (rank 4) takes a top-10
        // slot and 你俩 drops to rank 12 — still in the list, just displaced
        // by a higher-frequency double-swap word.
        // v1.0.8-1.1: the frequency gate (freq < 250000) keeps 例如 /
        // 利润 / 理念 (all ~500k) out of the double-swap loop, so 你俩 is
        // back at rank 9. 理论 / 力量 / 利率 stay in the top 10 — they
        // were never double-swap-only, they come through the whole-key
        // variant prefix "li l", which the gate does not touch.
        val nil2 = ChineseComposer(engine)
        nil2.typeAll("nil")
        assertEquals("你来", nil2.candidates.first().text)
        assertFalse(nil2.candidates.any { it.text == "例如" }, nil2.candidates.toString())
        assertFalse(nil2.candidates.any { it.text == "利润" }, nil2.candidates.toString())
        assertFalse(nil2.candidates.any { it.text == "理念" }, nil2.candidates.toString())
        assertEquals(9, nil2.candidates.indexOfFirst { it.text == "你俩" } + 1, nil2.candidates.take(15).toString())
        assertTrue(nil2.candidates.take(10).any { it.text == "理论" }, nil2.candidates.take(10).toString())
        assertNull(nil2.correctionHint)
    }

    @Test fun fuzzyTailNicNichGiveNiCheng() {
        // v1.0.6-4.1: tail c->ch ("ni ch") surfaces 昵称 first; nich
        // (tail ch->c) reaches the same words through "ni c" plus the
        // exact "ni ch" completions.
        val engine = PinyinEngine(pinyinDict)
        val nic = ChineseComposer(engine)
        nic.typeAll("nic")
        assertEquals("昵称", nic.candidates.first().text)
        assertTrue(nic.candidates.take(10).any { it.text == "你才" }, nic.candidates.take(10).toString())
        assertTrue(nic.candidates.take(10).any { it.text == "你吃" }, nic.candidates.take(10).toString())
        assertNull(nic.correctionHint)
        val nich = ChineseComposer(engine)
        nich.typeAll("nich")
        assertEquals("昵称", nich.candidates.first().text)
        assertTrue(nich.candidates.take(10).any { it.text == "你吃" }, nich.candidates.take(10).toString())
        assertTrue(nich.candidates.take(10).any { it.text == "你才" }, nich.candidates.take(10).toString())
        // v1.0.7-1.1: the double swap adds "li c" words, so 立场 (rank 2)
        // takes a top-10 slot and 你从 drops to rank 11 — still in the list,
        // just displaced by a higher-frequency double-swap word.
        // v1.0.8-1.1: the frequency gate (freq < 250000) keeps 理财
        // (260015) out of the double-swap loop, so 你从 is back at rank 10.
        // 立场 stays at rank 2 — it was never double-swap-only, it also
        // comes through the whole-key variant prefix "li ch" at the same
        // 1/16 score, which the gate does not touch.
        assertTrue(nich.candidates.take(10).any { it.text == "立场" }, nich.candidates.take(10).toString())
        assertFalse(nich.candidates.any { it.text == "理财" }, nich.candidates.toString())
        assertEquals(10, nich.candidates.indexOfFirst { it.text == "你从" } + 1, nich.candidates.take(15).toString())
        assertNull(nich.correctionHint)
    }

    @Test fun fuzzyTailNishGivesNiSuoTop10() {
        // v1.0.6-4.1: tail "sh" -> fuzzy "s" gives 你所 via "ni s" in the
        // top 10; 你三/你四 stay out — the fuzzy-prefix lookup is capped
        // at 8, so lower-frequency "ni s" words do not make the cut (the
        // exact "ni s" prefix at limit 40 would have included them).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nish")
        assertEquals("你是", c.candidates.first().text)
        assertTrue(c.candidates.take(10).any { it.text == "你所" }, c.candidates.take(10).toString())
        assertFalse(c.candidates.any { it.text == "你三" })
        assertFalse(c.candidates.any { it.text == "你四" })
        assertNull(c.correctionHint)
    }

    @Test fun fuzzyTailNifOffLosesNiHao() {
        // reverse tail follows the fuzzy switch: with fuzzy off, "nif"
        // loses 你好/你还 (only reachable via "ni h") and keeps 你发
        // via the exact prefix "ni f".
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("nif")
        assertFalse(c.candidates.any { it.text == "你好" })
        assertFalse(c.candidates.any { it.text == "你还" })
        assertTrue(c.candidates.any { it.text == "你发" })
    }

    @Test fun fuzzyTailNilOffLosesNiNeng() {
        // same switch check for the l->n tail: 你能 (via "ni n") drops
        // out with fuzzy off, while 你来 stays first via exact "ni l".
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("nil")
        assertEquals("你来", c.candidates.first().text)
        assertFalse(c.candidates.any { it.text == "你能" })
    }

    @Test fun fuzzyTailNihaohWoaihNeverCorrect() {
        // v1.0.6-4.1: a one-letter tail after complete syllables is still
        // unfinished input — no correction hint, and the completed part
        // still converts (你好 rank 2, 我爱 first).
        val engine = PinyinEngine(pinyinDict)
        val n = ChineseComposer(engine)
        n.typeAll("nihaoh")
        assertTrue(n.candidates.take(10).any { it.text == "你好" }, n.candidates.take(10).toString())
        assertNull(n.correctionHint)
        val w = ChineseComposer(engine)
        w.typeAll("woaih")
        assertEquals("我爱", w.candidates.first().text)
        assertNull(w.correctionHint)
    }

    @Test fun fuzzyTailUnfinished61NeverCorrects() {
        // v1.0.6-4.3: every new unfinished tail from this version must
        // never produce a correction hint — exactlyConvertible is
        // untouched by the tail variants.
        // v1.0.7-1.3: correctionHint is computed on demand — assert it
        // directly, with no candidates read before it.
        val engine = PinyinEngine(pinyinDict)
        for (input in listOf("sah", "mah", "dah", "nah", "tah", "zah", "geh", "keh",
            "heh", "xih", "lih", "dih", "mih", "jih", "qih", "bih", "pih", "tih",
            "zih", "cih", "wuh", "nif", "nis", "nish", "niz", "nic", "nich", "nil",
            "nir", "nihaoh", "woaih")) {
            val c = ChineseComposer(engine)
            c.typeAll(input)
            assertNull(c.correctionHint, input)
            assertTrue(c.candidates.isNotEmpty(), input)
        }
    }

    @Test fun correctionLeavesNihaiAlone() {
        // v1.0.6-4.3: "nihai" is exactly convertible as ni hai -> 你还,
        // so no correction fires even though ni hao is one neighbour away.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihai")
        assertEquals("你还", c.candidates.first().text)
        assertNull(c.correctionHint)
    }

    @Test fun correctionLeavesShijiewAlone() {
        // v1.0.6-4.3: "shijiew" is still being typed — "shi jie w" is a
        // prefix of 世界卫生 — so no correction fires, standard or strong.
        val engine = PinyinEngine(pinyinDict)
        for (strength in listOf(CorrectionStrength.STANDARD, CorrectionStrength.STRONG)) {
            val c = ChineseComposer(engine)
            c.options = PinyinOptions.DEFAULT.copy(correction = strength)
            c.typeAll("shijiew")
            assertEquals("世界", c.candidates.first().text, strength.toString())
            assertNull(c.correctionHint, strength.toString())
        }
    }

    @Test fun correctionWoaizhonggupAssemblesPhrase() {
        // v1.0.32: "woaizhonggup" corrects to woaizhongguo (p->o), and
        // the corrected phrase assembles — 我爱中国 is not one dictionary
        // word, but 我爱 + 中国 is — so the phrase lands first, with the
        // hint. (The v1.0.6-4.3 test pinned the old behaviour — 我爱 first,
        // no hint — because the correction tier only ever added leading
        // prefixes; that expectation was rewritten when phrase assembly
        // landed. The old comment's claim that the corrected key "keeps
        // the trailing p" was wrong: the correction replaces p with o.)
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("woaizhonggup")
        assertEquals("我爱中国", c.candidates.first().text)
        assertEquals("woaizhonggup → woaizhongguo", c.correctionHint)
    }

    @Test fun correctionDiagonalBuhaoyisj() {
        // v1.0.33: diagonal neighbours — "buhaoyisj" can only correct by
        // substituting j->i (i sits up-right of j); deletion gives
        // "buhaoyis" and transposition nothing, so without diagonals the
        // input has no correction at all (v1.0.32 known limit, MISS).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("buhaoyisj")
        assertEquals("不好意思", c.candidates.first().text)
        assertEquals("buhaoyisj → buhaoyisi", c.correctionHint)
    }

    @Test fun correctionDiagonalXihkan() {
        // v1.0.33: k->u is an up-left diagonal (u sits above-left of k);
        // "xihkan" corrects to 喜欢 first, with the hint.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("xihkan")
        assertEquals("喜欢", c.candidates.first().text)
        assertEquals("xihkan → xihuan", c.correctionHint)
    }

    @Test fun correctionDiagonalVuojia() {
        // v1.0.33: v->g is an up-right diagonal; "vuojia" corrects to
        // 国家 first, ahead of the rival v->d correction 多家.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("vuojia")
        assertEquals("国家", c.candidates.first().text)
        assertEquals("vuojia → guojia", c.correctionHint)
    }

    @Test fun correctionDiagonalKatei() {
        // v1.0.33: t->f is a down-left diagonal; "katei" corrects to
        // 咖啡 first. (No hint assertion: the word arrives via the
        // per-syllable path first, so the whole-string correction's hint
        // stays pending and unconfirmed — same rule as v1.0.32's
        // pending promotion. The probe records the observed NONE.)
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("katei")
        assertEquals("咖啡", c.candidates.first().text)
    }

    @Test fun phraseAssemblyCorrectInputs() {
        // v1.0.32: phrases that are not one dictionary word assemble
        // from their component words and land first — Probe132 A-group,
        // all #1 on the real dictionary (was 0/10 before assembly).
        for ((input, phrase) in listOf(
            "woaizhongguo" to "我爱中国", "woaichifan" to "我爱吃饭",
            "womenquchifan" to "我们去吃饭", "jintianhenhao" to "今天很好",
            "chifanma" to "吃饭吗", "nizaiganma" to "你在干嘛",
            "wozaigongzuo" to "我在工作", "tianqizenmeyang" to "天气怎么样",
            "wananshuijiao" to "晚安睡觉", "zaodianxiu" to "早点修"
        )) {
            val top = top10(input)
            assertEquals(phrase, top.first(), "$input: $top")
        }
    }

    @Test fun phraseAssemblyTailTypos() {
        // v1.0.32: a tail typo on a phrase still reaches the whole
        // phrase first, with the hint naming the corrected input.
        for ((input, phrase, hint) in listOf(
            Triple("woaichifam", "我爱吃饭", "woaichifam → woaichifan"),
            Triple("mingtianjiam", "明天见", "mingtianjiam → mingtianjian"),
            Triple("xiexienim", "谢谢您", "xiexienim → xiexieni"),
            Triple("zaijiam", "再见", "zaijiam → zaijia")
        )) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertEquals(phrase, c.candidates.first().text, "$input: ${c.candidates.take(5).map { it.text }}")
            assertEquals(hint, c.correctionHint, input)
        }
        // v1.0.33: the documented miss is fixed by the diagonal design
        // (j->i): "buhaoyisj" now reaches 不好意思 #1 with the hint.
        // Covered by correctionDiagonalBuhaoyisj; the obsolete block
        // below is removed, not rewritten — its premise is false.
    }

    @Test fun correctionTierGhostFloorJintina() {
        // v1.0.34-1: the correction-tier floor gates on the correction's
        // bestFreq, not the word: "jinyina" (best reading 金伊娜, 153)
        // and "jinina" (吉妮娜, 87) are below CORRECTION_TIER_MIN_FREQ
        // and add nothing, while 今天 #1 and its hint are untouched.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("jintina")
        val words = c.candidates.map { it.text }
        assertEquals("今天", words.first(), "jintina: $words")
        assertEquals("jintina → jintian", c.correctionHint)
        assertTrue("金伊娜" !in words, "jintina: $words")
        assertTrue("吉妮娜" !in words, "jintina: $words")
    }

    @Test fun correctionTierBlockOrderZhongvuo() {
        // v1.0.34-2: the correction block is longest-first, so 中国
        // (the second correction's full-key word) lands #2 instead of
        // #10 behind the first correction's one-character partials.
        // 众多 stays #1 (bestFreq coin flip, accepted); 种过／中过 stay
        // in the list as true alternative readings of the same key.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zhongvuo")
        val top = c.candidates.take(10).map { it.text }
        assertEquals("众多", top[0], "zhongvuo: $top")
        assertEquals("中国", top[1], "zhongvuo: $top")
        assertEquals("zhongvuo → zhongduo", c.correctionHint)
        assertTrue("种过" in top, "zhongvuo: $top")
        assertTrue("中过" in top, "zhongvuo: $top")
    }

    @Test fun correctionTierPartialBlockFaweixin() {
        // v1.0.36-0: the correction block for "faweixin" is partial —
        // every word covers only part of its corrected key (他为 2/3,
        // 他 1/3 of taweixin) — so the complete raw assembly 发微信
        // outranks the whole block and lands #1. The tier itself still
        // fires: the hint stays "faweixin → taweixin".
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("faweixin")
        assertEquals("发微信", c.candidates.first().text)
        assertEquals("faweixin → taweixin", c.correctionHint)
    }

    @Test fun correctionTierPartialBlockKanweixin() {
        // v1.0.36-0: same shape as faweixin — 看微信 is the complete
        // raw assembly, the anweixin block (安慰 2/3, 按 1/3) is partial.
        // v1.0.52: this test goes through the fallback entry
        // (composeWithFallback) — the engine alone no longer admits the
        // filter-dropped anweixin; only the runtime-restoration trial
        // restores the hint. Every other test in this file stays on the
        // direct composer path (combo baseline unchanged).
        val (o, _) = composeWithFallback("kanweixin", PinyinEngine(pinyinDict))
        assertEquals("看微信", o.top1)
        assertEquals("kanweixin → anweixin", o.hint)
    }

    @Test fun correctionTierPartialBlockZuodianxin() {
        // v1.0.36-0: same shape — 做点心 is the complete raw assembly,
        // the zuidianxin block is eight single characters, each 1/3.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zuodianxin")
        assertEquals("做点心", c.candidates.first().text)
        assertEquals("zuodianxin → zuidianxin", c.correctionHint)
    }

    @Test fun correctionTierWeakAssemblyHebeishu() {
        // v1.0.37-0: the v1.0.36 side effect, restored. 和倍数 is a weak
        // assembly (weakest chunk 倍数 102170 < 160k), so the partial
        // hefeishu block inserts ahead of it exactly as in v1.0.32:
        // 合肥 back to #1, 和倍数 behind it, hint still fires.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("hebeishu")
        val top = c.candidates.take(10).map { it.text }
        assertEquals("合肥", top[0], "hebeishu: $top")
        assertTrue(top.indexOf("和倍数") > 1, "hebeishu: $top")
        assertEquals("hebeishu → hefeishu", c.correctionHint)
    }

    @Test fun correctionTierWeakAssemblyShengwanfan() {
        // v1.0.40-0: superseded by the supplement — 盛碗饭 is now a
        // product-decided dictionary entry (DESIGN.md v1.0.40 card,
        // freq 20000), so shengwanfan is exactly convertible: the
        // whole-key word takes #1 and the correction tier stays off
        // (hint NONE), same as the chidianfan hint disappearance in
        // the same card. The v1.0.37 pin (成 #1 via the chengwanfan
        // block, 盛碗饭 MISS) only held while 盛碗饭 was absent from
        // the dictionary; the weak 生晚饭 assembly no longer surfaces
        // at all once the exact word exists.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("shengwanfan")
        val top = c.candidates.take(12).map { it.text }
        assertEquals("盛碗饭", top[0], "shengwanfan: $top")
        assertNull(c.correctionHint)
    }

    @Test fun correctionTierCompleteBlockXihuna() {
        // v1.0.36-0: the guard nail — the xihuna block is complete
        // (喜欢 covers 2/2 of xihuan), so the v1.0.32 rule applies
        // unchanged: the complete correction 喜欢 still lands ahead of
        // the assembled 西湖那. Splitting on raw/corrected instead of
        // complete/partial would flip this test.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("xihuna")
        val top = c.candidates.take(10).map { it.text }
        assertEquals("喜欢", top[0], "xihuna: $top")
        assertTrue(top.indexOf("西湖那") > 0, "xihuna: $top")
        assertEquals("xihuna → xihuan", c.correctionHint)
    }

    @Test fun correctionTierFloorKeepsMingtianjian() {
        // v1.0.34-1: the floor must not kill a first correction's
        // full-key word — 明天见's correction bestFreq is itself 4525,
        // above the 1000 floor (the v1.0.33 10k floor killed it).
        // Same wording as phraseAssemblyTailTypos, pinned here so the
        // floor can never regress it.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("mingtianjiam")
        assertEquals("明天见", c.candidates.first().text)
        assertEquals("mingtianjiam → mingtianjian", c.correctionHint)
    }

    @Test fun correctionTierFloorKeepsRareReadings() {
        // v1.0.34-1: the floor gates on the correction, not the word —
        // rare readings of a trusted correction stay: 田契 (240) of
        // tianqi and 果荚 (321) of guojia are both in the top 10.
        // A word-frequency floor would kill them together with the ghosts.
        assertTrue("田契" in top10("tianqj"), "tianqj: ${top10("tianqj")}")
        assertTrue("果荚" in top10("vuojia"), "vuojia: ${top10("vuojia")}")
    }

    @Test fun phraseAssemblyMidTypingNoPhrase() {
        // v1.0.32: a phrase must not appear while the input is still
        // being typed — "woaizhonggu" is 我爱 + an unfinished tail, not
        // 我爱中国 (the 中古 reading is below the floor and all-singles
        // is barred), and "woaichifa" is 我爱吃法 for one keystroke, not
        // 我爱吃饭. Neither fires a hint.
        for (input in listOf("woaizhonggu", "woaichifa")) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertTrue("我爱中国" !in c.candidates.take(12).map { it.text }, input)
            assertTrue("我爱吃饭" !in c.candidates.take(12).map { it.text }, input)
            assertNull(c.correctionHint, input)
        }
    }

    @Test fun phraseAssemblyExactWordBeatsAssembly() {
        // v1.0.32: when the dictionary already has a word for the full
        // key, that word wins and no phrase is assembled — the assembly
        // 很久每件 used to outrank the real word 很久没见 (freq 1445).
        // "kaihuile" is the same gate from the other side: 开会了 is a
        // ghost-level exact entry (freq 12) and still lands first.
        assertEquals("很久没见", top10("henjiumeijian").first())
        assertEquals("开会了", top10("kaihuile").first())
        // v1.0.35: "hebeishui" now reaches 喝杯水 #1 — the chunk re-rank
        // swaps 河北 for 喝杯 on the 杯水 boundary word (see
        // phraseAssemblyRerankHebeishui); the v1.0.32 documented miss
        // is fixed, so the old "not in top 10" pin is rewritten, not kept.
        assertEquals("喝杯水", top10("hebeishui").first())
    }

    @Test fun phraseAssemblyRerankHebeishui() {
        // v1.0.35: the chunk re-rank fixes the three reparable "cup of
        // water" phrases — 喝杯 / 两杯 / 三杯 are each their key's #2
        // word, and the 杯水 boundary word outranks the top-word split.
        // No correction runs for these inputs (hint stays null).
        for ((input, phrase) in listOf(
            "hebeishui" to "喝杯水", "liangbeishui" to "两杯水",
            "sanbeishui" to "三杯水"
        )) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertEquals(phrase, c.candidates.first().text, "$input: ${c.candidates.take(5).map { it.text }}")
            assertNull(c.correctionHint, input)
        }
    }

    @Test fun phraseAssemblyRerankGuards() {
        // v1.0.35: single-syllable chunks are never re-ranked — 喝完水
        // keeps 水 (not 税; the 完税 boundary word is below the 10k line
        // anyway) and 听电台 keeps 听 (not 停; the 停电 boundary word
        // cannot reach a single-syllable chunk). Pins the re-rank
        // against walking over two already-fixed #1s.
        for ((input, phrase) in listOf(
            "hewanshui" to "喝完水", "tingdiantai" to "听电台"
        )) {
            assertEquals(phrase, top10(input).first(), "$input: ${top10(input)}")
        }
    }

    @Test fun correctionStrongNihakToNihai() {
        // v1.0.6-4.3: standard has no valid same-row neighbour fix for
        // "nihak", so it stays silent; strong reaches "nihai" through
        // the above/below neighbour k->i and corrects to 你还.
        // v1.0.33-5, rewritten with justification: the diagonal k->o now
        // gives STANDARD a fix too ("nihao" -> 你好) — and 你好 is the
        // likelier intent for "nihak" (a greeting beats a greeting-plus-
        // 还), so the new standard behaviour is better, not a regression.
        // v1.0.49, rewritten again: the v1.0.33 justification was
        // overturned by measurement (v1.0.48) — 你还 363690 > 你好
        // 332885, so the single-winner tier takes nihai, and STANDARD
        // now also reads 你还 #1, 你好 #3, hint "nihak → nihai".
        // STRONG is unchanged: k->i still outranks k->o there (你还
        // 363690 > 你好 332885), and the multi-winner tier now also
        // surfaces 你好 behind it.
        val engine = PinyinEngine(pinyinDict)
        val std = ChineseComposer(engine)
        std.typeAll("nihak")
        assertEquals("你还", std.candidates.first().text)
        assertEquals("你好", std.candidates[2].text)
        assertEquals("nihak → nihai", std.correctionHint)
        val strong = ChineseComposer(engine)
        strong.options = PinyinOptions.DEFAULT.copy(correction = CorrectionStrength.STRONG)
        strong.typeAll("nihak")
        assertEquals("你还", strong.candidates.first().text)
        assertEquals("nihak → nihai", strong.correctionHint)
        assertTrue("你好" in strong.candidates.take(10).map { it.text })
    }

    @Test fun correctionDirectNeighborSomen() {
        // v1.0.49: s->w is a direct (above/below) neighbour, in STANDARD
        // since v1.0.48; the v1.0.49 order redesign (transposition/deletion
        // before substitution) keeps the fix inside the cap of 16.
        // 我们 #1, hint "somen → women" (v1.0.48 §3 planned, un-written).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("somen")
        assertEquals("我们", c.candidates.first().text)
        assertEquals("somen → women", c.correctionHint)
    }

    @Test fun correctionDirectNeighborReichang() {
        // v1.0.49: r->f is a direct neighbour (r sits above f); 非常 #1,
        // hint "reichang → feichang" (v1.0.48 §3 planned, un-written).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("reichang")
        assertEquals("非常", c.candidates.first().text)
        assertEquals("reichang → feichang", c.correctionHint)
    }

    @Test fun correctionDirectNeighborGianqi() {
        // v1.0.49: g->t is a direct neighbour (g sits below t); 天气 #1,
        // hint "gianqi → tianqi" (v1.0.48 §3 planned, un-written).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("gianqi")
        assertEquals("天气", c.candidates.first().text)
        assertEquals("gianqi → tianqi", c.correctionHint)
    }

    @Test fun correctionNihalToNihai() {
        // v1.0.49 (§3): 你还 wins over 你好 (363690 > 332885) — the
        // v1.0.48 card's 你好 #1 expectation was overturned by
        // measurement (v1.0.48: nihal is 你还 #1, 你好 #3).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihal")
        assertEquals("你还", c.candidates.first().text)
        assertEquals("你好", c.candidates[2].text)
        assertEquals("nihal → nihai", c.correctionHint)
    }

    @Test fun correctionNihakToNihai() {
        // v1.0.49 (§3): same winner rule as nihal — 你还 #1, 你好 #3,
        // hint "nihak → nihai" (v1.0.48 measured).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihak")
        assertEquals("你还", c.candidates.first().text)
        assertEquals("你好", c.candidates[2].text)
        assertEquals("nihak → nihai", c.correctionHint)
    }

    @Test fun correctionShijieeToShijier() {
        // v1.0.6-4.3, rewritten v1.0.7-1.2: the two tiers no longer agree.
        // STRONG generates the deletion "shijie" (best-ranked correction,
        // 世界 501464), which adds no new word — the new rule promotes its
        // best word 世界 to first place instead of falling through to
        // "shijier", so the hint becomes "shijiee → shijie" and the
        // misleading 实际 (which only the shijier correction added) leaves
        // the list.
        // v1.0.31: deletion moved into the standard tier, so STANDARD now
        // behaves exactly like STRONG here: the deletion is generated, the
        // pending promotion fires, hint "shijiee → shijie", 世界 first,
        // no 实际. (Before v1.0.31 STANDARD could not generate the
        // deletion at all, so it corrected to "shijier" with 实际 first.)
        // v1.0.7-1.3: the hint is asserted directly, with no candidates
        // read before it — the getter computes it on demand.
        // v1.0.8-1.2: the deferred-decision rule was re-evaluated and NOT
        // landed — Probe108c proved its strict reading ("hint only if the
        // hinted correction itself adds new words") fails this very test
        // (strong "shijie" adds 0 words, yet must hint), and its loose
        // reading (promotion counts as adoption) is exactly the pending
        // promotion below. Behaviour unchanged.
        val engine = PinyinEngine(pinyinDict)
        val std = ChineseComposer(engine)
        std.typeAll("shijiee")
        assertEquals("shijiee → shijie", std.correctionHint)
        assertEquals("世界", std.candidates.first().text)
        assertFalse(std.candidates.any { it.text == "实际" })
        val strong = ChineseComposer(engine)
        strong.options = PinyinOptions.DEFAULT.copy(correction = CorrectionStrength.STRONG)
        strong.typeAll("shijiee")
        assertEquals("shijiee → shijie", strong.correctionHint)
        assertEquals("世界", strong.candidates.first().text)
        assertFalse(strong.candidates.any { it.text == "实际" })
    }

    @Test fun correctionHintComputedOnDemand() {
        // v1.0.7-1.3: correctionHint is computed on demand — reading it
        // directly, without touching candidates first, returns the fresh
        // value. Before this version the same reads returned the stale null
        // left by the previous input (v1.0.6: two tests failed on that).
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihap")
        assertEquals("nihap → nihao", c.correctionHint)
        assertEquals("你好", c.candidates.first().text)
        val ok = ChineseComposer(PinyinEngine(pinyinDict))
        ok.typeAll("nihao")
        assertNull(ok.correctionHint)
        assertEquals("你好", ok.candidates.first().text)
        // a fresh read after backspacing to a correct input also refreshes
        val back = ChineseComposer(PinyinEngine(pinyinDict))
        back.typeAll("nihap")
        assertEquals("nihap → nihao", back.correctionHint)
        assertTrue(back.backspace())
        assertNull(back.correctionHint)
        // "niha" still offers 你好 (first is 你还, the higher-frequency
        // "ni hai" completion — the backspace check only pins the hint)
        assertTrue(back.candidates.any { it.text == "你好" })
    }

    @Test fun doubleSwapFreqGateKeepsShaFa() {
        // v1.0.8-1.1: the frequency gate must not throw out the rescue the
        // double-swap rule exists for — 沙发 (freq 235615 < 250000) stays
        // at rank 2 for "sah", and the low-frequency double-swap word
        // 杀疯 (6666) stays in the top 10 too. Only the >= 250000
        // intruders (Probe108: 理财 260015 … 是否 501736) are gated out.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sah")
        assertEquals(2, c.candidates.indexOfFirst { it.text == "沙发" } + 1, c.candidates.take(10).toString())
        assertTrue(c.candidates.take(10).any { it.text == "杀疯" }, c.candidates.take(10).toString())
        assertEquals("撒谎", c.candidates.first().text)
        assertNull(c.correctionHint)
    }

    @Test fun correctionHintReentrantReadSafe() {
        // v1.0.8-1.3: a user-word source that reads the composer back while
        // computeCandidates() is running must not recurse without bound.
        // The source reads the hint on EVERY call: without the guard each
        // re-entrant read triggers a fresh full computation, which calls
        // the source again — unbounded recursion ending in a stack
        // overflow. With the guard the re-entrant read gets an empty list,
        // the outer computation finishes normally, and the final hint is
        // still the correct "nihap → nihao". The call count pins that no
        // extra full computation happened (one pass calls exact a few
        // dozen times at most).
        val engine = PinyinEngine(pinyinDict)
        val c = ChineseComposer(engine)
        var exactCalls = 0
        c.userWords = object : UserWordSource {
            override fun exact(key: String, limit: Int): List<ConversionDictionary.Entry> {
                exactCalls++
                c.correctionHint
                return emptyList()
            }

            override fun prefix(prefix: String, limit: Int): List<ConversionDictionary.Entry> = emptyList()
        }
        c.typeAll("nihap")
        assertEquals("你好", c.candidates.first().text)
        assertEquals("nihap → nihao", c.correctionHint)
        assertTrue(exactCalls < 1000, "exactCalls=$exactCalls")
    }

    @Test fun correctionHintDoubleReadUsesCache() {
        // v1.0.8-1.3: reading the hint twice must not compute twice — the
        // first read fills the candidates cache, the second read reuses
        // the same list object. (invalidate() between reads is the only
        // thing that recomputes, and it is covered by
        // correctionHintComputedOnDemand.)
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nihap")
        val first = c.candidates
        assertEquals("nihap → nihao", c.correctionHint)
        assertEquals("nihap → nihao", c.correctionHint)
        assertSame(first, c.candidates)
    }

    // ---- v1.0.8-8 fuzzy pinyin: initials, nasals, single letters ----

    @Test fun dictionaryHasPrefix() {
        // v1.0.8-8.1: the existence probe the initials search prunes with.
        // "qiao ke" is not a word, but 巧克力 starts with it — pruning must
        // check prefix existence, not word existence.
        assertTrue(pinyinDict.hasPrefix("ni h"))
        assertTrue(pinyinDict.hasPrefix("qiao ke"))
        assertTrue(pinyinDict.hasPrefix("ni hao m"))
        assertTrue(pinyinDict.hasPrefix("ni"))
        assertFalse(pinyinDict.hasPrefix("zg"))
        assertFalse(pinyinDict.hasPrefix("xq"))
        assertFalse(pinyinDict.hasPrefix("zz"))
    }

    @Test fun initialsNhGivesNihaoTop5() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("nh")
        val top5 = c.candidates.take(5).map { it.text }
        assertTrue("你好" in top5, top5.toString())
        assertNull(c.correctionHint)
    }

    @Test fun initialsZgGivesZhongguoTop10() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zg")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("中国" in top10, top10.toString())
    }

    @Test fun initialsSmGivesShenmeAndShangmianTop10() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("sm")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("什么" in top10, top10.toString())
        assertTrue("上面" in top10, top10.toString())
    }

    @Test fun initialsBjWxTop() {
        val bj = ChineseComposer(PinyinEngine(pinyinDict))
        bj.typeAll("bj")
        assertEquals("北京", bj.candidates.first().text)
        val wx = ChineseComposer(PinyinEngine(pinyinDict))
        wx.typeAll("wx")
        assertEquals("微信", wx.candidates.first().text)
    }

    @Test fun initialsOtherCitiesTop10() {
        // dx 大学 is first (the 1.6x first-character boost lifts it); gz/xm/wh
        // sit at 5th/5th/8th — inside the top 10 either way.
        val dx = ChineseComposer(PinyinEngine(pinyinDict))
        dx.typeAll("dx")
        assertEquals("大学", dx.candidates.first().text)
        for ((input, word) in listOf("gz" to "广州", "xm" to "厦门", "wh" to "武汉")) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertTrue(word in c.candidates.take(10).map { it.text },
                "$input top10=${c.candidates.take(10).map { it.text }}")
        }
    }

    @Test fun initialsThreeLetters() {
        // "qkl" -> 巧克力 is the pruning proof: "qiao ke" is not a word,
        // so a word-existence prune would kill the branch before "li".
        // Each of these has only one (or two) initials words above the 100k
        // line, so the target word is first.
        val bjd = ChineseComposer(PinyinEngine(pinyinDict))
        bjd.typeAll("bjd")
        assertEquals("北京的", bjd.candidates.first().text)
        val zgr = ChineseComposer(PinyinEngine(pinyinDict))
        zgr.typeAll("zgr")
        assertEquals("中国人", zgr.candidates.first().text)
        val wsm = ChineseComposer(PinyinEngine(pinyinDict))
        wsm.typeAll("wsm")
        assertEquals("为什么", wsm.candidates.first().text)
        val qkl = ChineseComposer(PinyinEngine(pinyinDict))
        qkl.typeAll("qkl")
        assertEquals("巧克力", qkl.candidates.first().text)
    }

    @Test fun initialsGibberishStaysEmpty() {
        // below the 100k frequency line, so no initials word qualifies:
        // qqq tops out at 请求权 34170, zxw at 资讯网 59525, shg at 山海关 26600.
        // Rewritten v1.0.20 (never-empty fallback): no dictionary word
        // shows, but the strip is no longer blank — the raw letters
        // themselves come first, then the best single characters for the
        // first letter. Nothing longer than one character may appear
        // except the raw text itself.
        for (input in listOf("qqq", "zxw", "shg")) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertTrue(c.candidates.isNotEmpty(), input)
            assertEquals(input, c.candidates.first().text, input)
            assertTrue(c.candidates.all { it.text == input || it.text.length == 1 },
                "$input: ${c.candidates.map { it.text }}")
        }
    }

    @Test fun initialsGateLeavesValidInputAlone() {
        // "zh" is a real prefix (这/中/只…): the initials path must not fire,
        // so the top 10 stays single characters — no two-character initials
        // word like 再会 may sneak in.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("zh")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue(top10.all { it.length == 1 }, top10.toString())
        assertEquals("这", c.candidates.first().text)
    }

    @Test fun initialsOffWhenFuzzyOff() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("nh")
        assertTrue(c.candidates.isEmpty(), c.candidates.toString())
    }

    @Test fun nasalUnOngLunGivesLongTop10() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("lun")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("龙" in top10, top10.toString())
        assertTrue("论" in top10, top10.toString())
    }

    @Test fun nasalUnOngDongGivesDun() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("dong")
        assertTrue(c.candidates.any { it.text == "顿" }, c.candidates.take(15).toString())
    }

    @Test fun nasalUnOngYunGivesYongTop10() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("yun")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("用" in top10, top10.toString())
    }

    @Test fun nasalUnOngReverseLongGivesLun() {
        // the other direction: "long" fuzzy "lun" -> 论
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("long")
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("论" in top10, top10.toString())
        assertEquals("龙", c.candidates.first().text)
    }

    @Test fun nasalAnAngAlreadyCovered() {
        // ian/iang and uan/uang already ride on an/ang (their finals end in
        // an/ang); these pins stop a future change from breaking them.
        val guan = ChineseComposer(PinyinEngine(pinyinDict))
        guan.typeAll("guan")
        val guanTop10 = guan.candidates.take(10).map { it.text }
        assertTrue("光" in guanTop10, guanTop10.toString())
        assertTrue("广" in guanTop10, guanTop10.toString())
        val jian = ChineseComposer(PinyinEngine(pinyinDict))
        jian.typeAll("jian")
        val jianTop10 = jian.candidates.take(10).map { it.text }
        assertTrue("将" in jianTop10, jianTop10.toString())
        assertTrue("讲" in jian.candidates.map { it.text })
        val xian = ChineseComposer(PinyinEngine(pinyinDict))
        xian.typeAll("xian")
        assertTrue("想" in xian.candidates.take(10).map { it.text }, xian.candidates.take(10).toString())
    }

    @Test fun nasalUnOngOffWithAnAngOff() {
        // un/ong rides on the AN_ANG gate (the front/back-nasal family
        // gate), so switching that pair off must take 龙 with it: "lun" is
        // not a prefix of "long", so 龙 reaches "lun" only through the
        // fuzzy final rule. (No "guan" half here: 光/广 reach "guan"
        // through the plain prefix path too — "guan" is a literal prefix
        // of "guang" — so they stay even with AN_ANG off, by design.)
        val lun = ChineseComposer(PinyinEngine(pinyinDict))
        lun.options = PinyinOptions.DEFAULT.copy(fuzzyPairs = FuzzyPair.ALL_BITS and FuzzyPair.AN_ANG.bit.inv())
        lun.typeAll("lun")
        assertFalse(lun.candidates.any { it.text == "龙" }, lun.candidates.take(10).toString())
    }

    @Test fun nasalNinSanUnchanged() {
        // the user's acceptance pins: nin -> 您 first, san -> 桑 in the list.
        val nin = ChineseComposer(PinyinEngine(pinyinDict))
        nin.typeAll("nin")
        assertEquals("您", nin.candidates.first().text)
        val san = ChineseComposer(PinyinEngine(pinyinDict))
        san.typeAll("san")
        assertTrue("桑" in san.candidates.map { it.text }, san.candidates.take(15).toString())
    }

    @Test fun singleLetterNGivesNiNeTop10() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("n")
        val top10 = c.candidates.take(10).map { it.text }
        assertEquals(listOf("你", "那", "年", "能", "奶", "拿", "呢", "娘", "女", "哪"), top10)
    }

    @Test fun singleLetterWGivesWoWangTop10() {
        // 9 tier-B characters, then tier D's 违法 at 10th
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("w")
        val top10 = c.candidates.take(10).map { it.text }
        assertEquals(listOf("我", "问", "晚", "为", "五", "外", "完", "玩", "王", "违法"), top10)
    }

    @Test fun singleLetterSGivesShiSanTop10() {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("s")
        val top10 = c.candidates.take(10).map { it.text }
        assertEquals(listOf("是", "上", "时", "十", "生", "什", "事", "手", "三", "声"), top10)
    }

    @Test fun singleLetterAGivesATierAFirst() {
        // tier A (exact "a": 啊/阿…) stays first; tier B (安/爱) follows it.
        // 啊 is in both tiers and must not move out of tier A.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.typeAll("a")
        assertEquals("啊", c.candidates.first().text)
        val top10 = c.candidates.take(10).map { it.text }
        assertTrue("安" in top10, top10.toString())
        assertTrue("爱" in top10, top10.toString())
    }

    @Test fun singleLetterWordTierD() {
        // tier D: two-character words by first letter, after tier B.
        val n = ChineseComposer(PinyinEngine(pinyinDict))
        n.typeAll("n")
        val nTop15 = n.candidates.take(15).map { it.text }
        for (w in listOf("能力", "牛奶", "你啊", "内容")) assertTrue(w in nTop15, nTop15.toString())
        val w = ChineseComposer(PinyinEngine(pinyinDict))
        w.typeAll("w")
        val wTop15 = w.candidates.take(15).map { it.text }
        for (word in listOf("违法", "微信", "猥琐", "网络")) assertTrue(word in wTop15, wTop15.toString())
        val s = ChineseComposer(PinyinEngine(pinyinDict))
        s.typeAll("s")
        val sTop15 = s.candidates.take(15).map { it.text }
        for (word in listOf("守法", "收购", "实现", "市场")) assertTrue(word in sTop15, sTop15.toString())
    }

    @Test fun singleLetterTierBOffWhenFuzzyOff() {
        // with fuzzy off a lone letter behaves exactly as before: 那 first,
        // and 呢 (37th in the old order) is nowhere near the top 10.
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        c.options = PinyinOptions.DEFAULT.copy(fuzzyEnabled = false)
        c.typeAll("n")
        assertEquals("那", c.candidates.first().text)
        assertFalse(c.candidates.take(10).any { it.text == "呢" }, c.candidates.take(10).toString())
    }

    @Test fun singleLetterOtherLettersTop() {
        for ((input, first) in listOf("d" to "的", "y" to "一", "t" to "他", "z" to "在", "k" to "看")) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))

            c.typeAll(input)
            assertEquals(first, c.candidates.first().text, "$input: ${c.candidates.take(5).map { it.text }}")
        }
    }

    // v1.0.20 engine rewrite: the category probe (CatProbe) as unit tests.
    // Mixed segmentation (initials at any position), per-syllable and
    // whole-input correction, the nasal set, never-empty, fan/zhun, and
    // ranking stability — one test per category, each pinning the whole
    // class, not a single example.
    private fun top10(input: String, strength: CorrectionStrength? = null): List<String> {
        val c = ChineseComposer(PinyinEngine(pinyinDict))
        if (strength != null) c.options = PinyinOptions.DEFAULT.copy(correction = strength)
        c.typeAll(input)
        return c.candidates.take(10).map { it.text }
    }

    @Test fun mixedSegmentationAllCombinations() {
        // 20 common two-character words x FF / FI / IF / II: an initial
        // may sit at any position, not only "all initials" or "last
        // initial" (the v1.0.8 DFS gap: "nhao" -> 你好 was impossible).
        // 时候 IF ("shou") is the documented exception: "shou" itself
        // spells the valid single syllable 手/受/收, so the
        // single-syllable reading wins and the mixed path never runs.
        val words = listOf(
            "你好" to "nihao", "中国" to "zhongguo", "什么" to "shenme",
            "谢谢" to "xiexie", "我们" to "women", "今天" to "jintian",
            "明天" to "mingtian", "现在" to "xianzai", "可以" to "keyi",
            "没有" to "meiyou", "时候" to "shihou", "这样" to "zheyang",
            "那个" to "nage", "这个" to "zhege", "知道" to "zhidao",
            "喜欢" to "xihuan", "朋友" to "pengyou", "时间" to "shijian",
            "工作" to "gongzuo", "学习" to "xuexi"
        )
        val engine = PinyinEngine(pinyinDict)
        for ((word, py) in words) {
            val syl = engine.segment(py).map { it.key }
            assertEquals(2, syl.size, "$word $py")
            val (a, b) = syl
            val combos = mutableListOf("FF" to py, "FI" to (a + b[0]))
            if (word != "时候") combos.add("II" to "${a[0]}${b[0]}")
            if (word != "时候") combos.add("IF" to (a[0] + b))
            for ((label, input) in combos) {
                val top = top10(input)
                assertTrue(word in top, "$word $label ($input): $top")
            }
        }
    }

    @Test fun mixedSegmentationThreeCharWords() {
        // three/four-character words by initials only — real dictionary
        // words (freq >= 100k). "nhx" / "nxh" / "zhgg" are not words at
        // all (verified by frequency probe), so they are not tested.
        // "wan" -> 我爱你 is the documented exception: "wan" itself is
        // a valid syllable (完/万/王), so the single-syllable reading wins.
        for ((input, word) in listOf(
            "zgr" to "中国人", "zmb" to "怎么办", "mgx" to "没关系",
            "dbq" to "对不起", "bzd" to "不知道",
            "xxn" to "谢谢你", "wsm" to "为什么", "bjd" to "北京的",
            "qkl" to "巧克力", "wbzd" to "我不知道"
        )) {
            val top = top10(input)
            assertTrue(word in top, "$input -> $word: $top")
        }
    }

    @Test fun typoCorrectionStandardNeighbourAndMissingLetter() {
        // STANDARD: neighbour substitution and missing-letter (insertion)
        // typos surface the intended word in the top 10. "zhonggoo"
        // ('o' for 'u') is a non-neighbour substitution, out of scope;
        // the neighbour form "zhonggup" ('o'->'p') is tested instead.
        // "zhonguo" needs the alias spelling: the segmenter reads it as
        // [zhong, wo], and "wo" can never become "guo" in one edit —
        // the typed "uo" can (insert 'g').
        for ((input, word) in listOf(
            "nihap" to "你好", "womem" to "我们", "zhonguo" to "中国",
            "zhonggup" to "中国", "xianzao" to "现在", "keyu" to "可以",
            "shihuo" to "时候", "niha" to "你好"
        )) {
            val top = top10(input)
            assertTrue(word in top, "$input -> $word: $top")
        }
    }

    @Test fun typoCorrectionStandardTransposition() {
        // v1.0.31: transposition typos correct at the STANDARD tier now
        // (correctRaw transposition moved out of strong-only; the old
        // test pinned the strong-only behaviour and only asserted the
        // strip never empties at standard). Each intended word is in the
        // top 10 at the default tier, with the right hint on the four
        // Probe131 cases; strong still corrects them too (superset tier).
        for ((input, word) in listOf(
            "shenem" to "什么", "xiexei" to "谢谢", "jintina" to "今天",
            "mingtina" to "明天", "zheynag" to "这样", "meiyuo" to "没有",
            "niaho" to "你好"
        )) {
            val top = top10(input)
            assertTrue(word in top, "$input -> $word: $top")
            val topStrong = top10(input, CorrectionStrength.STRONG)
            assertTrue(word in topStrong, "$input -> $word (STRONG): $topStrong")
        }
        for ((input, word, hint) in listOf(
            Triple("niaho", "你好", "niaho → nihao"),
            Triple("jintina", "今天", "jintina → jintian"),
            Triple("xihuna", "喜欢", "xihuna → xihuan"),
            Triple("tainqi", "天气", "tainqi → tianqi")
        )) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertEquals(word, c.candidates.first().text, "$input: ${c.candidates.take(5).map { it.text }}")
            assertEquals(hint, c.correctionHint, input)
        }
    }

    @Test fun typoCorrectionStandardDeletion() {
        // v1.0.31: deletion typos (one extra letter typed) correct at the
        // STANDARD tier now (was strong-only): the intended word surfaces
        // in the top 10. There is no correction hint for these four, by
        // design: the word is already in the main list (via a shorter
        // count — "ni hao" for "nihaoo"), and no later correction adds
        // words, so the pending promotion never fires. "shijiee" is the
        // contrasting case (correctionShijieeToShijier): there a later
        // correction does add words, so the hint appears.
        for ((input, word) in listOf(
            "nihaoo" to "你好", "zhongguoo" to "中国",
            "xihuann" to "喜欢", "mingtiann" to "明天"
        )) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertTrue(word in c.candidates.take(10).map { it.text }, "$input: ${c.candidates.take(10).map { it.text }}")
            assertNull(c.correctionHint, input)
        }
        // the two that surface first stay first.
        val nihaoo = ChineseComposer(PinyinEngine(pinyinDict))
        nihaoo.typeAll("nihaoo")
        assertEquals("你好", nihaoo.candidates.first().text)
        val zhongguoo = ChineseComposer(PinyinEngine(pinyinDict))
        zhongguoo.typeAll("zhongguoo")
        assertEquals("中国", zhongguoo.candidates.first().text)
    }

    @Test fun nasalFullSetBothDirections() {
        // front/back nasal pairs, both directions, including bare
        // vowels (in/ing/un/ong are stored as yin/ying/wen/weng).
        for ((input, word) in listOf(
            "lun" to "龙", "long" to "论", "dong" to "顿", "dun" to "东",
            "yun" to "用", "yong" to "云", "an" to "昂", "ang" to "安",
            "en" to "嗯", "eng" to "嗯", "in" to "因", "ing" to "应",
            "un" to "问", "ong" to "翁", "guan" to "光", "guang" to "管",
            "jian" to "将", "jiang" to "见", "fan" to "方", "fang" to "反"
        )) {
            val top = top10(input)
            assertTrue(word in top, "$input -> $word: $top")
        }
    }

    @Test fun candidateStripNeverEmpty() {
        // a mistype only lowers the rank, it never clears the strip:
        // gibberish and typos still show the raw letters and the best
        // single characters for the first letter.
        for (input in listOf("zxqw", "qqq", "nihap", "zxw", "shg")) {
            val c = ChineseComposer(PinyinEngine(pinyinDict))
            c.typeAll(input)
            assertTrue(c.candidates.isNotEmpty(), "$input must not be empty")
        }
        // v1.0.31: also at every keystroke prefix, not just the full input
        // (a mid-typing empty strip is the same bug one keystroke earlier).
        for (input in listOf("woaizhongguo", "zhongguorenmin", "nihaoshijie", "qqqqqqqqqq")) {
            for (len in 1..input.length) {
                val c = ChineseComposer(PinyinEngine(pinyinDict))
                c.typeAll(input.substring(0, len))
                assertTrue(c.candidates.isNotEmpty(), "$input prefix $len must not be empty")
            }
        }
    }

    @Test fun fanFangAndZhunZhongRanking() {
        // fan -> 方 in the top 10 (completion rescue, v1.0.20-5);
        // zhun -> 中 out of the top 3 (final-only cap), 准 first,
        // 尊 still in the top 10.
        val fan = top10("fan")
        assertTrue("方" in fan, "fan: $fan")
        val zhun = top10("zhun")
        assertEquals("准", zhun.first(), "zhun: $zhun")
        assertTrue("中" !in zhun.take(3), "zhun: $zhun")
        assertTrue("尊" in zhun, "zhun: $zhun")
    }

    @Test fun rankingStabilityWhileTypingNihao() {
        // as the user types nih -> niha -> nihao, 你好 must never drop
        // out of the top 10 and its rank must not get worse. (The old
        // "top 3 never reshuffles" wording was impossible: each keystroke
        // changes the candidate type, from single characters to syllable
        // words to two-character words.)
        var prevRank: Int? = null
        for (input in listOf("nih", "niha", "nihao")) {
            val top = top10(input)
            val rank = top.indexOf("你好")
            assertTrue(rank >= 0, "$input: 你好 absent from $top")
            if (prevRank != null) assertTrue(rank <= prevRank, "$input: rank worsened $prevRank -> $rank")
            prevRank = rank
        }
    }
}
