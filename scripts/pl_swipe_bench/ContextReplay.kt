import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.swipe.PolishHybridRank
import tribixbite.cleverkeys.swipe.SwipeContextRescorer
import java.io.File

// No test labels. Replay the two top threes with and without a bigram history.
fun main(args: Array<String>) {
    val dir = File(args.single())
    fun rows(engine: String) = File(dir, "$engine.tsv").readLines().mapIndexed { i, line ->
        val parts = line.split('\t')
        require(parts.size == 3 && parts[0].toInt() == i)
        parts[2].trim().split(' ').filter { it.isNotBlank() }.take(3)
    }
    val geo = rows("geo")
    val extra = rows("open")
    val history = File(dir, "history").readLines()
    require(geo.size == extra.size && geo.size == history.size)
    for (i in geo.indices) {
        // Empty native output needs the original geometric scores, absent in Replay.kt.
        require(geo[i].isNotEmpty() && extra[i].isNotEmpty())
        val result = PolishHybridRank.combine(PredictionResult(geo[i], emptyList()), extra[i])
        val counts = history[i].split(' ')
        val total = counts.first().toInt()
        val frequencies = counts.drop(1).associate {
            it.substringBefore(':') to it.substringAfter(':').toInt()
        }
        val evidence = result.words.map {
            val n = frequencies[it.lowercase()] ?: 0
            val p = if (total > 0) n.toFloat() / total else 0f
            if (n < 2 || p < 0.01f) SwipeContextRescorer.Evidence.NONE
            else SwipeContextRescorer.Evidence(((1f + p) * (1f + p)).toDouble(), n, p)
        }
        val order = SwipeContextRescorer.rescoreOrder(result.scores, evidence)
        println(listOf(i, result.words.joinToString(" "), result.scores.joinToString(" "),
            order.joinToString(" ")).joinToString("\t"))
    }
}
