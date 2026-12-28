package ccz.ui

import ccz.anim.Pixmap

/**
 * Ekd5.exe 的點陣圖與游標（PE resource），對照 tools/export_ui.py（docs/formats.md「介面素材」）。
 * 只支援原版用到的格式：4／8bpp 點陣圖、1bpp 游標。
 */
class ExeImages(private val exe: ByteArray) {
    private fun u16(p: Int) = (exe[p].toInt() and 0xff) or ((exe[p + 1].toInt() and 0xff) shl 8)
    private fun u32(p: Int) = u16(p) or (u16(p + 2) shl 16)

    /** RT_xxx 類型 [type]、編號 [id] 的資料位置（檔案偏移）。 */
    private fun resource(type: Int, id: Int): Int? {
        val pe = u32(0x3C)
        val sections = u16(pe + 6)
        val optional = pe + 24
        val table = optional + u16(pe + 20)
        fun offset(rva: Int): Int? {
            for (i in 0 until sections) {
                val s = table + i * 40
                val va = u32(s + 12)
                if (rva >= va && rva < va + maxOf(u32(s + 8), u32(s + 16))) return rva - va + u32(s + 20)
            }
            return null
        }
        val root = offset(u32(optional + 96 + 2 * 8)) ?: return null    // PE32 資料目錄第 2 項
        fun entry(dir: Int, want: Int?): Int? {
            val n = u16(dir + 12) + u16(dir + 14)
            for (i in 0 until n) {
                val e = dir + 16 + i * 8
                if (want == null || u32(e) == want) return u32(e + 4)
            }
            return null
        }
        val t = entry(root, type) ?: return null
        val n = entry(root + (t and 0x7fffffff), id) ?: return null
        val l = entry(root + (n and 0x7fffffff), null) ?: return null
        return offset(u32(root + l))
    }

    /** RT_BITMAP（不透明）。 */
    fun bitmap(id: Int): Pixmap? {
        val p = resource(2, id) ?: return null
        val head = u32(p)
        val w = u32(p + 4)
        val h = u32(p + 8)
        val bpp = u16(p + 14)
        if (bpp != 8 && bpp != 4) return null
        val colors = u32(p + 32).takeIf { it != 0 } ?: (1 shl bpp)
        val pal = p + head
        val bits = pal + colors * 4
        val stride = (w * bpp + 31) / 32 * 4
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val row = bits + (h - 1 - y) * stride
            val i = if (bpp == 8) exe[row + x].toInt() and 0xff
            else (exe[row + x / 2].toInt() shr (if (x % 2 == 0) 4 else 0)) and 0x0f
            out[y * w + x] = 0xff000000.toInt() or (u32(pal + i * 4) and 0xffffff)
        }
        return Pixmap(w, h, out)
    }

    /** RT_CURSOR：回傳圖和熱點。 */
    fun cursor(id: Int): Triple<Pixmap, Int, Int>? {
        val p = resource(1, id) ?: return null
        val hx = u16(p)
        val hy = u16(p + 2)
        val body = p + 4
        val w = u32(body + 4)
        val h = u32(body + 8) / 2
        if (u16(body + 14) != 1) return null
        val stride = (w + 31) / 32 * 4
        val xor = body + u32(body) + 8
        val mask = xor + stride * h
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val row = (h - 1 - y) * stride + x / 8
            val bit = 0x80 shr (x and 7)
            val white = exe[xor + row].toInt() and bit != 0
            val clear = exe[mask + row].toInt() and bit != 0 && !white
            out[y * w + x] = if (clear) 0 else if (white) -1 else 0xff000000.toInt()
        }
        return Triple(Pixmap(w, h, out), hx, hy)
    }

    companion object {
        /** 營帳按鈕 341–344 共用的底圖（48×48），用 344。 */
        const val CAMP_BUTTON = 344
        const val CURSOR_ARROW = 9

        /**
         * 營帳按鈕上的字是簡體、畫死在圖上：用同一張圖上下兩條乾淨的底紋蓋掉中央字區（第 13–36 列），
         * 留下原版的底與框，字由 App 用繁體寫上。
         */
        fun blankCampButton(src: Pixmap): Pixmap {
            val out = src.argb.copyOf()
            val w = src.width
            for (y in 13..36) {
                val from = if (y <= 24) y - 12 else y + 11
                for (x in 2 until w - 2) out[y * w + x] = src.argb[from * w + x]
            }
            return Pixmap(w, src.height, out)
        }
    }
}
