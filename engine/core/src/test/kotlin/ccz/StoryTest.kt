package ccz

import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.script.ScriptEvent
import ccz.story.StoryEvent
import ccz.story.CampButton
import ccz.story.StorySession
import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * 劇情串接：新遊戲 → R_000 → R_001 → R_150 → S_000 → R_001 → R_072 → S_072。需要遊戲檔：./gradlew :core:test -Pgame=<遊戲目錄>
 * 原版標準答案：python3 tools/re/story_trace.py <遊戲目錄> out/story_vectors.json 145 2,1,2,2,1,1,1,1,1,1,1
 * （原版自己的 0x4180C1 跑城內劇本），每次載入劇本時逐 byte 比對變數、旗標、武將資料、入隊名單等。
 */
class StoryTest {
    private val files: GameFiles? = System.getProperty("ccz.game")?.let { GameFiles(File(it)) }
    private val vectors = File(System.getProperty("ccz.storyVectors") ?: "../../out/story_vectors.json")

    /** R_150 的選擇（從 1 起）：不玩兵種大對決、…、打本關；之後的都選第一個。 */
    private val answers = listOf(2, 1, 2, 2, 1, 1, 1, 1, 1, 1, 1)

    private class Run(val story: StorySession, val answers: ArrayDeque<Int>) {
        val loads = ArrayList<String>()
        var dialogues = 0

        /** 跑到下一個需要測試處理的事件：載入劇本、城內等待、PlayerPhase、GameOver／End。 */
        fun next(onLoad: (StoryEvent.Script) -> Unit = {}): StoryEvent {
            repeat(1_000_000) {
                val e = story.next() ?: error("next() 回傳 null")
                when (e) {
                    is StoryEvent.Script -> { loads += e.name; onLoad(e); return e }
                    is StoryEvent.Show -> when (e.event) {
                        is ScriptEvent.Choice -> {
                            // R_001 戰後的「進入夢幻關卡／進入外傳／不用」選不用，走主線
                            val no = e.event.options.indexOfFirst { "不用" in it }
                            val a = answers.removeFirstOrNull() ?: if (no >= 0) no + 1 else 1
                            story.answer(a)
                        }
                        is ScriptEvent.YesNo -> story.answer(answers.removeFirstOrNull() ?: 1)
                        is ScriptEvent.Dialogue -> dialogues++
                        ScriptEvent.PlayerPhase -> return e
                        else -> {}
                    }
                    else -> return e
                }
            }
            error("事件太多")
        }
    }

    private fun newRun(f: GameFiles) = Run(StorySession(f, GameData(f), ClassTables(f)), ArrayDeque(answers))

    @Test
    fun matchesOriginalAtEveryLoad() {
        val f = files ?: return
        if (!vectors.exists()) { println("沒有 ${vectors.path}，略過"); return }
        val o = JSONObject(vectors.readText())
        val regions = o.getJSONArray("regions")
        val loads = o.getJSONArray("loads")
        val run = newRun(f)
        val bad = ArrayList<String>()
        var i = 0
        while (i < loads.length()) {
            val ev = run.next { e ->
                val x = loads.getJSONObject(i++)
                if (e.name != x.getString("name") || e.counter != x.getInt("counter")) fail("劇本順序：引擎 ${e.name}，原版 ${x.getString("name")}")
                for (k in 0 until regions.length()) {
                    val r = regions.getJSONArray(k)
                    val name = r.getString(0)
                    val hex = x.getJSONObject("regions").getString(name)
                    val diff = (0 until r.getInt(2)).filter {
                        run.story.mem.u8(r.getLong(1) + it) != hex.substring(2 * it, 2 * it + 2).toInt(16)
                    }
                    if (diff.isNotEmpty()) bad += "載入 ${e.name} 時 $name 有 ${diff.size} bytes 不同：" +
                        diff.take(8).joinToString { "%x 原版 %s 引擎 %02x".format(r.getLong(1) + it, hex.substring(2 * it, 2 * it + 2), run.story.mem.u8(r.getLong(1) + it)) }
                }
            }
            if (ev is StoryEvent.Show && ev.event == ScriptEvent.PlayerPhase) {
                // 兩邊都直接設成勝利（story_trace.py 的 win）
                WinBattle.retreatEnemies(run.story.mem)
                run.story.battle!!.afterAction()
            } else if (ev !is StoryEvent.Script) fail("$ev（${run.loads}）")
        }
        assertEquals("S_072", run.loads.last())
        println("劇本：${run.loads}，對話 ${run.dialogues} 句")
        println("缺口：${run.story.gaps}")
        println("不認得的指令：" + run.story.unknown.entries.joinToString { "%02x×%d".format(it.key, it.value) })
        assertTrue(bad.isEmpty(), bad.joinToString("\n"))
    }

    /**
     * 新遊戲 → S_000（**勝利是測試直接設的**：把敵軍全部設成撤退、設旗標 100，讓劇本自己的勝利事件（0x42 + 旗標 100）成立）→ 戰後劇情 → R_001
     * → R_001 → R_072 → S_072（第二場戰鬥的我軍階段）。
     */
    @Test
    fun throughFirstBattle() {
        val f = files ?: return
        val run = newRun(f)
        val s = run.story
        while (run.loads.lastOrNull() != "S_000") run.next()
        var e = run.next()
        assertTrue(e is StoryEvent.Show && e.event == ScriptEvent.PlayerPhase, "$e")
        val battle = s.battle!!
        WinBattle.retreatEnemies(s.mem)
        battle.afterAction()
        // 戰後：S_000 scene 2 → 計數 2 = R_001（旗標 500 已設、不用夢幻關卡／外傳，旗標 1831 未設 → 跳 143）→ R_072 → S_072
        // （原版在同樣的旗標下也是 R_001 → R_072，已用模擬器確認）
        while (run.loads.lastOrNull() != "S_072") {
            e = run.next()
            if (e !is StoryEvent.Script) fail("$e（${run.loads}）")
        }
        e = run.next()
        assertTrue(e is StoryEvent.Show && e.event == ScriptEvent.PlayerPhase, "$e")
        println("劇本：${run.loads}，關卡計數 ${s.counter}，對話 ${run.dialogues} 句")
        println("缺口：${s.gaps}")
        println("不認得的指令：" + s.unknown.entries.joinToString { "%02x×%d".format(it.key, it.value) })
        assertEquals(listOf("R_000", "R_001", "R_150", "S_000", "R_001", "R_072", "S_072"), run.loads)
        assertEquals(145, s.counter)
    }

    /** 開頭到第一戰（R_000 → R_001 → R_150）的城內事件：背景、人物出現／走路／轉向，狀態跟事件一致。 */
    @Test
    fun cityEventSequence() {
        val f = files ?: return
        val s = StorySession(f, GameData(f), ClassTables(f))
        val answers = ArrayDeque(answers)
        val kinds = LinkedHashMap<String, Int>()
        var walks = 0
        var loads = 0
        var steps = 0
        while (++steps < 100_000) {
            val e = s.next() ?: break
            if (e is StoryEvent.Script) { loads++; if (e.name == "S_000") break else continue }
            if (e is StoryEvent.CityIdle) fail("到 S_000 之前不該停下來等玩家：$e")
            if (e !is StoryEvent.Show) continue
            val ev = e.event
            kinds.merge(ev.javaClass.simpleName, 1, Int::plus)
            when (ev) {
                is ScriptEvent.Choice -> {
                    val no = ev.options.indexOfFirst { "不用" in it }
                    s.answer(answers.removeFirstOrNull() ?: if (no >= 0) no + 1 else 1)
                }
                is ScriptEvent.YesNo -> s.answer(answers.removeFirstOrNull() ?: 1)
                is ScriptEvent.ActorsWalk -> {
                    walks += ev.walks.size
                    for (w in ev.walks) {
                        val a = s.city.actor(w.character)!!
                        assertEquals(w.toX to w.toY, a.x to a.y)
                        assertEquals(w.dir, a.dir)
                    }
                }
                ScriptEvent.Background -> assertTrue(s.city.background.mmap >= 0)
                else -> {}
            }
        }
        println("城內事件：$kinds，走路 $walks 人次")
        assertTrue(listOf("Background", "ActorsChanged", "ActorsWalk", "Dialogue").all { it in kinds }, "$kinds")
        assertTrue(walks > 0)
    }

    /**
     * 城內：R_001 scene 7（直接設關卡計數 2、旗標 500／1831／1832／1838 跳過前面的 scene）→ 等待 → 點夏侯惇 →
     * 按出陣 → 「提早出發」→ 計數 3 = S_001。點擊、出陣是引擎的輸入介面。
     */
    @Test
    fun cityClickAndSortie() {
        val f = files ?: return
        val run = Run(StorySession(f, GameData(f), ClassTables(f)), ArrayDeque())
        val s = run.story
        listOf(500, 1831, 1832, 1838).forEach { s.mem.setFlag(it, true) }
        s.mem.setU16(ccz.script.ScriptVM.STAGE, 2)
        assertEquals("R_001", (run.next() as StoryEvent.Script).name)
        var idle = run.next() as StoryEvent.CityIdle
        assertEquals(7, s.vm.scene)
        assertTrue(!idle.canSortie && 1 in idle.clickable, "$idle")
        // 營帳按鈕要先跟許子將（section 5 選難度，設旗標 20）、再跟夏侯惇（section 1：0x28 0 → 0x06 上限 7 → 0x08 1）說話
        s.click(157)
        idle = run.next() as StoryEvent.CityIdle
        // 場上所有人都能點（原版不看有沒有對應事件），背景是城內（Mmap + Pmap）
        assertEquals(s.city.actors.map { it.who }, idle.clickable)
        assertTrue(s.city.background.pmap >= 0 && s.city.background.mmap == s.city.background.pmap + 40, "${s.city.background}")
        val dir = s.city.actor(1)!!.dir
        val before = run.dialogues
        s.click(1)
        idle = run.next() as StoryEvent.CityIdle
        assertTrue(run.dialogues > before, "點夏侯惇沒有對話")
        assertEquals(dir, s.city.actor(1)!!.dir, "事件跑完要轉回原朝向")
        // 第一次只設旗標 20，再說一次才問出陣、開營帳
        s.click(1)
        idle = run.next() as StoryEvent.CityIdle
        assertTrue(idle.canSortie && CampButton.SELL in idle.camp, "$idle")
        // 沒有對應事件的點擊沒有反應
        val quiet = s.city.actors.map { it.who }.first { it !in listOf(1, 0) }
        s.click(quiet)
        idle = run.next() as StoryEvent.CityIdle
        s.pressSortie(listOf(0))
        assertEquals("S_001", (run.next() as StoryEvent.Script).name)
        assertEquals(3, s.counter)
        assertTrue(s.gaps.keys.none { "一直成立" in it }, "${s.gaps}")
        println("城內可點 ${idle.clickable}；缺口 ${s.gaps.keys}")
    }
}

internal object WinBattle {
    fun retreatEnemies(mem: ccz.script.EngineMemory) {
        for (slot in 0x3C until 0xFA) {
            val u = ccz.battle.Units.unit(slot)
            if (mem.u8(u + 0x0C) != 0) mem.setU8(u + 0x0C, 4)
        }
        mem.setFlag(100, true)
    }
}
