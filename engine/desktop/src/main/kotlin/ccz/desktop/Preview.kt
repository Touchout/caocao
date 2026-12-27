package ccz.desktop

import ccz.battle.BattleSession
import ccz.battle.BattleSetup
import ccz.battle.Direction
import ccz.battle.Side
import ccz.battle.UnitInfo
import ccz.data.ClassTables
import ccz.data.GameData
import ccz.data.HexzMap
import ccz.data.HexzMap.Companion.TILE
import ccz.io.GameFiles
import ccz.script.ScriptEvent
import ccz.text.Zh
import java.awt.AlphaComposite
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO

/**
 * 把戰場開戰配置畫成 PNG（跟 Android 版 BattleView 同樣的規則）。
 * 用法：./gradlew :desktop:run --args="<遊戲目錄> <關卡編號> <輸出.png> [武將編號] [模式]"
 * 模式：combat:N（第 N 次電腦方攻擊／策略結果）、menu:x,y／strategies:x,y（把武將放到 (x,y) 畫我軍選單）、attack:x,y／cast:x,y（實際執行）。
 * 給了武將編號就顯示他的資料和移動範圍。第 5 個參數給 dialog:N 時，改畫第 N 句對話的對話框（版面同 App）。
 */
fun main(args: Array<String>) {
    val files = GameFiles(File(args[0]))
    val stage = args[1].toInt()
    val data = GameData(files)
    // 執行戰場劇本的開戰處理（選擇題一律選第一個／是），跟 App 一樣
    val session = BattleSession(files, data, ClassTables(files), stage)
    val dialogues = ArrayList<String>()
    val dialogueEvents = ArrayList<ScriptEvent.Dialogue>()
    val dump = System.getenv("CCZ_DUMP_EVENTS") != null
    while (true) {
        val e = session.next() ?: break
        if (dump) println("事件 " + e.toString().replace('\n', '/').take(160))
        when (e) {
            is ScriptEvent.Choice, is ScriptEvent.YesNo -> session.answer(1)
            is ScriptEvent.Dialogue -> {
                dialogues += Zh.toTraditional("${e.name}：${e.text.replace('\n', ' ')}")
                dialogueEvents += e
            }
            else -> {}
        }
    }
    val mode = args.getOrNull(4) ?: ""
    // combat:N：進入回合，玩家每回合直接結束，停在第 N 次攻擊／策略的結果（畫面跟 App 一樣飄數字）
    var combat: ScriptEvent.Combat? = null
    if (mode.startsWith("combat:")) {
        val want = mode.removePrefix("combat:").toInt()
        var n = 0
        session.startTurns()
        run loop@{
            repeat(400000) {
                when (val e = session.next()) {
                    null -> if (session.playerPhase) session.endPlayerPhase() else return@loop
                    is ScriptEvent.Choice, is ScriptEvent.YesNo -> session.answer(1)
                    is ScriptEvent.Combat -> if (++n == want) { combat = e; return@loop }
                    is ScriptEvent.BattleEnd -> return@loop
                    else -> {}
                }
            }
        }
    }
    val battle = session.battle!!
    val map = battle.map
    val mapImage = ImageIO.read(files.find(HexzMap.imagePath(map.id)))
    // menu:x,y／strategies:x,y：先把指定武將放到 (x, y)（只是預覽，不檢查移動範圍）
    val at = mode.substringAfter(':', "").split(',').mapNotNull { it.toIntOrNull() }
    if (at.size == 2) args.getOrNull(3)?.toInt()?.let { id -> battle.unitOf(id)?.let { battle.field.moveUnit(it.slot, at[0], at[1]) } }
    // attack:x,y／cast:x,y：放好之後實際執行玩家攻擊（第一個目標）或第一個可用策略，畫出結果
    if (at.size == 2 && (mode.startsWith("attack") || mode.startsWith("cast"))) battle.unitOf(args[3].toInt())?.let { u ->
        val f = battle.field
        val uu = ccz.battle.Units.unit(u.slot)
        combat = if (mode.startsWith("attack")) f.fight.targets(uu).firstOrNull()?.let { f.playerAttack(u.slot, it) }
        else f.cast.menu(uu).firstOrNull { f.cast.targets(uu, it).isNotEmpty() }?.let { s -> f.playerCast(u.slot, s, f.cast.targets(uu, s).first()) }
        println("未移植：" + session.vm.gaps.keys.filter { "0x4" in it }.take(6))
    }
    val units = battle.units.filter { !it.hidden }
    val focus = args.getOrNull(3)?.toInt()?.let { id -> units.firstOrNull { it.character == id } }

    val infoLines = focus?.let { UnitInfo.unit(data, battle.tables, map, it, battle.aiOf[it.character]) }
        ?: listOf(Zh.toTraditional(data.stageNames.getOrElse(stage) { "" }))
    val panel = 40 + infoLines.size * 30
    val img = BufferedImage(mapImage.width, mapImage.height + panel, BufferedImage.TYPE_INT_RGB)
    val g = img.createGraphics()
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.drawImage(mapImage, 0, 0, null)

    if (at.size != 2) focus?.let { u ->
        val r = battle.range(u)
        g.color = if (u.side == Side.ENEMY) Color(255, 60, 60, 90) else Color(60, 120, 255, 100)
        for ((x, y) in r.tiles()) g.fillRect(x * TILE, y * TILE, TILE, TILE)
    }

    val sprites = HashMap<Pair<Int, Direction>, BufferedImage?>()
    for (u in units) {
        val index = BattleSetup.spriteIndex(data, u.character, u.unitClass, u.side, battle.imageOverrides)
        val sprite = sprites.getOrPut(index to u.direction) {
            runCatching {
                val strip = ImageIO.read(ByteArrayInputStream(files.archive("Unit_mov.e5")[index]))
                val frame = ccz.battle.Sprites.standFrame(u.direction)
                val f = BufferedImage(TILE, TILE, BufferedImage.TYPE_INT_ARGB)
                for (y in 0 until TILE) for (x in 0 until TILE) {
                    val sx = if (frame.mirror) TILE - 1 - x else x
                    val rgb = strip.getRGB(sx, frame.index * TILE + y)
                    f.setRGB(x, y, if (rgb and 0xffffff == 0xF700FF) 0 else rgb)
                }
                f
            }.getOrNull()
        } ?: continue
        g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, if (u.hidden) 0.45f else 1f)
        g.drawImage(sprite, u.x * TILE, u.y * TILE, null)
        g.composite = AlphaComposite.SrcOver
        g.color = when (u.side) { Side.PLAYER -> Color(230, 60, 60); Side.ALLY -> Color(240, 170, 40); Side.ENEMY -> Color(60, 120, 240) }
        g.fillRect(u.x * TILE + 2, u.y * TILE + TILE - 6, TILE - 4, 4)
    }
    combat?.let { c ->
        g.font = Font("WenQuanYi Zen Hei", Font.BOLD, 20)
        for (h in c.hits) {
            val lines = ArrayList<Pair<String, Color>>()
            val dh = h.hpAfter - h.hpBefore
            val dm = h.mpAfter - h.mpBefore
            if (dh < 0) lines += "-${-dh}" to Color(255, 80, 80)
            if (dh > 0) lines += "+$dh" to Color(90, 230, 110)
            if (dm != 0L && !(h.character == c.attacker && dm < 0 && dh == 0L)) lines += "MP ${if (dm > 0) "+" else ""}$dm" to Color(110, 170, 255)
            if (h.defeated) lines += "撤退" to Color(255, 220, 120)
            lines.forEachIndexed { i, (t, col) ->
                val w = g.fontMetrics.stringWidth(t)
                val x = h.x * TILE + TILE / 2 - w / 2
                val y = h.y * TILE + 12 + i * 20
                g.color = Color.BLACK
                for (dx in -2..2) for (dy in -2..2) g.drawString(t, x + dx, y + dy)
                g.color = col
                g.drawString(t, x, y)
            }
        }
        val who = Zh.toTraditional(data.characters[c.attacker].name)
        val title = if (c.strategy == 0xFF) "$who 攻擊" else "$who 使用「${Zh.toTraditional(c.strategyName)}」"
        g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 24)
        val w = g.fontMetrics.stringWidth(title) + 40
        g.color = Color(0, 0, 0, 200)
        g.fillRect((img.width - w) / 2, 12, w, 44)
        g.color = Color.WHITE
        g.drawString(title, (img.width - w) / 2 + 20, 44)
        println("$title：" + c.hits.joinToString { "${Zh.toTraditional(data.characters[it.character].name)} HP ${it.hpBefore}→${it.hpAfter} MP ${it.mpBefore}→${it.mpAfter}${if (it.defeated) " 撤退" else ""}" })
    }
    // menu：我軍選單（攻擊目標標紅、選單框），跟 App 的 openMenu 一樣的判斷
    if (mode.startsWith("menu") || mode.startsWith("strategies")) focus?.let { u ->
        val f = battle.field
        val uu = ccz.battle.Units.unit(u.slot)
        val attack = f.fight.targets(uu)
        val castable = f.cast.menu(uu).filter { f.cast.targets(uu, it).isNotEmpty() }
        g.color = Color(255, 60, 60, 110)
        for (t in attack) { val tu = ccz.battle.Units.unit(t); g.fillRect(f.mem.u8(tu + 6) * TILE, f.mem.u8(tu + 7) * TILE, TILE, TILE) }
        val items = if (mode.startsWith("menu")) listOfNotNull("攻擊".takeIf { attack.isNotEmpty() }, "策略".takeIf { castable.isNotEmpty() }, "待機")
            else castable.take(9).map { "${Zh.toTraditional(f.cast.name(it))}　MP ${f.strategies.cost(it)}" } + "返回"
        g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 24)
        val bw = maxOf(220, items.maxOf { g.fontMetrics.stringWidth(it) } + 80)
        var y = (mapImage.height - items.size * 64) / 2
        for (it in items) {
            g.color = Color(40, 40, 80, 230)
            g.fillRoundRect((img.width - bw) / 2, y, bw, 52, 20, 20)
            g.color = Color.WHITE
            g.drawString(it, (img.width - bw) / 2 + 40, y + 35)
            y += 64
        }
        println("選單：$items；攻擊目標 ${attack.size}、會的策略 ${f.cast.menu(uu).map { f.cast.name(it) + "(" + f.cast.targets(uu, it).size + ")" }}；MP ${f.mem.u32(uu + 0x14)}")
    }
    args.getOrNull(4)?.takeIf { it.startsWith("dialog:") }?.let { arg ->
        val e = dialogueEvents[arg.removePrefix("dialog:").toInt()]
        val lines = Zh.toTraditional(e.text).split('\n')
        val face = 120
        val boxH = maxOf(face + 32, 30 * (lines.size + 1) + 32)
        val top = mapImage.height - boxH
        g.color = Color(10, 10, 30, 215)
        g.fillRect(0, top, img.width, boxH)
        var x = 16
        e.speaker?.let { sp ->
            runCatching {
                val f = ImageIO.read(ByteArrayInputStream(files.archive("E5/Face.e5")[session.face(sp)]))
                val k = BufferedImage(f.width, f.height, BufferedImage.TYPE_INT_ARGB)
                for (yy in 0 until f.height) for (xx in 0 until f.width) {
                    val rgb = f.getRGB(xx, yy); k.setRGB(xx, yy, if (rgb and 0xffffff == 0xF700FF) 0 else rgb)
                }
                g.drawImage(k, 16, top + 16, null)
                x += face + 16
            }
        }
        g.font = Font("WenQuanYi Zen Hei", Font.BOLD, 24)
        g.color = Color(255, 220, 120)
        g.drawString(Zh.toTraditional(e.speaker?.let { data.characters[it].name } ?: e.name), x, top + 40)
        g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 22)
        g.color = Color.WHITE
        lines.forEachIndexed { i, l -> g.drawString(l.trim(), x, top + 40 + 30 * (i + 1)) }
    }
    g.color = Color.BLACK
    g.fillRect(0, mapImage.height, img.width, panel)
    g.color = Color.WHITE
    g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 22)
    infoLines.forEachIndexed { i, line -> g.drawString(line, 16, mapImage.height + 34 + i * 30) }
    g.dispose()
    ImageIO.write(img, "png", File(args[2]))
    println("S_%03d 地圖 %d：%d 名武將、%d 名我軍、%d 句對話 → %s".format(stage, map.id, units.size, units.count { it.side == Side.PLAYER }, dialogues.size, args[2]))
    dialogues.take(8).forEach { println("  $it") }
    focus?.let { println("${data.characters[it.character].name} @(${it.x},${it.y}) 可到 ${battle.range(it).tiles().size} 格") }
}
