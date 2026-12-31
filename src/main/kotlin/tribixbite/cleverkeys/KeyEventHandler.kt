package tribixbite.cleverkeys

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.Log
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.clipboard.PrivateCopyDispatch
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

class KeyEventHandler(
    private val recv: IReceiver
) : Config.IKeyEventHandler, ClipboardHistoryService.ClipboardPasteCallback {

    private val autocap: Autocapitalisation = Autocapitalisation(
        recv.getHandler(),
        AutocapitalisationCallback()
    ).also { caps -> caps.polishProse = { info -> learningHooks?.polishProse(info) == true } }

    override fun onShiftChoice(enabled: Boolean?) = autocap.chooseShift(enabled)
    internal fun hasShiftChoice() = autocap.manualShift != null
    internal fun reviewCommitted(old: ReviewText, new: ReviewText) = autocap.reviewCommitted(old,new)
    internal fun emptyPolishStart() = autocap.emptyPolishStart()
    internal fun lowerNextWord() = autocap.manualShift == false
    internal fun lowerTypedWord() = autocap.typedLower
    internal fun automaticStreetInitial() = autocap.typedStreet
    internal fun suggestionCommitted(text: String) = autocap.suggestionCommitted(text)

    /** State of the system modifiers. It is updated whether a modifier is down
     * or up and a corresponding key event is sent. */
    private var mods: Pointers.Modifiers = Pointers.Modifiers.EMPTY

    /** Consistent with [mods]. This is a mutable state rather than computed
     * from [mods] to ensure that the meta state is correct while up and down
     * events are sent for the modifier keys. */
    private var metaState = 0
    private val cursorWordCapitalization = CursorWordCapitalization()
    private data class BackspaceHold(
        val connection: InputConnection, val info: EditorInfo,
        val before: String, val anchor: Int, val base: Int, var cursor: Int,
        var traceBudget: Int = 24,
        var lastTrace: String? = null,
        var acknowledgedSelection: Pair<Int, Int>? = null,
        val requestedSelections: LinkedHashSet<Pair<Int, Int>> = linkedSetOf()
    ) {
        fun expectedSelection(): Pair<Int, Int> = base + cursor to anchor
        fun rememberSelection() {
            requestedSelections.add(expectedSelection())
            if (requestedSelections.size > 8) requestedSelections.remove(requestedSelections.first())
        }
    }
    private var backspaceHold: BackspaceHold? = null

    /** Playground-only sink. Its messages contain state/offsets, never editor text. */
    var backspaceTrace: ((String) -> Unit)? = null
    private fun traceBackspace(message: String) {
        try { backspaceTrace?.invoke("handler=${System.identityHashCode(this)} $message") }
        catch (_: Exception) { /* Diagnostics must never alter editing. */ }
    }
    private fun traceHold(s: BackspaceHold, message: String) {
        if (backspaceTrace == null || s.traceBudget <= 0 || s.lastTrace == message) return
        s.traceBudget--
        s.lastTrace = message
        traceBackspace(message)
    }

    /** Whether to force sending arrow keys to move the cursor when
     * [setSelection] could be used instead. */
    private var moveCursorForceFallback = false

    /**
     * Learning-bookkeeping sink (learning-system audit 2026-09-26, W2/W5), wired by
     * `CleverKeysService.onCreate` to the SuggestionHandler. Null (tests, early startup) means
     * the key paths behave exactly as before and nothing is reported.
     */
    var learningHooks: LearningHooks? = null

    /** Track last typed character and timestamp for double-space-to-period feature */
    private var lastTypedChar: Char = '\u0000'
    private var lastTypedTimestamp: Long = 0L
    // Use configurable threshold from settings
    private val doubleSpaceThresholdMs: Long
        get() = Config.globalConfig().double_space_threshold

    private data class DictionaryBoundary(val connection: InputConnection, val position: Int, val word: String)
    private var dictionaryBoundary: DictionaryBoundary? = null

    // Only the label typed since a verified www. dot, scoped to this editor session.
    private data class HostLabel(val connection: InputConnection, val text: String)
    private var hostLabel: HostLabel? = null
    private var addressContextRequest: ExtractedTextRequest? = null

    fun expectNextWordAfterAdd(conn: InputConnection?, word: String) {
        if (Config.globalConfig().auto_space_after_suggestion) expectNextWordBoundary(conn, word)
    }

    /** The editor can leave a separator after the caret, or trim the one we committed. */
    fun expectNextWordBoundary(conn: InputConnection?, word: String) {
        dictionaryBoundary = null
        if (conn == null) return
        val before = conn.getTextBeforeCursor(word.length, 0)?.toString()
        if (before != word || !conn.getSelectedText(0).isNullOrEmpty()) return
        val pos = PredictionContextTracker.currentCursorPosition(conn)
        dictionaryBoundary = DictionaryBoundary(conn, pos, word)
    }

    /** Editing just started. */
    fun started(info: EditorInfo) {
        dot = null
        pendingPolishComma = null
        hostLabel = null
        dictionaryBoundary = null
        if (backspaceHold != null) traceBackspace("session reset: input started")
        backspaceHold = null
        cursorWordCapitalization.reset()
        val conn = recv.getCurrentInputConnection()
        autocap.clearWordChoice()
        if (conn != null) {
            autocap.started(info, conn)
        }
        moveCursorForceFallback = shouldMoveCursorForceFallback(info)
    }

    /** Selection has been updated. */
    fun selection_updated(
        oldSelStart: Int, newSelStart: Int,
        oldSelEnd: Int = oldSelStart, newSelEnd: Int = newSelStart
    ) {
        dot?.let {
            if (newSelStart != newSelEnd || newSelStart < oldSelStart ||
                (it.cursor >= 0 && newSelStart != it.cursor)) dot = null
        }
        pendingPolishComma?.let {
            if (newSelStart != newSelEnd || (it.position >= 0 && newSelStart != it.position) ||
                (it.position < 0 && newSelStart < oldSelStart)) pendingPolishComma = null
        }
        if (newSelStart != newSelEnd || newSelStart < oldSelStart) hostLabel = null
        dictionaryBoundary?.let {
            if (newSelStart != newSelEnd || (newSelStart != it.position &&
                    (it.position >= 0 || oldSelStart != newSelStart))) dictionaryBoundary = null
        }
        // Android can acknowledge setSelection before getExtractedText catches up.
        // The callback carries absolute editor offsets, unlike a bounded extraction.
        backspaceHold?.acknowledgedSelection = if (newSelStart >= 0 && newSelEnd >= 0)
            minOf(newSelStart, newSelEnd) to maxOf(newSelStart, newSelEnd) else null
        cursorWordCapitalization.selection(oldSelStart, oldSelEnd, newSelStart, newSelEnd)
        backspaceHold?.let { traceHold(it, "ack=$newSelStart,$newSelEnd expected=${it.expectedSelection()}") }
        autocap.selection_updated(oldSelStart, newSelStart)
    }

    fun invalidateWordCaseEdit() {
        autocap.clearWordChoice()
        dot = null
        pendingPolishComma = null
        hostLabel = null
        dictionaryBoundary = null
        cursorWordCapitalization.reset()
        if (backspaceHold != null) traceBackspace("session reset: input finished")
        backspaceHold = null
    }

    internal var backspaceHaptic: ((HapticEvent) -> Unit)? = null
    private fun confirmBackspace(event: HapticEvent) {
        try { backspaceHaptic?.invoke(event) } catch (_: Exception) { /* Feedback cannot abort editing. */ }
    }

    override fun beginBackspaceHold(): Boolean = beginBackspaceSelection(previewWord = true)

    override fun beginBackspaceDrag(): Boolean = beginBackspaceSelection(previewWord = false)

    private fun beginBackspaceSelection(previewWord: Boolean): Boolean {
        traceBackspace("begin requested")
        if (recv.isClipboardTagMode() || recv.isClipboardEditMode() || recv.isClipboardSearchMode() ||
            recv.isEmojiPaneOpen() || recv.isGifPaneOpen()) {
            traceBackspace("begin blocked: inline mode"); return false
        }
        val info = recv.getCurrentEditorInfo() ?: run { traceBackspace("begin blocked: no editor info"); return false }
        if ((info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT ||
            SuggestionBar.isPasswordField(info) || TerminalUtils.isTerminalApp(info)) {
            traceBackspace("begin blocked: unsupported field"); return false
        }
        val conn = recv.getCurrentInputConnection() ?: run { traceBackspace("begin blocked: no connection"); return false }
        try {
            if (!conn.finishComposingText()) { traceBackspace("begin blocked: composing"); return false }
            val et = getCursorPos(conn) ?: run { traceBackspace("begin blocked: no extraction"); return false }
            if (et.selectionStart < 0 || et.selectionStart != et.selectionEnd) {
                traceBackspace("begin blocked: selection=${et.selectionStart},${et.selectionEnd}"); return false
            }
            val anchor = et.startOffset + et.selectionStart
            val before = conn.getTextBeforeCursor(4096, 0)?.toString() ?: run { traceBackspace("begin blocked: no preceding text"); return false }
            val base = anchor - before.length
            if (base < 0) { traceBackspace("begin blocked: invalid base=$base"); return false }
            val start = if (previewWord) {
                BackspaceGesture.previousWord(before, base > 0)?.start ?: before.length
            } else before.length
            val session = BackspaceHold(conn, info, before, anchor, base, start)
            session.rememberSelection()
            // Install before issuing the request: a synchronous callback must not be lost.
            backspaceHold = session
            // Some state-driven editors normalize selection ranges and rebuild the input
            // connection for reversed endpoints. Keep our fixed anchor in the session;
            // send an ordered range to the editor for every preview and drag update.
            if (!conn.setSelection(base + start, anchor)) {
                traceBackspace("begin blocked: setSelection refused"); backspaceHold = null; return false
            }
            traceBackspace("begin accepted: anchor=$anchor start=${base + start} length=${before.length - start}")
            if (previewWord && start < before.length) confirmBackspace(HapticEvent.BACKSPACE_WORD_SELECT)
            cursorWordCapitalization.disarm()
            lastTypedChar = '\u0000'
            try { autocap.stop() } catch (_: Exception) { /* Keep the preview owned. */ }
            return true
        } catch (e: Exception) {
            traceBackspace("begin exception=${e.javaClass.simpleName}")
            backspaceHold = null; return false
        }
    }

    private fun backspaceHoldStillCurrent(s: BackspaceHold): Boolean {
        if (recv.getCurrentInputConnection() !== s.connection) {
            traceHold(s, "validation blocked: connection changed"); return false
        }
        if (recv.getCurrentEditorInfo() !== s.info) {
            traceHold(s, "validation blocked: editor info changed"); return false
        }
        val expected = s.expectedSelection()
        val et = getCursorPos(s.connection)
        val extracted = if (et != null && et.selectionStart >= 0 && et.selectionEnd >= 0) {
            val a = et.startOffset + et.selectionStart
            val b = et.startOffset + et.selectionEnd
            minOf(a, b) to maxOf(a, b)
        } else null
        val confirmed = extracted == expected ||
            (s.acknowledgedSelection == expected && (extracted == null ||
                extracted == (s.anchor to s.anchor) || extracted in s.requestedSelections))
        // A callback supplements a lagging extraction; it never replaces the live text check.
        if (!confirmed) {
            traceHold(s, "validation blocked: extracted=$extracted ack=${s.acknowledgedSelection} expected=$expected")
            return false
        }
        val selected = s.connection.getSelectedText(0)?.toString()
        val matches = selected.orEmpty() == s.before.substring(s.cursor)
        if (!matches) traceHold(s, "validation blocked: selected length=${selected?.length} expected length=${s.before.length - s.cursor}")
        return matches
    }

    override fun stepBackspaceHold(direction: Int): Boolean {
        val s = backspaceHold ?: return false
        return try {
            // A pending/lagging editor read is not a cancelled physical gesture. The
            // next movement can retry; release still requires a verified live selection.
            if (!backspaceHoldStillCurrent(s)) return false
            val previous = s.cursor
            val next = BackspaceGesture.step(s.before, previous, direction)
            if (next == previous) { traceHold(s, "step boundary: direction=$direction"); return false }
            s.cursor = next
            if (!s.connection.setSelection(s.base + next, s.anchor)) {
                s.cursor = previous
                traceHold(s, "step blocked: setSelection refused")
                return false
            }
            s.rememberSelection()
            traceHold(s, "step accepted: direction=$direction expected=${s.expectedSelection()}")
            true
        } catch (e: Exception) {
            traceHold(s, "step exception=${e.javaClass.simpleName}"); false
        }
    }

    override fun keepBackspaceHoldSelection() {
        // Leave only a verified live selection; cancellation still collapses it.
        val s = backspaceHold ?: return
        backspaceHold = null
        if (!backspaceHoldStillCurrent(s)) return
        recv.clearSwipeUndoState()
        recv.clearAutocorrectUndoState()
    }

    override fun finishBackspaceHold(commit: Boolean) {
        finishBackspaceSelection(commit, continueWords = false)
    }

    override fun deleteBackspaceHoldWord(): Boolean =
        finishBackspaceSelection(commit = true, continueWords = true)

    /** Re-arm only the editor/caret left by our verified deletion, never a new field. */
    override fun previewPreviousBackspaceWord(): Boolean {
        val s = backspaceHold ?: return false
        return try {
            if (s.cursor != s.before.length || !backspaceHoldStillCurrent(s)) return false
            if (s.before.isNotEmpty() &&
                s.connection.getTextBeforeCursor(s.before.length, 0)?.toString() != s.before) return false
            val before = s.connection.getTextBeforeCursor(4096, 0)?.toString() ?: return false
            val base = s.anchor - before.length
            if (base < 0) return false
            val start = BackspaceGesture.previousWord(before, base > 0)?.start ?: return false
            val next = BackspaceHold(s.connection, s.info, before, s.anchor, base, start,
                traceBudget = s.traceBudget)
            next.rememberSelection()
            backspaceHold = next // Capture synchronous selection acknowledgements.
            if (!s.connection.setSelection(base + start, next.anchor)) {
                backspaceHold = s
                return false
            }
            confirmBackspace(HapticEvent.BACKSPACE_WORD_SELECT)
            traceHold(next, "repeat word preview: length=${before.length - start}")
            true
        } catch (e: Exception) {
            traceHold(s, "repeat preview exception=${e.javaClass.simpleName}")
            false
        }
    }

    private fun finishBackspaceSelection(commit: Boolean, continueWords: Boolean): Boolean {
        val s = backspaceHold ?: run { traceBackspace("release blocked: no session commit=$commit"); return false }
        traceBackspace("release requested: commit=$commit expected=${s.expectedSelection()}")
        backspaceHold = null
        try {
            if (!backspaceHoldStillCurrent(s)) { traceBackspace("release blocked: validation"); return false }
            if (!commit || s.cursor == s.before.length) {
                val restored = s.connection.setSelection(s.anchor, s.anchor)
                traceBackspace("release collapsed: cancel=${!commit} accepted=$restored")
                return false
            }
            val rejected = recv.getLastAutoInsertedWord()
            val deleted = s.before.substring(s.cursor)
            if (continueWords) {
                val prefix = s.before.take(s.cursor)
                val nextAnchor = s.base + s.cursor
                val next = BackspaceHold(s.connection, s.info, prefix, nextAnchor, s.base, prefix.length,
                    traceBudget = s.traceBudget)
                next.rememberSelection()
                backspaceHold = next // Install before commit's synchronous callback.
            }
            val accepted = s.connection.commitText("", 1)
            traceBackspace("release commitText accepted=$accepted length=${deleted.length}")
            if (!accepted) { backspaceHold = null; return false }
            confirmBackspace(HapticEvent.BACKSPACE_WORD_DELETE)
            noteMutation(s.connection, mayDelete = true)
            recv.setLastSpaceAutoInserted(false)
            recv.clearSwipeUndoState()
            recv.clearAutocorrectUndoState()
            if (!rejected.isNullOrEmpty() && deleted.trimEnd() == rejected) {
                learningHooks?.onSwipeWordUndone(rejected, s.connection)
            }
            recv.handle_backspace()
            autocap.event_sent(KeyEvent.KEYCODE_DEL, 0)
            return true
        } catch (e: Exception) {
            traceBackspace("release exception=${e.javaClass.simpleName}")
            backspaceHold = null
            /* Uncooperative editors must not trigger a fallback deletion. */
        }
        return false
    }

    /** Dismiss a session's idle clipboard action on the first actual editor edit. */
    var onEditorTextMutation: (() -> Unit)? = null
    internal var reviewTyping: ((String) -> Boolean)? = null

    /** A commit's cursor callback is not a user returning to an existing word. */
    fun noteEditorTextMutation(conn: InputConnection?) = noteMutation(conn, mayDelete = false)

    private var pendingPolishComma: PolishComma.Undo? = null
    private data class Dot(val ic: InputConnection, val suffix: String, val cursor: Int)
    private var dot: Dot? = null

    internal fun rememberDot(ic: InputConnection, word: String, position: Int) {
        dot = Dot(ic, "$word. ", position)
    }

    private fun validDot(ic: InputConnection, mark: Dot): Boolean = runCatching {
        mark.ic === ic && ic.getSelectedText(0).isNullOrEmpty() &&
            ic.getTextAfterCursor(1,0)?.isEmpty() == true &&
            ic.getTextBeforeCursor(mark.suffix.length,0)?.toString() == mark.suffix &&
            (mark.cursor < 0 || PredictionContextTracker.currentCursorPosition(ic) == mark.cursor)
    }.getOrDefault(false)

    internal fun dotLength(ic: InputConnection, word: String): Int? =
        dot?.takeIf { it.suffix == "$word. " && validDot(ic,it) }?.suffix?.length

    private fun undoDot(): Boolean {
        val mark = dot ?: return false
        dot = null
        val ic = recv.getCurrentInputConnection() ?: return false
        if (!validDot(ic, mark) || !ic.deleteSurroundingText(2,0)) return false
        noteEditorTextMutation(ic)
        recv.clearSwipeUndoState()
        recv.clearAutocorrectUndoState()
        recv.setLastSpaceAutoInserted(false)
        autocap.event_sent(KeyEvent.KEYCODE_DEL,0)
        return true
    }

    internal fun rememberPolishComma(mark: PolishComma.Undo) {
        pendingPolishComma = mark
    }

    private fun undoPolishComma(): Boolean {
        val mark = pendingPolishComma ?: return false
        pendingPolishComma = null
        val conn = recv.getCurrentInputConnection() ?: return false
        if (!EditorSpacingPolicy.allowsAutomaticSpacing(recv.getCurrentEditorInfo())) return false
        if (!runCatching { PolishComma.undo(conn, mark) }.getOrDefault(false)) return false
        noteEditorTextMutation(conn)
        recv.clearSwipeUndoState()
        recv.clearAutocorrectUndoState()
        recv.setLastSpaceAutoInserted(mark.suffix.endsWith(" "))
        return true
    }

    private fun noteMutation(conn: InputConnection?, mayDelete: Boolean) {
        dot = null
        pendingPolishComma = null
        hostLabel = null
        dictionaryBoundary = null
        onEditorTextMutation?.invoke()
        val pos = try {
            val et = conn?.let { getCursorPos(it) }
            if (et != null && et.selectionStart >= 0 && et.selectionStart == et.selectionEnd) {
                et.startOffset + et.selectionStart
            } else -1
        } catch (_: Exception) { -1 }
        cursorWordCapitalization.mutation(pos, mayDelete = mayDelete)
    }

    override fun tryWordCapitalization(): Boolean {
        val options = Config.globalConfigOrNull()?.edit_behavior ?: EditBehaviorOptions()
        if (!options.shiftWordCase) return false
        val parkedPosition = cursorWordCapitalization.eligiblePosition ?: return false
        val info = recv.getCurrentEditorInfo() ?: return false
        if ((info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT ||
            (info.inputType and InputType.TYPE_MASK_VARIATION) !in setOf(
                InputType.TYPE_TEXT_VARIATION_NORMAL,
                InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
                InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
            ) || TerminalUtils.isTerminalApp(info) ||
            recv.isClipboardTagMode() || recv.isClipboardEditMode() ||
            recv.isClipboardSearchMode() || recv.isEmojiPaneOpen() || recv.isGifPaneOpen()
        ) return false
        val conn = recv.getCurrentInputConnection() ?: return false
        var committed = false
        var positioned = false
        var batching = false
        try {
            val et = getCursorPos(conn) ?: return false
            if (et.selectionStart < 0 || et.selectionStart != et.selectionEnd ||
                et.startOffset + et.selectionStart != parkedPosition) return false
            val before = conn.getTextBeforeCursor(CursorWordCapitalization.CONTEXT_LIMIT, 0)
                ?.toString() ?: return false
            val after = conn.getTextAfterCursor(CursorWordCapitalization.CONTEXT_LIMIT, 0)
                ?.toString() ?: return false
            if (!options.shiftWordEnd && (after.isEmpty() ||
                    !Character.isLetter(after.codePointAt(0)) &&
                    Character.getType(after.codePointAt(0)) !in setOf(
                        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt()))) return false
            val edit = CursorWordCapitalization.plan(before, after, parkedPosition) ?: return false
            batching = conn.beginBatchEdit()
            // In a batch some editors expose the old caret until endBatchEdit.
            // Replace the verified code point directly, without a selection round trip.
            if (Build.VERSION.SDK_INT >= 34) {
                val end = edit.start + edit.original.length
                if (!conn.replaceText(edit.start, end, edit.replacement, 1, null)) return false
                positioned = true
            } else {
                positioned = true
                if (!conn.setSelection(edit.start, edit.start + edit.original.length)) return false
                val selected = conn.getSelectedText(0)?.toString() ?: run {
                    // Some editors only expose selection contents through extracted text.
                    val snapshot = getCursorPos(conn) ?: return false
                    val value = snapshot.text ?: return false
                    val from = snapshot.selectionStart
                    val to = snapshot.selectionEnd
                    if (from !in 0..value.length || to !in from..value.length ||
                        snapshot.startOffset + from != edit.start || to - from != edit.original.length) return false
                    value.subSequence(from, to).toString()
                }
                if (selected != edit.original) return false
                if (!conn.commitText(edit.replacement, 1)) return false
            }
            committed = true
            cursorWordCapitalization.mutation(parkedPosition, retainEdit = true)
        } catch (_: Exception) {
            // Uncooperative editors retain normal Shift behavior if no text was committed.
        } finally {
            if (positioned) {
                try { conn.setSelection(parkedPosition, parkedPosition) } catch (_: Exception) {}
            }
            if (batching) {
                try { conn.endBatchEdit() } catch (_: Exception) {}
            }
        }
        if (committed) {
            lastTypedChar = '\u0000'
            autocap.stop()
            recv.onWordCapitalizationChanged(parkedPosition)
        }
        return committed
    }

    /** A key is being pressed. There will not necessarily be a corresponding
     * [keyUp] event. */
    override fun key_down(key: KeyValue?, isSwipe: Boolean) {
        if (key == null) return
        if (key.getKind() != KeyValue.Kind.Modifier) cursorWordCapitalization.disarm()

        // Stop auto capitalisation when pressing some keys
        when (key.getKind()) {
            KeyValue.Kind.Modifier -> {
                when (key.getModifier()) {
                    KeyValue.Modifier.CTRL,
                    KeyValue.Modifier.ALT,
                    KeyValue.Modifier.META -> autocap.stop()
                    else -> {}
                }
            }
            KeyValue.Kind.Compose_pending -> autocap.stop()
            KeyValue.Kind.Slider -> {
                // Don't wait for the next key_up and move the cursor right away. This
                // is called after the trigger distance have been travelled.
                handleSlider(key.getSlider(), key.getSliderRepeat(), true)
            }
            else -> {}
        }
    }

    /** A key has been released. */
    override fun key_up(key: KeyValue?, mods: Pointers.Modifiers, isKeyRepeat: Boolean) {
        if (key == null) return

        if (key.getKind() != KeyValue.Kind.Char && key.getKind() != KeyValue.Kind.String &&
            key.getKind() != KeyValue.Kind.Modifier)
            hostLabel = null
        val oldMods = this.mods
        updateMetaState(mods)

        when (key.getKind()) {
            KeyValue.Kind.Char -> sendText(key.getChar().toString(), isKeyRepeat)
            KeyValue.Kind.String -> sendText(key.getString(), isKeyRepeat)
            KeyValue.Kind.Event -> {
                // W5: the IME action (send/go/search/done) ends the typed word without ever
                // passing through handle_text_typed — let the learn funnel see it first.
                if (key.getEvent() == KeyValue.Event.ACTION) {
                    learningHooks?.onEditorWordBoundary(recv.getCurrentInputConnection())
                }
                recv.handle_event_key(key.getEvent())
            }
            KeyValue.Kind.Keyevent -> {
                // Audit A-5: backspace invalidates the double-space-to-period memory — the
                // char that was "last typed" is no longer the char before the cursor.
                if (key.getKeyevent() == KeyEvent.KEYCODE_DEL) {
                    lastTypedChar = '\u0000'
                }
                // Tag dialog mode — highest priority modal overlay
                if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isClipboardTagMode()) {
                    recv.backspaceClipboardTag()
                // Bug #1 fix: check edit mode BEFORE search mode for backspace too
                } else if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isClipboardEditMode()) {
                    recv.backspaceClipboardEdit()
                // Handle backspace in clipboard search mode
                } else if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isClipboardSearchMode()) {
                    recv.backspaceClipboardSearch()
                // #41 v5: Handle backspace in emoji search
                } else if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isEmojiPaneOpen()) {
                    recv.backspaceEmojiSearch()
                // Handle backspace in GIF search
                } else if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && recv.isGifPaneOpen()) {
                    recv.backspaceGifSearch()
                // Arrow keys and Enter in clipboard edit mode — dispatch to inline EditText
                } else if (recv.isClipboardEditMode() && key.getKeyevent() in EDIT_MODE_DISPATCH_KEYS) {
                    recv.dispatchKeyToClipboardEdit(key.getKeyevent())
                } else {
                    // W5: Enter is a key event, not typed text, so the word it ends never reached
                    // the learn funnel. Report the boundary BEFORE the newline/send goes out, while
                    // the editor still ends with the word.
                    if (key.getKeyevent() == KeyEvent.KEYCODE_ENTER) {
                        learningHooks?.onEditorWordBoundary(recv.getCurrentInputConnection())
                    }
                    val undo = key.getKeyevent() == KeyEvent.KEYCODE_DEL && !isKeyRepeat &&
                        (if (reviewTyping?.invoke("") == true || undoDot() || undoPolishComma()) true
                        else if (learningHooks?.canUndoTypedAutocorrect(
                            recv.getCurrentInputConnection(), recv.getCurrentEditorInfo()
                        ) == true) handleBackspaceUndoAutocorrect(requireExplicitMode = false)
                        else if (EditorSpacingPolicy.allowsAutomaticSpacing(recv.getCurrentEditorInfo(), allowSearch = true))
                        when ((Config.globalConfigOrNull()?.edit_behavior ?: EditBehaviorOptions()).tapMode) {
                            1 -> handleBackspaceUndoAutocorrect()
                            2 -> handleBackspaceUndoSwipe()
                            else -> false
                        } else false)
                    if (!undo) send_key_down_up(key.getKeyevent())
                    // Handle backspace for word prediction
                    if (key.getKeyevent() == KeyEvent.KEYCODE_DEL && !undo) {
                        recv.clearSwipeUndoState()
                        recv.clearAutocorrectUndoState()
                        // SAS-1: backspace invalidates the pending auto-space swallow
                        recv.setLastSpaceAutoInserted(false)
                        recv.handle_backspace()
                    }
                }
            }
            KeyValue.Kind.Modifier -> {}
            KeyValue.Kind.Editing -> handleEditingKey(key.getEditing())
            KeyValue.Kind.Compose_pending -> recv.set_compose_pending(true)
            KeyValue.Kind.Slider -> handleSlider(key.getSlider(), key.getSliderRepeat(), false)
            KeyValue.Kind.Macro -> evaluateMacro(key.getMacro())
            KeyValue.Kind.Timestamp -> handleTimestampKey(key.getTimestampFormat())
            else -> {} // Handle Hangul_initial, Hangul_medial, Placeholder
        }

        updateMetaState(oldMods)
    }

    override fun mods_changed(mods: Pointers.Modifiers) {
        updateMetaState(mods)
    }

    override fun paste_from_clipboard_pane(content: String) {
        // Exit clipboard search mode before pasting to target field
        // Otherwise send_text routes to search box instead of target
        if (recv.isClipboardSearchMode()) {
            recv.exitClipboardSearchMode()
        }
        // Paste from clipboard pane always targets the app's InputConnection, even
        // during edit mode. Use sendTextDirect() to bypass edit/search/emoji routing.
        sendTextDirect(content)
    }

    /**
     * Paste media content via InputConnection.commitContent (API 25+).
     * Uses FileProvider to generate a content:// URI from the internal media file path,
     * then sends it to the target app via commitContent. Falls back to placing
     * the media URI on the system clipboard if commitContent fails.
     */
    override fun paste_media_from_clipboard_pane(
        mimeType: String,
        mediaPath: String,
        isPrivate: Boolean,
    ): Boolean {
        if (recv.isClipboardSearchMode()) {
            recv.exitClipboardSearchMode()
        }
        val context = recv.getContext() ?: return false
        val editorInfo = recv.getCurrentEditorInfo() ?: return false
        val conn = recv.getCurrentInputConnection() ?: return false

        return try {
            val mediaManager = ClipboardMediaManager(context)
            val file = mediaManager.getMediaFile(mediaPath)
            if (!file.exists()) {
                Log.w(TAG, "Media file not found for paste: $mediaPath")
                return false
            }

            val contentUri = androidx.core.content.FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                file
            )

            if (Build.VERSION.SDK_INT >= 25) {
                // commitContent is the standard IME→app media insertion API (API 25+)
                val description = android.content.ClipDescription(mediaPath, arrayOf(mimeType))
                val inputContentInfo = androidx.core.view.inputmethod.InputContentInfoCompat(
                    contentUri, description, null
                )
                val flags = androidx.core.view.inputmethod.InputConnectionCompat.INPUT_CONTENT_GRANT_READ_URI_PERMISSION
                val committed = androidx.core.view.inputmethod.InputConnectionCompat.commitContent(
                    conn, editorInfo, inputContentInfo, flags, null
                )
                if (committed) {
                    Log.d(TAG, "commitContent succeeded for $mimeType")
                    return true
                }
                Log.d(TAG, "commitContent returned false, falling back to system clipboard")
            }

            // #156 §5.6 / ARC-001: a PRIVATE entry must FAIL here, never fall back — the
            // whole point of private copy is that the OS clipboard (readable by the
            // foreground app, system processes and other clipboard managers) never sees
            // the content. The caller surfaces "can't paste here" feedback.
            if (isPrivate) {
                Log.w(TAG, "commitContent unavailable for private media entry; refusing system-clipboard fallback")
                return false
            }

            // Fallback: place media URI on system clipboard with read permission
            val clip = android.content.ClipData.newUri(
                context.contentResolver, mediaPath, contentUri
            )
            // ClipDescription#setExtras requires API 24 — always available since minSdk 24
            // (ARC-113), so the guard below is vestigial (always true) and retained as-is.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                clip.description.extras = android.os.PersistableBundle().apply {
                    putString("android.content.extra.MIME_TYPES", mimeType)
                }
            }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(clip)
            Log.d(TAG, "Media placed on system clipboard as fallback")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to paste media: ${e.message}", e)
            false
        }
    }

    /** Update [mods] to be consistent with the [mods], sending key events if needed. */
    private fun updateMetaState(mods: Pointers.Modifiers) {
        // Released modifiers
        var it = this.mods.diff(mods)
        while (it.hasNext()) {
            sendMetaKeyForModifier(it.next(), false)
        }
        // Activated modifiers
        it = mods.diff(this.mods)
        while (it.hasNext()) {
            sendMetaKeyForModifier(it.next(), true)
        }
        this.mods = mods
    }

    private fun sendMetaKey(eventCode: Int, metaFlags: Int, down: Boolean) {
        if (down) {
            metaState = metaState or metaFlags
            sendKeyevent(KeyEvent.ACTION_DOWN, eventCode, metaState)
        } else {
            sendKeyevent(KeyEvent.ACTION_UP, eventCode, metaState)
            metaState = metaState and metaFlags.inv()
        }
    }

    private fun sendMetaKeyForModifier(kv: KeyValue, down: Boolean) {
        when (kv.getKind()) {
            KeyValue.Kind.Modifier -> {
                when (kv.getModifier()) {
                    KeyValue.Modifier.CTRL -> sendMetaKey(
                        KeyEvent.KEYCODE_CTRL_LEFT,
                        KeyEvent.META_CTRL_LEFT_ON or KeyEvent.META_CTRL_ON,
                        down
                    )
                    KeyValue.Modifier.ALT -> sendMetaKey(
                        KeyEvent.KEYCODE_ALT_LEFT,
                        KeyEvent.META_ALT_LEFT_ON or KeyEvent.META_ALT_ON,
                        down
                    )
                    KeyValue.Modifier.SHIFT -> sendMetaKey(
                        KeyEvent.KEYCODE_SHIFT_LEFT,
                        KeyEvent.META_SHIFT_LEFT_ON or KeyEvent.META_SHIFT_ON,
                        down
                    )
                    KeyValue.Modifier.META -> sendMetaKey(
                        KeyEvent.KEYCODE_META_LEFT,
                        KeyEvent.META_META_LEFT_ON or KeyEvent.META_META_ON,
                        down
                    )
                    else -> {}
                }
            }
            else -> {}
        }
    }

    fun send_key_down_up(keyCode: Int) {
        send_key_down_up(keyCode, metaState)
    }

    /** Ignores currently pressed system modifiers. */
    fun send_key_down_up(keyCode: Int, metaState: Int) {
        sendKeyevent(KeyEvent.ACTION_DOWN, keyCode, metaState)
        sendKeyevent(KeyEvent.ACTION_UP, keyCode, metaState)
    }

    private fun sendKeyevent(eventAction: Int, eventCode: Int, metaState: Int) {
        val conn = recv.getCurrentInputConnection() ?: return
        conn.sendKeyEvent(
            KeyEvent(
                1, 1, eventAction, eventCode, 0,
                metaState, KeyCharacterMap.VIRTUAL_KEYBOARD, 0,
                KeyEvent.FLAG_SOFT_KEYBOARD or KeyEvent.FLAG_KEEP_TOUCH_MODE
            )
        )
        if (eventAction == KeyEvent.ACTION_UP) {
            autocap.event_sent(eventCode, metaState)
            if (eventCode == KeyEvent.KEYCODE_DEL || eventCode == KeyEvent.KEYCODE_FORWARD_DEL ||
                eventCode == KeyEvent.KEYCODE_ENTER) noteMutation(conn, mayDelete = true)
        }
    }

    override fun onPolishSymbol(c: Char) {
        cursorWordCapitalization.disarm()
        sendTextInternal(c.toString(), isKeyRepeat = false, literalSymbol = true)
    }

    private fun sendText(text: CharSequence, isKeyRepeat: Boolean = false) {
        sendTextInternal(text, isKeyRepeat, literalSymbol = false)
    }

    private fun sendTextInternal(text: CharSequence, isKeyRepeat: Boolean, literalSymbol: Boolean) {
        val boundary = dictionaryBoundary
        dictionaryBoundary = null
        // Tag dialog mode — highest priority modal overlay
        if (recv.isClipboardTagMode()) {
            recv.insertToClipboardTag(text.toString())
            return
        }

        // Bug #1 fix: check edit mode BEFORE search mode — edit takes priority.
        // Primary defense is mutual exclusion (entering edit clears search), but
        // checking edit first guards against timing races.
        if (recv.isClipboardEditMode()) {
            recv.insertToClipboardEdit(text.toString())
            return
        }

        // Route to clipboard search box if in search mode
        if (recv.isClipboardSearchMode()) {
            recv.appendToClipboardSearch(text.toString())
            return
        }

        // #41 v5: Route to emoji search EditText when emoji pane is open
        if (recv.isEmojiPaneOpen()) {
            recv.appendToEmojiSearch(text.toString())
            return
        }

        // Route to GIF search EditText when GIF pane is open
        if (recv.isGifPaneOpen()) {
            recv.appendToGifSearch(text.toString())
            return
        }

        val conn = recv.getCurrentInputConnection() ?: return

        if (reviewTyping?.invoke(text.toString()) == true) {
            lastTypedChar = '\u0000'
            autocap.typed(text)
            return
        }

        // #151 TSR: consult-and-clear the owed-trailing-space state on EVERY keystroke.
        // Non-null means a composing-less editor dropped the trailing space of the last
        // suggestion commit (dropped-space cursor signature, see
        // PredictionContextTracker.markTrailingSpaceWatch) — only an alphanumeric
        // single char earns the repair (below); any other keystroke just cleared it.
        val needsBoundary = boundary != null && boundary.connection === conn &&
            text.firstOrNull()?.isLetterOrDigit() == true &&
            (boundary.position < 0 || PredictionContextTracker.currentCursorPosition(conn) == boundary.position) &&
            conn.getSelectedText(0).isNullOrEmpty() &&
            conn.getTextBeforeCursor(boundary.word.length, 0)?.toString() == boundary.word
        val owedTrailingSpaceWord = recv.takeOwedTrailingSpace()

        // Double-space-to-period: If typing space after space within threshold, replace with ". "
        // Skip if: feature disabled, key repeat (long press), or previous char wasn't alphanumeric
        val currentTime = System.currentTimeMillis()
        var textToCommit = text
        // A formatter-added space is re-marked pending AFTER the commit below.
        var reMarkAutoSpaceAfterCommit = false
        var commaBoundary: String? = null
        val currentLabel = hostLabel?.takeIf { it.connection === conn }
        var beginsHostLabel = false
        val config = Config.globalConfig()
        val editor = recv.getCurrentEditorInfo()
        val automaticSpacing = editor != null
        val attachPeriod = EditorSpacingPolicy.keepPeriodAttached(editor)
        if (!literalSymbol && text == "." && dot?.let { validDot(conn,it) } == true) {
            dot = null
            return
        }
        // Only recase a title in a verified sequence after automatic Shift.
        if (autocap.typedStreet && !isKeyRepeat && config.smart_punctuation &&
            (text == " " || text == ".") && Build.VERSION.SDK_INT >= 34 &&
            learningHooks?.polishProse(editor) == true && !needsBoundary) {
            val word = learningHooks?.polishTypedToken()
            if (word != null && commitStreetTitle(conn,word,text == " ")) return
        }
        val typedDot = if (text == " " && !isKeyRepeat && config.smart_punctuation &&
            learningHooks?.polishProse(editor) == true) learningHooks?.polishTypedToken()?.takeIf { word ->
            PolishAbbreviation.eligible(word) && runCatching {
                val left = conn.getTextBeforeCursor(48,0)?.toString() ?: return@runCatching false
                PolishAbbreviation.typedPeriod(left,word) &&
                    conn.getSelectedText(0).isNullOrEmpty() && conn.getTextAfterCursor(1,0)?.isEmpty() == true
            }.getOrDefault(false)
        } else null
        if (automaticSpacing && config.double_space_to_period && !isKeyRepeat &&
            text.length == 1 && text[0] == ' ' && lastTypedChar == ' ' &&
            (currentTime - lastTypedTimestamp) < doubleSpaceThresholdMs) {
            // Only trigger if the character before the first space was alphanumeric
            // This prevents ". ." or ", ." sequences.
            // Audit A-5: verify at use that a space ACTUALLY precedes the cursor.
            // `lastTypedChar` is handler-local memory — backspace, cursor moves, and
            // swipe/suggestion commits never reset it, so trusting it alone made
            // space→backspace→space delete a LETTER ("hix"→"hi. ") and turned the
            // auto-space after a swipe commit into an unrequested period.
            val textBefore = conn.getTextBeforeCursor(2, 0)
            val spacePrecedesCursor = textBefore?.length == 2 && textBefore[1] == ' '
            val charBeforeSpace = textBefore?.getOrNull(0)
            if (spacePrecedesCursor && charBeforeSpace != null && charBeforeSpace.isLetterOrDigit()) {
                // Delete the previous space and insert ". "
                conn.deleteSurroundingText(1, 0)
                textToCommit = if (attachPeriod) "." else ". "
                // Reset tracking to prevent triple-space weirdness
                lastTypedChar = '.'
            }
        } else if (text.length == 1) {
            val char = text[0]

            if (!literalSymbol && automaticSpacing && config.smart_punctuation && SmartAutoSpace.isFormattingPunctuation(char)) {
                val before = conn.getTextBeforeCursor(500, 0)?.toString()
                if (char == '.' && !SuggestionBar.isPasswordField(editor)) {
                    val token = before?.trimEnd(' ')
                    beginsHostLabel = token?.substringAfterLast(' ')?.equals("www", ignoreCase = true) == true ||
                        SmartAutoSpace.continuesUrl(token) ||
                        (currentLabel != null && currentLabel.text.isNotEmpty() && token == currentLabel.text)
                }
                val literalPeriod = beginsHostLabel || char == '.' && (attachPeriod ||
                    periodContinuesAddress(conn, before, editor))
                val edit = SmartAutoSpace.punctuationEdit(
                    char, before, conn.getTextAfterCursor(1, 0)?.toString(),
                    (config.edit_behavior ?: EditBehaviorOptions()).punctuationRemoveSpace,
                    (config.edit_behavior ?: EditBehaviorOptions()).punctuationAddSpace && !literalPeriod
                ) ?: if (char == '\'' && (config.edit_behavior ?: EditBehaviorOptions()).punctuationRemoveSpace && SmartAutoSpace.isSwallowEligible(
                        recv.wasLastSpaceAutoInserted(), recv.getAutoSpaceStampedPosition(),
                        before?.lastOrNull(), PredictionContextTracker.currentCursorPosition(conn))) {
                    // Retain lexical apostrophe attachment after an automatic swipe space,
                    // without introducing a space inside kids'/O'Connor.
                    SmartAutoSpace.PunctuationEdit(1, char.toString(), false)
                } else null
                // If deletion is refused, commit the literal key instead of claiming success.
                if (edit != null && (edit.deleteBefore == 0 ||
                        conn.deleteSurroundingText(edit.deleteBefore, 0))) {
                    val closeList = char in ")]" && !isKeyRepeat && before != null &&
                        PolishKeys.closesList(before.dropLast(edit.deleteBefore)) &&
                        learningHooks?.polishProse(editor) == true && conn.getSelectedText(0).isNullOrEmpty() &&
                        conn.getTextAfterCursor(1,0)?.isEmpty() == true
                    textToCommit = if (closeList) "." + edit.text else edit.text
                    reMarkAutoSpaceAfterCommit = edit.addedSpace
                    if (char == ',' && (config.edit_behavior ?: EditBehaviorOptions()).punctuationAddSpace) {
                        commaBoundary = before?.dropLast(edit.deleteBefore)?.takeLast(16)?.plus(char)
                    }
                }
            }

            // v1.2.7/SAS-1: Any other single-char input invalidates the pending
            // auto-space (flag + position stamp), cleared AFTER the swallow check.
            // The new punctuation plan uses actual context even after a manual space.
            recv.setLastSpaceAutoInserted(false)

            lastTypedChar = char
        } else {
            // SAS-1: multi-char input (macros, emoji strings) invalidates too
            recv.setLastSpaceAutoInserted(false)
            lastTypedChar = '\u0000' // Reset on multi-char input
        }
        if (typedDot != null) {
            textToCommit = ". "
            reMarkAutoSpaceAfterCommit = true
        }
        lastTypedTimestamp = currentTime

        // SAS-1: capture the pre-commit cursor position for the chaining stamp
        // (after the swallow deletion above, right before the commit)
        val preCommitPos =
            if (reMarkAutoSpaceAfterCommit) PredictionContextTracker.currentCursorPosition(conn)
            else -1

        // #151 TSR: repair the editor-dropped trailing space. Verify at use — the text
        // before the cursor must still read exactly the committed word (no space after
        // it, cursor still there); then the owed space rides in the SAME commit as the
        // char ("<space><char>") because a separate " " commit ends in a space and
        // would be mangled by the very editors this repairs. The typed-word tracking
        // below (autocap/handle_text_typed) still sees the bare char — the space is an
        // editor-text repair, not a typed character (the word context was already
        // committed at suggestion time).
        val repairOwedSpace = owedTrailingSpaceWord != null && EditorSpacingPolicy.allowsAutomaticSpacing(editor,
            (config.edit_behavior ?: EditBehaviorOptions()).formatSearchFields) &&
            text.length == 1 && text[0].isLetterOrDigit() &&
            conn.getTextBeforeCursor(owedTrailingSpaceWord.length, 0)?.toString() ==
            owedTrailingSpaceWord
        if (owedTrailingSpaceWord != null && BuildConfig.ENABLE_VERBOSE_LOGGING) {
            Log.d(
                TAG,
                if (repairOwedSpace) {
                    "TSR: inserting owed trailing space before keystroke (verified at use)"
                } else {
                    "TSR: owed space taken but NOT inserted (alnum=" +
                        "${text.length == 1 && text[0].isLetterOrDigit()}, verify failed?)"
                }
            )
        }

        if (!literalSymbol && !isKeyRepeat && textToCommit.length == 1 &&
            textToCommit[0].isLowerCase() && autocap.initialBeforeCallback()) {
            textToCommit = textToCommit[0].uppercaseChar().toString()
        }
        val accepted = conn.commitText(if (repairOwedSpace || needsBoundary) " $textToCommit" else textToCommit, 1)
        noteEditorTextMutation(conn)
        if (accepted && !repairOwedSpace && !needsBoundary) {
            hostLabel = when {
                beginsHostLabel && textToCommit == "." -> HostLabel(conn, "")
                currentLabel != null && currentLabel.text.length < 63 && textToCommit.length == 1 &&
                    (textToCommit[0].isLetterOrDigit() || textToCommit[0] == '-') ->
                    HostLabel(conn, currentLabel.text + textToCommit)
                else -> null
            }
        }
        if (accepted && typedDot != null) rememberDot(conn,typedDot,if (preCommitPos >= 0) preCommitPos+2 else -1)
        if (accepted) commaBoundary?.let { expectNextWordBoundary(conn, it) }
        if (reMarkAutoSpaceAfterCommit) {
            // SAS-1: fixes the v1.2.7 clobber where the chain flag was set BEFORE the
            // unconditional clear above and thus never survived — mark AFTER commit.
            recv.markAutoSpacePending(
                if (preCommitPos >= 0) preCommitPos + textToCommit.length else -1
            )
        }
        if (accepted && needsBoundary) {
            autocap.typed(" ")
            recv.handle_text_typed(" ")
        }
        autocap.typed(textToCommit)
        recv.handle_text_typed(textToCommit.toString())
        if (textToCommit.lastOrNull()?.isLetter() != true) autocap.clearWordChoice()
    }

    private fun commitStreetTitle(conn: InputConnection, word: String, spaceKey: Boolean): Boolean {
        if (Build.VERSION.SDK_INT < 34) return false
        val lower = PolishAbbreviation.automaticTitle(word) ?: return false
        val end = runCatching {
            // The cursor-only request asks for zero characters. The title must be
            // present in the same editor snapshot as the caret used to replace it.
            val req = ExtractedTextRequest().apply { hintMaxChars = 48; hintMaxLines = 1 }
            val et = conn.getExtractedText(req,0) ?: return false
            if (et.startOffset < 0 || et.selectionStart < word.length || et.selectionStart != et.selectionEnd ||
                conn.getTextAfterCursor(1,0)?.isEmpty() != true) return false
            val snapshot = et.text ?: return false
            if (et.selectionStart > snapshot.length) return false
            val left = snapshot.subSequence(maxOf(0,et.selectionStart-48),et.selectionStart).toString()
            if (!left.endsWith(word) || !PolishAbbreviation.titleContinuation(lower, left.dropLast(word.length))) return false
            if (conn.getTextBeforeCursor(left.length,0)?.toString() != left) return false
            et.startOffset + et.selectionStart
        }.getOrNull() ?: return false
        val addSpace = spaceKey || (Config.globalConfig().edit_behavior ?: EditBehaviorOptions()).punctuationAddSpace
        val dot = !spaceKey || !PolishAbbreviation.bareTitleCommit(lower)
        val suffix = (if (dot) "." else "") + (if (addSpace) " " else "")
        if (!conn.replaceText(end-word.length,end,lower+suffix,1,null)) return false
        noteEditorTextMutation(conn)
        if (addSpace) {
            if (spaceKey && dot) rememberDot(conn,lower,end+suffix.length)
            recv.markAutoSpacePending(end+suffix.length)
        } else recv.setLastSpaceAutoInserted(false)
        lastTypedChar = if (dot) '.' else ' '
        autocap.clearWordChoice()
        autocap.typed(suffix)
        recv.handle_text_typed(suffix)
        return true
    }

    /**
     * Send text directly to the app's InputConnection, bypassing all mode routing
     * (edit, search, emoji, GIF). Used for clipboard pane paste which always targets
     * the app regardless of current keyboard panel mode.
     */
    private fun sendTextDirect(text: CharSequence) {
        val conn = recv.getCurrentInputConnection() ?: return
        conn.beginBatchEdit()
        conn.commitText(text, 1)
        conn.endBatchEdit()
        noteEditorTextMutation(conn)
    }

    /** See {!InputConnection.performContextMenuAction}. */
    private fun sendContextMenuAction(id: Int) {
        val conn = recv.getCurrentInputConnection() ?: return
        conn.performContextMenuAction(id)
        if (id != android.R.id.copy && id != android.R.id.selectAll) noteMutation(conn, mayDelete = true)
    }

    /**
     * #113: Handle paste with terminal app fallback.
     * performContextMenuAction(paste) doesn't work in terminal emulators (Termux, ConnectBot, etc.)
     * because they don't implement the Android context menu protocol. Send Ctrl+V key event instead,
     * which terminal emulators intercept and handle as paste.
     */
    /**
     * #110: If backspace_undo_swipe is enabled and last input was a swipe,
     * delete the entire swiped word + trailing auto-space in one backspace press.
     * Returns true if the undo was handled, false to fall through to normal backspace.
     */
    private fun handleBackspaceUndoSwipe(): Boolean {
        val config = Config.globalConfig() ?: return false
        if ((config.edit_behavior ?: EditBehaviorOptions()).tapMode != 2) return false
        // #110 fix: Don't check wasLastInputSwipe() — it's cleared by onSuggestionSelected().
        // Instead, defer to autocorrect handler when autocorrect state is present.
        if (recv.getLastAutocorrectOriginalWord() != null) return false

        val swipedWord = recv.getLastAutoInsertedWord() ?: return false
        if (swipedWord.isEmpty()) return false

        val conn = recv.getCurrentInputConnection() ?: return false

        val selection = getCursorPos(conn) ?: return false
        if (selection.selectionStart < 0 || selection.selectionStart != selection.selectionEnd) return false
        val verified = conn.getTextBeforeCursor(swipedWord.length + 2, 0)?.toString() ?: return false
        val withoutSpace = verified.removeSuffix(" ")
        if (!withoutSpace.endsWith(swipedWord) ||
            withoutSpace.length > swipedWord.length && !withoutSpace[withoutSpace.length - swipedWord.length - 1].isWhitespace()) return false
        // Read text before cursor to verify the swiped word is still there
        // and check for trailing auto-space (inserted by auto_space_after_suggestion)
        val beforeCursor = conn.getTextBeforeCursor(swipedWord.length + 1, 0)?.toString() ?: ""
        val charsToDelete = when {
            // Word + trailing auto-space: "hello " → delete 6 chars
            beforeCursor.length > swipedWord.length &&
                beforeCursor.endsWith(" ") &&
                beforeCursor.dropLast(1).endsWith(swipedWord) -> swipedWord.length + 1
            // Word without trailing space: "hello" → delete 5 chars
            beforeCursor.endsWith(swipedWord) -> swipedWord.length
            // Text changed since swipe (cursor moved, user typed) — don't undo
            else -> return false
        }

        if (!conn.deleteSurroundingText(charsToDelete, 0)) return false
        noteMutation(conn, mayDelete = true)

        // Clear swipe tracking and reset prediction state
        // SAS-1: the undone commit's auto-space is gone — invalidate the swallow
        recv.setLastSpaceAutoInserted(false)
        recv.clearSwipeUndoState()
        // W2: the swiped word was rejected — roll its learn back. The connection rides along so
        // the swipe-correction tracker can note where the replacement word must appear.
        learningHooks?.onSwipeWordUndone(swipedWord, conn)
        recv.handle_backspace()
        autocap.event_sent(KeyEvent.KEYCODE_DEL, 0)

        return true
    }

    /**
     * Undo an immediate typed correction, or the explicitly selected autocorrect mode.
     * Keep its existing separator; adding the restored word is a separate bar action.
     */
    private fun handleBackspaceUndoAutocorrect(requireExplicitMode: Boolean = true): Boolean {
        val config = Config.globalConfig() ?: return false
        if (requireExplicitMode && (config.edit_behavior ?: EditBehaviorOptions()).tapMode != 1) return false

        val originalWord = recv.getLastAutocorrectOriginalWord() ?: return false
        val correctedWord = recv.getLastAutoInsertedWord() ?: return false
        if (correctedWord.isEmpty()) return false

        val conn = recv.getCurrentInputConnection() ?: return false

        val selection = getCursorPos(conn) ?: return false
        if (selection.selectionStart < 0 || selection.selectionStart != selection.selectionEnd) return false
        val verified = conn.getTextBeforeCursor(correctedWord.length + 2, 0)?.toString() ?: return false
        val withoutSpace = verified.removeSuffix(" ")
        if (!withoutSpace.endsWith(correctedWord) ||
            withoutSpace.length > correctedWord.length &&
            withoutSpace[withoutSpace.length - correctedWord.length - 1].let {
                it.isLetterOrDigit() || SuggestionHandler.isIntraWordJoiner(it)
            }) return false
        // Verify the corrected word is still at cursor position (handles cursor-move edge case)
        val beforeCursor = conn.getTextBeforeCursor(correctedWord.length + 1, 0)?.toString() ?: ""
        val charsToDelete = when {
            // Word + trailing auto-space: "the " → delete 4 chars
            beforeCursor.length > correctedWord.length &&
                beforeCursor.endsWith(" ") &&
                beforeCursor.dropLast(1).endsWith(correctedWord) -> correctedWord.length + 1
            // Word without trailing space: "the" → delete 3 chars
            beforeCursor.endsWith(correctedWord) -> correctedWord.length
            // Text changed since autocorrect (cursor moved, user typed more) — don't undo
            else -> return false
        }

        // Replace a verified selection in one commit. A refused commit must not first
        // delete the corrected word, unlike a deleteSurroundingText + commit pair.
        val replacement = if (charsToDelete > correctedWord.length) "$originalWord " else originalWord
        val anchor = selection.startOffset + selection.selectionStart
        val start = anchor - charsToDelete
        if (start < 0) return false
        if (Build.VERSION.SDK_INT >= 34) {
            // The token and caret were verified above. A range edit does not need
            // an intermediate selection acknowledgement from the editor.
            if (!conn.replaceText(start, anchor, replacement, 1, null)) return false
        } else {
            var accepted = false
            try {
                conn.beginBatchEdit()
                if (!conn.setSelection(start, anchor)) return false
                val selected = conn.getSelectedText(0)?.toString() ?: run {
                    val snapshot = getCursorPos(conn) ?: return false
                    val from = snapshot.selectionStart
                    val to = snapshot.selectionEnd
                    val text = snapshot.text ?: return false
                    if (from !in 0..text.length || to !in from..text.length ||
                        snapshot.startOffset + from != start || snapshot.startOffset + to != anchor) return false
                    text.subSequence(from, to).toString()
                }
                if (selected != beforeCursor.takeLast(charsToDelete)) return false
                accepted = conn.commitText(replacement, 1)
                if (!accepted) return false
            } finally {
                if (!accepted) conn.setSelection(anchor, anchor)
                conn.endBatchEdit()
            }
        }
        noteMutation(conn, mayDelete = true)

        // Clear all undo state to prevent double-undo
        // SAS-1: text was rewritten by the undo — invalidate the pending auto-space
        recv.setLastSpaceAutoInserted(false)
        recv.clearAutocorrectUndoState()
        // W2: the correction was rejected. Roll it back and — when the restored word is complete
        // (trailing space kept) — learn the original instead, as the bar-tap undo does.
        learningHooks?.onAutocorrectUndone(
            correctedWord, originalWord, originalCompleted = charsToDelete > correctedWord.length
        )
        // This rewrote a word; it did not delete a character from the prediction tracker.
        learningHooks?.onAutocorrectUndoRestored(
            originalWord, conn, recv.getCurrentEditorInfo(),
            originalCompleted = charsToDelete > correctedWord.length,
            expectedCursor = start + replacement.length
        )
        autocap.event_sent(KeyEvent.KEYCODE_DEL, 0)
        return true
    }

    /**
     * #113: Terminal-aware paste. Terminal emulators (Termux, ConnectBot, etc.)
     * don't implement performContextMenuAction, and Ctrl+V via sendKeyEvent()
     * isn't intercepted by their input layer. Instead, read the system clipboard
     * directly and commit the text via InputConnection — the same approach the
     * clipboard popup uses (paste_from_clipboard_pane → sendText → commitText).
     */
    private fun handlePaste() {
        if (TerminalUtils.isTerminalApp(recv.getCurrentEditorInfo())) {
            pasteFromSystemClipboard()
        } else {
            sendContextMenuAction(android.R.id.paste)
        }
    }

    /**
     * Read system clipboard and commit text directly via InputConnection.
     * Works in terminal emulators where performContextMenuAction and Ctrl+V
     * key events are not handled.
     */
    private fun pasteFromSystemClipboard() {
        val conn = recv.getCurrentInputConnection() ?: return
        val ctx = recv.getContext() ?: return
        try {
            val clipboard = ctx.getSystemService(Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
            val clip = clipboard.primaryClip
            if (clip != null && clip.itemCount > 0) {
                val text = clip.getItemAt(0).coerceToText(ctx).toString()
                if (text.isNotEmpty()) {
                    conn.commitText(text, 1)
                } else {
                    Log.d(TAG, "Clipboard is empty")
                }
            } else {
                Log.d(TAG, "No clipboard data available")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to paste from system clipboard", e)
        }
    }

    @SuppressLint("InlinedApi")
    private fun handleEditingKey(ev: KeyValue.Editing) {
        // Route editing operations to clipboard edit field when in inline edit mode
        if (recv.isClipboardEditMode()) {
            when (ev) {
                KeyValue.Editing.PASTE -> recv.pasteToClipboardEdit()
                KeyValue.Editing.CUT -> recv.cutFromClipboardEdit()
                KeyValue.Editing.SELECT_ALL -> recv.selectAllClipboardEdit()
                KeyValue.Editing.CLEAR -> {
                    recv.selectAllClipboardEdit()
                    recv.backspaceClipboardEdit()
                }
                else -> {} // Other editing keys (undo, redo, share) — no-op during inline edit
            }
            return
        }
        when (ev) {
            KeyValue.Editing.COPY_PRIVATE -> handlePrivateCopy()
            KeyValue.Editing.COPY -> if (isSelectionNotEmpty()) sendContextMenuAction(android.R.id.copy)
            KeyValue.Editing.PASTE -> handlePaste()
            KeyValue.Editing.CUT -> if (isSelectionNotEmpty()) sendContextMenuAction(android.R.id.cut)
            KeyValue.Editing.SELECT_ALL -> sendContextMenuAction(android.R.id.selectAll)
            KeyValue.Editing.SHARE -> sendContextMenuAction(android.R.id.shareText)
            KeyValue.Editing.PASTE_PLAIN -> sendContextMenuAction(android.R.id.pasteAsPlainText)
            KeyValue.Editing.UNDO -> sendContextMenuAction(android.R.id.undo)
            KeyValue.Editing.REDO -> sendContextMenuAction(android.R.id.redo)
            KeyValue.Editing.REPLACE -> sendContextMenuAction(android.R.id.replaceText)
            KeyValue.Editing.ASSIST -> sendContextMenuAction(android.R.id.textAssist)
            KeyValue.Editing.AUTOFILL -> sendContextMenuAction(android.R.id.autofill)
            KeyValue.Editing.DELETE_WORD -> send_key_down_up(
                KeyEvent.KEYCODE_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            KeyValue.Editing.FORWARD_DELETE_WORD -> send_key_down_up(
                KeyEvent.KEYCODE_FORWARD_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            KeyValue.Editing.SELECTION_CANCEL -> cancelSelection()
            KeyValue.Editing.DELETE_LAST_WORD -> recv.handle_delete_last_word()
            KeyValue.Editing.CURSOR_DOC_START -> send_key_down_up(
                KeyEvent.KEYCODE_MOVE_HOME,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            KeyValue.Editing.CURSOR_DOC_END -> send_key_down_up(
                KeyEvent.KEYCODE_MOVE_END,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            KeyValue.Editing.CLEAR -> {
                val conn = recv.getCurrentInputConnection() ?: return
                conn.beginBatchEdit()
                conn.performContextMenuAction(android.R.id.selectAll)
                conn.commitText("", 1)
                conn.endBatchEdit()
            }
        }
    }

    /**
     * #156 Private copy (in-IME entry point A): store the current selection into CleverKeys'
     * clipboard DB marked private via the shared [PrivateCopyDispatch]. NEVER touches the OS
     * clipboard (delegates to [ClipboardHistoryService.privateCopy], the no-setPrimaryClip path).
     * Feedback via the suggestion bar (Toasts are IME-suppressed on 13+). Dispatch logic is shared
     * with the editing-pane surface so the two cannot drift.
     */
    private fun handlePrivateCopy() {
        // Without a Context there is no service to store into and no resources to word the
        // feedback in; only receivers with no UI (tests) return null, so stay silent.
        val ctx = recv.getContext() ?: return
        val ic = recv.getCurrentInputConnection() ?: run {
            recv.showPrivateCopyFeedback(
                ctx.getString(PrivateCopyDispatch.Outcome.NO_SELECTION.messageRes)
            )
            return
        }
        PrivateCopyDispatch.execute(ctx, ic, recv.getCurrentEditorInfo()) { message ->
            recv.showPrivateCopyFeedback(message)
        }
    }

    /**
     * Handle timestamp key: format current date/time and insert as text.
     * Uses Java DateTimeFormatter patterns (e.g., "yyyy-MM-dd", "HH:mm:ss").
     * Requires Android API 26+ for java.time APIs.
     */
    private fun handleTimestampKey(format: KeyValue.TimestampFormat) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            // Fallback for API < 26: use SimpleDateFormat
            try {
                val sdf = java.text.SimpleDateFormat(format.pattern, java.util.Locale.getDefault())
                val formattedTime = sdf.format(java.util.Date())
                sendText(formattedTime)
            } catch (e: Exception) {
                android.util.Log.w("KeyEventHandler", "Invalid timestamp format: ${format.pattern}", e)
                sendText(format.pattern) // Fall back to showing the pattern itself
            }
            return
        }

        // API 26+: Use modern java.time API
        try {
            val formatter = DateTimeFormatter.ofPattern(format.pattern)
            val now = LocalDateTime.now()
            val formattedTime = now.format(formatter)
            sendText(formattedTime)
        } catch (e: Exception) {
            android.util.Log.w("KeyEventHandler", "Invalid timestamp format: ${format.pattern}", e)
            sendText(format.pattern) // Fall back to showing the pattern itself
        }
    }

    /** Some editors expose just the current label through getTextBeforeCursor. */
    private fun periodContinuesAddress(conn: InputConnection, before: String?, editor: EditorInfo?): Boolean {
        val visible = before?.trimEnd(' ') ?: return false
        if (SmartAutoSpace.continuesUrl(visible)) return true
        // A short, isolated label could have lost its prefix. Only trust a second read if
        // it agrees with the original suffix at a collapsed selection.
        if (visible.length !in 1..63 || visible.any { !it.isLetterOrDigit() && it != '-' } ||
            SuggestionBar.isPasswordField(editor)) return false
        fun confirms(text: CharSequence?, start: Int, end: Int): Boolean {
            if (text == null || start != end || start !in 1..text.length) return false
            val prefix = text.subSequence((start - 256).coerceAtLeast(0), start).toString()
            return prefix.endsWith(before) && SmartAutoSpace.continuesUrl(prefix.trimEnd(' '))
        }
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            val matches = runCatching {
                conn.getSurroundingText(256, 0, 0)?.let {
                    confirms(it.text, it.selectionStart, it.selectionEnd)
                }
            }.getOrNull()
            if (matches == true) return true
        }
        return runCatching {
            val request = addressContextRequest ?: ExtractedTextRequest().apply {
                hintMaxChars = 256
                hintMaxLines = 1
                addressContextRequest = this
            }
            conn.getExtractedText(request, 0)?.let { confirms(it.text, it.selectionStart, it.selectionEnd) }
        }.getOrNull() == true
    }

    /** Query the cursor position. The extracted text is empty. Returns [null] if
     * the editor doesn't support this operation. */
    private fun getCursorPos(conn: InputConnection): ExtractedText? {
        if (moveCursorReq == null) {
            moveCursorReq = ExtractedTextRequest()
            moveCursorReq!!.hintMaxChars = 0
        }
        return conn.getExtractedText(moveCursorReq, 0)
    }

    /** [r] might be negative, in which case the direction is reversed. */
    private fun handleSlider(s: KeyValue.Slider, r: Int, keyDown: Boolean) {
        // In clipboard edit mode, route cursor movements to the inline EditText
        if (recv.isClipboardEditMode()) {
            val keyCode = when (s) {
                KeyValue.Slider.Cursor_left -> KeyEvent.KEYCODE_DPAD_LEFT
                KeyValue.Slider.Cursor_right -> KeyEvent.KEYCODE_DPAD_RIGHT
                KeyValue.Slider.Cursor_up -> KeyEvent.KEYCODE_DPAD_UP
                KeyValue.Slider.Cursor_down -> KeyEvent.KEYCODE_DPAD_DOWN
                else -> null
            }
            if (keyCode != null) {
                // Dispatch once per repeat unit so slider distance maps to cursor steps
                repeat(kotlin.math.abs(r).coerceAtLeast(1)) {
                    recv.dispatchKeyToClipboardEdit(keyCode)
                }
            }
            // Audit A-4: edit mode is MODAL — nothing may fall through to the app's
            // InputConnection. Selection_cursor_* used to slip past the `when` above and
            // reach moveCursorSel(), silently moving the hidden target field's selection.
            // The dispatchKeyToClipboardEdit seam carries no meta state, so shift+DPAD
            // selection inside the edit field isn't expressible there; swallow instead.
            // TODO: extend the edit-dispatch seam with meta state to support selection
            // sliders inside the clipboard edit field.
            return
        }
        when (s) {
            KeyValue.Slider.Cursor_left -> moveCursor(-r)
            KeyValue.Slider.Cursor_right -> moveCursor(r)
            KeyValue.Slider.Cursor_up -> moveCursorVertical(-r)
            KeyValue.Slider.Cursor_down -> moveCursorVertical(r)
            KeyValue.Slider.Selection_cursor_left -> moveCursorSel(r, true, keyDown)
            KeyValue.Slider.Selection_cursor_right -> moveCursorSel(r, false, keyDown)
        }
    }

    /** Move the cursor right or left, if possible without sending key events.
     * Unlike arrow keys, the selection is not removed even if shift is not on.
     * Falls back to sending arrow keys events if the editor do not support
     * moving the cursor or a modifier other than shift is pressed. */
    private fun moveCursor(d: Int) {
        val conn = recv.getCurrentInputConnection() ?: return
        val et = getCursorPos(conn)

        if (et != null && canSetSelection(conn)) {
            var selStart = et.selectionStart
            var selEnd = et.selectionEnd

            // Continue expanding the selection even if shift is not pressed
            if (selEnd != selStart) {
                selEnd += d
                if (selEnd == selStart) { // Avoid making the selection empty
                    selEnd += d
                }
            } else {
                selEnd += d
                // Leave 'selStart' where it is if shift is pressed
                if ((metaState and KeyEvent.META_SHIFT_ON) == 0) {
                    selStart = selEnd
                }
            }

            if (conn.setSelection(selStart, selEnd)) {
                return // Fallback to sending key events if [setSelection] failed
            }
        }
        moveCursorFallback(d)
    }

    /** Move one of the two side of a selection. If [selLeft] is true, the left
     * position is moved, otherwise the right position is moved. */
    private fun moveCursorSel(d: Int, selLeft: Boolean, keyDown: Boolean) {
        // d==0 is degenerate: the do/while below only mutates by d, so an empty
        // selection would never satisfy (selStart != selEnd) and loop forever.
        if (d == 0) return
        val conn = recv.getCurrentInputConnection() ?: return
        val et = getCursorPos(conn)

        if (et != null && canSetSelection(conn)) {
            var selStart = et.selectionStart
            var selEnd = et.selectionEnd

            // Reorder the selection when the slider has just been pressed. The
            // selection might have been reversed if one end crossed the other end
            // with a previous slider.
            if (keyDown && selStart > selEnd) {
                selStart = et.selectionEnd
                selEnd = et.selectionStart
            }

            do {
                if (selLeft) {
                    selStart += d
                } else {
                    selEnd += d
                }
                // Move the cursor twice if moving it once would make the selection
                // empty and stop selection mode.
            } while (selStart == selEnd)

            if (conn.setSelection(selStart, selEnd)) {
                return // Fallback to sending key events if [setSelection] failed
            }
        }
        moveCursorFallback(d)
    }

    /** Returns whether the selection can be set using [conn.setSelection()].
     * This can happen on Termux or when system modifiers are activated for example. */
    private fun canSetSelection(conn: InputConnection): Boolean {
        val systemMods = KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON or KeyEvent.META_META_ON
        return !moveCursorForceFallback && (metaState and systemMods) == 0
    }

    private fun moveCursorFallback(d: Int) {
        if (d < 0) {
            sendKeyDownUpRepeat(KeyEvent.KEYCODE_DPAD_LEFT, -d)
        } else {
            sendKeyDownUpRepeat(KeyEvent.KEYCODE_DPAD_RIGHT, d)
        }
    }

    /** Move the cursor up and down. This sends UP and DOWN key events that might
     * make the focus exit the text box. */
    private fun moveCursorVertical(d: Int) {
        if (d < 0) {
            sendKeyDownUpRepeat(KeyEvent.KEYCODE_DPAD_UP, -d)
        } else {
            sendKeyDownUpRepeat(KeyEvent.KEYCODE_DPAD_DOWN, d)
        }
    }

    private fun evaluateMacro(keys: Array<KeyValue>) {
        if (keys.isEmpty()) return

        // Ignore modifiers that are activated at the time the macro is evaluated
        mods_changed(Pointers.Modifiers.EMPTY)
        evaluateMacroLoop(keys, 0, Pointers.Modifiers.EMPTY, autocap.pause())
    }

    /** Evaluate the macro asynchronously to make sure events are processed in the right order.
     * Always applies a delay between keys to avoid race conditions. */
    private fun evaluateMacroLoop(
        keys: Array<KeyValue>,
        i: Int,
        mods: Pointers.Modifiers,
        autocapPaused: Boolean
    ) {
        var currentI = i
        var currentMods = mods

        val kv = KeyModifier.modify(keys[currentI], currentMods)
        if (kv != null) {
            if (kv.hasFlagsAny(KeyValue.FLAG_LATCH)) {
                // Non-special latchable keys clear latched modifiers
                if (!kv.hasFlagsAny(KeyValue.FLAG_SPECIAL)) {
                    currentMods = Pointers.Modifiers.EMPTY
                }
                currentMods = currentMods.with_extra_mod(kv)
            } else {
                key_down(kv, false)
                key_up(kv, currentMods)
                currentMods = Pointers.Modifiers.EMPTY
            }
        }

        currentI++
        if (currentI >= keys.size) {
            // Stop looping
            autocap.unpause(autocapPaused)
        } else {
            // Always add a delay before sending the next key to avoid race conditions
            // causing keys to be handled in the wrong order. KeyEvent handling is
            // scheduled differently than other edit functions, so consistent delay
            // ensures proper ordering for all key types.
            recv.getHandler().postDelayed({
                evaluateMacroLoop(keys, currentI, currentMods, autocapPaused)
            }, 1000 / 30)
        }
    }

    /** Repeat calls to [send_key_down_up]. */
    private fun sendKeyDownUpRepeat(eventCode: Int, repeat: Int) {
        var remaining = repeat
        while (remaining-- > 0) {
            send_key_down_up(eventCode)
        }
    }

    private fun cancelSelection() {
        val conn = recv.getCurrentInputConnection() ?: return
        val et = getCursorPos(conn) ?: return
        val curs = et.selectionStart

        // Notify the receiver as Android's [onUpdateSelection] is not triggered.
        if (conn.setSelection(curs, curs)) {
            recv.selection_state_changed(false)
        }
    }

    private fun isSelectionNotEmpty(): Boolean {
        val conn = recv.getCurrentInputConnection() ?: return false
        return conn.getSelectedText(0) != null
    }

    /** Workaround some apps which answers to [getExtractedText] but do not react
     * to [setSelection] while returning [true]. */
    private fun shouldMoveCursorForceFallback(info: EditorInfo): Boolean {
        // This catch Acode: which sets several variations at once.
        if ((info.inputType and InputType.TYPE_MASK_VARIATION and InputType.TYPE_TEXT_VARIATION_PASSWORD) != 0) {
            return true
        }
        // Godot editor: Doesn't handle setSelection() but returns true.
        return info.packageName.startsWith("org.godotengine.editor")
    }

    /**
     * Notify auto-capitalization system that text was typed/inserted.
     * Call this when inserting text from sources other than sendText() (e.g., swipe predictions).
     * This ensures auto-cap triggers after period, exclamation, etc.
     */
    fun notifyTextTyped(text: CharSequence) {
        autocap.typed(text)
    }

    /**
     * Learning-bookkeeping events only this class can observe (learning-system audit
     * 2026-09-26, W2/W5): the #110 backspace undos, and Enter / the IME action, none of which
     * travel through the typed-text path the learn funnel listens to.
     *
     * Deliberately NOT part of [IReceiver]: IReceiver is the KeyEventHandler → KeyboardReceiver
     * input-routing seam (proxied member-by-member by KeyEventReceiverBridge), and these are
     * notifications to the prediction layer. The service wires the SuggestionHandler in directly.
     */
    interface LearningHooks {
        fun polishProse(info: EditorInfo?): Boolean = false
        fun polishTypedToken(): String? = null
        /** Enter or the IME action is about to be sent; [ic] still ends with the typed word. */
        fun onEditorWordBoundary(ic: InputConnection?)

        /**
         * Backspace deleted the just-swiped [word] (#110 swipe undo). [ic] is the editor AFTER the
         * deletion — the swipe-correction tracker reads the text before the cursor from it to know
         * where the replacement word must appear (null when there is none).
         */
        fun onSwipeWordUndone(word: String, ic: InputConnection?)

        /**
         * Backspace reverted [correctedWord] to [originalWord] (#110 autocorrect undo).
         * [originalCompleted] is true when the restored word kept its trailing space.
         */
        fun onAutocorrectUndone(correctedWord: String, originalWord: String, originalCompleted: Boolean)

        /** Default character mode has one exception: the immediately preceding typed correction. */
        fun canUndoTypedAutocorrect(ic: InputConnection?, info: EditorInfo?): Boolean = false

        /** Publish the restored live token without going through ordinary character deletion. */
        fun onAutocorrectUndoRestored(originalWord: String, ic: InputConnection,
            info: EditorInfo?, originalCompleted: Boolean, expectedCursor: Int) {}
    }

    interface IReceiver {
        fun onWordCapitalizationChanged(cursor: Int) {}
        fun handle_event_key(ev: KeyValue.Event)
        fun set_shift_state(state: Boolean, lock: Boolean)
        fun set_compose_pending(pending: Boolean)
        fun selection_state_changed(selectionIsOngoing: Boolean)
        fun getCurrentInputConnection(): InputConnection?
        fun getCurrentEditorInfo(): EditorInfo? = null // #113: needed for terminal app detection
        fun getContext(): Context? = null // #113: needed for terminal clipboard paste
        fun getHandler(): Handler
        fun handle_text_typed(text: String)
        fun handle_backspace() {} // Default implementation for backward compatibility
        fun handle_delete_last_word() {} // Delete last auto-inserted or typed word
        // Clipboard search mode methods
        fun isClipboardSearchMode(): Boolean = false // Check if clipboard search mode is active
        fun appendToClipboardSearch(text: String) {} // Append text to clipboard search box
        fun backspaceClipboardSearch() {} // Handle backspace in clipboard search
        fun exitClipboardSearchMode() {} // Exit clipboard search mode (clear search box and mode)
        // Clipboard tag dialog — modal overlay, checked before edit mode
        fun isClipboardTagMode(): Boolean = false
        fun insertToClipboardTag(text: String) {}
        fun backspaceClipboardTag() {}
        // Clipboard edit mode — route typing to inline edit field (same pattern as search)
        fun isClipboardEditMode(): Boolean = false
        fun insertToClipboardEdit(text: String) {}
        fun backspaceClipboardEdit() {}
        fun pasteToClipboardEdit() {}
        fun cutFromClipboardEdit() {}
        fun selectAllClipboardEdit() {}
        fun dispatchKeyToClipboardEdit(keyCode: Int) {} // Arrow keys, Enter, etc.
        // #41 v5: Emoji search routes typing to visible EditText (IME can't type into own views)
        fun isEmojiPaneOpen(): Boolean = false // Check if emoji pane is visible
        fun appendToEmojiSearch(text: String) {} // Append text to emoji search EditText
        fun backspaceEmojiSearch() {} // Handle backspace in emoji search
        // GIF search: same pattern — route typing to GIF search EditText
        fun isGifPaneOpen(): Boolean = false
        fun appendToGifSearch(text: String) {}
        fun backspaceGifSearch() {}
        // v1.2.7: Smart punctuation - track if last space was auto-inserted
        fun wasLastSpaceAutoInserted(): Boolean = false
        fun setLastSpaceAutoInserted(value: Boolean) {}
        // SAS-1: position-stamped auto-space pending state (see
        // PredictionContextTracker.markAutoSpacePending / SmartAutoSpace)
        fun getAutoSpaceStampedPosition(): Int = -1
        fun markAutoSpacePending(expectedCursorPosition: Int) {}
        // #151 TSR: consult-and-clear the owed-trailing-space state (see
        // PredictionContextTracker.takeOwedTrailingSpace) — non-null means a
        // composing-less editor dropped the trailing space of the last suggestion
        // commit and the next alphanumeric keystroke owes a leading space.
        fun takeOwedTrailingSpace(): String? = null
        // #110: Backspace undo swipe — check if last input was a swipe and get the word
        fun wasLastInputSwipe(): Boolean = false
        fun getLastAutoInsertedWord(): String? = null
        fun clearSwipeUndoState() {} // Reset swipe tracking after undo
        // #110: Backspace undo autocorrect — expose autocorrect state to KeyEventHandler
        fun getLastAutocorrectOriginalWord(): String? = null
        fun clearAutocorrectUndoState() {}
        // #156: private-copy feedback via the suggestion bar (Toasts are IME-suppressed on 13+).
        fun showPrivateCopyFeedback(message: String) {}
    }

    private inner class AutocapitalisationCallback : Autocapitalisation.Callback {
        override fun update_shift_state(shouldEnable: Boolean, shouldDisable: Boolean) {
            when {
                shouldEnable -> recv.set_shift_state(true, false)
                shouldDisable -> recv.set_shift_state(false, false)
            }
        }
    }

    companion object {
        private const val TAG = "KeyEventHandler"
        private var moveCursorReq: ExtractedTextRequest? = null

        // Key events that should be dispatched to the clipboard edit EditText
        // instead of the app's InputConnection when in edit mode
        private val EDIT_MODE_DISPATCH_KEYS = setOf(
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_MOVE_HOME,
            KeyEvent.KEYCODE_MOVE_END,
        )
    }
}
