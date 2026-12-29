package tribixbite.cleverkeys

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

internal data class ReviewGesture(val word: String, val choices: List<String>,
    val scores: Map<String, SwipeEvidence>)
internal data class ReviewPass(
    val end: Int = -1,
    val gestures: Map<Int,ReviewGesture> = emptyMap()
)

internal class ReviewV5(input: InputStream, boundariesOnly: Boolean = false) {
    private val weights = ByteArray((if (boundariesOnly) 2 else 3) * 65536)
    init {
        DataInputStream(GZIPInputStream(input)).use {
            it.readFully(weights)
            if (!boundariesOnly) require(it.read() == -1)
        }
    }

    private fun weight(k: Int, key: String): Int {
        val hash = CRC32().apply { update(key.toByteArray()) }.value.toInt()
        return weights[k*65536 + (hash and 65535)].toInt()
    }

    private fun boundary(words: List<String>, question: Boolean): Int {
        fun w(s: String) = weight(if (question) 1 else 0,s)
        var score = w("b")+w("n"+minOf(words.size,10))
        val window = if (question) words.take(3) else words.takeLast(3).asReversed()
        for ((i,v) in window.withIndex()) {
            score += w("${i}w$v")+w("${i}s"+v.takeLast(3))+w("${i}t"+v.takeLast(2))+w("${i}f"+v.last())
        }
        if (question) for (v in words.take(8)) score += w("a$v")
        return score
    }

    fun terminal(words: List<String>): String? {
        if (words.size < 3) return null
        val score = boundary(words,true)
        val minCompletion = if (score >= 32) 8 else 16
        if (boundary(words,false) < minCompletion) return null
        return when {
            score >= 8 -> "?"
            score <= -16 -> "."
            else -> null
        }
    }

    companion object {
        private val unfinished = setOf("i","a","ale","albo","lub","ani","czy","oraz",
            "że","ze","bo","gdy","jeśli","kiedy","który","która","które","aby","żeby",
            "od","do","za","pod","nad","przed","bez","na","nie","po","dla","jak")
        private val letterCues = setOf("małe","duże","wielkie","małą","dużą","wielką","literę","litera")
        fun letterName(words: List<String>, at: Int) = at > 0 && words[at].length == 1 &&
            words[at-1] in letterCues
    }

    /** Separate the cost of showing a hint from the cost of changing the editor.
     * Other callers (including abbreviation decisions) keep the original model. */
    fun reviewEnd(words: List<String>, at: Int): ReviewEdit? {
        if (words.size < 3) return null
        val last = words.last()
        val letter = letterName(words,words.lastIndex)
        if (!letter && (last.length < 2 || last in unfinished)) return null
        val completion = boundary(words,false)
        val question = boundary(words,true)
        val mark = when {
            letter && question <= -16 -> "."
            question >= 8 && completion >= 8 -> "?"
            question <= -16 && completion >= -16 -> "."
            else -> return null
        }
        // Low-margin boundaries, including many unfinished noun phrases, stay tappable.
        val sure = if (mark == "?") question >= 32 && completion >= 16
            else !letter && completion >= 24
        return ReviewEdit(at,"",mark,ReviewKind.TERMINAL,previewOnly = !sure)
    }

    private fun score(words: List<String>, i: Int, word: String): Int {
        fun w(key: String) = weight(2,key)
        var result = w("b")+w("w"+word)+w("a"+word.takeLast(3))+w("n"+minOf(10,word.length))
        val endings = listOf("w"+word,"s"+word.takeLast(2),"t"+word.takeLast(3),"f"+word.last())
        for (j in -2..2) {
            if (j==0 || i+j !in words.indices) continue
            val v = words[i+j]
            for (a in listOf("w"+v,"s"+v.takeLast(2))) {
                for (b in endings) result += w("$j$a|$b")
            }
        }
        return result
    }

    fun alternative(words: List<String>, i: Int, gesture: ReviewGesture): String? {
        if (i <= 0 || i >= words.lastIndex || words[i] != gesture.word || words[i].length < 3) return null
        val actual = score(words,i,gesture.word)
        val ranked = gesture.choices.asSequence().filter {
            it != gesture.word && it.length in 3..32 && it.all { c -> c.isLowerCase() }
        }.distinct().take(4).map { it to score(words,i,it) }.sortedByDescending { it.second }.toList()
        val winner = ranked.firstOrNull() ?: return null
        if (winner.second-actual < 96 || winner.second-(ranked.getOrNull(1)?.second ?: actual) < 24) return null
        val original = gesture.scores[gesture.word] ?: return null
        val candidate = gesture.scores[winner.first] ?: return null
        // At most one hybrid vote behind (1000/12, rounded). Compare like scales.
        if (candidate.hybrid <= 0 || original.hybrid - candidate.hybrid > 84 ||
            candidate.geometric <= 0 || original.geometric > 2*candidate.geometric) return null

        // Compare sentence score sums. Only the five terms whose windows touch i
        // can differ, so the remaining terms cancel exactly.
        val revised = words.toMutableList().apply { set(i,winner.first) }
        var delta = 0
        for (j in maxOf(0,i-2)..minOf(i+2,words.lastIndex)) {
            delta += score(revised,j,revised[j])-score(words,j,words[j])
        }
        return winner.first.takeIf { delta > 0 }
    }
}
