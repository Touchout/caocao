package ccz.desktop

import ccz.anim.AnimAssets
import ccz.anim.AnimFrame
import ccz.anim.AnimImage
import ccz.anim.EffectId
import ccz.anim.UnitSheet
import ccz.battle.Battle
import ccz.battle.BattleSetup
import ccz.battle.Sprites
import ccz.data.HexzMap
import ccz.data.HexzMap.Companion.TILE
import ccz.io.GameFiles
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

/** 把 [AnimFrame] 畫到戰場圖上（跟 App 的 BattleView 同樣的規則）。 */
class AnimRender(private val files: GameFiles, private val assets: AnimAssets, private val battle: Battle) {
    private val map = ImageIO.read(files.find(HexzMap.imagePath(battle.map.id)))
    private val cache = HashMap<Any, BufferedImage?>()

    private fun image(a: AnimImage): BufferedImage = when (a) {
        is AnimImage.Raw -> BufferedImage(a.pixmap.width, a.pixmap.height, BufferedImage.TYPE_INT_ARGB).also {
            it.setRGB(0, 0, a.pixmap.width, a.pixmap.height, a.pixmap.argb, 0, a.pixmap.width)
        }
        is AnimImage.Encoded -> keyOut(ImageIO.read(ByteArrayInputStream(a.bytes)))
    }

    private fun keyOut(src: BufferedImage): BufferedImage {
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until src.height) for (x in 0 until src.width) {
            val c = src.getRGB(x, y)
            out.setRGB(x, y, if (c ushr 24 == 0 || AnimAssets.isKey(c)) 0 else c)
        }
        return out
    }

    private fun unit(sheet: UnitSheet, index: Int) = cache.getOrPut(sheet to index) { runCatching { image(assets.unit(sheet, index)) }.getOrNull() }

    private fun effect(id: EffectId, index: Int): BufferedImage? = cache.getOrPut(id to index) {
        val clip = assets.clip(id) ?: return@getOrPut null
        if (clip.strip != null) {
            val all = cache.getOrPut(id) { image(AnimImage.Encoded(clip.strip!!)) }!!
            if ((index + 1) * clip.height > all.height) null else all.getSubimage(0, index * clip.height, clip.width, clip.height)
        } else clip.raw.getOrNull(index)?.let { image(AnimImage.Raw(it)) }
    }

    fun draw(frame: AnimFrame, slots: Set<Int>): BufferedImage {
        val img = BufferedImage(map.width, map.height, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.drawImage(map, 0, 0, null)
        for (u in battle.units) {
            if (u.hidden || u.slot in slots) continue
            val index = BattleSetup.spriteIndex(battle.data, u.character, u.unitClass, u.side, battle.imageOverrides)
            val f = Sprites.standFrame(u.direction)
            sprite(g, UnitSheet.MOV, index, f.index, f.mirror, u.x * TILE, u.y * TILE, 0, 0, 100, 0)
            sideBar(g, u.side.ordinal, u.x * TILE, u.y * TILE)
        }
        for (s in frame.units) {
            sprite(g, s.sheet, s.image, s.cell, s.mirror, s.px, s.py, s.tint, s.tintPct, s.alpha, s.clip)
            if (s.alpha == 100) sideBar(g, s.side, s.px, s.py)
        }
        for (e in frame.effects) {
            val b = effect(e.id, e.image) ?: continue
            val cx = if (e.screenCenter) img.width / 2 else e.cx
            val cy = if (e.screenCenter) img.height / 2 else e.cy
            val old = g.composite
            g.composite = java.awt.AlphaComposite.getInstance(java.awt.AlphaComposite.SRC_OVER, e.alpha / 100f)
            g.drawImage(b, cx - b.width / 2 + e.dx, cy - b.height / 2 + e.dy, null)
            g.composite = old
        }
        frame.cursor?.let { (x, y) ->
            g.color = Color.YELLOW
            g.stroke = java.awt.BasicStroke(3f)
            g.drawRect(x * TILE, y * TILE, TILE, TILE)
        }
        g.font = Font("WenQuanYi Zen Hei", Font.BOLD, 22)
        for (l in frame.labels) outlined(g, l.text, l.x - g.fontMetrics.stringWidth(l.text) / 2, l.y, Color(l.color, true), Color(l.shadow, true))
        frame.window?.let { w ->
            val x = w.x.coerceAtMost(img.width - 156)
            g.color = Color(16, 16, 40, 230)
            g.fillRect(x, w.y, 152, 60)
            g.color = Color(200, 180, 120)
            g.stroke = java.awt.BasicStroke(2f)
            g.drawRect(x, w.y, 152, 60)
            g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 16)
            g.color = Color.WHITE
            g.drawString(w.name, x + 8, w.y + 18)
            bar(g, x + 8, w.y + 26, "HP", w.hp, w.maxHp, Color(220, 60, 60))
            bar(g, x + 8, w.y + 42, "MP", w.mp, w.maxMp, Color(70, 120, 230))
        }
        frame.banner?.let { b ->
            val cols = img.width / TILE
            val n = Math.round(b.cover * cols)
            val x0 = if (b.fromRight) (cols - n) * TILE else 0
            for (y in 0 until img.height) for (x in x0 until minOf(img.width, x0 + n * TILE))
                if ((x + y) and 1 == 0) img.setRGB(x, y, b.wipeColor)
            val cy = img.height / 2
            b.title?.let { big(g, it, img.width / 2, cy, 48, b) }
            b.sub?.let { big(g, it, img.width / 2, cy + 56, 48, b) }
        }
        frame.title?.let { pill(g, it, img.width / 2, 8) }
        frame.message?.let { pill(g, it, img.width / 2, img.height - 56) }
        g.dispose()
        return img
    }

    private fun big(g: Graphics2D, text: String, cx: Int, y: Int, size: Int, b: ccz.anim.BannerOp) {
        g.font = Font("WenQuanYi Zen Hei", Font.BOLD, size)
        val shape = g.font.createGlyphVector(g.fontRenderContext, text).getOutline(cx - g.fontMetrics.stringWidth(text) / 2f, y.toFloat())
        g.stroke = java.awt.BasicStroke(10f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
        g.color = Color(b.outline2)
        g.draw(shape)
        g.stroke = java.awt.BasicStroke(5f, java.awt.BasicStroke.CAP_ROUND, java.awt.BasicStroke.JOIN_ROUND)
        g.color = Color(b.outline)
        g.draw(shape)
        g.color = Color(b.textColor)
        g.fill(shape)
    }

    private fun pill(g: Graphics2D, text: String, cx: Int, top: Int) {
        g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 24)
        val w = g.fontMetrics.stringWidth(text) + 40
        g.color = Color(0, 0, 0, 200)
        g.fillRect(cx - w / 2, top, w, 44)
        g.color = Color.WHITE
        g.drawString(text, cx - w / 2 + 20, top + 31)
    }

    private fun bar(g: Graphics2D, x: Int, y: Int, label: String, v: Long, max: Long, c: Color) {
        g.font = Font("WenQuanYi Zen Hei", Font.PLAIN, 12)
        g.color = Color.WHITE
        g.drawString("$label $v/$max", x + 70, y + 9)
        g.color = Color(60, 60, 60)
        g.fillRect(x, y, 64, 9)
        g.color = c
        g.fillRect(x, y, (64 * v.coerceIn(0, max) / max.coerceAtLeast(1)).toInt(), 9)
    }

    private fun outlined(g: Graphics2D, t: String, x: Int, y: Int, c: Color, shadow: Color) {
        g.color = shadow
        for (dx in -2..2) for (dy in -2..2) g.drawString(t, x + dx, y + dy)
        g.color = c
        g.drawString(t, x, y)
    }

    private fun sideBar(g: Graphics2D, side: Int, x: Int, y: Int) {
        g.color = listOf(Color(230, 60, 60), Color(240, 170, 40), Color(60, 120, 240))[side]
        g.fillRect(x + 2, y + TILE - 6, TILE - 4, 4)
    }

    private fun sprite(g: Graphics2D, sheet: UnitSheet, index: Int, cell: Int, mirror: Boolean, px: Int, py: Int,
                       tint: Int, pct: Int, alpha: Int, clip: Int) {
        val strip = unit(sheet, index) ?: return
        val size = sheet.size
        if ((cell + 1) * size > strip.height) return
        val h = if (clip > 0) clip else size
        val f = BufferedImage(size, h, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until h) for (x in 0 until size) {
            var c = strip.getRGB(if (mirror) size - 1 - x else x, cell * size + y)
            val a = c ushr 24
            if (a != 0) {
                var r = c shr 16 and 0xff
                var gg = c shr 8 and 0xff
                var b = c and 0xff
                if (pct > 0) {
                    r = (r * (100 - pct) + (tint shr 16 and 0xff) * pct) / 100
                    gg = (gg * (100 - pct) + (tint shr 8 and 0xff) * pct) / 100
                    b = (b * (100 - pct) + (tint and 0xff) * pct) / 100
                }
                c = ((a * alpha / 100) shl 24) or (r shl 16) or (gg shl 8) or b
            }
            f.setRGB(x, y, c)
        }
        val o = (size - TILE) / 2
        g.drawImage(f, px - o, py - o, null)
    }
}
