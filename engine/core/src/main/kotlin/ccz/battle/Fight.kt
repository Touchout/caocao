package ccz.battle

import ccz.data.Characters
import ccz.data.Equipment
import ccz.data.Stats
import ccz.script.EngineMemory

/**
 * 物理攻擊的執行（原版 0x43AAF7 → 戰鬥物件 0x4927F0 的 0x4064F1）：每個目標的傷害、會心、二次攻擊、命中時的狀態、
 * 反擊、吸血與金錢、經驗、武器經驗、五維成長。規則見 docs/battle.md「攻擊的執行」。
 * 戰鬥物件照原版放在記憶體 0x4927F0（其他函式會直接讀，例如 0x4111A5 讀 0x492800）。
 * 用 tools/re/gen_attack_vectors.py 跟原版比對（AttackTest）。
 */
class Fight(private val bf: BattleField) {
    private val mem: EngineMemory get() = bf.mem
    private val effects get() = bf.effects
    private val combat get() = bf.combat
    private val rng get() = bf.rng
    private val strategies get() = bf.strategies

    internal fun charPtr(u: Long) = Characters.addr(mem, mem.u16(u))
    internal fun charId(cp: Long) = ((cp - mem.u32(Characters.PTR)) / Characters.SIZE).toInt()
    private fun pos(u: Long) = mem.u8(u + 6) or (mem.u8(u + 7) shl 8)
    private fun unit(slot: Int) = Units.unit(slot and 0xff)
    private fun percent(a: Long, b: Long) = CombatStats.percent(a, b)
    internal fun gap(s: String) = bf.gapNote(s)

    // ---- 演出紀錄（只讀） ----
    private var origin = StrikeOrigin.NORMAL
    private var lastCrit = false

    private fun <T> asOrigin(o: StrikeOrigin, f: () -> T): T {
        val old = origin
        origin = o
        try { return f() } finally { origin = old }
    }

    private fun hitAfter(before: CueUnit, value: Long = 0): CueHit {
        val u = unit(before.slot)
        return CueHit(before, mem.u32(u + 0x10), mem.u16(u + 0x14).toLong(), mem.u8(u + 6), mem.u8(u + 7), 0, value)
    }

    // ---- 戰鬥物件欄位 ----
    private fun attackerSlot() = mem.u8(F)
    private fun targetSlot() = mem.u8(F + 1)
    private fun attackerUnit() = mem.u32(F + 0x0C)
    private fun attackerChar() = mem.u32(F + 8)
    private fun target(i: Int) = mem.u8(F + 0x10 + i)
    private fun damage(i: Int) = mem.u32(F + 0x84 + 4L * i)
    private fun setDamage(i: Int, v: Long) = mem.setU32(F + 0x84 + 4L * i, v and M)
    private fun mpDamage(i: Int) = mem.u32(F + 0x254 + 4L * i)
    private fun setMpDamage(i: Int, v: Long) = mem.setU32(F + 0x254 + 4L * i, v and M)
    private val strikes get() = mem.u8(F + 0x608)

    // ---- 0x43AAF7 ----

    /**
     * 0x43AAF7：單位攻擊 [0x4B2C28]（攻擊範圍裡的那個，沒有就清單最後一個）。回傳有沒有打。
     * [0x505FDC] 模式、特殊攻擊 0x4225FB／0x465FAB、合擊 0x417C67 還沒移植（記 gap）。
     */
    fun attack(u: Long): Boolean {
        bf.search.cost.fill(0xFF.toByte())
        if (mem.u8(0x505FDCL) != 0) { gap("0x43AAF7 [0x505FDC] 模式"); return false }
        val desc = bf.range.descriptor(u)
        val t = bf.range.collect(u, pos(u), desc, 0, 0)
        if (mem.u8(u + 0x0D) and 0x80 != 0 || mem.u8(u + 0x0E) == 4) return false
        if (!canUseWeapon(charPtr(u))) return false
        if (t == 0xFF || mem.u8(u + 0x0D) and 2 != 0) return false
        val tu = unit(t)
        val tpos = pos(tu)
        val a = mem.u8(u + 4)
        face(a, t)
        var acted = 0xFF
        if (bf.ai.specialAttack(u)) { gap("0x465FAB 特殊攻擊"); }
        else {
            val support = supporters(a, t)
            if (support != 0) {
                gap("0x417C67 合擊")
            }
            val first = counterFirst(t, a)
            if (first != 0xFF) {
                if (first != 0) fight(t, a) else fight(a, t)
            }
            mem.setU8(0x501BF9L, 1)
            if (!chase(u, t) && mem.u32(tu + 0x10) == 0L) {
                if (effects.value(u, 0x18, 0x36, 1, 1) != 0L) gap("0x4212F1 擊倒後再攻擊")
            }
        }
        // 0x4223A9：攻擊方、目標各一次 0x438EBD（周圍有特殊技能的單位援護）
        support(t, u, 0)
        support(a, tu, 1)
        mem.setU8(u + 0x0D, mem.u8(u + 0x0D) or 2)
        mem.setU8(u + 0x0D, mem.u8(u + 0x0D) or 4)
        return true
    }

    /**
     * 0x43DADA → 0x43DB23(單位, …, 目標, 1)：玩家操作的攻擊（目標由畫面選，原版 0x45533D）。轉向目標、0x410F1C 決定先後、
     * 0x4064F1；0x42C144（追擊 0x4363F1，沒有追擊而且目標倒下 → 0x4212F1 擊倒後再攻擊，還沒移植）；0x4223A9 援護；
     * +0x0D 設 bit 1、2（0x442718(6)）。
     */
    fun playerAttack(u: Long, t: Int) {
        val a = mem.u8(u + 4)
        val tu = unit(t)
        face(a, t)
        val first = counterFirst(t, a)
        if (first != 0xFF) {
            if (first != 0) fight(t, a) else fight(a, t)
        }
        if (!chase(u, t) && mem.u32(tu + 0x10) == 0L) {
            if (effects.value(u, 0x18, 0x36, 1, 1) != 0L) gap("0x4212F1 擊倒後再攻擊")
        }
        support(t, u, 0)
        support(a, tu, 1)
        mem.setU8(u + 0x0D, (mem.u8(u + 0x0D) and 6.inv()) or 6)
    }

    /** 玩家攻擊的候選目標：攻擊範圍（0x43F8C0）裡的敵人（0x436511 收集的清單）。 */
    fun targets(u: Long): List<Int> {
        if (!canUseWeapon(charPtr(u))) return emptyList()
        val desc = bf.range.descriptor(u)
        if (bf.range.collect(u, pos(u), desc, 0, 0) == 0xFF) return emptyList()
        val out = ArrayList<Int>()
        var p = AttackRange.LIST
        while (mem.u8(p) != 0xFF) { out += mem.u8(p); p++ }
        return out
    }

    /**
     * 0x407961(武器)：沒有 → 可以；道具種類（0x40B444）3 → 不行；2 → +0x17 = 0xFF、等於系別、或在表 0x44C341
     * （FF 值 系別… FF …）列出的系別 → 可以；其他看兵種資料（0x4A2A27 + 0x23 × 兵種）+9 + 道具 +0x11 ≠ 0。
     */
    private fun canUseWeapon(cp: Long, id: Int = mem.u8(cp + 0x2E)): Boolean {
        if (id == 0xFF) return true
        val rec = ITEMS + 0x19L * id
        val kind = Equipment.itemKind(mem, id)
        if (kind == 3) return false
        if (kind == 2) {
            val c = mem.u8(rec + 0x17)
            val g = strategies.group(cp)
            if (c == 0xFF || c == g) return true
            var p = 0x44C341L
            while (true) {
                while (mem.u8(p) != 0xFF) p++
                p++
                if (mem.u8(p) == 0xFF) return false
                if (mem.u8(p) == c) {
                    p++
                    while (true) {
                        if (mem.u8(p) == g) return true
                        if (mem.u8(p) == 0xFF) break
                        p++
                    }
                }
            }
        }
        return mem.u8(0x4A2A27L + 0x23L * mem.u8(cp + 0x2B) + 9 + mem.u8(rec + 0x11)) != 0
    }

    /** 0x435829(a, b)：a 轉向 b（0x435539 設定 a），朝東時翻轉。 */
    private fun face(a: Int, b: Int) {
        val d = bf.faceToward(a, b)
        bf.setFlip(unit(a), d == 1)
    }

    /**
     * 0x405BF2(攻擊方, 目標, 1)：目標八方第一個 0x416E53 成立的單位（協力攻擊）記在 0x500E9D，回傳個數（0／1）。
     * 0x500E9D、0x500EA1 先清成 0xFF。
     */
    private fun supporters(a: Int, t: Int): Int {
        mem.setU32(0x500E9DL, M)
        mem.setU32(0x500EA1L, M)
        val tp = pos(unit(t))
        for (d in 0 until 8) {
            val n = bf.neighbor(tp, d)
            if (n and 0xff == 0xFF) continue
            val s = supporter(n, a, d shr 2)
            if (s == 0xFF) continue
            mem.setU8(0x500E9DL, s)
            return 1
        }
        return 0
    }

    /**
     * 0x416E53(格, 攻擊方, 斜向)：格上是別的單位、跟攻擊方同一邊（0x404FCB）、系別表 0x4D21D8 = 0、自己操作或 [0x501C00+武將] 夠、
     * 還沒行動、沒有健康狀態第 2 組，而且攻擊型態 0x40AE26 是 2 或等於斜向 → 那個單位。
     */
    private fun supporter(p: Int, a: Int, diag: Int): Int {
        val side = effects.sideCategory(unit(a))
        val o = bf.occupantAt(p)
        if (o == 0xFF || o == a) return 0xFF
        val ou = unit(o)
        if (!sameTeam(side, ou)) return 0xFF
        if (mem.u8(0x4D21D8L + strategies.group(charPtr(ou))) != 0) return 0xFF
        if (mem.u8(ou + 0x0E) != 7 && mem.u8(0x501C00L + mem.u32(ou)) >= mem.u8(0x505F74L)) return 0xFF
        if (mem.u8(ou + 0x0D) and 2 != 0) return 0xFF
        if (Units.health(mem, ou, 8) != 0) return 0xFF
        val k = attackShape(ou)
        return if (k == 2 || (k != 0xFF && k == diag)) o else 0xFF
    }

    /** 0x404FCB：陣營分類相同；我方（0）時格 ≥ 0x3C 才算……（照原版）。 */
    private fun sameTeam(side: Int, ou: Long): Boolean {
        if (effects.sideCategory(ou) != side) return false
        val s = mem.u8(ou + 4)
        if (side == 0) return s >= 0x3C
        if (s < 0x3C) return true
        if (mem.u8(ou + 5) < 5) return false
        return mem.u8(0x501AD8L + s) != 0
    }

    /** 0x40AE26：攻擊範圍四個型態碼各查表 0x43784A，有 2 → 2，否則 AND 起來（0xFF 起始）。 */
    private fun attackShape(u: Long): Int {
        val d = bf.range.descriptor(u)
        var acc = 0xFF
        for (i in 0 until 4) {
            val c = ((d shr (8 * i)) and 0xff).toInt()
            if (c == 0xFF) continue
            val v = mem.u8(0x43784AL + c)
            if (v == 0xFF) continue
            if (v == 2) return 2
            acc = acc and v
        }
        return acc
    }

    /**
     * 0x410F1C(目標, 攻擊方)：目標沒有健康狀態第 2 組時：先制特效 (0x5E, 0x78) → 用那個策略先打（0x41CECC，還沒移植）；
     * 特效 (0x1A, 0x29) 而且攻擊方在目標攻擊範圍內 → 目標先打（1）；否則 0。
     */
    private fun counterFirst(t: Int, a: Int): Int {
        val tu = unit(t)
        if (Units.health(mem, tu, 8) != 0) return 0
        val v = effects.value(tu, 0x5E, 0x78, 1, 0)
        if (v != 0L) gap("0x41CECC 先制策略")
        if (effects.value(tu, 0x1A, 0x29, 1, 1) == 0L) return 0
        val desc = bf.range.descriptor(tu)
        if (!inRange(tu, a, desc)) return 0
        gap("0x421D3D 先制面向")
        return 1
    }

    /** 0x412B30(單位, 目標)：[0x4B2C28] = 目標，0x436511(單位位置, 型態, 0, 0) 選到的就是目標。 */
    private fun inRange(u: Long, t: Int, desc: Long): Boolean {
        mem.setU8(0x4B2C28L, t)
        return bf.range.collect(u, pos(u), desc, 0, 0) == t
    }

    /** 0x4363F1（追擊類，特效 0x17 等）。還沒移植：沒有那些特效時回傳 false。 */
    private fun chase(u: Long, t: Int): Boolean {
        if (mem.u8(0x500E9BL) == 0x17 || effects.value(u, 0x17, 0x36, 1, 1) != 0L) gap("0x4363F1 追擊")
        return false
    }

    /**
     * 0x438EBD(格 X, 另一方, k)：X 還活著時，跟「另一方」同一邊（格號分類 0x42E2ED）、還能行動、這回合援護次數（+0x23）
     * 小於特效值（k = 0：(0x3B, 0x1F)，1：(0x71, 0x58)）而且 X 在攻擊範圍內（0x4091F4）的單位依序援護攻擊 X（0x41058D：
     * 轉向、+0x23 加 1、0x410F1C 決定先後、0x4064F1），X 倒下就停。
     */
    private fun support(x: Int, other: Long, k: Int) {
        val xu = unit(x)
        if (mem.u32(xu + 0x10) == 0L || mem.u8(0x505FDCL) != 0) return
        val list = ArrayList<Int>()
        for (s in 0 until 0xFA) {
            val us = unit(s)
            if (us == other || mem.u8(us + 0x0C) != 2) continue
            if (bf.search.hostileBySlot(us, other)) continue
            if (!canAct(us)) continue
            val r = (if (k == 0) effects.value(us, 0x3B, 0x1F, 1, 0) else effects.value(us, 0x71, 0x58, 1, 0)) and 0xff
            if (r == 0L || mem.u8(us + 0x23) >= r) continue
            mem.setU8(0x4B2C28L, x)
            if (bf.range.collect(us, bf.search.positionFor(us, 2), bf.range.descriptor(us), 0, 0) != x) continue
            list += s
        }
        list.forEachIndexed { i, s -> mem.setU8(0x500EA5L + i, s) }
        mem.setU8(0x500EA5L + list.size, 0xFF)
        for (s in list) {
            mem.setU16(0x500E9AL, 0)
            face(s, x)
            val us = unit(s)
            mem.setU8(us + 0x23, mem.u8(us + 0x23) + 1)
            val r = counterFirst(x, s)
            if (r != 0xFF) asOrigin(StrikeOrigin.SUPPORT) { if (r != 0) fight(x, s) else fight(s, x) }
            if (mem.u32(xu + 0x10) == 0L) break
        }
    }

    // ---- 0x4064F1 ----

    /**
     * 0x4064F1(a, b)：a 攻擊 b。設定戰鬥物件（0x406289），最多兩擊（每擊 0x4527FE：0x405DE1 算傷害、0x452907 套用；
     * 0x417983 追加；0x4060D2 決定再擊），攻擊方健康狀態第 2 組時停；最後 0x406B3C、0x42AB32(0)、0x406453 反擊。
     */
    fun fight(a: Int, b: Int) {
        if (mem.u8(0x500E9AL) == 1) face(a, b)
        setup(a, b)
        mem.setU8(F + 0x608, 0)
        while (true) {
            if (strikes >= 2) break
            strike()
            extra(b)
            if (!again()) break
            mem.setU8(F + 0x608, strikes + 1)
            if (Units.health(mem, unit(a), 8) != 0) break
        }
        val log = bf.cueLog
        if (log == null) wrapUp() else {
            val before = listOf(bf.cueUnit(a), bf.cueUnit(b.takeIf { it != 0xFE } ?: target(0)))
            val at = log.size
            wrapUp()
            log.addAll(at, before.distinctBy { it.slot }.map { hitAfter(it) }.filter { it.hpDelta != 0L }
                .map { BattleCue.HpChange(it) })
        }
        growth(0)
        if (mem.u8(0x500E9AL) == 0) counter()
    }

    /** 0x406252 → 0x406289(a, b, b 的位置, 擴散型態 0x407835)。 */
    private fun setup(a: Int, b: Int) {
        val au = unit(a)
        val type = bf.ai.spreadType(au)
        val bpos = if (b == 0xFE) 0 else pos(unit(b))
        mem.setU32(F + 0x0C, au)
        mem.setU32(F + 4, mem.u32(au))
        mem.setU32(F + 8, charPtr(au))
        for (i in 0 until 0x74) { mem.setU8(F + 0x84 + i, 0); mem.setU8(F + 0x254 + i, 0); mem.setU8(F + 0x430 + i, 0) }
        mem.setU32(F + 0x428, 0)
        mem.setU32(F + 0x42C, 0)
        mem.setU32(F + 0x600, if (mem.u8(au + 5) == 0) 1 else 0)
        mem.setU32(F + 0x604, 0)
        mem.setU32(F + 0x60C, 0)
        mem.setU32(F + 0x610, 0)
        val bb = if (b == 0xFE) mem.u8(F + 0x10) else b
        mem.setU8(F, a)
        mem.setU8(F + 1, bb)
        if (b != 0xFE) {
            for (i in 0 until 0x74) mem.setU8(F + 0x10 + i, 0xFF)
            mem.setU8(F + 0x10, bb)
            val list = bf.ai.spreadAt(au, bpos, type, 0)
            list.forEachIndexed { i, s -> mem.setU8(F + 0x11 + i, s) }
            mem.setU8(F + 0x11 + list.size, 0xFF)
        }
        mem.setU16(F + 0x425, bpos.toLong())
        mem.setU8(F + 0x424, type)
        if (effects.sideCategory(au) == 1) {                                   // 0x42B950：目前行動的友軍
            mem.setU32(0x4B5DF4L, mem.u32(au))
            mem.setU32(0x500AC4L, au)
        }
    }

    /** 0x4527FE：0x405DE1 算傷害、0x452907 套用。 */
    private fun strike() {
        computeDamage()
        val log = bf.cueLog
        if (log == null) { apply(); return }
        val attacker = bf.cueUnit(attackerSlot())
        val targets = ArrayList<Pair<CueUnit, Long>>()
        var i = 0
        while (target(i) != 0xFF) { targets += bf.cueUnit(target(i)) to damage(i); i++ }
        val crit = lastCrit
        val second = strikes > 0
        val wide = mem.u8(0x505FF4L) != 0
        apply()
        log += BattleCue.Strike(attacker, targets.map { hitAfter(it.first, it.second) }, origin, second, crit,
            mem.u32(unit(attacker.slot) + 0x10), if (wide) explosion(attacker.family) else null)
    }

    /** 0x40C1C3(A)：A = byte[0x4D2110 + 兵種系]；A < 2 不播；≤ 4 → Meff 58、≤ 6 → 59、7 → 0、其他 24。 */
    private fun explosion(family: Int): Int? {
        val a = mem.u8(0x4D2110L + if (family > 39) 0 else family)
        return when { a < 2 -> null; a <= 4 -> 58; a <= 6 -> 59; a == 7 -> 0; else -> 24 }
    }

    /**
     * 0x405DE1：每個目標：傷害 0x43BC5A(a, 目標, 0, 第 0 擊 ? ([0x492E04] ≠ 0) : 2)（含命中）；擴散的再乘強度（[0x505FF4]）。
     * 主目標還活著：會心（[0x500E9A] = 2 一定，否則擲 0x4287A8(0x40C7D8, 2)）：0x42AA2A 不成立 → 0，否則 + 傷害 × 率/2 %。
     * 第 1 擊時目標有 (0x31, 0x41) → 0。MP 盾 (0x32, 0x44)、0x414D70、0x42128A（扣錢換傷害）、最多目標 HP。經驗與五維。
     */
    private fun computeDamage() {
        for (i in 0 until 0x74) { mem.setU8(F + 0x84 + i, 0); mem.setU8(F + 0x254 + i, 0) }
        lastCrit = false
        var i = 0
        while (target(i) != 0xFF) {
            val t = target(i)
            mem.setU8(F + 1, t)
            val tu = unit(t)
            val tc = charPtr(tu)
            val flag = if (strikes == 0) (if (mem.u32(COUNTER_DEPTH) != 0L) 1 else 0) else 2
            val d = combat.damage(attackerUnit(), tu, 0, flag)
            var dmg = d.value
            val raw = d.raw
            if (mem.u8(0x505FF4L) != 0 && i != 0) {
                val x = percent(mem.u8(0x500E7CL + i).toLong(), dmg).let { if (it == 0L && dmg != 0L) 1 else it }
                if (dmg >= x) dmg = x
            }
            setDamage(i, dmg)
            if (i == 0 && mem.u32(unit(targetSlot()) + 0x10) > 0) {
                var rate: Long = 0x64
                var go = true
                if (mem.u8(0x500E9AL) != 2) {
                    rate = critRate()
                    if (rate <= 0x64) {
                        if (!combat.roll(rate.toInt(), 2)) go = false else rate += 0x64
                    }
                }
                if (go) {
                    if (mem.u8(0x500E9AL) != 2 && !critAllowed(tu)) setDamage(i, 0)
                    else setDamage(i, damage(i) + percent(damage(i), (rate.toInt() shr 1).toLong()))
                    mem.setU32(F + 0x604, 1)
                    lastCrit = true
                }
            }
            if (strikes > 0 && effects.value(tu, 0x31, 0x41, 1, 1) != 0L) setDamage(i, 0)
            if (damage(i) != 0L) {
                var hit = damage(i)
                var mp = mem.u16(tu + 0x14).toLong()
                val r = mpCut(tu)
                if (r != 0L) {
                    val x = percent(r, Equipment.maxMp(mem, charId(tc)))
                    val take = if (mp > x) 1L else 0L
                    val got: Long
                    if (mp >= take) { mp -= take; got = take } else { got = mp; mp = 0 }
                    setMpDamage(i, got)
                }
                if (effects.value(tu, 0x32, 0x44, 1, 1) != 0L && mp != 0L) {
                    if (mp < hit) hit = mp
                    else if (hit >= mem.u32(tu + 0x10)) hit = if (raw < mp) raw else mp
                    if (effects.value(tu, 0x32, 0x44, 1, 1) != 0L && hit >= mem.u32(tu + 0x10)) hit = mem.u32(tu + 0x10)
                    setMpDamage(i, mpDamage(i) + hit)
                    setDamage(i, 0)
                } else if (!buyOff(tu, i)) {
                    if (mem.u32(tu + 0x10) < hit) setDamage(i, mem.u32(tu + 0x10))
                }
            }
            val e = expGain(i)
            if (e > mem.u32(F + 0x428)) mem.setU32(F + 0x428, e)
            mem.setU32(F + 0x42C, mem.u32(F + 0x42C) + weaponExp(i))
            fiveExp(attackerChar(), mem.u32(F + 4), 0)                          // 0x422DDE
            mem.setU32(F + 0x430 + 4L * i, armorExp(i))
            val acted = 0x508A00L + t
            if (mem.u8(acted) != 0xFF) mem.setU8(acted, mem.u8(acted) + 1)
            targetFive(i)                                                      // 0x42A96D
            i++
        }
        attackerFive()                                                         // 0x40DC5C
        if (mem.u8(0x505FF4L) != 0) gap("0x40291D 擴散記錄")
    }

    /** 0x40C7D8：會心率 = (特效 (0x33, 0x31) bit 0 ? 100 : 0) + 0x405D0A(士氣攻防)。 */
    private fun critRate(): Long {
        val a = attackerUnit()
        val t = unit(targetSlot())
        val (atk, def) = combat.attackDefense(a, 4, t, 4, 0)
        var r = 0L
        if (effects.value(a, 0x33, 0x31, 3, 0) and 1L != 0L) r += 0x64
        return (r + ratio405D0A(atk, def)) and M
    }

    /** 0x405D0A(防, 攻)。 */
    private fun ratio405D0A(atk: Long, def: Long): Long = when {
        atk >= (def * 3 and M) -> 0x64L
        (def * 2 and M) < atk -> ((atk - def * 2) * 0x50 and M) / def + 0x14
        atk >= def -> ((atk - def) * 0x12 and M) / def + 2
        else -> 1L
    }

    /** 0x42AA2A：攻擊方有 (0x70, 0x34) 或目標沒有 (0x30, 0x41)。 */
    private fun critAllowed(tu: Long): Boolean =
        effects.value(attackerUnit(), 0x70, 0x34, 1, 1) != 0L || effects.value(tu, 0x30, 0x41, 1, 1) == 0L

    /** 0x414D70：特效 0xA2–0xA6（0x7E）任一 → 0x32。 */
    private fun mpCut(tu: Long): Long {
        for (k in 0 until 5) {
            val v = effects.value(tu, 0xA2 + k, 0x7E, 3, 0)
            if (v != 0L) return (v and 0xFFFFFF00L) or 0x32
        }
        return 0
    }

    /**
     * 0x42128A(目標, i)：目標有特效 (0x6B, 0x5B) 而且傷害 > 1：我方操作的目標要付 10 × (傷害 − 1) 錢（不夠就不換），
     * 傷害改成 1，回傳 true。
     */
    private fun buyOff(tu: Long, i: Int): Boolean {
        if (effects.value(tu, 0x6B, 0x5B, 1, 1) == 0L) return false
        val d = damage(i)
        if (d <= 1) return false
        if (mem.u8(unit(targetSlot()) + 0x0E) == 7) {
            val cost = ((d - 1) * 10) and M
            if (mem.u32(MONEY) < cost) return false
            mem.setU32(MONEY, mem.u32(MONEY) - cost)
        }
        setDamage(i, 1)
        return true
    }

    // ---- 經驗 ----

    /**
     * 0x4037A3(i)：我方攻擊方的經驗。打倒：（攻擊方特效 (0x40, 0x54) → 再行動旗標、擊倒數 +1、五維全 +1）主將（[0x496C96]）+0x30，
     * 否則 0x40 / max(等級差 + 2, 2)；沒打倒：2 × clamp(目標等級 − 自己等級, −1, 47) + 6。再乘經驗加成（0x42104F）。
     */
    private fun expGain(i: Int): Long {
        val player = mem.u32(F + 0x600) != 0L
        val la = mem.u8(attackerChar() + 0x2C)
        val tu = unit(targetSlot())
        val lt = mem.u8(charPtr(tu) + 0x2C)
        var exp = 0L
        val hp = mem.u32(tu + 0x10)
        if (damage(i) >= hp) {
            if (hp != 0L) killed(player)
            if (!player) return 0
            fiveAll(mem.u32(attackerUnit()))
            if (mem.u32(tu) == mem.u16(0x496C96L).toLong()) exp += 0x30
            else {
                var d = (la - lt) and 0xff
                if (d.toByte() < 0) d = 0
                exp += 0x40 / ((d + 2) and 0xff)
            }
        } else {
            if (!player) return 0
        }
        if (player) {
            var d = lt - la
            var b = d and 0xff
            if (b.toByte() < -1) b = 0xFF
            if (b.toByte() > 0x2F) b = 0x2F
            d = (d and 0xFFFFFF00.toInt()) or b
            exp = (exp + (d.toLong() * 2 + 6)) and M
            return expBonus(attackerChar(), exp, true, F)
        }
        return exp
    }

    /** 0x4290C8：打倒時：特效 (0x40, 0x54) 的值 > +0x24 → 再行動（+0x24 bit 7）；我方 → 擊倒數（武將 +0x35）+1。 */
    private fun killed(player: Boolean) {
        val a = attackerUnit()
        val v = effects.value(a, 0x40, 0x54, 1, 0)
        if (v != 0L && mem.u8(a + 0x24) < (v and 0xff)) mem.setU8(a + 0x24, mem.u8(a + 0x24) or 0x80)
        if (player && mem.u8(0x505FDCL) == 0) {
            val cp = charPtr(a)
            mem.setU16(cp + 0x35, (mem.u16(cp + 0x35) + 1).toLong())
        }
    }

    /** 0x42104F(值, 不加倍, 物件)：值 × (100 + 裝備經驗加成 0x407FAA) %；不加倍 = 0 或 [0x505FBC] ≠ 0 時再 0x403D5A。 */
    internal fun expBonus(cp: Long, v: Long, noDouble: Boolean, obj: Long): Long {
        val r = percent(v, (Equipment.bonus(mem, charId(cp), 8) and 0xff) + 0x64L)
        if (noDouble && mem.u8(0x505FBCL) == 0) return r
        var x = r
        val s = mem.u8(obj)
        if (mem.u8(unit(s) + 5) == 0 && mem.u8(0x501B00L + s) != 0) x = (x shl 1) and M
        if (mem.u8(0x500E9AL) == 1) x = (x shl 1) and M
        return x
    }

    /**
     * 0x403870(i)：武器經驗（我方、一般模式 0x403262）：武器（欄 0）是弓類（種類 0x18）以外時看 0x4067CE（0、10 才算）；
     * 有傷害 3（自己等級較高 2，會心 +1），沒傷害 1；再 0x42104F(…, 0)。
     */
    private fun weaponExp(i: Int): Long {
        if (!normalMode()) return 0
        val cp = attackerChar()
        val la = mem.u8(cp + 0x2C)
        val lt = mem.u8(charPtr(unit(targetSlot())) + 0x2C)
        if (mem.u32(F + 0x600) == 0L) return 0
        val w = mem.u8(cp + 0x2E)
        var ok = false
        if (w != 0xFF && mem.u8(ITEMS + 0x19L * w + 0x14) == 0x18) ok = true
        if (!ok) {
            val k = weaponType(w)
            ok = k == 0 || k == 0x0A
        }
        if (!ok) return 0
        val v = if (damage(i) != 0L || mpDamage(i) != 0L) {
            var c = 3
            if (la > lt) c--
            if (mem.u32(F + 0x604) != 0L) c++
            c
        } else 1
        return expBonus(cp, v.toLong(), false, F)
    }

    /** 0x403262：[0x505FDC] = 0、或 [0x4CE24B] = 1、或 [0x500AF1] = 1。 */
    internal fun normalMode() = mem.u8(0x505FDCL) == 0 || mem.u8(0x4CE24BL) == 1 || mem.u8(0x500AF1L) == 1

    /** 0x4067CE(道具)：道具資料 +0x11 → 武器類別（0x5C → 9、< 0x1A → 表 0x40684F、0x20–0x28、0xFE → 10，其他 0xFF）。 */
    internal fun weaponType(id: Int): Int {
        val v = mem.u8(ITEMS + 0x19L * id + 0x11)
        return when {
            v == 0x5C -> 9
            v < 0x1A -> mem.u8(0x40684FL + (v shr 1))
            v == 0x20 -> 0
            v == 0x21 -> 1
            v == 0x22 -> 2
            v == 0x23 -> 3
            v == 0x24 -> 4
            v == 0x25 -> 5
            v == 0x26 -> 6
            v == 0x27 -> 8
            v == 0x28 -> 7
            v == 0xFE -> 0x0A
            else -> 0xFF
        }
    }

    /** 0x403A8A(i)：目標是我方時的防具經驗：有傷害 4（攻擊方等級較低 3），沒傷害 1，再 0x42104F(…, 0, 物件 + 1)。 */
    private fun armorExp(i: Int): Long {
        if (!normalMode()) return 0
        val la = mem.u8(attackerChar() + 0x2C)
        val tu = unit(targetSlot())
        val tc = charPtr(tu)
        val lt = mem.u8(tc + 0x2C)
        if (mem.u8(tu + 5) != 0) return 0
        var v = 4
        if (damage(i) != 0L || mpDamage(i) != 0L) { if (la < lt) v-- } else v -= 3
        return expBonus(tc, v.toLong(), false, F + 1)
    }

    // ---- 五維經驗（表 0x508000，每個武將 10 bytes = 5 個 word） ----

    /** 0x42ACD2(武將, 模式)：武將 < 0x66 而且（模式 1 或已入隊）→ 表位址，否則 -1。 */
    internal fun fiveTable(ch: Long, mode: Int): Long {
        val c = (ch and 0xffff).toInt()
        if (c >= 0x66) return -1
        if (mode != 1 && mem.u8(Characters.addr(mem, c) + 0x2A) == 0xFF) return -1
        return 0x508000L + 10L * c
    }

    /**
     * 0x42AB8E(量, 表, 武將資料, 項)：五維 < 0xFF 時，表[項] += 量 + 特效 (0x45, 0x3A)（[0x500E9A] = 1 時量 ×2 或略過），
     * 在場而且 [0x501B00 + 格] ≠ 0 再加量。
     */
    internal fun addFive(amount0: Int, table: Long, cp: Long, idx: Int) {
        if (mem.u8(cp + 0x21 + idx) >= 0xFF) return
        var amount = amount0
        val e = if (mem.u8(Effects.GAME_MODE) == 3) effects.check(cp, 0x45, 0x3A, 1, 0).eax else effects.character(cp, 0x45, 0x3A, 1, 0).eax
        if (mem.u8(0x500E9AL) == 1) {
            if (mem.u8(0x505FDCL) == 0) amount *= 2
            else if (mem.u8(0x505F5CL) != 0) return
        }
        var add = (e + amount) and M
        val s = unitOfChar(cp)
        if (s != 0xFF && mem.u8(0x501B00L + s) != 0) add = (add + amount) and M
        val p = table + 2L * idx
        mem.setU16(p, (mem.u16(p) + add) and 0xffff)
    }

    /** 0x477ADC：武將在場（狀態 ≠ 0）的格號。 */
    internal fun unitOfChar(cp: Long): Int {
        val c = charId(cp)
        if (mem.u8(Effects.GAME_MODE) != 3) return 0xFF
        var s = 0
        while (s < 0xFA) {
            val u = unit(s)
            if (mem.u8(u + 0x0C) != 0 && mem.u32(u) == (c and 0x0FFF).toLong()) return s
            s++
            if (mem.u32(0x505FDCL) != 0L) while (s < 0x3C) s++
        }
        return 0xFF
    }

    /** 0x422DDE：攻擊方五維第 0 項 +1。 */
    private fun fiveExp(cp: Long, ch: Long, idx: Int) {
        val t = fiveTable(ch, 0)
        if (t < 0) return
        addFive(1, t, Characters.addr(mem, (ch and 0xfff).toInt()), idx)
    }

    /** 0x42A9C4(武將, 1)：五項各 +1（打倒時）。 */
    internal fun fiveAll(ch: Long) {
        val t = fiveTable(ch, 0)
        if (t < 0) return
        val cp = Characters.addr(mem, (ch and 0xfff).toInt())
        for (k in 0 until 5) addFive(1, t, cp, k)
    }

    /** 0x42A96D(i)：目標五維第 1 項 +1，沒受傷時第 3 項再 +1。 */
    private fun targetFive(i: Int) {
        val tu = unit(target(i))
        val t = fiveTable(mem.u32(tu), 0)
        if (t < 0) return
        val cp = Characters.addr(mem, (mem.u32(tu) and 0xfff).toInt())
        addFive(1, t, cp, 1)
        if (damage(i) == 0L && mpDamage(i) == 0L) addFive(1, t, cp, 3)
    }

    /** 0x40DC5C：攻擊方表 0x41A139[1..2] 的項：3 → 第 1 擊以後、4 → 有會心時 +1。 */
    private fun attackerFive() {
        val ch = mem.u32(F + 4)
        val t = fiveTable(ch, 0)
        if (t < 0) return
        val cp = Characters.addr(mem, (ch and 0xfff).toInt())
        for (k in 1 until 3) {
            val idx = mem.u8(0x41A139L + k)
            if ((idx == 3 && strikes >= 1) || (idx == 4 && mem.u8(F + 0x604) == 1)) addFive(1, t, cp, idx)
        }
    }

    /**
     * 0x42AB32(0 攻擊方／1 目標)：[0x505FA8] ≠ 0 時把五維經驗換成五維：項（表 0x41A139，攻擊方 0–2、目標 3–4）
     * 在武將 +2 的位元有設時，經驗 ≥ 需要（< 80：50；否則 (值 − 79) × 10 + 55）就扣掉、五維 +1（0x43A409 重算能力）。
     */
    private fun growth(k: Int) {
        val ch = if (k == 0) mem.u32(F + 4) else mem.u32(unit(targetSlot()))
        val t = fiveTable(ch, 0)
        if (t < 0) return
        val cp = Characters.addr(mem, (ch and 0xfff).toInt())
        val (from, to) = if (k == 0) 0 to 3 else 3 to 5
        for (j in from until to) {
            val idx = mem.u8(0x41A139L + j)
            growIdx(t, cp, idx)
        }
    }

    /** 0x423F4B(表, 武將資料, 項)：見 0x42AB32。 */
    internal fun growIdx(t: Long, cp: Long, idx: Int) {
        if (mem.u8(0x505FA8L) == 0) return
        while (true) {
            if ((1 shl idx) and mem.u8(cp + 2) == 0) break
            val v = mem.u8(cp + 0x21 + idx)
            if (v >= 0x6E) break
            val need = if (v < 0x50) 0x32 else (v - 0x4F) * 10 + 0x37
            val p = t + 2L * idx
            if (mem.u16(p) < need) break
            mem.setU16(p, (mem.u16(p) - need).toLong())
            mem.setU8(cp + 0x21 + idx, v + 1)
            gap("0x43A409 五維成長後重算")
            if (mem.u8(0x501A74L) == 0) break
        }
    }

    // ---- 套用 0x452907 ----

    /**
     * 0x452907：保護（0x43C402 特效 (0x57, 0x73) 的單位替別人擋，0x418205，還沒移植）、0x4526E7（畫面與會心台詞擲骰）、
     * 0x405966 套用。
     */
    private fun apply() {
        if (effects.value(attackerUnit(), 0x6E, 0x7D, 1, 0) == 0L) {
            var i = 0
            while (target(i) != 0xFF) {
                if (effects.value(unit(target(i)), 0x57, 0x73, 1, 0) != 0L) gap("0x418205 保護")
                i++
            }
        }
        mem.setU8(F + 1, target(0))
        // 0x4526E7：主目標暫時轉向攻擊方再轉回原方向（狀態上只有翻轉 = 朝東），會心時 [0x501A76] = 0 → 25% 機率說台詞
        // （只有畫面，但會用亂數）
        face(target(0), 0xFF)
        // 0x404388（戰鬥動畫，[0x501A75] = 0 時）：主目標還活著而且這擊沒傷害（沒中）→ 目標轉向攻擊方（畫面函式裡改了狀態）
        val t0 = unit(target(0))
        if (mem.u8(0x501A75L) == 0 && mem.u32(t0 + 0x10) != 0L && damage(0) == 0L && mpDamage(0) == 0L) face(target(0), attackerSlot())
        if (mem.u32(F + 0x604) != 0L && mem.u8(0x501A76L) == 0 && rng.chance(0x19)) {
            // 0x40C099：特別台詞表 0x48B230（21 個武將）以外的武將隨機挑 3 句之一
            val ch = mem.u32(F + 4)
            if ((0 until 0x15).none { mem.u32(0x48B230L + 4 * it) == ch }) rng.below(3)
        }
        applyAll()
    }

    /**
     * 0x405966：每個目標：沒傷害（沒中）→ 0x422026（特效 0x72／0x73 的反應）；有傷害 → 武器的狀態效果（0x40399F 降能力、
     * 0x472D6E 隨機降能力、0x4039F6 健康狀態、0x42119B）。扣 HP／MP（0x43F6DB／0x43F715），主目標的傷害累計到 [0x48E8BD]，
     * 防具經驗 0x4082DD(1)；有傷害而且還活著：0x416442、0x411072(1) 擊退；+0x0D 清 bit 5；0x42AB32(1)。
     */
    private fun applyAll() {
        var knock = 0
        var i = 0
        while (true) {
            val t = target(i)
            if (t == 0xFF) break
            mem.setU8(F + 1, t)
            var tu = unit(t)
            val au = attackerUnit()
            val dmg = damage(i)
            val mp = mpDamage(i)
            val armor = mem.u32(F + 0x430 + 4L * i)
            val c44 = mem.u8(0x500C44L)
            if (c44 < 1) {
                if (dmg == 0L && mp == 0L) {
                    if (mem.u8(0x505FF4L) != 0 && mem.u8(0x500E7CL) != 2 && mem.u32(tu + 0x10) != 0L) gap("0x42B7DA")
                    onMiss(au, tu)
                } else {
                    val s = mem.u8(0x500E9BL)
                    var victim = tu
                    if (s == 0 && effects.value(tu, 0x12, 0x2A, 1, 1) != 0L) victim = unit(attackerSlot())   // 0x4220B0
                    lowerStats(au, s, victim)
                    randomLower(au, s, victim)
                    inflict(au, s, victim)
                    if (strategyValue(s, 0x13) != 0 || effects.value(au, 0x11, 0x1D, 1, 1) != 0L) weaponStatus(victim, attackerChar())
                }
            }
            tu = unit(t)
            if (i == 0) mem.setU32(TOTAL, (mem.u32(TOTAL) + dmg) and M)
            setHp(tu, (mem.u32(tu + 0x10) - dmg) and M)
            setMp(tu, (mem.u16(tu + 0x14) - mp) and M)
            weaponExpAdd(charPtr(tu), 1, armor)
            if (dmg.toInt() > 0 && mem.u32(tu + 0x10) > 0) {
                // 0x416442：特效 (0x6C, 0x46) = 被打時自動用道具回復（道具系統 0x44F2AC，還沒移植）
                if (effects.value(tu, 0x6C, 0x46, 1, 0) != 0L) gap("0x416442 自動用道具")
                if (c44 < 1) {
                    val r = knockback(tu, au)
                    if (r && i == 0) knock++
                    if (knock != 0 && i != 0 && mem.u8(F + 0x11 + i) == 0xFF) gap("0x4111A5 擊退連鎖")
                }
            }
            mem.setU8(tu + 0x0D, mem.u8(tu + 0x0D) and 0x20.inv())
            growth(1)
            i++
        }
    }

    /** 0x436334(策略, id)：正在用的策略 = id 時取 0x4A7510 + 16·id 的 +0x0F。 */
    private fun strategyValue(s: Int, id: Int): Int = if (s == 0 || s != id) 0 else mem.u8(0x4A7510L + 16L * s + 0x0F)

    /** 0x43F6DB：HP = min(值, 上限)。 */
    internal fun setHp(u: Long, v: Long) {
        val max = Equipment.maxHp(mem, mem.u32(u).toInt())
        mem.setU32(u + 0x10, if (v > max) max else v)
    }

    /** 0x43F715：MP = min(值, 上限)（dword 寫入）。 */
    internal fun setMp(u: Long, v: Long) {
        val max = Equipment.maxMp(mem, mem.u32(u).toInt())
        mem.setU32(u + 0x14, if (v > max) max else v)
    }

    /** 0x40399F：攻擊方特效 6–0xB（碼表 0x437E19）或策略 8–0xD → 被害者對應能力降低（0x409821 → 0x414361 → 0x45AA37）。 */
    private fun lowerStats(au: Long, s: Int, victim: Long) {
        for (k in 0 until 6) {
            if (strategyValue(s, k + 8) != 0 || effects.value(au, k + 6, mem.u8(0x437E19L + k), 1, 1) != 0L) statDown(victim, k)
        }
    }

    /** 0x414361(單位, 項, 0, 1)：降低：狀態 > 3 → 3，否則 0。 */
    private fun statDown(u: Long, k: Int) {
        val cur = mem.u8(u + 0x18 + k)
        val v = if (cur > 3) 3 else 0
        Units.setStat(mem, mem.u32(u).toInt(), k, v, mem.u8(u + 4))
    }

    /** 0x472D6E：策略 0x0E 或特效 (0x0C, 0x5E) 的值（最多 6）個不同的隨機能力降低（亂數 % 6，重複就重擲）。 */
    private fun randomLower(au: Long, s: Int, victim: Long) {
        var n = strategyValue(s, 0x0E).toLong()
        if (n == 0L) n = effects.value(au, 0x0C, 0x5E, 1, 0)
        if (n == 0L) return
        var c = (n and 0xff).toInt()
        if (c > 6) c = 6
        val used = IntArray(8) { 0xFF }
        for (k in 0 until c) {
            var r: Int
            while (true) {
                r = rng.below(6)
                var dup = false
                for (j in 0 until 8) { if (used[j] == r) { dup = true; break }; if (j >= k) break }
                if (!dup) break
            }
            used[k] = r
            statDown(victim, r)
        }
    }

    /** 0x4039F6：健康狀態 k = 0–3：策略 0xF + k，或特效 0xD + k（碼表 0x437E1F）的值當機率（0x43786B）→ 設健康狀態（0x4240D6）。 */
    private fun inflict(au: Long, s: Int, victim: Long) {
        for (k in 0 until 4) {
            var ok = strategyValue(s, k + 0x0F) != 0
            if (!ok) {
                val v = effects.value(au, k + 0x0D, mem.u8(0x437E1FL + k), 1, if (k == 2) 0 else 1)
                if (v != 0L && combat.chanceRollPublic((v and 0xff).toInt(), 0)) ok = true
            }
            if (ok) setHealthBits(victim, 2 shl k)
        }
    }

    /** 0x42119B(被害者, 攻擊方武將)：k = 0–3：機率 = 武器等級 × 表 0x4211E8 + 表 0x4211EC（byte 運算），成立 → 健康狀態表 0x4211F0。 */
    private fun weaponStatus(victim: Long, cp: Long) {
        for (k in 0 until 4) {
            val lvl = mem.u8(cp + 0x2F)
            val ax = (lvl.toByte() * mem.u8(0x4211E8L + k).toByte()) and 0xffff
            val al = (ax + mem.u8(0x4211ECL + k)) and 0xff
            val rate = (ax and 0xff00) or al
            if (rng.chance(rate)) setHealthBits(victim, mem.u8(0x4211F0L + k))
        }
    }

    /** 0x4240D6(mask)：健康狀態 OR 上 mask 選到的組（表 0x4240CE）。 */
    internal fun setHealthBits(u: Long, mask: Int) {
        var m = mask
        var dl = 0
        for (k in 0 until 4) {
            m = m ushr 1
            if (m and 1 != 0) dl = dl or mem.u8(0x4240CEL + k)
        }
        mem.setU8(u + 0x1E, mem.u8(u + 0x1E) or dl)
    }

    /**
     * 0x422026(攻擊方, 目標)：沒中時：攻擊方特效 (0x72, 0x4A) → 0x422076(目標, 攻擊方, 8, 值)；目標還活著而且有 (0x73, 0x4A) →
     * 0x422076(攻擊方, 目標, 2, 值)。
     */
    private fun onMiss(au: Long, tu: Long) {
        val v = effects.value(au, 0x72, 0x4A, 1, 0)
        if (v != 0L) react(tu, au, 8, minOf((v and 0xff).toInt(), 0x64))
        if (mem.u32(tu + 0x10) != 0L) {
            val w = effects.value(tu, 0x73, 0x4A, 1, 0)
            if (w != 0L) react(au, tu, 2, minOf((w and 0xff).toInt(), 0x64))
        }
    }

    /**
     * 0x422076(受者, 對方, mask, 率)（ecx = 受者）：受者有特效 (0x12, 0x2A) → 狀態反彈給對方、mask = 0；
     * 0x4220D3：受者 HP > 0 時扣 HP × 率 %、設健康狀態 mask。
     */
    private fun react(victim: Long, other: Long, mask0: Int, rate: Int) {
        var mask = mask0
        if (effects.value(victim, 0x12, 0x2A, 1, 1) != 0L) {
            setHealthBits(other, mask)
            mask = 0
        }
        val hp = mem.u32(victim + 0x10)
        if (hp == 0L) return
        val d = percent(rate.toLong(), hp)
        setHealthBits(victim, mask)
        mem.setU32(victim + 0x10, (hp - d) and M)
    }

    /**
     * 0x411072(1, 目標, 攻擊方)：擊退。策略 0x16 或攻擊方特效 (0x61, 0x35)（(0x62, 0x35) 只加傷害不擊退）：
     * 目標健康時往離開攻擊方的方向推一格（格在地圖內、沒人、進得去），用 0x4594EA 移過去（[0x500AD3] = 1 穿越），回傳 true。
     */
    private fun knockback(tu: Long, au: Long): Boolean {
        val s16 = strategyValue(mem.u8(0x500E9BL), 0x16) != 0
        if (!s16) {
            if (effects.value(au, 0x62, 0x35, 0, 0) and 0xff != 0L) return false
            if (effects.value(au, 0x61, 0x35, 1, 1) == 0L) return false
        }
        if (mem.u8(0x500E9AL) == 1 || mem.u32(tu + 0x10) == 0L || Units.health(mem, tu, 8) != 0) return false
        val tp = pos(tu)
        val ap = pos(au)
        fun step(av: Int, tv: Int) = when { av == tv -> 0; av > tv -> -1; else -> 1 }
        val nx = ((tp and 0xff) + step(ap and 0xff, tp and 0xff)) and 0xff
        val ny = (((tp shr 8) and 0xff) + step((ap shr 8) and 0xff, (tp shr 8) and 0xff)) and 0xff
        val np = nx or (ny shl 8)
        if (nx >= bf.width || ny >= bf.height || bf.occupantAt(np) != 0xFF || bf.moveCost(np, mem.u8(tu + 4)) >= 0xFE) return false
        val saved = mem.u32(BattleField.CURRENT_CHAR)
        mem.setU8(0x500AD3L, 1)
        bf.scriptMove(mem.u8(tu + 4), nx, ny, 4)
        mem.setU8(0x500AD3L, 0)
        bf.turn(mem.u8(tu + 4) + 0x404, mem.u8(au + 4) + 0x404, 0xFF, 0)         // 0x421D3D
        mem.setU32(BattleField.CURRENT_CHAR, saved)
        return true
    }

    // ---- 0x417983、0x4060D2 ----

    /** 0x417983(b)：攻擊方特效 (0x5D, 0x77) → 用那個策略追加（0x4179B4，還沒移植）；施放不了時再打一擊。 */
    private fun extra(b: Int) {
        val v = effects.value(attackerUnit(), 0x5D, 0x77, 1, 0)
        if (v == 0L) return
        gap("0x4179B4 追加策略")
    }

    /**
     * 0x4060D2：再擊？[+1] = 主目標。特效 (0x35, 0x42) 而且第 0 擊 → 是；[0x492E04] > 0 → 否；已第 1 擊以後 → 否；
     * 否則擲 0x4287A8(0x405CB9, 0)（爆發攻防；攻擊方 (0x34, 0x42) → 100）。
     */
    private fun again(): Boolean {
        mem.setU8(F + 1, target(0))
        var r = true
        if (effects.value(attackerUnit(), 0x35, 0x42, 1, 0) != 0L && strikes < 1) r = true
        else if (mem.u32(COUNTER_DEPTH) != 0L) r = false
        else if (strikes > 1) r = false
        else {
            val a = attackerUnit()
            val t = unit(targetSlot())
            val rate = if (effects.value(a, 0x34, 0x42, 1, 1) != 0L) 0x64L else {
                val (atk, def) = combat.attackDefense(a, 3, t, 3, 0)
                ratio405D0A(atk, def)
            }
            if (!combat.roll(rate.toInt(), 0)) r = false
        }
        mem.setU32(F + 0x604, 0)
        return r
    }

    // ---- 0x406B3C 收尾 ----

    /**
     * 0x406B3C：[0x500C44] ≠ 2 時：反傷（目標特效 (0x13, 0x42)，0x440E06，最多留 1 HP）、吸血（策略 0x14 或特效 (0x14, 0x65)：
     * 累計傷害 × 值 %，最多 100%）、金錢（特效 (0x15, 0x5B)：打我方扣、打敵方加，最多 999999）。攻擊方 HP 有變就寫回。
     * 經驗 0x4088CD（升級還沒移植）、武器經驗 0x4082DD(0)；[0x48E8BD]、[0x500C48] 歸 0。
     */
    private fun wrapUp() {
        val au = attackerUnit()
        val ac = attackerChar()
        var change = 0L
        var newHp = 0L
        if (mem.u8(0x500C44L) != 2) {
            val (sum, hp2) = reflect()
            change = sum
            newHp = hp2
            var v = strategyValue(mem.u8(0x500E9BL), 0x14).toLong()
            if (v == 0L) v = effects.value(au, 0x14, 0x65, 1, 0)
            if (v != 0L) {
                var b = v and 0xff
                if (b > 0x64) b = 0x64
                v = (v and 0xFFFFFF00L) or b
                val heal = percent(v, mem.u32(TOTAL))
                change = mem.u32(au + 0x10)
                val max = Equipment.maxHp(mem, charId(ac))
                val s = (heal + newHp).toInt().toLong()
                newHp = (if (s > max.toInt().toLong()) max else s) and M
                change = (change - newHp) and M
            }
            if (effects.value(au, 0x15, 0x5B, 1, 1) != 0L) {
                val side = mem.u8(unit(targetSlot()) + 5)
                val amt = mem.u32(TOTAL)
                if (side >= 2) {
                    val m2 = (mem.u32(MONEY) + amt) and M
                    mem.setU32(MONEY, if (m2 >= 0xF423F) 0xF423F else m2)
                } else {
                    mem.setU32(MONEY, if (mem.u32(MONEY) > amt) mem.u32(MONEY) - amt else 0)
                }
            }
        }
        if (change != 0L) setHp(au, newHp)
        addExp(ac, mem.u8(ac + 0x2D) + mem.u32(F + 0x428))
        weaponExpAdd(ac, 0, mem.u32(F + 0x42C))
        mem.setU32(TOTAL, 0)
        mem.setU8(0x500C48L, 0)
    }

    /** 0x440E06：反傷 = Σ 目標傷害 × 目標特效 (0x13, 0x42) %；攻擊方 HP ≤ 反傷 → HP − 1。回傳 (反傷, 新 HP)。 */
    private fun reflect(): Pair<Long, Long> {
        var sum = 0L
        var i = 0
        while (target(i) != 0xFF) {
            val d = damage(i)
            if (d != 0L) {
                val v = effects.value(unit(target(i)), 0x13, 0x42, 1, 0)
                if (v != 0L) sum = (sum + percent(d, v)) and M
            }
            i++
        }
        val hp = mem.u32(attackerUnit() + 0x10)
        if (hp <= sum) sum = (hp - 1) and M
        return sum to ((hp - sum) and M)
    }

    /**
     * 0x4088CD(武將, 經驗, 1)：等級 < 100 時：經驗每滿 100 升一級（0x408D52）並扣 100；等級 ≥ 100 → +0x2D = 0xFF，否則 = 剩下的經驗。
     */
    internal fun addExp(cp: Long, exp0: Long) {
        if (mem.u8(cp + 0x2C) >= 0x64) return
        var exp = exp0
        while (exp >= 0x64) {
            levelUp(cp)
            exp -= 0x64
        }
        mem.setU8(cp + 0x2D, if (mem.u8(cp + 0x2C) >= 0x64) 0xFF else (exp and 0xff).toInt())
    }

    /**
     * 0x408D52(1, 1, 武將)：升一級（0x4073F3）；之後等級 / 20（最多 2）> 兵種階段（兵種 % 3，2 = 最高）時轉職（0x41EC1A）——
     * 但兵種要 ≥ 0x80 才會走到（有號比較），實際上不轉職。
     */
    private fun levelUp(cp: Long) {
        val from = mem.u8(cp + 0x2C)
        levelUp4073F3(cp, 1)
        bf.cueLog?.let { log ->
            val s = unitOfChar(cp)
            if (s != 0xFF) log += BattleCue.LevelUp(bf.cueUnit(s), from, mem.u8(cp + 0x2C))
        }
        val cls = mem.u8(cp + 0x2B)
        // 原版 `cmp al, 0xff; jg` 是有號比較：兵種 0–0x7F 一律跳出，所以 6.6 實際上不會自動轉職
        if (cls.toByte() > -1) return
        var tier = mem.u8(cp + 0x2C) / 20
        if (tier >= 3) tier = 2
        if (tier == 0) return
        val cur = cls % 3
        if (cur == 2 || tier <= cur) return
        promote(cp, tier - cur)
    }

    /**
     * 0x4073F3(武將, n, 顯示)：等級 + n（最多 255），每項能力（攻擊…MP，0–6）加 n 次每級成長（0x4250B6 → 0x406ECA）；
     * [0x505FF8] ≠ 0 時五維項改用 0x43A409（還沒移植）。等級 ≥ 100 → +0x2D = 0xFF。顯示的部分不做。
     */
    fun levelUp4073F3(cp: Long, n0: Int) {
        var n = n0
        val lvl = mem.u8(cp + 0x2C)
        if (((0xFF - n) and 0xff) < lvl) n = 0xFF - lvl
        mem.setU8(cp + 0x2C, (lvl + n) and 0xff)
        val ch = charId(cp)
        if (mem.u32(0x505FF8L) != 0L) gap("0x43A409 五維制的升級")
        for (i in 0 until 7) {
            val g = Stats.growth(mem, mem.u8(cp + 0x2B), i, ch)
            repeat(n) { Stats.add(mem, ch, i, g) }
        }
        if (mem.u8(cp + 0x2C) >= 0x64) mem.setU8(cp + 0x2D, 0xFF)
    }

    /**
     * 0x41EC1A(n, 武將)：武將在場才轉職：n 次 0x41D468（兵種 + 1，每項能力 + 2 × 新兵種的每級成長（0x413FAC，第 0 階不加））；
     * 之後裝備不能用的換掉（0x407FD4，還沒移植）。[0x505FC4] ≠ 0 時 0x4149CF（還沒移植）。
     */
    private fun promote(cp: Long, n: Int) {
        if (unitOfChar(cp) == 0xFF) return
        val ch = charId(cp)
        repeat(n) {
            mem.setU8(cp + 0x2B, mem.u8(cp + 0x2B) + 1)                             // 0x40E01F
            for (i in 0 until 7) Stats.add(mem, ch, i, promotionBonus(cp, i))
            for (k in 0 until 3) if (!canUseWeapon(cp, mem.u8(cp + 0x2E + 3 * k))) gap("0x407FD4 轉職後換裝備")
        }
        if (mem.u8(0x505FC4L) != 0) gap("0x4149CF 轉職")
    }

    /** 0x413FAC(項, 武將, 1)：我軍、兵種 ≤ 0x3B、不是第 0 階 → 2 × 兵種每級成長（0x425097），否則 0。 */
    private fun promotionBonus(cp: Long, i: Int): Int {
        if (mem.u8(cp + 0x2A) == 0xFF) return 0
        val cls = mem.u8(cp + 0x2B)
        if (cls > 0x3B || cls % 3 == 0) return 0
        return 2 * Stats.classGrowth(mem, cls, i, charId(cp))
    }

    /**
     * 0x4082DD(武將, 欄, 經驗)：欄 0（武器）、1（防具）有裝備時：經驗 = +0x30 + 量；每滿 (寶物 ? 200 : 100) 升一級（最多 9／5），
     * 寫回等級與經驗（滿級 0xFF）。升級時的畫面 0x4083F9 不做。
     */
    internal fun weaponExpAdd(cp: Long, slot: Int, add: Long) {
        if (slot > 1) return
        val id = mem.u8(cp + 0x2E + 3 * slot)
        if (id == 0xFF) return
        val treasure = Equipment.isTreasure(mem, id)
        val step = if (treasure) 0xC8L else 0x64L
        val max = if (treasure) 9 else 5
        var lvl = mem.u8(cp + 0x2F + 3 * slot)
        var exp = (mem.u8(cp + 0x30 + 3 * slot) + add) and M
        while (exp >= step && lvl.toByte() < max) {
            lvl++
            mem.setU8(cp + 0x2F + 3 * slot, lvl)
            exp -= step
        }
        mem.setU8(cp + 0x30 + 3 * slot, if (lvl.toByte() >= max) 0xFF else (exp and 0xff).toInt())
    }

    // ---- 反擊 0x406453 ----

    /**
     * 0x406453：反擊。[0x492E04] ≤ 1（1 時目標要有 (0x25, 0x30)），目標還能打（0x426B33），攻擊方沒有 (0x26, 0x34)，
     * 攻擊方在目標的攻擊範圍內（0x41CE0B、0x412B30）→ [0x492E04] + 1、轉向、0x417941 → 0x4064F1(目標, 攻擊方)。否則歸 0。
     */
    private fun counter() {
        val t = target(0)
        mem.setU8(F + 1, t)
        val tu = unit(t)
        val depth = mem.u32(COUNTER_DEPTH)
        val a = attackerSlot()
        val ok = depth <= 1 &&
            (depth == 0L || effects.value(tu, 0x25, 0x30, 1, 1) != 0L) &&
            canAct(tu) &&
            effects.value(attackerUnit(), 0x26, 0x34, 1, 1) == 0L &&
            inRange(tu, a, counterRange(tu))
        if (!ok) { mem.setU32(COUNTER_DEPTH, 0); return }
        mem.setU32(COUNTER_DEPTH, depth + 1)
        mem.setU8(0x501BFAL, ((depth + 1) and 0xff).toInt())
        face(t, a)
        if (effects.value(tu, 0x5F, 0x79, 1, 0) != 0L) gap("0x417941 反擊用策略")
        asOrigin(StrikeOrigin.COUNTER) { fight(t, a) }
    }

    /** 0x426B33 == 0：HP > 0 而且沒有健康狀態第 2 組。 */
    private fun canAct(u: Long) = mem.u32(u + 0x10) != 0L && Units.health(mem, u, 8) == 0

    /** 0x41CE0B：特效 (0x5F, 0x79) 的策略能用時用策略範圍，否則攻擊範圍。 */
    private fun counterRange(u: Long): Long {
        if (effects.value(u, 0x5F, 0x79, 1, 0) != 0L) gap("0x41CE0B 反擊策略範圍")
        return bf.range.descriptor(u)
    }

    companion object {
        private const val M = 0xFFFFFFFFL
        /** 戰鬥物件。 */
        const val F = 0x4927F0L
        /** 反擊深度。 */
        const val COUNTER_DEPTH = 0x492E04L
        /** 這次攻擊對主目標的累計傷害（吸血、金錢用）。 */
        const val TOTAL = 0x48E8BDL
        const val MONEY = 0x4B077CL
        /** 道具資料（0x4837C2）：0x49F820 + 0x19 × 編號。 */
        private const val ITEMS = 0x49F820L
    }
}
