package tribixbite.cleverkeys

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

internal object ReviewEditor {
    fun read(ic: InputConnection): ReviewText? = extract(ic,false)?.first

    private fun extract(ic: InputConnection, styled: Boolean): Pair<ReviewText,CharSequence>? = runCatching {
        val x = ic.getExtractedText(ExtractedTextRequest().apply {
            if (styled) flags = InputConnection.GET_TEXT_WITH_STYLES
            hintMaxChars = ReviewScope.MAX + 1
        }, 0) ?: return null
        val s = x.text ?: return null
        if (x.startOffset != 0 || x.partialStartOffset > 0 || (x.partialStartOffset == 0 && x.partialEndOffset > 0) || s.length > ReviewScope.MAX ||
            x.selectionStart !in 0..s.length || x.selectionEnd !in 0..s.length) return null
        ReviewText(s.toString(), x.selectionStart, x.selectionEnd) to s
    }.getOrNull()

    // The editor may buffer selection changes until the batch ends. On API 34+
    // send the actual range, including an empty range for a pure insertion.
    data class Range(val from: Int, val to: Int, val value: String)
    fun range(old: String, new: String): Range {
        val start = old.commonPrefixWith(new).length
        val tail = old.substring(start).commonSuffixWith(new.substring(start)).length
        return Range(start, old.length-tail, new.substring(start,new.length-tail))
    }

    fun submit(ic: InputConnection, old: ReviewText, new: ReviewText): Boolean = runCatching {
        if (new.text.length > ReviewScope.MAX || old.text == new.text) return false
        if (android.os.Build.VERSION.SDK_INT < 34) return legacy(ic,old,new)
        val (current, styled) = extract(ic,true) ?: return false
        if (current != old) return false
        val edit = range(old.text,new.text)
        if (edit.from < edit.to && styled is android.text.Spanned &&
            styled.getSpans(edit.from,edit.to,android.text.style.CharacterStyle::class.java)
                .any { it !is android.text.style.SuggestionSpan }) return false
        replace(ic,edit,new)
    }.getOrDefault(false)

    @android.annotation.TargetApi(34)
    fun replace(ic: InputConnection, edit: Range, new: ReviewText): Boolean {
        ic.beginBatchEdit()
        try {
            if (!ic.replaceText(edit.from,edit.to,edit.value,1,null)) return false
            ic.setSelection(new.start,new.end)
            return true
        } finally {
            ic.endBatchEdit()
        }
    }

    enum class Status { APPLIED, WAIT, CONFLICT }
    fun status(old: ReviewText, new: ReviewText, observed: ReviewText?): Status = when (observed?.text) {
        new.text -> Status.APPLIED
        null, old.text -> Status.WAIT
        else -> Status.CONFLICT
    }

    /** Confirm the exact affected span. Never fall back to deleting surrounding text. */
    private fun legacy(ic: InputConnection, old: ReviewText, new: ReviewText): Boolean = runCatching {
        if (new.text.length > ReviewScope.MAX || old.text == new.text || read(ic) != old) return false
        var left = old.text.commonPrefixWith(new.text).length
        val tail = old.text.substring(left).commonSuffixWith(new.text.substring(left)).length
        val end = old.text.length - tail
        // Include a neighbouring character for insertion, so the selected text can be verified.
        if (left == end && left > 0) {
            left--
            if (old.text[left].isLowSurrogate() && left > 0) left--
        }
        if (left == end) return false
        val replacement = new.text.substring(left, new.text.length - tail)
        ic.beginBatchEdit()
        var written = false
        var moved = false
        try {
            // A composing span would take precedence over our verified selection.
            if (!ic.finishComposingText() || read(ic) != old) return false
            if (!ic.setSelection(left, end)) return false
            moved = true
            val selected = ic.getSelectedText(InputConnection.GET_TEXT_WITH_STYLES) ?: return false
            if (selected.toString() != old.text.substring(left, end)) return false
            if (selected is android.text.Spanned &&
                selected.getSpans(0, selected.length, android.text.style.CharacterStyle::class.java)
                    .any { it !is android.text.style.SuggestionSpan }) return false
            val now = read(ic) ?: return false
            if (now.text != old.text || now.start != left || now.end != end) return false
            written = ic.commitText(replacement, 1)
            if (written) ic.setSelection(new.start, new.end)
        } finally {
            if (moved && !written) ic.setSelection(old.start, old.end)
            ic.endBatchEdit()
        }
        written
    }.getOrDefault(false)
}
