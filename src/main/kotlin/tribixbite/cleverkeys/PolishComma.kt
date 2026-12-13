package tribixbite.cleverkeys

import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection

/** Never delete a preceding word. Replace only the single trailing space,
 * or insert directly at the end of the field. No fallback after an ambiguous commit. */
internal object PolishComma {
    data class Undo(val connection: InputConnection, val position: Int, val suffix: String)
    data class Result(val accepted: Boolean, val delta: Int, val undo: Undo?)

    private fun caret(ic: InputConnection, request: ExtractedTextRequest): Int {
        val et = ic.getExtractedText(request, 0) ?: return -1
        if (et.selectionStart < 0 || et.selectionStart != et.selectionEnd) return -1
        return et.startOffset + et.selectionStart
    }

    fun insert(ic: InputConnection, word: String, ordinary: String, level: Int,
               request: ExtractedTextRequest = ExtractedTextRequest().apply { hintMaxChars = 96 }): Result? {
        val before = ic.getTextBeforeCursor(64, 0)?.toString() ?: return null
        if (!PolishContextEngine.comma(before, word, level) ||
            ic.getTextAfterCursor(1, 0)?.isEmpty() != true) return null
        val pos = caret(ic, request)
        if (pos < before.length || (before.length < 64 && pos != before.length)) return null
        val spaces = if (before.endsWith(" ")) 1 else 0
        if (ordinary != (if (spaces == 1) "" else " ") + word + " ") return null
        val suffix = ", $word "
        val start = pos - spaces
        ic.beginBatchEdit()
        try {
            if (spaces == 1 && !ic.setSelection(start, pos)) return null
            if (spaces == 1 && ic.getSelectedText(0)?.toString() != " ") {
                ic.setSelection(pos, pos)
                return null
            }
            val accepted = ic.commitText(suffix, 1)
            if (!accepted) {
                if (spaces == 1) ic.setSelection(pos, pos)
                return Result(false, 0, null)
            }
            return Result(true, 1, Undo(ic, start + suffix.length, suffix))
        } finally {
            ic.endBatchEdit()
        }
    }

    fun undo(ic: InputConnection, mark: Undo,
             request: ExtractedTextRequest = ExtractedTextRequest().apply { hintMaxChars = 96 }): Boolean {
        if (ic !== mark.connection || caret(ic, request) != mark.position ||
            ic.getTextBeforeCursor(mark.suffix.length, 0)?.toString() != mark.suffix ||
            ic.getTextAfterCursor(1, 0)?.isEmpty() != true) return false
        ic.beginBatchEdit()
        try {
            if (!ic.setSelection(mark.position - mark.suffix.length, mark.position)) return false
            if (ic.getSelectedText(0)?.toString() == mark.suffix &&
                ic.commitText(mark.suffix.drop(1), 1)) return true
            ic.setSelection(mark.position, mark.position)
            return false
        } finally {
            ic.endBatchEdit()
        }
    }
}
