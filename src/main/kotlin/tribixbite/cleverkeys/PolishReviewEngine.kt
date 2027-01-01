package tribixbite.cleverkeys

import android.content.Context
import android.os.Build

internal data class ReviewReport(val edits: List<ReviewEdit>, val partial: Boolean, val more: Boolean = false)

/** Owned by one bound client. Only the immediately preceding document can
 * contribute cached relative offsets. Never persist, share or log sentences. */
internal class ReviewWindow {
    private var previous = emptyMap<String,List<ReviewEdit>>()
    private var current = HashMap<String,List<ReviewEdit>>()
    fun begin() {
        previous = current
        current = HashMap()
    }
    fun get(sentence: String, compute: () -> List<ReviewEdit>?): List<ReviewEdit>? {
        val marks = current[sentence] ?: previous[sentence] ?: compute() ?: return null
        current[sentence] = marks
        return marks
    }
}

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

    private val syntax by lazy {
        runCatching { context.assets.open("pl_spell/syntax615.tsv").bufferedReader().use {
            PolishSyntax615(it.readText())
        } }.getOrNull()
    }

    private val contextVotes by lazy { ReviewV5(context.assets.open("pl_tiny/v5.bin")) }
    private val tokens = Regex("[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+")

    fun review(scope: ReviewScope, words: Boolean, swipes: Map<Int,List<String>>,
               window: ReviewWindow): ReviewReport {
        val started = android.os.SystemClock.elapsedRealtime()
        window.begin()
        var partial = false
        var more = false
        var calls = 0
        val marks = punctuation.suggest(scope).toMutableList()
        val engine = if (words) PolishSpellPack.current(context) else null
        if (words) {
            if (engine == null) partial = true
            if (engine != null) {
                val dictionary = engine.forms
                val useClauses = Build.VERSION.SDK_INT >= 31 && context.getSharedPreferences(
                    PolishWordContext.PREFS,Context.MODE_PRIVATE).getBoolean(PolishWordContext.ENABLED,false)
                val ranges = ReviewScope.parts(scope.text)
                if (dictionary == null || endings == null || (useClauses && (classifier == null || syntax == null))) partial = true
                // Newest first for responsiveness on a large initial paste.
                for (range in ranges.asReversed()) {
                    if (Thread.currentThread().isInterrupted) return ReviewReport(emptyList(),true)
                    val sentence = scope.text.substring(range)
                    var from = 0
                    while (from < sentence.length) {
                        var until = minOf(from+1024,sentence.length)
                        if (until < sentence.length) {
                            while (until > from && !sentence[until].isWhitespace()) until--
                            if (until == from) {
                                partial = true
                                while (from < sentence.length && !sentence[from].isWhitespace()) from++
                                continue
                            }
                        }
                        // PolishSpellText.spans returns at most 96 sites. Split
                        // at whitespace rather than losing the rest of a dense paragraph.
                        val slice = sentence.substring(from,until)
                        val sites = PolishSpellText.spans(slice)
                        if (sites.size == 96) {
                            val end = sites.last().let { it.start+it.length }
                            var gap = end
                            while (gap < slice.length && !slice[gap].isWhitespace()) gap++
                            if (gap < slice.length) until = from+gap
                        }
                        val part = sentence.substring(from,until)
                        if (dictionary != null && useClauses) {
                            val clauses = ReviewPolishClause.withSubject(part,scope.offset+range.first+from,
                                subject = { word ->
                                    val f = dictionary.flags(word)
                                    f and PolishForms.NOM != 0 && f and (PolishForms.INST or PolishForms.GEN) == 0
                                }) { word ->
                                val flags = dictionary.flags(word)
                                flags and (PolishForms.SG_VERB or PolishForms.PL_VERB) != 0 &&
                                    flags and PolishForms.NOUN == 0
                            }
                            for (edit in clauses) if (edit !in marks) marks.add(edit)
                        }
                        val spans = sites
                        val base = scope.offset+range.first+from
                        val matches = if (useClauses && swipes.keys.any { it in base until base+part.length })
                            tokens.findAll(part).toList() else emptyList()
                        val surfaces = matches.map { it.value.lowercase() }
                        val endingSites = HashSet<Int>()
                        val forms = grammar(part,spans,engine,endingSites)
                        for (span in spans) {
                            val word = part.substring(span.start,span.start+span.length)
                            val result = engine.check(word,5)
                            val form = forms[span.start]
                            val at = scope.offset+range.first+from+span.start
                            val slate = swipes[at]?.takeIf { it.firstOrNull() == word }
                            val expanded = if (slate != null && matches.isNotEmpty() && result.known)
                                dictionary?.expandedNouns(part,span.start,slate).orEmpty().filter { engine.check(it,0).known }
                            else emptyList()
                            val contextual = if (slate != null && dictionary != null && matches.isNotEmpty() &&
                                result.known && expanded.isEmpty()) {
                                val i = matches.indexOfFirst { it.range.first == span.start }
                                syntax?.gesture(part,matches,i,slate,dictionary)
                            } else null
                            val vote = contextual ?: if (expanded.isEmpty() && slate != null && matches.isNotEmpty() && result.known &&
                                word.all(Char::isLowerCase)) {
                                val i = matches.indexOfFirst { it.range.first == span.start }
                                contextVotes.preview(surfaces,i,slate.map { it.lowercase() })
                            } else null
                            if (expanded.isNotEmpty()) {
                                marks.add(ReviewEdit(at,word,expanded.first(),ReviewKind.ALTERNATIVE,
                                    expanded,previewOnly=true))
                            } else if (form != null && form != word && result.known && engine.check(form,0).known) {
                                marks.add(ReviewEdit(at,word,form,ReviewKind.ALTERNATIVE,
                                    listOf(form) + result.replacements.filter { it != form },span.start in endingSites))
                            } else if (vote != null && engine.check(vote,0).known) {
                                marks.add(ReviewEdit(at,word,vote,ReviewKind.ALTERNATIVE,
                                    listOf(vote)+slate.orEmpty().filter { it != word && it != vote },previewOnly=true))
                            } else if (slate == null && result.typo && result.replacements.isNotEmpty()) {
                                marks.add(ReviewEdit(at,word,result.replacements.first(),ReviewKind.SPELLING,result.replacements))
                            }
                        }
                        if (dictionary != null && useClauses) syntax?.let { index ->
                            val proposals = PolishLanguage615.edits(part,base,dictionary,index)
                            PolishLanguage615.merge(marks,proposals)
                        }
                        from = until
                        if (marks.size >= 256) break
                    }
                    if (marks.size >= 256) break
                    if (useClauses) {
                        val eligible = DewpointComma.eligible(sentence)
                        if (eligible == null) {
                            if (sentence.length > 512 || tokens.findAll(sentence).take(33).count() > 32)
                                partial = true
                            continue
                        }
                        val hints = window.get(sentence) {
                            if (calls >= 32 || (calls > 0 && android.os.SystemClock.elapsedRealtime()-started > 2600)) {
                                more = true
                                return@get null
                            }
                            calls++
                            val local = mutableListOf<ReviewEdit>()
                            val ok = runCatching { commaModel?.suggest(sentence,0,eligible,local) }.getOrNull()
                            if (ok != true) partial = true
                            local.takeIf { ok == true }
                        } ?: continue
                        for (hint in hints) {
                            val at = scope.offset+range.first+hint.start
                            if (marks.none { at in it.start until it.start+maxOf(1,it.old.length) })
                                marks.add(hint.copy(start=at))
                        }
                    }
                }
            }
        }
        // Apply once after merging both score sources, including cached scores.
        // No SGJP load in the fast IME path or when only punctuation was requested.
        val dictionary = engine?.forms
        for (range in ReviewScope.parts(scope.text).asReversed()) {
            if (Thread.currentThread().isInterrupted) return ReviewReport(emptyList(),true)
            if (marks.size >= 256) { partial = true; break }
            val plan = PolishPunctuation.analyze(scope.text.substring(range),scope.offset+range.first) {
                dictionary?.flags(it) ?: 0
            }
            plan.apply(marks)
        }
        return ReviewReport(marks.sortedBy { it.start }.take(256),partial || marks.size >= 256,more)
    }
}
