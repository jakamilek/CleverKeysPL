package tribixbite.cleverkeys

import android.os.Handler
import android.text.InputType
import android.text.TextUtils
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection

class Autocapitalisation(
    private val handler: Handler,
    private val callback: Callback
) {
    internal var polishProse: ((EditorInfo?) -> Boolean)? = null
    private var enabled = false
    private var shouldEnableShift = false
    private var shouldDisableShift = false
    private var shouldUpdateCapsMode = false
    // Enter may be acknowledged after the first delayed caps query.
    private var awaitingEnter = false
    private var firstLetter = false
    // A view rebind can clear the latch after started(). Retry once, on this
    // session only, and never after an edit, cursor move or explicit Shift.
    private val verifyStart = Runnable {
        if (emptyPolishStart()) callback.update_shift_state(true,false)
    }

    internal fun emptyPolishStart(): Boolean {
        if (!firstLetter || manualShift != null || !Config.globalConfig().autocapitalisation) return false
        val live = ic ?: return false
        val info = editorInfo ?: return false
        if (polishProse?.invoke(info) != true || !ReviewController.allowed(info)) return false
        return runCatching {
            live.getTextBeforeCursor(1,0)?.isEmpty() == true &&
                live.getTextAfterCursor(1,0)?.isEmpty() == true &&
                live.getSelectedText(0).isNullOrEmpty()
        }.getOrDefault(false)
    }

    private var ic: InputConnection? = null
    private var editorInfo: EditorInfo? = null
    private var capsMode = 0

    // Null means untouched. A cancelled Shift is an explicit choice.
    // Once typing starts, a prefix owns that choice independently of the next swipe.
    internal var manualShift: Boolean? = null
        private set
    internal var typedLower = false
        private set
    internal var typedStreet = false
        private set
    private var streetLatch = false

    internal fun chooseShift(value: Boolean?) {
        firstLetter = false
        handler.removeCallbacks(delayed_callback)
        shouldEnableShift = false
        shouldUpdateCapsMode = false
        streetLatch = false
        manualShift = value
    }

    internal fun clearWordChoice() {
        firstLetter = false
        awaitingEnter = false
        manualShift = null
        typedLower = false
        typedStreet = false
        streetLatch = false
    }

    /** Review writes bypass typed(). Synchronize the expected cursor so the
     * selection callback for the same edit cannot cancel the new Shift. */
    internal fun reviewCommitted(old: ReviewText, new: ReviewText) {
        if (manualShift != null || new.start != new.end || new.end != new.text.length ||
            !Config.globalConfig().autocapitalisation) return
        fun ended(s: String) = s.trimEnd().lastOrNull()?.let { it in ".!?…" } == true
        if (!ended(old.text) && !ended(new.text)) return
        if (ended(new.text) && PolishAbbreviation.key(new.text) != null) return
        cursor = new.end
        shouldUpdateCapsMode = false
        shouldEnableShift = ended(new.text)
        streetLatch = false
        callback_now(true)
    }

    /** First tap can beat the 50 ms Shift callback. Use only a verified Polish
     * boundary at the end of prose, never override a manual case choice. */
    internal fun initialBeforeCallback(): Boolean {
        if (emptyPolishStart()) return true
        if (!shouldUpdateCapsMode || manualShift != null || typedLower ||
            !Config.globalConfig().autocapitalisation || polishProse?.invoke(editorInfo) != true) return false
        val live = ic ?: return false
        return runCatching {
            val left = live.getTextBeforeCursor(96,0)?.toString() ?: return false
            if (left.lastOrNull()?.isWhitespace() != true || PolishAbbreviation.key(left) != null) return false
            val tail = left.trimEnd()
            tail.length >= 2 && tail.last() in ".!?" && tail[tail.lastIndex-1].isLetter() &&
                live.getSelectedText(0).isNullOrEmpty() && live.getTextAfterCursor(1,0)?.isEmpty() == true
        }.getOrDefault(false)
    }

    internal fun suggestionCommitted(text: String) {
        clearWordChoice()
        shouldEnableShift = false
        // Suggestion commits bypass typed(). Refresh Shift after automatic dots too.
        shouldUpdateCapsMode = text.trimEnd().lastOrNull()?.let { it in ".!?…" } == true ||
            PolishAbbreviation.bareTitleCommit(text)
        callback(true)
    }

    /** Keep track of the cursor to recognize cursor movements from typing. */
    private var cursor = 0

    /** Verbose-only debug log; message lambda is not evaluated unless verbose logging is enabled. */
    private inline fun vlog(message: () -> String) { if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, message()) }

    /**
     * The events are: started, typed, event sent, selection updated
     * [started] does initialisation work and must be called before any other
     * event.
     */
    fun started(info: EditorInfo, ic: InputConnection) {
        clearWordChoice()
        handler.removeCallbacks(delayed_callback)
        cursor = info.initialSelStart.coerceAtLeast(0)
        this.ic = ic
        editorInfo = info
        // Check inputType for CAP_MODE flags
        capsMode = info.inputType and SUPPORTED_CAPS_MODES
        val autocapEnabled = Config.globalConfig().autocapitalisation

        vlog { "AUTOCAP started: setting=$autocapEnabled, capsMode=$capsMode, inputType=0x${info.inputType.toString(16)}" }

        handler.removeCallbacks(verifyStart)
        firstLetter = autocapEnabled && info.initialSelStart <= 0 && info.initialSelEnd <= 0 &&
            (capsMode == 0 || capsMode == InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) &&
            PolishAbbreviation.field(info)
        if (firstLetter) handler.postDelayed(verifyStart,100)
        if (!autocapEnabled || capsMode == 0) {
            enabled = false
            if (emptyPolishStart()) callback.update_shift_state(true,false)
            vlog { "AUTOCAP: Disabled (setting=$autocapEnabled, capsMode=$capsMode)" }
            return
        }

        enabled = true
        shouldEnableShift = info.initialCapsMode != 0
        shouldUpdateCapsMode = started_should_update_state(info.inputType)
        vlog { "AUTOCAP: Enabled, shouldEnableShift=$shouldEnableShift, shouldUpdateCapsMode=$shouldUpdateCapsMode" }
        callback_now(true)
    }

    fun typed(c: CharSequence) {
        firstLetter = false
        awaitingEnter = false
        if (c.firstOrNull()?.isLetter() == true) {
            if (manualShift != null) typedLower = manualShift == false
            if (streetLatch) typedStreet = true
            manualShift = null
            streetLatch = false
        }
        for (i in c.indices) {
            type_one_char(c[i])
        }
        callback(false)
    }

    fun event_sent(code: Int, meta: Int) {
        // Unlatching Shift calls chooseShift(false) before the view sends
        // SHIFT_UP. Releasing a modifier does not consume or end a word.
        if (code == KeyEvent.KEYCODE_SHIFT_LEFT || code == KeyEvent.KEYCODE_SHIFT_RIGHT) return
        if (code != KeyEvent.KEYCODE_DEL || cursor <= 1) clearWordChoice()
        // A space after a period can already have latched Shift. Leave the key
        // event unchanged and refresh case even if Enter carried that modifier.
        val shiftMask = KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON or KeyEvent.META_SHIFT_RIGHT_ON
        awaitingEnter = enabled && code == KeyEvent.KEYCODE_ENTER && (meta and shiftMask.inv()) == 0
        if (meta != 0 && !awaitingEnter) {
            shouldEnableShift = false
            shouldUpdateCapsMode = false
            return
        }
        when (code) {
            KeyEvent.KEYCODE_DEL -> {
                if (cursor > 0) cursor--
                shouldUpdateCapsMode = true
            }
            KeyEvent.KEYCODE_ENTER -> {
                shouldUpdateCapsMode = true
            }
        }
        callback(true)
    }

    fun stop() {
        clearWordChoice()
        shouldEnableShift = false
        shouldUpdateCapsMode = false
        callback_now(true)
    }

    /** Pause auto capitalisation until [unpause] is called. */
    fun pause(): Boolean {
        val wasEnabled = enabled
        stop()
        enabled = false
        return wasEnabled
    }

    /**
     * Continue auto capitalisation after [pause] was called. Argument is the
     * output of [pause].
     */
    fun unpause(wasEnabled: Boolean) {
        enabled = wasEnabled
        shouldUpdateCapsMode = true
        callback_now(true)
    }

    fun interface Callback {
        fun update_shift_state(should_enable: Boolean, should_disable: Boolean)
    }

    /** Returns [true] if shift might be disabled. */
    fun selection_updated(old_cursor: Int, new_cursor: Int) {
        val enter = awaitingEnter && old_cursor >= 0 && new_cursor == old_cursor+1
        if (enter) {
            awaitingEnter = false
            // Do not undo a manual choice made before this late acknowledgement.
            if (manualShift != null) {
                cursor = new_cursor
                return
            }
            shouldUpdateCapsMode = true
        }
        if (!enter && new_cursor == cursor) { // Just typing
            return
        }
        if (old_cursor != new_cursor) clearWordChoice()
        if (new_cursor == 0 && ic != null) {
            // Detect whether the input box has been cleared
            val t = ic?.getTextAfterCursor(1, 0)
            if (t != null && t.toString() == "") {
                shouldUpdateCapsMode = true
            }
        }
        cursor = new_cursor
        shouldEnableShift = false
        callback(true)
    }

    private val delayed_callback = Runnable {
        if (manualShift != null) return@Runnable
        if (shouldUpdateCapsMode && ic != null) {
            val config = Config.globalConfig()
            val prefix = if (config.autocapitalisation && (capsMode == 0 ||
                capsMode == InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) &&
                polishProse?.invoke(editorInfo) == true) PolishAbbreviation.prefix(ic,editorInfo) else null
            if (prefix != null && PolishAbbreviation.inlineAside(prefix)) shouldDisableShift = true
            streetLatch = prefix != null && !config.herbert_live_enabled && PolishAbbreviation.expectsName(prefix)
            shouldEnableShift = if (prefix != null) streetLatch ||
                PolishAbbreviation.startsSentence(prefix,editorInfo) ||
                (!config.herbert_live_enabled && config.polish_tiny_v3 &&
                    (config.edit_behavior ?: EditBehaviorOptions()).showCaseVariants &&
                    PolishAbbreviation.canFinish(prefix) &&
                    PolishAbbreviation.newSentence(prefix,TinyPolishRuntime.boundaries))
                else emptyPolishStart() || shouldCapitalizeAtCursor(ic, editorInfo, enabled,
                    options = config.edit_behavior ?: EditBehaviorOptions())
            vlog { "AUTOCAP callback: enabled=$enabled, shouldEnableShift=$shouldEnableShift" }
            shouldUpdateCapsMode = false
        }
        vlog { "AUTOCAP update_shift_state: enable=$shouldEnableShift, disable=$shouldDisableShift" }
        callback.update_shift_state(shouldEnableShift, shouldDisableShift)
    }

    /**
     * Update the shift state if [shouldUpdateCapsMode] is true, then call
     * [callback.update_shift_state]. This is done after a short delay to wait
     * for the editor to handle the events, as this might be called before the
     * corresponding event is sent.
     */
    private fun callback(might_disable: Boolean) {
        shouldDisableShift = might_disable
        // The callback must be delayed because [getCursorCapsMode] would sometimes
        // be called before the editor finished handling the previous event.
        // Remove any stale queued callback first so rapid events don't stack up
        // and fire with outdated shift state.
        handler.removeCallbacks(delayed_callback)
        handler.postDelayed(delayed_callback, 50)
    }

    /** Like [callback] but runs immediately. */
    private fun callback_now(might_disable: Boolean) {
        shouldDisableShift = might_disable
        // Cancel any queued delayed callback so it can't fire after this immediate run.
        handler.removeCallbacks(delayed_callback)
        delayed_callback.run()
    }

    private fun type_one_char(c: Char) {
        cursor++
        if (is_trigger_character(c)) {
            shouldUpdateCapsMode = true
            vlog { "AUTOCAP: Trigger char typed, will update caps mode" }
        } else {
            shouldEnableShift = false
        }
    }

    private fun is_trigger_character(c: Char): Boolean {
        return when (c) {
            ' ', '.', '!', '?', ')', '…', '\n' -> true
            else -> false
        }
    }

    /**
     * Whether the caps state should be updated when input starts. [inputType]
     * is the field from the editor info object.
     */
    private fun started_should_update_state(inputType: Int): Boolean {
        val class_ = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (class_ != InputType.TYPE_CLASS_TEXT) {
            return false
        }
        return when (variation) {
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_NORMAL,
            InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_EMAIL_SUBJECT,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT -> true
            else -> false
        }
    }

    companion object {
        private const val TAG = "Autocapitalisation"

        @JvmField
        val SUPPORTED_CAPS_MODES =
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
            InputType.TYPE_TEXT_FLAG_CAP_WORDS

        /**
         * THE auto-cap decision, evaluated at a single instant: would tap typing capitalize
         * the next letter at the current cursor?
         *
         * Same inputs as [started]/[delayed_callback]: the user setting, the field's declared
         * caps modes (a field with none disables the feature outright — a misbehaving
         * editor's [InputConnection.getCursorCapsMode] is then never consulted), and the
         * editor's live caps mode at the cursor.
         *
         * Added for the swipe commit path (SuggestionHandler): the tap path reaches this
         * decision through the latched-shift fake pointer, but the swipe path's shift
         * snapshot (taken at gesture start) goes stale across autocap's 50ms delayed latch,
         * suggestion commits the cursor tracker never saw, and selection-update races —
         * device-confirmed as a swiped "bowie" committing lowercase at a sentence start.
         * Pinned by SwipeAutocapCommitTest.
         */
        @JvmStatic
        fun shouldCapitalizeAtCursor(
            ic: InputConnection?,
            info: EditorInfo?,
            autocapEnabled: Boolean,
            allowAdjacentNumericPeriod: Boolean = false,
            options: EditBehaviorOptions = EditBehaviorOptions()
        ): Boolean {
            if (!autocapEnabled || ic == null || info == null) return false
            val capsMode = info.inputType and SUPPORTED_CAPS_MODES
            if (capsMode == 0) return false
            if (!options.numericPeriodCaps && capsMode == InputType.TYPE_TEXT_FLAG_CAP_SENTENCES && try {
                SmartAutoSpace.numericPeriodStartsSentence(ic.getTextBeforeCursor(256, 0)?.toString(),
                    ic.getTextAfterCursor(1, 0)?.toString(), allowAdjacentNumericPeriod)
            } catch (_: Exception) { false }) return false
            // Some editors report CAP_SENTENCES even after an inline (?).
            if (capsMode == InputType.TYPE_TEXT_FLAG_CAP_SENTENCES && PolishAbbreviation.field(info) &&
                runCatching { PolishAbbreviation.inlineAside(ic.getTextBeforeCursor(192,0)?.toString().orEmpty()) }
                    .getOrDefault(false)) return false
            val editorCaps = try { ic.getCursorCapsMode(capsMode) } catch (_: Exception) { 0 }
            return editorCaps != 0 || sentenceBoundary(ic, info, allowAdjacentNumericPeriod, options)
        }

        private fun sentenceBoundary(ic: InputConnection?, info: EditorInfo?, allowAdjacent: Boolean, options: EditBehaviorOptions): Boolean {
            if (ic == null || info == null ||
                (info.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) == 0 ||
                !EditorSpacingPolicy.allowsAutomaticSpacing(info,
                    options.formatSearchFields)) return false
            return try {
                val before = ic.getTextBeforeCursor(256, 0)?.toString() ?: return false
                val after = ic.getTextAfterCursor(1, 0)?.toString() ?: return false
                if (SmartAutoSpace.numericPeriodStartsSentence(before, after, allowAdjacent)) return true
                // Some editors report a stale zero mode after punctuation. Use Android's
                // own sentence rules on live prose, including its abbreviation handling.
                val trimmed = before.trimEnd()
                if (trimmed.isEmpty() || trimmed.last() !in ".!?\"'”’»)]" ||
                    after.firstOrNull()?.isDigit() == true) return false
                if (!allowAdjacent && trimmed.length == before.length) return false
                val context = if (trimmed.length == before.length) before + " " else before
                TextUtils.getCapsMode(context, context.length, InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) != 0
            } catch (_: Exception) { false }
        }
    }
}
