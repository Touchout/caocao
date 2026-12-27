package ccz.save

import ccz.script.EngineMemory

/**
 * 原版存檔 SV\SVnnn.E5S 的讀寫（寫 0x40531A、讀 0x41888D），格式見 docs/formats.md「SV.E5S」。
 * 存檔就是記憶體的幾段，[EngineMemory] 位址跟原版一樣，所以逐段搬即可。
 *
 * 不在 [EngineMemory] 的東西由呼叫端給／拿：戰場佔位表（[write] 的 occupancy、[Loaded.occupancy]）。
 * 劇本 VM 的 scene 等欄位要先寫進 [VM] 物件（原版讀寫的就是那裡，見 [VM_WORDS]）。
 */
object SaveFile {
    const val MAGIC = 5
    const val CITY_SIZE = 263760
    const val BATTLE_SIZE = 277126

    /** 4 段在檔案裡的起點。 */
    const val PART1 = 0             // 0x501000 起 0x30000 bytes 原樣
    const val PART2 = 0x30000       // 標頭、遊戲狀態、武將（0xD4F0）
    const val PART3 = 0x3D4F0       // 劇本 VM（0x313D）
    const val PART4 = 0x4062D       // 戰場（0x23；戰場中 0x3459）
    /** 關卡計數在檔案裡的位置（= PART2 + 0x32 + 6）。 */
    const val COUNTER_OFFSET = 0x30038

    private const val GLOBALS = 0x501000L
    private const val TIME = 0x501AD0L          // SYSTEMTIME（8 個 word），存檔時 GetLocalTime
    private const val TITLE1 = 0x49F1CCL
    private const val TITLE2 = 0x4B0758L
    private const val STATE = 0x4B0770L
    private const val STATE_SIZE = 0x2BC
    private const val MODE = 0x4AC63CL
    private const val TABLE = 0x49CF68L         // 128 × 0x40
    private const val CHARS_PTR = 0x4CEA00L
    const val VM = 0x492F90L
    private const val BATTLE = 0x4B3D08L
    private const val UNITS = 0x4A7B20L
    private const val FACES = 0x50F000L

    /** 0x40FFEA／0x41001F：存 5 個 word 的 VM 欄位（+4 = scene）。 */
    val VM_WORDS = intArrayOf(4, 8, 0x10, 0x14, 0x24)

    /** VM 物件裡整段存的區塊（偏移, 長度），照檔案順序。 */
    private val VM_BLOCKS = listOf(0x2044 to 0xFA0, 0x3D10 to 0x181, 0x3D0E to 2, 0x3D04 to 8, 0x38 to 0x2000, 0x2038 to 8)

    /** 128 筆表格裡有存的欄位（記憶體偏移, 記錄偏移, 長度）。 */
    private val TABLE_FIELDS = listOf(Triple(0, 0, 0x10), Triple(0x16, 0x10, 8), Triple(0x28, 0x18, 2), Triple(0x2C, 0x1A, 6), Triple(0x38, 0x20, 4))

    /** 武將有存的欄位（記憶體偏移, 記錄偏移, 長度）；名字 +8..0x11 不存。 */
    private val CHAR_FIELDS = listOf(Triple(2, 0, 6), Triple(0x11, 6, 0x26), Triple(0x44, 0x2C, 4))

    private const val OCCUPANCY_SIZE = 0x640

    /** 讀檔結果。[occupancy] 只有戰場中的存檔有。 */
    class Loaded(val battle: Boolean, val occupancy: ByteArray?)

    fun isSave(b: ByteArray) = b.size >= PART4 + 0x23 && b[PART2].toInt() == MAGIC

    private class Buf(val b: ByteArray) {
        var p = 0
        fun u8() = b[p++].toInt() and 0xff
        fun u16() = u8() or (u8() shl 8)
        fun u32() = u16().toLong() or (u16().toLong() shl 16)
        fun put8(v: Int) { b[p++] = v.toByte() }
        fun put16(v: Int) { put8(v); put8(v shr 8) }
        fun put32(v: Long) { put16(v.toInt()); put16((v shr 16).toInt()) }
        fun put(mem: EngineMemory, a: Long, n: Int) { for (i in 0 until n) put8(mem.u8(a + i)) }
        fun get(mem: EngineMemory, a: Long, n: Int) { for (i in 0 until n) mem.setU8(a + i, u8()) }
        /** strcpy：寫字串和結尾 0，不清後面（之後的欄位會蓋掉超出的部分）。 */
        fun cstr(mem: EngineMemory, at: Int, a: Long) {
            var i = 0
            while (at + i < b.size) {
                val c = mem.u8(a + i)
                b[at + i] = c.toByte()
                if (c == 0) break
                i++
            }
        }
    }

    private fun copyCstr(mem: EngineMemory, dest: Long, b: ByteArray, at: Int) {
        var i = 0
        while (at + i < b.size && b[at + i].toInt() != 0) { mem.setU8(dest + i, b[at + i].toInt() and 0xff); i++ }
        mem.setU8(dest + i, 0)
    }

    /**
     * 照原版 0x40531A 產生存檔內容。
     * [occupancy]：戰場佔位表（0x640，戰場中才用到；null = 全空 0xFF）。
     * [time]：SYSTEMTIME 的 8 個 word（年、月、星期、日、時、分、秒、毫秒），原版存檔時寫進 0x501AD0；null = 沿用記憶體。
     * 原版暫存緩衝區裡字串後面的殘值這裡是 0（讀檔只讀到 0 為止）。
     */
    fun write(mem: EngineMemory, occupancy: ByteArray? = null, time: IntArray? = null): ByteArray {
        val battle = mem.u8(MODE) == 3
        val out = Buf(ByteArray(if (battle) BATTLE_SIZE else CITY_SIZE))
        time?.let { t -> for (i in 0 until 8) mem.setU16(TIME + 2 * i, t[i].toLong()) }
        out.put(mem, GLOBALS, 0x30000)

        // 第 2 段（0x4053CC）
        val chars = mem.u32(CHARS_PTR)
        var sum = 0
        var count = 0
        for (i in 0 until 127) if (mem.u8(chars + 0x48 * i + 0x2A) != 0xFF) { sum += mem.u8(chars + 0x48 * i + 0x2C); count++ }
        val level = if (count != 0 && sum / count > 1) sum / count else 1
        out.put8(MAGIC)
        out.put8(level)
        out.put8(mem.u8(MODE))
        out.put8(minOf(mem.u16(STATE + 6) / 2, 0x7F))
        out.put8(if (battle) mem.u8(STATE + 5) else mem.u8(MODE + 1))
        out.cstr(mem, PART2 + 5, TITLE1)
        out.cstr(mem, PART2 + 0x1B, TITLE2)
        out.p = PART2 + 0x32
        out.put(mem, STATE, STATE_SIZE)
        out.put16(mem.u16(MODE))
        for (i in 0 until 128) {
            val r = out.p
            for ((src, dst, n) in TABLE_FIELDS) { out.p = r + dst; out.put(mem, TABLE + 0x40 * i + src, n) }
            out.p = r + 0x24
        }
        for (i in 0 until 1024) {
            val r = out.p
            for ((src, dst, n) in CHAR_FIELDS) { out.p = r + dst; out.put(mem, chars + 0x48 * i + src, n) }
            out.p = r + 0x30
        }
        check(out.p == PART3)

        // 第 3 段（0x405505）
        for ((off, n) in VM_BLOCKS) out.put(mem, VM + off, n)
        for (off in VM_WORDS) out.put16(mem.u16(VM + off))
        check(out.p == PART4)

        // 第 4 段（0x407A37）
        out.put8(MAGIC)
        out.put8(mem.u8(chars + 0x2C))
        out.put8(mem.u8(BATTLE + 2) + 1)
        out.cstr(mem, PART4 + 5, VM + 0x3D10)
        if (!battle) return out.b
        out.p = PART4 + 0x23
        for ((off, n) in BATTLE_FIELDS) out.put(mem, BATTLE + off, n)
        for (i in 0 until 250) out.put(mem, BATTLE + 0x19 + 5 * i, 5)
        for (i in 0 until 250) {
            val u = UNITS + 0x30 * i
            out.put(mem, u, 2)
            out.put(mem, u + 0x10, 2)
            out.put(mem, u + 0x14, 2)
            out.put(mem, u + 4, 0x0C)
            out.put(mem, u + 0x18, 0x18)
        }
        for (i in 0 until OCCUPANCY_SIZE) out.put8(occupancy?.get(i)?.toInt() ?: 0xFF)
        check(out.p == BATTLE_SIZE)
        return out.b
    }

    /** 0x44F14A：戰場物件存的欄位（偏移, 長度）。 */
    private val BATTLE_FIELDS = listOf(0 to 4, 8 to 1, 0xC to 4, 0x11 to 1, 4 to 2, 0x500 to 1, 0x504 to 1, 0x4FC to 2)

    /**
     * 照原版 0x41888D 把存檔讀進 [mem]（要是已經開好新遊戲的記憶體：名字等不在存檔裡）。
     * [settings]：系統檔 SV\SV.E5S；原版讀檔時 [0x4B0770] 會改回系統檔的值（0x4241A3）。
     * [characterData]：Data.e5 第 0 項，只有用到 MOD 改名（[0x5083FE]）時需要。
     */
    fun read(bytes: ByteArray, mem: EngineMemory, settings: ByteArray? = null, characterData: ByteArray? = null): Loaded {
        require(isSave(bytes)) { "不是存檔" }
        val battle = (bytes[PART2 + 2].toInt() == 3)
        // 短少的部分原版讀不到東西；這裡直接拒絕
        require(bytes.size >= if (battle) BATTLE_SIZE else CITY_SIZE) { "存檔不完整" }
        val input = Buf(bytes)

        // 0x417020(0)：先把目前指標變數改過的引擎記憶體還原
        if (characterData != null) restoreNames(mem, characterData)
        applyPointerPatches(mem, 0x5068C8L)
        input.get(mem, GLOBALS, 0x30000)
        // 0x417020(1)：套用存檔裡指標變數的修改
        rename(mem)
        applyPointerPatches(mem, 0x506464L)
        clearHandles(mem)

        // 第 2 段（0x405750）
        copyCstr(mem, TITLE1, bytes, PART2 + 5)
        copyCstr(mem, TITLE2, bytes, PART2 + 0x1B)
        input.p = PART2 + 0x32
        input.get(mem, STATE, STATE_SIZE)
        if (settings != null && mem.u8(0x505EE0L) == 0) for (i in 0 until 4) mem.setU8(STATE + i, settings[4 + i].toInt() and 0xff)
        mem.setU32(0x48BAE0L, 0xFFFF)
        mem.setU16(MODE, input.u16().toLong())
        for (i in 0 until 128) {
            val r = input.p
            for ((dst, src, n) in TABLE_FIELDS) {
                input.p = r + src
                input.get(mem, TABLE + 0x40 * i + dst, n)
            }
            input.p = r + 0x24
        }
        val chars = mem.u32(CHARS_PTR)
        for (i in 0 until 1024) {
            val r = input.p
            val c = chars + 0x48 * i
            for ((dst, src, n) in CHAR_FIELDS) { input.p = r + src; input.get(mem, c + dst, n) }
            input.p = r + 0x30
            mem.setU16(c + 4, mem.u16(FACES + 2L * i).toLong()) // 0x423E30：頭像改用頭像表
        }

        // 第 3 段（0x4187AD）
        input.p = PART3
        for ((off, n) in VM_BLOCKS) input.get(mem, VM + off, n)
        for (off in VM_WORDS) {
            val v = input.u16()
            if (off == 0x10) mem.setU16(VM + off, v.toLong()) else mem.setU32(VM + off, v.toShort().toLong() and 0xffffffffL)
        }

        mem.setU32(0x507165L, 0)     // 0x418953
        if (mem.u8(MODE) != 3) return Loaded(false, null)
        // 第 4 段（0x4189DA）
        input.p = PART4 + 0x23
        mem.setU32(BATTLE, input.u32())
        mem.setU8(BATTLE + 8, input.u8())
        mem.setU32(BATTLE + 0xC, input.u32())
        mem.setU8(BATTLE + 0x11, input.u8())
        mem.setU16(BATTLE + 4, input.u16().toLong())
        mem.setU32(BATTLE + 0x500, input.u8().toLong())
        mem.setU32(BATTLE + 0x504, input.u8().toLong())
        mem.setU32(BATTLE + 0x4FC, input.u16().toLong())
        for (i in 0 until 250) input.get(mem, BATTLE + 0x19 + 5 * i, 5)
        for (i in 0 until 250) {
            val u = UNITS + 0x30 * i
            // 單位的 +0、+0x10、+0x14 讀回時是 word 擴成 dword（高半部清 0）
            for (off in intArrayOf(0, 0x10, 0x14)) mem.setU32(u + off, input.u16().toLong())
            input.get(mem, u + 4, 0x0C)
            input.get(mem, u + 0x18, 0x18)
        }
        val occ = bytes.copyOfRange(input.p, input.p + OCCUPANCY_SIZE)
        mem.setU32(0x497738L, 1) // 讀回戰場中：主迴圈不要重新開戰
        return Loaded(true, occ)
    }

    /** 0x417020 + 0x42913F：指標變數 i ≠ 0 時，把 [table]+4i 的值寫到它指的位址，寬度在 0x506F84+i。 */
    private fun applyPointerPatches(mem: EngineMemory, table: Long) {
        for (i in 0xC8..0x1E0) {      // 原版迴圈從 200 開始
            val a = mem.u32(0x506000L + 4 * i)
            if (a == 0L) continue
            val v = mem.u32(table + 4 * i)
            when (mem.u8(0x506F84L + i)) {
                1 -> mem.setU8(a, (v and 0xff).toInt())
                2 -> mem.setU16(a, v and 0xffff)
                else -> mem.setU32(a, v)
            }
        }
    }

    /** MOD 改名清單（0x510D00 一段字、0x512500 兩段字，各 16 bytes；筆數在 0x5083FE／FF）。 */
    private fun renameList(mem: EngineMemory, k: Int) =
        (0 until mem.u8(0x5083FEL + k)).map { (if (k == 0) 0x510D00L else 0x512500L) + 16 * it }

    /** 0x44F006 → 0x426E1A：名字 = 清單裡的字串接起來，補 0 到 9 bytes，+0x37 = 0。 */
    private fun rename(mem: EngineMemory) {
        if (mem.u16(0x5083FEL) == 0) return
        for (k in 0..1) for (e in renameList(mem, k)) {
            val c = mem.u32(CHARS_PTR) + 0x48L * mem.u16(e)
            var p = 0
            for (part in 0..k) {
                var i = 0
                while (i < 32) {
                    val b = mem.u8(e + 2 + 5 * part + i)
                    if (b == 0) break
                    mem.setU8(c + 8 + p, b); p++; i++
                }
                mem.setU8(c + 8 + p, 0)
            }
            while (p < 9) { mem.setU8(c + 8 + p, 0); p++ }
            mem.setU8(c + 0x37, 0)
        }
    }

    /** 0x4042D5：讀檔前把目前改過名的武將還原成 Data.e5 的名字。 */
    private fun restoreNames(mem: EngineMemory, data: ByteArray) {
        if (mem.u16(0x5083FEL) == 0) return
        for (k in 0..1) for (e in renameList(mem, k)) {
            val id = mem.u16(e)
            if (32 * id + 9 > data.size) continue
            val c = mem.u32(CHARS_PTR) + 0x48L * id
            var p = 0
            while (p < 9 && data[32 * id + p].toInt() != 0) { mem.setU8(c + 8 + p, data[32 * id + p].toInt() and 0xff); p++ }
            while (p < 9) { mem.setU8(c + 8 + p, 0); p++ }
            mem.setU8(c + 0x37, 0)
        }
    }

    /** 0x481107：讀進來的畫面物件（0x507180 起 40 × 0x20、0x512640 起 40 × 0x30）裡的控制代碼清掉。 */
    private fun clearHandles(mem: EngineMemory) {
        for (i in 0 until 40) {
            mem.setU32(0x507180L + 0x20 * i + 0x18, 0)
            val e = 0x512640L + 0x30 * i
            if (mem.u8(e) != 0) mem.setU8(e + 0x20, 0)
        }
    }
}
