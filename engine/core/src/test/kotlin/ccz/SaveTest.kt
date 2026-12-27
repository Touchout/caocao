package ccz

import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.save.SaveFile
import ccz.script.EngineMemory
import ccz.script.ScriptEvent
import ccz.story.StoryEvent
import ccz.story.StorySession
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 存檔。需要遊戲檔：./gradlew :core:test -Pgame=<遊戲目錄>
 * 原版標準答案：python3 tools/re/gen_save_vectors.py <遊戲目錄>（原版 0x40531A 存、0x41888D 讀）。
 */
class SaveTest {
    private val dir: File? = System.getProperty("ccz.game")?.let { File(it) }
    private val files = dir?.let { GameFiles(it) }
    private val vectors = File("../../out/save_vectors")

    private fun regions(name: String): List<Pair<Long, ByteArray>> {
        val b = ByteBuffer.wrap(File(vectors, name).readBytes()).order(ByteOrder.LITTLE_ENDIAN)
        val out = ArrayList<Pair<Long, ByteArray>>()
        while (b.hasRemaining()) {
            val a = b.int.toLong() and 0xffffffffL
            val d = ByteArray(b.int)
            b.get(d)
            out += a to d
        }
        return out
    }

    /** 把模擬器的記憶體倒進引擎記憶體；回傳佔位表。 */
    private fun load(mem: EngineMemory, r: List<Pair<Long, ByteArray>>): ByteArray {
        for ((a, d) in r) if (a != 0L) d.forEachIndexed { i, v -> mem.setU8(a + i, v.toInt() and 0xff) }
        mem.setU32(0x4CEA00L, EngineMemory.HEAP + 0x100000)
        return r.first { it.first == 0L }.second
    }

    private fun ranges(diff: List<Long>): String {
        val runs = ArrayList<LongArray>()
        for (d in diff) if (runs.isNotEmpty() && d - runs.last()[1] <= 4) runs.last()[1] = d else runs += longArrayOf(d, d)
        return runs.take(20).joinToString { "%x+%d".format(it[0], it[1] - it[0] + 1) }
    }

    private fun ready() = files != null && vectors.resolve("pre_mem.bin").exists()

    @Test
    fun writeMatchesOriginal() {
        if (!ready()) { println("沒有遊戲檔或 out/save_vectors，略過"); return }
        for (name in listOf("city", "battle")) {
            val mem = EngineMemory(files!!.bytes("Ekd5.exe"))
            val occ = load(mem, regions("${name}_mem.bin"))
            val want = File(vectors, "$name.sav").readBytes()
            val got = SaveFile.write(mem, occ)
            assertEquals(want.size, got.size, name)
            val diff = want.indices.filter { want[it] != got[it] }.map { it.toLong() }
            assertTrue(diff.isEmpty(), "$name 有 ${diff.size} bytes 不同：${ranges(diff)}")
        }
    }

    @Test
    fun readMatchesOriginal() {
        if (!ready()) return
        val settings = File(dir, "SV/SV.E5S").readBytes()
        for (name in listOf("city", "battle")) {
            val mem = EngineMemory(files!!.bytes("Ekd5.exe"))
            load(mem, regions("pre_mem.bin"))
            val got = SaveFile.read(File(vectors, "$name.sav").readBytes(), mem, settings)
            val want = regions("${name}_loaded.bin")
            val diff = ArrayList<Long>()
            for ((a, d) in want) if (a != 0L) d.indices.filter { mem.u8(a + it) != d[it].toInt() and 0xff }.forEach { diff += a + it }
            assertTrue(diff.isEmpty(), "$name 有 ${diff.size} bytes 不同：${ranges(diff)}")
            if (got.battle) assertContentEquals(want.first { it.first == 0L }.second, got.occupancy)
            assertEquals(name == "battle", got.battle)
        }
    }

    /** 引擎自己跑到 S_000 載入時存檔，跟原版同一時刻的存檔比（引擎還沒維護的欄位會不同，只統計）。 */
    @Test
    fun engineStateAgainstOriginal() {
        if (!ready()) return
        val f = files!!
        val story = StorySession(f, GameData(f), ClassTables(f))
        val answers = ArrayDeque(listOf(2, 1, 2, 2, 1, 1, 1, 1, 1, 1, 1))
        var n = 0
        while (true) {
            check(++n < 1_000_000)
            val e = story.next() ?: error("next() 回傳 null")
            if (e is StoryEvent.Script && e.counter == 1) break
            val s = (e as? StoryEvent.Show)?.event
            if (s is ScriptEvent.Choice) {
                val no = s.options.indexOfFirst { "不用" in it }
                story.answer(answers.removeFirstOrNull() ?: if (no >= 0) no + 1 else 1)
            } else if (s is ScriptEvent.YesNo) story.answer(answers.removeFirstOrNull() ?: 1)
        }
        val want = File(vectors, "city.sav").readBytes()
        // S_000 剛載入時引擎已經建好戰場；原版是載入前的狀態，只比存檔裡有維護的部分
        val got = SaveFile.write(story.mem)
        val parts = listOf("全域 0x501000" to 0, "標頭與狀態" to SaveFile.PART2, "表 0x49CF68" to SaveFile.PART2 + 0x2F0,
            "武將" to SaveFile.PART2 + 0x14F0, "劇本 VM" to SaveFile.PART3, "戰場段" to SaveFile.PART4)
        for ((i, p) in parts.withIndex()) {
            val end = if (i + 1 < parts.size) parts[i + 1].second else want.size
            val diff = (p.second until minOf(end, got.size)).filter { want[it] != got[it] }.map { it.toLong() }
            println("引擎存檔 vs 原版 ${p.first}: ${diff.size} bytes 不同 ${ranges(diff)}")
        }
        assertEquals(1, got[SaveFile.COUNTER_OFFSET].toInt())
    }

    /** 使用者自己的原版存檔（只讀）：讀進來再寫回去，有存的內容要一樣。 */
    @Test
    fun realSaves() {
        val d = dir ?: return
        val saves = File(d, "SV").walk().filter { it.isFile && it.name.matches(Regex("(?i)SV\\d{3}\\.E5S")) }.toList()
        if (saves.isEmpty()) return
        val exe = files!!.bytes("Ekd5.exe")
        val base = StorySession(files, GameData(files), ClassTables(files), EngineMemory(exe))
        val snapshot = SaveFile.write(base.mem)
        var battles = 0
        val bad = ArrayList<String>()
        for (f in saves) {
            val bytes = f.readBytes()
            val mem = EngineMemory(exe)
            StorySession(files, base.data, base.tables, mem)
            SaveFile.read(snapshot, mem)
            val r = SaveFile.read(bytes, mem)
            if (r.battle) battles++
            val again = SaveFile.write(mem, r.occupancy)
            // 字串後面的殘值（原版暫存緩衝區）不比：兩個標題、戰場段標頭
            fun mask(b: ByteArray): ByteArray {
                val c = b.copyOf(again.size)
                for ((from, to) in listOf(SaveFile.PART2 + 5 to SaveFile.PART2 + 0x32, SaveFile.PART4 + 3 to SaveFile.PART4 + 0x23)) c.fill(0, from, to)
                c.fill(0, 0x6165, 0x6169) // [0x507165] 讀檔時清 0（0x418953）
                for (i in 0 until 40) {             // 讀檔時清掉的控制代碼（0x481107）
                    c.fill(0, 0x6198 + 0x20 * i, 0x619C + 0x20 * i)
                    c[0x11660 + 0x30 * i] = 0
                }
                c[SaveFile.PART2 + 1] = 0 // 平均等級是存檔時重算的
                if (!r.battle) c[SaveFile.PART4 + 2] = 0 // 城內存檔的戰場物件 +2 是上一場的殘值，讀檔不還原
                return c
            }
            val a = mask(bytes)
            val b = mask(again)
            val diff = a.indices.filter { a[it] != b[it] }.map { it.toLong() }
            if (diff.isNotEmpty()) bad += "${f.name}: ${diff.size} bytes ${ranges(diff)}"
        }
        println("真實存檔 ${saves.size} 個（戰場中 $battles 個），讀回再寫有差異的 ${bad.size} 個")
        bad.take(10).forEach(::println)
        assertTrue(bad.isEmpty())
        val s = saves.first { it.name == "SV000.E5S" }.readBytes()
        val mem = EngineMemory(exe)
        StorySession(files, base.data, base.tables, mem)
        SaveFile.read(s, mem)
        val army = (0 until 1024).count { mem.u8(mem.u32(0x4CEA00L) + 0x48 * it + 0x2A) != 0xFF }
        println("SV000：計數 ${mem.u16(0x4B0776L)}，+0x2A≠0xFF 的武將 $army 人")
    }
}
