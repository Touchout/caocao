package ccz.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import ccz.data.GameData
import ccz.script.ScriptEvent

/** 劇本的對話框、訊息、選擇題（城內與戰場共用）。 */
class ScriptOverlay(private val data: GameData, private val face: (Int) -> Bitmap?) {
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = 40f }
    private val nameText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 220, 120); textSize = 40f; isFakeBoldText = true }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    val optionRects = ArrayList<RectF>()

    fun resize(w: Int, h: Int) {
        // 直向螢幕比較窄，字跟著縮，一行對話才放得下
        val size = minOf(40f, minOf(w, h) / 27f)
        text.textSize = size
        nameText.textSize = size
    }

    /** 點在第幾個選項上（−1 = 沒有）。 */
    fun optionAt(x: Float, y: Float) = optionRects.indexOfFirst { it.contains(x, y) }

    fun draw(canvas: Canvas, e: ScriptEvent, width: Int, height: Int) {
        optionRects.clear()
        val lineH = text.textSize * 1.35f
        paint.style = Paint.Style.FILL
        when (e) {
            is ScriptEvent.Dialogue -> {
                val lines = Game.tw(e.text).split('\n')
                val boxH = maxOf(FACE + 48f, lineH * (lines.size + 1) + 48f)
                val top = height - boxH
                paint.color = Color.argb(215, 10, 10, 30)
                canvas.drawRect(0f, top, width.toFloat(), height.toFloat(), paint)
                var x = 24f
                e.speaker?.let(face)?.let {
                    canvas.drawBitmap(it, null, RectF(24f, top + 24f, 24f + FACE, top + 24f + FACE), null)
                    x += FACE + 24f
                }
                val name = Game.tw(e.speaker?.let { data.characters.getOrNull(it)?.name } ?: e.name)
                canvas.drawText(name, x, top + 24f + nameText.textSize, nameText)
                lines.forEachIndexed { i, l -> canvas.drawText(l.trim(), x, top + 24f + nameText.textSize + lineH * (i + 1), text) }
            }
            is ScriptEvent.Message -> message(canvas, Game.tw(e.text), width, height)
            is ScriptEvent.Choice -> options(canvas, e.options.map { Game.tw(it) }, width, height)
            is ScriptEvent.YesNo -> options(canvas, listOf("是", "否"), width, height)
            else -> {}
        }
    }

    fun message(canvas: Canvas, s: String, width: Int, height: Int) {
        val lineH = text.textSize * 1.35f
        val lines = s.split('\n')
        val w = (lines.maxOf { text.measureText(it) } + 96f).coerceAtMost(width - 48f)
        val h = lineH * lines.size + 64f
        val r = RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        paint.style = Paint.Style.FILL
        paint.color = Color.argb(225, 20, 20, 40)
        canvas.drawRoundRect(r, 20f, 20f, paint)
        lines.forEachIndexed { i, l -> canvas.drawText(l, r.left + 48f, r.top + 32f + text.textSize + lineH * i, text) }
    }

    fun options(canvas: Canvas, options: List<String>, width: Int, height: Int) {
        optionRects.clear()
        val w = (options.maxOf { text.measureText(it) } + 120f).coerceAtLeast(360f).coerceAtMost(width - 16f)
        val h = text.textSize * 1.35f + 40f
        // 選項多、螢幕矮時壓縮間距
        val gap = 20f.coerceAtMost((height - options.size * h) / (options.size + 1)).coerceAtLeast(2f)
        var y = (height - options.size * (h + gap)) / 2
        paint.style = Paint.Style.FILL
        for (o in options) {
            val r = RectF((width - w) / 2, y, (width + w) / 2, y + h)
            paint.color = Color.argb(230, 40, 40, 80)
            canvas.drawRoundRect(r, 20f, 20f, paint)
            canvas.drawText(o, r.left + 60f, r.centerY() + text.textSize / 3, text)
            optionRects += r
            y += h + gap
        }
    }

    /** 一排按鈕（由右往左排）；回傳每個按鈕的位置。 */
    fun buttons(canvas: Canvas, labels: List<String>, right: Float, top: Float): List<RectF> {
        var x = right
        val lineH = text.textSize * 1.3f
        return labels.asReversed().map { label ->
            val w = text.measureText(label) + 48f
            val r = RectF(x - w, top, x, top + lineH + 24f)
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(215, 40, 40, 60)
            canvas.drawRoundRect(r, 16f, 16f, paint)
            canvas.drawText(label, r.left + 24f, r.bottom - 12f - lineH * 0.25f, text)
            x = r.left - 24f
            r
        }.asReversed()
    }

    companion object {
        private const val FACE = 180f
    }
}
