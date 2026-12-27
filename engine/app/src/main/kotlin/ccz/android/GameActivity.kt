package ccz.android

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import ccz.battle.Deployment
import ccz.data.Characters
import ccz.data.ClassTables
import ccz.story.StoryEvent
import ccz.story.StorySession
import java.io.File
import java.util.concurrent.Executors

/** 城內與戰場畫面向遊戲要的東西（[GameActivity] 實作）。 */
interface GameScreen {
    val story: StorySession
    val art: Art
    /** 在背景執行緒跑劇本（事件檢查可能要一點時間），結果回到主執行緒。 */
    fun <T> run(work: () -> T, done: (T) -> Unit)
    /** 劇本換了（下一關、戰敗、結束）。 */
    fun onStory(e: StoryEvent)
    fun openSortie()
    fun openSave()

    // 自動測試模式（adb 用 --ei auto 毫秒 啟動；一般玩家碰不到）
    val fast: Boolean
    fun auto(view: View, tap: () -> Unit)
    fun autoAnswer(options: List<String>?): Int
}

/**
 * 從新遊戲或存檔開始的整個遊戲：依 [StorySession] 的事件在城內畫面（[CityView]）和戰場畫面（[BattleView]）之間切換。
 */
class GameActivity : Activity(), GameScreen {
    override lateinit var story: StorySession
        private set
    override lateinit var art: Art
        private set
    private val worker = Executors.newSingleThreadExecutor()
    private var city: CityView? = null
    private var battle: BattleView? = null
    /** 出陣／提示畫面蓋在遊戲畫面上時，返回鍵先關掉它。 */
    private var covering: View? = null

    private var autoDelay = 0L
    private var autoSteps = Int.MAX_VALUE
    private val autoAnswers = ArrayDeque<Int>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        autoDelay = intent.getIntExtra("auto", 0).toLong()
        intent.getIntExtra("steps", 0).takeIf { it > 0 }?.let { autoSteps = it }
        intent.getStringExtra("answers")?.split(',')?.forEach { s -> s.toIntOrNull()?.let { autoAnswers.add(it) } }
        setContentView(message("載入中…"))
        val path = intent.getStringExtra(EXTRA_SAVE)
        run({
            runCatching {
                val (files, data) = Game.load(this)
                val tables = ClassTables(files)
                art = Art(files)
                story = if (path == null) StorySession(files, data, tables)
                else StorySession.load(files, data, tables, File(path).readBytes(), Saves.settings(this))
                story.next()
            }
        }) { r ->
            r.onSuccess { it?.let(::onStory) }.onFailure { fail("無法開始遊戲：${it.message}") }
        }
    }

    override fun <T> run(work: () -> T, done: (T) -> Unit) {
        worker.execute {
            val r = runCatching(work)
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                r.onSuccess(done).onFailure { fail("劇本執行錯誤：${it.message}") }
            }
        }
    }

    override fun onStory(e: StoryEvent) {
        when (e) {
            is StoryEvent.Script -> {
                covering = null
                if (e.name.startsWith("S_")) {
                    city = null
                    val session = story.battle!!
                    val view = BattleView(this, session, art, { story.next() }, this)
                    battle = view
                    setContentView(view)
                } else {
                    battle = null
                    val view = city ?: CityView(this, this).also { city = it; setContentView(it) }
                    view.post { view.advance() }
                }
            }
            StoryEvent.GameOver -> over("戰鬥失敗")
            StoryEvent.End -> over("後面沒有劇本了，遊戲到此結束")
            else -> {}
        }
    }

    private fun over(text: String) {
        AlertDialog.Builder(this).setMessage(text).setCancelable(false)
            .setPositiveButton("回到標題") { _, _ -> finish() }.show()
    }

    private fun fail(text: String) {
        android.util.Log.e("ccz", text)
        over(text)
    }

    // ---------- 出陣 ----------

    override fun openSortie() {
        val plan = story.sortiePlan() ?: return
        if (!plan.needsChoice) {
            story.pressSortie(emptyList())
            city?.advance()
            return
        }
        showCovering(sortieView(plan))
    }

    private fun sortieView(plan: Deployment.Sortie): View {
        val chosen = LinkedHashSet<Int>()
        val boxes = ArrayList<Pair<Int, CheckBox>>()
        val title = label("", 20f)
        fun refresh() {
            title.text = "出陣：已選 ${plan.forced.size + chosen.size} / ${plan.max} 人"
            val full = chosen.size >= plan.free
            boxes.forEach { (c, b) -> b.isEnabled = c !in plan.forced && (!full || c in chosen) }
        }
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (c in plan.forced.distinct() + plan.candidates) {
            val box = CheckBox(this).apply {
                text = describe(c) + if (c in plan.forced) "　［必須出陣］" else ""
                setTextColor(Color.WHITE)
                textSize = 18f
                setPadding(8, 16, 8, 16)
                isChecked = c in plan.forced
                setOnCheckedChangeListener { _, on ->
                    if (c in plan.forced) return@setOnCheckedChangeListener
                    if (on) chosen += c else chosen -= c
                    refresh()
                }
            }
            boxes += c to box
            list.addView(box)
        }
        refresh()
        val bar = LinearLayout(this).apply {
            gravity = Gravity.END
            addView(button("返回") { uncover() })
            addView(button("出陣") {
                story.pressSortie(chosen.toList())
                uncover()
                city?.advance()
            })
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.rgb(12, 12, 28))
            setPadding(32, 32, 32, 16)
            fitsSystemWindows = true
            addView(title)
            addView(ScrollView(this@GameActivity).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            addView(bar)
        }
    }

    private fun describe(c: Int): String {
        val data = story.data
        val at = Characters.addr(story.mem, c)
        val cls = data.classNames.getOrElse(story.mem.u8(at + 0x2B)) { "" }
        return "${Game.tw(data.characters[c].name)}　${Game.tw(cls)}　Lv ${story.mem.u8(at + 0x2C)}"
    }

    // ---------- 存檔 ----------

    override fun openSave() {
        if (!story.canSave) {
            Toast.makeText(this, "現在不能存檔", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = (0 until Saves.SLOTS).map { i ->
            val f = Saves.slot(this, i)
            "存檔 ${i + 1}　" + (if (f.exists()) Saves.describe(f, story.data) ?: "（損壞）" else "（空）")
        }
        AlertDialog.Builder(this).setTitle("存檔")
            .setItems(labels.toTypedArray()) { _, i ->
                if (!Saves.slot(this, i).exists()) save(i)
                else AlertDialog.Builder(this).setMessage("覆蓋存檔 ${i + 1}？")
                    .setPositiveButton("覆蓋") { _, _ -> save(i) }.setNegativeButton("取消", null).show()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun save(slot: Int) {
        val r = runCatching {
            val bytes = story.save(Saves.now()) ?: error("現在不能存檔")
            Saves.write(this, slot, bytes)
        }
        val text = if (r.isSuccess) "已存到存檔 ${slot + 1}" else "存檔失敗：${r.exceptionOrNull()?.message}"
        Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
    }

    // ---------- 自動測試 ----------

    override val fast get() = autoDelay > 0 && autoSteps > 0

    override fun auto(view: View, tap: () -> Unit) {
        if (autoDelay <= 0 || autoSteps <= 0) return
        autoSteps--
        if (autoSteps <= 0) return    // 停在這一個事件（截圖用）
        view.postDelayed({ if (view.isAttachedToWindow) tap() }, autoDelay)
    }

    override fun autoAnswer(options: List<String>?): Int = autoAnswers.removeFirstOrNull()
        ?: options?.indexOfFirst { "不用" in it }?.takeIf { it >= 0 }?.plus(1) ?: 1

    // ---------- 共用 ----------

    private fun showCovering(v: View) {
        covering = v
        addContentView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        v.isClickable = true
    }

    private fun uncover() {
        covering?.let { (it.parent as? ViewGroup)?.removeView(it) }
        covering = null
    }

    @Deprecated("Activity 的舊 API，這個專案沒有用 AndroidX Activity")
    override fun onBackPressed() {
        if (covering != null) { uncover(); return }
        AlertDialog.Builder(this).setMessage("回到標題？沒有存檔的進度會消失。")
            .setPositiveButton("回到標題") { _, _ -> finish() }.setNegativeButton("繼續遊戲", null).show()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdown()
    }

    private fun label(s: String, size: Float) = TextView(this).apply {
        text = s
        textSize = size
        setTextColor(Color.rgb(255, 220, 120))
    }

    private fun button(s: String, onClick: () -> Unit) = Button(this).apply {
        text = s
        textSize = 18f
        setOnClickListener { onClick() }
    }

    private fun message(s: String) = TextView(this).apply {
        text = s
        setTextColor(Color.WHITE)
        setBackgroundColor(Color.BLACK)
    }

    companion object {
        const val EXTRA_SAVE = "save"
    }
}
