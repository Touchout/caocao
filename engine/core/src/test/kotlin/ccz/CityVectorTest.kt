package ccz

import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.script.Eex
import ccz.script.ScriptVM
import ccz.story.StorySession
import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * 方法 1：城內場景指令與點人轉向，跟原版寫到記憶體（物件表 0x49CF68、背景、按鈕…）逐 byte 一致。
 * 標準答案：python3 tools/re/gen_city_vectors.py <遊戲目錄>（out/city_vectors.json）。
 */
class CityVectorTest {
    private val files: GameFiles? = System.getProperty("ccz.game")?.let { GameFiles(File(it)) }
    private val vectors = File(System.getProperty("ccz.cityVectors") ?: "../../out/city_vectors.json")

    @Test
    fun matchesOriginal() {
        val f = files ?: return
        if (!vectors.exists()) { println("沒有 ${vectors.path}，略過"); return }
        val root = JSONObject(vectors.readText())
        val story = StorySession(f, GameData(f), ClassTables(f))
        val mem = story.mem
        val regions = root.getJSONArray("regions").let { r ->
            (0 until r.length()).map { r.getJSONArray(it).getLong(0) to r.getJSONArray(it).getInt(1) }
        }
        val ops = root.getJSONArray("ops")
        val bad = ArrayList<String>()
        for (k in 0 until ops.length()) {
            val o = ops.getJSONObject(k)
            val before = regions.map { (a, n) -> mem.bytes(a, n) }
            val label: String
            if (o.getString("kind") == "ins") {
                val code = hex(o.getString("code"))
                val buf = code + ByteArray(64)
                ScriptVM(buf, mem, story).exec(Eex.decode(buf, 0).first)
                label = o.getString("code")
            } else {
                val old = story.city.face(o.getInt("main"), o.getInt("clicked"))
                label = "face ${o.getInt("main")} ${o.getInt("clicked")}"
                if (old != o.getInt("old")) bad += "#$k $label 回傳 $old，原版 ${o.getInt("old")}"
            }
            val got = HashMap<Long, Int>()
            regions.forEachIndexed { r, (base, n) ->
                val now = mem.bytes(base, n)
                for (i in 0 until n) if (now[i] != before[r][i]) got[base + i] = now[i].toInt() and 0xff
            }
            val w = o.getJSONArray("writes")
            val want = (0 until w.length()).associate { w.getJSONArray(it).getLong(0) to w.getJSONArray(it).getInt(1) }
            if (got != want) {
                val diff = (got.keys + want.keys).filter { got[it] != want[it] }.sorted()
                bad += "#$k $label：" + diff.take(8).joinToString { "%x 原版 %s 引擎 %s".format(it, want[it], got[it]) }
                // 照原版同步，繼續比後面的
                for (a in diff) {
                    val (ri, base) = regions.indices.map { it to regions[it].first }.first { (i, b) -> a >= b && a < b + regions[i].second }
                    mem.setU8(a, want[a] ?: (before[ri][(a - base).toInt()].toInt() and 0xff))
                }
            }
        }
        println("${ops.length()} 筆")
        if (bad.isNotEmpty()) fail("${bad.size} 筆不同：\n" + bad.take(15).joinToString("\n"))
    }

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
