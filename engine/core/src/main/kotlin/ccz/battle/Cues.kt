package ccz.battle

/**
 * 戰鬥演出用的依序紀錄（docs/battle.md「戰鬥演出」）。由 [Fight]、[Cast]、[BattleField] 在執行時順手記下，
 * 只讀記憶體、不擲亂數、不改狀態，所以不會影響跟原版比對的結果。畫面端（`ccz.anim.BattleAnim`）把它展開成時間軸。
 */

/** 某一刻的單位。side：0 我軍、1 友軍、2 敵軍；dir：0 北、1 東、2 南、3 西；family：兵種系（0x40BF0C）。 */
data class CueUnit(
    val slot: Int,
    val character: Int,
    val unitClass: Int,
    val side: Int,
    val x: Int,
    val y: Int,
    val dir: Int,
    val hp: Long,
    val maxHp: Long,
    val mp: Long,
    val maxMp: Long,
    val family: Int,
) {
    /** 虛弱（0x406AE4）：HP < 上限 1/5。旗標 0x20 的情形沒帶進來。 */
    val weak: Boolean get() = hp * 5 < maxHp
}

/** 這一擊／這次施放對一個目標的結果：[unit] 是之前的狀態。 */
data class CueHit(
    val unit: CueUnit,
    val hpAfter: Long,
    val mpAfter: Long,
    val xAfter: Int,
    val yAfter: Int,
    /** 策略效果碼（0x42269C 的 +0x401+i）；物理攻擊是 0。 */
    val effectCode: Int = 0,
    /** 策略物件 +0x108 的傷害（負數是回復）；物理攻擊是戰鬥物件的 HP 傷害。 */
    val value: Long = 0,
) {
    val hpDelta: Long get() = hpAfter - unit.hp
    val mpDelta: Long get() = mpAfter - unit.mp
    val defeated: Boolean get() = unit.hp > 0 && hpAfter == 0L
}

/** 這一擊怎麼來的。連擊另外看 [BattleCue.Strike.combo]。 */
enum class StrikeOrigin { NORMAL, COUNTER, SUPPORT }

sealed interface BattleCue {
    /** 一次物理打擊（0x452907 一次）。第 0 個目標是主目標，其餘是擴散。[attacker] 之前的狀態，[attackerHpAfter] 是套用後。 */
    data class Strike(
        val attacker: CueUnit,
        val targets: List<CueHit>,
        val origin: StrikeOrigin,
        /** 同一次攻擊的第二擊。 */
        val combo: Boolean,
        val critical: Boolean,
        val attackerHpAfter: Long,
        /** 擴散爆炸的 Meff（[0x505FF4] 而且兵種系的 A ≥ 2），沒有 = null。 */
        val explosion: Int? = null,
    ) : BattleCue {
        /** 主目標 HP、MP 都沒變 = 未命中／格擋。 */
        val blocked: Boolean get() = targets.firstOrNull()?.let { it.hpDelta == 0L && it.mpDelta == 0L } ?: true
    }

    /** 一次策略效果（0x4251BD 一次；雙重施放、多段會有好幾個）。 */
    data class Cast(
        val caster: CueUnit,
        val strategy: Int,
        val name: String,
        /** 策略類別（表 0x4D1570）與種類（策略資料 +0x0F）。 */
        val category: Int,
        val kind: Int,
        /** 主效果 Meff（表 0x4D1960；0x4D19F0 = 0xFF 時沒有）。 */
        val meff: Int?,
        /** 召喚動畫 McallNN（0x4D19F0 在 100–254）。 */
        val mcall: Int?,
        val critical: Boolean,
        val targets: List<CueHit>,
    ) : BattleCue

    /** 攻擊／策略收尾時的其他 HP 變化（反傷、吸血…）。 */
    data class HpChange(val hit: CueHit) : BattleCue

    data class LevelUp(val unit: CueUnit, val from: Int, val to: Int) : BattleCue

    /** 撤退、陣亡（0x4419B6 模式 0 閃爍、1 下沉、2 主將）。 */
    data class Retreat(val unit: CueUnit, val mode: Int) : BattleCue
}
