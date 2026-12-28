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

    companion object {
        const val NOUN = 2
        const val INFINITIVE = 4
        const val LOWER = 8
        const val SG_NOUN = 16
        const val PL_NOUN = 32
        const val SG_VERB = 64
        const val PL_VERB = 128
        private const val ABC = "abcdefghijklmnopqrstuvwxyząćęłńóśźż"
        private const val BASE = "abcdefghijklmnopqrstuvwxyzacelnoszz"
        private val keys = Array(26) { i ->
            ABC.indices.filter { BASE[it]-'a' == i }.map { it+1 }.toIntArray()
        }
    }
}
