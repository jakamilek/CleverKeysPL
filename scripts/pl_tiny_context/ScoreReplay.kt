package tribixbite.cleverkeys.swipe
import tribixbite.cleverkeys.swipe.geometric.*
import java.io.File

fun main(args: Array<String>) {
    val keys = File("keys.tsv").readLines().drop(1).mapIndexed { i, line ->
        val p = line.split('\t')
        SwipeKey(i, p[0], p[1].toFloat(), p[2].toFloat(), 2*p[3].toFloat(),
            2*p[4].toFloat(), (p[2].toFloat()*3).toInt(), (p[1].toFloat()*10).toInt(), true)
    }
    val words = File("lex.tsv").readLines().map { it.substringBefore('\t') }.toTypedArray()
    require(words.size == 205550)
    val engine = GeometricSwipeEngine(GeometricEngineConfig(maxResults=10))
    val dict = ArrayBackedDictionary("pl", 1L, words)
    val layout = LayoutGeometry(keys, keys.associate { it.label.single().code to intArrayOf(it.id) },
        mapOf('ł'.code to keys.single { it.label == "l" }.id), 2.5f, 0.1f)
    System.err.println(engine.warmUp(layout,dict).typeableWordCount)
    val prefix=args.firstOrNull().orEmpty()
    File(prefix+"decoded.tsv").bufferedReader().use { reader ->
        File(prefix+"traces").forEachLine { line ->
            val fields=line.split(' ')
            val extra=reader.readLine().split('\t')
            require(extra.first()==fields.first())
            val points=fields.drop(1).chunked(3).map {
                TracePoint(it[0].toFloat(),it[1].toFloat(),it[2].toLong())
            }
            val base=engine.decode(GeometricSwipeRequest(points,1000f,400f,layout,dict))
            val combined=PolishHybridRank.combine(base,extra.last().trim().split(' ').filter { it.isNotBlank() })
            println(listOf(fields.first(),base.words.zip(base.scores).joinToString(" "){it.first+":"+it.second},combined.words.zip(combined.scores).joinToString(" "){it.first+":"+it.second}).joinToString("\t"))
        }
        check(reader.readLine()==null)
    }
}
