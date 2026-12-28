package ccz.text

/**
 * 簡體 → 繁體（台灣用字），OpenCC 的 s2tw 加本專案詞表：
 *  1. CustomPhrases（本專案的修正）+ STPhrases + STCharacters 最長比對
 *  2. TWVariantsPhrases + TWVariants 最長比對
 *  3. TwFixes（台灣用語、人名、一簡多繁誤轉）最長比對
 * 原文本來就是繁體的字不會被改動。字典取自 OpenCC（Apache 2.0），見 resources/ccz/opencc/NOTICE.txt。
 */
object Zh {
    private class Dict(val map: Map<String, String>) {
        val maxLen = map.keys.maxOf { it.length }

        fun convert(s: String): String {
            val sb = StringBuilder(s.length)
            var i = 0
            while (i < s.length) {
                var hit = false
                for (len in minOf(maxLen, s.length - i) downTo 1) {
                    val v = map[s.substring(i, i + len)] ?: continue
                    sb.append(v)
                    i += len
                    hit = true
                    break
                }
                if (!hit) sb.append(s[i++])
            }
            return sb.toString()
        }
    }

    private fun load(vararg names: String): Dict {
        val map = HashMap<String, String>()
        for (name in names) {
            Zh::class.java.getResourceAsStream("/ccz/opencc/$name")!!.bufferedReader().forEachLine { line ->
                val tab = line.indexOf('\t')
                if (tab > 0) {
                    val key = line.substring(0, tab)
                    // 同一個鍵在前面的字典已有時保留前者（詞組優先於單字）
                    map.putIfAbsent(key, line.substring(tab + 1).substringBefore(' '))
                }
            }
        }
        return Dict(map)
    }

    private val st by lazy { load("CustomPhrases.txt", "STPhrases.txt", "STCharacters.txt") }
    private val twVariants by lazy { load("TWVariantsPhrases.txt", "TWVariants.txt") }
    private val fixes by lazy { load("TwFixes.txt") }

    fun toTraditional(s: String): String = fixes.convert(twVariants.convert(st.convert(s)))
}
