package ccz.data

import ccz.battle.BattleField
import ccz.battle.Rng
import ccz.battle.Units
import ccz.script.EngineMemory

/**
 * 0x72 信息传送：MOD 的擴充函式庫（0x47D89E：讀 函式編號、字串 → 跳轉表 0x47D8DF，參數寫在字串裡）。
 * 只移植劇本（out/eex）用到、而且改遊戲資料的函式；畫面函式記在 gap。表裡每個函式的位址見 docs/script.md「0x72」。
 * 用 tools/re/gen_data_vectors.py 跟原版逐 byte 比對（DataOpTest）。
 */
object ModLibrary {
    /** 0x72 指令裡字串的位置（opcode 之後：型別 04 + i32、型別 05）。 */
    const val STRING_AT = 10

    /** 函式 0：改過名字的武將表（48 筆 × 16 bytes：word 武將、名字），筆數在 [NAME_COUNT]。 */
    private const val NAME_TABLE = 0x510D00L
    private const val NAME_COUNT = 0x5083FEL
    /** 函式 4：資料表 0x507800（格式同成長修正表）。 */
    private const val TABLE_4 = 0x507800L
    /** 函式 35：特效組合表 0x512DC0（{值, word 鍵} + 第二個值）。 */
    private const val TABLE_35 = 0x512DC0L
    /** 函式 5、6 的表指標（exe 裡固定是 0x511000 裝備專屬表、0x512000）。 */
    private const val TABLE_5_PTR = 0x500C3BL
    private const val TABLE_6_PTR = 0x500C37L
    private const val TABLE_10 = 0x50E000L
    private const val TABLE_24 = 0x5076C0L
    private const val SCENE_NAME = 0x4B0758L
    private const val TINT = 0x501BD2L

    /** 劇本裡的字串參數：原版直接在劇本緩衝區上解析（欄位不夠時會讀到字串後面的 bytes，照做）。 */
    private class Text(val data: ByteArray, var at: Int) {
        /** 上一次 [num] 用掉的 bytes（原版的 edx）；0 = 這裡不是數字。 */
        var used = 0
        fun byte(i: Int) = if (i in data.indices) data[i].toInt() and 0xff else 0

        /**
         * 0x426E64 讀一個數字（可加 `-`；`*n` = 整數變數 n），然後原版的呼叫端跳過一個分隔字元（inc edx）。
         */
        fun num(mem: EngineMemory): Int {
            var neg = 0
            var star = 0
            var digits = 0
            while (true) {
                val c = byte(at + neg + star + digits)
                if (c in 0x30..0x39) digits++
                else if (c == '-'.code && digits == 0) neg++
                else if (c == '*'.code && digits == 0) star++
                else break
            }
            var v = 0
            for (i in 0 until digits) v = v * 10 + (byte(at + neg + star + i) - 0x30)
            used = neg + star + digits
            if (digits > 0) {
                if (star > 0) v = mem.intVar(v).toInt()
                if (neg > 0) v = -v
            } else v = 0
            at += used + 1
            return v
        }
    }

    /** 原版函式的區域變數：42c6c5 用固定間距寫 dword，之後用不同寬度讀回，照 bytes 模擬。 */
    private class Frame(size: Int) {
        val b = ByteArray(size + 4)
        fun u8(o: Int) = b[o].toInt() and 0xff
        fun u16(o: Int) = u8(o) or (u8(o + 1) shl 8)
        fun u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        fun put8(o: Int, v: Int) { b[o] = v.toByte() }
        fun put32(o: Int, v: Int) { for (i in 0 until 4) put8(o + i, v ushr (8 * i)) }
        /** 0x42C6C5(字串, n, 間距, 緩衝區)。 */
        fun read(mem: EngineMemory, s: Text, n: Int, stride: Int) = apply { for (i in 0 until n) put32(i * stride, s.num(mem)) }
    }

    /**
     * 0x473DE1（0x0A 初始化局部变量 最後呼叫）：清 0x501AAC 起 3×12 bytes（0x40DD0B）、0x510000 起 0xC80 bytes，
     * 再清掉 0x512DC0 表裡武將鍵高位 ≤ 0x63 的紀錄與清空的組（0x42FC8C）。
     */
    fun reset(mem: EngineMemory) {
        for (i in 0 until 36) mem.setU8(0x501AACL + i, 0)
        for (i in 0 until 0xC80) mem.setU8(0x510000L + i, 0)
        // 0x42FCE4(起點, n)：把起點 + n 到 FF FF（含）往前搬 n bytes
        fun remove(start: Long, n: Int) {
            var end = start
            while (!(mem.u8(end) == 0xFF && mem.u8(end + 1) == 0xFF)) end++
            mem.bytes(start + n, (end - start + 2).toInt()).forEachIndexed { i, b -> mem.setU8(start + i, b.toInt() and 0xff) }
        }
        var counter = 1
        var p = TABLE_35
        while (true) {
            if (mem.u8(p) == 0xFF) {
                if (mem.u8(p + 1) == 0xFF && counter > 0) return
                p += counter * 2
                counter = -counter
                if (counter >= 0) { // 這一組的紀錄都刪掉了：退回組頭刪掉
                    remove(p, 2)
                    continue
                }
            }
            if (mem.u8(p + 1) > 0x63) {
                counter = -counter
                p += 4
            } else remove(p, 4)
        }
    }

    /** 執行函式 [func]，字串從 [script] 的 [at] 開始；[field] = 目前的戰場（城內是 null）。 */
    fun call(mem: EngineMemory, func: Int, script: ByteArray, at: Int, field: BattleField?, gap: (String) -> Unit) {
        val s = Text(script, at)
        when (func) {
            0 -> rename(mem, s)
            1 -> areaUnits(mem, s)
            2 -> areaCells(mem, s, field, gap)
            4 -> {
                val f = Frame(12).read(mem, s, 3, 2)
                val ecx = (f.u32(0) and 0xFFFF00FF.toInt()) or (f.u8(2) shl 8)
                put(mem, TABLE_4, ecx, f.u16(4) or 0xFFFF0000.toInt(), 0, true)
            }
            5 -> equipTable(mem, s)
            6 -> classTable(mem, s)
            8 -> {
                mem.setIntVar(4051, s.num(mem).toLong() and 0xffffffffL)
                val name = ByteArray(0x16) { s.byte(s.at + it).toByte() } // 0x413509：複製 0x16 bytes
                for (i in name.indices) mem.setU8(SCENE_NAME + i, name[i].toInt() and 0xff)
            }
            10 -> effectPair(mem, s)
            12 -> gap("0x72 函式 12 地圖上的圖（畫面，0x4295FB）")
            14 -> {
                val p = IntArray(3) { s.num(mem) }
                if (p[2] != 0) gap("0x72 函式 14 畫面色調／迷霧（0x42AA4A）")
                mem.setU32(TINT + 2, p[0].toLong() and 0xffffffffL)
                mem.setU8(TINT + 1, p[1] and 0xff)
                mem.setU8(TINT, p[2] and 0xff)
            }
            17 -> restrictArea(mem, s, field, gap)
            18 -> catchUp(mem)
            21 -> actionFlag(mem, s)
            24 -> voiceTable(mem, s)
            26 -> mem.setIntVar(4025, Rng(mem).below(s.num(mem)).toLong() and 0xffffffffL)
            34 -> gap("0x72 函式 34 清單選擇畫面（0x42C992）")
            35 -> {
                val f = Frame(12).read(mem, s, 4, 2)
                // 0x42FD47：dword [+1] >>= 8、dword [+2] >>= 8（用位移把 p1、p2 擠到一起）
                f.put32(1, f.u32(1) ushr 8)
                f.put32(2, f.u32(2) ushr 8)
                put(mem, TABLE_35, f.u32(0), (f.u32(4) ushr 16) or 0xFFFF0000.toInt(), 1, true)
            }
            36 -> {
                val f = Frame(12).read(mem, s, 3, 2)
                val ecx = (f.u32(0) and 0xFFFF00FF.toInt()) or (f.u8(2) shl 8)
                val key = f.u16(4) or 0xFFFF0000.toInt()
                if (ecx and 0xFF00 != 0) put(mem, Stats.GROWTH_ADJUST, ecx, key, 0, true)
                else delete(mem, Stats.GROWTH_ADJUST, ecx, key)
            }
            else -> gap("0x72 函式 $func（未移植）")
        }
    }

    /**
     * 0x402AC7：表格 {FF 群組 {(stride 個 byte) 值, word 鍵}*}* FF FF。[ecx] 低位 = 群組、第 2 byte = 值，[key] 低位 word = 鍵。
     * 找到鍵就改值；沒有就插在該群組最後（沒有群組就開在表尾）。表超過 0x800 bytes 不再加。
     */
    private fun put(mem: EngineMemory, table: Long, ecx: Int, key: Int, stride: Int, overwrite: Boolean) {
        val group = ecx and 0xff
        var p = table
        var found = false
        while (true) {
            if (mem.u8(p) == 0xFF) {
                p++
                if (mem.u8(p) == 0xFF) break
                if (mem.u8(p) == group) {
                    found = true
                    p++
                    while (mem.u8(p) != 0xFF) {
                        p += stride
                        if (mem.u16(p + 1) == (key and 0xffff)) {
                            p -= stride
                            val cx = ecx ushr 8
                            when {
                                stride == 0 -> mem.setU8(p, cx and 0xff)
                                overwrite -> mem.setU16(p, (cx and 0xffff).toLong())
                                else -> {
                                    if (mem.u8(p + 1) < ((cx ushr 8) and 0xff)) mem.setU8(p + 1, (cx ushr 8) and 0xff)
                                    if (mem.u8(p) < (cx and 0xff)) mem.setU8(p, cx and 0xff)
                                }
                            }
                            return
                        }
                        p += 3
                    }
                    break
                }
            }
            p++
        }
        if (((p - table).toInt() and 0xffff) >= 0x800) return
        var rest: ByteArray? = null
        if (found) {
            // 0x40BB4B：先留下這個位置之後的表（到 FF FF），插入後接回去
            if (mem.u16(p) != 0xFFFF) {
                var end = p + 1
                while (!(mem.u8(end) == 0xFF && mem.u8(end + 1) == 0xFF)) end++
                rest = mem.bytes(p + 1, (end + 2 - (p + 1)).toInt())
            }
            mem.setU32(p, ((ecx ushr 8) or (stride shl 24)).toLong() and 0xffffffffL)
        } else {
            mem.setU32(p, ecx.toLong() and 0xffffffffL)
            p++
        }
        p += stride
        mem.setU32(p + 1, key.toLong() and 0xffffffffL)
        rest?.forEachIndexed { i, b -> mem.setU8(p + 4 + i, b.toInt() and 0xff) }
    }

    /** 0x436EF2 → 0x436F16、0x42FCE4：刪掉群組裡鍵相同的 3 bytes。 */
    private fun delete(mem: EngineMemory, table: Long, ecx: Int, key: Int) {
        var p = table
        while (true) {
            if (mem.u8(p) == 0xFF) {
                p++
                if (mem.u8(p) == 0xFF) return
                if (mem.u8(p) == (ecx and 0xff)) break
            }
            p++
        }
        p++
        while (mem.u8(p) != 0xFF) {
            if (mem.u16(p + 1) == (key and 0xffff)) {
                var end = p
                while (!(mem.u8(end) == 0xFF && mem.u8(end + 1) == 0xFF)) end++
                val moved = mem.bytes(p + 3, (end - p + 2).toInt())
                moved.forEachIndexed { i, b -> mem.setU8(p + i, b.toInt() and 0xff) }
                return
            }
            p += 3
        }
    }

    /** 函式 0（0x4081F2）：改變數 4054 那個武將的名字（新名字沒人用才改）。 */
    private fun rename(mem: EngineMemory, s: Text) {
        val who = mem.u32(mem.intVarAddr(4054)).toInt()
        if ((who and 0xffff) >= 0x400) return
        val r = Characters.addr(mem, who and 0xffff)
        // 0x41E1A9：名字最多 12 bytes
        val name = ArrayList<Int>()
        while (name.size < 12 && s.byte(s.at + name.size) != 0) name += s.byte(s.at + name.size)
        fun same(a: Long): Boolean {
            for (i in 0..name.size) if (mem.u8(a + i) != name.getOrElse(i) { 0 }) return false
            return true
        }
        // 0x44DEEF：任何武將的名字或 +0x37 已經是這個名字就不改
        if ((0 until 0x400).any { val c = Characters.addr(mem, it); same(c + 8) || same(c + 0x37) }) return
        var i = 0
        var e: Long
        while (true) {
            if (i >= 0x30) return
            e = NAME_TABLE + 16L * i
            if (mem.u16(e) == (who and 0xffff)) break
            if (mem.u16(e) == 0x400) {
                mem.setU8(NAME_COUNT, mem.u8(NAME_COUNT) + 1)
                mem.setU16(e, who.toLong() and 0xffff)
                break
            }
            i++
        }
        fun copy(dest: Long) { (name + 0).forEachIndexed { k, b -> mem.setU8(dest + k, b) } }
        copy(e + 2)
        copy(r + 8)
        for (k in name.size until 9) mem.setU8(r + 8 + k, 0)  // 0x435AB0
        Characters.nameSuffix(mem, r)
    }

    /**
     * 0x406D64 對清單裡的單位加減目前 HP（0x4142DD）：扣到最少 1、補到上限（0x407263）。畫面特效、數字不做。
     */
    private fun damage(mem: EngineMemory, units: List<Int>, delta: Int) {
        if (delta == 0) return
        for (slot in units) {
            val u = Units.unit(slot)
            val max = Equipment.maxHp(mem, mem.u32(u).toInt()).toInt()
            val cur = mem.u32(u + 0x10).toInt()
            val next = cur + delta
            val d = when {
                next <= 0 -> -(cur - 1)
                Integer.compareUnsigned(next, max) > 0 -> max - cur
                else -> delta
            }
            mem.setU32(u + 0x10, (cur + d).toLong() and 0xffffffffL)
        }
    }

    /** 函式 1（0x40C4B7）：(HP 增減, 特效圖, 捲動, 武將…)：點名的武將（在地圖上的）加減 HP。 */
    private fun areaUnits(mem: EngineMemory, s: Text) {
        val p = IntArray(3) { s.num(mem) }
        if (Integer.compareUnsigned(p[1], 0x64) >= 0) return
        val list = ArrayList<Int>()
        while (true) {
            val n = s.num(mem)
            if (s.used == 0) break
            if (Integer.compareUnsigned(n, 0x400) >= 0) continue
            val r = Units.unitParam(mem, n)   // 0x41B882
            val slot = when {
                r > 0 -> r - 1
                r < 0 -> n                     // 空格：原版仍回傳那一格
                else -> Units.anyUnitOf(mem, n)
            }
            if (slot !in 0 until 0xFA) continue
            val u = Units.unit(slot)
            if (mem.u8(u + 0x0C) != 2) continue
            if (list.size < 0xFA) list += mem.u8(u + 4)
        }
        damage(mem, list, p[0])
    }

    /** 函式 2（0x41419F）：(HP 增減, 特效圖, 捲動, 陣營, x,y|…)：指定格上、陣營相符的單位加減 HP（0x45AED1）。 */
    private fun areaCells(mem: EngineMemory, s: Text, field: BattleField?, gap: (String) -> Unit) {
        val p = IntArray(4) { s.num(mem) }
        if (Integer.compareUnsigned(p[1], 0x64) >= 0) return
        val cells = ArrayList<Int>()
        var count = 0
        while (true) {
            val x = s.num(mem)
            if (s.used == 0) break
            val y = s.num(mem)
            if (s.used == 0 || count >= 0xF0) break
            cells += (x and 0xff) or ((y and 0xff) shl 8)
            count += 2
        }
        if (cells.isEmpty()) return
        if (field == null) { gap("0x72 函式 2 不在戰場"); return }
        val list = ArrayList<Int>()
        for (c in cells) {
            if (c and 0xff == 0xFF || c shr 8 == 0xFF) break
            val o = field.occupantAt(c)
            if (o == 0xFF || mem.u8(Units.unit(o) + 0x0C) != 2) continue
            if (field.matchSide(p[3] and 0xff, field.sideCategory(o))) list += o
        }
        damage(mem, list, p[0])
    }

    /** 函式 5（0x408811）：(編號, 欄, 值, 第二值) → [0x500C3B] 的表（每筆 16 bytes：4 × {word, byte}、2 × word）。 */
    private fun equipTable(mem: EngineMemory, s: Text) {
        val f = Frame(12).read(mem, s, 4, 2)
        val n = f.u8(0)
        if (n > 0xFE) return
        val col = f.u8(2)
        if (col > 5) return
        val e = mem.u32(TABLE_5_PTR) + 16L * n + if (col <= 3) col * 3 else (col - 4) * 2 + 12
        if (col <= 3) mem.setU8(e + 2, f.u8(6)) else f.put8(5, f.u8(6))
        mem.setU16(e, f.u16(4).toLong())
    }

    /** 函式 6（0x40886E）：(編號, 欄, 第二值, 值) → [0x500C37] 的表（每筆 16 bytes）。 */
    private fun classTable(mem: EngineMemory, s: Text) {
        val f = Frame(12).read(mem, s, 4, 2)
        val n = f.u8(0)
        if (n >= 0x50) return
        val col = f.u8(2)
        val e = mem.u32(TABLE_6_PTR) + 16L * n + col * 3
        val v = f.u32(6)
        if (col >= 5) mem.setU8(e, v and 0xff)
        else { mem.setU16(e, (v and 0xffff).toLong()); mem.setU8(e + 2, f.u8(4)) }
    }

    /**
     * 函式 10（0x411C4A）：(長短 0/1, 位置, 特效, 2–3 個武將或裝備, 效果值…) → 表 0x50E000（每筆 16 bytes，兩個 dword；
     * 長短 0 寫後 8 bytes）。
     */
    private fun effectPair(mem: EngineMemory, s: Text) {
        val kind = s.num(mem) and 0xff
        if (kind >= 2) return
        val count = 5 + kind
        val base = 1 + kind
        val head = IntArray(2)
        val f = Frame(4)
        for (i in 0 until count) {
            val v = s.num(mem)
            when {
                i < 2 -> head[i] = v
                i == 2 && count == 5 -> { f.put8(0, v); f.put8(1, v shr 8) }
                else -> f.put8(i - base, v)
            }
        }
        val n = head[1]
        if (n and 0xff > 0xFE || Integer.compareUnsigned(head[0], 2) >= 0) return
        var e = TABLE_10 + ((n shl 4).toLong() and 0xffffffffL) + head[0] * 4
        if (count != 5) e += 8
        mem.setU32(e, f.u32(0).toLong() and 0xffffffffL)
    }

    /**
     * 函式 17（0x42C846）：(值 × 4, x0, y0, x1, y1)：範圍裡的單位（行動方式 ≠ 7）寫可行動區域
     * （+9 = 前兩個值、+0x20 = 後兩個值）。
     */
    private fun restrictArea(mem: EngineMemory, s: Text, field: BattleField?, gap: (String) -> Unit) {
        val f = Frame(12).read(mem, s, 8, 1)
        if (field == null) { gap("0x72 函式 17 不在戰場"); return }
        for (y in f.u8(5)..f.u8(7)) for (x in f.u8(4)..f.u8(6)) {
            val o = field.occupantAt(x or (y shl 8))
            if (o == 0xFF) continue
            val u = Units.unit(o)
            if (mem.u8(u + 0x0E) == 7) continue
            mem.setU16(u + 9, f.u16(0).toLong())
            mem.setU16(u + 0x20, f.u16(2).toLong())
        }
    }

    /** 函式 18（0x406CFA）：我軍等級低於平均的升到平均，重複到沒有人低於平均。 */
    private fun catchUp(mem: EngineMemory) {
        do {
            val army = (0 until 0x7F).filter { mem.u8(Characters.addr(mem, it) + 0x2A) != 0xFF }
            val avg = if (army.isEmpty()) 1 else maxOf(army.sumOf { mem.u8(Characters.addr(mem, it) + 0x2C) } / army.size, 1)
            var n = 0
            for (c in army) {
                val lv = mem.u8(Characters.addr(mem, c) + 0x2C)
                if (lv < avg) { Join.levelUp(mem, c, (avg - lv) and 0xff); n++ }
            }
        } while (n != 0)
    }

    /**
     * 函式 21（0x4078ED）：(設定?, 單位格號, 值)。設定? = 0：變數[值] = 單位能行動 ? 0 : 1（+0x0D bit 1）；
     * 否則值 ≠ 0 時設、= 0 時清 +0x0D 的 bit 1、2。
     */
    private fun actionFlag(mem: EngineMemory, s: Text) {
        val p = IntArray(3) { s.num(mem) }
        val u = Units.unit(p[1] and 0xff)
        val flags = mem.u8(u + 0x0D)
        if (p[0] == 0) mem.setU32(EngineMemory.INT_VARS + 4L * p[2], if (flags and 2 != 0) 1L else 0L)
        else mem.setU8(u + 0x0D, if (p[2] != 0) flags or 6 else flags and 6.inv())
    }

    /** 函式 24（0x4236C2）：(使用?, 武將, 值) → 表 0x5076C0（102 筆 {word 武將, byte 值}）加入或移除。 */
    private fun voiceTable(mem: EngineMemory, s: Text) {
        val p = IntArray(3) { s.num(mem) }
        val who = p[1] and 0xffff
        for (i in 0 until 0x66) {
            val e = TABLE_24 + 3L * i
            if (p[0] and 0xff != 0) {
                if (mem.u16(e) != who) {
                    if (mem.u16(e) != 0xFFFF) continue
                    mem.setU16(e, who.toLong())
                    mem.setU16(e + 3, 0xFFFF)
                }
                mem.setU8(e + 2, p[2] and 0xff)
                return
            } else if (mem.u16(e) == who) {
                mem.bytes(e + 3, (0x5077F2L - e).toInt()).forEachIndexed { k, b -> mem.setU8(e + k, b.toInt() and 0xff) }
                return
            }
        }
    }
}
