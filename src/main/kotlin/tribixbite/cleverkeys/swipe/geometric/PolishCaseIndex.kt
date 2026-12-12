package tribixbite.cleverkeys.swipe.geometric

import java.security.MessageDigest

/** Read-only SGJP groups. Every ordinal points into the verified, unmerged v13 base. */
class PolishCaseIndex private constructor(
    private val base: GeometricDictionary, private val data: ByteArray
) {
    companion object {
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
        if (words.size < 2 || scores.size != words.size || scores[0] <= 0) return 0
        val allowed = lookup(previous.lowercase())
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
        return pick(previous, words, scores)
    }
}
