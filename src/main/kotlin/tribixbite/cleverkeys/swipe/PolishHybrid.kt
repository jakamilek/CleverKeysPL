package tribixbite.cleverkeys.swipe

import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.swipe.geometric.*
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.concurrent.*

internal object OpenSwipeNative {
    init { System.loadLibrary("polish_swipe") }
    external fun create(weights: ByteArray, dictionary: ByteArray): Long
    external fun predict(handle: Long, keys: FloatArray, trace: FloatArray, aspect: Float): ByteArray?
    external fun destroy(handle: Long)
}

internal object PolishHybridRank {
    // Match the offline 3/2/1 trial. Ties follow first occurrence, geometric first.
    fun combine(base: PredictionResult, extra: List<String>): PredictionResult {
        if (extra.isEmpty() || base.words.isEmpty()) return base
        val votes = linkedMapOf<String, Int>()
        for (row in listOf(base.words, extra)) {
            row.distinct().take(3).forEachIndexed { index, word ->
                votes[word] = (votes[word] ?: 0) + 3 - index
            }
        }
        val front = votes.keys.sortedByDescending { votes.getValue(it) }
        val words = front + base.words.filterNot { it in votes }
        val total = votes.values.sum()
        return PredictionResult(words, words.map { (votes[it] ?: 0) * 1000 / total })
    }
}

/** One serial owner per IME. No pending queue of finger traces. */
internal class PolishHybrid(private val weights: () -> ByteArray) : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "PolishHybrid") }
    private var handle = 0L // worker only
    private var closed = false
    private var busy = false
    private var ready: Long? = null
    private var failed: Long? = null

    private fun release() {
        if (handle != 0L) OpenSwipeNative.destroy(handle)
        handle = 0L
    }

    @Synchronized
    fun warm(dictionary: ArrayBackedDictionary, version: Long) {
        if (closed || busy || ready == version || failed == version || dictionary.language != "pl") return
        val frequencies = dictionary.frequencies ?: return
        busy = true
        ready = null
        worker.execute {
            try {
                release()
                val model = weights()
                val hash = MessageDigest.getInstance("SHA-256").digest(model)
                check(hash.joinToString("") { "%02x".format(it) } ==
                    "941272a7017229a73e07d1c0bd766757e739174db3a42fb622c26256b8c46110")
                val bytes = ByteArrayOutputStream(dictionary.size * 12)
                for (i in 0 until dictionary.size) {
                    val word = dictionary.word(i)
                    if (word.length !in 1..64 || !word.all { it.isLetter() || it in "-'’" }) continue
                    val utf = word.toByteArray()
                    bytes.write(frequencies[i].toInt())
                    bytes.write(utf.size)
                    bytes.write(utf)
                }
                handle = OpenSwipeNative.create(model, bytes.toByteArray())
            } catch (_: LinkageError) {
                // Optional native backend absent on this device.
            } catch (_: Exception) {
                // Failed asset check or dictionary import. Geometric remains available.
            } finally {
                synchronized(this) {
                    if (handle != 0L) ready = version else failed = version
                    busy = false
                }
            }
        }
    }

    @Synchronized
    fun start(request: GeometricSwipeRequest): Future<List<String>>? {
        val dict = request.dictionary
        if (closed || busy || dict.language != "pl" || ready != dict.version ||
            request.points.size !in 2..8192) return null
        val keys = request.layout.keys.filter { it.isLetterNode }
            .sortedBy { it.label.lowercase() }
        if (keys.size != 26 || keys.map { it.label.lowercase() }.joinToString("") !=
            "abcdefghijklmnopqrstuvwxyz" || keys.any { it.label.length != 1 }) return null
        busy = true
        return worker.submit(Callable {
            try {
                // Convert full view coordinates to the actual letter box, excluding toolbar,
                // number row and control keys. Recompute for each trace (rotation/resizing).
                val x0 = keys.minOf { it.cx - it.w / 2 }
                val y0 = keys.minOf { it.cy - it.h / 2 }
                val w = keys.maxOf { it.cx + it.w / 2 } - x0
                val h = keys.maxOf { it.cy + it.h / 2 } - y0
                val rects = FloatArray(104)
                keys.forEachIndexed { i,k ->
                    rects[i*4] = (k.cx-x0)/w
                    rects[i*4+1] = (k.cy-y0)/h
                    rects[i*4+2] = k.w/(2*w)
                    rects[i*4+3] = k.h/(2*h)
                }
                val trace = FloatArray(request.points.size*3)
                request.points.forEachIndexed { i,p ->
                    trace[i*3] = (p.x/request.keyAreaWidthPx-x0)/w
                    trace[i*3+1] = (p.y/request.keyAreaHeightPx-y0)/h
                    trace[i*3+2] = (p.tMillis-request.points.first().tMillis).toFloat()
                }
                OpenSwipeNative.predict(handle, rects, trace, h*request.keyAreaHeightPx/(w*request.keyAreaWidthPx))
                    ?.decodeToString()?.lines().orEmpty()
            } finally {
                synchronized(this) { busy = false }
            }
        })
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        worker.execute { release() }
        worker.shutdown()
    }
}
