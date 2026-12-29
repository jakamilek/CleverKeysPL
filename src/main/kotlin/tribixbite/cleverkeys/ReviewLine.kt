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
    private var generation = 0

    init {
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

    fun display(value: ReviewText, results: List<ReviewEdit>, prediction: String?) {
        if (root.visibility != View.VISIBLE) return
        if (doc != value) {
            active = null
            top.removeView(alternatives)
        }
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
        val id = ++generation
        val out = SpannableStringBuilder()
        var at = 0
        var target = 0
        val caret = item.end.coerceIn(0,item.text.length)
        fun appendTo(end: Int) {
            if (caret in at..end) target = out.length+caret-at
            out.append(item.text,at,end)
            at = end
        }
        fun link(text: String, tint: Int, chosen: Boolean, ghost: Boolean, run: () -> Unit) {
            val from = out.length
            out.append(text)
            out.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { if (id == generation) run() }
                override fun updateDrawState(ds: TextPaint) {
                    ds.color = tint
                    ds.isUnderlineText = !ghost
                    ds.isFakeBoldText = true
                    if (chosen || ghost) ds.bgColor = (tint and 0xffffff) or 0x30000000
                }
            },from,out.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        for (e in edits) {
            if (e.start < at || !ReviewOps.valid(item,e)) continue
            appendTo(e.start)
            val shown = if (e.old.isEmpty()) "\u2009"+e.replacement+"\u2009" else e.old
            link(shown,color(e),e==active,false) { tap(e) }
            at += e.old.length
            if (caret in e.start..at) target = out.length
        }
        appendTo(item.text.length)
        continuation?.let { word ->
            out.append("  ")
            link(ctx.getString(R.string.pl_line_next,word),green,false,true) { next(word) }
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
