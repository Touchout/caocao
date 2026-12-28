package ccz.text

import ccz.battle.Cast
import ccz.data.GameData
import ccz.data.NewGame
import ccz.io.GameFiles
import ccz.script.Eex
import ccz.script.EngineMemory

/** 遊戲資料裡所有可能顯示的字串（簡轉繁稽核用：`:desktop:textScan`、`ZhCorpusTest`）。 */
object TextCorpus {
    /** [kind] 類別、[source] 出處、[raw] GBK 解碼後的原字串。 */
    data class Entry(val kind: String, val source: String, val raw: String)

    fun collect(files: GameFiles): List<Entry> {
        val out = ArrayList<Entry>()
        fun add(kind: String, source: String, s: String) {
            if (s.any(::isHan)) out += Entry(kind, source, s)
        }
        // 劇本：對話、選項、旁白、場所名、事件名、指南、大地圖文字等全部字串參數
        for (path in files.list("RS").filter { Regex("rs/[rs]_\\d+\\.eex").matches(it) }.sorted()) {
            for (ins in Eex.parse(files.bytes(path)).walk()) {
                for (p in ins.params) p.text?.let { add("劇本", "$path@%06x op %02x".format(ins.pos, ins.op), it) }
            }
        }
        val data = GameData(files)
        data.characters.forEach { add("人名", "Data.e5 武將 ${it.id}", it.name) }
        data.items.forEach { add("道具名", "道具 ${it.id}", it.name) }
        data.classNames.forEachIndexed { i, s -> add("兵種名", "exe 兵種 $i", s) }
        data.effectNames.forEachIndexed { i, s -> add("特效名", "exe 特效 $i", s) }
        data.terrainNames.forEachIndexed { i, s -> add("地形名", "地形 $i", s) }
        data.stageNames.forEachIndexed { i, s -> add("關卡名", "Imsg.e5 關卡 $i", s) }
        val mem = EngineMemory(files.bytes("Ekd5.exe"))
        NewGame.init(mem, files)
        for (i in 0 until 0x90) {
            add("策略名", "策略 $i", GameFiles.cString(mem.bytes(NewGame.STRATEGIES + 0x61L * i, 11), 0, 11))
        }
        // Imsg.e5（道具／策略／撤退台詞等說明）與 exe 裡的字串（介面字串、MOD 字串表）
        for ((at, s) in cStrings(files.bytes("Imsg.e5"))) add("說明", "Imsg.e5@%x".format(at), s)
        // exe 裡混著機器碼，隨機位元組也能解成 GBK；只收整串都是常用字（GB2312 一級，或上面各類出現過的字）的
        val seen = out.flatMapTo(HashSet()) { e -> e.raw.toList() }
        val gb = java.nio.charset.Charset.forName("GB2312")
        fun common(c: Char): Boolean {
            if (c < '\u0080' || c in seen) return true
            val b = c.toString().toByteArray(gb)
            return b.size == 2 && (b[0].toInt() and 0xff) in 0xB0..0xD7
        }
        for ((at, s) in cStrings(files.bytes("Ekd5.exe"))) {
            if (s.count(::isHan) >= 2 && s.all(::common)) add("exe", "Ekd5.exe@%x".format(at), s)
        }
        return out
    }

    fun isHan(c: Char) = c in '\u3400'..'\u9fff' || c in '\uf900'..'\ufaff'

    /** \0 結尾、整串是合法 GBK 文字、含中文的片段（exe 裡的機器碼會被濾掉）。 */
    private fun cStrings(b: ByteArray): Sequence<Pair<Int, String>> = sequence {
        fun u(i: Int) = b[i].toInt() and 0xff
        var start = 0
        while (start < b.size) {
            var end = start
            var pairs = 0
            while (end < b.size) {
                val c = u(end)
                if (c in 0x20..0x7e || c == 0x0a || c == 0x0d) end++
                else if (c in 0x81..0xfe && end + 1 < b.size && u(end + 1) in 0x40..0xfe && u(end + 1) != 0x7f) {
                    // 只認 GB2312 漢字／符號區與 GBK 擴充漢字的首位元組
                    end += 2
                    pairs++
                } else break
            }
            if (pairs >= 2 && end < b.size && b[end] == 0.toByte()) {
                val s = String(b, start, end - start, GameFiles.GBK)
                if ('\uFFFD' !in s && s.none { it in '\uE000'..'\uF8FF' }) yield(start to s)
            }
            start = end + 1
        }
    }
}

/** 轉換結果裡是否還有簡體字。 */
object SimplifiedCheck {
    /**
     * OpenCC STCharacters 裡「自己不在繁體寫法中」的字（純簡體字，例如 张、发）；台灣標準字形（TWVariants 的
     * 轉換結果，例如 秘、群、床）除外。一簡多繁而本身也是繁體字的（后、里、干…）要靠詞表與測試把關。
     */
    val simplifiedOnly: Set<Char> by lazy {
        fun lines(name: String) = SimplifiedCheck::class.java.getResourceAsStream("/ccz/opencc/$name")!!
            .bufferedReader().readLines().mapNotNull { l -> l.split('\t', limit = 2).takeIf { it.size == 2 } }
        val taiwan = lines("TWVariants.txt").mapNotNull { it[1].split(' ')[0].singleOrNull() }.toSet()
        lines("STCharacters.txt").mapNotNull { (k, v) -> k.singleOrNull()?.takeIf { k !in v.split(' ') } }.toSet() - taiwan
    }

    /** 不在 Big5 但確實是繁體中文（或日文人名、擬聲）會用的字。 */
    private val allowed = "儁冴哐嚯坂鐧酶刕".toSet()

    /** 台灣 Big5（CP950）沒有的漢字：跟字表無關的第二道檢查。 */
    fun outsideBig5(c: Char) = TextCorpus.isHan(c) && !Charset.big5.newEncoder().canEncode(c)

    private object Charset {
        val big5: java.nio.charset.Charset = java.nio.charset.Charset.forName("x-windows-950")
    }

    /** 「并州」是台灣通用的地名寫法，不算簡體。 */
    fun residue(converted: String): List<Char> = converted.replace("并州", "").filter { it in simplifiedOnly || (outsideBig5(it) && it !in allowed) }.toList()
}
