package ccz.desktop

import ccz.data.NewGame
import ccz.io.GameFiles
import ccz.script.EngineMemory
import ccz.script.Instr
import ccz.script.ScriptHost
import ccz.script.ScriptVM
import java.io.File

/**
 * 把全部城內劇本 R_*.eex 丟進 ScriptVM，統計還沒支援的指令（v0.7 劇情串接用）。
 * 宿主什麼都不做（條件一律不成立、選擇題答 1），所以只會走到無條件的部分；完整的指令次數用靜態反組譯（out/eex）算。
 * 用法：./gradlew :desktop:storyScan --args="<遊戲目錄>"
 */
fun main(args: Array<String>) {
    val files = GameFiles(File(args[0]))
    val unknown = sortedMapOf<Int, Int>()
    val unknownFiles = HashMap<Int, MutableSet<String>>()
    val gaps = sortedMapOf<String, Int>()
    var scripts = 0
    var errors = 0
    for (name in files.list("RS").filter { Regex("rs/r_\\d{3}\\.eex").matches(it) }.sorted()) {
        scripts++
        val mem = EngineMemory(File(args[0], "Ekd5.exe").readBytes())
        NewGame.init(mem, files)
        val host = object : ScriptHost {
            override fun test(ins: Instr, vm: ScriptVM) = false
        }
        val vm = ScriptVM(files.bytes(name), mem, host)
        var count = 0
        vm.trace = { if (++count > 200_000) error("超過 200000 條指令") }
        try {
            for (scene in 0 until vm.sceneCount) {
                vm.start(scene)
                while (vm.next() != null) vm.answer(1)
            }
        } catch (e: Exception) {
            errors++
            System.err.println("$name: $e")
        }
        for ((op, n) in vm.unknown) {
            unknown.merge(op, n, Int::plus)
            unknownFiles.getOrPut(op) { mutableSetOf() } += name
        }
        for ((g, n) in vm.gaps) gaps.merge(g, n, Int::plus)
    }
    println("R 劇本 $scripts 個，出錯 $errors 個")
    for ((op, n) in unknown) println("未支援 0x%02x ×%d（%d 個劇本）".format(op, n, unknownFiles[op]!!.size))
    for ((g, n) in gaps) println("缺口 $g ×$n")
}
