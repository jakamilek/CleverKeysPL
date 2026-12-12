import java.io.File
import tribixbite.cleverkeys.swipe.geometric.*
import tribixbite.cleverkeys.swipe.PolishHybridRank
import tribixbite.cleverkeys.PredictionResult

fun main(args: Array<String>) {
    val bytes = File(args[0]).readBytes()
    check(PolishCaseIndex.supports(bytes))
    check(!PolishCaseIndex.supports(byteArrayOf()))
    val base = CkdtDictionaryReader.read(bytes, "pl")
    val data = File("src/main/assets/pl_cases/cases.bin").readBytes()
    val cases = checkNotNull(PolishCaseIndex.load(base, data))
    check(PolishCaseIndex.load(base, data.copyOf(100)) == null)
    val words = listOf("praca", "pracy", "pracę")
    val scores = listOf(100, 80, 65)
    check(cases.pickAtCursor("Idę do ", words, scores) == 1)
    check(cases.pickAtCursor("w ", words, scores) == 1)
    check(cases.pickAtCursor("przez ", words, scores) == 2)
    check(cases.pickAtCursor("do. ", words, scores) == 0)
    check(cases.pickAtCursor("do ", words, listOf(100, 49, 40)) == 0)
    check(cases.pickAtCursor("do ", listOf("Praca", "pracy", "pracę"), scores) == 0)
    check(cases.pickAtCursor("do ", words, emptyList()) == 0)
    for (path in args.drop(1)) {
        fun rows(file: String) = File(path, file).readLines().mapIndexed { i, line ->
            val parts = line.split('\t')
            require(parts[0].toInt() == i)
            parts.last().split(' ').filter(String::isNotEmpty)
        }
        val geo = rows("geo.tsv")
        val open = rows("open.tsv")
        val previous = File(path, "previous").readLines()
        val truth = File(path, "truth").readLines()
        check(listOf(geo.size, open.size, previous.size, truth.size).distinct().size == 1)
        var gain = 0
        var loss = 0
        var changed = 0
        var skipped = 0
        for (i in geo.indices) {
            if (geo[i].isEmpty() || open[i].isEmpty()) { skipped++; continue }
            val combined = PolishHybridRank.combine(PredictionResult(geo[i], emptyList()), open[i])
            val pick = cases.pickAtCursor(previous[i] + " ", combined.words, combined.scores)
            if (pick == 0) continue
            check(pick in 1..2)
            val (id, goal) = truth[i].split(' ')
            check(id.toInt() == i)
            changed++
            if (combined.words[0] == goal) loss++
            if (combined.words[pick] == goal) gain++
        }
        println("$path n=${geo.size} skipped=$skipped changes=$changed gains=$gain losses=$loss")
    }
}
