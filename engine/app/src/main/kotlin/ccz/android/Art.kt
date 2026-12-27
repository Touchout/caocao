package ccz.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import ccz.io.GameFiles

/** 讀原版圖片（JPG／BMP；洋紅 (247,0,255) 是透明色）。 */
class Art(val files: GameFiles) {
    private val cache = HashMap<String, Bitmap?>()

    fun decode(archive: String, index: Int, transparent: Boolean = true): Bitmap? = cache.getOrPut("$archive#$index") {
        runCatching {
            val b = files.archive(archive)[index]
            BitmapFactory.decodeByteArray(b, 0, b.size)?.let { if (transparent) keyOut(it) else it }
        }.getOrNull()
    }

    /** E5/Face.e5 的頭像（120×120）。 */
    fun face(index: Int): Bitmap? = decode("E5/Face.e5", index)

    companion object {
        private const val TRANSPARENT = 0xF700FF

        fun keyOut(src: Bitmap): Bitmap {
            val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
            val px = IntArray(bmp.width * bmp.height)
            bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            for (i in px.indices) if (px[i] and 0xffffff == TRANSPARENT) px[i] = 0
            bmp.setPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
            return bmp
        }
    }
}

/** 狀態列（含瀏海）的高度：按鈕要放在它下面才按得到。 */
@Suppress("DEPRECATION")
fun View.topInset(): Float {
    val insets = rootWindowInsets ?: return 0f
    val cut = if (android.os.Build.VERSION.SDK_INT >= 28) insets.displayCutout?.safeInsetTop ?: 0 else 0
    return maxOf(insets.systemWindowInsetTop, insets.stableInsetTop, cut).toFloat()
}
