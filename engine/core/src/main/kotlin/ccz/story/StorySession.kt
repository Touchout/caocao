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
import ccz.save.SaveFile
import ccz.script.Attributes
import ccz.script.Eex
import ccz.script.EngineMemory
import ccz.script.Instr
import ccz.script.ScriptEvent
import ccz.script.ScriptHost
import ccz.script.ScriptVM
import ccz.script.Walk
import ccz.text.Zh

/** 劇情串接的事件。 */
sealed interface StoryEvent {
    /** 載入了下一個劇本（原版 0x417EEA）：R_nnn（城內）或 S_nnn（戰場）。 */
    data class Script(val counter: Int, val name: String) : StoryEvent

    /** 劇本要畫面處理的事件（對話、選擇、回合流程…）。 */
    data class Show(val event: ScriptEvent) : StoryEvent

    /**
     * 城內：沒有成立的事件，等玩家（原版主迴圈反覆 0x4180C1）。[clickable] = 場上所有人物（[0x4B0780] = 0 時是空的；
     * 呼叫 [StorySession.click]，沒有對應事件的就沒反應）；[camp] = 能按的營帳按鈕（出陣：[StorySession.pressSortie]）。
     */
    data class CityIdle(val clickable: List<Int>, val camp: Set<CampButton>) : StoryEvent {
        val canSortie: Boolean get() = CampButton.SORTIE in camp
    }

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
    /** 城內場景（背景、人物、按鈕）。 */
    val city = CityState(mem)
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
    /** 點人物後要轉回原朝向的人（0x478CDC）。 */
    private var turned: Pair<Int, Int>? = null
    private val walks = ArrayList<Walk>()
    private val cityEvents = ArrayList<ScriptEvent>()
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

    /** 讀檔後第一個要回傳的事件。 */
    private var pendingLoad: StoryEvent? = null

    fun next(): StoryEvent? {
        pendingLoad?.let { pendingLoad = null; return it }
        while (true) {
            when (state) {
                State.LOAD -> return load()
                State.CITY -> return cityStep() ?: continue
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

    // ---- 存檔／讀檔 ----

    /** 可以存檔：城內等玩家（[StoryEvent.CityIdle]）或戰場上我軍操作中。 */
    val canSave: Boolean
        get() = when (state) {
            State.CITY -> loaded && vm.idle
            State.BATTLE -> battle?.let { it.playerPhase && it.vm.idle } == true
            else -> false
        }

    /**
     * 產生原版格式的存檔（0x40531A）；不能存時回傳 null。[time]：SYSTEMTIME 8 個 word（見 [SaveFile.write]）。
     */
    fun save(time: IntArray? = null): ByteArray? {
        if (!canSave) return null
        vm.saveState()
        return SaveFile.write(mem, battle?.field?.occupant, time)
    }

    /** 讀檔後接著跑（0x42BF8A：依關卡計數 0x417EEA 載入劇本，不重跑，回主迴圈）。 */
    private fun resume(save: SaveFile.Loaded) {
        val n = counter / 2
        val battleStage = counter % 2 == 1
        require(battleStage == save.battle) { "存檔的關卡計數 $counter 跟遊戲狀態對不上" }
        val name = "%s_%03d".format(if (battleStage) "S" else "R", n)
        sortie = Deployment.roster(mem)
        if (battleStage) {
            city.resetCamp()
            val b = BattleSession(files, data, tables, n, mem, sortie = sortie, resume = save.occupancy!!)
            battle = b
            vm = b.vm
            state = State.BATTLE
        } else {
            script = files.bytes("RS/$name.eex")
            vm = ScriptVM(script, mem, this)
            vm.restoreState()
            city.afterLoad()
            state = State.CITY
        }
        loaded = true
        pendingLoad = StoryEvent.Script(counter, name)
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
        turned = null
        walks.clear()
        if (battleStage) {
            city.resetCamp()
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

    private fun turnBack() {
        turned?.let { (who, dir) -> city.restoreDir(who, dir) }
        turned = null
    }

    /** 城內的主迴圈（0x42C228 → 0x4180C1）。回傳 null = 狀態改了，再跑一次。 */
    private fun cityStep(): StoryEvent? {
        while (true) {
            vm.next()?.let { return StoryEvent.Show(it) }
            if (vm.scriptEnded) { scriptDone(); return null }
            turnBack()
            val sections = vm.sections(vm.scene).size
            if (vm.scene != autoScene) { autoScene = vm.scene; autoRuns = 0 }
            // 點擊只用一次：選到的事件跑完就清掉（推測；原版什麼時候清結果欄位還沒讀）
            if (clickUsed) { clicked = null; clickUsed = false }
            val sel = if (autoRuns <= sections) vm.selectEvent(vm.scene) else null
            if (autoRuns > sections) gap("城內事件沒有玩家輸入也一直成立（原版會反覆執行）")
            if (sel == null) {
                clicked = null
                autoRuns = 0
                city.settle()
                val clickable = if (city.menuEnabled) city.actors.map { it.who } else emptyList()
                val idle = StoryEvent.CityIdle(clickable, city.camp)
                if (idle.clickable.isEmpty() && idle.camp.isEmpty()) gap("城內沒有可以做的事")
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

    fun answer(value: Int) = vm.answer(value)

    /**
     * 玩家點了城內的人物（[StoryEvent.CityIdle] 之後）。[0x4B0780] = 0 時不接受（原版 0x42990B）。
     * 主角與被點的人面向彼此，事件選到、跑到第一個暫停點後轉回原朝向。
     */
    fun click(character: Int) {
        if (!city.menuEnabled || city.actor(character) == null) return
        city.faceEachOther(character)?.let { turned = character to it }
        clicked = character
        clickUsed = false
        autoRuns = 0
    }

    /**
     * 玩家按了營帳的出陣按鈕（0x4196F8 → 0x418597(1)）：回傳出陣畫面要顯示的內容（不能按時回傳 null）。
     * 不用選（[Deployment.Sortie.needsChoice] = false）時也要呼叫 [pressSortie]（傳空名單）確定。
     */
    fun sortiePlan(): Deployment.Sortie? =
        if (CampButton.SORTIE in city.camp) Deployment.sortiePlan(mem, button = true) else null

    /** 出陣畫面按確定：[chosen] = 從 candidates 選的武將。寫出戰名單，[0x4AE4C0] = 1 讓 0x07 出战测试 成立。 */
    fun pressSortie(chosen: List<Int>) {
        val plan = sortiePlan() ?: return
        Deployment.sortieCommit(mem, plan, chosen)
        sortie = Deployment.roster(mem)
        mem.setU32(ScriptVM.SORTIE_PRESSED, 1)
        // 0x419808：選好後收起按鈕、[0x4B0780] = 0
        city.campShown = false
        mem.setU8(CityState.MENU, 0)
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
            // 0x27 背景显示（0x413D13 → 0x428346）：(模式, p1, p2, p3, p4) → [0x4AC63C] 模式、[0x4AC63D] 圖號
            0x27 -> if (p[0] == 3) vm.gaps.merge("R 劇本裡的 0x27 模式 3", 1, Int::plus) else {
                mem.setU8(Effects.GAME_MODE, p[0])
                mem.setU8(Effects.GAME_MODE + 1, background(p) and 0xff)
                city.blackout = false // 推測：換背景就不再是黑幕
                cityEvents += ScriptEvent.Background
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
                city.campCreated = p[0] != 0
                city.campShown = p[0] != 0
                if (p[0] != 0) {
                    mem.setU8(Deployment.SORTIE_MAX, (if (p[1] == 0) 1 else p[1]) and 0xff)
                    mem.setU8(CityState.CAMP_ALLOWED, 1)
                } else {
                    mem.setU8(Deployment.SORTIE_MAX, 1)
                    Deployment.resetSortieLists(mem)
                }
            }
            // 0x08 菜单处理（0x41431D → 0x41196C，≠ 0 時 0x411991 把按鈕叫出來）
            0x08 -> {
                mem.setU8(CityState.MENU, p[0] and 0xff)
                if (p[0] != 0 && city.campCreated && mem.u8(CityState.CAMP_ALLOWED) != 0) city.campShown = true
            }
            0x52 -> if (p[0] < 0x400) {
                mem.setU8(Characters.addr(mem, p[0]) + 0x2B, p[1] and 0xff)
                Equipment.checkAfterClassChange(mem, p[0])
                if (mem.u8(EngineMemory.INT_VARS + 4L * 4081) != 0) Stats.recompute(mem, p[0], rawCharacters)
            }
            // 0x28 自由R启动指令（0x406FD9）：≠ 0 → [0x501FFF] = 0、0x419959(1) 只建立不顯示（之後 08 1 也不顯示）；
            // 0 → 0x429CAB 收起。自由走動（主控武將點地板）6.6 用不到
            0x28 -> if (p[0] != 0) {
                mem.setU8(CityState.CAMP_ALLOWED, 0)
                city.campCreated = true
            } else city.campShown = false
            // 0x30 武将出现（武將, x, y, 朝向, 動作）
            0x30 -> { city.appear(p[0], p[1], p[2], p[3], p[4] and 0xffff); cityEvents += ScriptEvent.ActorsChanged }
            // 0x31 武将消失（模式, 武將, …）：城內只看武將
            0x31 -> { city.disappear(p[1]); cityEvents += ScriptEvent.ActorsChanged }
            // 0x33 武将转向（武將, 動作, 朝向）、0x34 武将动作（武將, 動作）
            0x33 -> { city.pose(p[0], p[1], p[2]); cityEvents += ScriptEvent.ActorsChanged }
            0x34 -> { city.pose(p[0], p[1], 0xFFFF); cityEvents += ScriptEvent.ActorsChanged }
            0x2F -> { city.clear(); cityEvents += ScriptEvent.ActorsChanged }
            // 0x32 武将移动（模式, 武將, n, x, y, 朝向）：下一條也是 0x32 就不停（一起走），並照 0x413464 把 [0x4B0780] 清 0
            0x32 -> {
                val who = p[1] and 0xFFF
                city.walkTo(who, p[3], p[4], p[5])?.let { (x, y) ->
                    walks += Walk(who, x, y, p[3], p[4], city.actor(who)!!.dir)
                }
                if (vm.peekOp() == 0x32) mem.setU8(CityState.MENU, 0)
                else if (walks.isNotEmpty()) {
                    turnBack()
                    cityEvents += ScriptEvent.ActorsWalk(walks.toList())
                    walks.clear()
                }
            }
            // 0x1D 调色板（0x413EC7）：畫面轉黑；模式 2 時同時清掉人物
            0x1D -> {
                if (mem.u8(Effects.GAME_MODE) == 2) city.clear()
                city.blackout = true
                cityEvents += ScriptEvent.Blackout
            }
            0x1C -> { city.blackout = false; cityEvents += ScriptEvent.Refresh }
            0x1E -> { turnBack(); cityEvents += ScriptEvent.Yield }
            0x09 -> cityEvents += ScriptEvent.Delay(p[0] * 100)
            0x23 -> cityEvents += ScriptEvent.Sound(p[0], p[1])
            0x29, 0x2A -> {
                city.mapHeads[p[0]] = p[1] to p[2]
                cityEvents += ScriptEvent.MapHead(p[0], p[1], p[2], true)
            }
            0x2B -> { city.mapHeads.remove(p[0]); cityEvents += ScriptEvent.MapHead(p[0], 0, 0, false) }
            0x2C -> cityEvents += ScriptEvent.MapText(ins.params[0].text!!, p[1], p[2], p[3])
            // 0x22 動畫（R 劇本只出現 1 次，沒讀）
            0x22 -> vm.gaps.merge("0x22 动画（0x42C3C7）", 1, Int::plus)
            else -> return false
        }
        return true
    }

    override fun drainEvents(): List<ScriptEvent> = cityEvents.toList().also { cityEvents.clear() }

    /** 0x413D13 模式 0–2 的圖號。 */
    private fun background(p: List<Int>): Int {
        val (p1, p2, p3) = Triple(p[1] and 0xffff, p[2], p[3] and 0xffff)
        return when (p[0]) {
            0 -> if (p1 == 0xFFFF) 0 else p1
            1 -> when {
                p2 == 0 -> 0x72
                p1 != 0xFFFF -> p1
                p3 == 0xFFFF -> 0x72
                else -> p3 + 0x28
            }
            else -> if (p3 == 0xFFFF) 0 else p3
        }
    }

    override fun characterByName(name: String): Int? = nameIndex[name] ?: nameIndex[Zh.toTraditional(name)]

    companion object {
        /**
         * 讀原版格式的存檔（0x41888D）接著玩。[settings]：系統檔 SV\SV.E5S（可省略）。
         * 第一次 [next] 回傳 [StoryEvent.Script]；之後城內直接是目前的 [city]、戰場是我軍操作。
         */
        fun load(files: GameFiles, data: GameData, tables: ClassTables, bytes: ByteArray, settings: ByteArray? = null): StorySession {
            val mem = EngineMemory(files.bytes("Ekd5.exe"))
            NewGame.init(mem, files)
            val loaded = SaveFile.read(bytes, mem, settings, files.archive("Data.e5")[0])
            return StorySession(files, data, tables, mem).also { it.resume(loaded) }
        }
    }

    /** 對話頭像在 Face.e5 的索引（原版 0x40765C），同 [BattleSession.face]。 */
    fun face(character: Int): Int {
        val v = mem.u16(Attributes.FACES + 2L * (character and 0xFFF))
        return if (v == 0) 0 else v + 7
    }
}
