package ccz.anim

import ccz.battle.BattleCue
import ccz.battle.BattleSetup
import ccz.battle.CueHit
import ccz.battle.CueUnit
import ccz.battle.Side
import ccz.battle.StrikeOrigin
import ccz.data.GameData
import ccz.script.EngineMemory
import ccz.text.Zh

/** 一個畫面裡的一個演出中單位。[px]/[py] = 格左上角的地圖像素（48×48 一格）；64×64 的攻擊圖畫在 (px−8, py−8)。 */
data class SpriteOp(
    val slot: Int,
    val side: Int,
    val sheet: UnitSheet,
    /** 人物圖檔編號。 */
    val image: Int,
    val cell: Int,
    val mirror: Boolean,
    val px: Int,
    val py: Int,
    /** 疊色（0xRRGGBB）與濃度 %。 */
    val tint: Int = 0,
    val tintPct: Int = 0,
    val alpha: Int = 100,
    /** 只畫上面幾列（撤退下沉）；0 = 全部。 */
    val clip: Int = 0,
)

/** 一張效果圖：中心 (cx, cy)（地圖像素），再加 (dx, dy)；[screenCenter] = 畫在畫面中央。 */
data class FxOp(val id: EffectId, val image: Int, val cx: Int, val cy: Int, val dx: Int, val dy: Int, val alpha: Int,
                val screenCenter: Boolean = false)

/** 跳出的數字（置中在 [x]，基線附近 [y]），顏色 ARGB。 */
data class LabelOp(val x: Int, val y: Int, val text: String, val color: Int, val shadow: Int)

/** 目標旁的 HP 小視窗（0x450033 的簡化版）。 */
data class HpWindow(val x: Int, val y: Int, val name: String, val side: Int, val hp: Long, val maxHp: Long, val mp: Long, val maxMp: Long)

/** 回合切換：[cover] 0–1 = 網點蓋住的欄比例（[fromRight] 由右邊開始）。 */
data class BannerOp(val title: String?, val sub: String?, val textColor: Int, val outline: Int, val outline2: Int,
                    val wipeColor: Int, val cover: Float, val fromRight: Boolean)

/** 一個 tick（50 ms）的畫面。[units] 沒列到的演出中單位不畫。 */
data class AnimFrame(
    val units: List<SpriteOp> = emptyList(),
    val effects: List<FxOp> = emptyList(),
    val labels: List<LabelOp> = emptyList(),
    val window: HpWindow? = null,
    val title: String? = null,
    val message: String? = null,
    val cursor: Pair<Int, Int>? = null,
    val banner: BannerOp? = null,
    /** 除錯／截圖用的段落名稱。 */
    val tag: String = "",
)

/** [frames] 一格一個 tick；[slots] = 演出中由這裡負責畫的單位（畫面不要照目前狀態畫它們）。 */
class Animation(val frames: List<AnimFrame>, val slots: Set<Int>)

/**
 * 把 [BattleCue] 展開成時間軸（docs/battle.md「戰鬥演出」）。時間單位 1 tick = 50 ms。
 * 表上沒有的時間（擦入、訊息停留、淡出、主效果後的停頓）是推測，常數標在下面。
 */
class BattleAnim(
    private val mem: EngineMemory,
    private val data: GameData,
    private val assets: AnimAssets,
    private val imageOverrides: Map<Int, Int>,
) {
    private class State(val unit: CueUnit, var x: Int, var y: Int, var dir: Int, var hp: Long, var mp: Long, var gone: Boolean = false)

    private val states = LinkedHashMap<Int, State>()
    private val frames = ArrayList<AnimFrame>()
    /** 目前整段的標題。 */
    private var title: String? = null

    fun build(cues: List<BattleCue>): Animation {
        states.clear()
        frames.clear()
        for (c in cues) for (u in involved(c)) states.getOrPut(u.slot) { State(u, u.x, u.y, u.dir, u.hp, u.mp) }
        var previous: BattleCue? = null
        for (c in cues) {
            when (c) {
                is BattleCue.Strike -> strike(c)
                is BattleCue.Cast -> cast(c, previous)
                is BattleCue.HpChange -> { title = null; hpWindow(c.hit) }
                is BattleCue.LevelUp -> levelUp(c)
                is BattleCue.Retreat -> retreat(c)
            }
            previous = c
        }
        return Animation(frames.toList(), states.keys.toSet())
    }

    private fun involved(c: BattleCue): List<CueUnit> = when (c) {
        is BattleCue.Strike -> listOf(c.attacker) + c.targets.map { it.unit }
        is BattleCue.Cast -> listOf(c.caster) + c.targets.map { it.unit }
        is BattleCue.HpChange -> listOf(c.hit.unit)
        is BattleCue.LevelUp -> listOf(c.unit)
        is BattleCue.Retreat -> listOf(c.unit)
    }

    private fun name(u: CueUnit) = Zh.toTraditional(data.characters.getOrNull(u.character)?.name ?: "")

    private fun image(u: CueUnit) =
        BattleSetup.spriteIndex(data, u.character, u.unitClass, Side.entries[u.side.coerceIn(0, 2)], imageOverrides)

    private fun sprite(s: State, sheet: UnitSheet, cell: Int, mirror: Boolean = false, offX: Int = 0, offY: Int = 0) =
        SpriteOp(s.unit.slot, s.unit.side, sheet, image(s.unit), cell, mirror, s.x * TILE + offX, s.y * TILE + offY)

    /** 一般站立（虛弱時 mov 9）。 */
    private fun stand(s: State, dir: Int = s.dir): SpriteOp =
        if (s.hp * 5 < s.unit.maxHp) sprite(s, UnitSheet.MOV, 9) else pose(s, dir)

    private fun pose(s: State, dir: Int) = sprite(s, UnitSheet.MOV, when (dir) { 0 -> 7; 2 -> 6; else -> 8 }, dir == 1)

    /** Unit_atk：朝南 0–3、朝北 4–7、朝西 8–11，東 = 西翻轉。 */
    private fun attackSprite(s: State, dir: Int, f: Int) =
        sprite(s, UnitSheet.ATK, when (dir) { 0 -> 4; 2 -> 0; else -> 8 } + f, dir == 1)

    /** Unit_spc 0–2 格擋。 */
    private fun block(s: State, dir: Int, offX: Int = 0, offY: Int = 0) =
        sprite(s, UnitSheet.SPC, when (dir) { 2 -> 0; 0 -> 1; else -> 2 }, dir == 1, offX, offY)

    /** 加一個 tick：演出中的單位預設畫站立，[override] 換掉某些單位。 */
    private fun emit(
        tag: String,
        override: List<SpriteOp> = emptyList(),
        hide: Set<Int> = emptySet(),
        effects: List<FxOp> = emptyList(),
        labels: List<LabelOp> = emptyList(),
        window: HpWindow? = null,
        message: String? = null,
        cursor: Pair<Int, Int>? = null,
    ) {
        val over = override.associateBy { it.slot }
        val units = states.values.mapNotNull { s ->
            val slot = s.unit.slot
            if (slot in hide) null else over[slot] ?: if (s.gone) null else stand(s)
        }
        frames += AnimFrame(units, effects, labels, window, title, message, cursor, null, tag)
    }

    private fun rgb(i: Int) = assets.palette[i]

    /** 數字：慢慢往上浮一點（原版停著不動，這裡保留浮動）。 */
    private fun number(s: State, value: Long, mp: Boolean, crit: Boolean, age: Int, line: Int = 0): LabelOp {
        val (c, sh) = if (mp) 0x45 to 0x18 else if (crit) 0x28 to 0x12 else 0x12 to 0x18
        return LabelOp(s.x * TILE + TILE / 2, s.y * TILE + 20 + line * 20 - minOf(age, 10), "${kotlin.math.abs(value)}", rgb(c), rgb(sh))
    }

    private fun numbers(s: State, h: CueHit, crit: Boolean, age: Int): List<LabelOp> {
        val out = ArrayList<LabelOp>()
        if (h.hpDelta != 0L) out += number(s, h.hpDelta, false, crit, age)
        if (h.mpDelta != 0L) out += number(s, h.mpDelta, true, false, age, out.size)
        return out
    }

    private fun apply(h: CueHit) {
        val s = states.getValue(h.unit.slot)
        s.hp = h.hpAfter
        s.mp = h.mpAfter
        s.x = h.xAfter
        s.y = h.yAfter
    }

    private fun window(s: State, hp: Long, mp: Long) =
        HpWindow(s.x * TILE + TILE, s.y * TILE, name(s.unit), s.unit.side, hp, s.unit.maxHp, mp, s.unit.maxMp)

    /** HP 視窗 0x450986：條分 5 步、每步 1 tick，停 4 tick。[apply] 掉最後狀態。 */
    private fun hpWindow(h: CueHit) {
        val s = states.getValue(h.unit.slot)
        val hp0 = s.hp
        val mp0 = s.mp
        if (h.hpAfter == hp0 && h.mpAfter == mp0) { apply(h); return }
        for (k in 1..HP_STEPS) emit("hp", window = window(s, hp0 + (h.hpAfter - hp0) * k / HP_STEPS, mp0 + (h.mpAfter - mp0) * k / HP_STEPS))
        repeat(4) { emit("hp", window = window(s, h.hpAfter, h.mpAfter)) }
        apply(h)
    }

    // ---------- 物理攻擊 0x404388 ----------

    private fun strike(c: BattleCue.Strike) {
        val a = states.getValue(c.attacker.slot)
        val main = c.targets.firstOrNull() ?: return
        val t = states.getValue(main.unit.slot)
        a.hp = c.attacker.hp
        val adir = direction(a.x, a.y, t.x, t.y, a.dir)
        val tdir = direction(t.x, t.y, a.x, a.y, t.dir)
        a.dir = adir
        title = "${name(a.unit)} " + when {
            c.combo -> "連擊"
            c.origin == StrikeOrigin.COUNTER -> "反擊"
            c.origin == StrikeOrigin.SUPPORT -> "援護攻擊"
            else -> "攻擊"
        } + if (c.critical) "（暴擊）" else ""
        // 0x441488（電腦方）：游標移到目標 4 tick（原版還先顯示攻擊範圍 4 tick，省略）
        if (a.unit.side != 0 && !c.combo && c.origin == StrikeOrigin.NORMAL) repeat(4) { emit("aim", cursor = t.x to t.y) }

        val family = a.unit.family.let { if (it > 39) 0 else it }
        val bow = mem.u8(FAMILY_B + family) == 1
        val t1 = (if (c.critical) 20 else 12) + (if (bow) 8 else 0)     // F1 的 tick
        val number = t1 + 5
        val restore = t1 + 13
        val end = t1 + 16
        val blocked = c.blocked
        val (ox, oy) = when (tdir) { 0 -> 0 to 1; 1 -> -1 to 0; 2 -> 0 to -1; else -> 1 to 0 }   // 「背向」
        val shift = if (blocked) 8 else if (c.critical) 8 else 4
        // 位移那一個 tick：目標 x ≥ 2 是第二個、x < 2 是第一個
        val shiftAt = t1 + 1 + if (t.x >= 2) 1 else 0
        for (k in 0 until end) {
            val ov = ArrayList<SpriteOp>()
            ov += when {
                k >= restore -> stand(a, adir)
                k < 2 -> pose(a, adir)
                k >= t1 + 2 -> attackSprite(a, adir, 3)
                k >= t1 + 1 -> attackSprite(a, adir, 2)
                k >= t1 -> attackSprite(a, adir, 1)
                else -> {
                    var sp = attackSprite(a, adir, if (bow && k >= 8) 1 else 0)
                    // 暴擊：tick 9–16 白色疊色每 tick +10%（0x40E9E5）
                    if (c.critical && k > 8) sp = sp.copy(tint = 0xFFFFFF, tintPct = if (k <= 16) minOf(70, (k - 8) * 10) else 0)
                    sp
                }
            }
            ov += if (k in (t1 + 1) until restore && t.hp > 0) {
                val off = if (k == shiftAt) shift else 0
                if (blocked) block(t, tdir, ox * off, oy * off)
                else {
                    var sp = sprite(t, UnitSheet.SPC, 3, false, ox * off, oy * off)
                    val i = k - (t1 + 1)
                    if (i < 2) sp = sp.copy(tint = 0xFF0000, tintPct = if (c.critical && i == 1) 80 else 40)
                    sp
                }
            } else stand(t, if (k < restore) tdir else t.dir)
            val labels = if (k in number until restore) numbers(t, main, c.critical, k - number) else emptyList()
            val phase = when { k < t1 + 1 -> "windup"; k < number -> "hit"; k < restore -> "number"; else -> "recover" }
            emit("strike:${if (c.critical) "crit" else if (blocked) "block" else "hit"}:$phase:$k", ov, labels = labels)
        }
        apply(main)

        // 擴散目標：每個等 4 tick → 反應格 → 2 tick → 數字
        val rest = c.targets.drop(1)
        if (rest.isNotEmpty()) {
            val shown = ArrayList<SpriteOp>()
            val labels = ArrayList<LabelOp>()
            for (h in rest) {
                val s = states.getValue(h.unit.slot)
                repeat(4) { emit("spread", shown, labels = labels) }
                c.explosion?.let { play(EffectId(false, it), listOf(s), tag = "explosion", keep = shown) }
                val d = direction(s.x, s.y, a.x, a.y, s.dir)
                val sp = if (h.hpDelta == 0L && h.mpDelta == 0L) block(s, d) else sprite(s, UnitSheet.SPC, 3)
                repeat(2) { emit("spread", shown + sp, labels = labels) }
                shown += sp
                labels += numbers(s, h, c.critical, 10)
            }
            repeat(8) { emit("spread", shown, labels = labels) }
            rest.forEach { apply(it) }
        }
        states.getValue(a.unit.slot).hp = c.attackerHpAfter
        // 打完後目標旁的 HP 視窗：條從擊前走到擊後
        t.hp = main.unit.hp
        t.mp = main.unit.mp
        hpWindow(main)
    }

    // ---------- 策略 ----------

    private fun center(s: State) = s.x * TILE + TILE / 2 to s.y * TILE + TILE / 2

    /** 播一個效果動畫（所有目標同時）。[onHit] 在事件 = 1 的格之後接手畫反應與數字。 */
    private fun play(
        id: EffectId,
        at: List<State>,
        tag: String,
        keep: List<SpriteOp> = emptyList(),
        screenCenter: Boolean = false,
        onHit: ((Int) -> Pair<List<SpriteOp>, List<LabelOp>>)? = null,
        caster: List<SpriteOp> = emptyList(),
    ): Int? {
        val clip = assets.clip(id) ?: return null
        var hit: Int? = null
        var age = 0
        clip.frames.forEachIndexed { index, f ->
            if (f.event == 1 && hit == null) hit = index
            repeat(clip.ticksPerFrame) {
                val fx = if (screenCenter) listOf(FxOp(id, f.image, 0, 0, f.dx, f.dy, f.alpha, true))
                else at.map { s -> val (x, y) = center(s); FxOp(id, f.image, x, y, f.dx, f.dy, f.alpha) }
                val reaction = if (hit != null) onHit?.invoke(age++) else null
                emit("$tag:$index", keep + caster + (reaction?.first ?: emptyList()), effects = fx,
                    labels = reaction?.second ?: emptyList(), message = castMessage)
            }
        }
        return hit
    }

    private var castMessage: String? = null

    private fun cast(c: BattleCue.Cast, previous: BattleCue?) {
        val a = states.getValue(c.caster.slot)
        val targets = c.targets.map { states.getValue(it.unit.slot) }
        val main = targets.firstOrNull() ?: return
        val strategy = Zh.toTraditional(c.name)
        title = "${name(a.unit)} 使用「$strategy」"
        castMessage = null
        val adir = if (c.category == 0x1C || c.category == 0x1D) 2 else direction(a.x, a.y, main.x, main.y, a.dir)
        a.dir = adir
        // 0x4218A9：多段（類別 0x1A、種類 0x19）跳過施法動作；多段的後續幾段也不重播
        val skip = (c.category == 0x1A && c.kind == 0x19) ||
            (c.category == 0x1A && previous is BattleCue.Cast && previous.strategy == c.strategy)
        if (!skip) {
            for (k in 0 until CAST_TICKS) {
                var sp = attackSprite(a, adir, if (c.critical && k < 8) 1 else 0)
                if (c.critical && k < 8) sp = sp.copy(tint = 0xFFFFFF, tintPct = minOf(70, (k + 1) * 10))
                emit("cast:$k", listOf(sp), message = if (k >= 8) strategy else null, cursor = main.x to main.y)
            }
        }
        val casterPose = if (skip) emptyList() else listOf(attackSprite(a, adir, 2))
        castMessage = strategy

        // 命中時的反應與數字（傷害 spc 3、回復 spc 4、未中格擋；狀態類不畫）
        fun reaction(age: Int): Pair<List<SpriteOp>, List<LabelOp>> {
            val sprites = ArrayList<SpriteOp>()
            val labels = ArrayList<LabelOp>()
            for ((h, s) in c.targets.zip(targets)) {
                when {
                    h.hpDelta < 0 || h.value > 0 -> sprites += sprite(s, UnitSheet.SPC, 3)
                    h.hpDelta > 0 || h.mpDelta > 0 -> sprites += sprite(s, UnitSheet.SPC, 4)
                    h.effectCode == 0 -> sprites += block(s, direction(s.x, s.y, a.x, a.y, s.dir))
                }
                labels += numbers(s, h, c.critical, age)
            }
            return sprites to labels
        }

        c.mcall?.let {
            play(EffectId(true, it), listOf(main), "mcall", screenCenter = c.category == 0x1C || c.category == 0x1D, caster = casterPose)
        }
        var hit: Int? = null
        var played = false
        c.meff?.let {
            hit = play(EffectId(false, it), targets, "meff", onHit = ::reaction, caster = casterPose)
            played = true
        }
        // 效果停留（推測）：主效果沒有命中格時，反應從這裡開始
        val changed = c.targets.any { it.hpDelta != 0L || it.mpDelta != 0L }
        val damaging = c.targets.any { it.effectCode in DAMAGE_CODES || it.hpDelta != 0L }
        if (damaging || (played && hit == null)) for (k in 0 until HOLD_TICKS) {
            val (sp, lb) = reaction(if (hit != null) 10 else k)
            emit("react:$k", casterPose + sp, labels = lb, message = strategy)
        }
        // 0x42269C：逐目標套用效果碼
        for ((h, s) in c.targets.zip(targets)) {
            val meff = codeEffect(h)
            if (meff != null) {
                repeat(4) { emit("aim", casterPose, cursor = s.x to s.y, message = strategy) }
                play(EffectId(false, meff), listOf(s), "code:${h.effectCode}")
            }
            if (changed) hpWindow(h) else apply(h)
        }
        castMessage = null
        repeat(4) { emit("cast:end") }
    }

    /** 效果碼 → Meff（docs/battle.md 表）。 */
    private fun codeEffect(h: CueHit): Int? = when (h.effectCode) {
        0 -> if (h.value == 0L) 45 else null
        0x42 -> 42
        0x43 -> 48
        in 0x44..0x47 -> 39 + (h.effectCode - 0x44)
        0x48 -> 43
        in 0x49..0x4C -> if (h.value >= h.unit.hp) null else listOf(49, 48, 50, 51)[h.effectCode - 0x49]
        in 0x52..0x55 -> 34 + (h.effectCode - 0x52)
        0x56, 0x58 -> 46
        0x57, 0x5B -> 38
        0x59, 0x5A -> 44
        else -> null
    }

    // ---------- 升級、撤退 ----------

    /** 升級（0x45778F 動作 0xB）：原地轉身 9 步 × 2 tick，停在舉手（spc 4），接訊息。 */
    private fun levelUp(c: BattleCue.LevelUp) {
        val s = states.getValue(c.unit.slot)
        title = null
        val turn = intArrayOf(2, 3, 0, 1)
        for (k in 0 until 9) repeat(2) { emit("levelup:turn:$k", listOf(pose(s, turn[k % 4]))) }
        val message = "${name(s.unit)}升為${c.to}級"
        repeat(MESSAGE_TICKS) { emit("levelup:message:$it", listOf(sprite(s, UnitSheet.SPC, 4)), message = message) }
    }

    /** 撤退（0x4419B6）：0 閃爍 12 tick；1 下沉 16 tick；2 主將閃爍加速、泛白、淡出。 */
    private fun retreat(c: BattleCue.Retreat) {
        val s = states.getValue(c.unit.slot)
        title = "${name(s.unit)} 撤退"
        val me = setOf(s.unit.slot)
        when (c.mode) {
            1 -> {
                repeat(4) { emit("retreat:sink:$it", listOf(pose(s, 2))) }
                for (k in 0 until 12) emit("retreat:sink:${k + 4}", listOf(sprite(s, UnitSheet.SPC, 0).copy(clip = 48 - 4 * k)))
            }
            2 -> {
                val weak = sprite(s, UnitSheet.MOV, 9)
                var k = 0
                fun blink(n: Int, times: Int) = repeat(times) {
                    repeat(n) { emit("retreat:blink:${k++}", listOf(weak)) }
                    repeat(n) { emit("retreat:blink:${k++}", hide = me) }
                }
                blink(3, 4)
                blink(1, 6)
                for (i in 0..10) emit("retreat:white:$i", listOf(weak.copy(tint = 0xFFFFFF, tintPct = i * 10)))
                for (i in 1..FADE_TICKS) emit("retreat:fade:$i", listOf(weak.copy(tint = 0xFFFFFF, tintPct = 100, alpha = 100 - i * 100 / FADE_TICKS)))
            }
            else -> repeat(2) { r ->
                repeat(3) { emit("retreat:blink:${r * 6 + it}", listOf(pose(s, s.dir))) }
                repeat(3) { emit("retreat:blink:${r * 6 + 3 + it}", hide = me) }
            }
        }
        s.gone = true
    }

    // ---------- 回合切換 0x44AC28 ----------

    /** side 0 = 我軍（由左往右蓋），2 = 敵軍（由右往左）。 */
    fun turnBanner(turn: Int, side: Int, last: Boolean): Animation {
        val mine = side == 0
        val name = if (mine) "我軍階段" else "敵軍階段"
        val sub = if (last) "最終回合" else "第${turn}回合"
        val out = ArrayList<AnimFrame>()
        fun add(tag: String, title: String?, subtitle: String?, cover: Float) {
            out += AnimFrame(banner = BannerOp(title, subtitle, rgb(0x12), rgb(if (mine) 0x24 else 0x35), rgb(if (mine) 0x2A else 0x3A),
                rgb(if (mine) 0x76 else 0x8A), cover, !mine), tag = tag)
        }
        for (i in 1..WIPE_TICKS) add("banner:in:$i", null, null, i.toFloat() / WIPE_TICKS)
        if (mine) {
            repeat(10) { add("banner:title:$it", name, null, 1f) }
            repeat(20) { add("banner:turn:$it", name, sub, 1f) }
        } else repeat(20) { add("banner:title:$it", name, null, 1f) }
        for (i in WIPE_TICKS - 1 downTo 0) add("banner:out:$i", null, null, i.toFloat() / WIPE_TICKS)
        return Animation(out, emptySet())
    }

    companion object {
        const val TICK_MS = 50L
        private const val TILE = 48
        private const val FAMILY_B = 0x4D2160L
        /** 施法動作：F0 停約 20 tick（0x4218A9）。 */
        private const val CAST_TICKS = 20
        private const val HP_STEPS = 5
        /** 推測值：回合切換擦入／擦出（5 tick = 250 ms）、主效果後停頓、升級訊息停留、主將淡出。 */
        private const val WIPE_TICKS = 5
        private const val HOLD_TICKS = 12
        private const val MESSAGE_TICKS = 24
        private const val FADE_TICKS = 8
        private val DAMAGE_CODES = setOf(0x40, 0x41, 0x50, 0x51)

        /** 0x435829 的方向（不寫記憶體）：上下距離大於左右時朝上下，否則朝左右；回傳 0 北、1 東、2 南、3 西。 */
        fun direction(ax: Int, ay: Int, bx: Int, by: Int, fallback: Int): Int {
            val dx = bx - ax
            val dy = by - ay
            return when {
                dx == 0 && dy == 0 -> fallback
                dx == 0 -> if (dy < 0) 0 else 2
                kotlin.math.abs(dy) > kotlin.math.abs(dx) -> if (dy < 0) 0 else 2
                else -> if (dx > 0) 1 else 3
            }
        }
    }
}
