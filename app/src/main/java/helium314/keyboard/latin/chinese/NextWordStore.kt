// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.chinese

import android.content.Context
import java.io.File
import java.util.concurrent.Executors

/**
 * Next-word prediction: after a word is committed, suggest likely following words.
 * Built-in common continuations come first, then pairs learned from the user's own
 * typing (on-device only, never uploaded). A learned pair only surfaces after it
 * has been seen [LEARNED_MIN_COUNT] times.
 */
class NextWordStore(private val dir: File) {
    private val learned = HashMap<String, MutableMap<String, Int>>() // prev -> (next -> count)
    private val saver = Executors.newSingleThreadExecutor { r ->
        Thread(r, "next-word-save").apply { isDaemon = true }
    }

    init {
        load()
    }

    /** Likely words after [word]: strong learned habits first, then built-in continuations, then weaker learned pairs. */
    @Synchronized fun suggest(word: String, limit: Int = 8): List<String> {
        val out = ArrayList<String>()
        // Learned pairs, most used first; equal counts break alphabetically so
        // the order is stable run to run (HashMap order is not).
        val learnedRanked = learned[word]?.entries
            ?.filter { it.value >= LEARNED_MIN_COUNT }
            ?.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .orEmpty()
        // A habit seen at least LEARNED_STRONG_COUNT times beats the generic
        // built-in list; a pair seen only twice still ranks behind it (v1.0.2-4.4).
        for (e in learnedRanked) {
            if (e.value < LEARNED_STRONG_COUNT) break
            if (out.size < limit && e.key !in out) out.add(e.key)
        }
        BUILTIN[word]?.let { for (w in it) if (out.size < limit && w !in out) out.add(w) }
        for (e in learnedRanked) {
            if (e.value >= LEARNED_STRONG_COUNT) continue
            if (out.size < limit && e.key !in out) out.add(e.key)
        }
        return out
    }

    /** Records that [word] directly followed [prev] in the user's typing. */
    @Synchronized fun noteCommit(prev: String?, word: String) {
        if (prev.isNullOrEmpty() || prev == word) return
        if (!prev.any { it.isCjk() } || !word.any { it.isCjk() }) return
        val counts = learned.getOrPut(prev) { HashMap() }
        counts[word] = (counts[word] ?: 0) + 1
        if (learned.size > MAX_PREV) {
            // drop the least used previous word to bound memory
            val least = learned.minByOrNull { (_, next) -> next.values.sum() }?.key
            if (least != null) learned.remove(least)
        }
        saveAsync()
    }

    @Synchronized fun learnedCount(): Int = learned.values.sumOf { it.size }

    /** Clears the learned pairs (settings "clear learned data", v1.0.43). Built-ins are code, not data, so they survive. */
    @Synchronized fun clearLearned() {
        learned.clear()
        saveAsync()
    }

    private fun Char.isCjk() = this in '\u4E00'..'\u9FFF' || this in '\u3400'..'\u4DBF'

    private fun saveAsync() {
        saver.execute { synchronized(this) { save() } }
    }

    private fun file() = File(dir, FILE_NAME)

    private fun save() {
        try {
            dir.mkdirs()
            val tmp = File(dir, "$FILE_NAME.tmp")
            tmp.bufferedWriter().use { w ->
                for ((prev, next) in learned)
                    for ((word, count) in next)
                        w.write("$prev\t$word\t$count\n")
            }
            tmp.renameTo(file())
        } catch (_: Exception) {
            // never crash typing over a learned-pairs save
        }
    }

    private fun load() {
        try {
            dir.mkdirs()
            file().takeIf { it.isFile }?.readLines()?.forEach { line ->
                val parts = line.split('\t')
                if (parts.size != 3) return@forEach
                val count = parts[2].toIntOrNull() ?: return@forEach
                learned.getOrPut(parts[0]) { HashMap() }[parts[1]] = count
            }
        } catch (_: Exception) {
            // corrupt file: start empty, never crash typing
        }
    }

    companion object {
        const val LEARNED_MIN_COUNT = 2
        /** A learned pair seen this many times outranks the built-in continuations. */
        const val LEARNED_STRONG_COUNT = 3
        private const val MAX_PREV = 300
        private const val FILE_NAME = "next_words.txt"

        @Volatile private var instance: NextWordStore? = null

        /** Shared instance backed by the app's private files dir. */
        fun get(context: Context): NextWordStore =
            instance ?: synchronized(this) {
                instance ?: NextWordStore(File(context.applicationContext.noBackupFilesDir, "chinese"))
                    .also { instance = it }
            }

        /** Common continuations for everyday words. */
        val BUILTIN: Map<String, List<String>> = mapOf(
            "你好" to listOf("吗", "啊", "呀", "世界", "请问"),
            "谢谢" to listOf("你", "不客气", "大家"),
            "谢谢你" to listOf("不客气"),
            "不客气" to listOf("没事", "应该的"),
            "没事" to listOf("的", "儿"),
            "对不起" to listOf("没关系", "啊"),
            "没关系" to listOf("的"),
            "再见" to listOf("明天", "拜拜"),
            "早上好" to listOf("今天", "啊"),
            "晚上好" to listOf("啊"),
            "晚安" to listOf("好梦"),
            "生日快乐" to listOf("谢谢"),
            "新年快乐" to listOf("谢谢"),
            "今天" to listOf("天气", "是", "我们", "晚上", "的"),
            "明天" to listOf("见", "我们", "会", "是", "早上"),
            "昨天" to listOf("晚上", "去"),
            "现在" to listOf("是", "就", "已经"),
            "早上" to listOf("好", "起来"),
            "晚上" to listOf("好", "见"),
            "中午" to listOf("吃", "好"),
            "下午" to listOf("好", "去"),
            "周末" to listOf("去", "玩"),
            "今年" to listOf("是", "的"),
            "明年" to listOf("去", "会"),
            "刚才" to listOf("去"),
            "马上" to listOf("来", "到"),
            "已经" to listOf("很晚了", "吃过了"),
            "正在" to listOf("吃饭", "工作"),
            "一直" to listOf("在", "想"),
            "总是" to listOf("这样"),
            "经常" to listOf("去", "吃"),
            "有时候" to listOf("会"),
            "我们" to listOf("是", "在", "一起", "的"),
            "你们" to listOf("好", "是"),
            "大家" to listOf("好", "都"),
            "我" to listOf("是", "在", "想", "要", "觉得"),
            "你" to listOf("是", "在", "好", "知道"),
            "他" to listOf("是", "在", "说"),
            "她" to listOf("是", "在"),
            "这" to listOf("是", "个", "样"),
            "那" to listOf("是", "个", "样"),
            "是" to listOf("吗", "啊", "的"),
            "在" to listOf("哪里", "干什么"),
            "有" to listOf("什么", "没有"),
            "没有" to listOf("啊", "关系"),
            "要" to listOf("去", "吗", "不要"),
            "不要" to listOf("啊", "这样"),
            "应该" to listOf("吧"),
            "觉得" to listOf("很", "这个"),
            "知道" to listOf("吗", "了"),
            "不知道" to listOf("啊", "呢"),
            "喜欢" to listOf("你", "吃", "这个"),
            "想" to listOf("去", "吃", "要"),
            "去" to listOf("哪里", "学校", "吃饭"),
            "来" to listOf("吧", "了", "这里"),
            "吃" to listOf("饭", "什么", "了吗"),
            "喝" to listOf("水", "茶"),
            "看" to listOf("电影", "书", "一下"),
            "听" to listOf("音乐", "说"),
            "说" to listOf("什么", "话", "的"),
            "做" to listOf("什么", "饭"),
            "买" to listOf("了", "什么"),
            "给" to listOf("我", "你"),
            "和" to listOf("你", "我"),
            "对" to listOf("啊", "不起"),
            "好" to listOf("的", "啊", "吃"),
            "很" to listOf("好", "多", "大"),
            "非常" to listOf("好", "喜欢"),
            "太" to listOf("好了", "贵了"),
            "最" to listOf("好", "喜欢"),
            "也" to listOf("是", "想"),
            "都" to listOf("是", "很好"),
            "就" to listOf("是", "这样"),
            "才" to listOf("来", "知道"),
            "还" to listOf("有", "没"),
            "再" to listOf("见", "来"),
            "会" to listOf("的", "吗"),
            "能" to listOf("吗"),
            "可能" to listOf("吧", "是"),
            "一定" to listOf("要", "会"),
            "需要" to listOf("什么"),
            "想要" to listOf("什么", "去"),
            "希望" to listOf("你", "能"),
            "请" to listOf("进", "坐", "问"),
            "请问" to listOf("一下", "你"),
            "等" to listOf("一下", "我"),
            "一下" to listOf("吧", "好吗"),
            "好吗" to listOf("好", "不好"),
            "这里" to listOf("是", "有"),
            "那里" to listOf("是", "有"),
            "哪里" to listOf("啊", "呢"),
            "什么时候" to listOf("去", "开始"),
            "多少钱" to listOf("啊"),
            "怎么样" to listOf("啊", "还不错"),
            "不错" to listOf("啊", "吧"),
            "很好" to listOf("啊", "谢谢"),
            "中国" to listOf("人", "的", "是"),
            "世界" to listOf("上", "的", "第一"),
            "时间" to listOf("到了", "是"),
            "问题" to listOf("是", "吗"),
            "工作" to listOf("很忙", "怎么样"),
            "学习" to listOf("中文", "怎么样"),
            "吃饭" to listOf("了吗", "吧", "去"),
            "睡觉" to listOf("吧", "了"),
            "回家" to listOf("吧", "了"),
            "学校" to listOf("里", "的"),
            "老师" to listOf("好", "说"),
            "朋友" to listOf("们", "说"),
            "手机" to listOf("没电了", "坏了"),
            "电影" to listOf("好看", "吗"),
            "音乐" to listOf("很好听"),
            "天气" to listOf("很好", "怎么样", "不错"),
            "下雨" to listOf("了"),
            "身体" to listOf("好吗", "怎么样"),
            "健康" to listOf("重要"),
            "快乐" to listOf("啊"),
            "开心" to listOf("啊", "吗"),
            "累" to listOf("了", "啊"),
            "饿" to listOf("了", "吗"),
            "渴" to listOf("了", "吗"),
            "冷" to listOf("啊", "吗"),
            "热" to listOf("啊", "吗"),
            "困" to listOf("了", "啊"),
            "起床" to listOf("了", "吧"),
            "洗澡" to listOf("吧", "了"),
            "刷牙" to listOf("吧", "了"),
            "吃过了" to listOf("吗"),
            "喝水" to listOf("吧", "吗"),
            "咖啡" to listOf("好喝", "吗"),
            "水果" to listOf("好吃", "吗"),
            "好吃" to listOf("啊", "吗"),
            "好喝" to listOf("啊"),
            "漂亮" to listOf("啊", "的"),
            "好看" to listOf("啊", "吗"),
            "大" to listOf("啊", "的"),
            "小" to listOf("啊", "的"),
            "高" to listOf("啊", "的"),
            "快" to listOf("啊", "点"),
            "慢" to listOf("啊", "点"),
            "新" to listOf("的", "衣服"),
            "贵" to listOf("啊", "吗"),
            "便宜" to listOf("啊", "吗"),
            "多" to listOf("啊"),
            "远" to listOf("啊", "吗"),
            "近" to listOf("啊"),
            "早" to listOf("啊", "吗"),
            "晚" to listOf("啊", "安"),
            "春天" to listOf("来了", "到了"),
            "夏天" to listOf("很热", "到了"),
            "秋天" to listOf("到了"),
            "冬天" to listOf("很冷", "到了"),
            "开始" to listOf("吧", "了"),
            "结束" to listOf("了"),
            "打开" to listOf("门", "灯"),
            "到了" to listOf("吗", "啊"),
            "来了" to listOf("啊", "吗"),
            "走了" to listOf("啊", "吧"),
            "回来" to listOf("了", "吧"),
            "出去" to listOf("玩", "一下"),
            "进来" to listOf("吧", "坐"),
            "起来" to listOf("吧", "了"),
            "一起" to listOf("去", "吃", "玩"),
            "玩" to listOf("游戏", "吧"),
            "游戏" to listOf("很好玩"),
            "不是" to listOf("吗", "啊"),
            "对啊" to listOf("就是"),
            "就是" to listOf("啊", "这样"),
            "可是" to listOf("我", "还是"),
            "不过" to listOf("我"),
            "虽然" to listOf("但是", "我"),
            "其实" to listOf("我", "是"),
            "当然" to listOf("可以", "是"),
            "肯定" to listOf("是", "会"),
            "也许" to listOf("吧", "会"),
            "大概" to listOf("是", "吧"),
            "别" to listOf("这样", "去"),
            "记住" to listOf("要", "啊"),
            "忘记" to listOf("了", "带"),
            "记得" to listOf("吗", "带"),
            "上班" to listOf("去", "了"),
            "下班" to listOf("了", "回家"),
            "开会" to listOf("去", "了"),
            "加班" to listOf("到", "很晚"),
            "放假" to listOf("了", "去"),
            "休息" to listOf("一下", "吧"),
        )
    }
}
