package tribixbite.cleverkeys

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

internal object ReviewEditor {
    fun read(ic: InputConnection): ReviewText? = runCatching {
        val x = ic.getExtractedText(ExtractedTextRequest().apply {
            hintMaxChars = ReviewScope.MAX + 1
        }, 0) ?: return null
        val s = x.text ?: return null
        if (x.startOffset != 0 || x.partialStartOffset > 0 || s.length > ReviewScope.MAX ||
            x.selectionStart !in 0..s.length || x.selectionEnd !in 0..s.length) return null
        ReviewText(s.toString(), x.selectionStart, x.selectionEnd)
    }.getOrNull()

    /** Confirm the exact affected span. Never fall back to deleting surrounding text. */
    fun apply(ic: InputConnection, old: ReviewText, new: ReviewText): Boolean = runCatching {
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
        written && read(ic)?.text == new.text
    }.getOrDefault(false)
}
