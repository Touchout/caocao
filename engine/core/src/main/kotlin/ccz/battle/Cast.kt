package ccz.battle

import ccz.data.Equipment
import ccz.script.EngineMemory

/**
 * 策略的執行（原版 0x41C0E8 → 策略物件 0x497AF8 的 0x425627）：選目標、波及、每個目標的傷害／回復／能力升降／健康狀態、
 * 套用、扣 MP、施放者經驗。規則見 docs/battle.md「策略的執行」。
 * 策略物件照原版放在記憶體 0x497AF8（其他函式會直接讀，例如策略傷害 0x40CA68 讀 [0x497B05] = 主目標）。
 * 用 tools/re/gen_strategy_vectors.py 跟原版比對（StrategyTest）。
 *
 * 物件欄位：+0 策略、+1 施放者格（dword）、+2 指定目標（0xFF = 自己選）、+4 施放者武將資料、+8 施放者單位、
 * +0x0C 目前目標、+0x0D 目標清單（0xFF 結尾）、+0x108 每個目標的傷害（dword）、+0x400 效果碼、+0x401 每個目標的效果碼、
 * +0x4FB 射程、+0x4FC 波及型態、+0x502 經驗、+0x506 武器經驗、+0x50A 每個目標的防具經驗、+0x54C 我方操作、
 * +0x550 有施放、+0x554 有畫面效果。
 */
class Cast(private val bf: BattleField) {
    private val mem: EngineMemory get() = bf.mem
    private val effects get() = bf.effects
    private val fight get() = bf.fight
    private val strategies get() = bf.strategies

    private fun unit(slot: Int) = Units.unit(slot and 0xff)
    private fun gap(s: String) = bf.gapNote(s)
    private fun record(s: Int) = 0x4A3E77L + 0x61L * s
    private fun kind(s: Int) = mem.u8(record(s) + 0x0F)
    private fun side(s: Int) = mem.u8(record(s) + 0x0B)

    private fun strategy() = mem.u8(C)
    private fun casterSlot() = mem.u8(C + 1)
    private fun casterChar() = mem.u32(C + 4)
    private fun casterUnit() = mem.u32(C + 8)
    private fun target(i: Int) = mem.u8(C + 0x0D + i)
    private fun damage(i: Int) = mem.u32(C + 0x108 + 4L * i)
    private fun signed(v: Long) = v.toInt().toLong()

    /** 玩家操作時畫面選的目標（代替原版的選目標畫面 0x45533D）；-1 = 沒有。 */
    private var chosen = -1

    /** 0x41C0E8(策略)（施放單位 [u]）：0x425627(策略, 格, 0xFF) 成立 → +0x0D 設 bit 2（0x442718(6)：已行動）。 */
    fun cast(u: Long, s: Int, target: Int = -1): Boolean {
        chosen = target
        val ok = try { execute(s, mem.u8(u + 4), 0xFF) } finally { chosen = -1 }
        if (ok) mem.setU8(u + 0x0D, (mem.u8(u + 0x0D) and 6.inv()) or 6)
        return ok
    }

    /**
     * 玩家選策略目標用：射程（0x401DFF）裡、對象符合而且有效（0x4390EF）的單位。對象 0 = 不同方、1 = 同方（含自己）、
     * 2 = 自己。原版是選目標畫面 0x45533D，這裡只決定能點哪些格。
     */
    fun targets(u: Long, s: Int): List<Int> {
        val slot = mem.u8(u + 4)
        if (side(s) == 2) return if (strategies.valid(slot, slot, s)) listOf(slot) else emptyList()
        val flags = if (side(s) == 1) 1 else 0
        val pos = mem.u8(u + 6) or (mem.u8(u + 7) shl 8)
        if (bf.range.collect(u, pos, strategies.rangeOf(u, s), flags, 0) == 0xFF) return emptyList()
        val out = ArrayList<Int>()
        var p = AttackRange.LIST
        while (mem.u8(p) != 0xFF) { val t = mem.u8(p); if (strategies.valid(slot, t, s)) out += t; p++ }
        return out
    }

    /** 玩家的策略選單（0x4664DF）：會的策略（0x465AC1 模式 2，MP 夠的）。 */
    fun menu(u: Long): List<Int> {
        val ok = strategies.available(u, 2, 0)
        return (0 until 0x90).filter { ok[it] }
    }

    fun name(s: Int): String = ccz.io.GameFiles.cString(mem.bytes(record(s), 11), 0, 11)

    /**
     * 0x425627(策略, 施放者, 目標)：初始化（0x4251E1）；不能施放（0x46FCF8）→ 0。+0x554 = 表 0x4D19F0 在 0x64–0xFE；
     * 依策略類別（表 0x4D1570）分派；最後 0x422F2E（扣 MP、經驗）。回傳 +0x550。
     */
    fun execute(s: Int, caster: Int, tgt: Int): Boolean {
        init(s, caster)
        if (!strategies.castable(s, caster)) {
            wrapUp()
            return mem.u32(C + 0x550) != 0L
        }
        val fx = mem.u8(0x4D19F0L + s)
        mem.setU32(C + 0x554, if (s != 0x2B && fx in 0x64..0xFE) 1 else 0)
        mem.setU8(C + 2, tgt)
        if (s < 0x90) {
            when (val cls = mem.u8(0x4D1570L + s)) {
                0 -> { mem.setU8(C + 0x400, 0x40); hurt() }
                3 -> { mem.setU8(C + 0x400, 0x41); hurt() }
                1 -> { mem.setU8(C + 0x400, 0x40); all() }
                0x0D -> { mem.setU8(C + 0x400, 0x50); restore() }
                0x0E -> { mem.setU8(C + 0x400, 0x51); restore() }
                0x17 -> { mem.setU8(C + 0x400, 0x52); self() }
                0x19 -> { mem.setU8(C + 0x400, 0x57); self() }
                0x28 -> { mem.setU8(C + 0x400, 0x5B); self() }
                2 -> { mem.setU8(C + 0x400, 0x42); status(false) }
                0x20 -> { mem.setU8(C + 0x400, 0x43); status(false) }
                4 -> { mem.setU8(C + 0x400, 0x46); status(false) }
                5 -> { mem.setU8(C + 0x400, 0x47); status(false) }
                6 -> { mem.setU8(C + 0x400, 0x44); status(false) }
                7 -> { mem.setU8(C + 0x400, 0x45); status(false) }
                0x1E -> { mem.setU8(C + 0x400, 0x48); status(false) }
                0x27 -> { mem.setU8(C + 0x400, 0x5B); status(true) }
                0x21 -> { mem.setU8(C + 0x400, 0x58); status(true) }
                0x10 -> { mem.setU8(C + 0x400, 0x56); status(true) }
                0x11 -> { mem.setU8(C + 0x400, 0x54); status(true) }
                0x12 -> { mem.setU8(C + 0x400, 0x55); status(true) }
                0x13 -> { mem.setU8(C + 0x400, 0x52); status(true) }
                0x14 -> { mem.setU8(C + 0x400, 0x53); status(true) }
                8 -> { mem.setU8(C + 0x400, 0x4A); heal(false) }
                9 -> { mem.setU8(C + 0x400, 0x49); heal(false) }
                0x0A -> { mem.setU8(C + 0x400, 0x4B); heal(false) }
                0x0B -> { mem.setU8(C + 0x400, 0x4C); heal(false) }
                0x0F -> { mem.setU8(C + 0x400, 0x5A); heal(true) }
                0x1A -> { mem.setU8(C + 0x400, 0x40); multi(if (kind(s) == 0x19) 5 else 0) }
                else -> gap("0x425627 策略類別 0x%X".format(cls))
            }
        }
        mem.setU8(C + 0x400, 0)
        // +0x554：0x4138C0（畫面）
        wrapUp()
        return mem.u32(C + 0x550) != 0L
    }

    /** 0x4251E1(策略, 施放者)：清空物件、填欄位，0x42B950 目前行動的友軍。 */
    private fun init(s: Int, caster: Int) {
        val u = unit(caster)
        mem.setU32(C + 0x550, 0)
        mem.setU8(C, s)
        mem.setU32(C + 1, caster.toLong())
        mem.setU8(C + 0x0C, 0xFF)
        mem.setU32(C + 8, u)
        mem.setU32(C + 4, fight.charPtr(u))
        val mine = mem.u8(u + 5) == 0 || mem.u8(u + 0x0E) == 7
        mem.setU32(C + 0x54C, if (mine) 1 else 0)
        mem.setU8(C + 0x4FB, (strategies.rangeOf(u, s) and 0xff).toInt())
        mem.setU8(C + 0x4FC, strategies.areaOf(u, s))
        mem.setU32(C + 0x502, 0)
        mem.setU32(C + 0x506, 0)
        for (i in 0 until 0xFB) mem.setU8(C + 0x0D + i, 0xFF)
        for (i in 0 until 0x3F3) mem.setU8(C + 0x108 + i, 0)
        for (i in 0 until 0x42) mem.setU8(C + 0x50A + i, 0)
        if (effects.sideCategory(u) == 1) {                                     // 0x42B950
            mem.setU32(0x4B5DF4L, mem.u32(u))
            mem.setU32(0x500AC4L, u)
        }
    }

    // ---- 選目標 ----

    /**
     * 0x4233F8(模式)：目標（0x42220F：電腦方 = [0x4B2C28]；我方操作的選目標還沒移植）；0x417B77 不成立 → 0xFF。
     */
    private fun pickTarget(): Int {
        if (mem.u8(0x505FDCL) != 0) { gap("0x42220F [0x505FDC]"); return 0xFF }
        var t = mem.u8(C + 2)
        if (t == 0xFF) {
            val cu = casterUnit()
            t = if (mem.u8(cu + 0x0E) == 7 || mem.u8(0x4B4230L) and 4 != 0) {
                if (chosen < 0) { gap("0x45533D 我方選目標"); return 0xFF }
                chosen
            } else mem.u8(0x4B2C28L)
        }
        if (t == 0xFF) return 0xFF
        mem.setU8(C + 0x0C, t)
        return if (allowed(t)) t else 0xFF
    }

    /**
     * 0x417B77(策略, 施放者, 目標, +0x54C)：有效（0x42044D）；指定目標 0xFF 時 0x4179E3（目標先制策略 0x41CECC，
     * 還沒移植）成立 → 重新初始化（保留 +0x400、+0x0C）。
     */
    private fun allowed(t: Int): Boolean {
        val s = strategy()
        if (!strategies.applicable(s, casterSlot(), t)) return false
        if (mem.u8(0x505FDCL) == 1 || mem.u8(C + 2) != 0xFF) return true
        if (side(s) == 0) {
            val tu = unit(t)
            val canAct = mem.u32(tu + 0x10) != 0L && Units.health(mem, tu, 8) == 0
            if (canAct && effects.value(tu, 0x5E, 0x78, 1, 0) != 0L) gap("0x41CECC 先制策略")
        }
        val code = mem.u8(C + 0x400)
        val cur = mem.u8(C + 0x0C)
        init(s, casterSlot())
        mem.setU8(C + 0x400, code)
        mem.setU8(C + 0x0C, cur)
        return true
    }

    /**
     * 0x44402B(旗標)：清單還空時：主目標 + 波及（0x4364C7，旗標 0 不同方、1 同方），再濾掉地形不合的（0x444064）。
     */
    private fun gather(flag: Int) {
        if (target(0) != 0xFF) return
        val t = mem.u8(C + 0x0C)
        mem.setU8(C + 0x0D, t)
        val list = bf.ai.spread(casterUnit(), t, mem.u8(C + 0x4FC), flag)
        for ((k, v) in list.withIndex()) mem.setU8(C + 0x0E + k, v)
        filter()
    }

    /** 0x444064：清單只保留 0x41D90E 或 0x420A5A 成立的，回傳剩下的個數。 */
    private fun filter(): Int {
        val s = strategy()
        val kept = ArrayList<Int>()
        var i = 0
        while (target(i) != 0xFF) {
            val x = target(i)
            if (strategies.ignoresTerrain(casterUnit(), s) || terrainOk(s, x)) kept.add(x)
            i++
        }
        for (k in 0 until i) mem.setU8(C + 0x0D + k, if (k < kept.size) kept[k] else 0xFF)
        return kept.size
    }

    /** 0x420A5A(策略, 目標)：種類 ≤ 3：目標地形在表 0x420ACC 有 bit（1 << 表 0x46CF2D[種類]）；其他成立。 */
    private fun terrainOk(s: Int, t: Int): Boolean {
        val k = kind(s)
        if (k > 3) return true
        val bit = 1 shl mem.u8(0x46CF2DL + k)
        val tt = bf.search.terrainIn(mem.u8(unit(t) + 6) or (mem.u8(unit(t) + 7) shl 8))
        return mem.u8(0x420ACCL + tt) and bit != 0
    }

    // ---- 類別 ----

    /** 0x423198 → 0x4231C2(0, 0, 2)：傷害類。 */
    private fun hurt() = run(0, 0, 2)

    /** 0x4231A8(旗標)：回復類 → 0x4231C2(1, 旗標, 旗標 + 2)。 */
    private fun heal(f: Boolean) = run(1, if (f) 1 else 0, if (f) 3 else 2)

    /**
     * 0x4231C2(擲命中, 清單旗標, 模式)：選目標、收集、每個目標算傷害（0x423594），0x4251BD 套用；
     * [0x500C46] = 0 而且施放者有特效 (0x3A, 0x3B)（0x4390A9）→ 再來一次。最後 [0x500C42] 的經驗加回去。
     */
    private fun run(rollHit: Int, listFlag: Int, mode: Int) {
        if (pickTarget() == 0xFF) return
        gather(listFlag)
        var total = 0L
        while (true) {
            total = (total + perTarget(rollHit)) and M
            apply()
            if (mem.u8(0x500C46L) != 0 || !again()) break
        }
        mem.setU32(C + 0x502, (mem.u32(C + 0x502) + mem.u16(0x500C42L)) and M)
        mem.setU32(C + 0x506, (mem.u32(C + 0x506) + mem.u16(0x500C44L)) and M)
        mem.setU32(0x500C42L, total)
    }

    /** 0x4390A9：施放者有特效 (0x3A, 0x3B) → [0x500C46] + 1、[0x500C42] = 經驗、[0x500C44] = 武器經驗（word）。 */
    private fun again(): Boolean {
        if (effects.value(unit(casterSlot()), 0x3A, 0x3B, 1, 1) == 0L) return false
        mem.setU8(0x500C46L, mem.u8(0x500C46L) + 1)
        mem.setU16(0x500C42L, mem.u32(C + 0x502) and 0xffff)
        mem.setU16(0x500C44L, mem.u32(C + 0x506) and 0xffff)
        return true
    }

    /**
     * 0x423594(擲命中)：每個目標：擲命中時 0x43B4B6 → 效果碼（[0x505FDC] ≠ 0 時 0），施放者陣營分類 1 才把命中結果
     * （0 或偶數）傳給傷害；
     * 傷害 0x43C01D 記在 +0x108；不擲時效果碼 = 有傷害 ? +0x400 : 0。0x44DE9E 經驗。回傳傷害合計。
     */
    private fun perTarget(rollHit: Int): Long {
        val s = strategy()
        var sum = 0L
        var i = 0
        while (target(i) != 0xFF) {
            val t = target(i)
            mem.setU8(C + 0x0C, t)
            val tu = unit(t)
            var flag = 0
            if (rollHit != 0) {
                val h = strategies.hit(casterUnit(), tu, s)
                mem.setU8(C + 0x401 + i, if (h && mem.u8(0x505FDCL) == 0) mem.u8(C + 0x400) else 0)
                // 0x43B4B6 最後 shl eax,1：回傳 0 或偶數，不會是 1，所以傷害照常擲浮動、爆擊（不是估算）
                flag = if (effects.sideCategory(casterUnit()) == 1 && h) 2 else 0
            }
            val d = strategies.damage(casterUnit(), tu, s, flag)
            sum = (sum + d) and M
            mem.setU32(C + 0x108 + 4L * i, d)
            if (rollHit == 0) mem.setU8(C + 0x401 + i, if (d != 0L) mem.u8(C + 0x400) else 0)
            exp(i)
            i++
        }
        return sum
    }

    /**
     * 0x423230(清單旗標)：狀態類 → 選目標（模式 旗標 + 2）、收集；每個目標 0x43B4B6 命中 → 效果碼 +0x400，否則 0；0x44DE9E；
     * 最後 0x4251BD 套用。
     */
    private fun status(f: Boolean) {
        if (pickTarget() == 0xFF) return
        gather(if (f) 1 else 0)
        val s = strategy()
        var i = 0
        while (target(i) != 0xFF) {
            val t = target(i)
            mem.setU8(C + 0x0C, t)
            val h = strategies.hit(casterUnit(), unit(t), s)
            mem.setU8(C + 0x401 + i, if (h) mem.u8(C + 0x400) else 0)
            exp(i)
            i++
        }
        apply()
    }

    /**
     * 0x4232BF：回復類 → 選目標（模式 3）、收集同方；每個目標傷害 = −0x43C5DF 回復量，效果碼 +0x400，0x44DE9E；套用。
     */
    private fun restore() {
        if (pickTarget() == 0xFF) return
        gather(1)
        val s = strategy()
        var i = 0
        while (target(i) != 0xFF) {
            val t = target(i)
            mem.setU8(C + 0x0C, t)
            mem.setU32(C + 0x108 + 4L * i, (-healAmount(unit(t), s, casterSlot(), 0)) and M)
            mem.setU8(C + 0x401 + i, mem.u8(C + 0x400))
            exp(i)
            i++
        }
        apply()
    }

    /**
     * 0x43C5DF(策略, 施放者, 估算)（目標 [t]）：類別 0x0C／0x1C → 補滿 HP；0x0E → 策略 MP 值；0x0D／0x1D →
     * 施放者精神（0x414CCB(2, 0)）× 腳下適性（0x43F7B8(0x1E)）/ 100，表 0x4D1840 = 0 → /10 + 0x28，否則 /2 + 0x46；
     * 不是估算時：亂數 0–199 < 目標士氣（0x414CCB(4, 0)）→ + 亂數 0–10。再 0x423FA1（健康狀態 0x10 → 減半）。
     * 最後不超過上限（0x0E 是 MP，其他 HP）。其他類別 0。
     */
    fun healAmount(t: Long, s: Int, caster: Int, estimate: Int): Long {
        val cls = mem.u8(0x4D1570L + s)
        val tc = fight.charPtr(t)
        val ch = fight.charId(tc)
        var v = 0L
        var known = true
        when (cls) {
            0x0C, 0x1C -> v = (Equipment.maxHp(mem, ch) - mem.u32(t + 0x10)) and M
            0x0E -> v = strategies.cost(s).toLong()
            0x0D, 0x1D -> {
                val cu = unit(caster)
                val sp = bf.combat.value(cu, 2, 0)
                val fit = bf.search.moveCost(cu, 0x1E).second.toLong()
                val x = ((sp * fit) and M) / 0x64
                v = if (mem.u8(0x4D1840L + s) == 0) (x.toInt() / 10 + 0x28).toLong() and M else (x ushr 1) + 0x46
                if (estimate == 0) {
                    val r = bf.combat.value(t, 4, 0)
                    if (r > bf.rng.below(0xC8)) v = (v + bf.rng.below(0x0B)) and M
                }
            }
            else -> known = false
        }
        if (known && Units.health(mem, t, 0x10) != 0) v = v ushr 1
        if (cls == 0x0E) {
            val max = Equipment.maxMp(mem, ch)
            val cur = mem.u32(t + 0x14)
            if (((v + cur) and M) > max) v = (max - cur) and M
        } else {
            val max = Equipment.maxHp(mem, ch)
            val cur = mem.u32(t + 0x10)
            if (((v + cur) and M) > max) v = (max - cur) and M
        }
        return v
    }

    /**
     * 0x4244E5(n)：多段。選目標（模式 2）；+0x0D = 施放者、+0x554 = 0；射程內的目標（0x436511(施放者位置, +0x4FB, 0, 0)）
     * 沒有 → 結束。n = 0：清單過濾（0x444064）、選定的目標換到第 1 個，段數 = 策略 +0x0D，每段打清單第 1 個；
     * n ≠ 0：轉向（0x4218A9），段數 = n，每段亂數挑。挑到的已倒下 → 從清單拿掉（最後一個補位），清單空了就停；
     * 否則傷害 0x43C01D、效果碼（有傷害 0x40）、0x44DE9E(0)、0x4251BD 套用。
     */
    private fun multi(n: Int) {
        val t0 = pickTarget()
        if (t0 == 0xFF) return
        val s = strategy()
        val cu = casterUnit()
        mem.setU8(C + 0x0D, casterSlot())
        mem.setU32(C + 0x554, 0)
        val pos = mem.u8(cu + 6) or (mem.u8(cu + 7) shl 8)
        if (bf.range.collect(cu, pos, mem.u8(C + 0x4FB).toLong(), 0, 0) == 0xFF) return
        var count = bf.range.lastCount
        val list = IntArray(0xD0) { 0xFF }
        for (k in 0..count) list[k] = mem.u8(AttackRange.LIST + k)
        if (n == 0) {
            val kept = list.take(count).filter { strategies.ignoresTerrain(cu, s) || terrainOk(s, it) }
            for (k in 0 until count) list[k] = if (k < kept.size) kept[k] else 0xFF
            count = kept.size
        } else faceCaster()
        val hits: Int
        if (n == 0) {
            var k = 0
            while (list[k] != 0xFF) {
                if (list[k] == t0) { list[k] = list[0]; list[0] = t0; break }
                k++
            }
            hits = mem.u8(record(s) + 0x0D)
        } else hits = n
        var done = 0
        while (done < hits) {
            val idx = if (n != 0) bf.rng.below(count) else 0
            val t = list[idx]
            mem.setU8(C + 0x0D, t)
            mem.setU8(C + 0x0C, t)
            val tu = unit(t)
            if (mem.u32(tu + 0x10) == 0L) {
                count = (count - 1) and 0xff
                list[idx] = list[count]
                list[count] = 0xFF
                if (count == 0) return
                continue
            }
            done++
            val d = strategies.damage(cu, tu, s, 0)
            mem.setU32(C + 0x108, d)
            mem.setU8(C + 0x401, if (d != 0L) 0x40 else 0)
            exp(0)
            apply()
        }
    }

    /** 0x424374：對自己 → +0x0C = +0x0D = 施放者；有效（0x42044D）→ 效果碼、套用、0x416F0F（經驗、武器經驗、+0x550）。 */
    private fun self() {
        val c = casterSlot()
        mem.setU8(C + 0x0C, c)
        mem.setU8(C + 0x0D, c)
        if (!strategies.applicable(strategy(), c, c)) return
        mem.setU8(C + 0x401, mem.u8(C + 0x400))
        apply()
        mem.setU32(C + 0x502, casterExp(0))
        mem.setU32(C + 0x506, weaponExp())
        mem.setU8(C + 0x550, 1)
    }

    /**
     * 0x42427B：全體 → 地圖上（+0x0C = 2）陣營分類跟施放者不同的單位全部當目標，0x444064 過濾；沒有 → 只記經驗、轉向（不算施放）；
     * 有 → 每個目標傷害 0x43C01D、效果碼（有傷害 0x40）、0x44DE9E；套用。
     */
    private fun all() {
        val mine = effects.sideCategory(casterUnit())
        var n = 0
        for (x in 0 until 0xFA) {
            val u = unit(x)
            if (mem.u8(u + 0x0C) == 2 && effects.sideCategory(u) != mine) { mem.setU8(C + 0x0D + n, x); n++ }
        }
        n = filter()
        val s = strategy()
        if (n == 0) {
            mem.setU32(C + 0x108, 0)
            val c = casterSlot()
            mem.setU8(C + 0x0C, c)
            mem.setU8(C + 0x0D, c)
            val e = casterExp(0)
            if (e > mem.u32(C + 0x502)) mem.setU32(C + 0x502, e)
            faceCaster()
            return
        }
        var i = 0
        while (target(i) != 0xFF) {
            val t = target(i)
            mem.setU8(C + 0x0C, t)
            val d = strategies.damage(casterUnit(), unit(t), s, 0)
            mem.setU32(C + 0x108 + 4L * i, d)
            mem.setU8(C + 0x401 + i, if (d != 0L) 0x40 else 0)
            exp(i)
            i++
        }
        apply()
    }

    // ---- 經驗 0x44DE9E ----

    /** 0x44DE9E(i)：+0x502 = max(經驗 0x420EFB)、+0x506 = max(武器經驗 0x421363)、i < 0x42：+0x50A+i = 防具經驗 0x421409。 */
    private fun exp(i: Int) {
        val e = casterExp(i)
        if (e > mem.u32(C + 0x502)) mem.setU32(C + 0x502, e)
        val w = weaponExp()
        if (w > mem.u32(C + 0x506)) mem.setU32(C + 0x506, w)
        if (i < 0x42) mem.setU8(C + 0x50A + i, (armorExp(i) and 0xff).toInt())
    }

    /**
     * 0x420EFB(i)：策略對象 2 → 0x14。對敵（對象 0）而且是傷害策略（0x415EFA）而且打倒：（打倒 0x4290C8）我方操作才有：
     * 五維全 +1；等級差 d = 目標 − 自己 > 0：min(8d + 0x20, 0xC8)，否則 max(0x20 − 4|d|, 10)；目標是敵方主將 ×2。
     * 其他（我方操作才有）：d > 0：min(4d + 10, 0x64)，否則 max(10 − |d| / 2, 5)。再乘經驗加成（0x42104F(…, 1)）。
     */
    private fun casterExp(i: Int): Long {
        val s = strategy()
        val cp = casterChar()
        var exp: Long
        val sd = side(s)
        if (sd == 2) exp = 0x14
        else {
            val la = mem.u8(cp + 0x2C).toLong()
            val tu = unit(mem.u8(C + 0x0C))
            val lt = mem.u8(fight.charPtr(tu) + 0x2C).toLong()
            val mine = mem.u32(C + 0x54C) != 0L
            val hp = mem.u32(tu + 0x10)
            if (sd != 1 && mem.u8(0x4D18D0L + s) < 4 && damage(i) >= hp) {
                if (hp != 0L) killed()
                if (!mine) return 0
                fight.fiveAll(mem.u32(casterUnit()))
                val d = la - lt
                exp = if (d < 0) minOf(-d * 8 + 0x20, 0xC8) else maxOf(Stats47FA9E(0x20, d * 4), 10)
                if (mem.u16(0x496C96L).toLong() == mem.u32(tu)) exp = exp shl 1
            } else {
                if (!mine) return 0
                val d = la - lt
                exp = if (d < 0) minOf(-d * 4 + 10, 0x64) else maxOf(Stats47FA9E(10, d ushr 1), 5)
            }
        }
        return fight.expBonus(cp, exp, true, C + 1)
    }

    private fun Stats47FA9E(a: Long, b: Long) = if ((b and M) < (a and M)) a - b else 0L

    /** 0x4290C8（施放者）：特效 (0x40, 0x54) 的值 > +0x24 → 再行動；我方 → 擊倒數 +1。 */
    private fun killed() {
        val a = casterUnit()
        val v = effects.value(a, 0x40, 0x54, 1, 0)
        if (v != 0L && mem.u8(a + 0x24) < (v and 0xff)) mem.setU8(a + 0x24, mem.u8(a + 0x24) or 0x80)
        if (mem.u32(C + 0x54C) != 0L && mem.u8(0x505FDCL) == 0) {
            val cp = fight.charPtr(a)
            mem.setU16(cp + 0x35, (mem.u16(cp + 0x35) + 1).toLong())
        }
    }

    /**
     * 0x421363：武器經驗（我方操作、一般模式）：武器（欄 0）道具 +0x14 = 0x19，或武器類別（0x4067CE）0 或 10 才有；
     * 3（對象不是 2 而且自己等級較高 2），再 0x42104F(…, 0)。
     */
    private fun weaponExp(): Long {
        if (mem.u32(C + 0x54C) == 0L || !fight.normalMode()) return 0
        val cp = casterChar()
        val w = mem.u8(cp + 0x2E)
        var ok = w != 0xFF && mem.u8(ITEMS + 0x19L * w + 0x14) == 0x19
        if (!ok) {
            val k = fight.weaponType(w)
            ok = k == 2 || k == 0x0A
        }
        if (!ok) return 0
        var v = 3L
        if (side(strategy()) != 2) {
            val la = mem.u8(cp + 0x2C)
            val lt = mem.u8(fight.charPtr(unit(mem.u8(C + 0x0C))) + 0x2C)
            if (la > lt) v--
        }
        return fight.expBonus(cp, v, false, C + 1)
    }

    /** 0x421409(i)：防具經驗（一般模式）：目標是我軍、對敵策略而且有傷害 → 4（目標等級較高 3），否則 0；再 0x42104F(…, 0, +0x0C)。 */
    private fun armorExp(i: Int): Long {
        if (!fight.normalMode()) return 0
        val la = mem.u8(casterChar() + 0x2C)
        val tu = unit(mem.u8(C + 0x0C))
        val tc = fight.charPtr(tu)
        if (mem.u8(tu + 5) != 0) return 0
        var v = 0L
        if (side(strategy()) == 0 && damage(i) != 0L) {
            v = 4
            if (mem.u8(tc + 0x2C) > la) v--
        }
        return fight.expBonus(tc, v, false, C + 0x0C)
    }

    // ---- 套用 0x4251BD ----

    /** 0x4251BD：0x421496（畫面；[0x505FDC] = 0 而且 +3 = 1 時擲 0x19 機率，+3 恆為 0）、0x42269C 套用、+0x550 = 1。 */
    private fun apply() {
        // 0x421496 → 0x4218A9（類別 0x1A 而且種類 0x19、或 [0x500E9B] = 1 時不做）：施放者轉向主目標（類別 0x1C／0x1D 面向南）
        val s = strategy()
        val cls = mem.u8(0x4D1570L + s)
        if (mem.u8(0x501A75L) == 0 && mem.u8(0x505FDCL) == 0 && mem.u8(C + 3) == 1) {
            if (bf.rng.chance(0x19)) Unit                                          // 0x40EAB4：追擊後的畫面效果
        }
        if (mem.u8(0x501A75L) == 0 && !(cls == 0x1A && kind(s) == 0x19) && mem.u8(0x500E9BL) != 1) faceCaster()
        val log = bf.cueLog
        if (log == null) applyAll() else {
            val caster = bf.cueUnit(casterSlot())
            val before = HashMap<Int, CueUnit>()
            var i = 0
            while (target(i) != 0xFF) { before[target(i)] = bf.cueUnit(target(i)); i++ }
            val critical = mem.u8(C + 3) != 0
            applyAll()
            val hits = ArrayList<CueHit>()
            i = 0
            while (target(i) != 0xFF) {
                val t = target(i)
                val u = unit(t)
                hits += CueHit(before.getValue(t), mem.u32(u + 0x10), mem.u16(u + 0x14).toLong(), mem.u8(u + 6), mem.u8(u + 7),
                    mem.u8(C + 0x401 + i), signed(damage(i)))
                i++
            }
            val fx = mem.u8(0x4D19F0L + s)
            log += BattleCue.Cast(caster, s, name(s), cls, kind(s),
                if (fx == 0xFF) null else mem.u8(0x4D1960L + s),
                if (fx in 100..254) fx % 100 else null, critical, hits)
        }
        mem.setU32(C + 0x550, 1)
    }

    /**
     * 0x42269C：目標照位置排序（0x42554F，主目標不動），每個目標依效果碼：能力升降（0x420CB4）、健康狀態（0x420E36）、
     * 行動旗標（0x406690(6)）…；有傷害而且類別不是 0x20：HP（類別 3／0x0E 是 MP，0x18 兩個都扣）、怒氣 0x410FC3、
     * HP 上限修正（回復）、0x416442；防具經驗 0x4082DD(1)、五維（沒中第 4 項、否則第 2 項）+1、0x41D238。
     */
    private fun applyAll() {
        sortTargets()
        val s = strategy()
        val cls = mem.u8(0x4D1570L + s)
        var i = 0
        while (target(i) != 0xFF) {
            val t = target(i)
            mem.setU8(C + 0x0C, t)
            val tu = unit(t)
            val code = mem.u8(C + 0x401 + i)
            var msg = 0xFF
            if (code < 0x90) {
                val idx = mem.u8(0x422BC2L + if (code == 0) 0 else code - 0x3F)
                when (idx) {
                    0 -> msg = if (damage(i) == 0L) 0x2D else 0xFF
                    in 1..4 -> { msg = 0x27 + idx - 1; changeStat(mem.u8(0x415531L + idx - 1), t) }
                    5 -> { msg = 0x2B; for (k in 0 until 4) changeStat(mem.u8(0x415531L + k), t) }
                    in 6..9 -> {
                        var k = idx - 6
                        if (k < 2) k = k xor 1
                        if (signed(damage(i)) < signed(mem.u32(tu + 0x10))) { msg = 0x30 + k; health(2 * k + 0x1F, t) }
                    }
                    in 0x0A..0x0D -> { msg = 0x22 + idx - 0x0A; changeStat(mem.u8(0x415536L + idx - 0x0A), t) }
                    0x0E -> { msg = 0x2E; changeStat(0x30, t) }
                    0x0F -> { msg = 0x26; for (k in 0 until 4) changeStat(mem.u8(0x415531L + 5 + k), t) }
                    0x10 -> { msg = 0x2C; mem.setU8(tu + 0x0D, mem.u8(tu + 0x0D) and 6.inv()) }
                    0x11 -> { msg = 0x2C; health(0x2E, t) }
                    0x13 -> { msg = 0x2E; changeStat(0x39, t) }
                    0x14 -> { msg = 0x2A; changeStat(0x3B, t) }
                    0x15 -> { msg = 0x30; gap("0x4594EA 策略移動目標") }
                    0x16 -> { msg = 0x26; gap("0x42FD09 策略") }
                    else -> msg = 0xFF
                }
            }
            val tc = fight.charPtr(tu)
            if (damage(i) != 0L && cls != 0x20) {
                var hpDmg: Long
                var mpDmg: Long
                if (cls == 3 || cls == 0x0E) { hpDmg = 0; mpDmg = damage(i) }
                else if (cls == 0x18) { hpDmg = mem.u32(C + 0x10C + 4L * i); mpDmg = damage(i) }
                else {
                    mpDmg = 0
                    hpDmg = signed(damage(i))
                    val hp = mem.u32(tu + 0x10)
                    val max = Equipment.maxHp(mem, fight.charId(tc))
                    val after = signed((hp - hpDmg) and M)
                    if (max < (after and M)) hpDmg = signed((hpDmg - (max - after)) and M)   // 回復不超過上限
                    if (hpDmg > signed(hp)) hpDmg = signed(hp)
                }
                if (hpDmg > 0) rage(t, hpDmg)
                fight.setHp(tu, (mem.u32(tu + 0x10) - hpDmg) and M)
                fight.setMp(tu, (mem.u16(tu + 0x14) - mpDmg) and M)
                if (hpDmg > 0 && mem.u32(tu + 0x10) != 0L) {
                    if (effects.value(tu, 0x6C, 0x46, 1, 0) != 0L) gap("0x416442 自動用道具")
                }
            }
            fight.weaponExpAdd(tc, 1, mem.u8(C + 0x50A + if (i < 0x42) i else 0).toLong())
            val ch = mem.u32(tu)
            val tb = fight.fiveTable(ch, 0)
            if (tb >= 0) {
                fight.addFive(1, tb, tc, if (msg == 0x2D) 4 else 2)
                fight.growIdx(tb, tc, mem.u8(0x41A13EL))
                fight.growIdx(tb, tc, mem.u8(0x41A13FL))
            }
            i++
        }
    }

    /** 0x4218A9：施放者轉向主目標（0x435829，朝東時翻轉）；類別 0x1C／0x1D 面向南（0x406670(2)）。其餘是畫面。 */
    private fun faceCaster() {
        val cls = mem.u8(0x4D1570L + strategy())
        if (cls == 0x1C || cls == 0x1D) mem.setU8(casterUnit() + 0x0F, 2)
        else bf.setFlip(casterUnit(), bf.faceToward(casterSlot(), target(0)) == 1)
    }

    /** 0x42554F：目標清單（第 1 個以後）照 (y, x) 插入排序，+0x401、+0x50A、+0x108 一起換。 */
    private fun sortTargets() {
        var i = 0
        while (target(i) != 0xFF) {
            var j = i
            while (j > 1) {
                val a = unit(target(j - 1))
                val b = unit(target(j))
                val ay = mem.u8(a + 7); val ax = mem.u8(a + 6)
                val by = mem.u8(b + 7); val bx = mem.u8(b + 6)
                if (!(by < ay || (by == ay && bx < ax))) break
                swapU8(C + 0x0C + j, C + 0x0D + j)
                swapU8(C + 0x400 + j, C + 0x401 + j)
                if (j < 0x42) swapU8(C + 0x509 + j, C + 0x50A + j)
                if (j < 0xBE) {
                    val p = C + 0x104 + 4L * j
                    val v = mem.u32(p); mem.setU32(p, mem.u32(p + 4)); mem.setU32(p + 4, v)
                }
                j--
            }
            i++
        }
    }

    private fun swapU8(a: Long, b: Long) {
        val v = mem.u8(a); mem.setU8(a, mem.u8(b)); mem.setU8(b, v)
    }

    /**
     * 0x420CB4(碼, 目標)：先 0x420BD3（0x38–0x3B 的副作用）；碼 0x17–0x38：i = (碼 − 0x17) / 2，> 4 時 − 8 而且是升；
     * 能力 = 表 0x465A16[i]；i = 2 或 7 時看攻擊方式（0x4190E8）：1 → 只動精神，其他非 0 → 攻擊和精神；0x43F98E 升降一級。
     */
    private fun changeStat(code: Int, t: Int) {
        strategies.status(code, t)
        val tu = unit(t)
        var i = (code - 0x17) and 0xff
        if (i > 0x21) return
        i = i ushr 1
        var up = false
        if (i > 4) { i = (i - 8) and 0xff; up = true }
        val k = mem.u8(0x465A16L + i)
        if (i == 2 || i == 7) {
            val ak = strategies.attackKind(tu)
            if (ak != 0) {
                if (ak != 1) step(tu, 0, up)
                step(tu, 2, up)
                return
            }
        }
        step(tu, k, up)
    }

    /** 0x43F98E(項, 升)：能力狀態（+0x18 + 項，k ≤ 5）：> 3 → 升 6／降 3；= 3 → 升 6／降 0；< 3 → 升 3／降 0。 */
    private fun step(u: Long, k: Int, up: Boolean) {
        if (k > 5) return
        val cur = mem.u8(u + 0x18 + k).toByte().toInt()
        val v = when {
            cur > 3 -> if (up) 6 else 3
            cur == 3 -> if (up) 6 else 0
            else -> if (up) 3 else 0
        }
        mem.setU8(u + 0x18 + k, v)
    }

    /** 0x420E36(碼, 目標)：i = (碼 − 0x1F) / 2 < 4 → 設健康狀態（表 0x420E7F）；i = 7 或 0x12 → 全部治好（0x423FB9(0x1E)）。 */
    private fun health(code: Int, t: Int) {
        val tu = unit(t)
        val i = ((code - 0x1F) and 0xff) ushr 1
        if (i < 4) fight.setHealthBits(tu, mem.u8(0x420E7FL + i))
        else if (i == 7 || i == 0x12) Units.clearHealth(mem, tu, 0x1E)
    }

    /**
     * 0x410FC3(格, 量)：怒氣（[0x505FDC] = 0、[0x505F6C] ≠ 1）：特效 (0x24, 0x41) → ×2；我軍 /2，其他 /4（有量至少 1）；
     * 0x423930 加到 [0x501C00 + 武將]（最多 0xFF；武將 > [0x505EF8] 不加）。
     */
    private fun rage(slot: Int, amount0: Long) {
        if (mem.u8(0x505FDCL) != 0 || mem.u8(0x505F6CL) == 1) return
        val u = unit(slot)
        var amount = amount0 and M
        if (effects.value(u, 0x24, 0x41, 1, 0) != 0L) amount = (amount shl 1) and M
        var d = if (mem.u8(u + 5) == 0) amount ushr 1 else amount ushr 2
        if (amount != 0L && d == 0L) d = 1
        addRage(u, d)
    }

    /** 0x423930(量, 0)。 */
    private fun addRage(u: Long, d: Long) {
        val ch = mem.u32(u)
        if (ch > mem.u32(0x505EF8L)) return
        val p = 0x501C00L + ch
        val v = mem.u8(p) + d
        mem.setU8(p, if (v >= 0xFF) 0xFF else v.toInt())
    }

    // ---- 扣 MP、經驗 0x422F2E ----

    /**
     * 0x422F2E：有施放而且施放者 +0x0C = 2：MP 消耗（0x417B27；[0x500FCC] ≠ 0 時 0；不夠就全扣）；
     * 傷害合計（[0x500C42] 有值就用它）與目標特效 (0x42, 0x55) 的反彈（0x42BBBA）；種類 5／0x1E 吸 HP、6 吸 MP；
     * 施放者特效 (0x43, 0x56) 吸 HP；反彈扣 HP（不會死）；怒氣（MP 消耗 × 2）；寫回 HP／MP；經驗 0x4088CD、武器經驗 0x4082DD(0)、
     * 五維（0x411892）。最後 [0x500C42]、[0x500C46] 歸 0。
     */
    private fun wrapUp() {
        if (mem.u32(C + 0x550) != 0L) {
            val cu = casterUnit()
            val cp = casterChar()
            if (mem.u8(cu + 0x0C) == 2) {
                val log = bf.cueLog
                if (log == null) mp(cu, cp) else {
                    val before = bf.cueUnit(casterSlot())
                    val at = log.size
                    mp(cu, cp)
                    val hp = mem.u32(cu + 0x10)
                    if (hp != before.hp) log.add(at, BattleCue.HpChange(
                        CueHit(before, hp, mem.u16(cu + 0x14).toLong(), before.x, before.y)))
                }
            }
        }
        mem.setU32(0x500C42L, 0)
        mem.setU8(0x500C46L, 0)
    }

    private fun mp(cu: Long, cp: Long) {
        val s = strategy()
        val hp = mem.u32(cu + 0x10)
        var cost = if (mem.u8(0x500FCCL) != 0) 0L else mpCost(cu, s)
        val cur = mem.u16(cu + 0x14).toLong()
        var left = Stats47FA9E(cur, cost)
        if (left == 0L) cost = cur
        // 0x42BBBA
        var total = 0L
        var back = 0L
        var i = 0
        while (target(i) != 0xFF) {
            val d = signed(damage(i))
            if (d > 0) {
                total = (total + d) and M
                val v = effects.value(unit(target(i)), 0x42, 0x55, 1, 0)
                if (v != 0L) back = (back + CombatStats.percent(d, v)) and M
            }
            i++
        }
        if (mem.u32(0x500C42L) != 0L) total = mem.u32(0x500C42L)
        var hpGain = 0L
        val mpChange: Long
        val k = kind(s)
        val ch = fight.charId(cp)
        if (k == 5 || k == 0x1E) {
            hpGain = drain(cu, ch, total, 0)
            mpChange = -cost
        } else if (k == 6) {
            var g = (Equipment.maxMp(mem, ch) - left) and M
            if (total < g) g = total
            left = (left + g) and M
            mpChange = g - cost
        } else mpChange = -cost
        val dv = effects.value(cu, 0x43, 0x56, 1, 0)
        if (dv != 0L) hpGain = drain(cu, ch, CombatStats.percent(dv, total), hpGain)
        if (back != 0L) {
            hpGain -= back
            if (hpGain < 0) {
                var loss = -hpGain
                if (loss >= hp) loss = hp - 1
                hpGain = -loss
            }
        }
        if (mpChange < 0) rage(casterSlot(), -mpChange * 2)
        fight.setHp(cu, (hp + hpGain) and M)
        fight.setMp(cu, left)
        fight.addExp(cp, (mem.u8(cp + 0x2D) + mem.u32(C + 0x502)) and M)
        fight.weaponExpAdd(cp, 0, mem.u32(C + 0x506))
        // 0x411892：五維第 2 項 +1、0x41D238(0)
        val tb = fight.fiveTable(mem.u32(cu), 0)
        if (tb >= 0) {
            fight.addFive(1, tb, fight.charPtr(cu), 2)
            fight.growIdx(tb, fight.charPtr(cu), mem.u8(0x41A13EL))
        }
    }

    /** 0x42356E(單位, 量, 已加)：min(量 + 已加, HP 上限 − HP)。 */
    private fun drain(u: Long, ch: Int, v: Long, add: Long): Long {
        val room = (Equipment.maxHp(mem, ch) - mem.u32(u + 0x10)) and M
        val x = (v + add) and M
        return if (x < room) x else room
    }

    /** 0x417B27(單位, 策略)：策略 MP（+0x0E）；特效 (0x2E, 0x39) → × (100 − 值) / 100（byte）。 */
    private fun mpCost(u: Long, s: Int): Long {
        val c = strategies.cost(s).toLong()
        val v = effects.value(u, 0x2E, 0x39, 1, 0)
        if (v == 0L) return c
        return (c * ((0x64 - v) and 0xff)) / 0x64
    }

    companion object {
        const val C = 0x497AF8L
        private const val M = 0xFFFFFFFFL
        private const val ITEMS = 0x49F820L
    }
}
