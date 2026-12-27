package ccz.story

import ccz.script.Attributes
import ccz.script.EngineMemory

/** 營帳的四個按鈕（畫面由左到右：出陣、倉庫、買、賣）；ordinal = 原版按鈕編號（隱藏旗標 [0x505F00] 的位元）。 */
enum class CampButton { SELL, BUY, WAREHOUSE, SORTIE }

/**
 * 城內場景的狀態（docs/script.md「城內場景」）。人物放在原版的物件表 0x49CF68（128 格 × 0x40，跟存檔同一份），
 * 背景是 [0x4AC63C]（模式）＋[0x4AC63D]（圖號）；App 只要照這裡畫，點擊交給 [StorySession.click]。
 * 不在原版記憶體、只給畫面用的：按鈕是否顯示、大地圖頭像、黑幕、各人物出現時的形象。
 */
class CityState(private val mem: EngineMemory) {

    /** 0x27 背景显示 的結果。[mmap] = `E5/Mmap.e5` 的項號（−1 = 沒有背景），[pmap] = `E5/Pmap.e5` 的格子圖（城內才有，否則 −1）。 */
    data class Background(val mode: Int, val value: Int) {
        val mmap: Int get() = when (mode) { 0, 1 -> value; 2 -> value + 40; else -> -1 }
        val pmap: Int get() = when {
            mode == 2 -> value
            // 模式 1：圖號 ≥ 40（而且不是中國大地圖 0x72）時當城內圖（0x416A9B）
            mode == 1 && value >= 40 && value != 0x72 -> value - 40
            else -> -1
        }
    }

    /** 場上一個人物。 */
    data class Actor(val slot: Int, val who: Int, val x: Int, val y: Int, val dir: Int, val action: Int, val image: Int) {
        /** `Pmapobj.e5` 的項號：朝向 0、3 是背面。 */
        val sprite: Int get() = image * 2 + if (dir == 0 || dir == 3) 1 else 0
        /** 朝向 1、3 水平鏡射（1、3 是由緩衝區順序推定）。 */
        val mirrored: Boolean get() = dir == 1 || dir == 3
        /** 站著的影格（48×64，整張 20 格直排）：動作 0 = 0，動作 n = n + 2。 */
        val frame: Int get() = if (action == 0) 0 else action + 2
        /** 原版 640×400 背景上的左上角（0x427A0B，捲動固定 (60, 25)）。 */
        val screenX: Int get() = 8 * (x - y) + 312
        val screenY: Int get() = 4 * (x + y) - 216
    }

    var blackout = false
        internal set
    /** 大地圖上的頭像：武將 → 背景像素位置（0x29–0x2B）。 */
    val mapHeads = LinkedHashMap<Int, Pair<Int, Int>>()

    /** 按鈕視窗建立了（0x06 旗標 ≠ 0；0x06 旗標 0 銷毀）。 */
    internal var campCreated = false
    internal var campShown = false
    private val images = HashMap<Int, Int>()

    val background: Background get() = Background(mem.u8(MODE), mem.u8(MODE + 1))
    /** [0x4B0780]（0x08 菜单处理）：≠ 0 才接受點人物、按鈕才能按。 */
    val menuEnabled: Boolean get() = mem.u8(MENU) != 0

    private fun slot(i: Int) = TABLE + 0x40L * i
    private fun used(i: Int) = mem.u16(slot(i) + 0x28) and 0x8000 != 0
    private fun id(i: Int) = mem.u16(slot(i) + 0x3A)

    /** 0x428969：找在場的人物（[who] 是武將編號），沒有回傳 -1。 */
    private fun find(who: Int): Int = (0 until SLOTS).firstOrNull { used(it) && id(it) == (0x1000 or who) } ?: -1

    private fun actorAt(i: Int): Actor {
        val r = slot(i)
        val who = id(i) and 0xFFF
        return Actor(i, who, mem.u16(r + 4).toShort().toInt(), mem.u16(r + 6).toShort().toInt(), mem.u16(r + 0x2E),
            mem.u16(r + 0x2C), images[i] ?: mem.u16(Attributes.FACES + 0x800 + 2L * who))
    }

    /** 在場的人物，照格號（出現順序）。 */
    val actors: List<Actor> get() = (0 until SLOTS).filter { used(it) && id(it) and 0xF000 == 0x1000 }.map(::actorAt)

    fun actor(who: Int): Actor? = find(who).takeIf { it >= 0 }?.let(::actorAt)

    /** 畫的順序（x + y 由小到大，後畫的蓋住前面的；原版的遮擋順序沒讀，這是推測）。 */
    val drawOrder: List<Actor> get() = actors.sortedWith(compareBy({ it.x + it.y }, { it.slot }))

    /** 原版 640×400 座標點到的人物（48×64 方框，後畫的優先；0x429D53）。 */
    fun hit(px: Int, py: Int): Int? =
        drawOrder.lastOrNull { px >= it.screenX && px < it.screenX + 48 && py >= it.screenY && py < it.screenY + 64 }?.who

    /** 主角（原版點人時跟他面對面的那一格）：[0x49CEE4] = 曹操的格，沒有時第 0 格。 */
    val main: Actor? get() {
        val s = mem.u16(MAIN_SLOT)
        val i = if (s < SLOTS && used(s)) s else find(0).takeIf { it >= 0 } ?: 0
        return if (used(i)) actorAt(i) else null
    }

    /** 0x30 武将出现（0x411DAE → 0x428C8E → 0x428BBD）：已在場就什麼都不做。 */
    fun appear(who: Int, x: Int, y: Int, dir: Int, action: Int) {
        val w = who and 0xFFF
        if (find(w) >= 0) return
        val i = (0 until SLOTS).firstOrNull { !used(it) } ?: return
        val r = slot(i)
        mem.setU32(r, 0)
        mem.setU32(r + 0x16, 0)
        mem.setU16(r + 0x1A, 0)
        mem.setU16(r + 4, x.toLong() and 0xffff)
        mem.setU16(r + 6, y.toLong() and 0xffff)
        mem.setU16(r + 8, 0)
        mem.setU16(r + 0xA, 3)
        mem.setU16(r + 0xC, 3)
        mem.setU16(r + 0xE, 0xFFFF)
        mem.setU16(r + 0x1E, 0xFFFF)
        mem.setU16(r + 0x20, 0xFFFF)
        mem.setU32(r + 0x22, 0xFFFF0004L)
        mem.setU16(r + 0x3C, 0xFFFF)
        mem.setU16(r + 0x3A, 0x1000L or w.toLong())
        mem.setU16(r + 0x28, if (w == 0) 0x8001 else 0xC001)
        mem.setU16(r + 0x2C, (if (action in 0..0x12) action else 0).toLong())
        mem.setU16(r + 0x2E, (dir and 3).toLong())
        if (w == 0) mem.setU16(MAIN_SLOT, i.toLong())
        images[i] = mem.u16(Attributes.FACES + 0x800 + 2L * w)
    }

    /**
     * 原版主迴圈（0x42990B 的走路更新 0x4061B7）把站著的人物狀態 +0x30 設成 4；引擎沒有那個迴圈，等玩家／存檔前呼叫
     * （推測：出現指令本身不寫 +0x30，實際存檔裡站著的人是 4）。
     */
    internal fun settle() {
        for (i in 0 until SLOTS) if (used(i)) mem.setU16(slot(i) + 0x30, 4)
    }

    /** 0x31 武将消失（城內 0x406640 → 0x424223：只清 +0x28，那一格就空了）。 */
    fun disappear(who: Int) {
        val i = find(who and 0xFFF)
        if (i < 0) return
        mem.setU16(slot(i) + 0x28, 0)
        if (who and 0xFFF == 0) mem.setU16(MAIN_SLOT, 0xFFFF)
    }

    /** 0x33／0x34（0x428845）：[action]、[dir] = 0xFFFF 表示不變。 */
    fun pose(who: Int, action: Int, dir: Int) {
        val i = find(who and 0xFFF)
        if (i < 0) return
        mem.setU16(slot(i) + 0x1A, 0)
        if (action and 0xffff != 0xFFFF) mem.setU16(slot(i) + 0x2C, (action and 0xffff).toLong())
        if (dir and 0xffff != 0xFFFF) mem.setU16(slot(i) + 0x2E, (dir and 0xffff).toLong())
    }

    /**
     * 0x32 武将移动 的終點（0x429159：到了轉成指定朝向、動作回 0）。回傳起點，不在場回傳 null。
     * 原版的尋路避障（0x42869C）沒移植，畫面自己畫路線。
     */
    fun walkTo(who: Int, x: Int, y: Int, dir: Int): Pair<Int, Int>? {
        val i = find(who and 0xFFF)
        if (i < 0) return null
        val r = slot(i)
        val from = mem.u16(r + 4) to mem.u16(r + 6)
        mem.setU16(r + 4, x.toLong() and 0xffff)
        mem.setU16(r + 6, y.toLong() and 0xffff)
        mem.setU16(r + 0x2C, 0)
        mem.setU16(r + 0x2E, (if (dir and 0xffff > 3) 0 else dir and 0xffff).toLong())
        return from
    }

    /** 0x2F 清除人物（0x426C3B → 0x426BB2）：128 格的 +0x28、+0x2E、+0x10 清 0。 */
    fun clear() {
        for (i in 0 until SLOTS) {
            mem.setU16(slot(i) + 0x28, 0)
            mem.setU16(slot(i) + 0x2E, 0)
            mem.setU32(slot(i) + 0x10, 0)
        }
        mem.setU16(MAIN_SLOT, 0xFFFF)
        images.clear()
        mapHeads.clear()
    }

    /**
     * 點人物時（0x478BBE → 0x427F6F）主角和被點的人面向彼此；回傳被點的人原本的朝向（事件選完後轉回，[restoreDir]）。
     * 編號 ≥ [0x505EE8] 的不轉。
     */
    fun faceEachOther(who: Int): Int? {
        val target = find(who)
        val m = main ?: return null
        if (target < 0 || who >= mem.u16(TURN_LIMIT)) return null
        return face(m.slot, target)
    }

    /** 0x427F6F(主角格, 被點格)：回傳被點那格原本的朝向。 */
    internal fun face(mainSlot: Int, targetSlot: Int): Int {
        val m = actorAt(mainSlot)
        val t = actorAt(targetSlot)
        val d = if (m.x == t.x && m.y == t.y) m.dir else direction(m.x, m.y, t.x, t.y)
        mem.setU16(slot(mainSlot) + 0x2E, d.toLong())
        if (targetSlot != mainSlot) mem.setU16(slot(targetSlot) + 0x2E, ((d + 2) and 3).toLong())
        return t.dir
    }

    fun restoreDir(who: Int, dir: Int) {
        val i = find(who)
        if (i >= 0) mem.setU16(slot(i) + 0x2E, dir.toLong())
    }

    /** 讀檔後：畫面狀態照記憶體重建（形象用目前的 R 形象表）。 */
    internal fun reload() {
        images.clear()
        mapHeads.clear()
        blackout = false
    }

    /**
     * 讀檔後（0x414DBE → 0x42A049，[0x4AB020] = 1）：人物照讀回的表重畫；營帳按鈕重建，[0x501FFF] ≠ 0 才顯示
     * （0x419959(參數 = [0x501FFF] == 0)）。
     */
    fun afterLoad() {
        campCreated = true
        campShown = mem.u8(CAMP_ALLOWED) != 0
        blackout = false
        mapHeads.clear()
    }

    /** 按鈕視窗全部收掉（換到戰場）。 */
    internal fun resetCamp() { campCreated = false; campShown = false }

    /** 目前看得到而且能按的按鈕。 */
    val camp: Set<CampButton> get() =
        if (!campShown || !menuEnabled) emptySet()
        else CampButton.entries.filter { mem.u32(HIDDEN_BUTTONS) shr it.ordinal and 1L == 0L }.toSet()

    companion object {
        const val TABLE = 0x49CF68L
        const val SLOTS = 128
        const val MODE = 0x4AC63CL
        const val MENU = 0x4B0780L
        const val MAIN_SLOT = 0x49CEE4L
        const val TURN_LIMIT = 0x505EE8L
        const val HIDDEN_BUTTONS = 0x505F00L
        /** 0x06／0x28：按鈕要不要顯示（0x411991 傳給 0x419959）。 */
        const val CAMP_ALLOWED = 0x501FFFL

        /** 0x40AEDC：從 (ax, ay) 看 (bx, by) 的方向（0 y−、1 x+、2 y+、3 x−），斜向相等時取 x 方向。 */
        fun direction(ax: Int, ay: Int, bx: Int, by: Int): Int {
            val dx = bx - ax
            val dy = by - ay
            return if (dx > 0) {
                if (dy > 0) (if (dx < dy) 2 else 1) else (if (dx < -dy) 0 else 1)
            } else {
                if (dy > 0) (if (-dx < dy) 2 else 3) else (if (-dx < -dy) 0 else 3)
            }
        }
    }
}
