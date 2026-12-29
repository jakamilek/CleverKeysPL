package tribixbite.cleverkeys

internal object ReviewOps {
    fun isWord(e: ReviewEdit) = e.kind == ReviewKind.SPELLING || e.kind == ReviewKind.ALTERNATIVE

    fun valid(doc: ReviewText, edit: ReviewEdit): Boolean {
        if (edit.start !in 0..doc.text.length || !doc.text.startsWith(edit.old,edit.start)) return false
        if (edit.kind == ReviewKind.TERMINAL) {
            val after = doc.text.getOrNull(edit.start+1)
            return ((edit.old == "." && edit.replacement == "?") ||
                (edit.old == "?" && edit.replacement == ".")) &&
                doc.text.getOrNull(edit.start-1)?.isLetter() == true &&
                (after == null || after.isWhitespace())
        }
        if (!isWord(edit)) return true
        val end = edit.start+edit.old.length
        return edit.old.isNotEmpty() && doc.text.getOrNull(edit.start-1)?.isLetter() != true &&
            doc.text.getOrNull(end)?.isLetter() != true
    }

    fun replace(doc: ReviewText, edit: ReviewEdit, value: String, typing: Boolean): ReviewText? {
        if (!valid(doc,edit) || value.length > 48 || (isWord(edit) && !value.all(Char::isLetter))) return null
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

    fun inside(scope: ReviewScope, e: ReviewEdit): Boolean =
        e.start >= scope.offset && e.start+e.old.length <= scope.offset+scope.text.length
}
