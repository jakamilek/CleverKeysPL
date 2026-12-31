package tribixbite.cleverkeys

import android.view.inputmethod.InputConnection

/** Relative edits only. Editors may defer setSelection until endBatchEdit or
 * decline ExtractedText entirely. Never depend on seeing an intermediate selection. */
internal object PolishComma {
    data class Undo(val connection: InputConnection, val position: Int, val suffix: String,
                    val contextLength: Int, val contextHash: Int)
    data class Result(val accepted: Boolean, val delta: Int, val undo: Undo?)

    private fun endOfField(ic: InputConnection): Boolean =
        ic.getSelectedText(0).isNullOrEmpty() && ic.getTextAfterCursor(1, 0)?.isEmpty() == true

    private fun replaceTail(ic: InputConnection, old: String, replacement: String): Boolean? {
        ic.beginBatchEdit()
        try {
            if (old.isNotEmpty() && !ic.deleteSurroundingText(old.length, 0)) return null
            if (ic.commitText(replacement, 1)) return true
            if (old.isNotEmpty()) ic.commitText(old, 1)
            return false
        } finally {
            ic.endBatchEdit()
        }
    }

    fun insert(ic: InputConnection, word: String, ordinary: String, level: Int,
               cursor: Int, manualModel: TinyPolishModel? = null): Result? {
        val before = runCatching {
            if (!endOfField(ic)) return null
            ic.getTextBeforeCursor(if (manualModel == null) 64 else 512, 0)?.toString()
        }.getOrNull() ?: return null
        if (PolishPunctuation.insideConjunction(before,word)) return null
        if (PolishKeys.quick(before,word) && !SmartAutoSpace.continuesUrl(before)) {
            // The same deterministic boundary is used for taps and gestures.
        } else if (manualModel != null) {
            if (SmartAutoSpace.continuesUrl(before) ||
                manualModel.commaScore(TinyPolishModel.tokens(before), word) < TinyPolishModel.MANUAL_LIMIT)
                return null
        } else if (!PolishContextEngine.comma(before, word, level)) return null
        val old = if (before.endsWith(" ")) " " else ""
        val trailing = if (ordinary.endsWith(" ")) " " else ""
        if (ordinary.trim(' ') != word) return null
        val suffix = ", " + word + trailing
        val anchor = before.dropLast(old.length).takeLast(24)
        val accepted = replaceTail(ic, old, suffix) ?: return null
        if (!accepted) return Result(false, 0, null)
        val delta = suffix.length - old.length - ordinary.length
        val position = if (cursor >= 0) cursor + ordinary.length + delta else -1
        return Result(true, delta, Undo(ic, position, suffix, anchor.length, anchor.hashCode()))
    }

    fun undo(ic: InputConnection, mark: Undo): Boolean {
        if (ic !== mark.connection || !endOfField(ic)) return false
        val cursor = PredictionContextTracker.currentCursorPosition(ic)
        if (mark.position >= 0 && cursor >= 0 && cursor != mark.position) return false
        val length = mark.contextLength + mark.suffix.length
        val tail = ic.getTextBeforeCursor(length, 0)?.toString() ?: return false
        if (tail.length != length || !tail.endsWith(mark.suffix) ||
            tail.take(mark.contextLength).hashCode() != mark.contextHash) return false
        return replaceTail(ic, mark.suffix, mark.suffix.drop(1)) == true
    }
}
