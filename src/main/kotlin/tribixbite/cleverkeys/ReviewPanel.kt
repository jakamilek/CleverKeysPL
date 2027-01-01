package tribixbite.cleverkeys

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.UnderlineSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*

internal class ReviewPanel(private val ctx: Context, private val dark: Boolean) {
    private val ink = Color.parseColor(if (dark) "#F0F2F9" else "#202737")
    private val paper = Color.parseColor(if (dark) "#202329" else "#FFFFFF")
    private val accent = Color.parseColor(if (dark) "#A9CBFF" else "#174E99")
    private val muted = Color.parseColor(if (dark) "#B9BEC8" else "#535C6B")
    private fun color(kind: ReviewKind) = Color.parseColor(when (kind) {
        ReviewKind.SPELLING -> if (dark) "#FF8391" else "#B71736"
        ReviewKind.ALTERNATIVE -> if (dark) "#FFB669" else "#A44200"
        else -> if (dark) "#8EBFFF" else "#1558B1"
    })
    private fun dp(n: Int) = (n * ctx.resources.displayMetrics.density).toInt()
    private fun label(id: Int, action: (() -> Unit)? = null) = TextView(ctx).apply {
        setText(id)
        textSize = 14f
        setTextColor(if (action == null) ink else accent)
        gravity = Gravity.CENTER
        setPadding(dp(6),dp(4),dp(6),dp(4))
        minHeight = dp(42)
        if (action != null) {
            setTypeface(typeface, Typeface.BOLD)
            setOnClickListener { action() }
        }
    }

    private var window: PopupWindow? = null
    fun dismiss() { window?.dismiss(); window = null }
    fun show(anchor: View, scope: ReviewScope, edits: List<ReviewEdit>,
             reject: () -> Unit, apply: (List<ReviewEdit>) -> Unit) {
        dismiss()
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val width = anchor.width - dp(16)
        val height = minOf(dp(315), loc[1] - dp(38))
        check(width > 0 && height >= dp(132) && anchor.isAttachedToWindow)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(paper)
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1),Color.parseColor(if (dark) "#505768" else "#CED6E2"))
            }
            setPadding(dp(8),dp(2),dp(8),dp(2))
        }
        val header = LinearLayout(ctx)
        val title = label(R.string.review_title).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTypeface(typeface, Typeface.BOLD)
        }
        header.addView(title, LinearLayout.LayoutParams(0,-2,1f))
        header.addView(label(R.string.review_close) { dismiss() })
        root.addView(header)
        val body = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val preview = TextView(ctx).apply {
            textSize = 18f
            setTextColor(ink)
            setLineSpacing(dp(4).toFloat(), 1f)
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(dp(8),dp(4),dp(8),dp(8))
        }
        body.addView(preview)
        val hint = label(R.string.review_hint).apply {
            setTextColor(muted)
            textSize = 13f
        }
        body.addView(hint)
        val scroll = ScrollView(ctx).apply { addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1,0,1f))
        val active = edits.filterNot { it.previewOnly }.toMutableSet()
        val footer = LinearLayout(ctx)
        val accept = label(R.string.review_apply) { if (active.isNotEmpty()) apply(edits.filter { it in active }) }
        footer.addView(label(R.string.review_reject, reject), LinearLayout.LayoutParams(0,-2,1f))
        footer.addView(accept, LinearLayout.LayoutParams(0,-2,1.5f))
        root.addView(footer)
        val toggles = ArrayList<CheckBox>()
        val groups = edits.filter { it.groupAt >= 0 }.groupBy { it.groupAt }
            .filterValues { it.size > 1 }
        val headers = mutableMapOf<Int,TextView>()
        fun redraw() {
            for ((key,header) in headers) {
                val members = groups.getValue(key)
                val selected = members.count { it in active }
                val from = members.first().start - scope.offset
                val to = members.last().let { it.start+it.old.length-scope.offset }
                val original = scope.text.substring(from,to)
                val target = ReviewText(original,0,0).edit(members.map {
                    it.copy(start=it.start-from-scope.offset)
                }).text
                header.text = "$selected/${members.size}  " + ctx.getString(R.string.review_pair,original,target)
            }
            val value = SpannableStringBuilder()
            val fills = ArrayList<Pair<IntRange,ReviewEdit>>()
            var at = 0
            for ((i,e) in edits.withIndex()) {
                val pos = e.start - scope.offset
                value.append(scope.text.substring(at,pos))
                val from = value.length
                val on = e in active
                value.append(if (!on || e.kind == ReviewKind.DELETE) e.old else e.replacement)
                if (on && value.length > from) {
                    fills.add((from until value.length) to e)
                    fun mark(span: Any) = value.setSpan(span,from,value.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    mark(object: ClickableSpan() {
                        override fun onClick(widget: View) { toggles[i].toggle() }
                        override fun updateDrawState(ds: android.text.TextPaint) { ds.color = ink }
                    })
                    mark(StyleSpan(Typeface.BOLD))
                    if (e.kind == ReviewKind.DELETE) mark(StrikethroughSpan()) else mark(UnderlineSpan())
                }
                at = pos + e.old.length
            }
            value.append(scope.text.substring(at))
            for ((range,e) in fills) {
                val area = ReviewOps.highlight(value,range.first,range.last+1,e.kind)
                val tint = (color(e.kind) and 0xffffff) or if (dark) 0x38000000 else 0x24000000
                value.setSpan(android.text.style.BackgroundColorSpan(tint),area.first,area.last+1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            for ((range,e) in fills) {
                val tint = (color(e.kind) and 0xffffff) or if (dark) 0x59000000 else 0x3e000000
                value.setSpan(android.text.style.BackgroundColorSpan(tint),range.first,range.last+1,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            preview.text = value
            accept.isEnabled = active.isNotEmpty()
            accept.alpha = if (accept.isEnabled) 1f else .45f
            accept.text = ctx.getString(R.string.review_count,active.size,edits.size)
        }
        for (e in edits) {
            val members = groups[e.groupAt]
            if (members != null && e == members.first()) {
                val headerButton = Button(ctx).apply {
                    isAllCaps = false
                    textSize = 14f
                    minHeight = dp(44)
                    setOnClickListener {
                        val on = members.any { it !in active }
                        for (member in members) toggles[edits.indexOf(member)].isChecked = on
                    }
                }
                headers[e.groupAt] = headerButton
                body.addView(headerButton)
            }
            val pos = e.start - scope.offset
            val fragment = scope.text.substring(maxOf(0,pos-14),pos)
            val after = scope.text.substring(pos+e.old.length).take(14)
            val line = CheckBox(ctx).apply {
                setTextColor(color(e.kind))
                textSize = 15f
                minHeight = dp(44)
                isChecked = e in active
                text = ctx.getString(R.string.review_pair,fragment+e.old+after,fragment+e.replacement+after)
                setOnCheckedChangeListener { _, on ->
                    if (on) active.add(e) else active.remove(e)
                    redraw()
                }
            }
            toggles.add(line)
            body.addView(line)
        }
        redraw()
        window = PopupWindow(root,width,height,false).apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            isTouchable = true
            isOutsideTouchable = true
            inputMethodMode = PopupWindow.INPUT_METHOD_NOT_NEEDED
            elevation = dp(8).toFloat()
            if (android.os.Build.VERSION.SDK_INT >= 29) setTouchModal(false)
            showAsDropDown(anchor,dp(8),-height-anchor.height-dp(6),Gravity.LEFT)
        }
    }
}
