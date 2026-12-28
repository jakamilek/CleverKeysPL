package tribixbite.cleverkeys

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer
import java.util.Locale
import tribixbite.cleverkeys.swipe.geometric.CkdtDictionaryReader
import tribixbite.cleverkeys.swipe.geometric.GeometricDictionary

internal data class SpellVerdict(val known: Boolean = false, val typo: Boolean = false,
                                 val replacements: List<String> = emptyList())

internal data class SpellSpan(val start: Int, val length: Int)

/** Token positions in UTF-16, as required by SentenceSuggestionsInfo. */
internal object PolishSpellText {
    private val piece = Regex("""\S+""")
    private val letters = Regex("""[\p{L}\p{M}]+""")
    private val technical = Regex("""[\d@#_:/\\=]|[\p{L}]\.[\p{L}]|[\p{L}]['’\-][\p{L}]""")

    // Android highlights and replaces the entire word, not just its last letter.
    fun endingWords(text: String, spans: List<SpellSpan>, model: PolishReview): Map<Int, String> {
        if (spans.isEmpty() || text.length !in 3..1024) return emptyMap()
        val byLast = model.suggest(ReviewScope(0, text, false))
            .filter { it.kind == ReviewKind.SPELLING }.associateBy { it.start }
        if (byLast.isEmpty()) return emptyMap()
        val words = HashMap<Int, String>()
        for (span in spans) {
            val last = span.start + span.length - 1
            val change = byLast[last] ?: continue
            words[span.start] = text.substring(span.start, last) + change.replacement
        }
        return words
    }

    fun spans(text: String): List<SpellSpan> {
        if (text.length > 4096) return emptyList()
        val out = ArrayList<SpellSpan>()
        for (chunk in piece.findAll(text)) {
            if (chunk.value.length > 128 || technical.containsMatchIn(chunk.value)) continue
            for (match in letters.findAll(chunk.value)) {
                if (match.value.length !in 3..48) continue
                out.add(SpellSpan(chunk.range.first + match.range.first, match.value.length))
                if (out.size == 96) return out
            }
        }
        return out
    }
}

/**
 * Read-only after construction. A folded key points to the first frequency ordinal.
 * Collisions are linked by ordinal so "laska" and "łaska" can both be correct.
 * Unrecognized words are neutral unless there is evidence for a specific correction.
 */
internal class PolishSpellChecker private constructor(private val lexicon: GeometricDictionary) {
    private val head = HashMap<String, Int>(lexicon.size * 4 / 3 + 1)
    private val link = IntArray(lexicon.size) { -1 }

    init {
        for (i in lexicon.size - 1 downTo 0) {
            val word = lexicon.word(i)
            if (word.length !in 2..48) continue
            val key = fold(word.lowercase(Locale.ROOT))
            link[i] = head.put(key, i) ?: -1
        }
    }

    private inline fun visit(key: String, action: (String) -> Unit) {
        var i = head[key] ?: return
        // Guard against malicious packs containing many duplicate entries.
        repeat(32) {
            val raw = lexicon.word(i)
            if (raw.all { it.isLetter() }) action(raw)
            i = link[i]
            if (i < 0) return
        }
    }

    fun check(input: String, limit: Int): SpellVerdict {
        if (input.length !in 3..48) return SpellVerdict()
        val token = Normalizer.normalize(input, Normalizer.Form.NFC)
        if (!token.all { it.isLetter() } || token.drop(1).any { it.isUpperCase() }) return SpellVerdict()
        val lower = token.lowercase(Locale.ROOT)
        val plain = fold(lower)
        if (!plain.all { it in 'a'..'z' }) return SpellVerdict()
        val candidates = linkedSetOf<String>()
        fun offer(word: String) {
            if (candidates.size < 5) candidates.add(
                if (token.first().isUpperCase()) word.replaceFirstChar { it.uppercaseChar() } else word
            )
        }
        visit(plain) {
            if (it.equals(lower, ignoreCase = true)) return SpellVerdict(known = true)
            offer(it)
        }
        // One spelling confusion plus optional missing diacritics. Never convert u to plain o.
        if (lower.length >= 4) {
            for ((from,to) in pairs) {
                var at = lower.indexOf(from)
                while (at >= 0) {
                    val changed = lower.replaceRange(at, at + from.length, to)
                    visit(fold(changed)) { word ->
                        if (word.regionMatches(at,to,0,to.length,ignoreCase = true)) offer(word)
                    }
                    at = lower.indexOf(from, at + 1)
                }
            }
        }
        // Restrict weaker evidence to longer, lower-case words. Do not blanket-flag names.
        if (lower.length >= 5 && token.first().isLowerCase() && candidates.isEmpty()) {
            val chars = plain.toCharArray()
            for (i in 1 until chars.size) {
                val a = chars[i-1]
                val b = chars[i]
                if (a == b) {
                    visit(plain.removeRange(i,i+1)) { offer(it) }
                } else {
                    chars[i-1] = b
                    chars[i] = a
                    visit(String(chars)) { offer(it) }
                    chars[i-1] = a
                    chars[i] = b
                }
            }
        }
        return SpellVerdict(typo = candidates.isNotEmpty(), replacements = candidates.take(limit.coerceIn(0,5)))
    }

    companion object {
        const val MAX_BYTES = 24 * 1024 * 1024
        private val pairs = listOf("rz" to "ż", "ż" to "rz", "u" to "ó", "ó" to "u", "ch" to "h", "h" to "ch")
        private fun fold(text: String): String {
            val result = text.toCharArray()
            for (i in result.indices) {
                val pos = "ąćęłńóśźż".indexOf(result[i])
                if (pos >= 0) result[i] = "acelnoszz"[pos]
            }
            return String(result)
        }

        fun fromPack(bytes: ByteArray): PolishSpellChecker {
            require(bytes.size in 48..MAX_BYTES)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(header.getInt(12) in 1..400_000)
            return PolishSpellChecker(CkdtDictionaryReader.read(bytes, "pl"))
        }
    }
}
