package ccz.script

import ccz.data.ModLibrary
import ccz.data.Stats

/** 劇本執行時需要畫面處理的事件。 */
sealed interface ScriptEvent {
    /** 對話：speaker 是武將編號（找不到時為 null，只有名字）。 */
    data class Dialogue(val speaker: Int?, val name: String, val text: String) : ScriptEvent

    /** 旁白、信息、場所名、章名、勝利條件等純文字。 */
    data class Message(val text: String, val kind: Int) : ScriptEvent

    /** 選擇題（0x12 选择框）：回答選項編號（從 1 起）。 */
    data class Choice(val speaker: Int?, val options: List<String>) : ScriptEvent

    /** 是非題（0x04 询问测试）：回答 1 = 是、0 = 否。 */
    data class YesNo(val param: Int) : ScriptEvent

    /**
     * 武將移動了（0x32 武将移动、電腦方行動），畫面可以播走路動畫；狀態已經更新。
     * [path] = 走過的格（x | y << 8，含起點），沒有時畫面自己畫直線。
     */
    data class Moved(val character: Int, val fromX: Int, val fromY: Int, val toX: Int, val toY: Int,
                     val path: List<Int> = emptyList()) : ScriptEvent

    /**
     * 攻擊或策略的結果（電腦方行動、之後的玩家操作）：狀態已經更新，畫面顯示傷害／回復數字。
     * [strategy] 0xFF = 物理攻擊；[strategyName] 原始資料的名稱（GBK 解碼，顯示前轉繁體）。
     */
    data class Combat(val attacker: Int, val strategy: Int, val strategyName: String, val hits: List<CombatHit>,
                      /** 依序的演出明細（每一擊、策略效果、升級、撤退）。 */
                      val cues: List<ccz.battle.BattleCue> = emptyList()) : ScriptEvent

    /** 攻擊／策略以外的演出（劇本的消失、撤退）。狀態已經更新。 */
    data class Animate(val cues: List<ccz.battle.BattleCue>) : ScriptEvent

    /** 回合／階段開始的提示（原版 0x44AC28）：turn 從 1 起，side 0 = 我軍、2 = 敵軍。 */
    data class TurnStart(val turn: Int, val side: Int, val last: Boolean = false) : ScriptEvent

    /** 輪到玩家操作（原版 0x44E0D9）：操作完呼叫 BattleSession.endPlayerPhase，每個單位行動後呼叫 afterAction。 */
    data object PlayerPhase : ScriptEvent

    /** 戰鬥結束：result 是戰場物件 +1（2 = 0x49 战斗结束，通常是勝利；3 = 失敗或回合用完）。 */
    data class BattleEnd(val result: Int) : ScriptEvent

    // ---- 城內場景（狀態在 StorySession.city，事件只說明變化與等待）----

    /** 0x27 背景显示（模式 0–2）：背景換了（city.background）。 */
    data object Background : ScriptEvent

    /** 0x1C 绘图：畫面重畫，模式 0／1 用轉場效果（樣式未查）。 */
    data object Refresh : ScriptEvent

    /** 0x1D 调色板：畫面轉黑（模式 2 時人物已清掉）。 */
    data object Blackout : ScriptEvent

    /** 0x30／0x31／0x33／0x34／0x2F：人物變了，重畫即可（不用等）。 */
    data object ActorsChanged : ScriptEvent

    /** 0x32 一起走（連續的合併成一個）：UI 播完走路動畫才呼叫 next()。終點狀態已經更新。 */
    data class ActorsWalk(val walks: List<Walk>) : ScriptEvent

    /** 0x1E 武将重绘：讓出一個畫面。 */
    data object Yield : ScriptEvent

    /** 0x09 延时。 */
    data class Delay(val ms: Int) : ScriptEvent

    /** 0x29／0x2A／0x2B：大地圖頭像出現／移動／移除（x、y 是背景像素；移除時為 0）。 */
    data class MapHead(val character: Int, val x: Int, val y: Int, val visible: Boolean) : ScriptEvent

    /** 0x2C 地图文字显示。 */
    data class MapText(val text: String, val x: Int, val y: Int, val style: Int) : ScriptEvent

    /** 0x24：播第 [track] 軌（原版音軌 = 值 + 2）；null = 停。 */
    data class Music(val track: Int?) : ScriptEvent

    /** 0x23 音效。 */
    data class Sound(val id: Int, val arg: Int) : ScriptEvent
}

/** 一個人物的走路（起點 → 終點，到了轉成 [dir]）。 */
data class Walk(val character: Int, val fromX: Int, val fromY: Int, val toX: Int, val toY: Int, val dir: Int)

/** 一個單位在這次攻擊裡的變化：HP／MP 前後、是否撤退（HP 0 → 0x40502B 從地圖移除）。 */
data class CombatHit(val character: Int, val x: Int, val y: Int, val hpBefore: Long, val hpAfter: Long,
                     val mpBefore: Long, val mpAfter: Long, val defeated: Boolean)

/**
 * 歷史情報的一條：mode 是寫入時變數 4071 的值（格式，1–3），text 開頭的數字是排序用的序號。
 */
data class GuideEntry(val mode: Int, val text: String) {
    /** 開頭的序號；沒有時排最後。 */
    val order: Int get() = text.takeWhile { it.isDigit() }.toIntOrNull() ?: Int.MAX_VALUE

    /** 去掉序號後的內容。 */
    val body: String get() = text.dropWhile { it.isDigit() }
}

/** 軌跡比對（docs/methodology.md 方法 2）：每執行一條指令回報一筆。 */
data class TraceRecord(
    val pos: Int,
    val op: Int,
    /** 條件指令的結果；不是條件指令時為 null。 */
    val test: Boolean?,
    val events: List<ScriptEvent>,
    val guide: List<GuideEntry>,
)

/** 劇本裡跟戰場／城內狀態有關的指令由宿主處理。 */
interface ScriptHost {
    /** 有副作用的指令（配置、地圖、形象…）。回傳 false 表示不認得（VM 會記錄下來）。 */
    fun exec(ins: Instr, vm: ScriptVM): Boolean = false

    /** 跟戰場狀態有關的條件（回合、行動方、單位狀態、勝敗…）。 */
    fun test(ins: Instr, vm: ScriptVM): Boolean = false

    /** 0x78 整型变量赋值 寫了武將屬性之後通知宿主（屬性存在 EngineMemory，見 Attributes）。 */
    fun attrWritten(character: Int, attr: Int) {}

    /** 對話裡用名字指定說話者（"&吕布"）時，換成武將編號。 */
    fun characterByName(name: String): Int? = null

    /** 宿主要讓畫面顯示的事件（例如武將移動），VM 會依序交出去。 */
    fun drainEvents(): List<ScriptEvent> = emptyList()
}

/**
 * EEX 直譯器：照原版在位元組串流上執行（語意見 docs/script.md）。
 * 用法：start(scene) 後反覆呼叫 next()，拿到事件就交給畫面；選擇題用 answer() 回答後再 next()。
 * next() 回傳 null 表示 scene 跑完。
 */
class ScriptVM(private val data: ByteArray, val mem: EngineMemory, private val host: ScriptHost) {
    private class Frame(val start: Int, val end: Int) {
        var cond = true
        var lastSub = true
        /** 這一層區塊執行過 0x0D 结束Scene／0x11 剧本跳转（原版 0x4105FF 的區域變數，區塊結尾才處理）。 */
        var endScene = false
        var jumped = false
    }

    /** 目前的 scene（原版 VM+4）：區塊結尾的規則（0x410738）會讓它 +1。 */
    var scene = 0
        private set

    /** 劇本跑完了（原版 0x4180C1 回傳 4）：宿主要把關卡計數 +1、載入下一個劇本。 */
    var scriptEnded = false
        private set

    private val frames = ArrayDeque<Frame>()
    private val pending = ArrayDeque<ScriptEvent>()
    private var pc = 0
    private var sectionsLeft = ArrayDeque<IntRange>()
    private var answer: Int? = null
    private var selection = 0
    private var finished = true
    /** 「歷史情報」：0x16 在變數 4071 ≠ 0 時寫進來的攻略條目（玩家從選單打開看）。 */
    val guide = ArrayList<GuideEntry>()

    /** 0x19 胜利条件 設定的文字。 */
    var victoryText = ""
        private set

    /** 設定後每執行一條指令就回報（軌跡比對用）。 */
    var trace: ((TraceRecord) -> Unit)? = null

    /** 不認得的指令（opcode → 次數），除錯用。 */
    val unknown = HashMap<Int, Int>()

    /** 認得但還沒移植的原版行為（說明 → 次數），除錯用。 */
    val gaps = HashMap<String, Int>()

    /** 下一個要執行的 opcode（原版 0x40FC16(0) 偷看串流；0x32 用它決定要不要等走完）。 */
    fun peekOp(): Int = if (pc + 1 < data.size) u16(pc) else 0

    /** 存檔／讀檔用：目前的 scene 寫進原版 VM 物件 +4（0x40FFEA 存 5 個 word，見 SaveFile.VM_WORDS）。 */
    fun saveState() {
        mem.setU32(VM_SCENE, scene.toLong())
        // 存檔只能在沒有事件執行中的時候：+0x10 = 0xFFFF；+0x14、+0x24 照實際存檔的樣子（-1、這個 scene 的 section 數）
        mem.setU16(VM_SCENE - 4 + 0x10, 0xFFFF)
        mem.setU32(VM_SCENE - 4 + 0x14, 0xFFFFFFFFL)
        mem.setU32(VM_SCENE - 4 + 0x24, if (scene < sceneCount) sections(scene).size.toLong() else 0L)
    }

    /** 讀檔後（0x41888D）：從 VM+4 接著跑；區塊狀態原版沒有存，停在事件之間。 */
    fun restoreState() {
        scene = mem.u32(VM_SCENE).toInt()
        frames.clear()
        sectionsLeft.clear()
        pending.clear()
        answer = null
        finished = true
        scriptEnded = scene >= sceneCount
    }

    /** 劇本檔內容（0x72 的字串參數原版直接在上面解析）。 */
    val script: ByteArray get() = data

    fun u16(p: Int) = (data[p].toInt() and 0xff) or ((data[p + 1].toInt() and 0xff) shl 8)

    /** scene 裡各 section 的本體範圍。 */
    fun sections(scene: Int): List<IntRange> {
        val off = Eex.sceneOffsets(data)[scene]
        var p = off + 2
        return List(u16(off)) {
            val len = u16(p)
            ((p + 2) until (p + 2 + len)).also { p += 2 + len }
        }
    }

    val sceneCount: Int get() = Eex.sceneOffsets(data).size

    /** 依序執行 scene 的所有 section。 */
    fun start(scene: Int) { this.scene = scene; begin(sections(scene)) }

    /** 只執行 scene 裡的某一個 section（戰場事件用）。 */
    fun startSection(scene: Int, section: Int) { this.scene = scene; begin(listOf(sections(scene)[section])) }

    /** 劇本執行完了（或還沒開始），可以檢查戰場事件。 */
    val idle: Boolean get() = finished && pending.isEmpty()

    /**
     * 選戰場事件（原版 0x4100A1）：scene 的每個 section 依序執行開頭的指令（名稱、條件…）直到 opcode 0，
     * 條件全部成立的記下來；回傳**最後一個**成立的 section 與它的 opcode 0 位置，沒有回傳 null。
     * 條件指令照常執行（有副作用的也會做），所以每次檢查都會跑過所有 section 的條件。
     */
    fun selectEvent(scene: Int): Pair<Int, Int>? {
        var last: Pair<Int, Int>? = null
        sections(scene).forEachIndexed { i, r ->
            var p = r.first
            var ok = true
            while (p <= r.last) {
                val op = u16(p)
                if (op == 0) break
                if (op == 1) { gaps.merge("戰場事件的條件裡有子事件（opcode 1）", 1, Int::plus); ok = false; break }
                val (ins, after) = decode(p)
                if (isTest(op)) {
                    val t = traced(ins, true) { evalTest(ins) }
                    if (t == null) { gaps.merge("戰場事件的條件要問玩家（0x04）", 1, Int::plus); ok = false } else ok = ok && t
                } else {
                    traced(ins, false) { exec(ins); true }
                }
                p = after
            }
            if (ok && p <= r.last) last = i to p
        }
        return last
    }

    /** 從 [selectEvent] 選到的 section 的 opcode 0 開始執行它的本體（條件已經檢查過）。 */
    fun startEvent(scene: Int, event: Pair<Int, Int>) {
        this.scene = scene
        val s = sections(scene)[event.first]
        sectionsLeft.clear()
        pending.clear()
        answer = null
        finished = false
        frames.clear()
        frames += Frame(s.first, s.last + 1)
        pc = event.second
    }

    private fun begin(list: List<IntRange>) {
        sectionsLeft.clear()
        sectionsLeft.addAll(list)
        frames.clear()
        pending.clear()
        answer = null
        finished = false
        nextSection()
    }

    private fun nextSection(): Boolean {
        frames.clear()
        val s = sectionsLeft.removeFirstOrNull() ?: run { finished = true; return false }
        frames += Frame(s.first, s.last + 1)
        pc = s.first
        return true
    }

    fun answer(value: Int) {
        answer = value
    }

    fun next(): ScriptEvent? {
        while (true) {
            pending.removeFirstOrNull()?.let { return it }
            if (finished) return null
            val top = frames.lastOrNull()
            if (top == null) {
                if (!nextSection()) return null
                continue
            }
            if (pc >= top.end) {
                if (!endBlock()) return null
                continue
            }
            val op = u16(pc)
            when (op) {
                0 -> {
                    if (pc + 2 >= top.end) {
                        pc += 2
                        if (!endBlock()) return null
                        continue
                    }
                    val len = u16(pc + 2)
                    val body = pc + 4
                    if (top.cond) {
                        top.cond = true
                        frames += Frame(body, body + len)
                        pc = body
                    } else {
                        top.cond = true
                        pc = body + len
                    }
                }
                1 -> {
                    val (head, after) = decode(pc + 2)
                    val c = when {
                        head.op == 0x03 -> !top.lastSub
                        head.op == 0x12 -> {
                            val a = answer ?: return choice(head)
                            answer = null
                            traced(head, false) { selection = a; true }
                            true
                        }
                        isTest(head.op) -> {
                            val r = traced(head, true) { evalTest(head) } ?: return askFor(head)
                            r
                        }
                        else -> { traced(head, false) { exec(head); true }; true }
                    }
                    val len = u16(after)
                    val body = after + 2
                    top.lastSub = c
                    if (c) {
                        frames += Frame(body, body + len)
                        pc = body
                    } else {
                        pc = body + len
                    }
                }
                else -> {
                    val (ins, after) = decode(pc)
                    if (isTest(op)) {
                        val r = traced(ins, true) { evalTest(ins) } ?: return askFor(ins)
                        top.cond = top.cond && r
                        pc = after
                        continue
                    }
                    if (op == 0x12) {
                        val a = answer ?: return choice(ins)
                        answer = null
                        traced(ins, false) { selection = a; true }
                        pc = after
                        continue
                    }
                    pc = after
                    when (op) {
                        0x0C -> { frames.clear(); if (!nextSection()) return null }
                        // 同一區塊剩下的指令照跑，區塊結尾才進下一個 scene
                        0x0D -> traced(ins, false) { frames.last().endScene = true; true }
                        0x76 -> traced(ins, false) { jump(after, ins.params[0].value); true }
                        else -> traced(ins, false) { exec(ins); true }
                    }
                }
            }
        }
    }

    /**
     * 目前的區塊跑完（原版 0x4105FF 讀到 opcode 0 → 0x410738）。原版第 0 層 = section 本體（frames 第 2 個；第 1 個是
     * section 本身，沒有對應）。這層有 0x0D，或第 0 層而且 scene 只有 1 個 section → 進下一個 scene；否則這層有 0x11 → 劇本跑完
     * （不論第幾層，外層剩下的不執行）。回傳 false = 停止執行。
     */
    private fun endBlock(): Boolean {
        val top = frames.removeLast()
        val level = frames.size - 1
        if (level >= 0) {
            val count = sectionCount(scene)
            if (top.endScene || (level == 0 && count == 1)) {
                scene++
                if (scene >= sceneCount) scriptEnded = true
                return stop()
            }
            if (top.jumped) { scriptEnded = true; return stop() }
        }
        return frames.isNotEmpty() || nextSection()
    }

    private fun stop(): Boolean {
        frames.clear()
        sectionsLeft.clear()
        finished = true
        return false
    }

    private fun sectionCount(scene: Int) = u16(Eex.sceneOffsets(data)[scene])

    /** 0x11 剧本跳转（0x418AB1）：關卡計數 = v + 200 × 整數變數 4051，變數 4051 歸 0。劇本跑完時還會再 +1。 */
    private fun jumpScript(v: Int) {
        mem.setU16(STAGE, (mem.intVar(4051) * 200 + v) and 0xffff)
        mem.setIntVar(4051, 0)
        frames.lastOrNull()?.jumped = true
    }

    /** 執行一條指令並回報軌跡。block 回傳 null 表示要先問玩家，這時不回報。 */
    private inline fun traced(ins: Instr, isTest: Boolean, block: () -> Boolean?): Boolean? {
        val t = trace ?: return block()
        val p0 = pending.size
        val g0 = guide.size
        val r = block() ?: return null
        t(TraceRecord(ins.pos, ins.op, if (isTest) r else null, pending.drop(p0), guide.drop(g0)))
        return r
    }

    private fun askFor(ins: Instr): ScriptEvent =
        ScriptEvent.YesNo(ins.params.firstOrNull()?.value ?: 0)

    private fun choice(ins: Instr): ScriptEvent =
        ScriptEvent.Choice(ins.param(0x02)?.value?.takeIf { it < 0xEFFF }, ins.params[0].text!!.split('\n'))

    private fun jump(from: Int, offset: Int) {
        pc = from + offset
        while (frames.size > 1 && (pc < frames.last().start || pc >= frames.last().end)) frames.removeLast()
    }

    /** 條件指令：回傳 null 表示要先問玩家（0x04）。 */
    /** 單獨算一條條件指令（比對測試用；參數要已經是實際的值）。 */
    fun evaluate(ins: Instr): Boolean? = evalTest(ins)

    private fun evalTest(ins: Instr): Boolean? {
        val p = ins.params
        return when (ins.op) {
            0x05 -> {
                val n1 = p[0].value
                VarOps.flagTest(mem, p.subList(1, 1 + n1).map { it.value }, p.subList(2 + n1, p.size).map { it.value })
            }
            0x79 -> VarOps.compare(mem, p[0].value, p[1].value.toLong() and MASK, p[2].value, p[3].value, p[4].value.toLong() and MASK)
            0x13 -> selection == p[0].value
            // 0x07 出战测试（0x40B900）：[0x4AE4C0] ≠ 0（玩家按了出陣）時清掉、成立
            0x07 -> (mem.u32(SORTIE_PRESSED) != 0L).also { if (it) mem.setU32(SORTIE_PRESSED, 0) }
            0x04 -> answer?.let { answer = null; it != 0 }
            0x37 -> moneyTest(p[0].value and 0xffff, p[1].value.toLong() and MASK, p[2].value and 0xffff)
            else -> host.test(ins, this)
        }
    }

    /**
     * 0x37 钱、章节编号、忠奸测试（0x4118BD）：(項目, 值, 比較)。項目 0 = 金錢 [0x4B077C]（dword），1 = 章節 = word [0x4B0776] / 2
     * （最多 0x7F），2 = byte [0x4B0782]；比較 0 ≥、1 <、其他 =（無號）。其他項目原版拿未初始化的區域變數比，當成還沒處理。
     */
    private fun moneyTest(kind: Int, v: Long, cmp: Int): Boolean? {
        val x = when (kind) {
            0 -> mem.u32(0x4B077CL)
            1 -> minOf(mem.u16(STAGE) / 2, 0x7F).toLong()
            2 -> mem.u8(0x4B0782L).toLong()
            else -> { gaps.merge("0x37 項目 $kind（未初始化）", 1, Int::plus); return null }
        }
        return when (cmp) {
            0 -> x >= v
            1 -> x < v
            else -> x == v
        }
    }

    /**
     * 解碼一條指令，參數照原版讀參數函式（0x4183F7）換成實際的值：
     * - 型別 04（i32）是負數、而且 opcode < 0x6E：整數變數 −值。
     * - 武將型別（02、38、39）在 0xEFFF..0xFFFE：整數變數 0xFFFE − 值（0xFFFF 是「無」，不換）。
     */
    /** 劇本資料不會變，解碼結果（變數參照換成值之前）依位置快取。 */
    private val decoded = HashMap<Int, Pair<Instr, Int>>()
    /** 有變數參照、每次都要換成目前值的位置。 */
    private val withVars = HashSet<Int>()

    private fun decode(at: Int): Pair<Instr, Int> {
        val cached = decoded[at] ?: Eex.decode(data, at).also { d ->
            decoded[at] = d
            if (d.first.params.any { needsVar(d.first.op, it) }) withVars += at
        }
        if (at !in withVars) return cached
        val (ins, after) = cached
        val params = ins.params.map { p ->
            if (!needsVar(ins.op, p)) p
            else Param(p.type, mem.intVar(if (p.type == 4) -p.value else 0xFFFE - p.value).toInt(), p.text)
        }
        return Instr(ins.pos, ins.op, params) to after
    }

    private fun needsVar(op: Int, p: Param) = when (p.type) {
        4 -> p.value < 0 && op < 0x6E
        0x02, 0x38, 0x39 -> p.value in 0xEFFF..0xFFFE
        else -> false
    }

    internal fun exec(ins: Instr) {
        val p = ins.params
        when (ins.op) {
            0x02 -> {}
            0x11 -> jumpScript(p[0].value)
            0x0A -> {
                for (i in 0 until 256) mem.setFlag(i, false)
                for (i in 0 until 320) mem.setU32(EngineMemory.LOCAL_DWORDS + 4L * i, 0)
                ModLibrary.reset(mem) // 0x473DE1
            }
            // 0x4157FA → 0x4745A7：記下目前的 CD 音軌 [0x4B0774]（播放本身是聲音，不做）
            0x24 -> {
                val v = p[0].value and 0xffff
                if (v == 0xFF) mem.setU8(BGM, 0xFF) else if (v + 2 < 0xFF) mem.setU8(BGM, v + 2)
                if (mem.u8(MODE) != 3) pending += ScriptEvent.Music(if (v == 0xFF) null else v + 2)
            }
            0x0B -> mem.setFlag(p[0].value, p[1].value != 0)
            0x77 -> VarOps.assign(mem, p[0].value, p[1].value.toLong() and MASK, p[2].value, p[3].value, p[4].value.toLong() and MASK)
            0x38 -> if (!Stats.op38(mem, p[0].value, p[1].value, p[2].value, p[3].value.toLong() and MASK)) gaps.merge("0x38 戰場單位", 1, Int::plus)
            0x78 -> {
                val (v, mode, ch, attr) = p.take(4).map { it.value }
                Attributes.execute(mem, attr, ch, mode, v)
                if (mode == 1) host.attrWritten(ch, attr)
            }
            0x14, 0x7A -> dialogue(null, p[0].text!!)
            0x15 -> dialogue(p[0].value, p[2].text!!)
            0x63 -> dialogue(null, p[1].text!!)
            // 信息：變數 4071 = 0 時彈出訊息；否則寫進「歷史情報」（4071 是格式，0xFF 清空），不顯示
            0x16 -> {
                when (val mode = mem.intVar(4071)) {
                    0L -> pending += ScriptEvent.Message(p[0].text!!, ins.op)
                    0xFFL -> guide.clear()
                    else -> guide += GuideEntry(mode.toInt(), p[0].text!!)
                }
                mem.setIntVar(4071, 0) // 原版執行完一律重設（0x413ADF）
            }
            0x17, 0x69 -> pending += ScriptEvent.Message(p.last().text!!, ins.op)
            0x67 -> pending += ScriptEvent.Message(p[1].text!!, ins.op)
            // 0x18 事件名称设定、0x19 胜利条件：只記下來；0x1A 显示胜利条件 才顯示
            0x18 -> {}
            0x19 -> victoryText = p[0].text!!
            0x1A -> pending += ScriptEvent.Message(p[0].text!!.ifBlank { victoryText }, ins.op)
            else -> if (!host.exec(ins, this)) unknown.merge(ins.op, 1, Int::plus)
        }
        pending.addAll(host.drainEvents())
    }

    /** 對話文字："&名字\n內容\n&名字\n內容…"；沒有 & 時用 speaker。 */
    private fun dialogue(speaker: Int?, text: String) {
        var who = speaker?.takeIf { it < 0xEFFF }
        var name = ""
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotBlank()) pending += ScriptEvent.Dialogue(who, name, buf.toString().trimEnd())
            buf.clear()
        }
        for (line in text.split('\n')) {
            if (line.startsWith("&")) {
                flush()
                name = line.substring(1).trim()
                who = host.characterByName(name)
            } else {
                if (buf.isNotEmpty()) buf.append('\n')
                buf.append(line)
            }
        }
        flush()
    }

    companion object {
        private const val MASK = 0xFFFFFFFFL

        /** 關卡計數 word：偶 2n → R_n、奇 2n+1 → S_n（0x417EEA）。 */
        /** 劇本 VM 物件 +4（目前的 scene）。 */
        const val VM_SCENE = 0x492F94L
        const val BGM = 0x4B0774L
        private const val MODE = 0x4AC63CL
        const val STAGE = 0x4B0776L
        /** 出陣按鈕按過了（0x4197E4 設 1，0x07 讀）。 */
        const val SORTIE_PRESSED = 0x4AE4C0L

        /** 回傳布林的條件指令（社群編輯器命名為「…测试」以及 case）。 */
        private val TESTS = setOf(
            0x04, 0x05, 0x07, 0x13, 0x25, 0x26, 0x2D, 0x2E, 0x36, 0x37, 0x3C, 0x3F, 0x40, 0x41, 0x42, 0x43,
            0x54, 0x5E, 0x6E, 0x73, 0x79, 0x7B,
        )

        fun isTest(op: Int) = op in TESTS
    }
}
