package tribixbite.cleverkeys

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors
import java.util.concurrent.Future

internal class ReviewController(
    private val top: FrameLayout,
    private val strip: HorizontalScrollView,
    private val mode: () -> Int,
    private val connection: () -> InputConnection?,
    private val updated: (InputConnection, ReviewText, ReviewText) -> Unit,
    dark: Boolean,
    backdrop: Int,
    private val lineEnabled: Boolean,
    private val manualShift: () -> Boolean,
    private val policy: (ReviewEdit) -> Int,
    private val predict: (List<String>,List<String>) -> String?,
    private val alternatives: (ReviewEdit) -> List<String>,
    private val acceptWord: (ReviewEdit) -> Boolean
) {
    companion object {
        fun allowed(info: EditorInfo): Boolean =
            EditorSpacingPolicy.allowsAutomaticSpacing(info, false) &&
                !EditorSpacingPolicy.keepPeriodAttached(info) &&
                LearningGate.fieldAllowsPersonalizedLearning(info.imeOptions) &&
                !SuggestionBar.isPasswordField(info) &&
                (info.inputType and InputType.TYPE_MASK_VARIATION) in setOf(
                    InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                    InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
                ) && info.packageName?.startsWith("com.termux") != true
        private val executor = Executors.newSingleThreadExecutor { Thread(it,"PolishNext").apply { isDaemon = true } }
    }
    private val context = top.context
    private val handler = Handler(Looper.getMainLooper())
    private val panel = ReviewPanel(context,dark)
    private val client = ReviewClient(context)
    private val line: ReviewLine? = if (lineEnabled) ReviewLine(top,dark,::pick,::tap,::choose,::skip,::append)
        .apply { tapCancel = { deselect() } } else null
    private val history = ReviewHistory()
    private var savedEntries = emptyList<ReviewHistory.Entry>()
    private fun render(doc: ReviewText, results: List<ReviewEdit>, next: String?) {
        if (!hasLine() || line?.touching == true) return
        history.observe(doc)
        val tracked = history.entries.filter { it.visible }.associate { it.edit to it.applied }
        val visible = (results.filterNot(history::blocked) + tracked.keys).sortedBy { it.start }
        line?.display(doc,visible,next,tracked)
    }

    fun recordSwipe(at: Int, words: List<String>) {
        if (hasLine()) history.recordSwipe(at,words)
    }

    fun typed(edit: ReviewEdit, applied: Boolean) {
        if (hasLine()) history.typed(edit,applied)
    }

    private var marks = emptyList<ReviewEdit>()
    private var picked: ReviewEdit? = null
    private var prediction: String? = null
    private var token = 0L
    private val refresh = Runnable { refreshLine() }
    fun hasLine() = line != null && !closed && active && mode()!=0
    private fun refreshLine() {
        if (!hasLine() || editing || picked != null || !button.isShown) return
        val ic = connection() ?: return
        val doc = ReviewEditor.read(ic) ?: run { line?.reset(); return }
        if (undo != null && undo?.second?.text != doc.text) {
            undo = null
            state()
        }
        if (doc != snapshot) {
            marks = emptyList()
            prediction = null
            snapshot = doc
        }
        render(doc,marks,prediction)
        // Coalesce the timer from changed(). Read the editor once, wait
        // through a short burst of typing, never promote a manual review.
        if (boundaryPending) {
            boundaryPending = false
            if (mode()==2 && doc.end == doc.start && doc.end == doc.text.length &&
                doc.text.lastOrNull()?.isWhitespace() == true && doc.text.isNotBlank()) {
                handler.removeCallbacks(automatic)
                handler.postDelayed(automatic,95)
            }
        }
        if (!ReviewOps.mayAppend(doc)) return
        val id = revision
        task?.cancel(true)
        task = executor.submit {
            val word = runCatching {
                val words = NextWordPredictor.contextFromEditorText(doc.text.takeLast(160))
                predict(words,PolishNext.get(context).options(words))
            }.getOrNull() ?: return@submit
            handler.post {
                if (id == revision && hasLine() && picked == null && snapshot == doc && ic === connection()) {
                    prediction = word
                    render(doc,marks,word)
                }
            }
        }
    }

    private fun deselect() {
        token++
        picked = null
        line?.select(null)
    }
    private fun fresh(e: ReviewEdit): Boolean {
        val doc = snapshot ?: return false
        if (!hasLine() || editing || !ReviewOps.valid(doc,e)) return false
        if (connection()?.let { ReviewEditor.read(it) } != doc) {
            changed(true)
            message(R.string.review_stale)
            return false
        }
        return true
    }
    private fun tap(e: ReviewEdit) {
        if (!fresh(e)) return
        val doc = snapshot ?: return
        val after = ReviewOps.replace(doc,e,e.replacement,false) ?: return
        write(connection() ?: return,doc,after,false,listOf(e))
    }

    private fun pick(e: ReviewEdit) {
        if (!fresh(e)) return
        history.stop()
        handler.removeCallbacks(settledCheck)
        handler.removeCallbacks(automatic)
        client.cancel()
        val key = ++token
        picked = e
        line?.select(e)
        if (ReviewOps.isWord(e) && !ReviewOps.phrase(e)) {
            task?.cancel(true)
            task = executor.submit {
                val options = runCatching { alternatives(e) }.getOrDefault(emptyList())
                handler.post {
                    if (key == token && picked == e && options.isNotEmpty() && hasLine()) {
                        // Keep the text spans and selected word stable for the second tap.
                        val extra = options.filter { it !in e.choices && it != e.replacement && it != e.old }
                        if (extra.isNotEmpty()) line?.select(e,extra)
                    }
                }
            }
        }
    }
    private fun skip(e: ReviewEdit) {
        if (picked != e || !fresh(e)) return
        history.ignore(e)
        marks = marks-e
        deselect()
        snapshot?.let { render(it,marks,prediction) }
        if (marks.isEmpty()) pending = null
        ready()
    }
    private fun choose(e: ReviewEdit, value: String, typing: Boolean) {
        if (picked != e || !fresh(e)) return
        val doc = snapshot ?: return
        val ic = connection() ?: return
        val result = ReviewOps.replace(doc,e,value,typing) ?: return
        if (result.text == doc.text) { deselect(); return }
        write(ic,doc,result,false,listOf(e.copy(replacement=value)))
    }
    private fun choose(e: ReviewEdit, value: String) = choose(e,value,false)

    /** Selection is local until submission. No long-lived selection in the host app. */
    fun typeWord(text: String): Boolean {
        val e = picked ?: return false
        if (ReviewOps.phrase(e) || !ReviewOps.isWord(e) || !text.all(Char::isLetter)) { deselect(); return false }
        choose(e,text,true)
        return true
    }

    fun captureSwipe(): ((List<String>) -> Unit)? {
        val e = picked ?: return null
        if (ReviewOps.phrase(e) || !ReviewOps.isWord(e)) { deselect(); return null }
        val id = ++token
        return swipe@{ words ->
            if (id != token || closed) return@swipe
            val selected = picked ?: return@swipe
            val word = words.firstOrNull { it.length in 1..48 && it.all(Char::isLetter) } ?: return@swipe
            val value = if (selected.old.first().isUpperCase()) word.replaceFirstChar { it.uppercaseChar() } else word
            choose(selected,value)
        }
    }
    private fun append(word: String) {
        if (word != prediction || !hasLine() || editing || picked != null) return
        val doc = snapshot ?: return
        val next = ReviewOps.append(doc,word) ?: return
        write(connection() ?: return,doc,next,false)
    }
    private fun completion(description: Int) {
        when (description) {
            R.string.review_checked -> state("#14633F",description)
            R.string.review_partial -> state("#855500",description)
            else -> state("#773B35",description)
        }
    }

    private fun ready() {
        when {
            undo != null -> state("#19754C",R.string.review_undo)
            marks.isNotEmpty() -> state("#FFB42D",R.string.review_ready)
            else -> state()
        }
    }
    private var revision = 0L
    private var closed = false
    private var editing = false
    private var task: Future<*>? = null
    private var undo: Pair<ReviewText,ReviewText>? = null
    private val settledCheck = Runnable {
        if (!closed && !editing && mode()==2) checkText(false,false,settled=true)
    }
    private var pending: ReviewScope? = null
    private val dismissed = LinkedHashSet<ReviewScope>()
    private var retries = 0
    private var boundaryPending = false
    private val automatic = Runnable {
        if (!closed && !editing && mode()==2) checkText(false,false)
    }
    private fun retryInitialRead() {
        if (retries++ < 3 && !closed && mode()==2) {
            handler.removeCallbacks(automatic)
            handler.postDelayed(automatic,240)
        }
    }

    fun shown() {
        sync()
        if (!closed && !editing && mode()==2 && snapshot == null && undo == null) {
            retries = 0
            handler.removeCallbacks(automatic)
            handler.postDelayed(automatic,180)
        }
    }
    private val width = (48*context.resources.displayMetrics.density).toInt()
    private val idle = "#20252D"
    private var snapshot: ReviewText? = null
    private var active = false
    private val verify = Runnable {
        val ic = connection() ?: return@Runnable
        val current = ReviewEditor.read(ic)
        if (current != snapshot && current != undo?.second) changed(true)
    }
    private val button = TextView(context).apply {
        gravity = Gravity.CENTER
        setTypeface(typeface,Typeface.BOLD)
        textSize = 15f
        setTextColor(Color.WHITE)
        setOnClickListener {
            if (undo != null) revert() else checkText(true,false)
        }
        setOnLongClickListener { checkText(true,true); true }
    }
    private fun state(hex: String = idle, description: Int = R.string.review_idle) {
        val label = when (description) {
            R.string.review_checked -> R.string.review_done_label
            R.string.review_partial -> R.string.review_part_label
            R.string.review_unavailable -> R.string.review_error_label
            R.string.review_busy -> R.string.review_work_label
            else -> R.string.review_si
        }
        val undoLabel = context.getString(R.string.review_undo)
        button.text = when {
            undo != null && label != R.string.review_si -> undoLabel+"\n"+context.getString(label)
            undo != null -> undoLabel
            description == R.string.review_ready && marks.isNotEmpty() -> context.getString(R.string.pl_line_count,marks.size)
            else -> context.getString(label)
        }
        button.textSize = when {
            undo != null || marks.size >= 100 -> 11f
            marks.size >= 10 -> 12f
            else -> 15f
        }
        button.contentDescription = if (undo != null && description != R.string.review_undo)
            undoLabel + ". " + context.getString(description) else context.getString(description)
        button.backgroundTintList = null
        button.setTextColor(if (description == R.string.review_ready) Color.BLACK else Color.WHITE)
        button.background = GradientDrawable().apply {
            cornerRadius = width*.24f
            setColor(Color.parseColor(hex))
        }
    }
    private fun message(id: Int) = Toast.makeText(context,id,Toast.LENGTH_SHORT).show()
    // Cover the full reserved strip width, including the rounded corners and margins.
    private val slot = FrameLayout(context).apply { setBackgroundColor(backdrop) }
    private val layout = View.OnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> sync() }
    private val attach = object: View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { shown() }
        override fun onViewDetachedFromWindow(v: View) {
            // The clipboard/emoji pane removes the underlying scroll view.
            // Retire its target before that pane can receive a key or a gesture.
            active = false
            slot.visibility = View.GONE
            cancel()
            line?.show(false)
            client.close()
            snapshot = null
            marks = emptyList()
            prediction = null
        }
    }
    init {
        val m = (4*context.resources.displayMetrics.density).toInt()
        top.addView(slot,FrameLayout.LayoutParams(width,-1,Gravity.LEFT))
        slot.addView(button,FrameLayout.LayoutParams(-1,-1).apply {
            setMargins(m,m,m,m)
        })
        state()
        strip.addOnLayoutChangeListener(layout)
        strip.addOnAttachStateChangeListener(attach)
        sync()
    }

    fun sync() {
        if (closed) return
        val visible = strip.parent === top && strip.visibility == View.VISIBLE && mode()!=0
        slot.visibility = if (visible) View.VISIBLE else View.GONE
        val lp = strip.layoutParams as? FrameLayout.LayoutParams ?: return
        val margin = if (visible) width else 0
        if (lp.leftMargin != margin) {
            lp.leftMargin = margin
            strip.layoutParams = lp
        }
        line?.show(visible)
        val appeared = visible && !active
        active = visible
        if (!visible) { cancel(); client.close() } else if (appeared) {
            if (hasLine()) connection()?.let { ReviewEditor.read(it) }?.let(history::observe)
            changed(false)
        }
    }

    private fun cancel() {
        boundaryPending = false
        revision++
        editing = false
        handler.removeCallbacksAndMessages(null)
        task?.cancel(true)
        task = null
        client.cancel()
        deselect()
        panel.dismiss()
    }

    fun close() {
        closed = true
        cancel()
        client.close()
        line?.close()
        dismissed.clear()
        history.clear()
        savedEntries = emptyList()
        pending = null
        undo = null
        strip.removeOnLayoutChangeListener(layout)
        strip.removeOnAttachStateChangeListener(attach)
        top.removeView(slot)
        (strip.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.leftMargin = 0
            strip.layoutParams = it
        }
    }

    fun samePosition() {
        if (closed || editing || !active) return
        if (snapshot == null && undo == null) {
            if (mode()==2) {
                handler.removeCallbacks(automatic)
                handler.postDelayed(automatic,300)
            }
            return
        }
        handler.removeCallbacks(verify)
        handler.postDelayed(verify,220)
    }

    fun changed(mutation: Boolean) {
        if (closed || editing || !active) return
        cancel()
        snapshot = null
        retries = 0
        if (mutation) { undo = null; savedEntries = emptyList() }
        marks = emptyList()
        prediction = null
        pending = null
        if (hasLine()) {
            line?.reset()
            boundaryPending = mutation && mode()==2
            handler.postDelayed(refresh,65)
        }
        ready()
        if (mode()==2) handler.postDelayed(automatic,300)
    }

    private fun checkText(open: Boolean, all: Boolean, settled: Boolean = false) {
        if (closed || editing || mode()==0 || picked != null || !active) return
        if (!button.isShown) {
            if (!open) retryInitialRead()
            return
        }
        if (open) { cancel(); history.stop() } else client.cancel()
        val ic = connection() ?: run { if (!open) retryInitialRead(); return }
        val doc = ReviewEditor.read(ic)
        if (doc == null) {
            snapshot = null
            line?.reset()
            pending = null
            completion(R.string.review_unavailable)
            if (open) message(R.string.review_unavailable) else retryInitialRead()
            return
        }
        if (!open && doc.text.isEmpty() && snapshot == null) retryInitialRead()
        // A short tap on the count must not rescore only the last sentence
        // or bring back ignored suggestions. Long press still requests a new scan.
        if (open && !all && marks.isNotEmpty() && doc.start == doc.end) {
            val counted = ReviewOps.markedScope(doc,snapshot,marks)
            if (counted == null) {
                changed(true)
                message(R.string.review_stale)
                return
            }
            showPanel(ic,doc,counted,marks,true)
            return
        }
        if (snapshot != doc) prediction = null
        snapshot = doc
        if (hasLine()) history.observe(doc)
        val saved = pending?.takeIf { doc.text.startsWith(it.text,it.offset) &&
            (it.offset+it.text.length == doc.text.length || doc.text.getOrNull(it.offset+it.text.length)?.isWhitespace() == true) }
        val scope = when {
            !open -> ReviewScope.paused(doc)
            all && doc.text.isNotBlank() -> ReviewScope(0,doc.text,true)
            !all && doc.start == doc.end && saved != null -> saved
            else -> ReviewScope.of(doc,all,false)
        }
        if (scope == null || scope.text.isBlank()) {
            pending = null
            marks = emptyList()
            render(doc,marks,null)
            ready()
            if (open) message(R.string.review_none)
            return
        }
        // A second pass may correct earlier words while the last word stays open.
        if (!open && !settled && doc.start == doc.end && doc.end == doc.text.length &&
            doc.text.lastOrNull()?.isLetter() == true) {
            handler.removeCallbacks(settledCheck)
            handler.postDelayed(settledCheck,1700)
        }
        val ignored = dismissed.toSet()
        val id = revision
        state("#225CBA", R.string.review_busy)
        val slates = if (hasLine()) history.slates(doc) else emptyMap()
        var rounds = 0
        fun request() {
            if (closed || id != revision || picked != null || ic !== connection()) return
            client.check(scope,lineEnabled || open,slates) { report ->
                if (closed || id != revision || !button.isShown || ic !== connection()) return@check
                if (ReviewEditor.read(ic) != doc) { changed(true); return@check }
                if (report?.more == true && ++rounds < 64) {
                    handler.postDelayed({ request() },60)
                    return@check
                }
                val edits = report?.edits?.filter { (!lineEnabled || policy(it) != 0) && ReviewOps.valid(doc,it) && (!ReviewOps.isWord(it) || acceptWord(it)) }
                val result = edits?.let {
                    if (open) scope to it else {
                        val parts = ReviewScope.parts(scope.text).map { r ->
                            ReviewScope(scope.offset+r.first,scope.text.substring(r),true)
                        }
                        val kept = if (ignored.isEmpty()) it else it.filterNot { e ->
                            ignored.any { part -> ReviewOps.inside(part,e) && part.stillApplies(doc.text) }
                        }
                        val latest = parts.lastOrNull { part -> kept.any { e -> ReviewOps.inside(part,e) } }
                        (latest ?: scope) to kept
                    }
                }
                if (line?.touching == true) {
                    handler.postDelayed({ request() },180)
                    return@check
                }
                if (!open && !manualShift() && mode() == 2 && hasLine() && line?.visible == true && result != null) {
                    val auto = result.second.filter { policy(it) == 2 && !it.previewOnly && !history.blocked(it) }
                    val changes = history.plan(doc,auto.filter { e ->
                        e.kind != ReviewKind.TERMINAL && (e.kind != ReviewKind.COMMA ||
                            !doc.text.startsWith(" ze ",e.start) ||
                            auto.any { it.start == e.start+1 && it.old == "ze" && it.replacement == "że" })
                    },settled)
                    if (changes.isNotEmpty()) {
                        val after = doc.edit(changes)
                        if (after.text.length <= ReviewScope.MAX) {
                            write(ic,doc,after,false,changes,automaticEdit=true)
                            return@check
                        }
                    }
                }
                marks = result?.second.orEmpty().filterNot(history::blocked)
                render(doc,marks,prediction)
                if (result == null || result.second.isEmpty() || (!open && marks.isEmpty())) {
                    pending = null
                    val status = when {
                        report == null -> R.string.review_unavailable
                        report.partial || report.more -> R.string.review_partial
                        else -> R.string.review_checked
                    }
                    if (scope.offset == 0 && scope.text == doc.text) completion(status) else ready()
                    if (open) message(if (status == R.string.review_checked) R.string.review_none else status)
                    return@check
                }
                pending = result.first
                ready()
                if (open) showPanel(ic,doc,scope,result.second,all)
            }
        }
        request()
    }

    private fun showPanel(ic: InputConnection, doc: ReviewText, scope: ReviewScope,
                          edits: List<ReviewEdit>, all: Boolean) {
        runCatching {
            panel.show(top,scope,edits,{
                if (dismissed.size >= 24) dismissed.remove(dismissed.first())
                dismissed.add(scope)
                if (all) ReviewScope.parts(scope.text).filter { range ->
                    edits.any { it.start - scope.offset in range }
                }.takeLast(24).forEach {
                    if (dismissed.size >= 24) dismissed.remove(dismissed.first())
                    dismissed.add(ReviewScope(scope.offset+it.first, scope.text.substring(it),true))
                }
                pending = null
                panel.dismiss()
                marks = emptyList()
                render(doc,marks,prediction)
                ready()
            }) { selected ->
                write(ic,doc,doc.edit(selected),false,selected)
            }
        }.onFailure { message(R.string.review_unavailable) }
    }

    private fun revert() {
        val (original,applied) = undo ?: return
        val ic = connection() ?: return
        val current = ReviewEditor.read(ic)
        if (current == null || current.text != applied.text) {
            undo = null
            state()
            message(R.string.review_stale)
            return
        }
        write(ic,current,original,true)
    }

    private fun write(ic: InputConnection, before: ReviewText, after: ReviewText, reverting: Boolean,
                      changes: List<ReviewEdit> = emptyList(), automaticEdit: Boolean = false) {
        cancel()
        editing = true
        pending = null
        val id = revision
        state("#225CBA", R.string.review_busy)
        fun finish(error: Int?) {
            editing = false
            if (error != null) {
                undo = null
                history.stop()
                message(error)
                changed(true)
            } else {
                if (undo != null) state("#19754C",R.string.review_undo) else state()
            }
        }
        if (ic !== connection() || !ReviewEditor.submit(ic,before,after)) {
            finish(R.string.review_stale)
            return
        }
        fun confirm(attempt: Int) {
            if (closed || id != revision) return
            if (ic !== connection()) { finish(R.string.review_stale); return }
            val observed = ReviewEditor.read(ic)
            when (ReviewEditor.status(before,after,observed)) {
                ReviewEditor.Status.APPLIED -> {
                    if (hasLine()) {
                        history.observe(before)
                        val saved = history.entries
                        when {
                            reverting -> history.restore(after,savedEntries)
                            changes.isNotEmpty() -> history.committed(after,changes,automaticEdit)
                            else -> { history.observe(after); history.stop() }
                        }
                        savedEntries = if (reverting) emptyList() else saved
                    }
                    snapshot = observed
                    undo = if (reverting) null else before to after
                    updated(ic,before,observed ?: after)
                    finish(null)
                    changed(false)
                }
                ReviewEditor.Status.CONFLICT -> finish(R.string.review_stale)
                ReviewEditor.Status.WAIT -> {
                    if (attempt < 3) handler.postDelayed({ confirm(attempt+1) },80L)
                    else finish(R.string.review_unconfirmed)
                }
            }
        }
        handler.post { confirm(0) }
    }
}
