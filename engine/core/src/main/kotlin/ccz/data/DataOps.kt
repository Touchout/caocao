package ccz.data

import ccz.battle.Units
import ccz.script.EngineMemory

/**
 * 改遊戲資料的劇本指令（城內、戰場共用）：0x3D 获得物品、0x3A 钱／忠奸設定、0x39 武将等级提升。
 * 用 tools/re/gen_data_vectors.py 跟原版比對（DataOpTest）。
 */
object DataOps {
    const val MONEY = 0x4B077CL        // dword，上限 999999
    private const val LOYALTY = 0x4B0782L
    private const val SET_510CF9 = 0x510CF9L
    /** 消耗品持有數（道具 0xA0 起，byte）。 */
    const val CONSUMABLES = 0x493AF0L
    private const val MONEY_MAX = 999999L

    /**
     * 0x3D 获得物品（0x4143CB → 0x4144EF）：(道具, 裝備等級, 動畫?, 武將)。道具 0xFFFF = 整數變數 4025；
     * 戰場上多一段動畫（0x459950），資料相同。消耗品（種類 3）加 等級 + 1 個；裝備放進倉庫。
     */
    fun getItem(mem: EngineMemory, p: IntArray, gap: (String) -> Unit) {
        val item = if (p[0] and 0xffff == 0xFFFF) mem.intVar(4025).toInt() else p[0] and 0xffff
        val level0 = if (p[1] and 0xffff == 0xFFFF) 0 else p[1] and 0xffff
        val kind = Equipment.itemKind(mem, item)
        var level = level0
        // 0x40C45A、0x407DA3：裝備沒指定等級時照我軍平均等級
        if (kind <= 1 && level and 0xffff == 0) level = autoLevel(mem, item, averageLevel(mem))
        if (kind == 3) {
            for (i in 0 until level + 1) {
                val a = CONSUMABLES + item - 0xA0          // 0x420299
                if (mem.u8(a) != 0xFF) mem.setU8(a, mem.u8(a) + 1)
            }
            return
        }
        val max = if (Equipment.isTreasure(mem, item)) 10 else 5
        if (level > max) level = max
        var exp = if (level < max) 0 else 0xFF
        if (level and 0xff == 9) exp = (exp - 1) and 0xff
        if (kind == 2) { level = 0xFF; exp = 0xFF }
        Join.store(mem, item and 0xff, level and 0xff, exp, gap)
    }

    /** 0x407DA3：寶物 min(L/6 + 1, 9)；其他 L ≥ 60 → 5，否則 (L % 20) / 4 + 1。 */
    private fun autoLevel(mem: EngineMemory, item: Int, average: Int): Int {
        val l = average and 0xff
        return if (Equipment.isTreasure(mem, item)) minOf(l / 6 + 1, 9) else if (l >= 60) 5 else l % 20 / 4 + 1
    }

    /** 0x40C231：我軍（武將 0–0x7E）平均等級，至少 1。 */
    /**
     * 0x59 战利品（0x41688B）：(金錢, 3×(道具, 等級), x)。金錢再加（我軍平均等級 + 7）×100（0x40DA71，上限 999999）；
     * 道具 ≠ 0xFFFF 的依序用戰場的獲得物品（0x459950，資料同 0x3D）放進倉庫。
     */
    fun loot(mem: EngineMemory, p: IntArray, gap: (String) -> Unit) {
        val gold = p[0] + (averageLevel(mem) + 7) * 100
        money(mem, intArrayOf(0, 1, gold))
        for (i in 0 until 3) {
            val item = p[1 + 2 * i] and 0xffff
            if (item == 0xFFFF) continue
            val level = p[2 + 2 * i] and 0xffff
            getItem(mem, intArrayOf(item, if (level == 0xFFFF) 0 else level and 0xff), gap)
        }
    }

    fun averageLevel(mem: EngineMemory): Int {
        val army = (0 until 0x7F).filter { mem.u8(Characters.addr(mem, it) + 0x2A) != 0xFF }
        return if (army.isEmpty()) 1 else maxOf(army.sumOf { mem.u8(Characters.addr(mem, it) + 0x2C) } / army.size, 1)
    }

    /**
     * 0x3A（0x41481F）：(類, 方式, 值)。類 0 金錢：方式 0 設定、1 加、2 減（最少 0）；類 1：[0x510CF9] = 值；
     * 類 2 忠奸值 [0x4B0782]：方式 0 設定（最多 100）、1 加（不超過 100）、2 減（不低於 0）。
     */
    fun money(mem: EngineMemory, p: IntArray) {
        val v = p[2]
        val u = v.toLong() and 0xffffffffL
        when (p[0] and 0xff) {
            0 -> {
                val cur = mem.u32(MONEY)
                val x = when (p[1] and 0xff) {
                    0 -> u
                    1 -> { val s = (cur + u).toInt(); (if (s > MONEY_MAX) MONEY_MAX else s.toLong() and 0xffffffffL) }
                    2 -> if (u > cur) 0 else cur - u
                    else -> return
                }
                mem.setU32(MONEY, minOf(x, MONEY_MAX))    // 0x40E1A4
            }
            1 -> mem.setU8(SET_510CF9, v and 0xff)
            2 -> {
                val mode = p[1] and 0xff
                if (mode == 0) mem.setU8(LOYALTY, if (u > 100) 100 else v)
                else if (mode < 3) {
                    // 0x40D3BC
                    val sub = mode - 1
                    val cur = mem.u8(LOYALTY)
                    var x = v
                    if (sub != 1) { if (v + cur > 0x64) x = if (cur.toByte() >= 100) 0 else (100 - cur) and 0xff }
                    else if (cur < v) x = cur
                    mem.setU8(LOYALTY, (if (sub != 0) cur - (x and 0xff) else cur + (x and 0xff)) and 0xff)
                }
            }
        }
    }

    /**
     * 0x39 武将等级提升（0x4148F8）：(武將, 級數) → 升級 0x4073F3；戰場上的單位 HP/MP 補滿（0x43F6DB、0x43F715）。
     * 戰場上的武將 0x400–0x402（目前行動的單位）還沒移植。
     */
    fun levelUp(mem: EngineMemory, character: Int, levels: Int, inBattle: Boolean, gap: (String) -> Unit) {
        if (character !in 0 until 0x400) {
            gap(if (inBattle && character <= 0x402) "0x39 武將 0x400–0x402（目前行動的單位）" else "0x39 武將 $character")
            return
        }
        Join.levelUp(mem, character, levels and 0xff)
        if (!inBattle) return
        // 0x477ADC：這個武將在戰場上（狀態 ≠ 0）的單位；[0x505FDC] ≠ 0 時不看前 60 格
        val first = if (mem.u32(0x505FDCL) != 0L) 0x3C else 0
        val id = (mem.u16(Characters.addr(mem, character)) and 0x0FFF).toLong()
        val slot = (first until 0xFA).firstOrNull { mem.u8(Units.unit(it) + 0x0C) != 0 && mem.u32(Units.unit(it)) == id } ?: return
        val u = Units.unit(slot)
        mem.setU32(u + 0x10, Equipment.maxHp(mem, character))
        mem.setU32(u + 0x14, Equipment.maxMp(mem, character))
    }
}
