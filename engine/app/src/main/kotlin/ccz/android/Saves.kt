package ccz.android

import android.content.Context
import ccz.data.GameData
import ccz.save.SaveFile
import ccz.io.GameFiles
import java.io.File
import java.util.Calendar

/**
 * 存檔：App 自己的存檔在 App 私有目錄 SV/SV001.E5S…SV020.E5S（原版格式）；
 * 玩家遊戲資料夾裡的原版存檔（game/SV/）只讀不寫。
 */
object Saves {
    const val SLOTS = 20

    class Entry(val file: File, val label: String, val original: Boolean)

    fun dir(context: Context): File = File(context.getExternalFilesDir(null), "SV")

    fun slot(context: Context, i: Int) = File(dir(context), "SV%03d.E5S".format(i + 1))

    /** 寫進檔案的 SYSTEMTIME（年、月、星期、日、時、分、秒、毫秒）。 */
    fun now(): IntArray = Calendar.getInstance().run {
        intArrayOf(get(Calendar.YEAR), get(Calendar.MONTH) + 1, get(Calendar.DAY_OF_WEEK) - 1, get(Calendar.DAY_OF_MONTH),
            get(Calendar.HOUR_OF_DAY), get(Calendar.MINUTE), get(Calendar.SECOND), 0)
    }

    fun write(context: Context, i: Int, bytes: ByteArray) {
        dir(context).mkdirs()
        val temp = File(dir(context), "save.tmp")
        temp.writeBytes(bytes)
        check(temp.renameTo(slot(context, i))) { "無法寫入存檔" }
    }

    /** 存檔的一行說明：時間、城內／戰場、關卡名稱、標題。 */
    fun describe(file: File, data: GameData): String? = runCatching {
        val b = file.readBytes()
        if (!SaveFile.isSave(b)) return null
        fun u16(p: Int) = (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8)
        fun str(p: Int, max: Int) = Game.tw(GameFiles.cString(b, p, max)).replace(Regex("[\\n\\uE000-\\uF8FF\\uFFFD]"), " ").trim()
        val counter = u16(SaveFile.COUNTER_OFFSET)
        val battle = counter % 2 == 1
        val n = counter / 2
        val stage = data.stageNames.getOrNull(n)?.let { Game.tw(it).trim() }.orEmpty()
        val title = listOf(str(SaveFile.PART2 + 5, 0x16), str(SaveFile.PART2 + 0x1B, 0x17)).filter { it.isNotEmpty() && '�' !in it }
        val head = if (battle) "戰場 S_%03d".format(n) else "城內 R_%03d".format(n)
        val name = title.joinToString("　").ifEmpty { stage }
        val y = u16(TIME)
        val time = if (y in 2000..2999) "%d/%02d/%02d %02d:%02d".format(y, u16(TIME + 2), u16(TIME + 6), u16(TIME + 8), u16(TIME + 10)) else ""
        listOf(head, name, time).filter { it.isNotEmpty() }.joinToString("　")
    }.getOrNull()

    /** 「讀取進度」清單：App 的存檔在前，原版存檔在後。 */
    fun list(context: Context, data: GameData): List<Entry> {
        val mine = (0 until SLOTS).mapNotNull { i ->
            val f = slot(context, i)
            if (!f.exists()) null else describe(f, data)?.let { Entry(f, "存檔 ${i + 1}　$it", false) }
        }
        val root = Game.dir(context).listFiles()?.firstOrNull { it.isDirectory && it.name.equals("SV", ignoreCase = true) }
        val original = root?.walkTopDown()?.filter { it.isFile && it.name.matches(Regex("(?i)sv\\d{3}\\.e5s")) }
            ?.sortedBy { it.path }?.mapNotNull { f -> describe(f, data)?.let { Entry(f, "原版 ${f.nameWithoutExtension}　$it", true) } }
            ?.toList().orEmpty()
        return mine + original
    }

    /** 原版的系統檔 SV\SV.E5S（讀檔時帶入環境設定）。 */
    fun settings(context: Context): ByteArray? {
        val root = Game.dir(context).listFiles()?.firstOrNull { it.isDirectory && it.name.equals("SV", ignoreCase = true) }
        return root?.listFiles()?.firstOrNull { it.name.equals("SV.E5S", ignoreCase = true) }?.readBytes()
    }

    /** SYSTEMTIME 在存檔裡的位置（0x501AD0 − 0x501000）。 */
    private const val TIME = 0xAD0
}
