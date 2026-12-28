package ccz.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import ccz.anim.AnimAssets
import ccz.anim.AnimFrame
import ccz.anim.AnimImage
import ccz.anim.BannerOp
import ccz.anim.EffectId
import ccz.anim.FxOp
import ccz.anim.HpWindow
import ccz.anim.SpriteOp
import ccz.anim.UnitSheet
import ccz.data.HexzMap.Companion.TILE

/** 把演出的 [AnimFrame] 畫到 Canvas（跟桌面版 AnimRender 同樣的規則）。素材從玩家資料檔讀。 */
class AnimPainter(private val assets: AnimAssets, private val kit: UiKit? = null) {
    private val units = HashMap<Pair<UnitSheet, Int>, Bitmap?>()
    private val images = HashMap<Pair<EffectId, Int>, Bitmap?>()
    private val strips = HashMap<EffectId, Bitmap?>()
    private val paint = Paint()
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFakeBoldText = true; textAlign = Paint.Align.CENTER }

    private fun bitmap(a: AnimImage): Bitmap? = when (a) {
        is AnimImage.Raw -> Bitmap.createBitmap(a.pixmap.argb, a.pixmap.width, a.pixmap.height, Bitmap.Config.ARGB_8888)
        is AnimImage.Encoded -> BitmapFactory.decodeByteArray(a.bytes, 0, a.bytes.size)?.let { Art.keyOut(it) }
    }

    /** 人物圖直條（地圖上的一般站立也用這個，含沒有檔頭的 8bpp 項目）。 */
    fun unit(sheet: UnitSheet, index: Int): Bitmap? =
        units.getOrPut(sheet to index) { runCatching { bitmap(assets.unit(sheet, index)) }.getOrNull() }

    private fun effect(id: EffectId, index: Int): Bitmap? = images.getOrPut(id to index) {
        val clip = assets.clip(id) ?: return@getOrPut null
        val strip = clip.strip
        if (strip != null) {
            val all = strips.getOrPut(id) { bitmap(AnimImage.Encoded(strip)) } ?: return@getOrPut null
            if ((index + 1) * clip.height > all.height) null else Bitmap.createBitmap(all, 0, index * clip.height, clip.width, clip.height)
        } else clip.raw.getOrNull(index)?.let { bitmap(AnimImage.Raw(it)) }
    }

    fun sprite(canvas: Canvas, s: SpriteOp) {
        val strip = unit(s.sheet, s.image) ?: return
        val size = s.sheet.size
        if ((s.cell + 1) * size > strip.height) return
        val h = if (s.clip > 0) s.clip else size
        val o = (size - TILE) / 2
        val src = Rect(0, s.cell * size, size, s.cell * size + h)
        val dst = RectF((s.px - o).toFloat(), (s.py - o).toFloat(), (s.px - o + size).toFloat(), (s.py - o + h).toFloat())
        paint.alpha = s.alpha * 255 / 100
        paint.colorFilter = if (s.tintPct > 0) tint(s.tint, s.tintPct) else null
        canvas.save()
        if (s.mirror) canvas.scale(-1f, 1f, dst.centerX(), dst.centerY())
        canvas.drawBitmap(strip, src, dst, paint)
        canvas.restore()
        paint.colorFilter = null
        paint.alpha = 255
    }

    private fun tint(color: Int, pct: Int): ColorMatrixColorFilter {
        val k = pct / 100f
        return ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
            1 - k, 0f, 0f, 0f, Color.red(color) * k,
            0f, 1 - k, 0f, 0f, Color.green(color) * k,
            0f, 0f, 1 - k, 0f, Color.blue(color) * k,
            0f, 0f, 0f, 1f, 0f)))
    }

    /** 效果圖（地圖座標）。[centerX]/[centerY] = 畫面中央換成地圖座標，給置中的召喚動畫。 */
    fun effects(canvas: Canvas, list: List<FxOp>, centerX: Float, centerY: Float) {
        for (e in list) {
            val b = effect(e.id, e.image) ?: continue
            val cx = if (e.screenCenter) centerX else e.cx.toFloat()
            val cy = if (e.screenCenter) centerY else e.cy.toFloat()
            paint.alpha = e.alpha * 255 / 100
            canvas.drawBitmap(b, cx - b.width / 2 + e.dx, cy - b.height / 2 + e.dy, paint)
        }
        paint.alpha = 255
    }

    /** 游標、數字、HP 視窗（地圖座標）。 */
    fun overlays(canvas: Canvas, f: AnimFrame, mapWidth: Int) {
        f.cursor?.let { (x, y) ->
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 3f
            paint.color = Color.YELLOW
            canvas.drawRect((x * TILE).toFloat(), (y * TILE).toFloat(), ((x + 1) * TILE).toFloat(), ((y + 1) * TILE).toFloat(), paint)
            paint.style = Paint.Style.FILL
        }
        text.textSize = TILE * 0.46f
        for (l in f.labels) {
            text.style = Paint.Style.STROKE
            text.strokeWidth = 5f
            text.color = l.shadow
            canvas.drawText(l.text, l.x.toFloat(), l.y.toFloat(), text)
            text.style = Paint.Style.FILL
            text.color = l.color
            canvas.drawText(l.text, l.x.toFloat(), l.y.toFloat(), text)
        }
        f.window?.let { window(canvas, it, mapWidth) }
    }

    /** 目標旁的 HP 視窗：原版底紋與花紋邊，HP／MP 圖示用 U_select[17]。 */
    private fun window(canvas: Canvas, w: HpWindow, mapWidth: Int) {
        val x = w.x.coerceAtMost(mapWidth - 156).toFloat()
        val y = w.y.toFloat()
        val r = RectF(x, y, x + 152, y + 64)
        if (kit != null) kit.panel(canvas, r) else {
            paint.style = Paint.Style.FILL
            paint.color = Color.rgb(212, 208, 200)
            canvas.drawRect(r, paint)
        }
        paint.style = Paint.Style.FILL
        text.style = Paint.Style.FILL
        text.textAlign = Paint.Align.LEFT
        text.color = UiKit.INK
        text.textSize = 15f
        canvas.drawText(w.name, x + 10, y + 20, text)
        bar(canvas, x + 10, y + 26, 0, w.hp, w.maxHp, Color.rgb(200, 40, 40))
        bar(canvas, x + 10, y + 43, 1, w.mp, w.maxMp, Color.rgb(50, 90, 200))
        text.textAlign = Paint.Align.CENTER
    }

    private fun bar(canvas: Canvas, x: Float, y: Float, icon: Int, v: Long, max: Long, color: Int) {
        paint.alpha = 255
        kit?.statIcons?.getOrNull(icon)?.let { canvas.drawBitmap(it, null, RectF(x, y - 1, x + 14, y + 13), paint) }
        paint.color = Color.rgb(90, 80, 66)
        canvas.drawRect(x + 17, y + 1, x + 75, y + 10, paint)
        paint.color = color
        canvas.drawRect(x + 17, y + 1, x + 17 + 58f * v.coerceIn(0, max) / max.coerceAtLeast(1), y + 10, paint)
        text.textSize = 12f
        canvas.drawText("$v/$max", x + 80, y + 10, text)
    }

    /** 回合切換（畫面座標）：棋盤格網點逐欄蓋上／擦掉，置中大字兩層描邊。 */
    fun banner(canvas: Canvas, b: BannerOp, width: Int, height: Int) {
        val column = 48f
        val cols = kotlin.math.ceil(width / column).toInt()
        val covered = Math.round(b.cover * cols) * column
        val dots = Bitmap.createBitmap(intArrayOf(b.wipeColor, 0, 0, b.wipeColor), 2, 2, Bitmap.Config.ARGB_8888)
        val wipe = Paint().apply { shader = BitmapShader(dots, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
        val x0 = if (b.fromRight) width - covered else 0f
        canvas.drawRect(x0, 0f, x0 + covered, height.toFloat(), wipe)
        val size = minOf(width, height) / 9f
        text.textSize = size
        listOfNotNull(b.title?.let { it to height / 2f }, b.sub?.let { it to height / 2f + size * 1.2f }).forEach { (t, y) ->
            text.style = Paint.Style.STROKE
            text.strokeJoin = Paint.Join.ROUND
            text.strokeWidth = size * 0.2f
            text.color = b.outline2
            canvas.drawText(t, width / 2f, y, text)
            text.strokeWidth = size * 0.1f
            text.color = b.outline
            canvas.drawText(t, width / 2f, y, text)
            text.style = Paint.Style.FILL
            text.color = b.textColor
            canvas.drawText(t, width / 2f, y, text)
        }
    }
}
