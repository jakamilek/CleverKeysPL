package tribixbite.cleverkeys

import android.content.Context
import android.os.Build

/** Instantiated only by services in :pl_spell. Models are read-only after loading. */
internal class PolishReviewEngine private constructor(private val context: Context) {
    companion object {
        @Volatile private var shared: PolishReviewEngine? = null
        fun get(context: Context): PolishReviewEngine = shared ?: synchronized(this) {
            shared ?: PolishReviewEngine(context.applicationContext).also { shared = it }
        }
    }

    private val commaModel by lazy {
        runCatching { DewpointComma(context.assets) }.getOrNull()
    }

    private val punctuation by lazy {
        context.assets.open("pl_tiny/review.bin").use {
            PolishReview.punctuation(it,context.assets.open("pl_tiny/v5.bin"))
        }
    }
    private val endings by lazy {
        runCatching { context.assets.open("pl_tiny/review.bin").use { PolishReview.endings(it) } }.getOrNull()
    }
    private val classifier by lazy {
        runCatching { context.assets.open("pl_spell/context.tsv").use { PolishWordContext(it) } }.getOrNull()
    }

    fun grammar(text: String, spans: List<SpellSpan>, checker: PolishSpellChecker,
                endingSites: MutableSet<Int>? = null): Map<Int,String> {
        if (spans.isEmpty() || text.length > 1024) return emptyMap()
        val forms = endings?.let { PolishSpellText.endingWords(text,spans,it) }.orEmpty()
        endingSites?.addAll(forms.keys)
        val dictionary = checker.forms ?: return forms
        if (Build.VERSION.SDK_INT < 31 || !context.getSharedPreferences(PolishWordContext.PREFS,Context.MODE_PRIVATE)
                .getBoolean(PolishWordContext.ENABLED,false)) return forms
        val selected = classifier?.suggest(text,spans,dictionary).orEmpty()
        endingSites?.removeAll(selected.keys)
        return forms + selected
    }

    fun review(scope: ReviewScope, words: Boolean): List<ReviewEdit> {
        val marks = punctuation.suggest(scope).toMutableList()
        if (words) {
            val engine = PolishSpellPack.current(context)
            if (engine != null) {
                val dictionary = engine.forms
                val useClauses = Build.VERSION.SDK_INT >= 31 && context.getSharedPreferences(
                    PolishWordContext.PREFS,Context.MODE_PRIVATE).getBoolean(PolishWordContext.ENABLED,false)
                val ranges = ReviewScope.parts(scope.text)
                // Spend at most one neural pass on the newest nonblank sentence.
                val newest = if (useClauses) ranges.lastOrNull { !scope.text.substring(it).isBlank() } else null
                for (range in ranges) {
                    if (Thread.currentThread().isInterrupted) return emptyList()
                    val sentence = scope.text.substring(range)
                    var from = 0
                    while (from < sentence.length) {
                        var until = minOf(from+1024,sentence.length)
                        if (until < sentence.length) {
                            while (until > from && !sentence[until].isWhitespace()) until--
                            if (until == from) {
                                while (from < sentence.length && !sentence[from].isWhitespace()) from++
                                continue
                            }
                        }
                        val part = sentence.substring(from,until)
                        if (dictionary != null && useClauses) {
                            val clauses = ReviewPolishClause.edits(part,scope.offset+range.first+from) { word ->
                                val flags = dictionary.flags(word)
                                flags and (PolishForms.SG_VERB or PolishForms.PL_VERB) != 0 &&
                                    flags and PolishForms.NOUN == 0
                            }
                            for (edit in clauses) if (edit !in marks) marks.add(edit)
                        }
                        val spans = PolishSpellText.spans(part)
                        val endingSites = HashSet<Int>()
                        val forms = grammar(part,spans,engine,endingSites)
                        for (span in spans) {
                            val word = part.substring(span.start,span.start+span.length)
                            val result = engine.check(word,5)
                            val form = forms[span.start]
                            val at = scope.offset+range.first+from+span.start
                            if (form != null && form != word && result.known && engine.check(form,0).known) {
                                marks.add(ReviewEdit(at,word,form,ReviewKind.ALTERNATIVE,
                                    listOf(form) + result.replacements.filter { it != form },span.start in endingSites))
                            } else if (result.typo && result.replacements.isNotEmpty()) {
                                marks.add(ReviewEdit(at,word,result.replacements.first(),ReviewKind.SPELLING,result.replacements))
                            }
                        }
                        from = until
                        if (marks.size >= 256) break
                    }
                    if (marks.size >= 256) break
                    if (range == newest && !Thread.currentThread().isInterrupted) {
                        val tokens = DewpointComma.eligible(sentence) ?: continue
                        // A missing trial asset or unsupported ORT operator must not discard
                        // the normal offline review or the user's own punctuation.
                        runCatching { commaModel?.suggest(sentence,scope.offset+range.first,tokens,marks) }
                    }
                }
            }
        }
        return marks.sortedBy { it.start }.take(256)
    }
}
