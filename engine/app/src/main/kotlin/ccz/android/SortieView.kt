package ccz.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.TextView

/** 出陣畫面上的一個武將。 */
class SortieUnit(val id: Int, val name: String, val level: String, val sprite: Bitmap?, val forced: Boolean)

/**
 * 出陣畫面：原版背景 U_select[3]（上）、[4]（下）與下方的位置格 [0]／[1]（0x45EADE）。
 * 上面點武將卡選人，下面一排位置格顯示已選的人。觸控版的排法（原版是清單＋能力欄）。
 */
@SuppressLint("ViewConstructor")
class SortieView(
    context: Context,
    private val kit: UiKit,
    private val units: List<SortieUnit>,
    private val max: Int,
    onDone: (List<Int>) -> Unit,
    onCancel: () -> Unit,
) : LinearLayout(context) {
    private val forced = units.filter { it.forced }
    private val chosen = LinkedHashSet<Int>()
    private val free get() = max - forced.size
    private val title = TextView(context)
    private val slots = Slots(context)
    private val grid = GridView(context)

    private val adapter = object : BaseAdapter() {
        override fun getCount() = units.size
        override fun getItem(position: Int) = units[position]
        override fun getItemId(position: Int) = units[position].id.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
            (convertView as? Card ?: Card(context)).also {
                it.unit = units[position]
                it.layoutParams = AbsListView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.dp(108))
                it.invalidate()
            }
    }

    init {
        orientation = VERTICAL
        isClickable = true
        setBackgroundColor(Color.BLACK)
        title.apply {
            textSize = 20f
            setTextColor(Color.rgb(255, 236, 150))
            setShadowLayer(4f, 2f, 2f, Color.BLACK)
            setPadding(context.dp(16), context.dp(8), context.dp(16), context.dp(8))
        }
        grid.apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = context.dp(92)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            horizontalSpacing = context.dp(6)
            verticalSpacing = context.dp(6)
            selector = ColorDrawable(Color.TRANSPARENT)
            setPadding(context.dp(12), 0, context.dp(12), context.dp(8))
            adapter = this@SortieView.adapter
            setOnItemClickListener { _, _, pos, _ -> toggle(units[pos]) }
        }
        val top = LinearLayout(context).apply {
            orientation = VERTICAL
            background = Cover(kit.sortieTop)
            addView(title)
            addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val bottom = LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Cover(kit.sortieBottom)
            setPadding(context.dp(8), context.dp(4), context.dp(8), context.dp(4))
            addView(slots, LayoutParams(0, context.dp(84), 1f))
            addView(context.kitButton(kit, "返回") { onCancel() }, LayoutParams(context.dp(92), context.dp(56)).apply { leftMargin = context.dp(8) })
            addView(context.kitButton(kit, "出陣") { onDone(chosen.toList()) }, LayoutParams(context.dp(92), context.dp(56)).apply { leftMargin = context.dp(8) })
        }
        addView(top, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(bottom, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        refresh()
    }

    private fun toggle(u: SortieUnit) {
        if (u.forced) return
        if (u.id in chosen) chosen -= u.id else if (chosen.size < free) chosen += u.id
        refresh()
    }

    private fun refresh() {
        title.text = "出陣武將　${forced.size + chosen.size} / $max"
        adapter.notifyDataSetChanged()
        slots.invalidate()
    }

    /** 背景圖照比例放大到蓋滿（多的裁掉）。 */
    private class Cover(private val image: Bitmap?) : android.graphics.drawable.Drawable() {
        private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        override fun draw(canvas: Canvas) {
            val b = image ?: return
            val s = maxOf(bounds.width().toFloat() / b.width, bounds.height().toFloat() / b.height)
            val w = (bounds.width() / s).toInt()
            val h = (bounds.height() / s).toInt()
            val x = b.width - w    // 旗子在右邊，靠右裁
            val y = (b.height - h) / 2
            canvas.drawBitmap(b, Rect(x, y, x + w, y + h), bounds, paint)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {}
        @Deprecated("Drawable 的舊 API")
        override fun getOpacity() = android.graphics.PixelFormat.OPAQUE
    }

    private inner class Card(context: Context) : View(context) {
        var unit: SortieUnit? = null
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pixel = Paint()
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; isFakeBoldText = true }

        override fun onDraw(canvas: Canvas) {
            val u = unit ?: return
            val dp = kit.dp
            val picked = u.forced || u.id in chosen
            paint.style = Paint.Style.FILL
            paint.color = Color.argb(if (picked) 190 else 110, 40, 12, 4)
            val r = RectF(0f, 0f, width.toFloat(), height.toFloat())
            canvas.drawRoundRect(r, 6 * dp, 6 * dp, paint)
            if (picked) {
                paint.style = Paint.Style.STROKE
                paint.strokeWidth = 3 * dp
                paint.color = Color.rgb(255, 220, 90)
                r.inset(1.5f * dp, 1.5f * dp)
                canvas.drawRoundRect(r, 6 * dp, 6 * dp, paint)
            }
            val s = 64 * dp
            pixel.alpha = if (!picked && chosen.size >= free) 110 else 255
            u.sprite?.let { canvas.drawBitmap(it, null, RectF((width - s) / 2, 4 * dp, (width + s) / 2, 4 * dp + s), pixel) }
            fun line(t: String, y: Float, size: Float, color: Int) {
                text.textSize = size * dp
                text.color = color
                text.setShadowLayer(3f, 1f, 1f, Color.BLACK)
                canvas.drawText(t, width / 2f, y * dp, text)
            }
            line(u.level, 82f, 12f, Color.rgb(150, 200, 255))
            line(u.name, 100f, 15f, Color.WHITE)
            if (u.forced) {
                text.textAlign = Paint.Align.LEFT
                text.textSize = 11 * dp
                text.color = Color.rgb(255, 110, 90)
                canvas.drawText("必出", 6 * dp, 16 * dp, text)
                text.textAlign = Paint.Align.CENTER
            }
        }
    }

    private inner class Slots(context: Context) : View(context) {
        private val pixel = Paint()

        override fun onDraw(canvas: Canvas) {
            val n = max.coerceAtLeast(1)
            // 人多、螢幕窄時分兩排
            var rows = 1
            var w = minOf(width.toFloat() / n, 64 * kit.dp)
            if (w < 36 * kit.dp) { rows = 2; w = minOf(width.toFloat() / ((n + 1) / 2), 64 * kit.dp) }
            val perRow = (n + rows - 1) / rows
            val h = w / 2
            val cell = height.toFloat() / rows
            val sprite = minOf(w, cell - h * 0.4f)
            val picked = units.filter { it.forced || it.id in chosen }
            for (i in 0 until n) {
                val x = (i % perRow) * w
                val bottom = cell * (i / perRow + 1)
                kit.slots.getOrNull(if (i < picked.size) 0 else 1)?.let { canvas.drawBitmap(it, null, RectF(x, bottom - h, x + w, bottom), pixel) }
                picked.getOrNull(i)?.sprite?.let {
                    val y = bottom - h * 0.3f
                    canvas.drawBitmap(it, null, RectF(x + (w - sprite) / 2, y - sprite, x + (w + sprite) / 2, y), pixel)
                }
            }
        }
    }
}
