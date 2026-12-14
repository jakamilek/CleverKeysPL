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
    private val updated: (InputConnection) -> Unit,
    dark: Boolean,
    backdrop: Int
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
        private val executor = Executors.newSingleThreadExecutor { Thread(it,"PolishReview").apply { isDaemon = true } }
        private var model: PolishReview? = null // worker thread only
    }
    private val context = top.context
    private val handler = Handler(Looper.getMainLooper())
    private val panel = ReviewPanel(context,dark)
    private var revision = 0L
    private var closed = false
    private var editing = false
    private var task: Future<*>? = null
    private var undo: Pair<ReviewText,ReviewText>? = null
    private val gestures = LinkedHashMap<Int,ReviewGesture>()
    fun record(start: Int, word: String, choices: List<String>) {
        if (closed || start < 0 || word.length !in 3..32 || word.any { !it.isLowerCase() }) return
        gestures.keys.removeAll { it >= start }
        if (gestures.size >= 24) gestures.remove(gestures.keys.first())
        gestures[start] = ReviewGesture(word,choices.filter { it != word }.take(4))
    }
    private val finalCheck = Runnable {
        if (!closed && !editing && mode()==2) checkText(false,false,true)
    }
    private var pending: ReviewScope? = null
    private val dismissed = LinkedHashSet<ReviewScope>()
    private var retries = 0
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
        button.setText(if (undo == null) R.string.review_si else R.string.review_undo)
        button.textSize = if (undo == null) 15f else 11f
        button.contentDescription = context.getString(description)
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
        override fun onViewDetachedFromWindow(v: View) { slot.visibility = View.GONE; active = false; cancel() }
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
        val appeared = visible && !active
        active = visible
        if (!visible) cancel() else if (appeared) changed(false)
    }

    private fun cancel() {
        revision++
        editing = false
        handler.removeCallbacksAndMessages(null)
        task?.cancel(true)
        task = null
        panel.dismiss()
    }

    fun close() {
        closed = true
        cancel()
        dismissed.clear()
        gestures.clear()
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
        if (closed || editing) return
        cancel()
        snapshot = null
        retries = 0
        if (mutation) undo = null
        if (undo != null) {
            state("#19754C",R.string.review_undo)
            return
        }
        if (mode() != 2 || pending == null) {
            pending = null
            state()
        }
        if (mode()==2) handler.postDelayed(automatic,300)
    }

    private fun checkText(open: Boolean, all: Boolean, terminal: Boolean = open) {
        if (closed || editing || mode()==0) return
        if (!button.isShown) {
            if (!open) retryInitialRead()
            return
        }
        cancel()
        val ic = connection() ?: run { if (!open) retryInitialRead(); return }
        val doc = ReviewEditor.read(ic)
        if (doc == null) {
            pending = null
            state()
            if (open) message(R.string.review_unavailable) else retryInitialRead()
            return
        }
        if (!open && doc.text.isEmpty() && snapshot == null) retryInitialRead()
        snapshot = doc
        val saved = pending?.takeIf { doc.text.startsWith(it.text,it.offset) &&
            (it.offset+it.text.length == doc.text.length || doc.text.getOrNull(it.offset+it.text.length)?.isWhitespace() == true) }
        val scope = when {
            !open -> ReviewScope.paused(doc)
            !all && doc.start == doc.end && saved != null -> saved
            else -> ReviewScope.of(doc,all,false)
        }
        if (scope == null || scope.text.isBlank()) {
            pending = null
            state()
            if (open) message(R.string.review_none)
            return
        }
        gestures.entries.removeAll { (start,g) -> !doc.text.startsWith(g.word,start) }
        val end = if (terminal && doc.start == doc.end && doc.end == doc.text.length &&
            !doc.text.endsWith('\n')) doc.text.trimEnd().length else -1
        val pass = ReviewPass(end,gestures.toMap())
        if (!open && !terminal && doc.start == doc.end && doc.end == doc.text.length &&
            doc.text.trimEnd().lastOrNull()?.isLetter() == true) {
            handler.postDelayed(finalCheck,1200)
        }
        val ignored = dismissed.toSet()
        val id = revision
        if (open) state("#225CBA", R.string.review_busy)
        task = executor.submit {
            val result = runCatching {
                val m = model ?: context.assets.open("pl_tiny/review.bin").use { PolishReview.load(it,ReviewV5(context.assets.open("pl_tiny/v5.bin"))) }.also { model=it }
                if (open) scope to m.suggest(scope,pass) else m.latest(scope,ignored,pass) ?: (scope to emptyList())
            }.getOrNull()
            handler.post {
                if (closed || id != revision || !button.isShown || ic !== connection()) return@post
                if (ReviewEditor.read(ic) != doc) { changed(true); return@post }
                if (result == null || result.second.isEmpty()) {
                    pending = null
                    state()
                    if (open) message(if (result==null) R.string.review_unavailable else R.string.review_none)
                    return@post
                }
                pending = result.first
                state("#FFB42D",R.string.review_ready)
                if (open) {
                    runCatching {
                        panel.show(top,scope,result.second,{
                            if (dismissed.size >= 24) dismissed.remove(dismissed.first())
                            dismissed.add(scope)
                            if (all) ReviewScope.parts(scope.text).takeLast(24).forEach {
                                if (dismissed.size >= 24) dismissed.remove(dismissed.first())
                                dismissed.add(ReviewScope(scope.offset+it.first, scope.text.substring(it),true))
                            }
                            pending = null
                            panel.dismiss()
                            state()
                        }) { selected ->
                            write(ic,doc,doc.edit(selected),false)
                        }
                    }.onFailure { message(R.string.review_unavailable) }
                }
            }
        }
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

    private fun write(ic: InputConnection, before: ReviewText, after: ReviewText, reverting: Boolean) {
        cancel()
        editing = true
        pending = null
        val id = revision
        state("#225CBA", R.string.review_busy)
        fun finish(error: Int?) {
            editing = false
            if (error != null) {
                undo = null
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
                    gestures.clear()
                    snapshot = observed
                    undo = if (reverting) null else before to after
                    finish(null)
                    updated(ic)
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
