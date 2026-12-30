package tribixbite.cleverkeys

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** A sibling above the original suggestion pane. Never resize individual keys. */
internal class ReviewLine(
    private val top: FrameLayout,
    private val dark: Boolean,
    private val hold: (ReviewEdit) -> Unit,
    private val tap: (ReviewEdit) -> Unit,
    private val choose: (ReviewEdit,String) -> Unit,
    private val skip: (ReviewEdit) -> Unit,
    private val next: (String) -> Unit
) {
    private val ctx = top.context
    private fun dp(i: Int) = (i*ctx.resources.displayMetrics.density+0.5f).toInt()
    private fun tone(a: String,b: String) = Color.parseColor(if (dark) a else b)
    private val paper = tone("#29243D","#F2F1FA")
    private val ink = tone("#F8F5FF","#241E39")
    private val green = tone("#89F2CD","#00694D")
    private fun color(e: ReviewEdit) = when (e.kind) {
        ReviewKind.SPELLING -> tone("#FF8391","#B71736")
        ReviewKind.ALTERNATIVE -> tone("#FFB669","#A44200")
        else -> tone("#8EBFFF","#1558B1")
    }
    private val root = LinearLayout(ctx).apply {
        gravity = Gravity.CENTER_VERTICAL
        visibility = View.GONE
        setBackgroundColor(paper)
    }
    private val line = TextView(ctx).apply {
        textSize = 17f
        setTextColor(ink)
        setPadding(dp(10),dp(5),dp(10),dp(5))
        gravity = Gravity.CENTER_VERTICAL
        setLineSpacing(dp(7).toFloat(),1f)
        movementMethod = LinkMovementMethod.getInstance()
        highlightColor = Color.TRANSPARENT
        isFocusable = false
        isFocusableInTouchMode = false
    }
    private val horizontal = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
    private val vertical = ScrollView(ctx)
    private val expand = TextView(ctx).apply {
        gravity = Gravity.CENTER
        textSize = 20f
        setTextColor(ink)
    }
    private val alternatives = LinearLayout(ctx).apply { setBackgroundColor(paper); isClickable = true }
    private var expanded = false
    private var active: ReviewEdit? = null
    private var edits = emptyList<ReviewEdit>()
    private var doc: ReviewText? = null
    private var continuation: String? = null
    private val plain = Regex("""(?<!\p{L})\p{L}{1,48}(?!\p{L})""")
    private var generation = 0
    private var history = emptyMap<ReviewEdit,Boolean>()
    private val targets = ArrayList<Triple<IntRange,ReviewEdit?,()->Unit>>()
    private var press: Runnable? = null
    private var fingerDown = false
    val visible get() = root.isShown
    val touching get() = fingerDown
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    private fun cancelPress() {
        press?.let { line.removeCallbacks(it) }
        press = null
        fingerDown = false
    }

    // Resolve against rendered UTF-16 offsets including punctuation placeholders.
    // The parent scroll view must still be able to intercept a drag.
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun installTouch() {
        var x = 0f
        var y = 0f
        var click: (() -> Unit)? = null
        line.setOnTouchListener { _,event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelPress()
                    x = event.x
                    y = event.y
                    val layout = line.layout ?: return@setOnTouchListener false
                    val localX = x-line.totalPaddingLeft+line.scrollX
                    val localY = y-line.totalPaddingTop+line.scrollY
                    val row = layout.getLineForVertical(localY.toInt())
                    val pos = if (localX < layout.getLineLeft(row) || localX >= layout.getLineRight(row)) -1
                        else layout.getOffsetForHorizontal(row,localX).let {
                            if (it > layout.getLineStart(row) && layout.getPrimaryHorizontal(it)>localX) it-1 else it
                        }
                    val hit = targets.firstOrNull { pos in it.first }
                    fingerDown = true
                    click = hit?.third ?: { tapCancel?.invoke(); Unit }
                    val edit = hit?.second
                    if (edit != null) {
                        val task = Runnable {
                            click = null
                            line.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                            hold(edit)
                        }
                        press = task
                        line.postDelayed(task,ViewConfiguration.getLongPressTimeout().toLong())
                    }
                }
                MotionEvent.ACTION_MOVE -> if (kotlin.math.abs(x-event.x)>slop || kotlin.math.abs(y-event.y)>slop) {
                    cancelPress()
                    click = null
                }
                MotionEvent.ACTION_UP -> {
                    val run = if (fingerDown) click else null
                    cancelPress()
                    click = null
                    run?.invoke()
                }
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN -> {
                    cancelPress()
                    click = null
                }
            }
            true
        }
    }

    init {
        installTouch()
        root.addView(expand,LinearLayout.LayoutParams(dp(44),dp(44)))
        expand.setOnClickListener { expanded = !expanded; layoutLine(); draw() }
        layoutLine()
    }

    private fun layoutLine() {
        (line.parent as? ViewGroup)?.removeView(line)
        root.removeView(horizontal)
        root.removeView(vertical)
        val height = dp(if (expanded) 100 else 44)
        line.setHorizontallyScrolling(!expanded)
        line.maxLines = if (expanded) Int.MAX_VALUE else 1
        val container: FrameLayout = if (expanded) vertical else horizontal
        container.addView(line,FrameLayout.LayoutParams(if (expanded) -1 else -2,if (expanded) -2 else height))
        root.addView(container,0,LinearLayout.LayoutParams(0,height,1f))
        expand.setText(if (expanded) R.string.pl_line_less else R.string.pl_line_more)
        expand.contentDescription = ctx.getString(if (expanded) R.string.pl_line_collapse else R.string.pl_line_expand)
    }

    fun show(visible: Boolean) {
        val parent = top.parent as? LinearLayout
        if (visible && parent != null && root.parent == null)
            parent.addView(root,parent.indexOfChild(top),LinearLayout.LayoutParams(-1,-2))
        root.visibility = if (visible && parent != null) View.VISIBLE else View.GONE
        if (!visible) reset()
    }

    fun reset() {
        cancelPress()
        targets.clear()
        history = emptyMap()
        generation++
        doc = null
        edits = emptyList()
        continuation = null
        active = null
        top.removeView(alternatives)
        alternatives.removeAllViews()
        line.text = null
    }

    fun close() {
        reset()
        (root.parent as? ViewGroup)?.removeView(root)
    }

    fun display(value: ReviewText, results: List<ReviewEdit>, prediction: String?, tracked: Map<ReviewEdit,Boolean>) {
        if (root.visibility != View.VISIBLE) return
        if (doc != value) {
            active = null
            top.removeView(alternatives)
        }
        history = tracked
        doc = value
        edits = results
        continuation = prediction
        draw()
    }

    fun select(edit: ReviewEdit?, extra: List<String> = emptyList()) {
        active = edit
        top.removeView(alternatives)
        alternatives.removeAllViews()
        if (edit != null) {
            val scroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val row = LinearLayout(ctx)
            scroll.addView(row,FrameLayout.LayoutParams(-2,-1))
            alternatives.addView(scroll,LinearLayout.LayoutParams(0,-1,1f))
            fun action(parent: LinearLayout, label: String, primary: Boolean = false, run: () -> Unit) {
                val chip = TextView(ctx).apply {
                    text = label
                    textSize = 16f
                    setTextColor(if (primary) paper else ink)
                    gravity = Gravity.CENTER
                    minWidth = dp(42)
                    setPadding(dp(12),0,dp(12),0)
                    if (primary) {
                        setTypeface(typeface,Typeface.BOLD)
                        background = GradientDrawable().apply {
                            cornerRadius = dp(9).toFloat()
                            setColor(color(edit))
                        }
                    }
                    setOnClickListener { if (active == edit) run() }
                }
                parent.addView(chip,LinearLayout.LayoutParams(-2,-1).apply { setMargins(dp(2),dp(3),dp(2),dp(3)) })
            }
            val label = when {
                edit.replacement.isEmpty() -> ctx.getString(R.string.pl_line_delete,edit.old)
                else -> ctx.getString(R.string.pl_line_accept,edit.replacement)
            }
            action(row,label,true) { choose(edit,edit.replacement) }
            for (word in (edit.choices+extra).distinct().filter { it != edit.replacement && it != edit.old }.take(5))
                action(row,word) { choose(edit,word) }
            action(row,ctx.getString(R.string.pl_line_skip)) { skip(edit) }
            action(alternatives,ctx.getString(R.string.pl_line_cancel)) { tapCancel?.invoke() }
            alternatives.getChildAt(1).contentDescription = ctx.getString(R.string.pl_line_cancel_desc)
            top.addView(alternatives,FrameLayout.LayoutParams(-1,-1))
        }
        if (extra.isEmpty()) draw(true)
    }
    var tapCancel: (() -> Unit)? = null

    private fun draw(stay: Boolean = false) {
        val item = doc ?: return
        cancelPress()
        targets.clear()
        val id = ++generation
        val out = SpannableStringBuilder()
        var at = 0
        var target = 0
        val caret = item.end.coerceIn(0,item.text.length)
        val fills = ArrayList<Triple<IntRange,ReviewEdit,Int>>()
        fun link(text: String, tint: Int, ghost: Boolean, edit: ReviewEdit? = null, run: () -> Unit) {
            val from = out.length
            out.append(text)
            targets.add(Triple(from until out.length,edit,run))
            if (edit != null) fills.add(Triple(from until out.length,edit,tint))
            out.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { if (id == generation) run() }
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = if (ghost) tint else ink
                    ds.isUnderlineText = !ghost
                    ds.isFakeBoldText = true
                    if (ghost) ds.bgColor = (tint and 0xffffff) or 0x30000000
                }
            },from,out.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        fun appendTo(end: Int) {
            if (caret in at..end) target = out.length+caret-at
            val offset = out.length-at
            out.append(item.text,at,end)
            if (end > at) {
                for (match in plain.findAll(item.text.substring(at,end))) {
                    val start = at+match.range.first
                    val word = match.value
                    val e = ReviewEdit(start,word,word,ReviewKind.SPELLING)
                    val from = offset+start
                    targets.add(Triple(from until from+word.length,e,{ tapCancel?.invoke(); Unit }))
                    if (active == e) out.setSpan(android.text.style.BackgroundColorSpan(
                        (ink and 0xffffff) or 0x30000000),from,from+word.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            at = end
        }
        for (e in edits) {
            if (e.start < at || !ReviewOps.valid(item,e)) continue
            appendTo(e.start)
            val shown = when {
                e.kind == ReviewKind.DELETE && e.previewOnly && history[e] == null -> ", → ∅"
                (e.kind == ReviewKind.TERMINAL || ReviewOps.isWord(e) ||
                    e.kind == ReviewKind.COMMA && e.old.isNotEmpty() && e.replacement.isNotEmpty()) &&
                    history[e] == null ->
                    ctx.getString(R.string.review_pair,e.old,e.replacement)
                e.old.isEmpty() -> "\u2009"+e.replacement+"\u2009"
                else -> e.old
            }
            val tint = when (history[e]) {
                true -> tone("#8EBFFF","#1558B1")
                false -> tone("#D5B6FF","#6B3198")
                null -> if (e.kind == ReviewKind.TERMINAL) tone("#FFCC80","#914400") else color(e)
            }
            val label = if (!ReviewOps.isWord(e) && e.old.isNotEmpty()) " "+shown+" " else shown
            link(label,tint,false,e) { tap(e) }
            at += e.old.length
            if (caret in e.start..at) target = out.length
        }
        appendTo(item.text.length)
        // Fill before appending the green prediction. Paint the core last so
        // a neighbouring correction keeps its own colour under its first letter.
        fun fill(range: IntRange, tint: Int, alpha: Int) {
            if (range.isEmpty()) return
            val color = (tint and 0xffffff) or (alpha shl 24)
            out.setSpan(android.text.style.BackgroundColorSpan(color),range.first,
                range.last+1,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for ((range,e,tint) in fills) {
            val halo = ReviewOps.highlight(out,range.first,range.last+1,e.kind)
            if (halo != range) fill(halo,tint,if (dark) 64 else 45)
        }
        for ((range,e,tint) in fills) {
            fill(range,tint,if (e == active) (if (dark) 127 else 92) else (if (dark) 89 else 62))
        }
        continuation?.let { word ->
            out.append("  ")
            link(ctx.getString(R.string.pl_line_next,word),green,true) { next(word) }
        }
        if (!expanded) for (i in out.indices) if (out[i]=='\n' || out[i]=='\r') out.replace(i,i+1," ")
        val oldX = horizontal.scrollX
        val oldY = vertical.scrollY
        line.text = out
        line.post {
            if (id == generation) {
                val layout = line.layout ?: return@post
                val offset = target.coerceIn(0,line.length())
                if (expanded) {
                    val y = if (stay) oldY else layout.getLineTop(layout.getLineForOffset(offset))-dp(32)
                    vertical.scrollTo(0,maxOf(0,y))
                } else {
                    val x = when {
                        stay -> oldX
                        caret == item.text.length -> line.width
                        else -> layout.getPrimaryHorizontal(offset).toInt()-horizontal.width/2
                    }
                    horizontal.scrollTo(maxOf(0,x),0)
                }
            }
        }
    }
}
