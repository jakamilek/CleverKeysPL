package tribixbite.cleverkeys

/** Review of short Polish conjunctions. The regular spelling pass skips two-letter words.
 * Require both a reporting predicate and evidence that a clause follows it. */
internal object ReviewPolishClause {
    private val marker = Regex("""(?<= )(ze|że)(?= )""")
    private val token = Regex("""[a-ząćęłńóśźż]+""")
    private val reporting = setOf("uznaję","uznajesz","uznaje","uznajemy","uznajecie","uznają",
        "uznał","uznała","uznałem","uznałam","uznali","uznano","zakładam","zakłada","sugeruje",
        "sugerują","podejrzewam","stwierdzam","stwierdza","potwierdzam","potwierdza")
    private val lead = setOf("to","ja","ty","on","ona","ono","my","wy","oni","one","nie","już",
        "jeszcze","też","teraz","jutro","wczoraj","dzisiaj","dziś","chyba","jednak")
    private val personal = Regex(""".{2,}(?:łem|łam|łeś|łaś|liśmy|łyśmy|liście|łyście)""")

    fun edits(text: String, base: Int, verb: (String) -> Boolean) = withSubject(text,base,{ false },verb)

    fun withSubject(text: String, base: Int, subject: (String) -> Boolean,
                    verb: (String) -> Boolean): List<ReviewEdit> {
        val out = ArrayList<ReviewEdit>()
        for (m in marker.findAll(text)) {
            val at = m.range.first
            val left = text.substring(maxOf(0,at-96),at-1)
            val bare = left.removeSuffix(",")
            if (bare.isEmpty() || bare.last().isWhitespace()) continue
            if (bare.takeLastWhile { it.isLetter() }.lowercase() !in reporting &&
                !PolishClause.supports(bare,"że",2)) continue
            val right = text.substring(at+3,minOf(text.length,at+99))
            var pos = 0
            var predicate = false
            for (i in 0..3) {
                val word = token.matchAt(right,pos) ?: break
                val end = word.range.last+1
                if (right.getOrNull(end)?.let { !it.isWhitespace() && it !in ",.!?…;" } == true) break
                val w = word.value
                if (w !in lead && !(i == 0 && subject(w))) {
                    predicate = personal.matches(w) || (w.length >= 3 && verb(w))
                    break
                }
                if (right.getOrNull(end) != ' ') break
                pos = end+1
            }
            if (!predicate) continue
            if (left == bare) out.add(ReviewEdit(base+at-1,"",",",ReviewKind.COMMA))
            if (m.value == "ze") out.add(ReviewEdit(base+at,"ze","że",ReviewKind.ALTERNATIVE))
        }
        return out
    }
}
