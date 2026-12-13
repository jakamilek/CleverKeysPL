import java.io.File
import java.lang.management.ManagementFactory
import tribixbite.cleverkeys.swipe.geometric.*

private fun layout(): LayoutGeometry {
    val keys = mutableListOf<SwipeKey>()
    for ((r, row) in listOf("qwertyuiop", "asdfghjkl", "zxcvbnm").withIndex()) {
        row.forEachIndexed { c, letter ->
            keys.add(SwipeKey(keys.size, letter.toString(), (c + listOf(.5f, 1f, 2f)[r])/10,
                (r+.5f)/3, .1f, 1f/3, r, c, true))
        }
    }
    return LayoutGeometry(keys, keys.associate { it.label.single().code to intArrayOf(it.id) },
        mapOf('ł'.code to keys.single { it.label == "l" }.id), 2.5f, .1f)
}

fun main(args: Array<String>) {
    val bytes = File(args[1]).readBytes()
    if (args[0] == "verify") {
        val old = PreviousReader.readEntries(bytes)
        val current = CkdtDictionaryReader.readEntries(bytes)
        val dict = CkdtDictionaryReader.read(bytes, "pl") as ArrayBackedDictionary
        check(old.size == current.size && old.size == dict.size)
        val weights = checkNotNull(dict.frequencies)
        for ((i, entry) in old.withIndex()) {
            check(current[i].word == entry.word && current[i].rank == entry.rank)
            check(dict.word(i) == entry.word && weights[i] == (255 - entry.rank).coerceAtLeast(1).toByte())
        }
        val index = displayOrdinals(dict)
        check(!index.isInitialized())
        val first = mutableMapOf<String, Int>()
        old.forEachIndexed { i, entry -> first.putIfAbsent(entry.word.lowercase(), i) }
        check(index.value == first && index.isInitialized())
        println("OK ${args[1]} ${old.size}")
        return
    }
    val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    val id = Thread.currentThread().threadId()
    val before = bean.getThreadAllocatedBytes(id)
    val t0 = System.nanoTime()
    val dict = when (args[0]) {
        "old" -> PreviousReader.read(bytes, "pl")
        "new" -> CkdtDictionaryReader.read(bytes, "pl")
        else -> error("unknown mode")
    }
    val t1 = System.nanoTime()
    val allocated = bean.getThreadAllocatedBytes(id) - before
    val ordinals = displayOrdinals(dict)
    // Baseline always built this index. New PL path here has no user joiner.
    if (args[0] == "old") ordinals.value
    val t2 = System.nanoTime()
    val prepared = bean.getThreadAllocatedBytes(id) - before
    val keys = layout()
    val engine = GeometricSwipeEngine()
    val warm = engine.warmUp(keys, dict)
    val points = "praca".mapIndexed { i, c ->
        val key = keys.keys.single { it.label.single() == c }
        TracePoint(key.cx * 1000, key.cy * 400, i * 75L)
    }
    val result = engine.decode(GeometricSwipeRequest(points, 1000f, 400f, keys, dict))
    val end = System.nanoTime()
    check(result.words.isNotEmpty())
    println("${args[0]} ${(t1-t0)/1e6} ${allocated/1048576.0} ${(t2-t0)/1e6} ${prepared/1048576.0} ${(end-t0)/1e6} " +
        "${warm.typeableWordCount} ${result.words} ${result.scores}")
}
