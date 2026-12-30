package tribixbite.cleverkeys

import java.io.DataInputStream
import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream

internal data class ReviewGesture(val word: String, val choices: List<String>,
    val scores: Map<String, SwipeEvidence>)
internal data class ReviewPass(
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
        private val questions = setOf("czy","kto","co","gdzie","kiedy","jak","dlaczego","czemu",
            "ile","który","która","które","skąd","dokąd","komu","kogo","czego","czym","jaki","jaka","jakie",
            "czyj","czyja","czyje","którą","którym","jakiemu","jaką","którędy")
        // A declarative word order is common in spoken questions. Preserve
        // short requests and typical second-person and inclusive forms.
        private val conversational = setOf("ty","wy","wam","ci","cię","ciebie","pani","pan",
            "może","można","tak","prawda")
        private val ambiguousStarts = setOf("a","to","może","ale","chyba","więc","że","jednak")
        private val ambiguousSuffixes = listOf("sz","ś","my","cie","by","byś","byśmy")
        private val letterCues = setOf("małe","duże","wielkie","małą","dużą","wielką","literę","litera")
        fun letterName(words: List<String>, at: Int) = at > 0 && words[at].length == 1 &&
            words[at-1] in letterCues
    }

    /** Only review a real sign. Completion scores cannot express the writer's intent. */
    fun checkMark(words: List<String>, at: Int, mark: Char, comma: Boolean): ReviewEdit? {
        if (words.size !in 2..80 || mark !in ".?") return null
        val first = words.first()
        val target = when (mark) {
            '.' -> {
                // With a comma a leading "kiedy" can introduce a subordinate clause.
                val question = boundary(words,true)
                if (comma && first != "czy") return null
                if (first in questions) {
                    if (question < 6) return null
                } else if (question < 24) return null
                "?"
            }
            else -> {
                val indirectAt = when {
                    first == "nie" && words[1] == "wiem" -> 2
                    first == "zastanawiam" && words[1] == "się" -> 2
                    first == "wiem" -> 1
                    else -> -1
                }
                val indirect = indirectAt >= 0 && words.size >= indirectAt+2 &&
                    words[indirectAt] in questions
                val question = boundary(words,true)
                if (indirect) {
                    if (question >= 0) return null
                } else if (question > -72 || words.size < 4 || first in ambiguousStarts ||
                    words.any { w -> w in questions || w in conversational ||
                        ambiguousSuffixes.any { suffix -> w.endsWith(suffix) } }) return null
                "."
            }
        }
        return ReviewEdit(at,mark.toString(),target,ReviewKind.TERMINAL,previewOnly=true)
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
        return rankedAlternative(words,i,gesture.word,gesture.choices,gesture.scores)
    }

    // Geometric slates have a rank but no comparable hybrid votes. They may
    // produce a preview only, with both left and right context available.
    fun preview(words: List<String>, i: Int, choices: List<String>): String? {
        if (i <= 0 || i >= words.lastIndex || words[i] != choices.firstOrNull() || choices.size < 2) return null
        return rankedAlternative(words,i,words[i],choices,null)
    }

    private fun rankedAlternative(words: List<String>, i: Int, word: String, choices: List<String>,
                                  votes: Map<String,SwipeEvidence>?): String? {
        val actual = score(words,i,word)
        val ranked = choices.asSequence().filter {
            it != word && it.length in 3..32 && it.all { c -> c.isLowerCase() }
        }.distinct().take(4).map { it to score(words,i,it) }.sortedByDescending { it.second }.toList()
        val winner = ranked.firstOrNull() ?: return null
        if (winner.second-actual < 96 || winner.second-(ranked.getOrNull(1)?.second ?: actual) < 24) return null
        if (votes != null) {
            val original = votes[word] ?: return null
            val candidate = votes[winner.first] ?: return null
            // At most one hybrid vote behind (1000/12, rounded). Compare like scales.
            if (candidate.hybrid <= 0 || original.hybrid - candidate.hybrid > 84 ||
                candidate.geometric <= 0 || original.geometric > 2*candidate.geometric) return null
        }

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
