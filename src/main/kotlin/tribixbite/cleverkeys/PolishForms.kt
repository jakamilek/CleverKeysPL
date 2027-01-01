package tribixbite.cleverkeys

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** SGJP minimal acyclic automaton. Absolute reads only, shared by simultaneous sessions. */
internal class PolishForms(input: ByteBuffer, private val exact: Set<String>) {
    fun recognizes(word: String) = word in exact
    private val data = input.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
    val size: Int
    private val root: Int
    init {
        require(data.limit() in 5..16_777_216 && data[0] == 0x38354c50)
        size = data[1]
        root = data[2]
        require(size in 2_000_000..8_000_000 && root in 1 until data.limit()-3)
        require(root+4+(header(root) and 255) == data.limit())
    }

    private fun header(node: Int) = data[3+node]
    private fun step(node: Int, code: Int): Int {
        var low = 1
        var high = header(node) and 255
        while (low <= high) {
            val mid = (low+high) ushr 1
            val v = header(node+mid)
            val index = v and 63
            when {
                index < code -> low = mid+1
                index > code -> high = mid-1
                else -> return v ushr 6
            }
        }
        return -1
    }

    fun flags(lower: String): Int {
        var node = root
        for (c in lower) {
            val code = ABC.indexOf(c)+1
            if (code == 0) return 0
            node = step(node,code)
            if (node < 0) return 0
        }
        return header(node) ushr 8
    }

    /** Restore diacritics without expanding the dictionary or enumerating unrelated prefixes. */
    fun variants(plain: String, want: Int = 1): List<String> {
        if (plain.length !in 3..48) return emptyList()
        val out = ArrayList<String>(3)
        val buffer = CharArray(plain.length)
        var budget = 160
        fun walk(node: Int, i: Int) {
            if (--budget < 0 || out.size == 6) return
            if (i == plain.length) {
                if ((header(node) ushr 8) and want != 0) out.add(String(buffer))
                return
            }
            val key = plain[i] - 'a'
            if (key !in keys.indices) return
            for (code in keys[key]) {
                val child = step(node,code)
                if (child >= 0) {
                    buffer[i] = ABC[code-1]
                    walk(child,i+1)
                }
            }
        }
        walk(root,0)
        return out
    }

    // Review only a recorded swipe. The masks are unions of readings, so a
    // compatible noun can veto a warning but can never force a substitution.
    fun expandedNouns(text: String, start: Int, slate: List<String>): List<String> {
        val original = slate.firstOrNull() ?: return emptyList()
        if (start !in 1..text.length || original.length !in 4..10 ||
            !text[start-1].isWhitespace() || !original.all(Char::isLowerCase)) return emptyList()
        val mask = flags(original)
        if (mask and NOUN == 0 || mask and (SG_VERB or PL_VERB or ADJ) != 0) return emptyList()
        val words = text.substring(maxOf(0,start-48),start).trimEnd(' ','\t')
        val last = words.takeLastWhile(Char::isLetter)
        if (last.isEmpty() || (words.length > last.length && !words[words.length-last.length-1].isWhitespace()))
            return emptyList()
        val needed = when (last.lowercase()) {
            in genitivePrepositions -> GEN
            in possessives -> {
                val before = words.dropLast(last.length).trimEnd(' ','\t')
                val verb = before.takeLastWhile(Char::isLetter)
                if (verb.lowercase() !in singularCopulas ||
                    (before.length > verb.length && !before[before.length-verb.length-1].isWhitespace())) return emptyList()
                NEUT or NOM or SG_NOUN
            }
            else -> return emptyList()
        }
        if (mask and needed == needed) return emptyList()
        fun path(word: String) = buildString(word.length) { for (c in word) append(BASE[ABC.indexOf(c)]) }
        val seed = path(original)
        return slate.drop(1).take(4).filter { word ->
            if (word.length != seed.length+2 || !word.all(Char::isLowerCase)) return@filter false
            val f = flags(word)
            if (f and NOUN == 0 || f and needed != needed) return@filter false
            val expanded = path(word)
            (1 until seed.length).any { i -> expanded.removeRange(i,i+2) == seed }
        }.distinct()
    }

    companion object {
        private val genitivePrepositions = setOf("do","od","bez","dla","według","wśród","obok","zamiast","oprócz","wobec")
        private val possessives = setOf("moje","twoje","swoje","nasze","wasze")
        private val singularCopulas = setOf("jest","było","będzie")
        const val NOUN = 2
        const val INFINITIVE = 4
        const val LOWER = 8
        const val SG_NOUN = 16
        const val PL_NOUN = 32
        const val SG_VERB = 64
        const val PL_VERB = 128
        // All possible readings, unioned by surface form (spell58.py).
        const val MASC = 1 shl 8
        const val FEM = 1 shl 9
        const val NEUT = 1 shl 10
        const val NOM = 1 shl 11
        const val GEN = 1 shl 12
        const val DAT = 1 shl 13
        const val ACC = 1 shl 14
        const val INST = 1 shl 15
        const val LOC = 1 shl 16
        const val VOC = 1 shl 17
        const val PARTICIPLE = 1 shl 18
        const val ADJ = 1 shl 19
        const val NAME_VOC = 1 shl 20
        const val IMPERATIVE = 1 shl 21
        const val ADVERB = 1 shl 22
        const val PREP = 1 shl 23
        private const val ABC = "abcdefghijklmnopqrstuvwxyząćęłńóśźż"
        private const val BASE = "abcdefghijklmnopqrstuvwxyzacelnoszz"
        private val keys = Array(26) { i ->
            ABC.indices.filter { BASE[it]-'a' == i }.map { it+1 }.toIntArray()
        }
    }
}
