package ccz.data

import ccz.script.EngineMemory

/**
 * 城內的 0x3B 武将加入（0x414790 → 0x40C2E7）與它用到的升級 0x4073F3、入隊 0x4095B9、脫裝備 0x40C436；
 * 另有 0x3E 加入装备设定（城內路徑 0x412DB6）、0x6F 丢弃物品（0x40C603）。
 * 用 tools/re/gen_join_vectors.py 跟原版比對（JoinTest）。
 */
object Join {
    /** 倉庫：200 格 × 3 bytes（道具、等級、經驗）。 */
    const val WAREHOUSE = 0x4B0783L
    /** 入隊名單：byte 人數、之後每筆 6 bytes（word 武將、byte [0x5083FC]、…）。 */
    const val LIST_COUNT = 0x501800L
    /** 整數變數 4068–4070：0x6F 找到的持有者、等級、經驗。 */
    private const val FOUND = 0x505F90L
    private const val LIST = 0x501801L
    private const val COUNTER = 0x5083FCL
    /** 整數變數 4075（[0x505FAC]）：≠ 0 時重新分配能力點（0x46206C 後段，還沒移植）。 */
    private const val DISTRIBUTE = 0x505FACL
    /** 整數變數 4094（[0x505FF8]）：≠ 0 時升級的攻防等用公式重算（0x43A409）。 */
    private const val RECALC = 0x505FF8L

    private fun inArmy(mem: EngineMemory, n: Int) = mem.u8(Characters.addr(mem, n) + 0x2A) != 0xFF // 0x42AC58

    /**
     * 0x414790 的參數處理 + 0x40C2E7。[level]：0 = 一般加入（已加入就不做）、1 = 保留目前的資料、0xFFFF／低位 0xFF = 離隊；
     * [mode]（劇本的「模式」）= 相對我軍平均等級的加減（> 100 時減 mode − 100），0x65 = 只入隊。[raw] = Data.e5 第 0 項。
     */
    fun join(mem: EngineMemory, raw: ByteArray, character: Int, level: Int, mode: Int, gap: (String) -> Unit) {
        val ch = character and 0xffff
        if (ch == 0xFFFF) return
        val lv = level and 0xffff
        val how = if (lv == 0xFFFF) 0xFF else lv
        val m = (mode and 0xffff).let { if (it == 0xFFFF) 0 else it }
        if (ch >= 0x400) return
        val r = Characters.addr(mem, ch)
        if (how and 0xff == 0xFF) {
            if (m == 0) {
                if (!inArmy(mem, ch)) return
                strip(mem, r, gap)
            }
            setArmy(mem, raw, ch, 0xFF, how, gap)
            return
        }
        if (how == 0 && inArmy(mem, ch)) return

        // 0x40C231：我軍（0–0x7E）平均等級
        val army = (0 until 0x7F).filter { inArmy(mem, it) }
        val avg = if (army.isEmpty()) 1 else maxOf(army.sumOf { mem.u8(Characters.addr(mem, it) + 0x2C) } / army.size, 1)
        // 0x4123C8：0x47FAB5（byte 相加，最多 100）或 0x47FAD0（byte 相減，最少 1）
        var target = if (m <= 0x64) minOf((avg and 0xff) + (m and 0xff), 100)
            else {
                val a = avg and 0xff
                val b = (m - 0x64) and 0xff
                (if (b.toByte() >= a.toByte()) 0 else (a - b) and 0xff).let { if (it == 0) 1 else it }
            }
        if (how != 1) {
            Characters.load(mem, ch, raw, ch * 32, 1)
            distribute(mem, gap)
        }
        // 0x40BF0C：兵種退回該系的第一階，再依等級轉職
        val cls = mem.u8(r + 0x2B)
        var base = when { cls <= 0x3B -> cls - cls % 3; cls < 0x50 -> cls; else -> 0x50 }
        if (base.toByte() < 0x3B) base += if (target >= 0x1E) 2 else if (target >= 0x0F) 1 else 0
        if (how == 1) {
            if (m != 0x65) {
                val cur = mem.u8(r + 0x2C)
                if (target.toByte() > cur.toByte()) levelUp(mem, ch, (target - cur) and 0xff)
                Equipment.autoEquip(mem, ch, 0, true)
                Equipment.autoEquip(mem, ch, 1, true)
            }
        } else {
            mem.setU8(r + 0x2C, 0)
            mem.setU8(r + 0x2B, base)
            levelUp(mem, ch, target)
            Equipment.autoEquip(mem, ch, 0, true)
            Equipment.autoEquip(mem, ch, 1, true)
        }
        setArmy(mem, raw, ch, 0, how, gap)
    }

    private fun distribute(mem: EngineMemory, gap: (String) -> Unit) {
        if (mem.u32(DISTRIBUTE) != 0L && mem.u8(COUNTER) != 0) gap("0x46206C 能力點分配（變數 4075）")
    }

    /** 0x4073F3(n)：等級 +n（不超過 255），各項目加 兵種成長 × n；等級 ≥ 100 時 +0x2D = 0xFF。 */
    fun levelUp(mem: EngineMemory, character: Int, levels: Int) {
        val r = Characters.addr(mem, character)
        val cur = mem.u8(r + 0x2C)
        val n = if (((255 - levels) and 0xff) < cur) 255 - cur else levels
        mem.setU8(r + 0x2C, (cur + n) and 0xff)
        for (stat in 0 until 7) {
            val growth = Stats.growth(mem, mem.u8(r + 0x2B), stat, character)
            // 迴圈次數是有號 byte 比較
            val times = n.toByte().toInt()
            if (mem.u32(RECALC) != 0L && stat < 5) {
                // 0x43A409：等級成長 + 修正 + 五維；不是我軍或比目前大時才寫
                if (times > 0) {
                    val v = Stats.levelGrowth(mem, character, stat) + Stats.bonus(mem, character, stat) + mem.u8(r + 0x21 + stat)
                    if (mem.u8(r + 0x2A) != 0 || (v and 0xffff) > mem.u16(r + 0x11 + 2 * stat))
                        Stats.add(mem, character, stat, v and 0xffff, fromZero = true)
                }
            } else {
                for (i in 0 until times) Stats.add(mem, character, stat, growth)
            }
        }
        if (mem.u8(r + 0x2C) >= 0x64) mem.setU8(r + 0x2D, 0xFF)
    }

    /**
     * 0x3E 加入装备设定（0x416326，城內）：[p] = (武將, 武器, 等級, 防具, 等級, 輔助)，0xFFFF 當 0。
     * 每一欄：道具 0 = 不動；1 = 卸下（第 3 個參數是 1 時收回倉庫）；其他 = 裝上（武器 id − 2、防具 − 2 + 0x46、輔助 − 2 + 0x6D；
     * 等級 0xFE = 道具編號照原值、等級自動）。
     */
    fun equip(mem: EngineMemory, p: List<Int>, gap: (String) -> Unit) {
        val ch = p[0] and 0xffff
        if (ch >= 0x400) return
        val v = IntArray(6) { if (it == 0) ch else (p[it] and 0xffff).let { x -> if (x == 0xFFFF) 0 else x } }
        val r = Characters.addr(mem, ch)
        for (k in 0..2) {
            val item = v[2 * k + 1]
            // 輔助欄的「等級」原版讀到陣列外（不寫進裝備欄）
            val level = if (k < 2) v[2 * k + 2] else 0
            when (item) {
                0 -> {}
                1 -> {
                    if (v[2] == 1 && mem.u8(r + 0x2A) == 0) store(mem, r + 0x2E + 3 * k, gap)
                    clear(mem, r, k)
                }
                else -> wear(mem, r, k, item, level and 0xff)
            }
        }
    }

    /** 0x407DF1(欄, 道具, 等級)。 */
    private fun wear(mem: EngineMemory, r: Long, k: Int, item: Int, level0: Int) {
        var level = level0
        var id = item and 0xff
        if (level == 0xFE) level = 0
        else id += -2 + when (k) { 0 -> 0; 1 -> 0x46; else -> 0x6D }
        if (Equipment.itemKind(mem, id) != k) return
        val treasure = Equipment.isTreasure(mem, id)
        val max = if (treasure) 10 else 5
        if (level == 0) {
            // 0x407DA3：依武將等級
            val l = mem.u8(r + 0x2C)
            level = if (treasure) minOf(l / 6 + 1, 9) else if (l >= 60) 5 else l % 20 / 4 + 1
        } else if (level != 0xFF && level > max) level = max
        // 0x4201D5：滿級的經驗是 0xFF
        var exp = if (level < max) 0 else 0xFF
        if (level == 9) exp = (exp - 1) and 0xff
        val e = r + 0x2E + 3 * k
        mem.setU8(e, id and 0xff)
        if (k < 2) { mem.setU8(e + 1, level); mem.setU8(e + 2, exp) }
    }

    /** 0x420649：清掉一欄（輔助欄只清道具）。 */
    private fun clear(mem: EngineMemory, r: Long, k: Int) {
        val e = r + 0x2E + 3 * k
        mem.setU8(e, 0xFF)
        if (k < 2) { mem.setU8(e + 1, 0xFF); mem.setU8(e + 2, 0xFF) }
    }

    /** 0x40D693：裝備欄的道具放進倉庫第一個空格（沒有道具就不寫）。 */
    private fun store(mem: EngineMemory, e: Long, gap: (String) -> Unit) =
        store(mem, mem.u8(e), mem.u8(e + 1), mem.u8(e + 2), gap)

    /** 0x40D693(道具, 等級, 經驗)。滿了時原版開丟棄畫面（0x4301B2），還沒移植。 */
    fun store(mem: EngineMemory, id: Int, level: Int, exp: Int, gap: (String) -> Unit) {
        val slot = (0 until 200).firstOrNull { mem.u8(WAREHOUSE + 3L * it) == 0xFF }
        if (id == 0xFF) return
        if (slot == null) { gap("0x40D693 倉庫滿了（丟棄畫面 0x4301B2）"); return }
        mem.setU8(WAREHOUSE + 3L * slot, id)
        mem.setU8(WAREHOUSE + 3L * slot + 1, level)
        mem.setU8(WAREHOUSE + 3L * slot + 2, exp)
    }

    /**
     * 0x6F 丢弃物品（0x40C603）：倉庫裡找到就清掉，否則找我軍身上的。結果寫整數變數 4068–4070（[0x505F90]）：
     * 持有者（0x400 = 倉庫、0x401 = 沒有）、等級、經驗。[0x505F8C] ≠ 0 時只查不丟。
     */
    fun discard(mem: EngineMemory, item: Int, gap: (String) -> Unit) {
        if (item >= 0xA0) { gap("0x6F 消耗品（0x420299）"); mem.setU32(FOUND, 0x401); return }
        val keep = mem.u8(0x505F8CL) != 0
        fun found(holder: Int, e: Long) {
            mem.setU32(FOUND, holder.toLong())
            mem.setU32(FOUND + 4, mem.u8(e + 1).toLong())
            mem.setU32(FOUND + 8, mem.u8(e + 2).toLong())
        }
        for (slot in 0 until 200) {
            val e = WAREHOUSE + 3L * slot
            if (mem.u8(e) != item) continue
            if (!keep) mem.setU8(e, 0xFF)
            found(0x400, e)
            return
        }
        for (ch in 0 until 0x400) {
            val r = Characters.addr(mem, ch)
            if (mem.u8(r + 0x2A) != 0) continue
            val k = (0 until 3).firstOrNull { mem.u8(r + 0x2E + 3 * it) == item } ?: continue
            val e = r + 0x2E + 3 * k
            if (!keep) mem.setU8(e, 0xFF)
            found(ch, e)
            return
        }
        mem.setU32(FOUND, 0x401)
    }

    /** 0x40C436：三件裝備收回倉庫（只有我軍標識 0 的人），裝備欄清掉。 */
    private fun strip(mem: EngineMemory, r: Long, gap: (String) -> Unit) {
        for (k in 0 until 3) {
            if (mem.u8(r + 0x2A) == 0) store(mem, r + 0x2E + 3 * k, gap)
            clear(mem, r, k)
        }
    }

    /** 0x4095B9(我軍標識, how)：標識有變時記進入隊名單。 */
    fun setArmy(mem: EngineMemory, raw: ByteArray, character: Int, army: Int, how: Int, gap: (String) -> Unit) {
        val r = Characters.addr(mem, character)
        if (mem.u8(r + 0x2A) == army) return
        mem.setU8(r + 0x2A, army)
        var i = 0
        var new = false
        var e: Long
        while (true) {
            if (mem.u8(LIST_COUNT) >= 0x67) return
            e = LIST + 6L * i
            if (mem.u16(e) == character) break
            if (mem.u16(e) == 0xFFFF) {
                new = true
                mem.setU8(LIST_COUNT, mem.u8(LIST_COUNT) + 1)
                mem.setU16(e, character.toLong())
                if (mem.u8(LIST_COUNT) < 0x67) mem.setU16(e + 6, 0xFFFF)
                break
            }
            i++
        }
        if (how and 0xff == 1) {
            val v = mem.u8(e + 2)
            if (!new) mem.setU8(COUNTER, (mem.u8(COUNTER) - v) and 0xff)
            distribute(mem, gap)
            if (!new) mem.setU8(COUNTER, (mem.u8(COUNTER) + v) and 0xff)
        }
        mem.setU8(e + 2, mem.u8(COUNTER))
    }
}
