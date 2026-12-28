package ccz

import ccz.io.GameFiles
import ccz.text.GameText
import ccz.text.SimplifiedCheck
import ccz.text.TextCorpus
import ccz.text.Zh
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ZhCorpusTest {
    /** 原文（遊戲裡的寫法）→ 期望的繁體。 */
    @Test
    fun trickyPhrases() {
        val cases = listOf(
            "皇后" to "皇后", "何太后及王妃" to "何太后及王妃", "然后" to "然後", "备入川后，他" to "備入川後，他",
            "头发" to "頭髮", "出发" to "出發", "千钧一发" to "千鈞一髮", "这里" to "這裡", "日行千里" to "日行千里",
            "敌军的士气" to "敵軍的士氣", "守门的士兵" to "守門的士兵", "出卖的对象" to "出賣的對象", "发布檄文" to "發佈檄文",
            "从口鼻溢出" to "從口鼻溢出", "鼠标" to "滑鼠", "软件" to "軟體",
            "可是只有云长" to "可是只有雲長", "古人有云" to "古人有云", "一只猛虎" to "一隻猛虎", "船只" to "船隻",
            "下周瑜" to "下周瑜", "出征" to "出征", "征调" to "徵調", "特征" to "特徵",
            "谁敢干涉" to "誰敢干涉", "干得好" to "幹得好", "高干" to "高幹", "若干" to "若干",
            "挣扎" to "掙扎", "扎营" to "紮營", "怀念" to "懷念", "念咒" to "唸咒", "后面包围" to "後面包圍",
            "岳不群" to "岳不群", "五岳派" to "五嶽派", "岳父" to "岳父", "范彊" to "范彊", "范围" to "範圍",
            "刘辟" to "劉辟", "开辟" to "開闢", "丑时" to "丑時", "文丑" to "文丑", "丑陋" to "醜陋", "于禁" to "于禁",
            "终于" to "終於", "凯旋回到" to "凱旋回到", "迂回" to "迂迴", "姜维" to "姜維", "不准出击" to "不准出擊",
            "准备" to "準備", "倒霉" to "倒楣", "装备丶特技" to "裝備、特技", "傢夥" to "傢伙", "孔明复活阵亡武将" to "孔明復活陣亡武將",
            "你干得很好" to "你幹得很好", "快干掉他们" to "快幹掉他們", "是吕布干的" to "是呂布幹的", "洗干净" to "洗乾淨",
        )
        val wrong = cases.filter { (src, want) -> Zh.toTraditional(src) != want }
            .map { (src, want) -> "$src → ${Zh.toTraditional(src)}（應為 $want）" }
        assertTrue(wrong.isEmpty(), wrong.joinToString("\n"))
    }

    /** 全部遊戲字串轉換後沒有簡體字。需要遊戲檔（-Pgame=…），沒給就跳過。 */
    @Test
    fun noSimplifiedLeft() {
        val dir = System.getProperty("ccz.game") ?: return
        val entries = TextCorpus.collect(GameFiles(File(dir)))
        assertTrue(entries.size > 90_000, "字串數 ${entries.size}")
        val bad = entries.mapNotNull { e ->
            val t = GameText.display(e.raw)
            SimplifiedCheck.residue(t).takeIf { it.isNotEmpty() }?.let { "${e.source} ${it.joinToString("")}：$t" }
        }
        assertEquals(emptyList(), bad.take(30), "${bad.size} 個字串有簡體字")
    }
}
