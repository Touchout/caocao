package ccz

import ccz.anim.AnimAssets
import ccz.anim.BattleAnim
import ccz.battle.BattleCue
import ccz.battle.BattleSession
import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.script.ScriptEvent
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 演出明細（[BattleCue]）跟戰鬥結果一致，而且都展得開成時間軸。需要遊戲檔。 */
class CueTest {
    private val files = System.getProperty("ccz.game")?.let { File(it) }?.takeIf { it.isDirectory }?.let { GameFiles(it) }

    @Test
    fun cuesMatchResults() {
        val f = files ?: return
        val data = GameData(f)
        val tables = ClassTables(f)
        var combats = 0
        var strikes = 0
        var casts = 0
        var retreats = 0
        for (stage in listOf(0, 2, 8)) {
            val s = BattleSession(f, data, tables, stage)
            var setup = true
            var anim: BattleAnim? = null
            run loop@{
                repeat(400000) {
                    val e = s.next()
                    when {
                        e == null && setup -> { setup = false; s.startTurns() }
                        e == null -> if (s.playerPhase) s.endPlayerPhase() else return@loop
                        e is ScriptEvent.Choice || e is ScriptEvent.YesNo -> s.answer(1)
                        e is ScriptEvent.BattleEnd -> return@loop
                        e is ScriptEvent.Combat -> {
                            combats++
                            val hp = HashMap<Int, Long>()
                            var gone = 0
                            for (c in e.cues) when (c) {
                                is BattleCue.Strike -> {
                                    strikes++
                                    hp[c.attacker.character] = c.attackerHpAfter
                                    c.targets.forEach { hp[it.unit.character] = it.hpAfter }
                                }
                                is BattleCue.Cast -> { casts++; c.targets.forEach { hp[it.unit.character] = it.hpAfter } }
                                is BattleCue.HpChange -> hp[c.hit.unit.character] = c.hit.hpAfter
                                is BattleCue.Retreat -> gone++
                                is BattleCue.LevelUp -> assertEquals(c.from + 1, c.to)
                            }
                            retreats += gone
                            e.hits.filter { it.hpAfter != it.hpBefore }.forEach { h -> assertEquals(h.hpAfter, hp[h.character], "S_$stage 武將 ${h.character}：${e.cues}") }
                            assertEquals(e.hits.count { it.defeated }, e.hits.count { it.defeated && hp[it.character] == 0L })
                            val a = anim ?: BattleAnim(s.mem, data, AnimAssets(f, s.mem), s.battle!!.imageOverrides).also { anim = it }
                            assertTrue(a.build(e.cues).frames.isNotEmpty() || e.cues.isEmpty())
                        }
                    }
                }
            }
        }
        println("演出明細：交戰 $combats、打擊 $strikes、策略 $casts、撤退 $retreats")
        assertTrue(strikes > 0 && retreats > 0)
    }
}
