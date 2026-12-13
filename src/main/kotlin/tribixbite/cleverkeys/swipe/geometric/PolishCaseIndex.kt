package tribixbite.cleverkeys.swipe.geometric

import java.security.MessageDigest

/** Read-only SGJP groups. Every ordinal points into the verified, unmerged v13 base. */
class PolishCaseIndex private constructor(
    private val base: GeometricDictionary, private val data: ByteArray
) {
    companion object {
        private val modifierStems = setOf("dobr", "now", "star", "piękn", "duż", "mał", "drug", "ważn",
            "pierwsz", "ostatni", "kolejn", "następn", "wielk", "jedyn", "inn", "każd", "moj", "twoj",
            "nasz", "wasz", "swoj", "cał", "właściw", "poprzedni", "zeszł", "przyszł", "najbliższ")
        private val endings = listOf("ego", "ymi", "imi", "ych", "ich", "ej", "ym", "im", "ą")
        private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256")
            .digest(bytes).joinToString("") { "%02x".format(it) }

        fun supports(bytes: ByteArray) = digest(bytes) ==
            "9880ecf722ce4b28466999fb3808e912dc0b228a38c579539b9782977d3525e1"

        fun load(base: GeometricDictionary, bytes: ByteArray): PolishCaseIndex? {
            if (base.language != "pl" || base.size != 205550 || digest(bytes) !=
                "873877188b7cfe3303e2cbff4198bd7a7ea8775ca1ddaca763777dd2cb6a9a4b") return null
            return PolishCaseIndex(base, bytes)
        }
    }

    private fun byte(i: Int) = data[i].toInt() and 255

    // High 16 bits identify a noun group. Group zero is a preposition.
    private fun lookup(word: String): Int {
        var lo = 0
        var hi = data.size / 6
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            val i = mid * 6
            val ordinal = byte(i) + (byte(i+1) shl 8) + (byte(i+2) shl 16)
            val cmp = word.compareTo(base.word(ordinal))
            if (cmp == 0) return (byte(i+4) shl 16) + (byte(i+3) shl 8) + byte(i+5)
            if (cmp < 0) hi = mid else lo = mid + 1
        }
        return 0
    }

    /** Zero keeps the slate. No new spelling, no change to the set of top-three words. */
    fun pick(previous: String, words: List<String>, scores: List<Int>): Int {
        return pickMask(lookup(previous.lowercase()), words, scores)
    }

    private fun pickMask(allowed: Int, words: List<String>, scores: List<Int>): Int {
        if (words.size < 2 || scores.size != words.size || scores[0] <= 0) return 0
        if (allowed !in 1..127) return 0
        val top = lookup(words[0])
        if (top < 256 || (top and allowed) != 0) return 0
        for (i in 1 until minOf(3, words.size)) {
            if (scores[i] * 2L < scores[0]) continue
            val candidate = lookup(words[i])
            if ((candidate ushr 8) == (top ushr 8) && (candidate and allowed) != 0) return i
        }
        return 0
    }

    fun pickAtCursor(before: String, words: List<String>, scores: List<Int>): Int {
        val text = before.trimEnd(' ')
        val previous = text.takeLastWhile { it.isLetter() }
        if (previous.isEmpty() || (before.length >= 48 && text == previous)) return 0
        if (text.length > previous.length && !text[text.length - previous.length - 1].isWhitespace()) return 0
        val direct = lookup(previous.lowercase())
        if (direct in 1..127) return pickMask(direct, words, scores)
        // A preposition and an intervening agreeing modifier. Intersect
        // their cases, then still require the same verified noun group.
        val head = text.dropLast(previous.length).trimEnd(' ')
        val prep = head.takeLastWhile { it.isLetter() }
        if (prep.isEmpty() || (head.length > prep.length &&
                !head[head.length - prep.length - 1].isWhitespace())) return 0
        val mask = lookup(prep.lowercase())
        if (mask !in 1..127) return 0
        val adj = previous.lowercase()
        if (endings.none { adj.endsWith(it) && adj.dropLast(it.length) in modifierStems }) return 0
        val cases = when {
            adj.length < 2 -> return 0
            adj.endsWith("ą") -> 8 or 16
            adj.endsWith("ego") -> 2 or 8
            adj.endsWith("ej") -> 2 or 4 or 32
            adj.endsWith("ymi") || adj.endsWith("imi") -> 16
            adj.endsWith("ym") || adj.endsWith("im") -> 4 or 16 or 32
            adj.endsWith("ych") || adj.endsWith("ich") -> 2 or 8 or 32
            else -> return 0
        }
        return pickMask(mask and cases, words, scores)
    }
}
