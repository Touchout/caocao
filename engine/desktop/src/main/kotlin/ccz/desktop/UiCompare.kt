package ccz.desktop

import ccz.anim.Pixmap
import ccz.io.GameFiles
import ccz.ui.ExeImages
import ccz.ui.Relabel
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import javax.imageio.ImageIO

/**
 * 改字圖的原圖對照（跟 App 用同一套 Relabel 合成）。
 * 用法：./gradlew :desktop:uiCompare --args="<遊戲目錄> <遮罩目錄 app/src/main/assets/ui> <輸出.png>"
 */
fun main(args: Array<String>) {
    val files = GameFiles(File(args[0]))
    val assets = File(args[1])
    fun pixmap(img: BufferedImage) =
        Pixmap(img.width, img.height, img.getRGB(0, 0, img.width, img.height, null, 0, img.width))
    fun image(p: Pixmap) = BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB).also {
        it.setRGB(0, 0, p.width, p.height, p.argb, 0, p.width)
    }
    fun mask(name: String): Pixmap {
        val img = ImageIO.read(File(assets, "$name.png"))
        val v = img.raster.getSamples(0, 0, img.width, img.height, 0, null as IntArray?)
        return Pixmap(img.width, img.height, IntArray(v.size) { v[it] })
    }
    /** U_select 的洋紅邊不純，跟 App 一樣用寬鬆的門檻轉透明。 */
    fun archive(path: String, i: Int): BufferedImage {
        val src = ImageIO.read(ByteArrayInputStream(files.archive(path)[i]))
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until src.height) for (x in 0 until src.width) {
            val c = Color(src.getRGB(x, y))
            out.setRGB(x, y, if (c.red > 200 && c.green < 60 && c.blue > 200) 0 else c.rgb)
        }
        return out
    }

    val exe = ExeImages(files.bytes("Ekd5.exe"))
    val buttons = archive("E5/U_select.e5", 11)
    val logo = archive("E5/Logo.e5", 0)

    class Row(val label: String, val before: BufferedImage, val after: BufferedImage, val scale: Int)
    val rows = ArrayList<Row>()
    listOf(Triple(344, "camp_sortie", "出兵→出陣"), Triple(343, "camp_equip", "装备→裝備"), Triple(342, "camp_buy", "买进→買進"),
        Triple(341, "camp_sell", "卖出→賣出"), Triple(344, "camp_save", "（新增）存檔")).forEach { (id, m, label) ->
        rows += Row(label, image(exe.bitmap(id)!!), image(Relabel.campButton(exe.bitmap(ExeImages.CAMP_BUTTON)!!, mask(m))), 4)
    }
    val blank = pixmap(buttons.getSubimage(0, 8 * 44, 176, 44))
    listOf(Triple(0, "title_new", "刀兵初現→新遊戲"), Triple(1, "title_load", "烽烟再起→讀取進度"),
        Triple(2, "title_stage", "沙場點兵→關卡測試"), Triple(3, "title_import", "南山放馬→匯入資料")).forEach { (i, m, label) ->
        rows += Row(label, buttons.getSubimage(0, i * 44, 176, 44), image(Relabel.titleButton(blank, mask(m))), 2)
    }
    val title = image(Relabel.titleImage(pixmap(logo), listOf(mask("logo_guo"), mask("logo_zhuan"))))
    rows += Row("標題圖 国、传→國、傳", logo, title.getSubimage(0, 0, title.width, title.height), 1)

    val width = 1560
    val heights = rows.map { if (it.scale == 1) 400 else it.before.height * it.scale }
    val out = BufferedImage(width, heights.sum() + 40 + rows.size * 14, BufferedImage.TYPE_INT_RGB)
    val g = out.createGraphics()
    g.color = Color(60, 64, 72)
    g.fillRect(0, 0, width, out.height)
    g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
    g.font = Font("Noto Sans CJK TC", Font.PLAIN, 20)
    g.color = Color.WHITE
    g.drawString("改字對照：左 = 原版圖，右 = App 顯示", 10, 26)
    var y = 40
    for ((i, r) in rows.withIndex()) {
        g.color = Color.WHITE
        g.drawString(r.label, 10, y + 24)
        val h = heights[i]
        val bw = r.before.width * h / r.before.height
        g.drawImage(r.before, 220, y, bw, h, null)
        g.drawImage(r.after, 220 + bw + 30, y, bw, h, null)
        y += h + 14
    }
    g.dispose()
    ImageIO.write(out, "png", File(args[2]))
    println("完成：${args[2]}")
}
