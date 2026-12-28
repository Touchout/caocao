package ccz.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** 原版沒有專屬圖的畫面（清單、確認）：原版底紋＋對話框花紋邊，大按鈕。 */

fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

/** 底紋按鈕（最小 48 dp）。 */
fun Context.kitButton(kit: UiKit, s: String, size: Float = 18f, onClick: () -> Unit) = Button(this).apply {
    text = s
    textSize = size
    isAllCaps = false
    stateListAnimator = null
    setTextColor(UiKit.INK)
    background = kit.drawable()
    minHeight = dp(52)
    minimumHeight = dp(52)
    minWidth = dp(96)
    setPadding(dp(16), dp(8), dp(16), dp(8))
    setOnClickListener { onClick() }
}

private fun Context.heading(s: String, size: Float) = TextView(this).apply {
    text = s
    textSize = size
    setTextColor(UiKit.INK)
    gravity = Gravity.CENTER
    setPadding(dp(8), dp(8), dp(8), dp(12))
}

/** 整個畫面：標題、一排排大按鈕（可捲動）、下方返回鈕。 */
fun Context.listScreen(
    kit: UiKit, title: String, items: List<String>, onPick: (Int) -> Unit, back: String, onBack: () -> Unit,
): View {
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    items.forEachIndexed { i, s ->
        list.addView(kitButton(kit, s, 16f) { onPick(i) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(4) })
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = kit.drawable(window = true)
        setPadding(dp(20), dp(16), dp(20), dp(16))
        fitsSystemWindows = false
        isClickable = true
        addView(heading(title, 22f))
        addView(ScrollView(context).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(kitButton(kit, back) { onBack() }, LinearLayout.LayoutParams(dp(200), ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.END; topMargin = dp(8) })
    }
}

/** 置中的小視窗：一段文字和幾個按鈕（蓋在目前畫面上，點外面沒有作用）。 */
fun Context.confirmBox(kit: UiKit, message: String, buttons: List<Pair<String, () -> Unit>>): View {
    val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
    buttons.forEach { (s, f) ->
        row.addView(kitButton(kit, s) { f() }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { leftMargin = dp(8); rightMargin = dp(8) })
    }
    val box = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = kit.drawable(window = true)
        setPadding(dp(28), dp(20), dp(28), dp(20))
        addView(heading(message, 18f))
        addView(row)
    }
    return FrameLayout(this).apply {
        setBackgroundColor(Color.argb(120, 0, 0, 0))
        isClickable = true
        addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }
}

/**
 * 標題畫面：原版標題圖（LOGO.e5[0]，字改正體）和三隻鷹；按鈕是原版的標題鈕框。
 * 橫向時按鈕照原版位置疊在圖的右側（x 432、y 51 + 64i），直向時排在圖下方。
 */
@SuppressLint("ViewConstructor")
class TitleView(context: Context, private val kit: UiKit, private val items: List<Pair<TitleArt, () -> Unit>>) : View(context) {
    private val image = RectF()
    private var buttons: List<RectF> = emptyList()
    private val paint = Paint()
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val s = minOf(w / 640f, h / 400f)
        val portrait = h > w
        val top = if (portrait) topInset() else (h - 400 * s) / 2
        image.set((w - 640 * s) / 2, top, (w + 640 * s) / 2, top + 400 * s)
        buttons = if (portrait) {
            val bh = minOf(64 * kit.dp, (h - image.bottom) / (items.size + 0.5f) - 8 * kit.dp).coerceAtLeast(48 * kit.dp)
            val bw = minOf(bh * 4, w - 32 * kit.dp)
            val step = bh + 10 * kit.dp
            var y = image.bottom + (h - image.bottom - step * items.size) / 2
            items.map { RectF((w - bw) / 2, y, (w + bw) / 2, y + bh).also { y += step } }
        } else {
            val bh = maxOf(48 * kit.dp, 50 * s)
            val bw = bh * 4
            val right = minOf(image.left + 624 * s, w - 8f)
            items.indices.map { i ->
                val cy = image.top + (73 + 66 * i) * s
                RectF(right - bw, cy - bh / 2, right, cy + bh / 2)
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        kit.title?.let { canvas.drawBitmap(it, null, image, smooth) }
        val s = image.width() / 640
        kit.eagles.forEachIndexed { i, e ->
            if (e != null) {
                val x = image.left + (197 + 101 * i) * s
                val y = image.top + 301 * s
                canvas.drawBitmap(e, null, RectF(x, y, x + 64 * s, y + 64 * s), paint)
            }
        }
        items.zip(buttons).forEach { (item, r) -> kit.titleButton(canvas, r, item.first) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) {
            val i = buttons.indexOfFirst { it.contains(event.x, event.y) }
            if (i >= 0) items[i].second()
        }
        return true
    }
}

/** 敗北：原版 GAME OVER 圖（LOGO.e5[7]），點一下離開。 */
@SuppressLint("ViewConstructor")
class GameOverView(context: Context, private val kit: UiKit, private val onDone: () -> Unit) : View(context) {
    private val smooth = Paint(Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(Color.BLACK)
        val s = minOf(width / 640f, height / 400f)
        val r = RectF((width - 640 * s) / 2, (height - 400 * s) / 2, (width + 640 * s) / 2, (height + 400 * s) / 2)
        kit.gameOver?.let { canvas.drawBitmap(it, null, r, smooth) }
        text.textSize = 16 * kit.dp
        text.setShadowLayer(4f, 1f, 1f, Color.BLACK)
        canvas.drawText("點一下回到標題", width / 2f, r.bottom - 12 * kit.dp, text)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_UP) onDone()
        return true
    }
}
