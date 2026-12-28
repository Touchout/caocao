package ccz.android

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.widget.TextView
import ccz.battle.BattleSession
import ccz.battle.BattleSetup
import ccz.data.ClassTables
import ccz.script.Eex
import ccz.story.StoryEvent
import kotlin.concurrent.thread

/**
 * 戰場：先選出陣武將（暫時的出陣畫面，測試用），再執行戰場劇本的開戰處理（對話、選擇），之後可以操作（點選、移動）。
 */
class BattleActivity : Activity() {
    private val stage get() = intent.getIntExtra(EXTRA_STAGE, 0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(message("載入 S_%03d…".format(stage)))
        thread {
            val result = runCatching {
                val (files, data) = Game.load(this)
                val setup = BattleSetup.from(Eex.parse(files.bytes("RS/S_%03d.eex".format(stage))))
                val slots = setup.playerSlots.map { it.index }.distinct().size.coerceAtLeast(1)
                val candidates = (0 until CANDIDATES).filter { data.characters[it].name.isNotBlank() }
                val forced = setup.forcedPlayers.filter { it in candidates }
                Triple(slots, candidates.map { it to Game.tw(data.characters[it].name) }, forced)
            }
            runOnUiThread {
                result.onSuccess { (slots, candidates, forced) -> pickSortie(slots, candidates, forced) }
                    .onFailure { e -> setContentView(message("無法載入 S_%03d：\n".format(stage) + e.message)) }
            }
        }
    }

    /** 暫時的出陣畫面：從曹操軍武將（編號 0–101）挑，最多 [slots] 人；曹操和強制出場的一定出。 */
    private fun pickSortie(slots: Int, candidates: List<Pair<Int, String>>, forced: List<Int>) {
        val kit = UiKit(this, Art(Game.files))
        val list = candidates.map { (id, name) -> SortieUnit(id, name, "", null, id == 0 || id in forced) }
            .sortedByDescending { it.forced }
        setContentView(SortieView(this, kit, list, maxOf(slots, list.count { it.forced }), { chosen ->
            val sortie = list.filter { it.forced || it.id in chosen }.map { it.id }.sorted()
            start(sortie.ifEmpty { listOf(0) })
        }, { finish() }))
    }

    private fun start(sortie: List<Int>) {
        setContentView(message("載入 S_%03d…".format(stage)))
        thread {
            val result = runCatching {
                val (files, data) = Game.load(this)
                files to BattleSession(files, data, ClassTables(files), stage, sortie = sortie, testArmy = true)
            }
            // View（GestureDetector）要在主執行緒建立
            runOnUiThread {
                result.onSuccess { (files, session) ->
                    setContentView(Art(files).let { art -> BattleView(this, session, art, UiKit(this, art), {
                        var e = session.next()
                        if (e == null && session.flow == null && session.battle != null) {
                            session.startTurns()    // 開戰處理跑完，進入回合（原版 0x44EEE5）
                            e = session.next()
                        }
                        e?.let(StoryEvent::Show)
                    }) })
                }
                    .onFailure { e -> setContentView(message("無法載入 S_%03d：\n".format(stage) + e.message)) }
            }
        }
    }

    private fun message(s: String) = TextView(this).apply {
        text = s
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.BLACK)
    }

    companion object {
        const val EXTRA_STAGE = "stage"
        /** 能力修正紀錄只記 0x66 號以前的武將（原版 0x408B52），曹操軍的武將都在這個範圍。 */
        private const val CANDIDATES = 0x66
    }
}
