package ccz

import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.save.SaveFile
import ccz.script.ScriptEvent
import ccz.story.StoryEvent
import ccz.story.StorySession
import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** 存檔 → 讀進全新的 session → 兩邊用同樣的輸入接著玩，事件與記憶體要一致。 */
class ResumeTest {
    private val files: GameFiles? = System.getProperty("ccz.game")?.let { GameFiles(File(it)) }
    private fun newStory(f: GameFiles): StorySession {
        answers.clear()
        answers += listOf(2, 1, 2, 2, 1, 1, 1, 1, 1, 1, 1)    // 同 StoryTest
        return StorySession(f, GameData(f), ClassTables(f))
    }
    private val answers = ArrayDeque<Int>()
    private fun reload(f: GameFiles, b: ByteArray) = StorySession.load(f, GameData(f), ClassTables(f), b)

    /** 跑到城內停下來或我軍階段；回傳路上的事件（文字化，方便比對）。 */
    private fun drive(s: StorySession, log: MutableList<String>, stopAt: (StoryEvent) -> Boolean): StoryEvent {
        var steps = 0
        while (++steps < 100_000) {
            val e = s.next() ?: fail("停住了：$log")
            if (stopAt(e)) return e
            log += e.toString()
            if (e is StoryEvent.Show) when (val ev = e.event) {
                is ScriptEvent.Choice -> {
                    val no = ev.options.indexOfFirst { "不用" in it }
                    s.answer(answers.removeFirstOrNull() ?: if (no >= 0) no + 1 else 1)
                }
                is ScriptEvent.YesNo -> s.answer(answers.removeFirstOrNull() ?: 1)
                else -> {}
            }
        }
        fail("事件太多")
    }

    private fun playerPhase(e: StoryEvent) = e is StoryEvent.Show && e.event == ScriptEvent.PlayerPhase

    /** 讀檔固定把 [0x507165] 清 0（原版 0x418953），比對時蓋掉。 */
    private fun mask(s: ByteArray) = s.copyOf().also { it.fill(0, 0x6165, 0x6169) }

    /** 兩邊要一致的狀態：原版存檔會存的所有欄位（全域、表、武將、VM、戰場單位與佔位表）。 */
    private fun assertSame(a: StorySession, b: StorySession) {
        val x = mask(SaveFile.write(a.mem, a.battle?.field?.occupant))
        val y = mask(SaveFile.write(b.mem, b.battle?.field?.occupant))
        assertEquals(x.size, y.size)
        val diff = x.indices.filter { x[it] != y[it] }
        assertTrue(diff.isEmpty(), "存檔內容有 ${diff.size} bytes 不同：" + diff.take(10).map { "%x".format(it) })
    }

    @Test
    fun citySaveAndResume() {
        val f = files ?: return
        // 同 StoryTest.cityClickAndSortie：R_001 scene 7，點許子將、夏侯惇一次（設旗標 20）後存檔
        val a = newStory(f)
        answers.clear()
        listOf(500, 1831, 1832, 1838).forEach { a.mem.setFlag(it, true) }
        a.mem.setU16(ccz.script.ScriptVM.STAGE, 2)
        val city = { e: StoryEvent -> e is StoryEvent.CityIdle }
        drive(a, ArrayList(), city)
        a.click(157)
        drive(a, ArrayList(), city)
        a.click(1)
        val idle = drive(a, ArrayList(), city)
        assertTrue(a.canSave)
        val bytes = a.save()!!
        val b = reload(f, bytes)
        val first = b.next()
        assertTrue(first is StoryEvent.Script && first.name == "R_001", "$first")
        assertEquals(idle, b.next())
        assertContentEquals(mask(bytes), mask(b.save()!!), "再存一次要一樣")
        assertEquals(a.city.actors, b.city.actors)
        assertEquals(a.city.background, b.city.background)
        // 兩邊用同樣的操作接著玩到出陣、載入 S_001
        for (s in listOf(a, b)) s.click(1)
        val la = ArrayList<String>()
        val lb = ArrayList<String>()
        assertEquals(drive(a, la, city), drive(b, lb, city))
        assertEquals(la, lb)
        assertTrue(a.sortiePlan() != null)
        assertEquals(a.sortiePlan(), b.sortiePlan())
        for (s in listOf(a, b)) s.mem.setU32(0x48ECD4L, 777)    // 亂數種子原版不存
        a.pressSortie(listOf(0))
        b.pressSortie(listOf(0))
        la.clear()
        lb.clear()
        assertEquals(drive(a, la) { playerPhase(it) }, drive(b, lb) { playerPhase(it) })
        assertEquals(la, lb)
        assertSame(a, b)
    }

    @Test
    fun battleSaveAndResume() {
        val f = files ?: return
        val a = newStory(f)
        drive(a, ArrayList()) { playerPhase(it) }
        // 第 1 回合我軍什麼都不做就結束，在第 2 回合存檔（敵軍已經動過）
        a.battle!!.endPlayerPhase()
        drive(a, ArrayList()) { playerPhase(it) }
        assertTrue(a.canSave)
        val bytes = a.save()!!
        val b = reload(f, bytes)
        assertTrue(b.next() is StoryEvent.Script)
        val resumed = drive(b, ArrayList()) { playerPhase(it) }
        assertTrue(playerPhase(resumed))
        assertEquals(a.battle!!.battle!!.turn, b.battle!!.battle!!.turn)
        assertContentEquals(a.battle!!.field!!.occupant, b.battle!!.field!!.occupant)
        assertSame(a, b)
        // 亂數種子原版不存：兩邊設成一樣再往下跑兩個回合
        for (turn in 0 until 2) {
            val seed = 12345L + turn
            a.mem.setU32(0x48ECD4L, seed)
            b.mem.setU32(0x48ECD4L, seed)
            a.battle!!.endPlayerPhase()
            b.battle!!.endPlayerPhase()
            val la = ArrayList<String>()
            val lb = ArrayList<String>()
            val stop = { e: StoryEvent -> playerPhase(e) || e is StoryEvent.GameOver }
            val ea = drive(a, la, stop)
            val eb = drive(b, lb, stop)
            assertEquals(la, lb)
            assertEquals(ea, eb)
            assertSame(a, b)
            println("回合 ${a.battle!!.battle!!.turn}：事件 ${la.size}，移動 ${la.count { "Moved" in it }}，交戰 ${la.count { "Combat" in it }}")
            if (ea is StoryEvent.GameOver) break
        }
    }
}
