package tribixbite.cleverkeys

/** Absolute UTF-16 word offsets and a bounded snapshot to revalidate before a tap. */
internal data class PolishSpellTarget(
    val word: String, val start: Int, val left: Int, val right: Int,
    private val context: String, private val offset: Int
) {
    val end get() = start + word.length
    fun caretAfter(value: String) = start + value.length + (right - end).coerceAtLeast(0)

    fun edit(doc: ReviewText, value: String): ReviewText? {
        if (value.isEmpty() || value.length > 48 || !value.all(Char::isLetter)) return null
        if (locate(doc.text, 0, doc.start, doc.end) != this) return null
        val caret = caretAfter(value)
        return ReviewText(doc.text.replaceRange(start,end,value),caret,caret)
    }

    companion object {
        const val WINDOW = 80
        fun explicitSelection(start: Int, end: Int): Boolean =
            start >= 0 && end >= 0 && kotlin.math.abs(end-start) in 3..48
        fun locate(text: String, base: Int, a: Int, b: Int): PolishSpellTarget? {
            val lo = minOf(a,b)
            val hi = maxOf(a,b)
            if (base < 0 || base > Int.MAX_VALUE - text.length || lo < 0 || hi > text.length ||
                hi - lo > 48) return null
            val begin = (lo - WINDOW).coerceAtLeast(0)
            val finish = (hi + WINDOW).coerceAtMost(text.length)
            val slice = text.substring(begin,finish)
            val x = lo - begin
            val y = hi - begin
            val spans = PolishSpellText.spans(slice)
            val candidate = if (x != y) {
                spans.firstOrNull { it.start == x && it.start + it.length == y }
            } else {
                spans.firstOrNull { x in it.start..(it.start + it.length) } ?:
                    spans.lastOrNull {
                        val stop = it.start + it.length
                        x - stop in 1..3 && slice.substring(stop,x).all { c -> c in " \u00a0.,!?;:…»”)" }
                    }
            } ?: return null
            val start = base + begin + candidate.start
            val word = slice.substring(candidate.start,candidate.start + candidate.length)
            return PolishSpellTarget(word,start,base + lo,base + hi,slice,base + begin)
        }
    }
}
