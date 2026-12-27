package ccz.story

import ccz.battle.BattleSession
import ccz.battle.Deployment
import ccz.battle.Effects
import ccz.battle.Rng
import ccz.data.Characters
import ccz.data.DataOps
import ccz.data.ModLibrary
import ccz.data.ClassTables
import ccz.data.Equipment
import ccz.data.GameData
import ccz.data.Join
import ccz.data.NewGame
import ccz.data.Stats
import ccz.io.GameFiles
import ccz.script.Attributes
import ccz.script.Eex
import ccz.script.EngineMemory
import ccz.script.Instr
import ccz.script.ScriptEvent
import ccz.script.ScriptHost
import ccz.script.ScriptVM
import ccz.text.Zh

/** 劇情串接的事件。 */
sealed interface StoryEvent {
    /** 載入了下一個劇本（原版 0x417EEA）：R_nnn（城內）或 S_nnn（戰場）。 */
    data class Script(val counter: Int, val name: String) : StoryEvent

    /** 劇本要畫面處理的事件（對話、選擇、回合流程…）。 */
    data class Show(val event: ScriptEvent) : StoryEvent

    /**
     * 城內：沒有成立的事件，等玩家（原版主迴圈反覆 0x4180C1）。[clickable] = 這個 scene 的 0x2D 武将点击测试 列出的武將
     * （呼叫 [StorySession.click]）；[canSortie] = 0x28／0x06 打開了營帳的出陣按鈕（呼叫 [StorySession.pressSortie]）。
     */
    data class CityIdle(val clickable: List<Int>, val canSortie: Boolean) : StoryEvent

    /** 戰敗（0x0E 或回合用完；原版 0x42C09E「再玩一次嗎？」）。 */
    data object GameOver : StoryEvent

    /** 沒有下一個劇本檔了。 */
    data object End : StoryEvent
}

/**
 * 從新遊戲開始串接劇本（docs/script.md「劇情流程」）：關卡計數 [0x4B0776] 偶數跑 R 劇本、奇數進戰場（[BattleSession]），
 * 劇本跑完 +1。整個遊戲共用一份 [EngineMemory]，入隊、變數、旗標都留著。
 * 用法：反覆 next()；Choice／YesNo 用 [answer]，CityIdle 用 [click]／[pressSortie]，PlayerPhase 照 [BattleSession] 操作 [battle]。
 * next() 回傳 null = 等戰場上的玩家操作（[BattleSession.endPlayerPhase]），或遊戲已經結束。
 */
class StorySession(
    private val files: GameFiles,
    val data: GameData,
    val tables: ClassTables,
    val mem: EngineMemory = EngineMemory(files.bytes("Ekd5.exe")),
) : ScriptHost {
    /** 目前的戰場（奇數關）。 */
    var battle: BattleSession? = null
        private set
    /** 目前的劇本 VM（城內或戰場）。 */
    lateinit var vm: ScriptVM
        private set
    val counter: Int get() = mem.u16(ScriptVM.STAGE)

    /** 認得但還沒移植的原版行為（所有劇本累計）。 */
    val gaps = HashMap<String, Int>()
    /** 不認得的指令（opcode → 次數）。 */
    val unknown = HashMap<Int, Int>()

    private enum class State { LOAD, CITY, BATTLE, AFTER_BATTLE, OVER }
    private var state = State.LOAD
    private var loaded = false
    /** 玩家點的武將（原版 VM 結果欄位 1）。 */
    private var clicked: Int? = null
    private var clickUsed = false
    private var sortieButton = false
    private var sortie: List<Int> = emptyList()
    private var script = ByteArray(0)
    /** 沒有玩家輸入時連續選了幾次事件（條件一直成立的 section 原版會一直重跑，這裡最多 section 數次）。 */
    private var autoRuns = 0
    private var autoScene = -1

    private val rawCharacters: ByteArray by lazy { files.archive("Data.e5")[0] }
    private val nameIndex: Map<String, Int> by lazy {
        val m = HashMap<String, Int>()
        for (c in data.characters) {
            if (c.name.isBlank()) continue
            m.putIfAbsent(c.name, c.id)
            m.putIfAbsent(Zh.toTraditional(c.name), c.id)
        }
        m
    }

    init {
        if (mem.u32(Characters.PTR) != Characters.ARRAY) NewGame.init(mem, files)
    }

    private fun gap(s: String) { gaps.merge(s, 1, Int::plus) }

    fun next(): StoryEvent? {
        while (true) {
            when (state) {
                State.LOAD -> return load()
                State.CITY -> return city() ?: continue
                State.BATTLE -> {
                    val b = battle!!
                    val e = b.next()
                    if (e == null) {
                        if (b.flow != null) return null
                        if (b.field == null) { gap("戰場劇本沒有開戰（0x27 模式 3）"); state = State.AFTER_BATTLE; continue }
                        b.startTurns()
                        continue
                    }
                    if (e is ScriptEvent.BattleEnd) {
                        // +1 = 2 → 0x44EBE8 戰後劇情；其他（3 = 敗北、回合用完）遊戲結束
                        if (e.result == 2) state = State.AFTER_BATTLE
                        else { if (e.result != 3) gap("戰場物件 +1 = ${e.result}"); state = State.OVER; return StoryEvent.GameOver }
                    }
                    return StoryEvent.Show(e)
                }
                State.AFTER_BATTLE -> return afterBattle() ?: continue
                State.OVER -> return null
            }
        }
    }

    /** 0x417EEA：依關卡計數載入劇本。 */
    private fun load(): StoryEvent {
        collect()
        val n = counter / 2
        val battleStage = counter % 2 == 1
        val name = "%s_%03d".format(if (battleStage) "S" else "R", n)
        if (files.list("RS").none { it.equals("rs/$name.eex", ignoreCase = true) }) {
            state = State.OVER
            return StoryEvent.End
        }
        clicked = null
        clickUsed = false
        autoRuns = 0
        autoScene = -1
        sortieButton = false
        if (battleStage) {
            val roster = Deployment.roster(mem).ifEmpty { sortie }.ifEmpty { listOf(0) }
            val b = BattleSession(files, data, tables, n, mem, sortie = roster)
            battle = b
            vm = b.vm
            state = State.BATTLE
        } else {
            battle = null
            script = files.bytes("RS/$name.eex")
            vm = ScriptVM(script, mem, this)
            state = State.CITY
        }
        loaded = true
        return StoryEvent.Script(counter, name)
    }

    /** 收掉前一個劇本 VM 記的缺口。 */
    private fun collect() {
        if (!loaded) return
        vm.gaps.forEach { (k, v) -> gaps.merge(k, v, Int::plus) }
        vm.unknown.forEach { (k, v) -> unknown.merge(k, v, Int::plus) }
        loaded = false
    }

    /** 0x41811F：劇本跑完，計數 +1。 */
    private fun scriptDone() {
        mem.setU16(ScriptVM.STAGE, ((counter + 1) and 0xffff).toLong())
        state = State.LOAD
    }

    /** 城內的主迴圈（0x42C228 → 0x4180C1）。回傳 null = 狀態改了，再跑一次。 */
    private fun city(): StoryEvent? {
        while (true) {
            vm.next()?.let { return StoryEvent.Show(it) }
            if (vm.scriptEnded) { scriptDone(); return null }
            val sections = vm.sections(vm.scene).size
            if (vm.scene != autoScene) { autoScene = vm.scene; autoRuns = 0 }
            // 點擊只用一次：選到的事件跑完就清掉（推測；原版什麼時候清結果欄位還沒讀）
            if (clickUsed) { clicked = null; clickUsed = false }
            val sel = if (autoRuns <= sections) vm.selectEvent(vm.scene) else null
            if (autoRuns > sections) gap("城內事件沒有玩家輸入也一直成立（原版會反覆執行）")
            if (sel == null) {
                clicked = null
                autoRuns = 0
                val idle = StoryEvent.CityIdle(clickTargets(vm.scene), sortieButton)
                if (idle.clickable.isEmpty() && !idle.canSortie) gap("城內沒有可以做的事（自由走動 0x40DFBA 未移植？）")
                return idle
            }
            autoRuns++
            if (clicked != null) clickUsed = true
            vm.startEvent(vm.scene, sel)
        }
    }

    /**
     * 0x44EBE8（戰場 +1 = 2）：反覆 0x4180C1 直到這個 S 劇本跑完（scene 2 的戰後劇情在這裡執行）。
     * 之後原版還有 35 次的單位處理（用途沒讀），再 0x4180C1 開始下一個劇本。
     */
    private fun afterBattle(): StoryEvent? {
        val v = vm
        while (true) {
            v.next()?.let { return StoryEvent.Show(it) }
            if (v.scriptEnded) break
            val sel = v.selectEvent(v.scene)
            if (sel == null) { gap("戰後沒有成立的事件（原版會一直等）"); break }
            if (autoScene != v.scene) { autoScene = v.scene; autoRuns = 0 }
            if (++autoRuns > v.sections(v.scene).size) { gap("戰後事件一直成立"); break }
            v.startEvent(v.scene, sel)
        }
        gap("0x44EBE8 戰後的單位處理")
        scriptDone()
        return null
    }

    /** 這個 scene 各 section 開頭的 0x2D 條件列出的武將。 */
    private fun clickTargets(scene: Int): List<Int> = vm.sections(scene).mapNotNull { r ->
        var p = r.first
        var who: Int? = null
        while (p <= r.last && vm.u16(p) != 0 && vm.u16(p) != 1) {
            val (ins, after) = Eex.decode(script, p)
            if (ins.op == 0x2D) who = ins.params[0].value
            p = after
        }
        who
    }.distinct()

    fun answer(value: Int) = vm.answer(value)

    /** 玩家點了城內的人物（[StoryEvent.CityIdle] 之後）。 */
    fun click(character: Int) {
        clicked = character
        clickUsed = false
        autoRuns = 0
    }

    /**
     * 玩家按出陣按鈕（0x4196F8 → 0x418597(1)）：[chosen] = 出陣選擇畫面選的武將（人數上限、強制出場照原版處理），
     * 寫出戰名單，[0x4AE4C0] = 1 讓 0x07 出战测试 成立。
     */
    fun pressSortie(chosen: List<Int>) {
        if (!sortieButton) return
        sortie = chosen
        Deployment.sortieScreen(mem, chosen, button = true)
        mem.setU32(ScriptVM.SORTIE_PRESSED, 1)
        autoRuns = 0
    }

    // ---- 城內劇本的宿主 ----

    override fun test(ins: Instr, vm: ScriptVM): Boolean {
        val p = ins.params.map { it.value }
        return when (ins.op) {
            // 0x2D 武将点击测试（0x41391A）：玩家點的武將 == 參數
            0x2D -> clicked != null && clicked == (p[0] and 0xffff)
            0x36 -> statusTest(p[0] and 0xffff, p[1] and 0xff, p[2].toLong() and 0xffffffffL, p[3] and 0xff)
            // 0x6E 概率测试（0x41741E）
            0x6E -> Rng(mem).chance(if ((p[0] and 0xff) < 100) p[0] and 0xff else 100)
            else -> { vm.gaps.merge("城內的條件 %02x".format(ins.op), 1, Int::plus); false }
        }
    }

    /** 0x36 在城內（0x4112FA 的非戰場路徑）：能力項目或裝備；目前 HP/MP（7/8）要戰場單位，城內沒有。 */
    private fun statusTest(who: Int, item: Int, value: Long, cmp: Int): Boolean {
        if (who == 0xFFFF || who > 0x400) return false
        if (item == 7 || item == 8) return false
        if (item == 15) {
            val c = Characters.addr(mem, who)
            val has = (0 until 3).any { mem.u8(c + 0x2E + 3 * it).toLong() == value }
            if (has) mem.setU32(0x505F90L, who.toLong())
            return has
        }
        val x = Stats.get(mem, who, item) and 0xffffffffL
        return when (cmp) { 0 -> x >= value; 1 -> x < value; else -> x == value }
    }

    override fun exec(ins: Instr, vm: ScriptVM): Boolean {
        val p = ins.params.map { it.value }
        when (ins.op) {
            // 0x27 背景显示（0x413D13 → 0x428346）：寫遊戲狀態。城內模式 0–2；畫面之後做
            0x27 -> ins.param(0x2D)?.value?.let {
                if (it == 3) vm.gaps.merge("R 劇本裡的 0x27 模式 3", 1, Int::plus) else mem.setU8(Effects.GAME_MODE, it)
            }
            0x3B -> Join.join(mem, rawCharacters, p[0], p[1], p[2]) { vm.gaps.merge(it, 1, Int::plus) }
            0x35 -> mem.setU16(Attributes.FACES + 0x800 + 2L * p[0], p[1].toLong() and 0xffff) // 0x411F2D：R 形象表
            0x3E -> Join.equip(mem, p) { vm.gaps.merge(it, 1, Int::plus) }
            0x6F -> Join.discard(mem, p[0] and 0xffff) { vm.gaps.merge(it, 1, Int::plus) }
            // 0x72 信息传送：MOD 的擴充函式庫（跳轉表 0x47D8DF，例如改武將成長）
            0x72 -> ModLibrary.call(mem, p[0], vm.script, ins.pos + ModLibrary.STRING_AT, null) { vm.gaps.merge(it, 1, Int::plus) }
            0x59 -> DataOps.loot(mem, p.toIntArray()) { vm.gaps.merge(it, 1, Int::plus) }
            0x3D -> DataOps.getItem(mem, p.toIntArray()) { vm.gaps.merge(it, 1, Int::plus) }
            0x3A -> DataOps.money(mem, p.toIntArray())
            0x39 -> DataOps.levelUp(mem, p[0] and 0xffff, p[1], false) { vm.gaps.merge(it, 1, Int::plus) }
            // 0x4B 我军出场设定（0x415E33，城內與戰場同一段）
            0x4B -> {
                val ints = ins.params.filter { it.type == 0x04 }
                Deployment.placePlayer(mem, ints[0].value, ints[1].value, ints[2].value, ins.param(0x2B)!!.value, ins.param(0x26)?.value ?: 0xFFFF)
            }
            // 0x06 我军出场限制（0x415B4F）：(旗標, 上限, 強制 × 5, 排除 × 5)
            0x06 -> {
                Deployment.appendLists(mem, p.subList(2, 7), p.subList(7, 12))
                sortieButton = p[0] != 0
                if (sortieButton) {
                    mem.setU8(Deployment.SORTIE_MAX, (if (p[1] == 0) 1 else p[1]) and 0xff)
                    mem.setU8(0x501FFFL, 1)
                } else {
                    mem.setU8(Deployment.SORTIE_MAX, 1)
                    Deployment.resetSortieLists(mem)
                }
            }
            // 0x08 菜单处理（0x41196C）
            0x08 -> mem.setU8(0x4B0780L, p[0] and 0xff)
            0x52 -> if (p[0] < 0x400) {
                mem.setU8(Characters.addr(mem, p[0]) + 0x2B, p[1] and 0xff)
                Equipment.checkAfterClassChange(mem, p[0])
                if (mem.u8(EngineMemory.INT_VARS + 4L * 4081) != 0) Stats.recompute(mem, p[0], rawCharacters)
            }
            // 0x28 自由R启动指令（0x406FD9）：≠ 0 顯示營帳按鈕（含出陣，推測）、開始自由走動；0 收起。走動本身（0x40DFBA）沒移植
            0x28 -> {
                sortieButton = p[0] != 0
                if (p[0] != 0) vm.gaps.merge("0x28 自由走動（0x40DFBA）", 1, Int::plus)
            }
            // 只影響畫面、聲音
            0x09, 0x1C, 0x1D, 0x1E, 0x22, 0x23, 0x29, 0x2A, 0x2B, 0x2C, 0x2F, 0x30, 0x31, 0x32, 0x33, 0x34 -> {}
            else -> return false
        }
        return true
    }

    override fun characterByName(name: String): Int? = nameIndex[name] ?: nameIndex[Zh.toTraditional(name)]

    /** 對話頭像在 Face.e5 的索引（原版 0x40765C），同 [BattleSession.face]。 */
    fun face(character: Int): Int {
        val v = mem.u16(Attributes.FACES + 2L * (character and 0xFFF))
        return if (v == 0) 0 else v + 7
    }
}
