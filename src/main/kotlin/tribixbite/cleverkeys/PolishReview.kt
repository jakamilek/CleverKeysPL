package tribixbite.cleverkeys

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

internal enum class ReviewKind { COMMA, SPELLING, CAPITAL, DELETE, TERMINAL, ALTERNATIVE, ABBREVIATION }

internal data class ReviewEdit(val start: Int, val old: String, val replacement: String, val kind: ReviewKind,
                               val choices: List<String> = emptyList(), val ending: Boolean = false,
                               val previewOnly: Boolean = false, val groupAt: Int = -1)

internal data class ReviewText(val text: String, val start: Int, val end: Int) {
    fun edit(changes: List<ReviewEdit>): ReviewText {
        val sorted = changes.sortedBy { it.start }
        val out = StringBuilder()
        var at = 0
        for (e in sorted) {
            require(e.start >= at && text.startsWith(e.old, e.start))
            out.append(text, at, e.start).append(e.replacement)
            at = e.start + e.old.length
        }
        out.append(text, at, text.length)
        fun map(pos: Int): Int {
            var delta = 0
            for (e in sorted) {
                if (pos <= e.start) break
                if (pos < e.start + e.old.length) return e.start + delta + minOf(pos - e.start, e.replacement.length)
                delta += e.replacement.length - e.old.length
            }
            return pos + delta
        }
        return ReviewText(out.toString(), map(start), map(end))
    }
}

internal data class ReviewScope(val offset: Int, val text: String, val beginsSentence: Boolean) {
    // A dismissed incomplete sentence must not hide a different reading
    // after more words arrive. Ignore whitespace-only changes.
    fun stillApplies(value: String): Boolean {
        val key = text.trimEnd()
        if (key.isEmpty() || !value.startsWith(key,offset)) return false
        if (key.last() in ".!?…”’»") return true
        for (p in offset+key.length until value.length) {
            if (value[p] in "\r\n") return true
            if (!value[p].isWhitespace()) return false
        }
        return true
    }

    companion object {
        const val MAX = 16384
        private val stop = Regex("""(?:[.!?…]+[”’»"')\]]*(?=[\s\u00a0\u202f]|$)|[\r\n]+)""")
        fun parts(value: String, completedOnly: Boolean = false): List<IntRange> {
            val result = ArrayList<IntRange>()
            var at = 0
            for (m in stop.findAll(value)) {
                val end = m.range.last + 1
                if (m.value.endsWith(')') && PolishAbbreviation.inlineAside(
                    value.substring(maxOf(at,end-192),end))) continue
                if (m.value == "." && PolishAbbreviation.internalPeriod(
                    value.substring(maxOf(at, end - 24), end), value.substring(end,minOf(value.length,end+16)))) continue
                result.add(at until end)
                at = end
            }
            if (!completedOnly && at < value.length) result.add(at until value.length)
            return result
        }

        // Use the entire current snapshot, including the unfinished sentence.
        fun paused(doc: ReviewText): ReviewScope? = of(doc,all = true,automatic = true)

        fun completed(doc: ReviewText): ReviewScope? {
            if (doc.start != doc.end || doc.start !in 0..doc.text.length || doc.text.length > MAX) return null
            val end = parts(doc.text, true).lastOrNull()?.last ?: return null
            return ReviewScope(0,doc.text.take(end+1),true).takeUnless { it.text.isBlank() }
        }

        fun of(doc: ReviewText, all: Boolean, automatic: Boolean): ReviewScope? {
            val value = doc.text
            if (value.isBlank() || value.length > MAX) return null
            val a = minOf(doc.start, doc.end)
            val b = maxOf(doc.start, doc.end)
            if (a < 0 || b > value.length) return null
            if (a != b) {
                if (automatic) return null
                return ReviewScope(a, value.substring(a, b), value.take(a).trimEnd().lastOrNull()?.let { it in ".!?…" } != false)
            }
            if (all) return ReviewScope(0, value, true)
            val upto = if (a == 0) value.length else a
            val ranges = parts(value)
            val range = ranges.lastOrNull { r ->
                r.first < upto && value.substring(r.first, minOf(upto, r.last + 1)).isNotBlank() &&
                    (!automatic || (r.last < upto && value[r.last] in ".!?…\n\r”’»\"')]"))
            } ?: return null
            return ReviewScope(range.first, value.substring(range), true)
        }
    }
}

/** Models fitted on UD Polish-LFG only. Scoring never touches an editor. */
internal class PolishReview private constructor(private val data: ByteArray, private val pairs: Set<Int>, private val extra: ReviewV5?,
                                                private val mode: Mode = Mode.FULL) {
    private enum class Mode { FULL, PUNCTUATION, ENDINGS }
    companion object {
        private const val N = 131072
        private val letters = Regex("[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+")
        private val missingDot = Regex("""(?:^|[\s(\[])(?:[Ii]tp|[Ii]td)(?=[)\]])""")
        private val duplicates = Regex("(?<=[\\p{L}]),(,+)(?= |$)")
        private val address = Regex("""(?i)https?://|www\.|@|\S+\.\S+""")
        // The IME only needs the comma weights and the two boundary classifiers.
        fun punctuation(input: InputStream, boundary: InputStream): PolishReview = boundary.use {
            val bytes = ByteArray(N)
            DataInputStream(GZIPInputStream(input)).use { stream -> stream.readFully(bytes) }
            PolishReview(bytes, emptySet(), ReviewV5(it, boundariesOnly = true), Mode.PUNCTUATION)
        }

        fun endings(input: InputStream): PolishReview {
            val model = load(input)
            return PolishReview(model.data, model.pairs, null, Mode.ENDINGS)
        }

        fun load(input: InputStream, extra: ReviewV5? = null): PolishReview = DataInputStream(GZIPInputStream(input)).use { stream ->
            val bytes = ByteArray(2*N)
            stream.readFully(bytes)
            val pairs = HashSet<Int>()
            repeat(10135) { pairs.add(stream.readInt()) }
            require(stream.read() == -1 && pairs.size == 10135)
            PolishReview(bytes, pairs, extra)
        }
    }

    private fun hash(s: String) = CRC32().apply { update(s.toByteArray()) }.value.toInt()

    private fun score(ws: List<String>, i: Int, w: String, ending: Boolean): Int {
        val offset = if (ending) N else 0
        fun weight(key: String) = data[offset + (hash(key) and (N - 1))].toInt()
        var value = weight("bias") + weight("w$w") + weight("s" + w.takeLast(3)) +
            weight("f" + w.last()) + weight("p" + minOf(i, 6)) + weight("n" + minOf(ws.lastIndex - i, 5))
        for (j in -3..3) {
            if (j == 0 || i+j !in ws.indices) continue
            val v = ws[i+j]
            for (key in listOf("${j}w$v", "${j}s"+v.takeLast(2), "${j}t"+v.takeLast(3))) {
                value += weight(key)
                if (j == 1 || j == -1) value += weight("$key|$w") + weight("$key|" + w.last())
            }
        }
        if (i > 0 && i < ws.lastIndex) value += weight("lr"+ws[i-1]+"|"+ws[i+1])
        return value
    }

    /** Prefer the newest unresolved sentence without losing earlier suggestions. */
    fun latest(document: ReviewScope, ignored: Set<ReviewScope>, pass: ReviewPass = ReviewPass()): Pair<ReviewScope,List<ReviewEdit>>? {
        for (r in ReviewScope.parts(document.text).asReversed()) {
            if (Thread.currentThread().isInterrupted) return null
            val part = ReviewScope(document.offset+r.first,document.text.substring(r),r.first > 0 || document.beginsSentence)
            if (part in ignored || part.text.isBlank()) continue
            val edits = suggest(part,pass)
            if (edits.isNotEmpty()) return part to edits
        }
        return null
    }

    fun suggest(scope: ReviewScope, pass: ReviewPass = ReviewPass()): List<ReviewEdit> {
        val changes = ArrayList<ReviewEdit>()
        for (range in ReviewScope.parts(scope.text)) {
            if (Thread.currentThread().isInterrupted) return emptyList()
            val s = scope.text.substring(range)
            if (address.containsMatchIn(s) && address.containsMatchIn(PolishAbbreviation.mask(s))) continue
            val ms = letters.findAll(s).toList()
            val ws = ms.map { it.value.lowercase() }
            val base = scope.offset + range.first
            // A pause, a newline or the end of a selection never supplies a sign.
            if (extra != null && (range.first > 0 || scope.beginsSentence) && ms.isNotEmpty()) {
                val pos = ms.last().range.last + 1
                val mark = s.getOrNull(pos)
                if (mark != null && mark in ".?" && pos == s.lastIndex &&
                    ms.last().value.length > 1 && s.take(ms.first().range.first).isBlank() &&
                    (mark != '.' || PolishAbbreviation.key(s) == null)) {
                    extra.checkMark(ws,base+pos,mark,',' in s)?.let { changes.add(it) }
                }
            }
            if (mode != Mode.ENDINGS) for (m in missingDot.findAll(s)) {
                changes.add(ReviewEdit(base+m.range.last+1,"",".",ReviewKind.ABBREVIATION))
            }
            if (mode != Mode.ENDINGS) for (d in duplicates.findAll(s)) {
                val g = d.groups[1]!!
                changes.add(ReviewEdit(base+g.range.first, g.value, "", ReviewKind.DELETE))
            }
            for ((i,m) in ms.withIndex()) {
                if (Thread.currentThread().isInterrupted) return emptyList()
                val w = ws[i]
                if (w != m.value || w.length > 48) continue
                val at = base+m.range.first
                if (i == 0) {
                    if (mode == Mode.FULL && (range.first > 0 || scope.beginsSentence) && s.take(m.range.first).isBlank())
                        changes.add(ReviewEdit(at, w.take(1), w.take(1).uppercase(), ReviewKind.CAPITAL))
                    continue
                }
                val gap = s.substring(ms[i-1].range.last+1, m.range.first)
                if (gap != " " && gap != ", ") continue
                if (mode != Mode.ENDINGS && gap == " " && w != "ze" &&
                    !ReviewV5.letterName(ws,i)) {
                    val direct = PolishKeys.boundary(ws,i)
                    val joined = ms.getOrNull(i+1)?.range?.first == m.range.last+2 &&
                        s.getOrNull(m.range.last+1) == ' '
                    val incomplete = (w == "co" && ws[i-1] == "wszystko" || w.length <= 6 &&
                        ws.getOrNull(i+1)?.startsWith("któr") == true && direct == true) && !joined
                    if (!incomplete && (direct ?: (score(ws,i,w,false) >= (if (extra == null) 12 else 4))))
                        changes.add(ReviewEdit(at-1, "", ",", ReviewKind.COMMA))
                }
                if (mode == Mode.PUNCTUATION) continue
                val replacement = pass.gestures[at]?.let { extra?.alternative(ws,i,it) }
                if (replacement != null) {
                    changes.add(ReviewEdit(at,w,replacement,ReviewKind.ALTERNATIVE))
                    continue
                }
                if (w.length < 3 || w.last() !in "aąeę") continue
                val plain = w.dropLast(1) + if (w.last() in "aą") "a" else "e"
                if (hash(plain) !in pairs) continue
                val v = score(ws, i, plain, true)
                if (kotlin.math.abs(v) < (if (extra == null) 47 else 36)) continue
                val target = if (v > 0) (if (plain.last() == 'a') "ą" else "ę") else plain.last().toString()
                if (w.takeLast(1) != target)
                    changes.add(ReviewEdit(at+w.lastIndex, w.takeLast(1), target, ReviewKind.SPELLING))
            }
        }
        return changes.sortedBy { it.start }
    }
}
