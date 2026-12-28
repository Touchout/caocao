package ccz.android

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import ccz.anim.Pixmap
import ccz.ui.ExeImages
import ccz.ui.Relabel

/** 營帳按鈕（畫在圖上的字改成正體）。 */
enum class CampArt(val mask: String) { SORTIE("camp_sortie"), EQUIP("camp_equip"), BUY("camp_buy"), SELL("camp_sell"), SAVE("camp_save") }

/** 標題按鈕。 */
enum class TitleArt(val mask: String) { NEW("title_new"), LOAD("title_load"), STAGE("title_stage"), IMPORT("title_import") }

/**
 * 原版介面素材（docs/formats.md「介面素材」），執行時從玩家的遊戲檔讀，和用它們拼出的觸控版元件：
 * 視窗底紋（LOGO.e5[8]）、外框（U_select[9] 的花紋邊做九宮格）、按鈕、圖示。圖上畫死的簡體字用 [Relabel] 改成正體。
 * 尺寸以 [dp] 為單位，按鈕至少 48 dp。
 */
class UiKit(private val context: Context, private val art: Art) {
    val dp = context.resources.displayMetrics.density
    private val exe by lazy { ExeImages(art.files.bytes("Ekd5.exe")) }

    val pattern: Bitmap? = art.decode("E5/Logo.e5", 8, transparent = false)
    /** 對話框：頭像在左／在右（344×84）。 */
    val dialogLeft: Bitmap? = ui(9)
    val dialogRight: Bitmap? = ui(10)
    /** 指令選單圖示：0 劍、1 羽、2 豆、3 靴、4 手、5 交叉劍、6 握手。 */
    val commandIcons: List<Bitmap?> = ui(30).let { s -> (0 until 7).map { i -> s?.let { cut(it, 0, i * 16, 16, 16) } } }
    /** 0 心（HP）、1 羽（MP）。 */
    val statIcons: List<Bitmap?> = ui(17).let { s -> (0 until 2).map { i -> s?.let { cut(it, 0, i * 24, 24, 24) } } }
    /** 單位血條框（48×5，U_select[15] 的下半格）。 */
    val hpFrame: Bitmap? = ui(15)?.let { cut(it, 0, 5, 48, 5) }
    /** 出陣畫面的位置格（50×25）：0 一般、1 有▽、2 暗。 */
    val slots: List<Bitmap?> = (0..2).map { i -> ui(i)?.let { cut(it, 0, 0, 50, 25) } }
    val sortieTop: Bitmap? = ui(3)
    val sortieBottom: Bitmap? = ui(4)
    val gameOver: Bitmap? = art.decode("E5/Logo.e5", 7, transparent = false)
    val eagles: List<Bitmap?> by lazy { (1..3).map { art.decode("E5/Logo.e5", it)?.let(::keyLoose) } }

    /** 標題圖（2 倍，国／传已改成 國／傳）。 */
    val title: Bitmap? by lazy {
        runCatching {
            val src = art.decode("E5/Logo.e5", 0, transparent = false)!!
            bitmap(Relabel.titleImage(pixmap(src), listOf(mask("logo_guo"), mask("logo_zhuan"))))
        }.getOrNull()
    }

    private val camps: Map<CampArt, Bitmap?> by lazy {
        CampArt.entries.associateWith { c ->
            runCatching { bitmap(Relabel.campButton(exe.bitmap(ExeImages.CAMP_BUTTON)!!, mask(c.mask))) }.getOrNull()
        }
    }

    private val titles: Map<TitleArt, Bitmap?> by lazy {
        // U_select[11] 只用第 8 格（空白框），有字的格子不用
        val blank = ui(11)?.let { cut(it, 0, 8 * 44, 176, 44) }
        TitleArt.entries.associateWith { t ->
            runCatching { bitmap(Relabel.titleButton(pixmap(blank!!), mask(t.mask))) }.getOrNull()
        }
    }

    /** 原版箭頭游標和熱點。 */
    val cursor: Triple<Bitmap, Int, Int>? = runCatching {
        exe.cursor(ExeImages.CURSOR_ARROW)?.let { (p, x, y) -> Triple(bitmap(p), x, y) }
    }.getOrNull()

    private fun ui(i: Int): Bitmap? = art.decode("E5/U_select.e5", i)?.let(::keyLoose)

    private fun cut(b: Bitmap, x: Int, y: Int, w: Int, h: Int): Bitmap? =
        if (x + w <= b.width && y + h <= b.height) Bitmap.createBitmap(b, x, y, w, h) else null

    private fun bitmap(p: Pixmap): Bitmap = Bitmap.createBitmap(p.argb, p.width, p.height, Bitmap.Config.ARGB_8888)

    private fun pixmap(b: Bitmap): Pixmap {
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return Pixmap(b.width, b.height, px)
    }

    /** App 附的字形遮罩（tools/make_ui_glyphs.py），不含原版素材。 */
    private fun mask(name: String): Pixmap {
        val options = BitmapFactory.Options().apply { inScaled = false }
        return context.assets.open("ui/$name.png").use { pixmap(BitmapFactory.decodeStream(it, null, options)!!) }
    }

    /** JPEG 項目的洋紅邊不純：R>200、G<60、B>200 都當透明（tools/export_ui.py 同樣的規則）。 */
    private fun keyLoose(src: Bitmap): Bitmap {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        for (i in px.indices) if (Color.red(px[i]) > 200 && Color.green(px[i]) < 60 && Color.blue(px[i]) > 200) px[i] = 0
        bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return bmp
    }

    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val pixel = Paint()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
    private val tiled = pattern?.let { p ->
        Paint().apply {
            shader = BitmapShader(p, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT).apply {
                setLocalMatrix(Matrix().apply { setScale(maxOf(1f, dp), maxOf(1f, dp)) })
            }
        }
    }

    /** 平鋪原版視窗底紋。 */
    fun background(canvas: Canvas, r: RectF) {
        val t = tiled
        if (t != null) canvas.drawRect(r, t) else {
            fill.style = Paint.Style.FILL
            fill.color = Color.rgb(212, 208, 200)
            canvas.drawRect(r, fill)
        }
    }

    /** 視窗：底紋＋對話框的花紋邊（九宮格）。 */
    fun panel(canvas: Canvas, r: RectF) {
        val f = dialogLeft
        val s = maxOf(1f, dp * 0.75f)
        val inset = 4 * s
        background(canvas, RectF(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset))
        if (f == null) { bevel(canvas, r, false); return }
        val c = 24    // 角（含花紋）
        fun part(sx: Int, sy: Int, sw: Int, sh: Int, dl: Float, dt: Float, dr: Float, db: Float) {
            if (dr > dl && db > dt) canvas.drawBitmap(f, Rect(sx, sy, sx + sw, sy + sh), RectF(dl, dt, dr, db), smooth)
        }
        val k = minOf(s, r.width() / (2 * c), r.height() / (2 * c))
        val cs = c * k
        val edge = 8 * k
        part(30, 0, 20, 8, r.left + cs, r.top, r.right - cs, r.top + edge)
        part(30, f.height - 8, 20, 8, r.left + cs, r.bottom - edge, r.right - cs, r.bottom)
        part(0, 30, 8, 20, r.left, r.top + cs, r.left + edge, r.bottom - cs)
        part(f.width - 8, 30, 8, 20, r.right - edge, r.top + cs, r.right, r.bottom - cs)
        part(0, 0, c, c, r.left, r.top, r.left + cs, r.top + cs)
        part(f.width - c, 0, c, c, r.right - cs, r.top, r.right, r.top + cs)
        part(0, f.height - c, c, c, r.left, r.bottom - cs, r.left + cs, r.bottom)
        part(f.width - c, f.height - c, c, c, r.right - cs, r.bottom - cs, r.right, r.bottom)
    }

    private fun bevel(canvas: Canvas, r: RectF, pressed: Boolean) {
        val w = maxOf(1f, dp)
        fill.style = Paint.Style.STROKE
        fill.strokeWidth = w
        fill.color = FRAME_DARK
        canvas.drawRect(r.left + w / 2, r.top + w / 2, r.right - w / 2, r.bottom - w / 2, fill)
        val i = r.left + w * 1.5f
        val j = r.top + w * 1.5f
        val x = r.right - w * 1.5f
        val y = r.bottom - w * 1.5f
        fill.color = if (pressed) FRAME_DARK else Color.WHITE
        canvas.drawLine(i, j, x, j, fill)
        canvas.drawLine(i, j, i, y, fill)
        fill.color = if (pressed) Color.WHITE else FRAME_GOLD
        canvas.drawLine(i, y, x, y, fill)
        canvas.drawLine(x, j, x, y, fill)
        fill.style = Paint.Style.FILL
    }

    private fun face(canvas: Canvas, r: RectF, pressed: Boolean, enabled: Boolean) {
        background(canvas, r)
        bevel(canvas, r, pressed)
        if (pressed || !enabled) {
            fill.style = Paint.Style.FILL
            fill.color = if (pressed) Color.argb(60, 90, 60, 20) else Color.argb(70, 120, 120, 120)
            canvas.drawRect(r, fill)
        }
    }

    /** 底紋按鈕：置中文字，兩側可放指令圖示（原版指令選單的樣子）。 */
    fun button(canvas: Canvas, r: RectF, text: String, textSize: Float, icon: Bitmap? = null, enabled: Boolean = true) {
        face(canvas, r, false, enabled)
        var room = r.width() - 12 * dp
        if (icon != null) {
            val s = minOf(r.height() * 0.6f, 32 * dp)
            pixel.alpha = if (enabled) 255 else 90
            val pad = 6 * dp
            val top = r.centerY() - s / 2
            canvas.drawBitmap(icon, null, RectF(r.left + pad, top, r.left + pad + s, top + s), pixel)
            canvas.drawBitmap(icon, null, RectF(r.right - pad - s, top, r.right - pad, top + s), pixel)
            pixel.alpha = 255
            room -= 2 * (s + pad)
        }
        label.textSize = textSize
        val w = label.measureText(text)
        if (w > room && room > 0) label.textSize = textSize * room / w
        label.color = if (enabled) INK else DISABLED
        canvas.drawText(text, r.centerX(), r.centerY() + label.textSize * 0.36f, label)
    }

    /** 標題按鈕（176×44，寬高比 4:1）。 */
    fun titleButton(canvas: Canvas, r: RectF, which: TitleArt) {
        titles[which]?.let { canvas.drawBitmap(it, null, r, pixel) }
    }

    /** 營帳按鈕（正方形）。 */
    fun camp(canvas: Canvas, r: RectF, which: CampArt) {
        camps[which]?.let { canvas.drawBitmap(it, null, r, pixel) }
        bevel(canvas, r, false)
    }

    /** 給一般 View 當背景的底紋按鈕／視窗。 */
    fun drawable(window: Boolean = false): Drawable = object : Drawable() {
        private var pressed = false
        private var enabled = true
        override fun draw(canvas: Canvas) {
            val r = RectF(bounds)
            if (window) panel(canvas, r) else face(canvas, r, pressed, enabled)
        }
        override fun isStateful() = true
        override fun onStateChange(state: IntArray): Boolean {
            val p = android.R.attr.state_pressed in state
            val e = android.R.attr.state_enabled in state
            if (p == pressed && e == enabled) return false
            pressed = p
            enabled = e
            invalidateSelf()
            return true
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Drawable 的舊 API")
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    companion object {
        val INK = Color.rgb(45, 28, 12)
        val NAME = Color.rgb(24, 36, 170)
        val DISABLED = Color.rgb(140, 132, 120)
        private val FRAME_DARK = Color.rgb(96, 64, 40)
        private val FRAME_GOLD = Color.rgb(176, 136, 72)
    }
}
