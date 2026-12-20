package tribixbite.cleverkeys

import java.io.InputStream
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import kotlin.math.exp
import tribixbite.cleverkeys.ai.HerbertContextWindow

/** Local GPL Polish-LFG model. No stored editor state or callbacks. */
internal class TinyPolishModel private constructor(private val data: ByteArray) {
    companion object {
        const val WIDTH = 10
        const val WORD_LIMIT = 0.81
        const val MANUAL_LIMIT = 18
        private const val R = 262144
        private const val C = 131072
        private val pieces = Regex("""[\p{L}]+|\p{Nd}+|[^\s\p{Z}\w]""")
        private val candidate = Regex("[a-ząćęłńóśźż]{1,32}")

        fun from(stream: InputStream): TinyPolishModel = GZIPInputStream(stream).use {
            val bytes = ByteArray(R + C)
            java.io.DataInputStream(it).readFully(bytes)
            require(it.read() == -1)
            TinyPolishModel(bytes)
        }

        fun tokens(raw: String): List<String> {
            if (raw.endsWith("  ") || raw.isEmpty()) return emptyList()
            val text = HerbertContextWindow.liveSentence(raw, 24)
            if (text.trimEnd().lastOrNull()?.isLetterOrDigit() != true) return emptyList()
            return pieces.findAll(text.lowercase()).map { it.value }.toList().takeLast(24)
        }
    }

    private class Scorer(val weights: ByteArray, val offset: Int, val size: Int) {
        val crc = CRC32()
        fun value(key: String): Int {
            crc.reset()
            crc.update(key.toByteArray(Charsets.UTF_8))
            return weights[offset + (crc.value.toInt() and (size - 1))].toInt()
        }
    }

    // Same trained features for either ending, omitting position and length
    // priors. Require a two-logit lead to overturn the original order.
    fun preferEnding(ctx: List<String>, word: String, other: String): Boolean {
        if (ctx.isEmpty() || !candidate.matches(word) || !candidate.matches(other)) return false
        val scorer = Scorer(data, 0, R)
        val a = ctx.last()
        val b = ctx.getOrNull(ctx.size - 2).orEmpty()
        return lexical(scorer, a, b, other) - lexical(scorer, a, b, word) >= 32
    }

    private fun lexical(scorer: Scorer, a: String, b: String, w: String): Int {
        val e = w.takeLast(2)
        val u = a.takeLast(2)
        return with(scorer) {
            value("w$w") + value("e$e") + value("f" + w.takeLast(3)) + value("g" + w.lastOrNull()) +
                value("a$a $w") + value("b$b $w") + value("c$a $e") + value("k$a " + w.lastOrNull()) +
                value("m$u $e") + value("p$b $a $w") + value("z$u " + w.lastOrNull())
        }
    }

    fun rank(ctx: List<String>, words: List<String>): Int {
        if (ctx.isEmpty() || words.size < 3 || !candidate.matches(words.first())) return 0
        val scorer = Scorer(data, 0, R)
        val a = ctx.last()
        val b = ctx.getOrNull(ctx.size - 2).orEmpty()
        val base = SwipeSurfaceVariants.foldPolish(words.first())
        var total = 0.0
        var front = 0.0
        var best = 0.0
        var winner = 0
        for (j in 0 until minOf(WIDTH, words.size)) {
            val w = words[j].lowercase()
            val same = if (SwipeSurfaceVariants.foldPolish(w) == base) 1 else 0
            val score = scorer.value("r$j") + scorer.value("l$j/" + minOf(10, w.length)) +
                scorer.value("d$j/$same") + lexical(scorer, a, b, w)
            val weight = exp(score / 16.0)
            total += weight
            if (j < 3) front += weight
            if (weight > best) {
                best = weight
                winner = j
            }
        }
        val confident = best >= total * WORD_LIMIT || (winner < 3 && best >= front * 0.84)
        return if (confident && candidate.matches(words[winner])) winner else 0
    }

    fun commaScore(ctx: List<String>, word: String): Int {
        if (ctx.isEmpty() || !candidate.matches(word)) return Int.MIN_VALUE
        val scorer = Scorer(data, R, C)
        var sum = with(scorer) {
            value("bias") + value("w$word") + value("e" + word.takeLast(2)) +
                value("len" + minOf(8, ctx.size))
        }
        for (i in ctx.indices) {
            val v = ctx[ctx.lastIndex - i]
            if (i >= 4) {
                sum += scorer.value("f$v")
                continue
            }
            for (key in listOf("${i}w$v", "${i}s" + v.takeLast(2), "${i}t" + v.takeLast(3))) {
                sum += scorer.value(key)
                if (i < 2) sum += scorer.value("$key|$word")
            }
        }
        return sum
    }
}
