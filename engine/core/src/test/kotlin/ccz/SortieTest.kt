package ccz

import ccz.battle.Deployment
import ccz.data.Characters
import ccz.data.NewGame
import ccz.io.GameFiles
import ccz.script.EngineMemory
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.fail

/**
 * 方法 1：出陣 0x418597（人數上限、強制出場、排除、寫出戰名單）。
 * 標準答案：python3 tools/re/gen_sortie_vectors.py <遊戲目錄>（out/sortie_vectors.json）。
 */
class SortieTest {
    private val files: GameFiles? = System.getProperty("ccz.game")?.let { GameFiles(File(it)) }
    private val vectors = File(System.getProperty("ccz.sortieVectors") ?: "../../out/sortie_vectors.json")

    private fun JSONArray.ints() = (0 until length()).map { getInt(it) }

    @Test
    fun matchesOriginal() {
        val f = files ?: return
        if (!vectors.exists()) { println("沒有 ${vectors.path}，略過"); return }
        val mem = EngineMemory(f.bytes("Ekd5.exe"))
        NewGame.init(mem, f)
        val cases = JSONObject(vectors.readText()).getJSONArray("cases")
        val bad = ArrayList<String>()
        for (k in 0 until cases.length()) {
            val c = cases.getJSONObject(k)
            val army = c.getJSONArray("army").ints().toHashSet()
            for (i in 0 until 1024) mem.setU8(Characters.addr(mem, i) + 0x2A, if (i in army) 0 else 0xFF)
            c.getJSONArray("forced").ints().forEachIndexed { i, v -> mem.setU16(Deployment.FORCED + 2L * i, v.toLong()) }
            c.getJSONArray("excluded").ints().forEachIndexed { i, v -> mem.setU16(Deployment.EXCLUDED + 2L * i, v.toLong()) }
            c.getJSONArray("positions").ints().forEachIndexed { i, v -> mem.setU32(0x4B0A2CL + 4 * i, v.toLong()) }
            mem.setU8(Deployment.SORTIE_MAX, c.getInt("max"))

            val plan = Deployment.sortiePlan(mem, c.getInt("source") == 1)
            val screen = c.optJSONObject("screen")
            if (plan.needsChoice != (screen != null)) bad += "#$k 開畫面：引擎 ${plan.needsChoice}"
            if (screen != null) {
                val list = screen.getJSONArray("list").ints()
                if (list != plan.forced + plan.candidates || screen.getInt("forced") != plan.forced.size ||
                    screen.getInt("max") != plan.max) bad += "#$k 畫面內容：原版 $screen 引擎 $plan"
            }
            Deployment.sortieCommit(mem, plan, c.getJSONArray("picks").ints())

            val a = c.getJSONObject("after")
            val got = listOf(mem.u8(Deployment.SORTIE_MAX), Deployment.roster(mem),
                (0 until 20).map { mem.u16(Deployment.FORCED + 2L * it) },
                (0 until 20).map { mem.u16(Deployment.EXCLUDED + 2L * it) },
                listOf(mem.u32(0x4B0A2CL).toInt(), mem.u32(0x4B0A30L).toInt()))
            val want = listOf(a.getInt("max"), a.getJSONArray("roster").ints(), a.getJSONArray("forced").ints(),
                a.getJSONArray("excluded").ints(), a.getJSONArray("positions").ints())
            if (got != want) bad += "#$k 結果（來源 ${c.getInt("source")}）：原版 $want 引擎 $got"
        }
        println("${cases.length()} 筆")
        if (bad.isNotEmpty()) fail("${bad.size} 筆不同：\n" + bad.take(10).joinToString("\n"))
    }
}
