package tribixbite.cleverkeys

internal object ReviewOps {
    fun isWord(e: ReviewEdit) = e.kind == ReviewKind.SPELLING || e.kind == ReviewKind.ALTERNATIVE

    fun phrase(e: ReviewEdit) = e.kind == ReviewKind.ALTERNATIVE && e.previewOnly &&
        (!e.old.all(Char::isLetter) || !e.replacement.all(Char::isLetter))

    private fun phrasePart(s: String) = s.length in 1..48 && s.first().isLetterOrDigit() &&
        s.last() != ' ' && "  " !in s && s.all { it.isLetterOrDigit() || it in " .,/°" }

    // Preserve the live swipe strip only for a verified punctuation change
    // strictly before the same complete token at the end of the editor.
    fun keepsSwipe(before: ReviewText, after: ReviewText, word: String): Boolean {
        if (word.isEmpty() || !word.all(Char::isLetter) || before.text == after.text) return false
        val suffix = if (before.text.endsWith(' ')) "$word " else word
        fun anchored(doc: ReviewText): Boolean {
            val at = doc.text.length-suffix.length
            return doc.start == doc.end && doc.end == doc.text.length && at > 0 &&
                doc.text.endsWith(suffix) && doc.text[at-1].isWhitespace()
        }
        if (!anchored(before) || !anchored(after)) return false
        return before.text.replace(",","") == after.text.replace(",","")
    }

    // Visual ranges only. The editable span and gesture hit boxes stay exact.
    fun highlight(text: CharSequence, from: Int, end: Int, kind: ReviewKind): IntRange {
        require(from in 0..end && end <= text.length)
        if (kind != ReviewKind.COMMA && kind != ReviewKind.DELETE && kind != ReviewKind.TERMINAL && kind != ReviewKind.ABBREVIATION) return from until end
        fun space(c: Char) = c == ' ' || c == '\t' || c == '\u2009' ||
            c == '\u00a0' || c == '\u202f'
        var a = from
        var b = end
        while (a > 0 && space(text[a-1])) a--
        while (b < text.length && space(text[b])) b++
        if (a > 0 && text[a-1].isLetter()) a--
        if (b < text.length && text[b].isLetter()) b++
        return a until b
    }

    fun valid(doc: ReviewText, edit: ReviewEdit): Boolean {
        if (edit.start !in 0..doc.text.length || !doc.text.startsWith(edit.old,edit.start)) return false
        if (edit.kind == ReviewKind.ABBREVIATION) {
            return ((edit.old.isEmpty() && edit.replacement == ".") ||
                (edit.old == "." && edit.replacement.isEmpty())) &&
                doc.text.getOrNull(edit.start+edit.old.length) in listOf(')',']') &&
                PolishKeys.closesList(doc.text.substring(maxOf(0,edit.start-12),edit.start))
        }
        if (edit.kind == ReviewKind.TERMINAL) {
            val after = doc.text.getOrNull(edit.start+1)
            return ((edit.old == "." && edit.replacement == "?") ||
                (edit.old == "?" && edit.replacement == ".")) &&
                doc.text.getOrNull(edit.start-1)?.isLetter() == true &&
                (after == null || after.isWhitespace())
        }
        if (phrase(edit)) {
            val end = edit.start+edit.old.length
            return phrasePart(edit.old) && phrasePart(edit.replacement) &&
                doc.text.getOrNull(edit.start-1)?.isLetterOrDigit() != true &&
                doc.text.getOrNull(end)?.isLetterOrDigit() != true
        }
        if (!isWord(edit)) return true
        val end = edit.start+edit.old.length
        return edit.old.isNotEmpty() && doc.text.getOrNull(edit.start-1)?.isLetter() != true &&
            doc.text.getOrNull(end)?.isLetter() != true
    }

    fun replace(doc: ReviewText, edit: ReviewEdit, value: String, typing: Boolean): ReviewText? {
        if (!valid(doc,edit) || value.length > 48) return null
        if (phrase(edit)) {
            if (typing || value != edit.replacement) return null
        } else if (isWord(edit) && !value.all(Char::isLetter)) return null
        if (edit.kind == ReviewKind.TERMINAL && value != edit.replacement) return null
        val result = doc.edit(listOf(edit.copy(replacement=value)))
        if (result.text.length > ReviewScope.MAX) return null
        val caret = edit.start+value.length
        return if (typing) ReviewText(result.text,caret,caret) else result
    }

    fun mayAppend(doc: ReviewText) = doc.text.isNotBlank() && doc.start == doc.text.length &&
        doc.end == doc.start && !doc.text.endsWith('\n') && doc.text.trimEnd().lastOrNull()?.isLetter() == true

    fun append(doc: ReviewText, word: String): ReviewText? {
        if (!mayAppend(doc) || word.length !in 1..48 || !word.all(Char::isLetter)) return null
        val text = doc.text + (if (doc.text.last().isWhitespace()) "" else " ") + word
        if (text.length > ReviewScope.MAX) return null
        return ReviewText(text,text.length,text.length)
    }

    // A numbered button owns one verified set of suggestions. Keep offsets
    // absolute and show every affected sentence, including intervening text.
    fun markedScope(doc: ReviewText, snapshot: ReviewText?, edits: List<ReviewEdit>): ReviewScope? {
        if (doc != snapshot || doc.start != doc.end || edits.isEmpty() ||
            edits.any { !valid(doc,it) }) return null
        val first = edits.minOf { it.start }
        val last = edits.maxOf { it.start + maxOf(1,it.old.length) - 1 }
        val parts = ReviewScope.parts(doc.text)
        val start = parts.firstOrNull { first in it }?.first ?: return null
        val end = parts.lastOrNull { last in it }?.last ?: return null
        return ReviewScope(start,doc.text.substring(start,end+1),true)
    }

    fun inside(scope: ReviewScope, e: ReviewEdit): Boolean =
        e.start >= scope.offset && e.start+e.old.length <= scope.offset+scope.text.length
}
