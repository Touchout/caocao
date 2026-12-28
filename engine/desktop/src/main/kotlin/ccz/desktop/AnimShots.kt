package ccz.desktop

import ccz.anim.AnimAssets
import ccz.anim.Animation
import ccz.anim.BattleAnim
import ccz.battle.BattleCue
import ccz.battle.BattleSession
import ccz.battle.BattleUnit
import ccz.battle.Side
import ccz.battle.Units
import ccz.data.ClassTables
import ccz.data.GameData
import ccz.data.HexzMap.Companion.TILE
import ccz.io.GameFiles
import ccz.script.ScriptEvent
import java.io.File
import javax.imageio.ImageIO

/**
 * 戰鬥演出的預覽：實際用引擎執行攻擊／策略（為了湊出暴擊、升級、撤退，事先改記憶體），展開成時間軸後輸出關鍵幀
 * out/shots/v080-*.png，並把攻擊、策略兩段的逐格 PNG 寫到 <幀目錄>/{attack,strategy}/NNN.png（給 ffmpeg 做 GIF）。
 * 用法：./gradlew :desktop:animShots --args="<遊戲目錄> <截圖目錄> <幀目錄> [關卡]"
 */
fun main(args: Array<String>) {
    val files = GameFiles(File(args[0]))
    val out = File(args[1]).apply { mkdirs() }
    val frameDir = File(args[2])
    val stage = args.getOrNull(3)?.toInt() ?: 0
    val data = GameData(files)
    val tables = ClassTables(files)

    fun session(): BattleSession {
        val s = BattleSession(files, data, tables, stage)
        while (true) {
            val e = s.next() ?: break
            if (e is ScriptEvent.Choice || e is ScriptEvent.YesNo) s.answer(1)
        }
        return s
    }

    class Scene(val session: BattleSession) {
        val battle = session.battle!!
        val field = battle.field
        val mem = field.mem
        val assets = AnimAssets(files, mem)
        val render = AnimRender(files, assets, battle)
        val anim = BattleAnim(mem, data, assets, battle.imageOverrides)
        fun player() = battle.units.first { !it.hidden && it.side == Side.PLAYER }
        fun enemy() = battle.units.first { !it.hidden && it.side == Side.ENEMY && mem.u8(character(it) + 0x2C) < 3 }
        /** 把 [t] 搬到 [a] 旁邊的空格。 */
        fun beside(a: BattleUnit, t: BattleUnit, distance: Int = 1) {
            val spot = listOf(1 to 0, -1 to 0, 0 to -1, 0 to 1).map { (dx, dy) -> a.x + dx * distance to a.y + dy * distance }
                .first { (x, y) -> x in 1 until battle.map.width - 1 && y in 1 until battle.map.height - 1 && battle.unitAt(x, y) == null }
            field.moveUnit(t.slot, spot.first, spot.second)
        }
        fun character(u: BattleUnit) = ccz.data.Characters.addr(mem, u.character)
    }

    /** 存 [anim] 裡第一個 tag 符合的畫面，裁 [w]×[h] 格（中心 = [at]）。 */
    fun shot(s: Scene, anim: Animation, name: String, at: Pair<Int, Int>, tag: (String) -> Boolean, w: Int = 9, h: Int = 7) {
        val f = anim.frames.firstOrNull { tag(it.tag) } ?: error("$name：沒有符合的畫面 ${anim.frames.map { it.tag }.distinct().take(200)}")
        val full = s.render.draw(f, anim.slots)
        val cw = minOf(w * TILE, full.width)
        val ch = minOf(h * TILE, full.height)
        val x = (at.first * TILE + TILE / 2 - cw / 2).coerceIn(0, full.width - cw)
        val y = (at.second * TILE + TILE / 2 - ch / 2).coerceIn(0, full.height - ch)
        // 上方標題、下方訊息照裁切後的畫面重畫：裁切前先不畫
        val crop = s.render.draw(f.copy(title = null, message = null), anim.slots).getSubimage(x, y, cw, ch)
        val img = java.awt.image.BufferedImage(cw, ch, java.awt.image.BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.drawImage(crop, 0, 0, null)
        g.setRenderingHint(java.awt.RenderingHints.KEY_TEXT_ANTIALIASING, java.awt.RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = java.awt.Font("WenQuanYi Zen Hei", java.awt.Font.PLAIN, 20)
        listOfNotNull(f.title?.let { it to 6 }, f.message?.let { it to ch - 40 }).forEach { (t, top) ->
            val tw = g.fontMetrics.stringWidth(t) + 24
            g.color = java.awt.Color(0, 0, 0, 200)
            g.fillRect((cw - tw) / 2, top, tw, 34)
            g.color = java.awt.Color.WHITE
            g.drawString(t, (cw - tw) / 2 + 12, top + 24)
        }
        g.dispose()
        ImageIO.write(img, "png", File(out, "v080-$name.png"))
        println("v080-$name.png（${f.tag}）")
    }

    fun gifFrames(s: Scene, anim: Animation, name: String, at: Pair<Int, Int>, from: Int = 0) {
        val dir = File(frameDir, name).apply { deleteRecursively(); mkdirs() }
        anim.frames.drop(from).take(60).forEachIndexed { i, f ->
            val full = s.render.draw(f, anim.slots)
            val cw = 7 * TILE
            val ch = 6 * TILE
            val x = (at.first * TILE + TILE / 2 - cw / 2).coerceIn(0, full.width - cw)
            val y = (at.second * TILE + TILE / 2 - ch / 2).coerceIn(0, full.height - ch)
            ImageIO.write(s.render.draw(f.copy(title = null, message = null), anim.slots).getSubimage(x, y, cw, ch),
                "png", File(dir, "%03d.png".format(i)))
        }
        println("$name：${anim.frames.size} 個 tick")
    }

    fun summary(cues: List<BattleCue>) = cues.joinToString("\n  ", "  ") {
        when (it) {
            is BattleCue.Strike -> "打擊 ${it.attacker.character}→${it.targets.map { h -> "${h.unit.character} HP ${h.unit.hp}→${h.hpAfter}" }} ${it.origin} 連擊=${it.combo} 暴擊=${it.critical}"
            is BattleCue.Cast -> "策略 ${it.strategy} ${it.name} meff=${it.meff} mcall=${it.mcall} ${it.targets.map { h -> "${h.unit.character} 碼 ${h.effectCode} HP ${h.unit.hp}→${h.hpAfter}" }}"
            is BattleCue.HpChange -> "HP 變化 ${it.hit.unit.character} ${it.hit.unit.hp}→${it.hit.hpAfter}"
            is BattleCue.LevelUp -> "升級 ${it.unit.character} ${it.from}→${it.to}"
            is BattleCue.Retreat -> "撤退 ${it.unit.character} 模式 ${it.mode}"
        }
    }

    if (System.getenv("CCZ_LIST") != null) {
        for (n in 0..12) runCatching {
            val st = BattleSession(files, data, tables, n)
            while (true) { val e = st.next() ?: break; if (e is ScriptEvent.Choice || e is ScriptEvent.YesNo) st.answer(1) }
            val us = st.battle!!.units.filter { !it.hidden }
            println("S_$n " + us.groupBy { it.side }.mapValues { (_, v) -> v.take(5).map { u -> "${u.character}:${data.characters[u.character].name}(Lv${st.mem.u8(ccz.data.Characters.addr(st.mem, u.character) + 0x2C)})" } })
        }.onFailure { println("S_$n $it") }
        return
    }

    // 1. 一般攻擊（含反擊）
    run {
        val s = Scene(session())
        val a = s.player()
        val t = s.enemy()
        s.beside(a, t)
        val c = s.field.playerAttack(a.slot, t.slot)
        println("攻擊：\n" + summary(c.cues))
        val anim = s.anim.build(c.cues)
        shot(s, anim, "attack", t.x to t.y, { it.startsWith("strike:") && it.split(':')[2] == "hit" })
        shot(s, anim, "number", t.x to t.y, { it.startsWith("strike:") && ":number:" in it })
        gifFrames(s, anim, "attack", t.x to t.y)
    }
    // 2. 暴擊 + 升級 + 撤退
    run {
        val s = Scene(session())
        val a = s.player()
        val t = s.enemy()
        s.beside(a, t)
        s.mem.setU16(0x500E9AL, 2)                       // 一定暴擊
        s.mem.setU8(s.character(a) + 0x2D, 99)           // 差 1 經驗升級
        s.mem.setU32(Units.unit(t.slot) + 0x10, 1)       // 一下打倒
        val (x, y) = t.x to t.y
        val c = s.field.playerAttack(a.slot, t.slot)
        println("暴擊：\n" + summary(c.cues))
        val anim = s.anim.build(c.cues)
        shot(s, anim, "critical", x to y, { it == "strike:crit:windup:15" })
        shot(s, anim, "critical-hit", x to y, { it.startsWith("strike:crit:number") })
        shot(s, anim, "levelup", a.x to a.y, { it.startsWith("levelup:message") })
        shot(s, anim, "retreat", x to y, { it == "retreat:blink:0" })
        // 下沉（模式 1，劇本 0x31）：同一個撤退紀錄換模式來畫
        val sink = s.anim.build(c.cues.filterIsInstance<BattleCue.Retreat>().map { it.copy(mode = 1) })
        shot(s, sink, "retreat-sink", x to y, { it == "retreat:sink:8" })
    }
    // 3. 主將撤退（模式 2）
    run {
        val s = Scene(session())
        val a = s.enemy()
        val t = s.player()
        s.beside(t, a)
        s.mem.setU16(0x500E9AL, 2)
        s.mem.setU32(Units.unit(t.slot) + 0x10, 1)
        val (x, y) = t.x to t.y
        val c = s.field.playerAttack(a.slot, t.slot)
        println("主將撤退：\n" + summary(c.cues))
        shot(s, s.anim.build(c.cues), "retreat-general", x to y, { it == "retreat:white:6" })
    }
    // 4. 策略：火（灼熱系）、水（水系）。找不到會的兵種時改施放者兵種（只為了預覽）
    for ((label, ids) in listOf("fire" to listOf(0, 1), "water" to listOf(6, 7), "summon-fire" to listOf(3), "summon-water" to listOf(9))) {
        val s = Scene(session())
        val a = s.player()
        val t = s.enemy()
        val cp = s.character(a)
        val au = Units.unit(a.slot)
        s.mem.setU8(cp + 0x2C, 40)
        s.mem.setU32(au + 0x14, 90)
        var chosen: Int? = null
        for (cls in listOf(s.mem.u8(cp + 0x2B)) + (0 until 0x50)) {
            s.mem.setU8(cp + 0x2B, cls)
            val menu = s.field.cast.menu(au)
            chosen = ids.firstOrNull { it in menu }
            if (chosen != null) break
        }
        val id = chosen ?: error("沒有兵種會 $label 系策略")
        // 有些策略看地形（水系要在水邊）：找一個打得到的位置
        val w = s.battle.map.width
        val spot = (0 until w * s.battle.map.height).asSequence().map { it % w to it / w }.firstOrNull { (x, y) ->
            if (x < 3 || x >= w - 6 || y < 3 || y >= s.battle.map.height - 4) return@firstOrNull false
            if (s.battle.unitAt(x, y) != null || s.battle.unitAt(x + 2, y) != null) return@firstOrNull false
            s.field.moveUnit(a.slot, x + 2, y)
            s.field.moveUnit(t.slot, x, y)
            t.slot in s.field.cast.targets(au, id)
        }
        if (spot == null) { println("$label：地圖上找不到能用的位置"); continue }
        s.mem.setU8(0x4B2C28L, t.slot)
        val (x, y) = t.x to t.y
        val c = s.field.playerCast(a.slot, id, t.slot)
        println("$label：\n" + summary(c.cues))
        val anim = s.anim.build(c.cues)
        val kind = if (label.startsWith("summon")) "mcall" else "meff"
        val meff = anim.frames.indices.filter { anim.frames[it].tag.startsWith(kind) }
        val pick = anim.frames[meff[meff.size / 2]].tag
        shot(s, anim, "strategy-$label", x to y, { it == pick })
        if (label == "fire") gifFrames(s, anim, "strategy", x to y, from = 8)
    }
    // 5. 回合切換
    run {
        val s = Scene(session())
        for ((name, side) in listOf("turn-player" to 0, "turn-enemy" to 2)) {
            val anim = s.anim.turnBanner(2, side, false)
            val tag = if (side == 0) "banner:turn:5" else "banner:title:5"
            ImageIO.write(s.render.draw(anim.frames.first { it.tag == tag }, emptySet()), "png", File(out, "v080-$name.png"))
            println("v080-$name.png")
        }
    }
}
