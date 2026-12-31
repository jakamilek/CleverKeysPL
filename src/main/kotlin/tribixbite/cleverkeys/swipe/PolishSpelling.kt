package tribixbite.cleverkeys.swipe

import tribixbite.cleverkeys.PolishSuggestionOrder
import tribixbite.cleverkeys.PredictionResult
import tribixbite.cleverkeys.swipe.geometric.*
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.*

/** Only immutable dictionary and key data enter the builder. Never schedule a trace. */
internal class PolishSpellingCache : AutoCloseable {
    private val worker = Executors.newSingleThreadExecutor { job ->
        Thread(job, "PolishSpelling").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }
    private var job: Future<*>? = null
    private var source: GeometricDictionary? = null
    private var layout: List<SwipeKey>? = null
    private var generation = 0L
    private var ready: PolishSpelling? = null

    @Synchronized
    fun current(base: GeometricDictionary, keys: List<SwipeKey>): PolishSpelling? {
        if (worker.isShutdown || base.language != "pl") return null
        if (source === base && layout == keys) return ready
        job?.cancel(true)
        val token = ++generation
        source = base
        layout = keys
        ready = null
        job = worker.submit {
            val result = PolishSpelling.build(base, keys)
            synchronized(this) { if (token == generation) ready = result }
        }
        return null
    }

    @Synchronized
    override fun close() {
        generation++
        job?.cancel(true)
        worker.shutdownNow()
        ready = null
        source = null
        layout = null
    }
}

/** Geometry of dictionary words. Only existing Hybrid results can be promoted. */
internal class PolishSpelling private constructor(
    private val x: FloatArray, private val y: FloatArray,
    private val w: Float, private val h: Float, private val base: GeometricDictionary
) {
    companion object {
        private const val N = 32
        private const val GAP = 0.05f
        private const val SCALE = 16f

        private fun fold(word: String): String? {
            if (word.length !in 2..48) return null
            val out = StringBuilder(word.length)
            for (c in word) {
                val lower = c.lowercaseChar()
                val j = "ąćęłńóśźż".indexOf(lower)
                val key = if (j >= 0) "acelnoszz"[j] else lower
                if (key !in 'a'..'z') return null
                out.append(key)
            }
            return out.toString()
        }

        private fun collapse(keys: String): String = buildString(keys.length) {
            for (c in keys) if (lastOrNull() != c) append(c)
        }

        fun protectedPaths(words: List<Pair<String, Int>>): Set<String> =
            words.mapNotNullTo(HashSet()) { fold(it.first)?.let(::collapse) }

        fun build(base: GeometricDictionary, keys: List<SwipeKey>): PolishSpelling? {
            if (base.language != "pl" || base.size > 400_000) return null
            val letters = keys.filter { it.isLetterNode }.sortedBy { it.label.lowercase() }
            if (letters.size != 26 || letters.indices.any {
                    letters[it].label.singleOrNull()?.lowercaseChar() != 'a' + it }) return null
            val w = letters[0].w
            val h = letters[0].h
            if (w <= 0f || h <= 0f) return null
            val xs = FloatArray(26) { letters[it].cx / w }
            val ys = FloatArray(26) { letters[it].cy / h }
            if (xs.any { it !in 0f..15.9f } || ys.any { it !in 0f..15.9f }) return null
            val index = PolishSpelling(xs,ys,w,h,base)
            // Empty values veto ambiguous matches. Delete ordinary spellings in a
            // second pass so we never store a duplicate full dictionary.
            val variants = HashMap<String, String>()
            for (i in 0 until base.size) {
                if (i % 512 == 0 && Thread.currentThread().isInterrupted) return null
                val word = base.word(i)
                if (word.length !in 3..48 || !word.all { it.isLowerCase() }) continue
                var keysOfWord: String? = null
                for (j in word.indices) {
                    var take = 1
                    val replacement = when (word[j]) {
                        'ó' -> "u"
                        'ż' -> "rz"
                        'r' -> if (word.getOrNull(j+1) == 'z') { take = 2; "z" } else continue
                        'c' -> if (word.getOrNull(j+1) == 'h') { take = 2; "h" } else continue
                        'h' -> if (word.getOrNull(j-1) != 'c') "ch" else continue
                        else -> continue
                    }
                    val raw = keysOfWord ?: fold(word) ?: break
                    keysOfWord = raw
                    val path = collapse(raw.replaceRange(j,j+take,replacement))
                    if (path.length !in 4..48) continue
                    val old = variants[path]
                    // Base iteration is in descending frequency. Keep the more common
                    // form for a pure ending pair. A third distinct form still vetoes it.
                    variants[path] = when {
                        old == null || old == word -> word
                        old.isNotEmpty() && PolishSuggestionOrder.ending(old) == word -> old
                        else -> ""
                    }
                    if (variants.size > 100_000) return null
                }
            }
            for (i in 0 until base.size) {
                if (i % 512 == 0 && Thread.currentThread().isInterrupted) return null
                val word = base.word(i)
                if (word.length >= 4) fold(word)?.let { path ->
                    val compact = collapse(path)
                    variants.remove(compact)
                    if (path.length in 5..12 && compact == path && word.all { c -> c.isLowerCase() }) {
                        index.turns[index.used++] = (path.hashCode().toLong() shl 32) or i.toLong()
                    }
                }
            }
            index.turns.sort(0,index.used)
            for ((path,word) in variants) {
                if (Thread.currentThread().isInterrupted) return null
                val line = index.line(path)
                val packed = ByteArray(2*N) { (line.samples[it]*SCALE).roundToInt().toByte() }
                index.groups[(path.first()-'a')*26+(path.last()-'a')].add(Entry(path,word,line.length,packed))
            }
            for (group in index.groups) group.sortBy { it.length }
            return index
        }
    }

    // Built on the existing background worker. Keep the ordinal, never a
    // second set of strings. Resolve hash collisions against the exact path.
    private val turns = LongArray(base.size)
    private var used = 0

    private fun reading(path: String): String? {
        val key = path.hashCode().toLong() shl 32
        var lo = 0
        var hi = used
        while (lo < hi) {
            val mid = (lo+hi) ushr 1
            if (turns[mid] < key) lo = mid+1 else hi = mid
        }
        // Sorted by frequency inside one bucket.
        for (i in lo until minOf(lo+8,used)) {
            if ((turns[i] shr 32) != (key shr 32)) break
            val word = base.word(turns[i].toInt())
            if (fold(word) == path) return word
        }
        return null
    }

    /** A single interior key may explain a deeper turn. Require the whole
     * path to fit. Only a clear reversal may outrank a spelling variant. */
    private fun turn(raw: Line, ordinary: List<String>, blocked: Set<String>,
                     spellingCost: Float? = null): String? {
        val path = fold(ordinary.firstOrNull() ?: return null) ?: return null
        if (path.length !in 5..12 || path != collapse(path) || path in blocked) return null
        val template = line(path)
        val original = ordinaryCost(raw,template)
        if (spellingCost != null && (original < 0.85f || spellingCost < GAP)) return null
        var reversal = false
        var best = minOf(0.38f, original-0.11f)
        if (best <= 0f) return null
        var choice: String? = null
        var second = Float.POSITIVE_INFINITY
        for (i in 1 until path.lastIndex) {
            val a = path[i]-'a'
            for (b in x.indices) {
                val dx = x[b]-x[a]
                val dy = y[b]-y[a]
                val letter = 'a'+b
                val distant = dx*dx + dy*dy > 2.30f
                if (a == b) continue
                // A missing out-and-back turn can change a distant key.
                // Probe at most two such letters per position, and only
                // for a poor initial fit. This is a strip hint only.
                if (distant && (original < 0.85f ||
                        letter != path.getOrNull(i+2) && letter != path.getOrNull(i-2))) continue
                if (!distant && dx*dx + dy*dy < 0.55f) continue
                if (letter == path[i-1] || letter == path[i+1]) continue
                val alt = path.replaceRange(i,i+1,letter.toString())
                if (alt in blocked) continue
                val word = reading(alt) ?: continue
                val score = ordinaryCost(raw,line(alt))
                if (distant && score > 0.22f) continue
                if (score < best) {
                    if (choice != null) second = minOf(second,best)
                    choice = word
                    reversal = distant
                    best = score
                } else second = minOf(second,score)
            }
        }
        // A missing turn can also omit an entire key. Probe the letters
        // nearest up to four horizontal extrema of the actual stroke.
        if (original >= 0.85f && raw.length > template.length + 1.8f) {
            var tested = 0
            var seen = 0
            val v = raw.samples
            for (p in 2 until v.size-2 step 2) {
                val dx = v[p]-v[p-2]
                if (dx == 0f || dx*(v[p+2]-v[p]) > 0f) continue
                val key = nearest(v[p],v[p+1])[0]
                if (key < 0 || (seen and (1 shl key)) != 0) continue
                seen = seen or (1 shl key)
                val letter = 'a'+key
                for (i in 1 until path.length) {
                    if (letter == path[i-1] || letter == path[i]) continue
                    val alt = path.substring(0,i) + letter + path.substring(i)
                    if (alt in blocked || !detour(path,alt)) continue
                    val word = reading(alt) ?: continue
                    val score = ordinaryCost(raw,line(alt))
                    if (score > 0.28f) continue
                    if (score < best) {
                        if (choice != null) second = minOf(second,best)
                        choice = word
                        reversal = true
                        best = score
                    } else second = minOf(second,score)
                }
                if (++tested == 4) break
            }
        }
        val result = choice ?: return null
        if (spellingCost != null && (!reversal || spellingCost-best < GAP)) return null
        if (second-best < GAP || ordinary.take(3).any { fold(it) == fold(result) }) return null
        return result
    }

    // A long segment may pass over two real letters with almost no turn.
    // Probe only paths on that segment, using the existing dictionary index.
    // Ambiguous paths supplement the strip, never the committed candidate.
    private fun crossed(raw: Line, ordinary: List<String>, blocked: Set<String>): String? {
        val endX = raw.samples[raw.samples.size-2]
        val endY = raw.samples.last()
        val end = nearest(endX,endY)[0]
        if (end < 0 || abs(endX-x[end]) > 0.65f || abs(endY-y[end]) > 0.65f) return null
        val lastKey = 'a'+end
        var best = 0.32f
        var result: String? = null
        var probes = 0
        // Several leading readings can share the same long stroke. Resolve
        // the ending from the lift, even when the leader ends on another row.
        val seen = HashSet<String>()
        paths@ for (candidate in ordinary.take(3)) {
            val seed = fold(candidate) ?: continue
            if (seed.length !in 4..10 || seed in blocked) continue
            val path = if (seed.last() == lastKey) seed else seed.dropLast(1)+lastKey
            if (path in blocked || path != collapse(path) || !seen.add(path)) continue
            // Two keys along one segment cannot account for an extra loop.
            // Avoid exhausting the shared probe budget on a different shape.
            if (ordinaryCost(raw,line(path)) > 1.1f) continue
            for (i in 1 until path.length) {
                val a = path[i-1]-'a'
                val b = path[i]-'a'
                val dx = x[b]-x[a]
                val dy = y[b]-y[a]
                val length = sqrt(dx*dx+dy*dy)
                if (length < 4.5f) continue
                val along = FloatArray(26) { -1f }
                for (j in x.indices) {
                    val u = x[j]-x[a]
                    val v = y[j]-y[a]
                    if (abs(u*dy-v*dx) > 0.60f*length) continue
                    val at = (u*dx+v*dy)/length
                    if (at in 0.65f..(length-0.65f)) along[j] = at
                }
                for (j in along.indices) if (along[j] >= 0f) {
                    for (k in along.indices) {
                        if (along[k]-along[j] < 0.75f) continue
                        if (Thread.currentThread().isInterrupted) return null
                        if (++probes > 96) break@paths
                        val alt = path.substring(0,i) + ('a'+j) + ('a'+k) + path.substring(i)
                        val word = reading(alt) ?: continue
                        // Prefer a path that the decoder independently found further down.
                        val observed = ordinary.take(16).any { it.equals(word,true) }
                        val score = ordinaryCost(raw,line(alt)) - if (observed) 0.12f else 0f
                        if (score < best) {
                            best = score
                            result = word.takeUnless { alt in blocked }
                        }
                    }
                }
            }
        }
        return result?.takeUnless { found -> ordinary.take(3).any { it.equals(found,true) } }
    }

    private class Entry(val path: String, val word: String, val length: Float, val points: ByteArray)
    private val groups = Array(26*26) { ArrayList<Entry>() }
    private class Line(val length: Float, val samples: FloatArray)
    private val sampler = GesturePreprocessor(GeometricEngineConfig())

    private fun line(path: String): Line {
        val coords = FloatArray(2*path.length)
        for (i in path.indices) {
            val k = path[i]-'a'
            coords[2*i] = x[k]
            coords[2*i+1] = y[k]
        }
        return sample(coords)
    }

    private fun sample(points: FloatArray): Line {
        var length = 0f
        for (i in 2 until points.size step 2) {
            val dx = points[i]-points[i-2]
            val dy = points[i+1]-points[i-1]
            length += sqrt(dx*dx+dy*dy)
        }
        return Line(length,sampler.resampleArcLength(points,N))
    }

    private fun nearest(u: Float, v: Float): IntArray {
        var first = -1
        var second = -1
        var one = Float.POSITIVE_INFINITY
        var two = one
        for (i in x.indices) {
            val dx = x[i]-u
            val dy = y[i]-v
            val d = dx*dx+dy*dy
            if (d < one) {
                two = one
                second = first
                one = d
                first = i
            } else if (d < two) {
                two = d
                second = i
            }
        }
        return intArrayOf(first,second)
    }

    private fun lengthCost(a: Float, b: Float): Float {
        val z = ln(a/b)
        return 4f*z*z
    }

    private fun ordinaryCost(raw: Line, other: Line): Float {
        var sum = 0f
        for (i in 0 until 2*N step 2) {
            val dx = raw.samples[i]-other.samples[i]
            val dy = raw.samples[i+1]-other.samples[i+1]
            sum += sqrt(dx*dx+dy*dy)
        }
        return lengthCost(raw.length,other.length)+2f*sum*sum/(N*N)
    }

    // Only re-rank existing Hybrid candidates. The dictionary search below
    // remains display-only. Compare a single interior detour in either
    // direction, allowing a missed key or a substituted key on a reversal.
    private fun detour(a: String, b: String): Boolean {
        if (abs(a.length-b.length) > 1 || a.first()!=b.first() || a.last()!=b.last()) return false
        var i = 0
        while (i < minOf(a.length,b.length) && a[i] == b[i]) i++
        if (i == 0 || i >= minOf(a.length,b.length)) return false
        val ai = if (a.length >= b.length) i+1 else i
        val bi = if (b.length >= a.length) i+1 else i
        if (ai == a.length || !a.regionMatches(ai,b,bi,a.length-ai)) return false
        val left = x[a[i-1]-'a']
        val right = x[a[ai]-'a']
        fun excursion(key: Char): Float {
            val pos = x[key-'a']
            return pos - pos.coerceIn(minOf(left,right),maxOf(left,right))
        }
        val da = if (ai == i) 0f else excursion(a[i])
        val db = if (bi == i) 0f else excursion(b[i])
        return abs(da-db) >= 1.45f
    }

    // Count horizontal changes of direction before resampling. The short
    // middle leg of a rounded loop can disappear in a 32-point template.
    private inline fun horizontalTurns(size: Int, at: (Int) -> Float): Int {
        var low = at(0)
        var high = low
        var direction = 0
        var count = 0
        for (i in 1 until size) {
            val pos = at(i)
            when {
                direction >= 0 && high-pos >= 0.62f -> {
                    if (direction != 0) count++
                    direction = -1
                    low = pos
                }
                direction <= 0 && pos-low >= 0.62f -> {
                    if (direction != 0) count++
                    direction = 1
                    high = pos
                }
                else -> {
                    low = minOf(low,pos)
                    high = maxOf(high,pos)
                }
            }
        }
        return count
    }

    private fun prefer(raw: Line, coords: FloatArray, slate: PredictionResult,
                       blocked: Set<String>): PredictionResult {
        val words = slate.words
        if (words.size !in 2..128 || slate.scores.size != words.size || slate.languages != null) return slate
        val leader = fold(words.first()) ?: return slate
        if (leader.length !in 5..12 || leader in blocked || leader != collapse(leader)) return slate
        fun close(at: Int, key: Char) = abs(raw.samples[at]-x[key-'a']) <= 0.72f &&
            abs(raw.samples[at+1]-y[key-'a']) <= 0.72f
        if (!close(0,leader.first()) || !close(2*N-2,leader.last())) return slate
        val initial = ordinaryCost(raw,line(leader))
        if (initial < 0.78f) return slate
        var best = initial
        var next = Float.POSITIVE_INFINITY
        var winner = 0
        var candidate = leader
        for (i in 1 until minOf(12,words.size)) {
            val path = fold(words[i])?.let(::collapse) ?: continue
            if (path.length !in 2..16) continue
            val score = ordinaryCost(raw,line(path))
            if (score < best) {
                next = best
                best = score
                winner = i
                candidate = path
            } else if (score < next) next = score
        }
        if (winner == 0 || best > 0.28f || next-best < 0.12f ||
            candidate in blocked || candidate != fold(words[winner]) ||
            !detour(leader,candidate) || reading(candidate) != words[winner]) return slate

        val observed = horizontalTurns(coords.size/2) { coords[2*it] }
        val expected = horizontalTurns(candidate.length) { x[candidate[it]-'a'] }
        if (observed != expected) return slate

        // Add only enough support to put the winner just ahead of the
        // previous leader. Preserve the relative votes of all other words.
        val support = slate.scores.first()+20
        val total = slate.scores.sum()-slate.scores[winner]+support
        if (total <= 0) return slate
        val order = listOf(winner) + words.indices.filter { it != winner }
        return slate.copy(words=order.map { words[it] },
            scores=order.map { (if (it == winner) support else slate.scores[it])*1000/total })
    }

    fun suggest(points: List<TracePoint>, width: Float, height: Float, ordinary: List<String>,
                blocked: Set<String>): String? =
        resolve(points,width,height,PredictionResult(ordinary,emptyList()),blocked,false).shortPolishHint

    fun resolve(points: List<TracePoint>, width: Float, height: Float, slate: PredictionResult,
                blocked: Set<String>, hybrid: Boolean): PredictionResult {
        if (points.size !in 3..2048 || width <= 0f || height <= 0f) return slate
        val coords = FloatArray(points.size*2)
        for (i in points.indices) {
            coords[2*i] = points[i].x/(w*width)
            coords[2*i+1] = points[i].y/(h*height)
        }
        val raw = sample(coords)
        if (raw.length !in 2.5f..140f) return slate
        val ranked = if (hybrid) prefer(raw,coords,slate,blocked) else slate
        val hint = suggestion(raw,coords,ranked.words,blocked) ?: return ranked
        return ranked.copy(shortPolishHint=hint)
    }

    private fun suggestion(raw: Line, coords: FloatArray, ordinary: List<String>,
                           blocked: Set<String>): String? {
        var best = 0.45f
        for (i in 0 until minOf(ordinary.size,12)) {
            val path = fold(ordinary[i])?.let(::collapse) ?: continue
            if (path.length < 2) continue
            best = minOf(best,ordinaryCost(raw,line(path))-0.20f)
            if (best <= 0f) return if (i < 3) crossed(raw,ordinary,blocked)
                else turn(raw,ordinary,blocked) ?: crossed(raw,ordinary,blocked)
        }
        val starts = nearest(coords[0],coords[1])
        val ends = nearest(coords[coords.size-2],coords.last())
        var next = Float.POSITIVE_INFINITY
        var winner: Entry? = null
        var scored = 0
        for (a in starts) for (b in ends) {
            if (a < 0 || b < 0) return null
            val group = groups[a*26+b]
            // Length alone excludes paths outside this interval even at 0.45 + GAP.
            val low = raw.length*0.70f
            val high = raw.length*1.43f
            var lo = 0
            var hi = group.size
            while (lo < hi) {
                val mid = (lo+hi) ushr 1
                if (group[mid].length < low) lo = mid+1 else hi = mid
            }
            for (j in lo until group.size) {
                val entry = group[j]
                if (entry.length > high) break
                val penalty = lengthCost(raw.length,entry.length)
                if (penalty > best+GAP) continue
                if (++scored > 1200 || Thread.currentThread().isInterrupted) return null
                val bound = N*sqrt((best+GAP-penalty)*0.5f)
                var sum = 0f
                for (i in 0 until 2*N step 2) {
                    val dx = raw.samples[i]-(entry.points[i].toInt() and 255)/SCALE
                    val dy = raw.samples[i+1]-(entry.points[i+1].toInt() and 255)/SCALE
                    sum += sqrt(dx*dx+dy*dy)
                    if (sum > bound) break
                }
                if (sum > bound) continue
                val cost = penalty+2f*sum*sum/(N*N)
                if (cost < best) {
                    if (winner != null && winner.word != entry.word) next = minOf(next,best)
                    best = cost
                    winner = entry
                } else if (winner?.word != entry.word) next = minOf(next,cost)
            }
        }
        // Compare with the best variant even when two spelling variants
        // tie. Their mutual ambiguity need not veto a better literal path.
        turn(raw,ordinary,blocked,if (winner == null) null else best)?.let { return it }
        val result = winner ?: return crossed(raw,ordinary,blocked)
        if (result.word.isEmpty() || result.path in blocked || next-best < GAP) return null
        return result.word
    }
}
