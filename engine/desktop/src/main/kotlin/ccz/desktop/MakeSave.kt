package ccz.desktop

import ccz.data.ClassTables
import ccz.data.GameData
import ccz.io.GameFiles
import ccz.script.ScriptEvent
import ccz.script.ScriptVM
import ccz.story.CampButton
import ccz.story.StoryEvent
import ccz.story.StorySession
import java.io.File

/**
 * 做一個測試用存檔：直接跳到 R_001 的出陣前（設旗標跳過前面的 scene，跟許子將、夏侯惇說完話、營帳按鈕出現），
 * 用來在 App 裡檢查城內與出陣畫面。用法：./gradlew :desktop:makeSave --args="<遊戲目錄> <輸出.E5S>"
 */
fun main(args: Array<String>) {
    val files = GameFiles(File(args[0]))
    val story = StorySession(files, GameData(files), ClassTables(files))
    listOf(500, 1831, 1832, 1838).forEach { story.mem.setFlag(it, true) }
    story.mem.setU16(ScriptVM.STAGE, 2)
    fun idle(): StoryEvent.CityIdle {
        while (true) {
            val e = story.next() ?: error("停住了")
            if (e is StoryEvent.CityIdle) return e
            val show = (e as? StoryEvent.Show)?.event
            if (show is ScriptEvent.Choice) story.answer(1)
            if (show is ScriptEvent.YesNo) story.answer(1)
        }
    }
    idle()
    for (who in listOf(157, 1, 1)) { story.click(who); idle() }
    check(CampButton.SORTIE in story.city.camp) { "營帳按鈕沒有出現" }
    File(args[1]).writeBytes(story.save()!!)
    println("已寫 ${args[1]}")
}
