package ccz

import ccz.battle.BattleSession
import ccz.battle.Units
import ccz.data.Characters
import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.script.ScriptEvent
import org.json.JSONArray
import java.io.File
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * 方法 1：策略的執行（0x41C0E8）跟原版比對：執行後的單位表、武將資料、佔位表、幾個全域區塊、亂數狀態。
 * 標準答案：python3 tools/re/gen_strategy_vectors.py <遊戲目錄>（輸出 out/strategy_vectors.json，不進 git）。
 */
class StrategyTest {
    private val files: GameFiles? = System.getProperty("ccz.game")?.let { GameFiles(File(it)) }
    private val vectors = File(System.getProperty("ccz.strategyVectors") ?: "../../out/strategy_vectors.json")

    private fun hex(s: String) = s.chunked(2).map { it.toInt(16) }

    @Test
    fun strategyMatch() {
        val f = files ?: return
        if (!vectors.exists()) { println("沒有 ${vectors.path}，略過"); return }
        val data = GameData(f)
        val tables = ClassTables(f)
        val stages = JSONArray(vectors.readText())
        val bad = ArrayList<String>()
        var total = 0
        val gaps = HashMap<String, Int>()
        for (k in 0 until stages.length()) {
            val st = stages.getJSONObject(k)
            val stage = st.getInt("stage")
            val s = BattleSession(f, data, tables, stage)
            while (true) { val e = s.next() ?: break; if (e is ScriptEvent.Choice || e is ScriptEvent.YesNo) s.answer(1) }
            val bf = s.field!!
            val mem = s.mem
            val n = bf.width * bf.height
            val cbase = mem.u32(Characters.PTR)
            val baseChars = st.optString("chars").takeIf { it.isNotEmpty() }?.let { h -> ByteArray(h.length / 2) { h.substring(2 * it, 2 * it + 2).toInt(16).toByte() } }
                ?: mem.bytes(cbase, Characters.COUNT * Characters.SIZE)
            val groups = st.getJSONArray("groups")
            for (g in 0 until groups.length()) {
                val x = groups.getJSONObject(g)
                if (!x.getBoolean("ok")) continue
                baseChars.forEachIndexed { i, b -> mem.setU8(cbase + i, b.toInt() and 0xff) }
                val chars = x.getJSONObject("chars")
                for (key in chars.keys()) {
                    val a = Characters.addr(mem, key.toInt())
                    hex(chars.getString(key)).forEachIndexed { i, b -> mem.setU8(a + i, b) }
                }
                hex(x.getString("units")).forEachIndexed { i, b -> mem.setU8(Units.UNITS + i, b) }
                hex(x.getString("occupant")).forEachIndexed { i, b -> bf.occupant[i] = b.toByte() }
                val regions = x.getJSONObject("regions")
                for (key in regions.keys()) hex(regions.getString(key)).forEachIndexed { i, b -> mem.setU8(key.toLong() + i, b) }
                val rolls = x.getJSONObject("rolls")
                for (key in rolls.keys()) hex(rolls.getString(key)).forEachIndexed { i, b -> mem.setU8(key.toLong() + i, b) }
                mem.setU32(0x48ECD4L, x.getLong("seed"))
                mem.setU8(0x4B2C28L, x.getInt("target"))
                mem.setU8(0x500C48L, x.getInt("plen"))
                val a = x.getInt("attacker")
                val sid = x.getInt("strategy")
                val where = "S_%03d 組 $g 格 $a 策略 %02x → ${x.getInt("target")}".format(stage, sid)
                val before = HashMap(s.vm.gaps)
                total++
                ccz.battle.Rng.trace = System.getProperty("ccz.only") == "$stage:$g"
                bf.cast.cast(Units.unit(a), sid)
                ccz.battle.Rng.trace = false
                val newGaps = s.vm.gaps.filter { (k2, v) -> v > (before[k2] ?: 0) }.keys
                newGaps.forEach { gaps.merge(it, 1, Int::plus) }
                val af = x.getJSONObject("after")
                val diffs = ArrayList<String>()
                val wu = hex(af.getString("units"))
                for (i in wu.indices) if (wu[i] != mem.u8(Units.UNITS + i)) {
                    diffs += "單位 格 ${i / 0x30} +%02x 原版 %02x 引擎 %02x".format(i % 0x30, wu[i], mem.u8(Units.UNITS + i)); if (diffs.size > 4) break
                }
                val wc = hex(af.getString("chars"))
                // 武將 +0x37 起是戰鬥畫面寫的名字快取（原版顯示時才填），不比
                for (i in wc.indices) if (i % 0x48 < 0x37 && wc[i] != mem.u8(cbase + i)) {
                    diffs += "武將 ${i / 0x48} +%02x 原版 %02x 引擎 %02x".format(i % 0x48, wc[i], mem.u8(cbase + i)); if (diffs.size > 8) break
                }
                val wo = hex(af.getString("occupant"))
                if ((0 until n).any { wo[it] != (bf.occupant[it].toInt() and 0xff) }) diffs += "佔位表"
                val ar = af.getJSONObject("regions")
                for (key in ar.keys()) {
                    val w = hex(ar.getString(key))
                    val base = key.toLong()
                    if (base == 0x4927F0L || base == 0x497AF8L || base == 0x500E49L) continue   // 物件內容與擴散記錄另外比
                    for (i in w.indices) if (w[i] != mem.u8(base + i)) { diffs += "%x 原版 %02x 引擎 %02x".format(base + i, w[i], mem.u8(base + i)); break }
                }
                if (af.getLong("seed") != mem.u32(0x48ECD4L)) diffs += "亂數"
                if (diffs.isNotEmpty()) bad += "$where${if (newGaps.isNotEmpty()) " gap $newGaps" else ""}：$diffs"
            }
        }
        println("策略執行：$total 筆；遇到未移植：$gaps")
        if (bad.isNotEmpty()) fail("${bad.size} 筆不同：\n" + bad.take(40).joinToString("\n"))
        assertTrue(total > 0)
    }
}
