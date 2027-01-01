package tribixbite.cleverkeys

import android.content.Context
import tribixbite.cleverkeys.swipe.geometric.SwipeKey
import kotlin.math.abs

/** Two transient positions in key units, never serialized. No path or timing samples. */
class GestureEndpoints internal constructor(
    private val keys: List<SwipeKey>, private val x: Float, private val y: Float,
    private val endX: Float, private val endY: Float, internal val epoch: Long,
    internal val interior: Map<String, MotionReading> = emptyMap()
) {
    private fun key(c: Char): SwipeKey? {
        val i = "ąćęłńóśźż".indexOf(c)
        val letter = if (i < 0) c else "acelnoszz"[i]
        return keys.firstOrNull { it.isLetterNode && it.label.singleOrNull() == letter }
    }

    internal fun measure(word: String): GestureMeasurement? {
        if (word.length !in 2..40 || !word.all(Char::isLetter)) return null
        val first = key(word.first()) ?: return null
        val last = key(word.last()) ?: return null
        fun neighbour(start: SwipeKey, indices: IntProgression): SwipeKey? {
            for (i in indices) {
                val k = key(word[i]) ?: return null
                if (k.id != start.id) return k
            }
            return null
        }
        val next = neighbour(first,1..word.lastIndex) ?: return null
        val prev = neighbour(last,word.lastIndex-1 downTo 0) ?: return null
        fun endpoint(a: SwipeKey, b: SwipeKey, u: Float, v: Float, offset: Int): KeyError? {
            val dx = (u-a.cx)/a.w
            val dy = (v-a.cy)/a.h
            if (dx*dx + dy*dy !in 0f..3.24f) return null
            val ax = (b.cx-a.cx)/a.w
            val ay = (b.cy-a.cy)/a.h
            val direction = if (abs(ax) >= abs(ay)) (if (ax > 0) 0 else 1) else (if (ay > 0) 2 else 3)
            return KeyError(offset + (if (word.length <= 3) 0 else 4) + direction,dx,dy)
        }
        return GestureMeasurement(endpoint(first,next,x,y,0) ?: return null,
            endpoint(last,prev,endX,endY,8) ?: return null)
    }
}

internal data class KeyError(val bin: Int, val x: Float, val y: Float)
internal data class GestureMeasurement(val start: KeyError, val end: KeyError)
internal enum class GestureLabel(val weight: Float) { TAP(1f), RETYPE(0.6f), KEPT(0.12f) }

/** The model compares the baseline against a shadow winner BEFORE seeing the label.
 * No value from this class is read by the commit or suggestion ranking paths. */
internal class GestureProfile {
    data class Stats(val total: Int, val picked: Int, val typed: Int, val kept: Int,
                     val different: Int, val fixes: Int, val risks: Int, val unconfirmed: Int,
                     val motions: Int, val channels: List<MotionScore>)

    var motion = MotionProfile()
        internal set

    fun stats() = Stats(total,counters[0],counters[1],counters[2],counters[5],fixes,risks,counters[6],
        motion.gestures,motion.stats())
    private val mass = FloatArray(16)
    private val x = FloatArray(16)
    private val y = FloatArray(16)
    private val counters = IntArray(7)
    val total get() = counters[0]+counters[1]+counters[2]
    val fixes get() = counters[3]
    val risks get() = counters[4]

    private fun distance(e: KeyError): Float {
        val i = e.bin
        val trust = (mass[i]/5f).coerceIn(0f,1f)
        val dx = e.x - x[i]*trust
        val dy = e.y - y[i]*trust
        return dx*dx + dy*dy
    }

    fun predict(options: List<GestureMeasurement>): Int {
        if (options.size < 2) return 0
        val top = options.first()
        fun calibrated(a: KeyError, b: KeyError): Boolean =
            a != b && (mass[a.bin] >= 3f || mass[b.bin] >= 3f)
        fun cost(m: GestureMeasurement) = distance(m.start) + distance(m.end)
        var best = cost(top) - 0.30f
        var winner = 0
        for (i in 1 until options.size) {
            val candidate = options[i]
            if (!calibrated(top.start,candidate.start) && !calibrated(top.end,candidate.end)) continue
            val score = cost(candidate)
            if (score < best) { best = score; winner = i }
        }
        return winner
    }

    fun learn(actual: GestureMeasurement, expected: Int, chosen: Int, label: GestureLabel) {
        counters[label.ordinal]++
        if (expected != 0) {
            counters[5]++
            if (chosen == expected) counters[3]++
            if (chosen == 0) counters[4]++
            if (chosen == 0 && label == GestureLabel.KEPT) counters[6]++
        }
        fun update(e: KeyError) {
            val i = e.bin
            mass[i] = (mass[i] + label.weight).coerceAtMost(32f)
            val rate = label.weight/mass[i]
            x[i] += (e.x.coerceIn(-1.35f,1.35f)-x[i])*rate
            y[i] += (e.y.coerceIn(-1.35f,1.35f)-y[i])*rate
        }
        update(actual.start)
        update(actual.end)
    }

    fun summary(): String = "Gesty $total · wybór z paska ${counters[0]} · ponowne wpisanie ${counters[1]} · bez poprawki ${counters[2]}\n" +
        "Inny wynik ${counters[5]} · zgodny z poprawką $fixes · możliwe pogorszenie $risks " +
        "(w tym ${counters[6]} bez jawnego potwierdzenia)"

    fun encode(): String = counters.joinToString(",") + "," + (mass + x + y).joinToString(",")
    companion object {
        fun read(raw: String?): GestureProfile {
            if (raw.isNullOrEmpty()) return GestureProfile()
            return runCatching {
                val parts = raw.split(',')
                require(parts.size == 55)
                val model = GestureProfile()
                for (i in 0..6) model.counters[i] = parts[i].toInt().also { require(it >= 0) }
                for (i in 0..15) {
                    model.mass[i] = parts[7+i].toFloat().also { require(it in 0f..32f) }
                    model.x[i] = parts[23+i].toFloat().also { require(it in -1.35f..1.35f) }
                    model.y[i] = parts[39+i].toFloat().also { require(it in -1.35f..1.35f) }
                }
                model
            }.getOrElse { GestureProfile() }
        }
    }
}

/** All candidate text lives in one transient selection window only. */
internal class GestureTrial private constructor(
    val epoch: Long, val words: List<String>, private val options: List<GestureMeasurement>,
    private val prediction: Int, private val motion: MotionTrial?
) {
    var selected = 0
    fun choose(word: String): Boolean {
        val index = words.indexOf(word.lowercase())
        if (index < 0) return false
        selected = index
        return true
    }
    fun settle(model: GestureProfile, label: GestureLabel) {
        // Preserve the old sample population. Previously, a correction to
        // an unrelated interior was discarded by the endpoint-only trial.
        if (selected < options.size) model.learn(options[selected],prediction,selected,label)
        if (motion != null) model.motion.settle(motion,selected,label)
    }

    companion object {
        fun create(points: GestureEndpoints, anchor: String, candidates: List<String>, model: GestureProfile): GestureTrial? {
            val a = anchor.lowercase()
            val words = mutableListOf(a)
            val options = mutableListOf(points.measure(a) ?: return null)
            for (candidate in candidates.take(10)) {
                val w = candidate.lowercase()
                if (w.length < 2 || w in words) continue
                // Only compare words with the same interior or a missed first / last key.
                if (w.drop(1) != a.drop(1) && w.dropLast(1) != a.dropLast(1) &&
                    w.drop(1) != a && a.drop(1) != w && w.dropLast(1) != a && a.dropLast(1) != w) continue
                val m = points.measure(w) ?: continue
                words.add(w)
                options.add(m)
            }
            val prediction = model.predict(options)
            val anchorRow = points.interior[a]
            val motion = if (anchorRow == null) null else {
                val path = anchorRow.path
                fun compatible(candidate: String): MotionReading? {
                    val row = points.interior[candidate] ?: return null
                    val p = row.path
                    return row.takeIf { p.first() == path.first() && p.last() == path.last() &&
                        abs(p.length-path.length) <= 2 }
                }
                for (candidate in candidates.take(10)) {
                    val w = candidate.lowercase()
                    if (w !in words && compatible(w) != null) words.add(w)
                }
                model.motion.begin(words.map(::compatible))
            }
            return GestureTrial(points.epoch,words,options,prediction,motion)
        }
    }
}

/** Bounded numeric profile, no dictionary, tokens or per-gesture records on disk. */
internal object GestureProfiles {
    @Volatile var epoch = 0L
        private set
    private var current: GestureProfile? = null
    private var pending = 0
    // The IME is direct-boot aware. Keep the profile in credential-encrypted storage.
    fun available(context: Context): Boolean = runCatching {
        val app = context.applicationContext ?: context
        android.os.Build.VERSION.SDK_INT < 24 || (!app.isDeviceProtectedStorage &&
            app.getSystemService(android.os.UserManager::class.java)?.isUserUnlocked == true)
    }.getOrDefault(false)
    private fun prefs(context: Context): android.content.SharedPreferences {
        val app = context.applicationContext ?: context
        return app.getSharedPreferences("pl_gesture_profile", Context.MODE_PRIVATE)
    }
    private fun model(context: Context): GestureProfile {
        current?.let { return it }
        val store = prefs(context)
        return GestureProfile.read(store.getString("offsets",null)).also {
            it.motion = MotionProfile.read(runCatching { store.getString("interior_v1",null) }.getOrNull())
            current = it
        }
    }

    @Synchronized fun canStart(context: Context) = current != null || available(context)
    @Synchronized fun begin(context: Context, endpoints: GestureEndpoints, word: String, words: List<String>) =
        if (endpoints.epoch == epoch && (current != null || available(context)))
            GestureTrial.create(endpoints,word,words,model(context)) else null

    @Synchronized fun learn(context: Context, trial: GestureTrial, label: GestureLabel) {
        if (trial.epoch != epoch) return
        val model = model(context)
        trial.settle(model,label)
        if (++pending >= 16) flush(context)
    }
    @Synchronized fun flush(context: Context) {
        if (pending == 0) return
        val profile = current ?: return
        prefs(context).edit().putString("offsets",profile.encode())
            .putString("interior_v1",profile.motion.encode()).apply()
        pending = 0
    }
    // Read the same in-memory profile as the IME, including unflushed observations.
    @Synchronized fun stats(context: Context): GestureProfile.Stats? =
        if (available(context)) model(context).stats() else null
    @Synchronized fun summary(context: Context) =
        if (available(context)) model(context).summary() else "Profil będzie dostępny po odblokowaniu urządzenia."
    @Synchronized fun invalidate() { epoch++ }
    @Synchronized fun reset(context: Context) {
        epoch++
        if (!available(context)) return
        current = GestureProfile()
        pending = 0
        prefs(context).edit().clear().apply()
    }
}
