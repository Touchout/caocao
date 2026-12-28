package ccz.desktop

import ccz.io.GameFiles
import ccz.text.GameText
import ccz.text.SimplifiedCheck
import ccz.text.TextCorpus
import java.io.File

/**
 * 簡轉繁稽核：所有遊戲字串轉換後列出殘留的簡體字／非 Big5 字。
 * 用法：./gradlew :desktop:textScan --args="<遊戲目錄> [輸出.tsv]"（tsv = 類別、出處、原文、轉換結果）
 */
fun main(args: Array<String>) {
    val entries = TextCorpus.collect(GameFiles(File(args[0])))
    val left = sortedMapOf<Char, MutableList<TextCorpus.Entry>>()
    var bad = 0
    val tsv = StringBuilder()
    fun esc(s: String) = s.replace("\r", "").replace("\n", "\\n").replace("\t", " ")
    for (e in entries) {
        val t = GameText.display(e.raw)
        tsv.append(e.kind).append('\t').append(e.source).append('\t').append(esc(e.raw)).append('\t').append(esc(t)).append('\n')
        val r = SimplifiedCheck.residue(t)
        if (r.isNotEmpty()) bad++
        for (c in r.distinct()) left.getOrPut(c) { mutableListOf() } += e
    }
    args.getOrNull(1)?.let { File(it).writeText(tsv.toString()) }
    println("字串 ${entries.size} 個（不重複 ${entries.map { it.raw }.toSet().size}）：" +
        entries.groupingBy { it.kind }.eachCount())
    println("有殘留的字串 $bad 個，殘留字 ${left.size} 種")
    for ((c, es) in left) {
        val e = es.first()
        val t = GameText.display(e.raw)
        val i = t.indexOf(c)
        println("%c U+%04X %s ×%d　%s　%s".format(c, c.code, if (c in SimplifiedCheck.simplifiedOnly) "簡" else "非Big5", es.size,
            e.source, esc(t.substring(maxOf(0, i - 8), minOf(t.length, i + 9)))))
    }
}
