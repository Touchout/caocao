package ccz

import ccz.battle.BattleSession
import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.script.Eex
import ccz.script.ScriptEvent
import ccz.script.ScriptVM
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * 方法 1：改資料的劇本指令（0x72、0x3D、0x59、0x3A、0x39、0x52、0x0A、0x24、戰場上的 0x3B）。兩邊都先跑 S_000 scene 0，再在同一份記憶體上
 * 依序執行指令，比對每條指令改到的位置與值。
 * 標準答案：python3 tools/re/gen_data_vectors.py <遊戲目錄>（輸出 out/data_vectors.json，含遊戲資料所以不進 git）。
 */
class DataOpTest {
    private val files: GameFiles? = System.getProperty("ccz.game")?.let { GameFiles(File(it)) }
    private val vectors = File(System.getProperty("ccz.dataVectors") ?: "../../out/data_vectors.json")

    @Test
    fun matchesOriginal() {
        val f = files ?: return
        if (!vectors.exists()) { println("沒有 ${vectors.path}，略過"); return }
        val root = JSONObject(vectors.readText())
        val s = BattleSession(f, GameData(f), ClassTables(f), 0)
        while (true) {
            val e = s.next() ?: break
            if (e is ScriptEvent.Choice) s.answer(1)
            if (e is ScriptEvent.YesNo) s.answer(1)
        }
        val mem = s.mem
        val regions = root.getJSONArray("regions").let { r -> (0 until r.length()).map { r.getJSONArray(it).getLong(0) to r.getJSONArray(it).getInt(1) } }
        val ops = root.getJSONArray("ops")
        val bad = ArrayList<String>()
        val count = HashMap<String, Int>()
        for (k in 0 until ops.length()) {
            val o = ops.getJSONObject(k)
            val setup = o.getJSONArray("setup")
            for (i in 0 until setup.length()) {
                val x = setup.getJSONArray(i)
                hex(x.getString(1)).forEachIndexed { j, b -> mem.setU8(x.getLong(0) + j, b.toInt() and 0xff) }
            }
            mem.setU8(0x4AC63CL, o.getInt("mode"))
            val code = hex(o.getString("code")) + ByteArray(1024)
            val ins = Eex.decode(code, 0).first
            val before = regions.map { (a, n) -> mem.bytes(a, n) }
            ScriptVM(code, mem, s).exec(ins)
            val got = HashMap<Long, Int>()
            regions.forEachIndexed { r, (base, n) ->
                val now = mem.bytes(base, n)
                for (i in 0 until n) if (now[i] != before[r][i]) got[base + i] = now[i].toInt() and 0xff
            }
            val w: JSONArray = o.getJSONArray("writes")
            val want = (0 until w.length()).associate { w.getJSONArray(it).getLong(0) to w.getJSONArray(it).getInt(1) }
                .filterKeys { it !in SCREEN_CELLS }
            val op = o.getInt("op")
            val key = if (op == 0x72) "72/${code[4]}" else "%02x".format(op)
            count.merge(key, 1, Int::plus)
            if (got != want) {
                val diff = (got.keys + want.keys).filter { got[it] != want[it] }.sorted()
                bad += "#$k $key ${o.getString("code")}：" + diff.take(6).joinToString { "%x 原版 %s 引擎 %s".format(it, want[it], got[it]) } + "（共 ${diff.size}）"
                // 照原版同步，繼續比後面的
                for (a in diff) mem.setU8(a, want[a] ?: (before[regions.indexOfFirst { a >= it.first && a < it.first + it.second }][(a - regions.first { a >= it.first && a < it.first + it.second }.first).toInt()].toInt() and 0xff))
            }
        }
        println("${ops.length()} 筆 ${count.toSortedMap()}")
        if (bad.isNotEmpty()) fail("${bad.size} 筆不同：\n" + bad.groupBy { it.split(" ")[1] }.values.joinToString("\n") { it.take(3).joinToString("\n") })
    }

    /** 地圖格的畫面標記（0x72 函式 14 → 0x42A43E），剛好落在 VM 旗標陣列的後段（旗標 10048 起），引擎沒有畫面這一層。 */
    private val SCREEN_CELLS = 0x4934B0L until 0x4934B0L + 0x640

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
}
