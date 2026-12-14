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
    dark: Boolean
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
    private var checkedClean: ReviewScope? = null
    private var pending: ReviewScope? = null
    private val dismissed = LinkedHashSet<ReviewScope>()
    private val automatic = Runnable { checkText(false,false) }
    private val width = (48*context.resources.displayMetrics.density).toInt()
    private val idle = if (dark) "#384252" else "#586477"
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
        button.background = GradientDrawable().apply {
            cornerRadius = width*.24f
            setColor(Color.parseColor(hex))
        }
    }
    private fun message(id: Int) = Toast.makeText(context,id,Toast.LENGTH_SHORT).show()
    private val layout = View.OnLayoutChangeListener { _,_,_,_,_,_,_,_,_ -> sync() }
    private val attach = object: View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) { sync() }
        override fun onViewDetachedFromWindow(v: View) { button.visibility = View.GONE; cancel() }
    }
    init {
        val m = (4*context.resources.displayMetrics.density).toInt()
        top.addView(button,FrameLayout.LayoutParams(width-2*m,-1,Gravity.LEFT).apply {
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
        button.visibility = if (visible) View.VISIBLE else View.GONE
        val lp = strip.layoutParams as? FrameLayout.LayoutParams ?: return
        val margin = if (visible) width else 0
        if (lp.leftMargin != margin) {
            lp.leftMargin = margin
            strip.layoutParams = lp
        }
        if (!visible) cancel()
    }

    private fun cancel() {
        revision++
        handler.removeCallbacksAndMessages(null)
        task?.cancel(true)
        task = null
        panel.dismiss()
    }

    fun close() {
        closed = true
        cancel()
        dismissed.clear()
        checkedClean = null
        pending = null
        undo = null
        strip.removeOnLayoutChangeListener(layout)
        strip.removeOnAttachStateChangeListener(attach)
        top.removeView(button)
        (strip.layoutParams as? FrameLayout.LayoutParams)?.let {
            it.leftMargin = 0
            strip.layoutParams = it
        }
    }

    fun changed(mutation: Boolean) {
        if (closed || editing) return
        cancel()
        if (mutation) undo = null
        if (undo != null) {
            state("#19754C",R.string.review_undo)
            return
        }
        if (pending == null) state()
        if (mode()==2) handler.postDelayed(automatic,350)
    }

    private fun checkText(open: Boolean, all: Boolean) {
        if (closed || !button.isShown || mode()==0) return
        cancel()
        val ic = connection() ?: return
        val doc = ReviewEditor.read(ic)
        if (doc == null) {
            state()
            if (open) message(R.string.review_unavailable)
            return
        }
        val saved = pending?.takeIf { doc.text.startsWith(it.text,it.offset) }
        val scope = if (!all && doc.start == doc.end && saved != null && open) saved
            else ReviewScope.of(doc,all,!open)
        if (scope == null || scope.text.isBlank() || (!open && (scope in dismissed || scope == checkedClean))) {
            pending = null
            state()
            if (open) message(R.string.review_none)
            return
        }
        if (!open && saved == scope) {
            state("#A44A0B",R.string.review_ready)
            return
        }
        val id = revision
        state("#225CBA", R.string.review_busy)
        task = executor.submit {
            val result = runCatching {
                val m = model ?: context.assets.open("pl_tiny/review.bin").use { PolishReview.load(it) }.also { model=it }
                m.suggest(scope)
            }.getOrNull()
            handler.post {
                if (closed || id != revision || !button.isShown || ic !== connection()) return@post
                if (ReviewEditor.read(ic) != doc) { state(); return@post }
                if (result.isNullOrEmpty()) {
                    if (result != null) checkedClean = scope
                    pending = null
                    state()
                    if (open) message(if (result==null) R.string.review_unavailable else R.string.review_none)
                    return@post
                }
                pending = scope
                state("#A44A0B",R.string.review_ready)
                if (open) {
                    runCatching {
                        panel.show(top,scope,result,{
                            if (dismissed.size >= 24) dismissed.remove(dismissed.first())
                            dismissed.add(scope)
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
        try {
            if (ic !== connection() || !ReviewEditor.apply(ic,before,after)) {
                message(R.string.review_stale)
                return
            }
            updated(ic)
            undo = if (reverting) null else before to after
        } finally {
            editing = false
            if (undo != null) state("#19754C",R.string.review_undo) else state()
        }
    }
}
