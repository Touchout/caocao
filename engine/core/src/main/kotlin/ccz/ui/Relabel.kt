package ccz.ui

import ccz.anim.Pixmap

/**
 * 原版介面圖上畫死的字改成正體中文（台灣用字），樣式照原圖：底圖用玩家資料檔的原圖，字形遮罩（覆蓋率）是
 * tools/make_ui_glyphs.py 用開源字型畫的。顏色取自原圖像素。
 */
object Relabel {
    private fun rgb(r: Int, g: Int, b: Int) = 0xff000000.toInt() or (r shl 16) or (g shl 8) or b

    /** 遮罩（灰階圖）的覆蓋率 0–255。 */
    private fun Pixmap.coverage(x: Int, y: Int): Int =
        if (x < 0 || y < 0 || x >= width || y >= height) 0 else argb[y * width + x] and 0xff

    private fun blend(under: Int, over: Int, a: Int): Int {
        if (a <= 0) return under
        fun ch(shift: Int) = (((under ushr shift) and 0xff) * (255 - a) + ((over ushr shift) and 0xff) * a) / 255
        val alpha = maxOf(under ushr 24, a)
        return (alpha shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    /** 營帳鈕（48×48）：原版是黑字、右下 1 px 褐色影子、米色麻點底。 */
    fun campButton(original: Pixmap, mask: Pixmap): Pixmap {
        val out = ExeImages.blankCampButton(original).argb.copyOf()
        for (y in 0 until original.height) for (x in 0 until original.width) {
            val i = y * original.width + x
            out[i] = blend(out[i], rgb(117, 98, 72), mask.coverage(x - 1, y - 1))
            out[i] = blend(out[i], rgb(0, 0, 0), mask.coverage(x, y))
        }
        return Pixmap(original.width, original.height, out)
    }

    /** 標題鈕字色（依列，取自 U_select[11] 第 0 格）：淡黃的字、下半偏橄欖色。 */
    private val TITLE_ROWS = listOf(
        11 to rgb(177, 174, 95), 15 to rgb(226, 224, 112), 18 to rgb(255, 255, 128), 23 to rgb(255, 255, 127),
        25 to rgb(196, 194, 42), 28 to rgb(161, 161, 32), 32 to rgb(137, 136, 32),
    )

    private fun titleColor(y: Int): Int {
        val next = TITLE_ROWS.indexOfFirst { it.first >= y }
        if (next < 0) return TITLE_ROWS.last().second
        if (next == 0) return TITLE_ROWS[0].second
        val (ay, a) = TITLE_ROWS[next - 1]
        val (by, b) = TITLE_ROWS[next]
        return blend(a, b, (y - ay) * 255 / (by - ay))
    }

    /** 標題鈕（176×44）：[frame] 是 U_select[11] 的空白格（第 8 格）。 */
    fun titleButton(frame: Pixmap, mask: Pixmap): Pixmap {
        val out = frame.argb.copyOf()
        for (y in 0 until frame.height) for (x in 0 until frame.width) {
            val i = y * frame.width + x
            out[i] = blend(out[i], rgb(12, 8, 4), mask.coverage(x - 1, y - 1) / 2)
            out[i] = blend(out[i], titleColor(y), mask.coverage(x, y))
        }
        return Pixmap(frame.width, frame.height, out)
    }

    /** 標題圖上要改的大字：原字在 640×400 上的框，和清掉原字要填的範圍（左、上、右、下）。 */
    private class LogoChar(val x: Int, val y: Int, val clear: IntArray)
    private val LOGO_BOXES = listOf(
        LogoChar(277, 47, intArrayOf(272, 40, 375, 147)),     // 国 → 國（90×94）
        LogoChar(380, 162, intArrayOf(376, 156, 485, 270)),   // 传 → 傳（98×102）
    )
    /** 圖上的「TM」不能蓋掉。 */
    private val TRADEMARK = intArrayOf(467, 256, 490, 270)

    private fun isTeal(c: Int): Boolean {
        val r = (c ushr 16) and 0xff
        val g = (c ushr 8) and 0xff
        val b = c and 0xff
        return g > r + 30 && b > r + 30
    }

    /**
     * 標題圖（LOGO.e5[0]，640×400）放大 2 倍，把「国」「传」兩個簡體字填掉換成「國」「傳」：底色用原版的橘黃，
     * 黑色超黑體拉滿原字框，原圖上青色的筆觸（操、傳上的墨點）保留蓋在字上。圖上其他字繁簡同形。
     */
    fun titleImage(original: Pixmap, masks: List<Pixmap>): Pixmap {
        val w = original.width * 2
        val h = original.height * 2
        val out = IntArray(w * h) { original.argb[(it / w / 2) * original.width + (it % w) / 2] }
        val orange = rgb(254, 210, 130)
        fun inside(r: IntArray, x: Int, y: Int) = x >= r[0] * 2 && y >= r[1] * 2 && x < r[2] * 2 && y < r[3] * 2
        LOGO_BOXES.zip(masks).forEach { (c, mask) ->
            for (y in c.clear[1] * 2 until minOf(h, c.clear[3] * 2)) for (x in c.clear[0] * 2 until minOf(w, c.clear[2] * 2)) {
                val i = y * w + x
                if (inside(TRADEMARK, x, y) || isTeal(out[i])) continue
                out[i] = blend(orange, rgb(0, 0, 0), mask.coverage(x - c.x * 2, y - c.y * 2))
            }
        }
        return Pixmap(w, h, out)
    }
}
