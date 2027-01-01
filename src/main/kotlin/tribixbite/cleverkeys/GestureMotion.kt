package tribixbite.cleverkeys

import kotlin.math.*

/** Independent shadow estimates. No class in this file can promote a candidate. */
internal enum class MotionSignal { POSITION, BEND, LOOP, PACE }
internal data class MotionSample(val bin: Int, val u: Float, val v: Float,
                                 val penalty: Float = 0f, val train: Boolean = true)
internal class MotionReading(val path: String) {
    val channels = Array(4) { ArrayList<MotionSample>(4) }
}

/** Exists only on the decoder worker. Reuses the existing loop detector's
 * compressed polyline. Only candidate measurements leave the worker. */
internal class MotionCapture {
    private lateinit var x: FloatArray
    private lateinit var y: FloatArray
    private lateinit var xy: FloatArray
    private lateinit var arc: FloatArray
    private lateinit var clock: LongArray
    private var size = 0
    private var timed = false
    private var dimensions: FloatArray? = null

    fun loop(index: Int, width: Float, height: Float, capacity: Int) {
        val box = dimensions ?: FloatArray(2*capacity).also { dimensions = it }
        box[index*2] = width
        box[index*2+1] = height
    }

    fun accept(xs: FloatArray, ys: FloatArray, path: FloatArray, distances: FloatArray,
               times: LongArray, reliable: Boolean) {
        if (distances.size < 3 || distances.last() !in 2.5f..140f) return
        x = xs
        y = ys
        xy = path
        arc = distances
        clock = times
        timed = reliable
        size = distances.size
    }

    fun finish(words: List<String>, hint: String?, crossings: List<String>): Map<String,MotionReading> {
        if (size == 0) return emptyMap()
        val out = LinkedHashMap<String,MotionReading>()
        for (word in words.take(10) + listOfNotNull(hint) + crossings.take(2)) {
            if (Thread.currentThread().isInterrupted) return emptyMap()
            if (word.length !in 3..12) continue
            val lower = word.lowercase()
            if (lower in out) continue
            val path = buildString {
                for (ch in lower) {
                    val p = "ąćęłńóśźż".indexOf(ch)
                    append(if (p < 0) ch else "acelnoszz"[p])
                }
            }
            if (path.any { it !in 'a'..'z' } || (1..path.lastIndex).any { path[it] == path[it-1] }) continue
            val reading = measure(path) ?: continue
            out[lower] = reading
        }
        return out
    }

    // Sample by progress, not the nearest key in the whole stroke. This
    // distinguishes a turn from the next pass through the same key.
    private fun measure(path: String): MotionReading? {
        val keys = IntArray(path.length) { path[it]-'a' }
        val dist = FloatArray(keys.size)
        for (j in 1 until keys.size) {
            val a = keys[j-1]
            val b = keys[j]
            dist[j] = dist[j-1]+hypot(x[b]-x[a],y[b]-y[a])
        }
        val length = arc.last()
        val scale = length/dist.last()
        if (scale !in 0.62f..1.55f) return null
        val out = MotionReading(path)
        val boxes = dimensions
        val duration = (clock[size-1]-clock[0]).toFloat()
        var at = 1
        var prev = 0
        var activeBend = false
        for (j in 1 until keys.lastIndex) {
            val a = keys[j-1]
            val b = keys[j]
            val c = keys[j+1]
            val target = dist[j]*scale
            while (at < size-1 && arc[at] < target) at++
            val before = at-1
            val t = ((target-arc[before])/maxOf(0.001f,arc[at]-arc[before])).coerceIn(0f,1f)
            val u = xy[2*before]*(1-t)+xy[2*at]*t
            val v = xy[2*before+1]*(1-t)+xy[2*at+1]*t
            val dx = u-x[b]
            val dy = v-y[b]
            val ax = x[b]-x[a]
            val ay = y[b]-y[a]
            val bx = x[c]-x[b]
            val by = y[c]-y[b]
            val dir = if (abs(ax) >= abs(ay)) (if (ax > 0) 0 else 1) else (if (ay > 0) 2 else 3)
            val error = hypot(dx,dy)
            if (error > 1.65f) return null
            out.channels[0].add(MotionSample(dir,dx,dy,train = error <= 0.9f))

            // Locate a local vertex near this letter, with neighbours far
            // enough apart to avoid measuring tiny touchscreen oscillations.
            val k = if (target-arc[before] < arc[at]-target) before else at
            if (k <= prev || k >= size-1 || abs(arc[k]-target) > 0.55f) continue
            prev = k
            var l = k-1
            var r = k+1
            while (l > 0 && arc[k]-arc[l] < 0.38f) l--
            while (r < size-1 && arc[r]-arc[k] < 0.38f) r++
            val ideal = ((ax*bx+ay*by)/(hypot(ax,ay)*hypot(bx,by))).coerceIn(-1f,1f)
            val group = if (ideal > 0.70f) 0 else if (ideal < -0.70f) 1 else if (ax*by < ay*bx) 2 else 3
            val ux = xy[2*k]-xy[2*l]
            val uy = xy[2*k+1]-xy[2*l+1]
            val vx = xy[2*r]-xy[2*k]
            val vy = xy[2*r+1]-xy[2*k+1]
            val divisor = hypot(ux,uy)*hypot(vx,vy)
            if (divisor > 0.05f && (boxes?.get(2*k) ?: 0f) == 0f) {
                val turn = ((ux*vx+uy*vy)/divisor).coerceIn(-1f,1f)
                val cross = (ux*vy-uy*vx)/divisor
                val expected = (ax*by-ay*bx)/(hypot(ax,ay)*hypot(bx,by))
                if (turn < 0.80f) activeBend = true
                out.channels[1].add(MotionSample(group,(turn-ideal)*0.5f,(cross-expected)*0.5f))
            }
            if (timed && duration > 0f) {
                val span = arc[r]-arc[l]
                val elapsed = clock[r]-clock[l]
                if (span in 0.45f..1.75f && elapsed > 0) {
                    // Absolute pace and slowdown relative to this gesture.
                    val rate = elapsed.toFloat()/span
                    out.channels[3].add(MotionSample(group,
                        ln(rate/40f).coerceIn(-2f,2f),ln(rate*length/duration).coerceIn(-2f,2f)))
                }
            }
        }
        if (!activeBend) out.channels[1].clear()
        if (boxes != null) for (k in 1 until size-1) {
            val w = boxes[2*k]
            if (w == 0f) continue
            val h = boxes[2*k+1]
            var miss = 1.5f
            for (j in 1 until keys.lastIndex) {
                if (abs(arc[k]-dist[j]*scale) > 0.78f) continue
                val b = keys[j]
                miss = minOf(miss,hypot(xy[2*k]-x[b],xy[2*k+1]-y[b]))
            }
            // Diameter and aspect ratio calibrate the expected extent of
            // a user's loop. Unmatched loops count against the spelling.
            out.channels[2].add(MotionSample(0,sqrt(w*h),ln(w/h),miss,miss <= 0.55f))
        }
        return out
    }
}

internal data class MotionScore(val measured: Int, val compared: Int, val matched: Int,
                               val original: Int, val other: Int, val unknown: Int) {
    val different get() = matched+original+other+unknown
}

/** A decision is frozen at the original commit. A later selection can
 * label it, but can never alter it retroactively. */
internal class MotionTrial(val choices: List<MotionReading?>, val predictions: IntArray)

internal class MotionProfile {
    private val counts = IntArray(24)
    private val mass = FloatArray(16)
    private val meanX = FloatArray(16)
    private val meanY = FloatArray(16)
    var gestures = 0
        private set

    fun stats(): List<MotionScore> = List(4) { channel ->
        val i = channel*6
        MotionScore(counts[i],counts[i+1],counts[i+2],counts[i+3],counts[i+4],counts[i+5])
    }

    private fun cost(channel: Int, row: MotionReading): Float? {
        val samples = row.channels[channel]
        if (samples.isEmpty()) return null
        var distance = 0f
        var calibrated = false
        for (sample in samples) {
            val bin = channel*4+sample.bin
            val trust = (mass[bin]/4f).coerceIn(0f,1f)
            if (trust >= 0.75f) calibrated = true
            val dx = sample.u-meanX[bin]*trust
            val dy = sample.v-meanY[bin]*trust
            distance += if (channel == MotionSignal.LOOP.ordinal) {
                val fit = 1f/(1f+8f*dx*dx+2f*dy*dy)
                fit*sample.penalty*sample.penalty
            } else dx*dx+dy*dy
        }
        return if (calibrated) distance/samples.size else null
    }

    fun begin(rows: List<MotionReading?>): MotionTrial? {
        val top = rows.firstOrNull() ?: return null
        val predictions = IntArray(4) { -1 }
        for (channel in 0..3) {
            val initial = cost(channel,top) ?: continue
            var best = initial
            var second = Float.POSITIVE_INFINITY
            var winner = 0
            var compared = false
            for (j in 1 until rows.size) {
                val candidate = rows[j] ?: continue
                if (candidate.path == top.path) continue
                val value = cost(channel,candidate) ?: continue
                compared = true
                if (value < best) {
                    second = best
                    best = value
                    winner = j
                } else second = minOf(second,value)
            }
            if (!compared) continue
            val margin = when (channel) {
                0 -> 0.025f
                1 -> 0.045f
                2 -> 0.12f
                else -> 0.08f
            }
            predictions[channel] = if (winner != 0 && second-best >= margin) winner else 0
        }
        return MotionTrial(rows,predictions)
    }

    fun settle(trial: MotionTrial, selected: Int, label: GestureLabel) {
        val row = trial.choices.getOrNull(selected) ?: return
        gestures++
        for (channel in 0..3) {
            val samples = row.channels[channel]
            if (samples.isEmpty()) continue
            val i = channel*6
            counts[i]++
            val prediction = trial.predictions[channel]
            if (prediction >= 0) counts[i+1]++
            if (prediction > 0) {
                // A missing explicit label is neither a success nor an error.
                val bucket = when {
                    label == GestureLabel.KEPT -> 5
                    selected == prediction -> 2
                    selected == 0 -> 3
                    else -> 4
                }
                counts[i+bucket]++
            }
            // Bound the influence of a single long word. Kept words have
            // the same low weight as in the original endpoint profile.
            val weight = label.weight/samples.size
            for (sample in samples) {
                if (!sample.train) continue
                val bin = channel*4+sample.bin
                mass[bin] = minOf(32f,mass[bin]+weight)
                val rate = weight/mass[bin]
                meanX[bin] += (sample.u.coerceIn(-2f,2f)-meanX[bin])*rate
                meanY[bin] += (sample.v.coerceIn(-2f,2f)-meanY[bin])*rate
            }
        }
    }

    // Versioned fixed-width aggregate only. No raw trajectory, candidate
    // spelling, per-word identifier, or time series is persisted.
    fun encode(): String = "1,$gestures,"+counts.joinToString(",")+","+
        (mass+meanX+meanY).joinToString(",")

    companion object {
        fun read(raw: String?): MotionProfile {
            if (raw.isNullOrEmpty() || raw.length > 2048) return MotionProfile()
            return runCatching {
                val p = raw.split(',')
                require(p.size == 74 && p[0] == "1")
                val m = MotionProfile()
                m.gestures = p[1].toInt().also { require(it in 0..500_000_000) }
                for (i in m.counts.indices) m.counts[i] = p[2+i].toInt().also { require(it in 0..m.gestures) }
                for (s in m.stats()) require(s.different <= s.compared && s.compared <= s.measured)
                for (i in 0..15) {
                    m.mass[i] = p[26+i].toFloat().also { require(it in 0f..32f) }
                    m.meanX[i] = p[42+i].toFloat().also { require(it in -2f..2f) }
                    m.meanY[i] = p[58+i].toFloat().also { require(it in -2f..2f) }
                }
                m
            }.getOrElse { MotionProfile() }
        }
    }
}
