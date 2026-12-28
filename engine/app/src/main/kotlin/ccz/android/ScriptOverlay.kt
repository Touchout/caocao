package ccz.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import ccz.data.GameData
import ccz.script.ScriptEvent

/**
 * 劇本的對話框、訊息、選擇題（城內與戰場共用）。
 *
 * 對話框照原版（0x42D3F5）：120×120 頭像＋344×84 的框（U_select[9] 頭像在左、[10] 頭像在右），整組等比放大。
 * 換人說話時左右交替（原版 0x42D5B0 在說話者改變時翻轉 [0x48E864]）；說話的人在畫面下半部時框放上面，否則放下面。
 */
class ScriptOverlay(private val data: GameData, private val kit: UiKit, private val face: (Int) -> Bitmap?) {
    /** 一般文字（深色，畫在原版底紋上）。 */
    val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiKit.INK; textSize = 40f }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiKit.INK }
    private val nameText = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = UiKit.NAME; isFakeBoldText = true }
    private val bitmap = Paint(Paint.FILTER_BITMAP_FLAG)
    val optionRects = ArrayList<RectF>()

    private var lastSpeaker: Any? = null
    private var lastEvent: ScriptEvent? = null
    private var faceLeft = false

    private val dp get() = kit.dp

    fun resize(w: Int, h: Int) {
        // 直向螢幕比較窄，字跟著縮
        text.textSize = minOf(18 * dp, maxOf(minOf(w, h) / 27f, 12 * dp))
    }

    /** 點在第幾個選項上（−1 = 沒有）。 */
    fun optionAt(x: Float, y: Float) = optionRects.indexOfFirst { it.contains(x, y) }

    /**
     * [atTop] 給「這個說話者的對話框要不要放上面」；[stage] 是遊戲畫面在螢幕上的範圍（框放在它的上緣或下緣附近）。
     */
    fun draw(canvas: Canvas, e: ScriptEvent, width: Int, height: Int, stage: RectF? = null, atTop: (Int?) -> Boolean = { false }, inset: Float = 0f) {
        optionRects.clear()
        when (e) {
            is ScriptEvent.Dialogue -> dialogue(canvas, e, width, height, stage, atTop(e.speaker), inset)
            is ScriptEvent.Message -> message(canvas, Game.tw(e.text), width, height)
            is ScriptEvent.Choice -> options(canvas, e.options.map { Game.tw(it) }, width, height)
            is ScriptEvent.YesNo -> options(canvas, listOf("是", "否"), width, height)
            else -> {}
        }
    }

    private fun dialogue(canvas: Canvas, e: ScriptEvent.Dialogue, width: Int, height: Int, stage: RectF?, top: Boolean, inset: Float) {
        if (e !== lastEvent) {
            lastEvent = e
            val who: Any = e.speaker ?: e.name
            if (who != lastSpeaker) {
                lastSpeaker = who
                faceLeft = !faceLeft
            }
        }
        val image = e.speaker?.let(face)
        val left = faceLeft || image == null
        // 整組 464×120（頭像 120＋框 344）
        val s = minOf((width - 4 * dp) / 464f, height * 0.42f / 120f, 3 * dp)
        val x = (width - 464 * s) / 2
        val area = stage ?: RectF(0f, 0f, width.toFloat(), height.toFloat())
        val y = if (top) maxOf(area.top + 8 * s, inset + 4 * dp) else minOf(area.bottom - 128 * s, height - 120 * s - 4 * dp).coerceAtLeast(inset)
        val frameX = if (left) x + 120 * s else x
        val frameY = y + 24 * s
        (if (left) kit.dialogLeft else kit.dialogRight)?.let {
            canvas.drawBitmap(it, null, RectF(frameX, frameY, frameX + 344 * s, frameY + 84 * s), bitmap)
        } ?: kit.panel(canvas, RectF(frameX, frameY, frameX + 344 * s, frameY + 84 * s))
        image?.let {
            val fx = if (left) x else x + 344 * s
            canvas.drawBitmap(it, null, RectF(fx, y, fx + 120 * s, y + 120 * s), bitmap)
        }

        val name = Game.tw(e.speaker?.let { data.characters.getOrNull(it)?.name } ?: e.name)
        val lines = Game.tw(e.text).split('\n').map { it.trim() }
        // 原版字 16 px、框高 84：名字加三行；行多或行長就縮字
        var size = 14.5f * s
        line.textSize = size
        val widest = lines.maxOf { line.measureText(it) }
        val room = (344 - 30) * s
        if (widest > room) size *= room / widest
        val pitch = minOf(17 * s, 56 * s / maxOf(1, lines.size))
        line.textSize = minOf(size, pitch / 1.12f)
        nameText.textSize = 14.5f * s
        canvas.drawText(name, frameX + 15 * s, frameY + 20 * s, nameText)
        lines.forEachIndexed { i, l -> canvas.drawText(l, frameX + 15 * s, frameY + 22 * s + pitch * (i + 1), line) }
    }

    fun message(canvas: Canvas, s: String, width: Int, height: Int) {
        val lineH = text.textSize * 1.35f
        val lines = s.split('\n')
        val widest = lines.maxOf { text.measureText(it) }
        val w = (widest + 72 * dp).coerceIn(minOf(240 * dp, width - 8f), width - 8f)
        val h = lineH * lines.size + 40 * dp
        val r = RectF((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
        kit.panel(canvas, r)
        val size = text.textSize
        val room = w - 40 * dp
        if (widest > room) text.textSize = size * room / widest
        text.textAlign = Paint.Align.CENTER
        lines.forEachIndexed { i, l -> canvas.drawText(l, r.centerX(), r.top + 20 * dp + size + lineH * i, text) }
        text.textAlign = Paint.Align.LEFT
        text.textSize = size
    }

    fun options(canvas: Canvas, options: List<String>, width: Int, height: Int) {
        optionRects.clear()
        val h = maxOf(52 * dp, text.textSize * 2.2f)
        val w = (options.maxOf { text.measureText(it) } + 80 * dp).coerceAtLeast(240 * dp).coerceAtMost(width - 24 * dp)
        // 選項多、螢幕矮時壓縮間距
        val gap = (12 * dp).coerceAtMost((height - options.size * h) / (options.size + 1)).coerceAtLeast(2f)
        var y = (height - options.size * (h + gap) + gap) / 2
        kit.panel(canvas, RectF((width - w) / 2 - 12 * dp, y - 12 * dp, (width + w) / 2 + 12 * dp, y + options.size * (h + gap) - gap + 12 * dp))
        for (o in options) {
            val r = RectF((width - w) / 2, y, (width + w) / 2, y + h)
            kit.button(canvas, r, o, text.textSize)
            optionRects += r
            y += h + gap
        }
    }

    /** 一排按鈕（由右往左排，高至少 48 dp）；回傳每個按鈕的位置。 */
    fun buttons(canvas: Canvas, labels: List<String>, right: Float, top: Float): List<RectF> {
        var x = right
        val h = maxOf(48 * dp, text.textSize * 2.2f)
        return labels.asReversed().map { label ->
            val w = maxOf(72 * dp, text.measureText(label) + 28 * dp)
            val r = RectF(x - w, top, x, top + h)
            kit.button(canvas, r, label, text.textSize)
            x = r.left - 8 * dp
            r
        }.asReversed()
    }
}
