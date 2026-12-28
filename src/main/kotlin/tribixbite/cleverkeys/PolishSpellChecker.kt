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
internal class PolishSpellChecker private constructor(
    private val lexicon: GeometricDictionary?, internal val forms: PolishForms?
) {
    private val head = HashMap<String, Int>((lexicon?.size ?: 0) * 4 / 3 + 1)
    private val link = IntArray(lexicon?.size ?: 0) { -1 }

    init {
        if (lexicon != null) for (i in lexicon.size - 1 downTo 0) {
            val word = lexicon.word(i)
            if (word.length !in 2..48) continue
            val key = fold(word.lowercase(Locale.ROOT))
            link[i] = head.put(key, i) ?: -1
        }
    }

    private inline fun visit(key: String, action: (String) -> Unit) {
        if (lexicon == null) return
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
        if (forms?.recognizes(lower) == true) return SpellVerdict(known = true)
        val reading = forms?.flags(lower) ?: 0
        val titleOnly = reading != 0 && reading and PolishForms.LOWER == 0
        if (reading != 0 && (!titleOnly || token.first().isUpperCase())) return SpellVerdict(known = true)
        val candidates = linkedSetOf<String>()
        fun offer(word: String) {
            if (candidates.size < 5) candidates.add(
                if (token.first().isUpperCase()) word.replaceFirstChar { it.uppercaseChar() } else word
            )
        }
        visit(plain) {
            if (it.equals(lower, ignoreCase = true)) {
                if (!titleOnly) return SpellVerdict(known = true)
            } else offer(it)
        }
        fun collect(key: String, accept: (String) -> Boolean = { true }) {
            visit(key) { if (accept(it)) offer(it) }
            if (forms != null && candidates.size < 5) {
                for (word in forms.variants(key,PolishForms.LOWER)) if (accept(word)) offer(word)
            }
        }
        forms?.variants(plain,PolishForms.LOWER)?.forEach { offer(it) }
        // One spelling confusion plus optional missing diacritics. Never convert u to plain o.
        if (lower.length >= 4) {
            for ((from,to) in pairs) {
                var at = lower.indexOf(from)
                while (at >= 0) {
                    val changed = lower.replaceRange(at, at + from.length, to)
                    collect(fold(changed)) { word ->
                        word.regionMatches(at,to,0,to.length,ignoreCase = true)
                    }
                    at = lower.indexOf(from, at + 1)
                }
            }
        }
        // A missing component of the digraph rz, or a mistyped vowel.
        // Prefer a literal spelling match over other folded variants.
        if (forms != null && candidates.isEmpty() && lower.length in 4..32) {
            fun prefer(value: String) {
                if (forms.flags(value) and PolishForms.LOWER != 0) offer(value)
                collect(fold(value))
            }
            for (i in lower.indices) {
                when (lower[i]) {
                    'z' -> if (i == 0 || lower[i-1] != 'r') prefer(lower.substring(0,i)+"r"+lower.substring(i))
                    'r' -> if (lower.getOrNull(i+1) != 'z') prefer(lower.substring(0,i+1)+"z"+lower.substring(i+1))
                    'i', 'y' -> if (i == lower.lastIndex) prefer(lower.dropLast(1) + if (lower[i]=='i') "y" else "i")
                }
            }
        }
        // Proper names do not license a lowercase typo. Do not accuse an
        // unknown name when there is no strong alternative.
        if (titleOnly && candidates.isEmpty()) return SpellVerdict()
        // Restrict weaker evidence to longer, lower-case words. Do not blanket-flag names.
        if (lower.length >= 5 && token.first().isLowerCase() && candidates.isEmpty()) {
            val chars = plain.toCharArray()
            for (i in 1 until chars.size) {
                val a = chars[i-1]
                val b = chars[i]
                if (a == b) {
                    collect(plain.removeRange(i,i+1))
                } else {
                    chars[i-1] = b
                    chars[i] = a
                    collect(String(chars))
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
        internal fun fold(text: String): String {
            val result = text.toCharArray()
            for (i in result.indices) {
                val pos = "ąćęłńóśźż".indexOf(result[i])
                if (pos >= 0) result[i] = "acelnoszz"[pos]
            }
            return String(result)
        }

        fun standalone(forms: PolishForms) = PolishSpellChecker(null,forms)

        fun fromPack(bytes: ByteArray, forms: PolishForms? = null): PolishSpellChecker {
            require(bytes.size in 48..MAX_BYTES)
            val header = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            require(header.getInt(12) in 1..400_000)
            return PolishSpellChecker(CkdtDictionaryReader.read(bytes, "pl"), forms)
        }
    }
}
