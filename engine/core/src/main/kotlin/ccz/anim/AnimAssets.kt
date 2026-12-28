package ccz.anim

import ccz.io.GameFiles
import ccz.script.EngineMemory

/** ARGB 圖（透明 = 0）。 */
class Pixmap(val width: Int, val height: Int, val argb: IntArray)

/** 圖片資料：8bpp 原始資料已轉好 [Raw]；BMP／PNG 交給平台解碼 [Encoded]（解完要自己去掉透明色）。 */
sealed interface AnimImage {
    class Raw(val pixmap: Pixmap) : AnimImage
    class Encoded(val bytes: ByteArray) : AnimImage
}

/** 戰場人物圖的三個檔（同一個圖檔編號）：格的大小。 */
enum class UnitSheet(val file: String, val size: Int) {
    MOV("Unit_mov.e5", 48), ATK("Unit_atk.e5", 64), SPC("Unit_spc.e5", 48)
}

/** Meff／Mcall 的一格：圖號、濃度（%）、位移、事件（1 命中、3 再播音效）。 */
data class EffectFrame(val image: Int, val alpha: Int, val dx: Int, val dy: Int, val event: Int)

/**
 * 效果動畫（docs/formats.md「Meff.e5」）。圖：[raw] 是 8bpp 轉好的圖；McallNN 有的是一整張 BMP／PNG 直條 [strip]
 * （第 i 張在 y = i × [height]）。
 */
class EffectClip(
    val width: Int,
    val height: Int,
    val frameMs: Int,
    val sound: Int,
    val frames: List<EffectFrame>,
    val raw: List<Pixmap>,
    val strip: ByteArray?,
) {
    /** 每格幾個 tick（1 tick = 50 ms）。 */
    val ticksPerFrame: Int get() = maxOf(1, frameMs / 50)
}

/** 效果動畫的來源：Meff.e5 第 n 項，或 McallNN.e5。 */
data class EffectId(val mcall: Boolean, val index: Int)

/** 讀玩家資料檔的演出素材（不打包任何原版圖）。 */
class AnimAssets(private val files: GameFiles, mem: EngineMemory) {
    /** 8bpp 調色盤 0x4CB1C0（B,G,R,0 × 256），ARGB。 */
    val palette: IntArray = IntArray(256) {
        val a = PALETTE + 4L * it
        (0xFF shl 24) or (mem.u8(a + 2) shl 16) or (mem.u8(a + 1) shl 8) or mem.u8(a)
    }

    private val clips = HashMap<EffectId, EffectClip?>()

    fun unit(sheet: UnitSheet, index: Int): AnimImage {
        val b = files.archive(sheet.file)[index]
        return if (isEncoded(b, 0)) AnimImage.Encoded(b) else AnimImage.Raw(indexed(b, 0, sheet.size, b.size / sheet.size))
    }

    fun clip(id: EffectId): EffectClip? = clips.getOrPut(id) {
        runCatching {
            parse(if (id.mcall) files.bytes("E5/Mcall%02d.e5".format(id.index)) else files.archive("E5/Meff.e5")[id.index])
        }.getOrNull()
    }

    private fun parse(d: ByteArray): EffectClip {
        fun u8(o: Int) = d[o].toInt() and 0xff
        fun i32(o: Int) = u8(o) or (u8(o + 1) shl 8) or (u8(o + 2) shl 16) or (u8(o + 3) shl 24)
        val n = u8(0)
        val count = u8(1) + u8(2) + u8(3)
        val w = i32(8)
        val h = i32(12)
        val frames = List(n) { k ->
            val o = 20 + 20 * k
            // α = 濃度 × 6 + 4（超過 100 當 100 是推測）
            EffectFrame(u8(o), minOf(100, u8(o + 3) * 6 + 4), i32(o + 8), i32(o + 12), u8(o + 16))
        }
        val body = 20 + 20 * n
        if (isEncoded(d, body)) return EffectClip(w, h, i32(4), u8(16), frames, emptyList(), d.copyOfRange(body, d.size))
        val images = ArrayList<Pixmap>()
        var p = body
        while (images.size < count && p + w * h <= d.size) { images += indexed(d, p, w, h); p += w * h }
        return EffectClip(w, h, i32(4), u8(16), frames, images, null)
    }

    private fun isEncoded(b: ByteArray, o: Int) = o + 4 <= b.size &&
        ((b[o] == 'B'.code.toByte() && b[o + 1] == 'M'.code.toByte()) || (b[o] == 0x89.toByte() && b[o + 1] == 'P'.code.toByte()))

    /** 8bpp 原始圖 → ARGB；接近透明色 0xF700FF 的顏色當透明（容差 12 是推測，0x4033DC）。 */
    private fun indexed(d: ByteArray, off: Int, w: Int, h: Int): Pixmap {
        val px = IntArray(w * h)
        for (i in px.indices) {
            val c = palette[d[off + i].toInt() and 0xff]
            px[i] = if (isKey(c)) 0 else c
        }
        return Pixmap(w, h, px)
    }

    companion object {
        private const val PALETTE = 0x4CB1C0L

        fun isKey(argb: Int): Boolean {
            val r = argb shr 16 and 0xff
            val g = argb shr 8 and 0xff
            val b = argb and 0xff
            return kotlin.math.abs(r - 0xF7) <= 12 && g <= 12 && b >= 0xF3
        }
    }
}
