package tribixbite.cleverkeys

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** Automatic prose formatting is independent of prediction/cursor-sync eligibility. */
object EditorSpacingPolicy {
    fun isSearch(info: EditorInfo?): Boolean =
        info != null && (info.imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_SEARCH

    /** A combined address/search bar may advertise URI, Filter or the Go action. */
    fun keepPeriodAttached(info: EditorInfo?): Boolean {
        if (info == null) return false
        if (isSearch(info)) return true
        val type = info.inputType
        if ((type and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        return when (type and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_FILTER -> true
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ->
                (info.imeOptions and EditorInfo.IME_MASK_ACTION) == EditorInfo.IME_ACTION_GO &&
                    (type and InputType.TYPE_TEXT_FLAG_MULTI_LINE) == 0
            else -> false
        }
    }

    fun allowsAutomaticSpacing(info: EditorInfo?, allowSearch: Boolean = false): Boolean {
        info ?: return false
        if (!allowSearch && isSearch(info)) {
            return false
        }
        if ((info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) {
            return false
        }
        return when (info.inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_URI,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS -> false
            else -> true
        }
    }
}

