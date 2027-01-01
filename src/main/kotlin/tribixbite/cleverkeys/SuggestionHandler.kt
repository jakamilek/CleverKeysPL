package tribixbite.cleverkeys

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import tribixbite.cleverkeys.ai.*
import tribixbite.cleverkeys.langpack.LanguageIntelligenceProvider
import android.util.Log
import android.view.KeyEvent
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.ml.PlaygroundTraceRecorder
import tribixbite.cleverkeys.ml.SwipeMLData
import tribixbite.cleverkeys.autocorrect.AutocorrectContextGuard
import tribixbite.cleverkeys.swipe.SwipeContextRescorer
import tribixbite.cleverkeys.swipe.ctc.CtcLanguageSupport

/**
 * Handles suggestion selection, prediction display, and text completion logic.
 *
 * This class centralizes all logic related to:
 * - Suggestion bar updates and auto-insertion
 * - Prediction results from the swipe/typing engines
 * - Autocorrect for typing and swipe predictions
 * - Context tracking updates
 * - Text replacement and deletion (Termux-aware)
 * - Regular typing prediction updates
 *
 * Responsibilities:
 * - Display predictions in suggestion bar
 * - Auto-insert top predictions after swipe
 * - Handle manual suggestion selection
 * - Apply autocorrect to typed/predicted words
 * - Manage word deletion and replacement
 * - Update context tracker with completed words
 * - Handle Termux mode special cases
 *
 * NOT included (remains in CleverKeysService):
 * - InputMethodService lifecycle methods
 * - View creation and inflation
 * - Configuration management
 *
 * This class is extracted from CleverKeysService.java for better separation of concerns
 * and testability (v1.32.361).
 */
class SuggestionHandler(
    private val context: Context,
    private var config: Config,
    private val contextTracker: PredictionContextTracker,
    private val predictionCoordinator: PredictionCoordinator,
    private val contractionManager: ContractionManager,
    private val keyeventhandler: KeyEventHandler
) : KeyEventHandler.LearningHooks {
    init { TinyPolishRuntime.warm(context, config) }

    private fun tinyFor(info: EditorInfo?): TinyPolishModel? {
        if (!config.polish_tiny_v3 || config.herbert_live_enabled ||
            config.swipe_engine_mode != "polish_hybrid" || info == null ||
            !completionFieldAllowed(info) || !EditorSpacingPolicy.allowsAutomaticSpacing(info, false) ||
            EditorSpacingPolicy.keepPeriodAttached(info) || activeLanguageCode() != "pl") return null
        return when (info.inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT ->
                TinyPolishRuntime.model
            else -> null
        }
    }

    companion object {
        private const val TAG = "SuggestionHandler"

        /**
         * W7 (learning-system audit 2026-09-26): characters that JOIN two letter runs into one
         * word — apostrophes (`don't`, `l'homme`, curly `don’t`) and the hyphen (`co-op`). Same
         * set the #78 editor-scan fallback in [onSuggestionSelected] treats as word characters.
         * The typing tracker still resets its partial at a joiner (prediction behaviour is
         * unchanged); only what reaches the LEARN funnel is joined.
         */
        internal fun isIntraWordJoiner(c: Char): Boolean = c == '\'' || c == '’' || c == '-'

        /** Exact-add is dictionary-only, and belongs to the live full token at the caret. */
        internal fun exactWordMatchesEditor(
            word: String, before: String?, after: String?, selected: String?
        ): Boolean {
            if (word.isEmpty() || before == null || after == null || !selected.isNullOrEmpty()) return false
            fun wordChar(c: Char) = c.isLetterOrDigit() || isIntraWordJoiner(c)
            val prefix = before.takeLastWhile(::wordChar)
            val suffix = after.takeWhile(::wordChar)
            return prefix + suffix == word
        }

        /**
         * W7: the token to learn when a word was typed as `stem` (ending in a joiner, e.g.
         * `don'`) followed by the letter run [word]. Cursor-sync may already have merged the
         * two — it reads the editor, where `don't` is one word — in which case [word] already
         * starts with the stem and is returned as-is.
         */
        internal fun joinedLearnToken(stem: String?, word: String): String = when {
            stem == null -> word
            word.startsWith(stem) -> word
            else -> stem + word
        }

        /** W7: a leading/trailing joiner is punctuation, not part of the word (`kids'` → `kids`). */
        internal fun trimJoiners(token: String): String = token.trim { isIntraWordJoiner(it) }

        /**
         * The Termux terminal's package name — the single detection point for every
         * key-event deletion branch. See [isTermuxEditor] for the ARC-007 decision record.
         */
        const val TERMUX_PACKAGE = "com.termux"

        /**
         * L5: how many chars to read before a parked cursor for next-word
         * context — enough for the [LearningGate.CONTEXT_WINDOW] trailing
         * words plus the sentence tail they sit in.
         */
        private const val EDITOR_PARK_CONTEXT_CHARS = 96

        /**
         * Issue #72: Words that should always be capitalized.
         * Includes "I" and all its contractions.
         */
        private val I_WORDS = setOf("i", "i'm", "i'll", "i'd", "i've")

        /**
         * Apply shift/caps-lock-at-swipe-start transformation to a prediction.
         *
         * v1.33.9: Used for both the auto-inserted top prediction and the alternates shown in
         * the suggestion bar so every entry shares the same casing.
         *
         * WP9 step 3 (2026-07-20): relocated verbatim from InputCoordinator.applyShiftTransformation.
         * SuggestionHandler now OWNS this transform; the swipe request carries the shift state
         * (threaded through handleSwipeTyping → AsyncPredictionHandler → handlePredictionResults)
         * instead of the transform reading InputCoordinator's private fields. Pure (no instance
         * state) so it is a companion function callable by both pipelines during the migration.
         *
         * Semantics (unchanged): caps-lock wins over shift; caps-lock uppercases the whole word;
         * shift capitalizes only the first letter (no-op if already uppercase); neither → verbatim.
         *
         * @param word Prediction word to transform.
         * @param shiftActive True if shift was latched (single tap) when the swipe started.
         * @param shiftLocked True if shift was LOCKED (caps lock) when the swipe started.
         */
        fun applyShiftTransformation(word: String, shiftActive: Boolean, shiftLocked: Boolean): String {
            return when {
                shiftLocked -> {
                    // Caps Lock: uppercase entire word
                    word.uppercase(java.util.Locale.getDefault())
                }
                shiftActive -> {
                    // Shift: capitalize first letter only
                    word.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                    }
                }
                else -> word
            }
        }

        /**
         * Whether the swipe bar may be augmented with generated possessive forms, given the
         * ACTIVE dictionary language.
         *
         * ENGLISH ONLY: [ContractionManager.generatePossessive] applies English `'s` morphology.
         * Before the geometric engine, swipe was QWERTY-only and de-facto English-dominant, so
         * the augmentation ran unconditionally; on non-QWERTY layouts it fabricates junk like
         * "дом's" / "maison's". The gate (`b2d7b908`) therefore also removed possessives from
         * the swipe path for fr/es-on-QWERTY users — deliberate: those forms were wrong there
         * too (audit n-1).
         *
         * A null language (no DictionaryManager yet — early startup, unit contexts) is treated
         * as English, preserving the pre-gate behavior in en-only contexts.
         *
         * Pure + extracted so both sides of the gate are pinned by runPureTests
         * (`PipelineOracleJvmTest`) without standing up a DictionaryManager.
         */
        internal fun shouldAugmentPossessives(activeLanguage: String?): Boolean =
            (activeLanguage ?: "en") == "en"

        /**
         * Whether the candidate at [index] may receive an English possessive form, given the
         * PER-WORD source languages a dual-language decode attaches to its slate (CK-150-024).
         *
         * [shouldAugmentPossessives] answers the same question for a slate whose words all come
         * from one lexicon; it cannot answer it for a merged en+fr slate, where the two candidates
         * sitting side by side need OPPOSITE answers. With `enable_multilang` on, the
         * `CtcRankMerger` output is exactly that slate, and gating it on the primary language
         * gives every French word an English `'s` (en primary) or strips the English words of
         * theirs (fr primary) — both wrong, in the same slate.
         *
         * A null [languages] means "no per-word information", which is every single-language path:
         * the caller keeps using [shouldAugmentPossessives] and this function is not consulted.
         * A non-null but short list yields false for the missing tail — a slate whose language
         * labels ran out is not a slate to apply English morphology to on a guess.
         *
         * Codes are compared after [CtcLanguageSupport.normalize] so a region-tagged `en-GB`
         * still reads as English.
         */
        internal fun shouldAugmentPossessiveAt(languages: List<String>?, index: Int): Boolean {
            if (languages == null) return true
            return CtcLanguageSupport.normalize(languages.getOrNull(index)) == "en"
        }

        /** How many leading bar words the D1 possessive augment considers (clutter bound). */
        internal const val POSSESSIVE_AUGMENT_WINDOW = 3

        /** Score gap below its base at which a D1-generated possessive is appended. */
        internal const val POSSESSIVE_AUGMENT_SCORE_GAP = 10

        /**
         * The D1 possessive forms to APPEND to [predictions] — the pure core of
         * [augmentPredictionsWithPossessives], extracted so the swipe overlay's interaction
         * with it is pinned in `runPureTests` (`ContractionOverlayTest`).
         *
         * For each of the first [POSSESSIVE_AUGMENT_WINDOW] words eligible under
         * [shouldAugmentPossessiveAt], [generate] proposes a possessive; it is returned (score =
         * base − [POSSESSIVE_AUGMENT_SCORE_GAP]) only when no word ALREADY in [predictions]
         * equals it case-insensitively. That dedupe is what keeps a possessive the swipe
         * overlay spliced beside a confident base (`teams` → `team's` at slot 1, see
         * `ContractionOverlay`) from gaining a second copy when a later slot (`team`) generates
         * the same form — and because the result is only ever appended, the augment can never
         * move that spliced copy back to the tail either.
         *
         * @param generate the possessive rule, `ContractionManager.generatePossessive` in
         *   production (null = no possessive for this word).
         * @return (possessive, score) pairs in window order; empty when nothing is added.
         */
        internal fun possessiveAdditions(
            predictions: List<String>,
            scores: List<Int>,
            languages: List<String>?,
            generate: (String) -> String?,
        ): List<Pair<String, Int>> {
            if (predictions.isEmpty()) return emptyList()
            val additions = ArrayList<Pair<String, Int>>(POSSESSIVE_AUGMENT_WINDOW)
            for (i in 0 until minOf(POSSESSIVE_AUGMENT_WINDOW, predictions.size)) {
                // A non-English word in a merged slate must not grow an English `'s`
                // (CK-150-024). The loop CONTINUES rather than breaking: the window is about
                // clutter, and a French rank-1 must not cost the English rank-2 its possessive.
                if (!shouldAugmentPossessiveAt(languages, i)) continue
                val possessive = generate(predictions[i]) ?: continue
                // Checked against the ORIGINAL slate only — behavior-identical to the loop this
                // was extracted from. The slate is already case-insensitively unique (the swipe
                // overlay dedups on emit), so two window words cannot generate the same form.
                if (predictions.any { it.equals(possessive, ignoreCase = true) }) continue
                // Slightly lower score than the base word (the base word is more common).
                additions.add(possessive to scores.getOrElse(i) { 128 } - POSSESSIVE_AUGMENT_SCORE_GAP)
            }
            return additions
        }
    }

    /**
     * Issue #72: Capitalize "I" words if the setting is enabled.
     * Transforms "i" → "I", "i'm" → "I'm", "i'll" → "I'll", etc.
     *
     * @param word Word to potentially capitalize
     * @return Capitalized word if it's an I-word, otherwise unchanged
     */
    /**
     * Reorder the engine slate by learned context, or return it UNTOUCHED.
     *
     * Step 4 of `docs/specs/ctc-context-rescoring-and-tunables.md`. The §3 gates are evaluated
     * here, at the call site, exactly as the other learned-data read paths do:
     *
     *  1. **Feature pref** `swipe_context_rescoring` — default false.
     *  2. **M5 incognito field** — an `IME_FLAG_NO_PERSONALIZED_LEARNING` field must not have its
     *     ranking personalised either. Same contract as next-word.
     *  3. **The master + feature learning gate**, fail-closed on a null config (M2) — applied
     *     inside [WordPredictor.getSwipeContextEvidence], the class that owns the config.
     *  4. **Password fields**: `handleSwipePredictionResults` returns before this for them unless
     *     `swipe_on_password_fields` is on, and in that case it skips this call (audit W8,
     *     2026-09-26 — the earlier "covered structurally" claim missed the opt-in).
     *
     * **A failing gate means the rescorer is NOT CALLED** — not "called with weight zero". The
     * original list references flow onward, which is what makes the learning-OFF output
     * byte-identical to today's rather than merely equal by arithmetic.
     *
     * @param languages optional per-word source languages parallel to [words] (CK-150-024); it is
     *   permuted with them so the possessive gate downstream still reads each word's OWN label.
     * @return the (possibly reordered) words, their scores, their languages, and the index the
     *   promoted candidate came from when context moved rank 1 — null when rank 1 is unchanged.
     */
    private fun rescoreWithContext(
        words: List<String>,
        scores: List<Int>?,
        languages: List<String>?,
    ): RescoredSlate {
        val originalScores = scores ?: emptyList()
        val unchanged = RescoredSlate(words, originalScores, languages, null)

        if (!config.swipe_context_rescoring) return unchanged
        if (!fieldAllowsPersonalizedLearning) return unchanged // M5
        // Parallel lists are the precondition for reordering by permutation; a mismatch means
        // some upstream path built them independently, and silently reordering one would
        // misalign words from their scores.
        if (words.size < 2 || originalScores.size != words.size) return unchanged

        val predictor = predictionCoordinator.getWordPredictor() ?: return unchanged
        val contextWords = contextTracker.getContextWords().toList()
        // null = do not rescore (gate failed, or the stores are cold and a lookup would block the
        // main thread). A list containing `Evidence.NONE` entries means rescore — those candidates
        // simply had nothing learned. See the accessor's KDoc for why the two are distinct.
        val evidence = predictor.getSwipeContextEvidence(words, contextWords) ?: return unchanged

        val order = SwipeContextRescorer.rescoreOrder(originalScores, evidence)
        // The rescorer returns the identity permutation whenever nothing was learned, so this
        // check keeps the untouched-references guarantee without depending on that being true.
        if (order == words.indices.toList()) return unchanged

        vlog { "SWIPE context rescoring reordered the slate: $order" }
        return RescoredSlate(
            order.map { words[it] },
            order.map { originalScores[it] },
            // Same permutation, so word[i] and language[i] stay the same candidate. Only applied
            // when the label list actually covers the slate; a mismatched-length list is dropped
            // rather than silently re-associated (CK-150-024).
            languages?.takeIf { it.size == words.size }?.let { labels -> order.map { labels[it] } },
            order.first().takeIf { it != 0 },
        )
    }

    /**
     * The slate as it leaves [rescoreWithContext] — words, scores and the optional per-word source
     * languages, all in the SAME order, plus the origin index of a context-promoted rank 1.
     *
     * [languages] rides along because the rescorer reorders by permutation: dropping it would
     * leave the possessive gate reading a French label against an English word two slots away
     * (CK-150-024). Null whenever the engine supplied no per-word languages.
     */
    private data class RescoredSlate(
        val words: List<String>,
        val scores: List<Int>,
        val languages: List<String>?,
        val promotedIndex: Int?,
    )

    /**
     * True when the editor we are typing into is the Termux terminal.
     *
     * ## ARC-007 — the Termux deletion strategy, DECIDED 2026-08-29: KEEP the key-event branches
     *
     * WP9 R-1 step 7 (`docs/history/audits/remediation/3-core-ime.md:157`) deferred a
     * keep-vs-unify decision: every other app has its typed text removed with
     * `InputConnection.deleteSurroundingText`, while five sites in this class branch to key
     * events when this returns true — four `KEYCODE_DEL` deletions ([onSuggestionSelected]'s
     * swipe-REPLACE and typed-partial branches, [handleExactWordAdd], [handleAutocorrectUndo])
     * plus [handleDeleteLastWord]'s Ctrl+W. The decision is **keep**, and the reason is that the
     * two cases are not the same operation wearing different clothes:
     *
     *  - A terminal has **no editable text buffer**. `deleteSurroundingText` is defined against a
     *    document with a cursor and surrounding characters; behind a pty there is no document to
     *    delete from — the "text" is whatever the foreground program echoed, and only that program
     *    (shell line editor, vim, less) decides what a deletion means. Termux synthesizes an
     *    InputConnection over that, so the surrounding-text contract is best-effort at most.
     *  - A `KEYCODE_DEL` event **is** the terminal's native vocabulary. It travels the same route
     *    as a hardware backspace, reaches the pty as the erase character, and the line editor
     *    applies it with the semantics the user already expects from that program.
     *
     * Unifying would therefore trade a path that works for one that is untested against every
     * program a user can run inside the terminal, for no user-visible benefit. The branches are
     * cheap (five `if`s over one detection point), self-contained, and now covered by
     * `TermuxDeletionInstrumentedTest`, which is the test step 7 demanded.
     *
     * **Reversible**: if a future Termux release documents real `deleteSurroundingText` support,
     * the decision can be revisited — the evidence needed is a Termux run showing the IC path
     * deleting correctly under a line editor, not just in the default shell prompt.
     *
     * The `try`/`catch` is retained from the six hand-rolled copies this replaced: [EditorInfo]
     * arrives from another process and a hostile/broken one must not take the IME down.
     */
    private fun isTermuxEditor(editorInfo: EditorInfo?): Boolean = try {
        editorInfo?.packageName == TERMUX_PACKAGE
    } catch (e: Exception) {
        false
    }

    /**
     * The REPLACE-mode contraction for [word], or null when it must be left alone.
     *
     * REPLACE mode substitutes the display form and takes the word's slot, which is only safe
     * when the key has no reading of its own. Two things can make that false, and both are
     * checked here rather than at the call sites, because there are two call sites (the exact-
     * partial injection and the transform over every prediction) and a guard applied to only one
     * of them is a guard that does not hold:
     *
     *  1. **Another active LANGUAGE reads it.** Handled upstream and at load time by
     *     [ContractionCollisionDemotion], which moves such keys into the paired bucket so
     *     `getNonPairedMapping` no longer returns them at all. Nothing to do here.
     *  2. **The USER reads it.** A word in the personal dictionary was added by an explicit act
     *     — the strongest available signal that this string is wanted — and no shipped table can
     *     know it. `dangle`, `dalliance` and ~18k other French `d'X` aliases are ordinary strings
     *     someone may have added as a name or a term of art, and rewriting one to `d'angle`
     *     because a contraction file claims the bare form is meaningless is the same in-slot
     *     destruction the cross-language fix addresses, one scope further in.
     *
     * The lookup is a `Set` membership test on an already-resident set, so it costs nothing on
     * the hot path. A null [DictionaryManager] (prediction not yet initialised) falls through to
     * the unguarded behaviour, which is correct: with no personal dictionary loaded there are no
     * user words to protect.
     *
     * **Case: the guard is TOTAL, and the stored set is untouched.** It used to probe three
     * casings — the word, its lowercase, its capitalised form — against the exact-match
     * [DictionaryManager.isUserWord], so a word stored as `DONT` and predicted as `dont` matched
     * none of them and was rewritten anyway. [DictionaryManager.isUserWordIgnoringCase] closes
     * that with a **read-side** case fold; the persisted set keeps exact, case-sensitive
     * add/remove/dedup semantics, because it is user-owned data and a lookup bug is no reason to
     * redefine what someone's dictionary contains. `ContractionUserWordGuardTest` pins both
     * halves — the totality and the unchanged storage.
     */
    private fun replaceModeContractionFor(word: String): String? {
        val mapping = contractionManager.getNonPairedMapping(word) ?: return null
        val dictionaries = predictionCoordinator.getDictionaryManager() ?: return mapping
        return if (dictionaries.isUserWordIgnoringCase(word)) null else mapping
    }

    private fun capitalizeIWord(word: String): String {
        // v1.2.8: Use globalConfig to ensure setting is always current
        if (!Config.globalConfig().autocapitalize_i_words) return word

        val lower = word.lowercase()
        return if (lower in I_WORDS) {
            // Capitalize the first letter (I)
            word.replaceFirstChar { it.uppercaseChar() }
        } else {
            word
        }
    }

    /**
     * Preserve the capitalization pattern from the original word in the corrected word.
     * Handles three cases:
     * 1. ALL CAPS: "TEH" → "THE"
     * 2. Title Case: "Teh" → "The"
     * 3. lowercase: "teh" → "the"
     *
     * @param original The word as typed by the user
     * @param corrected The autocorrected word (typically lowercase)
     * @return Corrected word with original's capitalization pattern applied
     */
    private fun preserveCapitalization(original: String, corrected: String): String {
        if (original.isEmpty() || corrected.isEmpty()) return corrected

        return when {
            // All uppercase: "TEH" → "THE"
            original.all { !it.isLetter() || it.isUpperCase() } -> corrected.uppercase()
            // First letter uppercase (title case): "Teh" → "The"
            original[0].isUpperCase() -> corrected.replaceFirstChar { it.uppercaseChar() }
            // All lowercase: keep as-is
            else -> corrected
        }
    }

    /**
     * Check if a capitalized word was intentionally capitalized (proper noun) vs auto-capitalized.
     * Returns true if:
     * 1. Word starts with uppercase
     * 2. Word appears mid-sentence (not after sentence-ending punctuation or at text start)
     *
     * This detects intentional proper nouns like "Boston" typed mid-sentence.
     *
     * @param ic InputConnection to check surrounding text
     * @param wordLength Length of the word just completed
     * @return true if the capitalization appears intentional (proper noun)
     */
    private fun isIntentionallyCapitalized(ic: android.view.inputmethod.InputConnection?, wordLength: Int): Boolean {
        if (ic == null || wordLength == 0) return false

        // Get text before the word (before the word + space that was just typed)
        // We need to look at what's before the word started
        val textBefore = ic.getTextBeforeCursor(wordLength + 5, 0) ?: return false
        if (textBefore.length <= wordLength) {
            // Word is at the very start of text - auto-cap position
            return false
        }

        // Get the character right before the word started
        val beforeWordIndex = textBefore.length - wordLength - 1
        if (beforeWordIndex < 0) return false

        val charBefore = textBefore[beforeWordIndex]

        // If preceded by sentence-ending punctuation, it's auto-cap position
        if (charBefore in ".!?\n") return false

        // If preceded by space, check what's before that space
        if (charBefore == ' ' && beforeWordIndex > 0) {
            val charBeforeSpace = textBefore[beforeWordIndex - 1]
            // If space follows sentence-ending punctuation, it's auto-cap
            if (charBeforeSpace in ".!?\n") return false
        }

        // Word is mid-sentence - capitalization was intentional
        return true
    }

    /**
     * Interface for sending debug logs to SwipeDebugActivity.
     * Implemented by CleverKeysService to bridge to its sendDebugLog method.
     */
    interface DebugLogger {
        fun sendDebugLog(message: String)
    }

    // Non-final - updated after creation
    private var suggestionBar: SuggestionBar? = null

    // Debug mode for logging
    private var debugMode = false
    private var debugLogger: DebugLogger? = null

    // Async prediction execution
    private val predictionTasks = PredictionTaskRunner()
    // Post to main thread explicitly — View.post() silently drops runnables for detached views
    private val mainHandler = Handler(Looper.getMainLooper())

    // Cancellation cannot recall a result already queued on the UI thread.
    private var editorPredictionRevision = 0L

    private var pendingHerbertFallback: (() -> Unit)? = null
    private var cancelPendingHerbert: (() -> Unit)? = null
    internal var liveEditorProvider: (() -> Pair<InputConnection?, EditorInfo?>)? = null
    // Read only on the main thread. A consumed one-shot Shift must not leak
    // into the next word. The gesture itself uses its captured modifiers.
    internal var capsLockProvider: (() -> Boolean)? = null

    // A short-lived editor bookmark, never logged or persisted. A suffix match alone is
    // insufficient: another field or another occurrence of the same word must not undo it.
    private data class AutocorrectBookmark(
        val connection: InputConnection, val info: EditorInfo?, val word: String,
        val separator: String, val cursor: Int, val original: String? = null
    )
    private fun typedChoiceMetas(original: String, applied: Boolean) = listOf(
        SuggestionMeta(SuggestionOrigin.AUTOCORRECT, note = ProvenanceNote.AutocorrectedFrom(original),
            preserveExactCase = true, typedChoice = if (applied) TypedChoice.ACCEPTED else TypedChoice.CORRECT),
        SuggestionMeta(SuggestionOrigin.AUTOCORRECT, note = ProvenanceNote.TypedWordUndo,
            preserveExactCase = true, typedChoice = if (applied) TypedChoice.RESTORE else TypedChoice.KEEP)
    )

    internal fun showTypedChoice(ic: InputConnection?, info: EditorInfo?, typed: String, proposed: String,
        words: List<String>, scores: List<Int>, metas: List<SuggestionMeta>): Boolean {
        if (ic == null || !polishProse(info) || !config.autocorrect_enabled || pendingTypedWord != typed ||
            typed.isEmpty() || proposed.isEmpty() || words.size != scores.size || words.size != metas.size) return false
        val before = editorTextBeforeCursor(ic, 72) ?: return false
        if (AutocorrectContextGuard.isNonProseContext(before + " ")) return false
        val surface = preserveCapitalization(typed, proposed)
        val corrected = if (keyeventhandler.lowerTypedWord()) PolishStripCase.lowerInitial(surface) else capitalizeIWord(surface)
        if (corrected == typed) return false
        val mark = AutocorrectBookmark(ic, info, typed, "", autocorrectCursor(ic) ?: return false, corrected)
        if (!bookmarkMatches(mark, ic, info)) return false
        val rest = words.indices.filter { i ->
            !words[i].equals(typed,true) && !words[i].equals(corrected,true) &&
                Suggestion.parse(words[i]) !is Suggestion.ExactAdd
        }
        previewBookmark = mark
        suggestionBar?.setSuggestionsWithScores(
            listOf(corrected, typed) + rest.map { words[it] },
            listOf(0,0) + rest.map { scores[it] },
            typedChoiceMetas(typed, applied = false) + rest.map { metas[it] })
        suggestionBar?.resetScrollPosition()
        return true
    }

    // Only the active editor can accept or veto a typed-word replacement. No new
    // dictionary entry, swipe observation or implicit training on a literal tap.
    private fun consumeTypedChoice(choice: TypedChoice, word: String, ic: InputConnection?, info: EditorInfo?): Boolean {
        val preview = choice == TypedChoice.KEEP || choice == TypedChoice.CORRECT
        val mark = if (preview) previewBookmark else typedAutocorrectBookmark
        val current = if (choice == TypedChoice.KEEP || choice == TypedChoice.ACCEPTED) mark?.word else mark?.original
        if (mark == null || ic == null || current != word || !polishProse(info) ||
            !bookmarkMatches(mark, ic, info) || (preview && pendingTypedWord != mark.word)) {
            suggestionBar?.clearSuggestions()
            return true
        }
        if (choice == TypedChoice.CORRECT) return false // ordinary exact manual selection
        if (choice == TypedChoice.ACCEPTED) {
            specialPromptActive = false
            suggestionBar?.clearSuggestions()
            return true
        }
        val suffix = if (preview) suggestionSpaceSuffix(ic, info) else mark.separator
        val cursor = mark.cursor - mark.word.length - mark.separator.length + word.length + suffix.length
        if (preview) {
            if (suffix.isNotEmpty() && !ic.commitText(suffix, 1)) return true
        } else {
            // Preserve the separator actually kept by the editor. Do not delete and
            // reinsert surrounding characters if a guarded replacement fails.
            val start = mark.cursor - mark.word.length - mark.separator.length
            val end = start + mark.word.length
            val changed = if (Build.VERSION.SDK_INT >= 34) {
                runCatching {
                    ic.beginBatchEdit()
                    try {
                        ic.replaceText(start, end, word, 1, null).also { ok ->
                            if (ok) ic.setSelection(cursor, cursor)
                        }
                    } finally { ic.endBatchEdit() }
                }.getOrDefault(false)
            } else {
                val old = ReviewEditor.read(ic) ?: return true
                if (old.start != mark.cursor || old.end != mark.cursor || !old.text.startsWith(mark.word, start)) return true
                ReviewEditor.submit(ic, old, ReviewText(old.text.replaceRange(start, end, word), cursor, cursor))
            }
            if (!changed) return true
            rollbackRejectedWord(mark.word)
        }
        if (!preview || suffix.isNotEmpty()) keyeventhandler.noteEditorTextMutation(ic)
        predictionCoordinator.getWordPredictor()?.reset()
        reviewTyped?.invoke(ReviewEdit(cursor-suffix.length-word.length,word,
            if (preview) mark.original ?: word else mark.word,ReviewKind.SPELLING),false)
        offerRestoredWord(word, ic, info, suffix.isNotEmpty(), cursor, true)
        return true
    }

    private var previewBookmark: AutocorrectBookmark? = null
    private var typedAutocorrectBookmark: AutocorrectBookmark? = null
    private var restoredAutocorrectOffer: AutocorrectBookmark? = null

    private data class StructuredAddOffer(
        val connection: InputConnection, val info: EditorInfo,
        val token: PersonalDictionaryToken.Snapshot, val cursor: Int?
    )
    private var structuredAddOffer: StructuredAddOffer? = null
    private data class StructuredCompletionOffer(
        val connection: InputConnection, val info: EditorInfo,
        val token: PersonalDictionaryCompletion.Token, val cursor: Int, val words: List<String>
    )
    private var structuredCompletionOffer: StructuredCompletionOffer? = null

    private fun completionToken(ic: InputConnection): PersonalDictionaryCompletion.Token? = try {
        PersonalDictionaryCompletion.read(
            ic.getTextBeforeCursor(PersonalDictionaryToken.MAX_LENGTH + 2, 0)?.toString(),
            ic.getTextAfterCursor(PersonalDictionaryToken.MAX_LENGTH + 2, 0)?.toString(),
            ic.getSelectedText(0)?.toString()
        )
    } catch (_: Exception) { null }

    private fun completionFieldAllowed(info: EditorInfo): Boolean =
        !isPasswordMode && !SuggestionBar.isPasswordField(info) && fieldAllowsPersonalizedLearning &&
            LearningGate.fieldAllowsPersonalizedLearning(info.imeOptions) &&
            (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
            config.word_prediction_enabled && !isTermuxEditor(info)

    private fun completionMatches(offer: StructuredCompletionOffer, ic: InputConnection?, info: EditorInfo?): Boolean =
        ic === offer.connection && info === offer.info && completionFieldAllowed(offer.info) &&
            completionToken(offer.connection) == offer.token && editorCursor(offer.connection) == offer.cursor &&
            (liveEditorProvider?.invoke()?.let { it.first === ic && it.second === info } != false)

    private fun maybeShowStructuredCompletions(ic: InputConnection?, info: EditorInfo?,
        ordinaryWords: List<String> = emptyList(), ordinaryScores: List<Int> = emptyList(),
        ordinaryMetas: List<SuggestionMeta> = emptyList()): Boolean {
        structuredCompletionOffer = null
        if (ic == null || info == null || !completionFieldAllowed(info)) return false
        val token = completionToken(ic) ?: return false
        val manager = predictionCoordinator.getDictionaryManager() ?: return false
        val predictor = predictionCoordinator.getWordPredictor() ?: return false
        val words = manager.getStructuredCompletions(token.prefix)
            .filterNot { predictor.isWordDisabled(it) }.take(3)
        if (words.isEmpty()) return false
        val cursor = editorCursor(ic) ?: return false
        structuredCompletionOffer = StructuredCompletionOffer(ic, info, token, cursor, words)
        structuredAddOffer = null
        val literalToken = token.prefix.any { !it.isLetter() }
        if (literalToken) {
            predictionTasks.cancelCurrent()
            ++editorPredictionRevision
        }
        nextWordSuggestionsActive = false
        specialPromptActive = literalToken
        // Literal personal spelling: never sentence-capitalize, autocorrect or send to SI.
        if (token.prefix.codePointCount(0, token.prefix.length) == 1) suggestionBar?.resetScrollPosition()
        val ordinaryIndices = ordinaryWords.indices.filter { i -> words.none { it.equals(ordinaryWords[i], true) } }
        suggestionBar?.setSuggestionsWithScores(words + ordinaryIndices.map { ordinaryWords[it] },
            List(words.size) { 0 } + ordinaryIndices.map { ordinaryScores.getOrElse(it) { 0 } },
            List(words.size) { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX, preserveExactCase = true) } +
                ordinaryIndices.map { ordinaryMetas.getOrElse(it) { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX) } })
        return true
    }

    private fun commitStructuredCompletion(offer: StructuredCompletionOffer, word: String,
        ic: InputConnection?, info: EditorInfo?): String? {
        if (!completionMatches(offer, ic, info) || word !in offer.words ||
            predictionCoordinator.getDictionaryManager()?.getStructuredCompletions(offer.token.prefix)?.contains(word) != true ||
            predictionCoordinator.getWordPredictor()?.isWordDisabled(word) != false) return null
        val connection = offer.connection
        val start = offer.cursor - offer.token.prefix.length
        val end = offer.cursor + offer.token.suffix.length
        if (start < 0) return null
        val after = try { connection.getTextAfterCursor(PersonalDictionaryToken.MAX_LENGTH + 2, 0)?.toString() }
            catch (_: Exception) { null } ?: return null
        val addSpace = config.auto_space_after_suggestion &&
            info != null &&
            !SmartAutoSpace.hasSeparatorAfter(after.drop(offer.token.suffix.length).firstOrNull())
        val text = word + if (addSpace) " " else ""
        try { connection.beginBatchEdit() } catch (_: Exception) { return null }
        val committed = try {
            // Replace atomically with commitText; a refused commit must not first delete the prefix.
            if (!connection.setSelection(start, end)) false
            else connection.commitText(text, 1).also { accepted ->
                if (!accepted) connection.setSelection(offer.cursor, offer.cursor)
            }
        } catch (_: Exception) {
            runCatching { connection.setSelection(offer.cursor, offer.cursor) }
            false
        } finally { runCatching { connection.endBatchEdit() } }
        if (!committed) return null
        structuredCompletionOffer = null
        clearAutocorrectBookmarks()
        pendingTypedWord = null
        pendingJoinerStem = null
        contextTracker.clearCurrentWord()
        contextTracker.clearCurrentWordSuffix()
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.clearAutocorrectTracking()
        contextTracker.setWasLastInputSwipe(false)
        contextTracker.setLastCommitSource(PredictionSource.CANDIDATE_SELECTION)
        contextTracker.invalidateAutoSpacePending()
        contextTracker.clearTrailingSpaceWatch()
        if (addSpace) contextTracker.markAutoSpacePending(start + text.length)
        keyeventhandler.noteEditorTextMutation(connection)
        predictionTasks.cancelCurrent()
        ++editorPredictionRevision
        specialPromptActive = false
        suggestionBar?.clearSuggestions()
        return word
    }
    private data class StartupSession(
        val connection: InputConnection, val info: EditorInfo, val before: String, val after: String
    )
    private var startupSession: StartupSession? = null
    private var startupRevision = 0L

    private fun structuredToken(ic: InputConnection?): PersonalDictionaryToken.Snapshot? = try {
        if (ic == null) null else PersonalDictionaryToken.read(
            ic.getTextBeforeCursor(PersonalDictionaryToken.MAX_LENGTH + 2, 0)?.toString(),
            ic.getTextAfterCursor(PersonalDictionaryToken.MAX_LENGTH + 2, 0)?.toString(),
            ic.getSelectedText(0)?.toString()
        )
    } catch (_: Exception) { null }

    private fun editorCursor(ic: InputConnection): Int? = try {
        herbertSelection(ic)?.let { if (it.selectionStart == it.selectionEnd && it.selectionStart >= 0)
            it.startOffset + it.selectionStart else null }
    } catch (_: Exception) { null }

    private fun structuredOfferMatches(offer: StructuredAddOffer?, ic: InputConnection?, info: EditorInfo?): Boolean =
        offer != null && ic === offer.connection && info === offer.info && !isPasswordMode &&
            !SuggestionBar.isPasswordField(offer.info) && structuredToken(ic) == offer.token &&
            (offer.cursor == null || editorCursor(offer.connection) == offer.cursor)

    private fun maybeShowStructuredEntryAdd(ic: InputConnection?, info: EditorInfo?): Boolean {
        if (ic == null || info == null || isPasswordMode || SuggestionBar.isPasswordField(info) ||
            !config.word_prediction_enabled || !config.show_exact_typed_word || isTermuxEditor(info) ||
            (info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return false
        val token = structuredToken(ic) ?: return false
        val predictor = predictionCoordinator.getWordPredictor() ?: return false
        if (predictor.isInDictionary(token.word, false) || predictor.isWordDisabled(token.word) ||
            predictionCoordinator.getDictionaryManager()?.isUserWordIgnoringCase(token.word) == true) return false
        structuredAddOffer = StructuredAddOffer(ic, info, token, editorCursor(ic))
        predictionTasks.cancelCurrent()
        nextWordSuggestionsActive = false
        specialPromptActive = true
        suggestionBar?.setSuggestionsWithScores(
            listOf(Suggestion.ExactAdd(token.word).wire), listOf(0),
            listOf(SuggestionMeta(SuggestionOrigin.EXACT_ADD))
        )
        return true
    }

    private fun idleSnapshot(ic: InputConnection?, info: EditorInfo?): StartupSession? {
        if (ic == null || info == null || isPasswordMode || SuggestionBar.isPasswordField(info) ||
            !config.word_prediction_enabled || isTermuxEditor(info) ||
            (info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT) return null
        return try {
            // A single editor call covers both sides and the selection on modern Android.
            val surrounding = if (android.os.Build.VERSION.SDK_INT >= 31) {
                ic.getSurroundingText(32, 32, 0)?.let { around ->
                    val text = around.text
                    val caret = around.selectionStart
                    if (caret != around.selectionEnd || caret !in 0..text.length) return null
                    text.subSequence(maxOf(0, caret - 32), caret).toString() to
                        text.subSequence(caret, minOf(text.length, caret + 32)).toString()
                }
            } else null
            val (before, after) = surrounding ?: run {
                if (!ic.getSelectedText(0).isNullOrEmpty()) return null
                val prefix = ic.getTextBeforeCursor(32, 0)?.toString() ?: return null
                val suffix = ic.getTextAfterCursor(32, 0)?.toString() ?: return null
                prefix to suffix
            }
            if (before.lastOrNull()?.let { it.isLetterOrDigit() || isIntraWordJoiner(it) } == true ||
                after.firstOrNull()?.let { it.isLetterOrDigit() || isIntraWordJoiner(it) } == true) null
            else StartupSession(ic, info, before, after)
        } catch (_: Exception) { null }
    }

    fun startStartupWords(ic: InputConnection?, info: EditorInfo?) {
        dismissStartupWords()
        structuredCompletionOffer = null
        startupSession = idleSnapshot(ic, info)
        if (startupSession != null) {
            clearAutocorrectBookmarks()
            structuredAddOffer = null
            specialPromptActive = false
            swipePreferenceOffer = null
            nextWordSuggestionsActive = false
            suggestionBar?.clearSuggestions()
        }
        refreshStartupWords()
    }

    fun dismissStartupWords() {
        if (startupSession == null) return
        startupSession = null
        startupRevision++
        predictionTasks.cancelCurrent()
        if (nextWordSuggestionsActive) {
            nextWordSuggestionsActive = false
            suggestionBar?.clearSuggestions()
        }
    }

    private fun startupMatches(session: StartupSession, live: Pair<InputConnection?, EditorInfo?>): Boolean {
        if (live.first !== session.connection || live.second !== session.info) return false
        val snapshot = idleSnapshot(live.first, live.second) ?: return false
        return snapshot.before == session.before && snapshot.after == session.after
    }

    /** May be called by the dictionary loader; all editor reads and view writes stay on main. */
    fun refreshStartupWords() {
        mainHandler.post {
            val session = startupSession ?: return@post
            val current = liveEditorProvider?.invoke() ?: return@post
            if (!startupMatches(session, current) || specialPromptActive ||
                suggestionBar?.isShowingMessage() == true) { dismissStartupWords(); return@post }
            val predictor = predictionCoordinator.getWordPredictor() ?: return@post
            val ticket = ++startupRevision
            val personalAllowed = LearningGate.fieldAllowsPersonalizedLearning(session.info.imeOptions)
            predictionTasks.cancelAndSubmit {
                val words = predictor.getStartupWords(3, personalAllowed)
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit
                mainHandler.post result@{
                    val live = liveEditorProvider?.invoke() ?: return@result
                    if (startupRevision != ticket || startupSession !== session || specialPromptActive ||
                        suggestionBar?.isShowingMessage() == true ||
                        !startupMatches(session, live)) return@result
                    nextWordSuggestionsActive = true
                    val visible = words.toMutableList()
                    finishNextWords(visible, emptyList(), session.info, appended = false)
                    suggestionBar?.setSuggestionsWithScores(visible, visible.indices.map { visible.size - it },
                        visible.map { SuggestionMeta(SuggestionOrigin.NEXT_WORD) })
                }
            }
        }
    }

    private fun autocorrectCursor(ic: InputConnection): Int? = try {
        herbertSelection(ic)?.takeIf {
            it.selectionStart >= 0 && it.selectionStart == it.selectionEnd
        }?.let { it.startOffset + it.selectionStart }
    } catch (_: RuntimeException) {
        null
    }

    private fun bookmarkMatches(bookmark: AutocorrectBookmark?, ic: InputConnection?, info: EditorInfo?): Boolean {
        if (bookmark == null || ic !== bookmark.connection || info !== bookmark.info || ic == null || isPasswordMode ||
            info == null || (info.inputType and InputType.TYPE_MASK_CLASS) != InputType.TYPE_CLASS_TEXT ||
            SuggestionBar.isPasswordField(info)) return false
        return try {
            val selection = herbertSelection(ic) ?: return false
            if (selection.selectionStart < 0 || selection.selectionStart != selection.selectionEnd ||
                selection.startOffset + selection.selectionStart != bookmark.cursor ||
                !ic.getSelectedText(0).isNullOrEmpty()) return false
            val token = bookmark.word + bookmark.separator
            val before = ic.getTextBeforeCursor(token.length + 1, 0)?.toString() ?: return false
            if (!before.endsWith(token)) return false
            val preceding = before.dropLast(token.length).lastOrNull()
            if (preceding != null && (preceding.isLetterOrDigit() || isIntraWordJoiner(preceding))) return false
            if (bookmark.separator.isEmpty()) {
                val after = ic.getTextAfterCursor(1, 0)?.firstOrNull()
                if (after != null && (after.isLetterOrDigit() || isIntraWordJoiner(after))) return false
            }
            true
        } catch (_: Exception) { false }
    }

    // A tap is still a manual commit. Never mark it as a new swipe for
    // Backspace, ML trace relabelling or swipe-correction counters.
    private data class WordChoices(
        val connection: InputConnection, val info: EditorInfo, val word: String,
        val left: String, val cursor: Int?, val generation: Int
    )
    private var wordChoices: WordChoices? = null

    private fun choiceText(ic: InputConnection): String? = runCatching {
        if (!ic.getSelectedText(0).isNullOrEmpty() || ic.getTextAfterCursor(1,0)?.isEmpty() != true)
            null else ic.getTextBeforeCursor(80,0)?.toString()
    }.getOrNull()

    private fun keepWordChoices(ic: InputConnection?, info: EditorInfo?): Boolean {
        val slot = wordChoices ?: return false
        if (ic === slot.connection && info === slot.info && polishProse(info) &&
            suggestionBar?.contentGeneration() == slot.generation &&
            choiceText(slot.connection) == slot.left &&
            (slot.cursor == null || editorCursor(slot.connection) == slot.cursor)) return true
        wordChoices = null
        return false
    }

    private fun showWordChoices(ic: InputConnection, info: EditorInfo?, word: String): Boolean {
        val bar = suggestionBar ?: return false
        if (info == null || !polishProse(info) || specialPromptActive ||
            word.length !in 1..48 || !word.all(Char::isLetter) || PolishAbbreviation.eligible(word)) return false
        val previous = bar.getCurrentSuggestions()
        if (word !in previous) return false
        val left = choiceText(ic) ?: return false
        val count = SmartAutoSpace.committedWordDeleteCount(left,word) ?: return false
        if (left.dropLast(count).lastOrNull()?.isLetterOrDigit() == true) return false
        val predictor = predictionCoordinator.getWordPredictor() ?: return false
        val alternatives = previous.filter { bar.getMetaForSuggestion(it)?.origin != SuggestionOrigin.NEXT_WORD }
        val words = PolishSuggestionOrder.nearbyForms(word,alternatives,predictor)
        if (words.size < 2) return false
        val scores = words.map { bar.scoreAt(previous.indexOf(it)) }
        val metas = words.map {
            (bar.getMetaForSuggestion(it) ?: SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX))
                .copy(preserveExactCase = true)
        }
        bar.setSuggestionsWithScores(words,scores,metas)
        bar.resetScrollPosition()
        wordChoices = WordChoices(ic,info,word,left,editorCursor(ic),bar.contentGeneration())
        return true
    }

    internal fun allowSpelling(t: PolishSpellTarget): Boolean {
        if (isPasswordMode || swipePreferenceOffer != null) return false
        if (t.left == t.right && t.left >= t.end &&
            (wordChoices?.word.equals(t.word,true) ||
                contextTracker.getLastAutoInsertedWord().equals(t.word,true))) return false
        return predictionCoordinator.getDictionaryManager()?.isUserWordIgnoringCase(t.word) != true
    }

    internal fun reviewApplied(ic: InputConnection, before: ReviewText, after: ReviewText) {
        val word = contextTracker.getLastAutoInsertedWord()
        if (word.isNullOrEmpty() || contextTracker.getLastCommitSource() != PredictionSource.SWIPE ||
            !ReviewOps.keepsSwipe(before,after,word)) {
            spellingApplied(ic)
            return
        }
        // Keep the rendered alternatives, their metadata and the SWIPE
        // replacement target. Discard only state tied to old cursor offsets.
        ++editorPredictionRevision
        predictionTasks.cancelCurrent()
        clearAutocorrectBookmarks()
        dropObservations()
        swipeCorrectionTracker?.clear()
        contextTracker.invalidateAutoSpacePending()
        contextTracker.clearTrailingSpaceWatch()
        keyeventhandler.invalidateWordCaseEdit()
        keyeventhandler.noteEditorTextMutation(ic)
    }

    /** The replacement was an explicit edit, never a choice for the previous swipe. */
    internal fun spellingApplied(ic: InputConnection) {
        ++editorPredictionRevision
        predictionTasks.cancelCurrent()
        clearAutocorrectBookmarks()
        dropObservations()
        swipeCorrectionTracker?.clear()
        pendingTypedWord = null
        pendingJoinerStem = null
        structuredAddOffer = null
        structuredCompletionOffer = null
        specialPromptActive = false
        nextWordSuggestionsActive = false
        contextTracker.clearAll()
        keyeventhandler.invalidateWordCaseEdit()
        keyeventhandler.noteEditorTextMutation(ic)
        suggestionBar?.clearSuggestions()
    }

    private fun clearAutocorrectBookmarks() {
        previewBookmark = null
        wordChoices = null
        typedAutocorrectBookmark = null
        restoredAutocorrectOffer = null
    }

    private fun preserveAutocorrectPrompt(ic: InputConnection?, info: EditorInfo?): Boolean {
        if (bookmarkMatches(restoredAutocorrectOffer, ic, info)) return specialPromptActive
        val bookmark = typedAutocorrectBookmark
        if (!bookmarkMatches(bookmark, ic, info)) return false
        contextTracker.setLastAutoInsertedWord(bookmark!!.word)
        contextTracker.setLastAutocorrectOriginalWord(bookmark.original)
        contextTracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
        return true
    }

    // Cursor sync and a later tap must agree about the same keyboard-inserted
    // period. Never treat arbitrary punctuation following a word as replaceable.
    internal fun verifiedSwipeDotLength(ic: InputConnection, word: String, before: String?): Int? {
        if (before == null || before.length != word.length + 2 || before != "$word. ") return null
        return keyeventhandler.dotLength(ic,word)?.takeIf { it == before.length }
    }

    fun onEditorCursorChanged() {
        // Harmless delayed editor notifications must not lose a swiped word that is still waiting.
        pendingHerbertFallback?.invoke()
        editorPredictionRevision++
        cancelPendingHerbert?.invoke()
        cancelPendingHerbert = null
        pendingHerbertFallback = null
        liveEditorProvider?.invoke()?.let { (ic, info) ->
            if (!bookmarkMatches(typedAutocorrectBookmark, ic, info)) typedAutocorrectBookmark = null
            if (!bookmarkMatches(restoredAutocorrectOffer, ic, info)) restoredAutocorrectOffer = null
            if (!structuredOfferMatches(structuredAddOffer, ic, info)) structuredAddOffer = null
        }
    }

    /** Finish before the next keyboard touch, preserving input order without waiting for native SI. */
    fun flushPendingHerbertSwipe() { pendingHerbertFallback?.invoke() }


    // WP9 R-1 step 6 (D5): single ML-capture implementation for the swipe auto-insert path —
    // the same collector SuggestionBridge uses for the tap path (privacy-gated internally).
    private val mlDataCollector = MLDataCollector(context)

    // v1.2.6: Flag to prevent async prediction task from overwriting special prompts
    // (autocorrect undo, add-to-dictionary)
    @Volatile
    private var specialPromptActive = false

    // Password mode tracking
    private var isPasswordMode = false

    // Next-word prediction (audit 2026-08-06 §4): true while the bar is showing
    // context-only next-word candidates (no partial typed). Lets backspace dismiss
    // them and lets onSuggestionSelected tag the commit PredictionSource.NEXT_WORD.
    @Volatile
    private var nextWordSuggestionsActive = false

    // M5 (review 2026-08-06): incognito-field contract. False while the active
    // editor sets IME_FLAG_NO_PERSONALIZED_LEARNING — suppresses the learn
    // funnel, selection-adaptation recording, and next-word surfacing for that
    // field. Set from CleverKeysService.onStartInputView; reset to true is the
    // safe default only because every consumer ANDs it with its own gates.
    @Volatile
    private var fieldAllowsPersonalizedLearning = true

    // W5 (learning-system audit 2026-09-26): the tap-typed word that has NOT been through the
    // learn funnel yet. Space/punctuation completion learns it in handleRegularTyping; Enter,
    // the IME action and leaving the field do not pass through that path, so they flush it via
    // [flushPendingTypedWord]. Non-null only while the tracker's current word is the word the
    // user is typing right now — any commit/selection/cursor move elsewhere clears it, which is
    // what makes a flush unable to double-learn or learn a word the cursor merely parked in.
    // Nullable (not a default-initialized collection) so an Objenesis-built test instance is
    // in its correct empty state.
    private var pendingTypedWord: String? = null

    // W7: the start of a word the user is typing across an intra-word joiner — "don'" while
    // "t" is still to come. The joiner used to END the word, learning "don" and later "t"
    // (plus the bigram don→t). Held here instead, and joined at completion.
    private var pendingJoinerStem: String? = null

    // Swipe-correction offer (learning-system audit 2026-09-26, Resolution). All three are
    // nullable and resolved lazily so an Objenesis-built test instance starts in its correct
    // empty state (same convention as the W5 fields above).
    /** Which word the user settled on after rejecting a swipe auto-insert. See [swipeCorrections]. */
    private var swipeCorrectionTracker: SwipeCorrectionTracker? = null

    /** Per-language correction counts + declines; null until first use. See [correctionStore]. */
    private var swipeCorrectionStore: SwipeCorrectionStore? = null

    /** The word the bar is currently offering to prefer, or null when no offer is showing. */
    private var swipePreferenceOffer: String? = null

    /**
     * An offer earned where the bar could not show it (a re-swipe settled by the next swipe,
     * Enter, leaving the field), waiting for the bar's next idle moment in the same language —
     * see [deferSwipeOffer] / [takeDeferredSwipeOffer]. In memory only: if the process dies
     * first, the persisted count (still at or above the threshold) re-offers at the word's next
     * correction, the pre-deferral behaviour.
     */
    private var deferredSwipeOffer: DeferredSwipeOffer? = null

    /**
     * Per-field incognito flag (M5): called from `onStartInputView` with
     * [LearningGate.fieldAllowsPersonalizedLearning] of the field's
     * `EditorInfo.imeOptions`. While false, nothing typed in this field is
     * learned and no personalized next-word candidates are surfaced.
     */
    fun setFieldPersonalizedLearningAllowed(allowed: Boolean) {
        dropObservations()
        fieldAllowsPersonalizedLearning = allowed
        if (!allowed && structuredCompletionOffer != null) {
            structuredCompletionOffer = null
            suggestionBar?.clearSuggestions()
        }
        if (!allowed) vlog { "Field requests no personalized learning (incognito)" }
    }

    /**
     * Updates configuration.
     *
     * @param newConfig Updated configuration
     */
    fun setConfig(newConfig: Config) {
        dismissStartupWords()
        structuredCompletionOffer = null
        structuredAddOffer = null
        onEditorCursorChanged()
        config = newConfig
        TinyPolishRuntime.warm(context, newConfig)
        HerbertLiveRuntime.configure(context, newConfig.herbert_live_enabled)
    }

    /** Verbose-only debug log; message lambda is not evaluated unless verbose logging is enabled. */
    private inline fun vlog(message: () -> String) { if (BuildConfig.ENABLE_VERBOSE_LOGGING) Log.d(TAG, message()) }

    /**
     * Shuts down the prediction executor (interrupting in-flight work) and clears main-thread
     * callbacks. Called during IME teardown so no prediction thread outlives the service.
     */
    fun shutdown() {
        dismissStartupWords()
        structuredCompletionOffer = null
        structuredAddOffer = null
        onEditorCursorChanged()
        if (config.herbert_live_enabled) HerbertLiveRuntime.configure(context, false)
        predictionTasks.shutdown()
        mainHandler.removeCallbacksAndMessages(null)
    }

    /** True once the prediction executor has been shut down (test/diagnostic hook). */
    fun isPredictionExecutorShutdown(): Boolean = predictionTasks.isShutdown

    /**
     * Sets the suggestion bar reference and registers this handler as the
     * long-press dictionary action (the handler owns dictionary/editor guards;
     * the bar only displays the action).
     *
     * @param suggestionBar Suggestion bar for displaying predictions
     */
    fun setSuggestionBar(suggestionBar: SuggestionBar?) {
        this.suggestionBar = suggestionBar
        suggestionBar?.setOnSuggestionInspectedListener { index, word, _ ->
            offerSuggestionRemoval(index, word)
        }
    }

    /** Explicit dictionary action only: neither opening nor confirming edits the editor. */
    private fun offerSuggestionRemoval(index: Int, word: String) {
        val bar = suggestionBar ?: return
        // Add/undo/preference prompts are actions, not removable dictionary entries.
        if (routeSuggestionSelection(word) !is SelectionRoute.CommitWord || word.startsWith("raw:")) return
        if (isPasswordMode || !fieldAllowsPersonalizedLearning) return
        val editor = liveEditorProvider?.invoke()
        if (SuggestionBar.isPasswordField(editor?.second) ||
            editor?.second?.let { !LearningGate.fieldAllowsPersonalizedLearning(it.imeOptions) } == true) return
        val generation = bar.contentGeneration()
        val revision = editorPredictionRevision
        val language = activeLanguageCode()
        if (bar.getCurrentSuggestions().getOrNull(index) != word) return
        bar.showSuggestionRemovalPopup(word) remove@{
            val liveEditor = liveEditorProvider?.invoke()
            if (suggestionBar !== bar || bar.contentGeneration() != generation ||
                editorPredictionRevision != revision || activeLanguageCode() != language ||
                liveEditor?.first !== editor?.first || liveEditor?.second !== editor?.second ||
                SuggestionBar.isPasswordField(liveEditor?.second) ||
                liveEditor?.second?.let { !LearningGate.fieldAllowsPersonalizedLearning(it.imeOptions) } == true ||
                bar.getCurrentSuggestions().getOrNull(index) != word ||
                isPasswordMode || !fieldAllowsPersonalizedLearning) return@remove
            val dictionary = predictionCoordinator.getDictionaryManager() ?: return@remove
            if (!dictionary.removeSuggestionWord(word)) return@remove
            // Invalidate queued prose/SI/idle updates before refreshing the dynamic lexicon.
            editorPredictionRevision++
            startupRevision++
            predictionTasks.cancelCurrent()
            cancelPendingHerbert?.invoke()
            cancelPendingHerbert = null
            pendingHerbertFallback = null
            predictionCoordinator.refreshCustomWords()
            bar.showTemporaryMessage(
                context.getString(R.string.suggestion_removed_from_dictionary, word),
                1500L, clearAfter = true
            )
        }
    }

    /** Resolve every provenance-sheet label at the Android boundary (ARC-087). */
    private fun localizedProvenanceStrings(): ProvenanceFormatter.Strings {
        val configuration = context.resources.configuration
        @Suppress("DEPRECATION")
        val locale = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            configuration.locales[0]
        } else {
            configuration.locale
        }
        fun text(id: Int): String = context.getString(id)
        return ProvenanceFormatter.Strings(
            locale = locale,
            // Built over EVERY origin through the exhaustive SuggestionOrigin.labelRes (shared
            // with the bar's origin-marker description), so a new origin cannot compile without
            // a label (the old hand-written mapOf could miss one and the long-press sheet then
            // threw on getValue).
            originLabels = SuggestionOrigin.entries.associateWith { text(it.labelRes()) },
            unknown = text(R.string.provenance_unknown),
            source = text(R.string.provenance_source),
            score = text(R.string.provenance_score),
            scoreComponents = text(R.string.provenance_score_components),
            prefixMatch = text(R.string.provenance_prefix_match),
            adaptation = text(R.string.provenance_adaptation),
            contextBuiltIn = text(R.string.provenance_context_built_in),
            contextLearned = text(R.string.provenance_context_learned),
            contextWinnerLearned = text(R.string.provenance_context_winner_learned),
            contextWinnerBuiltIn = text(R.string.provenance_context_winner_built_in),
            contextNoBoost = text(R.string.provenance_context_no_boost),
            contextBoostSetting = text(R.string.provenance_context_boost_setting),
            personalization = text(R.string.provenance_personalization),
            frequencyFactor = text(R.string.provenance_frequency_factor),
            finalScore = text(R.string.provenance_final_score),
            personalUsage = text(R.string.provenance_personal_usage),
            // ARC-109: quantity-aware — the plurals lookup happens here at the Android
            // boundary so the pure formatter never selects a CLDR plural form itself.
            usageCount = { n ->
                context.resources.getQuantityString(R.plurals.provenance_usage_count, n, n)
            },
            frequencyScore = text(R.string.provenance_frequency_score),
            recencyScore = text(R.string.provenance_recency_score),
            baseBoost = text(R.string.provenance_base_boost),
            aggression = text(R.string.provenance_aggression),
            finalBoost = text(R.string.provenance_final_boost),
            promotedByLearnedContext = text(R.string.provenance_note_promoted_learned),
            nextWordBuiltIn = text(R.string.provenance_note_next_built_in),
            nextWordLearned = text(R.string.provenance_note_next_learned),
            typedWordUndo = text(R.string.provenance_note_typed_undo),
            autocorrectedFrom = text(R.string.provenance_note_autocorrected_from),
            typoCorrectionOf = text(R.string.provenance_note_typo_correction_of)
        )
    }

    private fun localizedPersonalizationDetails(
        explanation: tribixbite.cleverkeys.personalization.BoostExplanation?
    ): PersonalizationDetails? {
        if (explanation?.inVocabulary != true) return null
        val aggressionLabel = when (explanation.aggression) {
            tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.CONSERVATIVE ->
                context.getString(R.string.provenance_aggression_conservative)
            tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.BALANCED ->
                context.getString(R.string.provenance_aggression_balanced)
            tribixbite.cleverkeys.personalization.PersonalizationEngine.LearningAggression.AGGRESSIVE ->
                context.getString(R.string.provenance_aggression_aggressive)
            null -> return null
        }
        return PersonalizationDetails(
            usageCount = explanation.usageCount,
            frequencyScore = explanation.frequencyScore,
            recencyScore = explanation.recencyScore,
            baseBoost = explanation.baseBoost,
            aggressionLabel = aggressionLabel,
            aggressionMultiplier = explanation.aggressionMultiplier,
            finalBoost = explanation.finalBoost
        )
    }

    /**
     * Task B Tier 1: compose and display the provenance sheet for a long-pressed
     * suggestion — which engine/source produced it plus its score components
     * (wires the previously dead `PersonalizationEngine.explainBoost()`).
     *
     * Available with all debug prefs off: inspection is on-demand and costs
     * nothing until invoked. When the at-generation breakdown is missing (e.g.
     * a restored bar without metas), it is lazily recomputed from the current
     * partial + context — the inputs are all still known (audit §2.3).
     */
    private fun inspectSuggestion(index: Int, word: String, meta: SuggestionMeta?) {
        val bar = suggestionBar ?: return

        // Special-suggestion wires (dict_add:/exact_add:) resolve to their word
        // for display; ordinary words pass through unchanged.
        val displayWord = when (val route = routeSuggestionSelection(word)) {
            is SelectionRoute.AddToDictionary -> route.word
            is SelectionRoute.ExactAdd -> route.word
            is SelectionRoute.PreferSwipeWord -> route.word
            is SelectionRoute.DeclineSwipePreference -> route.word
            is SelectionRoute.CommitWord -> route.wire.removePrefix("raw:")
        }

        val predictor = predictionCoordinator.getWordPredictor()

        // Lazily recompute the unified-score breakdown when absent and the word
        // came from the unified scorer's world (typed-path origins).
        val breakdown = meta?.breakdown ?: run {
            val partial = contextTracker.getCurrentWord()
            if (partial.isNotEmpty() &&
                (meta == null || meta.origin == SuggestionOrigin.DICTIONARY_PREFIX)
            ) {
                predictor?.explainScore(displayWord, partial, contextTracker.getContextWords().toList())
            } else {
                null
            }
        }
        val effectiveMeta = when {
            meta == null && breakdown != null ->
                SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX, breakdown)
            meta != null && meta.breakdown == null && breakdown != null ->
                meta.copy(breakdown = breakdown)
            else -> meta
        }

        val text = ProvenanceFormatter.format(
            word = displayWord,
            meta = effectiveMeta,
            barScore = null, // breakdown carries the meaningful score; raw bar ints are debug-only
            personalization = localizedPersonalizationDetails(
                predictor?.explainPersonalization(displayWord)
            ),
            strings = localizedProvenanceStrings()
        )
        bar.showProvenancePopup(text)
    }

    /**
     * Sets debug mode and logger.
     *
     * @param enabled Whether debug mode is enabled
     * @param logger Debug logger implementation
     */
    fun setDebugMode(enabled: Boolean, logger: DebugLogger?) {
        debugMode = enabled
        debugLogger = logger
    }

    /**
     * Sets password mode.
     * When enabled, predictions are disabled and password text is tracked.
     *
     * @param enabled Whether password mode is enabled
     */
    fun setPasswordMode(enabled: Boolean) {
        dropObservations()
        dismissStartupWords()
        structuredCompletionOffer = null
        structuredAddOffer = null
        onEditorCursorChanged()
        clearAutocorrectBookmarks()
        isPasswordMode = enabled
        if (enabled) {
            // Clear predictions when entering password mode
            suggestionBar?.clearSuggestions()
            // H1 (review 2026-08-06): drop the learn-funnel's rolling word window
            // too — a bigram must never join pre-password context to whatever is
            // committed after the password field.
            predictionCoordinator.getWordPredictor()?.clearContext()
            // W5/W7: nothing typed before the password field may be flushed into it later.
            pendingTypedWord = null
            pendingJoinerStem = null
            // Swipe corrections: nothing observed before the password field may resolve in it.
            swipeCorrectionTracker?.clear()
        }
        vlog { "Password mode ${if (enabled) "enabled" else "disabled"}" }
    }

    /**
     * Check if currently in password mode.
     */
    fun isInPasswordMode(): Boolean = isPasswordMode

    /**
     * Handle a character typed in password field.
     * Syncs with actual field content to handle all edge cases.
     *
     * @param char The character that was typed
     */
    fun handlePasswordChar(char: Char) {
        if (!isPasswordMode) return
        // Sync with field to handle any edge cases (autocomplete, etc.)
        suggestionBar?.syncPasswordWithField()
    }

    /**
     * Handle a string typed in password field.
     * Syncs with actual field content to handle all edge cases.
     *
     * @param text The text that was typed
     */
    fun handlePasswordText(text: String) {
        if (!isPasswordMode) return
        // Sync with field to handle paste, autocomplete, etc.
        suggestionBar?.syncPasswordWithField()
    }

    /**
     * Handle backspace in password field.
     * Syncs with actual field content to handle select-all+delete, etc.
     */
    fun handlePasswordBackspace() {
        if (!isPasswordMode) return
        // Sync with field - handles select-all+delete, cursor position changes, etc.
        suggestionBar?.syncPasswordWithField()
    }

    /**
     * Sends a debug log message if debug mode is enabled.
     */
    private fun sendDebugLog(message: String) {
        if (debugMode && debugLogger != null) {
            debugLogger?.sendDebugLog(message)
        }
    }

    /**
     * WP9 R-1 steps 4+6 — THE swipe result path (single pipeline). Called unconditionally by
     * [InputCoordinator.handlePredictionResults] (step 6 removed the `unified_swipe_pipeline`
     * flag and the legacy IC-only path). Owns the BAR presentation (case preservation, shift/caps
     * transform, possessive augmentation D1, password guard D2) AND — since step 6 — the COMMIT,
     * which now runs through THIS class's [onSuggestionSelected] (isManualSelection=false), the
     * same engine the manual-tap path uses. InputCoordinator's divergent commit engine was deleted.
     *
     * This is also the seam the geometric engine feeds in R-1 steps 7-9 (see
     * `docs/history/audits/remediation/3-core-ime.md` Addendum 2026-07-21): any engine producing a
     * prediction list routes through here, inheriting the guard/augment/commit stack.
     *
     * Swipe-commit deltas landed by step 6 (deliberate, previously divergent from tap):
     *   - Termux REPLACE deletion now uses key events (this engine's Termux branches) — but the
     *     replace branch is unreachable on auto-insert (tracking is cleared just below), and
     *     production taps already used this engine, so no live behavior changed.
     *   - Mid-sentence swipe (space already after cursor) no longer double-spaces
     *     ([SmartAutoSpace.decideTrailingSpace] NO_SPACE_MID_SENTENCE now applies to swipe).
     *   - #151 sync-suppressed fields (URL/email) never get a leading space on swipe.
     *   - Final autocorrect on auto-insert now preserves capitalization
     *     ([preserveCapitalization]) and skips contraction KEYS (isContractionKey — parity
     *     with the deleted IC engine, oracle scenario 11).
     *   - auto_space_after_suggestion=false suppresses the swipe trailing space exactly as the
     *     production IC engine did (SmartAutoSpace branch 1 updated in the same commit).
     *   - D5 LANDED: swipe ML capture routes through [MLDataCollector] (single implementation).
     *     Gated on privacy consent ALONE since 2026-09-09 — the inherited
     *     `swipe_debug_detailed_logging` conjunct voided the user-facing collection toggle on
     *     this path; see the call site for the full rationale.
     *
     * @param inputCoordinator the delegating swipe front-end — supplies haptics, the latched-shift
     *   clear, keyboard height, and the captured swipe ML trace (IC remains the gesture/ML owner).
     * @param origin the [SuggestionOrigin] of the engine that ACTUALLY decoded this swipe,
     *   threaded from InputCoordinator's routing decision (audit M2: under ctc/hybrid modes the
     *   routed engine differs per layout/language, so deriving from the MODE mislabeled e.g. a
     *   Dvorak geometric decode as CTC). Null falls back to the legacy mode-derived
     *   approximation ([SuggestionOrigin.forSwipeEngineMode]).
     * @param languages CK-150-024 — optional per-word source languages parallel to [predictions],
     *   supplied ONLY by the dual-language CTC decode (the one slate that mixes lexicons). It
     *   drives the possessive gate per word; null keeps the language-wide gate
     *   ([shouldAugmentPossessives]) in charge, which is correct for every single-language path.
     */
    private var swipeAccepted = false
    private var swipeReviewAt = -1
    internal var reviewSlate: ((Int,List<String>) -> Unit)? = null
    private data class ObservedGesture(val trial: GestureTrial, val ic: InputConnection, val info: EditorInfo,
                                       val started: Long, var tapped: Boolean = false)
    private var observing: ObservedGesture? = null
    private var observationUndo: ObservedGesture? = null

    internal fun observePolishGestures(info: EditorInfo?): Boolean =
        config.polish_gesture_observation && config.on_device_learning_enabled &&
            (config.swipe_engine_mode == "polish_hybrid" || config.swipe_engine_mode == "geometric") &&
            info != null && !config.herbert_live_enabled && polishProse(info) &&
            swipeCorrectionsAllowed(info)

    private fun observationValid(o: ObservedGesture, ic: InputConnection?, info: EditorInfo?): Boolean =
        ic === o.ic && info === o.info && o.trial.epoch == GestureProfiles.epoch &&
            observePolishGestures(o.info) && android.os.SystemClock.elapsedRealtime() - o.started in 0L..30000L

    private fun settleObservation(ic: InputConnection?, info: EditorInfo?, continued: Boolean, typed: String = "") {
        val o = observing ?: return
        observing = null
        if ((!continued && !o.tapped) || !observationValid(o,ic,info)) return
        val before = choiceText(o.ic)?.lowercase() ?: return
        if (!before.endsWith(typed.lowercase())) return
        val left = before.dropLast(typed.length).trimEnd()
        val word = o.trial.words[o.trial.selected]
        if (!left.endsWith(word) || left.dropLast(word.length).lastOrNull()?.isLetterOrDigit() == true) return
        GestureProfiles.learn(context,o.trial,if (o.tapped) GestureLabel.TAP else GestureLabel.KEPT)
    }

    private fun dropObservations() {
        observing = null
        observationUndo = null
    }

    fun handleSwipePredictionResults(
        predictions: List<String>?,
        scores: List<Int>?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        shiftActive: Boolean,
        shiftLocked: Boolean,
        inputCoordinator: InputCoordinator,
        origin: SuggestionOrigin? = null,
        languages: List<String>? = null,
        polishForms: Map<String, List<String>> = emptyMap(),
        polishCasePicker: PolishCasePicker? = null,
        combinedPolish: Boolean = false,
        shortPolishHint: String? = null,
        polishStartKeys: String = "",
        gestureEndpoints: GestureEndpoints? = null,
        polishCrossings: List<String> = emptyList()
    ) {
        // Swipe results replace whatever the bar shows — any next-word display state ends here,
        structuredCompletionOffer = null
        onEditorCursorChanged()
        clearAutocorrectBookmarks()
        // and so does an undoable "Added …" confirmation (the user moved on).
        nextWordSuggestionsActive = false
        suggestionBar?.dismissUndoableMessage()

        // D2: password-field guard. Detect from the tracked mode OR the live editor (the latter holds
        // in tests / before onStartInputView sets the mode). Suppress the swipe unless the user opted in.
        val passwordField = isPasswordMode || SuggestionBar.isPasswordField(editorInfo)
        if (passwordField && !config.swipe_on_password_fields) {
            vlog { "SWIPE password field + swipe_on_password_fields=false — suppressing" }
            sendDebugLog("SWIPE suppressed: password field (swipe_on_password_fields=false)\n")
            suggestionBar?.clearSuggestions()
            return
        }

        val manualLower = !shiftLocked && !shiftActive && !passwordField && keyeventhandler.lowerNextWord()
        fun initialForSwipe(prefix: String?): Boolean = if (manualLower) false else if (prefix != null) {
            config.autocapitalisation && PolishAbbreviation.startsSentence(
                prefix, editorInfo, allowAdjacent = config.auto_space_before_suggestion)
        } else (!passwordField && config.autocapitalisation && keyeventhandler.emptyPolishStart()) ||
            Autocapitalisation.shouldCapitalizeAtCursor(ic, editorInfo, config.autocapitalisation,
            allowAdjacentNumericPeriod = config.auto_space_before_suggestion,
            options = config.edit_behavior ?: EditBehaviorOptions())

        fun allowedHint(word: String): Boolean =
            !passwordField && !shiftLocked && !config.herbert_live_enabled &&
                config.swipe_engine_mode in setOf("polish_hybrid","geometric") && activeLanguageCode() == "pl" &&
                ic != null && editorInfo != null && completionFieldAllowed(editorInfo) &&
                EditorSpacingPolicy.allowsAutomaticSpacing(editorInfo, false) &&
                !EditorSpacingPolicy.keepPeriodAttached(editorInfo) &&
                predictionCoordinator.getWordPredictor()?.let {
                    !it.isWordDisabled(word) && it.isInDictionary(word, false)
                } == true
        val shortHint = shortPolishHint?.takeIf(::allowedHint)
        val crossings = if (combinedPolish && config.swipe_engine_mode == "polish_hybrid" && languages == null)
            polishCrossings.take(2).filter { it.equals(shortHint,true) || allowedHint(it) }
        else emptyList()
        if (predictions.isNullOrEmpty()) {
            // A shifted one-key stroke can miss both endpoint buckets. Offer an
            // append-only chip, never a correction of the preceding swipe.
            if (shortHint != null && contextTracker.getCurrentWordLength() == 0) {
                val upper = shiftActive || initialForSwipe(PolishAbbreviation.prefix(ic,editorInfo))
                val form = if (upper) shortHint.replaceFirstChar { it.uppercaseChar() } else shortHint
                suggestionBar?.resetScrollPosition()
                val other = predictionCoordinator.getWordPredictor()?.let {
                    PolishSuggestionOrder.counterpart(form, it)
                }
                val offers = listOfNotNull(form, other)
                suggestionBar?.setSuggestionsWithScores(offers, List(offers.size) { 0 },
                    List(offers.size) { SuggestionMeta(SuggestionOrigin.NEXT_WORD, preserveExactCase = true) })
                return
            }
            sendDebugLog("SWIPE: engine returned no candidates — bar cleared\n")
            suggestionBar?.clearSuggestions()
            return
        }

        // A fresh swipe owns a new candidate slate even if its words match the old slate.
        suggestionBar?.resetScrollPosition()

        // Apply user word case preservation BEFORE shift transformation (proper nouns like "Boston"),
        // then the shift/caps-lock-at-swipe-start transform — IDENTICAL to the legacy IC path so
        // shift/caps casing (oracle 2/3) is unchanged.
        //
        // Sentence-start gap (device-confirmed): the swipe path's ONLY casing input was the
        // shift latch snapshotted at gesture START, and that snapshot goes stale across
        // autocap's 50ms delayed latch, suggestion commits Autocapitalisation's cursor
        // tracker never saw, and selection-update races — so a swiped "bowie" committed
        // lowercase where tap typing produced "Bowie". When no shift state was latched,
        // consult the SAME decision the tap path's autocap uses (setting + field CAP flags +
        // getCursorCapsMode), evaluated here at commit time. Explicit shift/caps-lock still
        // wins; this is NOT proper-noun casing. Pinned by SwipeAutocapCommitTest.
        val casedPredictions = predictionCoordinator.getWordPredictor()
            ?.applyUserWordCaseToList(predictions) ?: predictions
        val abbreviationPrefix = if (!passwordField && !shiftLocked && polishProse(editorInfo))
            PolishAbbreviation.prefix(ic,editorInfo) else null
        val autocapAtCursor = !shiftActive && !shiftLocked && initialForSwipe(abbreviationPrefix)
        val transformedPredictions = casedPredictions.map {
            applyShiftTransformation(it, shiftActive || autocapAtCursor, shiftLocked)
        }

        // Step 4: context rescoring of the ENGINE slate, before the augment.
        //
        // Deliberately here and not later: possessives are appended by the augment below and are
        // not engine candidates, so rescoring after it would let a learned bigram reorder a form
        // the decoder never produced. Everything downstream — the bar, the auto-insert target,
        // the provenance metas — reads the order this returns.
        // CK-150-024: the per-word labels are only meaningful while they line up with the words.
        // Both transforms above are 1:1 maps (applyUserWordCaseToList / applyShiftTransformation),
        // so alignment survives them; the rescorer is a PERMUTATION and is therefore handed the
        // list so it can apply the same one. A caller-supplied list of the wrong length is dropped
        // here rather than propagated — the language-wide gate is the safe fallback.
        val engineLanguages = languages?.takeIf { it.size == predictions.size }
        // W8: a password field reaches here only with swipe_on_password_fields opted in. Its
        // candidates must not be reordered by learned typing history either.
        val learnedSlate = if (passwordField) {
            RescoredSlate(transformedPredictions, scores ?: emptyList(), engineLanguages, null)
        } else {
            rescoreWithContext(transformedPredictions, scores, engineLanguages)
        }
        val tiny = if (combinedPolish && !passwordField && !shiftActive && !shiftLocked &&
            !autocapAtCursor && learnedSlate.promotedIndex == null && learnedSlate.languages == null &&
            learnedSlate.words == predictions && learnedSlate.words.size == learnedSlate.scores.size)
            tinyFor(editorInfo) else null
        var endingContext = emptyList<String>()
        val tinyIndex = if (tiny != null && ic != null) runCatching {
            val prefix = ic.getTextBeforeCursor(512, 0)?.toString() ?: return@runCatching 0
            if (SmartAutoSpace.continuesUrl(prefix) || !ic.getSelectedText(0).isNullOrEmpty() ||
                ic.getTextAfterCursor(1, 0)?.isEmpty() != true) return@runCatching 0
            endingContext = TinyPolishModel.tokens(prefix)
            val index = tiny.rank(endingContext, learnedSlate.words)
            if (index > 0 && predictionCoordinator.getWordPredictor()
                    ?.isWordDisabled(learnedSlate.words[index]) == false) index else 0
        }.getOrDefault(0) else 0
        val rescored = if (tinyIndex > 0) {
            val order = listOf(tinyIndex) + learnedSlate.words.indices.filter { it != tinyIndex }
            learnedSlate.copy(words = order.map { learnedSlate.words[it] },
                scores = order.map { learnedSlate.scores[it] })
        } else if (polishCasePicker != null && !manualLower && !passwordField && !shiftActive &&
            !shiftLocked && !autocapAtCursor && config.polish_case_ranking &&
            config.swipe_engine_mode == "polish_hybrid" && !config.herbert_live_enabled &&
            learnedSlate.promotedIndex == null && learnedSlate.languages == null &&
            ic != null && editorInfo != null && completionFieldAllowed(editorInfo) &&
            (editorInfo.inputType and InputType.TYPE_MASK_VARIATION) in setOf(
                InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
            ) && activeLanguageCode() == "pl") {
            val before = try { ic.getTextBeforeCursor(48, 0)?.toString() } catch (_: Exception) { null }
            val index = before?.let { polishCasePicker(it, learnedSlate.words, learnedSlate.scores) } ?: 0
            if (index in 1..2 && index < learnedSlate.words.size &&
                learnedSlate.words.size == learnedSlate.scores.size) {
                val order = listOf(index) + learnedSlate.words.indices.filter { it != index }
                learnedSlate.copy(words = order.map { learnedSlate.words[it] },
                    scores = order.map { learnedSlate.scores[it] })
            } else learnedSlate
        } else learnedSlate
        val rescoredPredictions = rescored.words
        val rescoredScores = rescored.scores
        val promotedIndex = rescored.promotedIndex

        // D1: augment the bar list with possessive forms (transient-style augment reused from the tap
        // path). Kept aligned with scores; possessives appended at the end so the top prediction is
        // unchanged and the auto-insert target below is still the highest-scoring word.
        // ENGLISH ONLY (2026-07-23): see [shouldAugmentPossessives] for the rule and why the
        // gate deliberately covers the swipe path too (audit n-1).
        //
        // A dual-language slate (CK-150-024) carries per-word languages and is gated WORD BY WORD
        // instead — see [shouldAugmentPossessiveAt]. That path deliberately ignores the active
        // (primary) language: in a merged en+fr slate the primary tells you nothing about the
        // candidate in slot 2.
        val activeLanguage = predictionCoordinator.getDictionaryManager()?.getCurrentLanguage()
        val topLanguage = rescored.languages?.firstOrNull() ?: activeLanguage
        val provider = topLanguage?.let {
            predictionCoordinator.getDictionaryManager()?.getLanguageIntelligenceProvider(it)
        }
        val surfaceSlate = SwipeSurfaceVariants.expand(
            rescoredPredictions, rescoredScores, rescored.languages,
            if (manualLower) null else provider, shiftActive || autocapAtCursor, shiftLocked,
            (config.edit_behavior ?: EditBehaviorOptions()).showCaseVariants,
        )
        fun publishSwipeSlate(rankedSlate: SwipeSurfaceVariants.Slate) {
            val surfaceSlate = SwipeSurfaceVariants.present(rankedSlate, topLanguage)
            val barWords = surfaceSlate.words.toMutableList()
            val barScores = surfaceSlate.scores.toMutableList()
            val engineWordCount = barWords.size
            val barLanguages = surfaceSlate.languages
            // Metadata only: do not add editor text to logs from arbitrary app fields.
            sendDebugLog(
                "TRIAL word-strip-v15 app=${BuildConfig.APPLICATION_ID} " +
                    "autocap=${config.autocapitalisation} capAtCursor=$autocapAtCursor " +
                    "before=${config.auto_space_before_suggestion} after=${config.auto_space_after_suggestion} " +
                    "format=${editorInfo != null} " +
                    "language=$topLanguage provider=${provider != null} " +
                    "exactForms=${surfaceSlate.exactCase.count { it }}\n"
            )
            if (barLanguages != null) {
                augmentPredictionsWithPossessives(barWords, barScores, barLanguages)
            } else if (shouldAugmentPossessives(activeLanguage)) {
                augmentPredictionsWithPossessives(barWords, barScores, null)
            }

            // Task B: provenance metas — engine outputs first, then any appended
            // possessive forms (augment appends at the end, so index >= engineWordCount
            // means POSSESSIVE). M2: prefer the routed-engine origin threaded by the
            // caller; the mode-derived fallback only covers legacy callers.
            val swipeOrigin = origin ?: SuggestionOrigin.forSwipeEngineMode(config.swipe_engine_mode)
            val barMetas = MutableList(barWords.size) { i ->
                SuggestionMeta(
                    if (i < engineWordCount) swipeOrigin else SuggestionOrigin.POSSESSIVE,
                    preserveExactCase = surfaceSlate.exactCase.getOrElse(i) { false },
                )
            }
            // §6.5: a context-promoted rank 1 carries a note, so a misbehaving promotion is
            // diagnosable from the long-press sheet instead of being invisible. The engine ORIGIN is
            // deliberately kept — the word still came from the decoder; context only moved it.
            if (promotedIndex != null && barMetas.isNotEmpty()) {
                barMetas[0] = barMetas[0].copy(note = ProvenanceNote.PromotedByLearnedContext)
            }

            // Resolve variants before insertion. Keep learned promotions, case ranking,
            // explicit Shift, protected editors and live HerBERT independent.
            val leader = barWords.firstOrNull().orEmpty()
            val level = config.polish_context_level
            val polishField = topLanguage == "pl" && barLanguages?.all { it == "pl" } != false &&
                config.swipe_engine_mode == "polish_hybrid" && !config.herbert_live_enabled &&
                !passwordField && !shiftActive && !shiftLocked && !autocapAtCursor &&
                ic != null && editorInfo != null && completionFieldAllowed(editorInfo) &&
                EditorSpacingPolicy.allowsAutomaticSpacing(editorInfo, false) &&
                !EditorSpacingPolicy.keepPeriodAttached(editorInfo) &&
                (editorInfo.inputType and InputType.TYPE_MASK_VARIATION) in setOf(
                    InputType.TYPE_TEXT_VARIATION_NORMAL, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                    InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT
                ) &&
                barWords.size == barScores.size && barWords.size == barMetas.size
            val allowComma = (polishField || (topLanguage == "pl" && barLanguages?.all { it == "pl" } != false &&
                !passwordField && !shiftActive && !shiftLocked && !autocapAtCursor &&
                editorInfo != null && ReviewController.allowed(editorInfo) && polishProse(editorInfo))) &&
                config.polish_auto_comma
            val contextualWord = if (tinyIndex == 0 && polishField && ic != null &&
                PolishContextEngine.relevant(leader, level, config.polish_context_caps, config.polish_auto_comma)) {
                val prefix = try { ic.getTextBeforeCursor(64, 0)?.toString() } catch (_: Exception) { null }
                val wanted = prefix?.takeUnless { SmartAutoSpace.continuesUrl(it) }?.let {
                    // Resolve the conjunction BEFORE deciding whether to insert punctuation.
                    when {
                        allowComma && (leader == "ze" || leader == "że") &&
                            PolishContextEngine.comma(it, "że", level) -> "że"
                        allowComma && (leader == "zęby" || leader == "żeby") &&
                            PolishContextEngine.comma(it, "żeby", level) -> "żeby"
                        promotedIndex != null -> null
                        else -> PolishContextEngine.choose(it, leader, level, config.polish_context_caps)
                    }
                }
                val predictor = predictionCoordinator.getWordPredictor()
                if (wanted != null && predictor != null && !predictor.isWordDisabled(wanted) &&
                    (wanted in barWords || predictor.isInDictionary(wanted, false))) {
                    PolishSuggestionOrder.front(wanted, barWords, barScores, barMetas)
                    wanted
                } else null
            } else null
            if (contextualWord == null && tinyIndex == 0 && polishField && tiny != null &&
                endingContext.isNotEmpty() && leader == learnedSlate.words.firstOrNull()) {
                predictionCoordinator.getWordPredictor()?.let { predictor ->
                    val other = PolishSuggestionOrder.counterpart(leader, predictor)
                    if (other != null && tiny.preferEnding(endingContext, leader, other)) {
                        PolishSuggestionOrder.front(other, barWords, barScores, barMetas)
                    }
                }
            }

            val streetTitle = !manualLower && config.autocapitalisation && topLanguage == "pl" && barLanguages == null &&
                !config.herbert_live_enabled && PolishAbbreviation.streetName(abbreviationPrefix,barWords.firstOrNull().orEmpty())
            val pairedCase = !manualLower && abbreviationPrefix != null && (streetTitle || PolishAbbreviation.canFinish(abbreviationPrefix)) &&
                topLanguage == "pl" && barLanguages == null && !config.herbert_live_enabled &&
                (config.edit_behavior ?: EditBehaviorOptions()).showCaseVariants
            val preferTitle = streetTitle || (pairedCase && config.autocapitalisation && config.polish_tiny_v3 &&
                PolishAbbreviation.newSentence(abbreviationPrefix.orEmpty(),TinyPolishRuntime.boundaries))
            val nameOnly = if (!manualLower && abbreviationPrefix != null && topLanguage == "pl" && barLanguages == null &&
                !shiftLocked && !config.herbert_live_enabled && leader.isNotEmpty())
                provider?.lookup(leader)?.capitalization?.variants?.singleOrNull()?.surface?.let {
                    it.firstOrNull()?.isUpperCase() == true && it.equals(leader,true)
                } == true else false
            if (streetTitle || pairedCase || nameOnly) PolishAbbreviation.offerCase(
                barWords,barScores,barMetas,provider,preferTitle,shiftActive,
                showAlternative = pairedCase,
                lowerIsKnown = (streetTitle || pairedCase) && leader.lowercase() in casedPredictions)

            if (manualLower) PolishStripCase.lowerChoices(barWords,barScores,barMetas)
            val polishStrip = topLanguage == "pl" && !passwordField && polishProse(editorInfo) &&
                barLanguages?.all { it == "pl" } != false
            val caseMode = PolishStripCase.mode(shiftLocked,
                shiftActive || autocapAtCursor || (preferTitle && !streetTitle), streetTitle)
            suggestionBar?.let { bar ->
                bar.setShowDebugScores(config.swipe_show_debug_scores)
                bar.setShowOriginMarkers(config.suggestion_provenance_markers)
                bar.setSuggestionsWithScores(barWords, barScores, barMetas)

                // Auto-insert the top (highest-scoring) prediction through THE single commit engine
                // (step 6): haptic + manual-typing termination + tracking clear were absorbed verbatim
                // from the deleted InputCoordinator.autoInsertTopSuggestion.
                barWords.firstOrNull()?.takeIf { it.isNotEmpty() }?.let { topPrediction ->
                    inputCoordinator.triggerSwipeCompleteHaptic()

                    // Typed chars are already committed via KeyEventHandler.send_text(). End their
                    // tracking here, but let the shared commit below decide the separator from the
                    // actual editor text, field and preferences. A separate space commit bypassed
                    // those rules, including in search/password fields and with leading space off.
                    // W5 (audit 2026-09-26): the swipe ENDS whatever the user was typing (a word, or a
                    // joiner stem like "kids'"), exactly as a typed space would — so it goes through the
                    // learn funnel first, BEFORE the swiped word, and the context LM records
                    // typed→swiped in order. Previously it was never learned. No-op when nothing is
                    // pending. Take the typing-in-progress test first: a successful flush clears
                    // the tracker's word. Cursor synchronization can also populate this buffer;
                    // its presence alone is never evidence that a separator is missing.
                    val typingInProgress = contextTracker.getCurrentWordLength() > 0
                    flushPendingTypedWord(ic)
                    if (typingInProgress && ic != null) {
                        contextTracker.clearCurrentWord()
                        contextTracker.clearLastAutoInsertedWord()
                        contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                    }

                    // A new swipe supersedes a swipe-correction offer the bar was showing.
                    if (swipePreferenceOffer != null) {
                        swipePreferenceOffer = null
                        specialPromptActive = false
                    }

                    // Clear tracking BEFORE the commit so consecutive swipes APPEND (the replace branch
                    // in onSuggestionSelected must not fire on an auto-insert).
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)

                    // D5: snapshot swipe state before the commit resets wasLastInputSwipe.
                    val wasSwipeAutoInsert = contextTracker.wasLastInputSwipe()
                    val swipeData = inputCoordinator.getCurrentSwipeData()

                    // Swipe Playground (2026-09-03): enrich the capture with the ranking the bar
                    // displays and the swipe-end→results latency BEFORE either store runs, so
                    // both the gated global row (MLDataCollector copies enrichment over) and the
                    // playground row carry them. timestampUtc is set at capture time (swipe end),
                    // so the delta here is decode + routing + presentation.
                    swipeData?.let {
                        it.setCandidates(barWords, barScores)
                        it.setDecodeLatencyMs(System.currentTimeMillis() - it.timestampUtc)
                    }

                    settleObservation(ic,editorInfo,continued = gestureEndpoints != null)
                    swipeAccepted = false
                    swipeReviewAt = -1
                    val committedWord = onSuggestionSelected(
                        topPrediction, ic, editorInfo, resources, isManualSelection = false,
                        allowPolishComma = allowComma
                    )

                    if (swipeAccepted && wasSwipeAutoInsert && swipeReviewAt >= 0 &&
                        committedWord != null && !passwordField && !shiftLocked &&
                        (!shiftActive || swipeReviewAt == 0 || abbreviationPrefix != null && initialForSwipe(abbreviationPrefix)) &&
                        topLanguage == "pl" && barLanguages?.all { it == "pl" } != false &&
                        editorInfo != null && ReviewController.allowed(editorInfo) && hasReviewLine?.invoke() == true) {
                        val slate = (listOf(committedWord) + crossings + rescoredPredictions.take(10))
                            .filter { it.length in 3..32 && it.all(Char::isLetter) }
                            .distinctBy { it.lowercase() }.take(5)
                        if (slate.firstOrNull() == committedWord) reviewSlate?.invoke(swipeReviewAt,slate)
                    }

                    // D5 LANDED (step 6): swipe ML capture through MLDataCollector — the single
                    // implementation the tap path (SuggestionBridge) already uses.
                    //
                    // 2026-09-09: the `&& config.swipe_debug_detailed_logging` conjunct was REMOVED
                    // (maintainer report: "broken collection toggle"). It was inherited verbatim from
                    // IC's old inline debug block, but it is a DEVELOPER flag: default-off, and only
                    // rendered at all after Swipe Debug mode is switched on in the Advanced section.
                    // Its presence here meant the documented privacy control governed nothing on the
                    // auto-insert path — the dominant path for swipe input — so a user who enabled
                    // "Swipe Pattern Data" and swiped normally stored zero rows while the section's
                    // own empty state told them to "Enable collection above to start storing
                    // patterns". The tap-a-suggestion path (SuggestionBridge) never carried the
                    // conjunct, which is why collection looked half-alive rather than dead.
                    //
                    // Gating is now data availability only. Consent is NOT weakened: the collector
                    // re-checks PrivacyManager.canCollectSwipeData() (the master on-device-learning
                    // gate ANDed with privacy_collect_swipe, both default-safe) before touching the
                    // store, and it owns the daily retention sweep + MAX_STORED_ROWS cap that keep
                    // the database bounded now that the path is actually reachable.
                    // W8 (audit 2026-09-26): a swipe trace in a password field IS the password — it is
                    // never captured, whatever the collection consent says.
                    // Feature B (swipe-correction resolution): keep the stored row's trace id so a
                    // later correction of this swipe relabels exactly that row.
                    var storedTraceId: String? = null
                    val storedGlobally =
                        if (wasSwipeAutoInsert && swipeData != null && !passwordField) {
                            mlDataCollector.collectAndStoreSwipeData(
                                committedWord ?: topPrediction,
                                swipeData,
                                inputCoordinator.keyboardHeightPx(),
                                predictionCoordinator.getMlDataStore(),
                                onStored = { storedTraceId = it }
                            )
                        } else {
                            false
                        }

                    // Swipe Playground: while the playground activity is open (debug mode on),
                    // persist the enriched trace (skipped when the global path above already
                    // stored this swipe — no duplicate rows) and push the live panel payload.
                    // Explicit-session recording — see PlaygroundTraceRecorder's KDoc for why
                    // this deliberately sits outside LearningGate.canCollectSwipeMl.
                    if (debugMode && !passwordField) {
                        PlaygroundTraceRecorder.recordAndBroadcast(
                            context,
                            swipeData,
                            committedWord ?: topPrediction.removePrefix("raw:"),
                            engineWordCount,
                            storedGlobally
                        )
                    }
                    inputCoordinator.resetSwipeData()

                    // Clear the latched shift indicator after a shift+swipe commit; caps lock stays
                    // until the user unlocks it (was IC.onSuggestionSelected's post-commit clearing).
                    if (shiftActive && !shiftLocked) {
                        inputCoordinator.clearLatchedShiftAfterSwipe()
                    }

                    // Track the auto-inserted word so tapping an alternate replaces ONLY this word.
                    // Resolved 2026-08-06 (was a TODO carried from the deleted IC engine): the word
                    // actually sitting in the editor is onSuggestionSelected's RETURN — final
                    // autocorrect and I-word handling may have rewritten the raw prediction, and the
                    // REPLACE branch deletes lastAutoInsertedWord.length + 1 chars, so tracking the
                    // raw word desynced deletion counts whenever the correction changed the length.
                    // (The learn funnel was already correct either way: updateContext() inside
                    // onSuggestionSelected records the post-autocorrect word.) A null return means
                    // nothing was committed (no InputConnection) — fall back to the raw prediction
                    // so the tracking state stays populated exactly as before.
                    contextTracker.setLastAutoInsertedWord(
                        committedWord ?: topPrediction.removePrefix("raw:")
                    )
                    contextTracker.setLastCommitSource(PredictionSource.SWIPE)

                    // Swipe-correction tracking: remember this auto-insert (the word in the editor,
                    // the engine slate it came from, its ML row) so a bar tap or backspace undo that
                    // rejects it can be recorded as a correction.
                    noteSwipeAutoInsert(
                        committedWord ?: topPrediction.removePrefix("raw:"),
                        rescoredPredictions, storedTraceId, ic, editorInfo
                    )

                    // Final correction can change the word after the first rendering.
                    if (topLanguage == "pl" && !passwordField && barLanguages?.all { it == "pl" } != false) {
                        predictionCoordinator.getWordPredictor()?.let { predictor ->
                            PolishSuggestionOrder.arrange(committedWord ?: topPrediction, barWords,
                                barScores, barMetas, predictor, committed = true, polishForms = polishForms)
                            if (contextualWord != null && barWords.firstOrNull() == contextualWord) {
                                val other = when (contextualWord) {
                                    "że" -> "ze"
                                    "ze" -> "że"
                                    else -> if (leader != contextualWord) leader else ""
                                }
                                if (other.isNotEmpty() && other in barWords && !predictor.isWordDisabled(other)) {
                                    PolishSuggestionOrder.move(other, 1, barWords, barScores, barMetas)
                                }
                            }
                        }
                    }

                    // The chosen word and the SI evidence have already been recorded.
                    // A single hint normally takes slot three. Pairs are grouped below.
                    if (shortHint != null && topLanguage == "pl" && barLanguages == null &&
                        barWords.isNotEmpty() && barWords.size == barScores.size && barWords.size == barMetas.size &&
                        barWords.take(3).none { it.equals(shortHint, ignoreCase = true) }) {
                        val existing = barWords.firstOrNull { it.equals(shortHint, ignoreCase = true) }
                        val form = existing ?: if (shiftActive || autocapAtCursor)
                            shortHint.replaceFirstChar { it.uppercaseChar() } else shortHint
                        PolishSuggestionOrder.move(form, minOf(2, barWords.size), barWords, barScores, barMetas)
                    }

                    if (topLanguage == "pl" && barLanguages?.all { it == "pl" } != false &&
                        !passwordField && !config.herbert_live_enabled && config.swipe_engine_mode == "polish_hybrid" &&
                        editorInfo != null && completionFieldAllowed(editorInfo) &&
                        EditorSpacingPolicy.allowsAutomaticSpacing(editorInfo, false) &&
                        !EditorSpacingPolicy.keepPeriodAttached(editorInfo)) {
                        predictionCoordinator.getWordPredictor()?.let { predictor ->
                            val visibleHint = shortHint?.let { hint ->
                                barWords.take(3).firstOrNull { it.equals(hint, true) }
                            }
                            PolishSuggestionOrder.pairStrip(barWords, barScores, barMetas, predictor, visibleHint) { a, b ->
                                tiny?.preferEnding(endingContext, a, b) == true
                            }
                            if (visibleHint == null && !shiftLocked) {
                                val sameWord = predictions.firstOrNull()?.equals(barWords.firstOrNull(),true) == true
                                if (!sameWord || !PolishSuggestionOrder.missingInitial(
                                        polishStartKeys,barWords,barScores,barMetas,predictor))
                                    PolishSuggestionOrder.adjacentEnding(barWords,barScores,barMetas,predictor)
                            }
                        }
                    }

                    if (pairedCase && barWords.firstOrNull() == topPrediction) {
                        // Move the existing alternate back beside the committed word.
                        val other = if (topPrediction.first().isUpperCase()) topPrediction.lowercase()
                            else topPrediction.replaceFirstChar { it.uppercaseChar() }
                        if (other != topPrediction && other in barWords && barWords.size == barMetas.size &&
                            barWords.size == barScores.size) {
                            PolishSuggestionOrder.move(other,1,barWords,barScores,barMetas)
                            barMetas[1] = barMetas[1].copy(preserveExactCase = true)
                        }
                    }
                    // A completed swipe bypasses prefix predictions. Present the actual
                    // spelling first, with its alternative as a replacement, not a next word.
                    if (committedWord != null && PolishAbbreviation.offerPeriod(committedWord,abbreviationPrefix) &&
                        topLanguage == "pl" && barLanguages == null && !passwordField && polishProse(editorInfo) &&
                        barWords.isNotEmpty() && barWords.size == barScores.size && barWords.size == barMetas.size) {
                        val dotted = "$committedWord."
                        val preferDot = committedWord.equals("ul",true) ||
                            (ic != null && keyeventhandler.dotLength(ic,committedWord) == committedWord.length + 2)
                        PolishSuggestionOrder.front(if (preferDot) dotted else committedWord,barWords,barScores,barMetas)
                        PolishSuggestionOrder.move(if (preferDot) committedWord else dotted,1,barWords,barScores,barMetas)
                        barMetas[1] = barMetas[1].copy(preserveExactCase = true)
                    }
                    if (manualLower) PolishStripCase.lowerChoices(barWords,barScores,barMetas,committed = true)
                    else if (polishStrip) PolishStripCase.finish(barWords,caseMode,provider,committed = true)
                    // Casing and ending variants can displace an earlier trace hint.
                    // Keep the committed spelling at slot zero and the hint in view.
                    if (shortHint != null && topLanguage == "pl" && barLanguages == null &&
                        barWords.isNotEmpty() && barWords.size == barScores.size && barWords.size == barMetas.size &&
                        barWords.take(3).none { it.equals(shortHint,true) }) {
                        val form = barWords.firstOrNull { it.equals(shortHint,true) }
                            ?: if (shiftActive || autocapAtCursor) shortHint.replaceFirstChar { it.uppercaseChar() } else shortHint
                        PolishSuggestionOrder.move(form,minOf(2,barWords.size),barWords,barScores,barMetas)
                    }
                    if (crossings.isNotEmpty() && topLanguage == "pl" && barLanguages == null &&
                        barWords.isNotEmpty() && barWords.size == barScores.size && barWords.size == barMetas.size &&
                        barWords.first().equals(predictions.firstOrNull(),true)) {
                        var slot = 1
                        for (word in crossings) {
                            if (barWords.first().equals(word,true)) continue
                            val form = barWords.firstOrNull { it.equals(word,true) }
                                ?: if (shiftActive || autocapAtCursor) word.replaceFirstChar { it.uppercaseChar() } else word
                            PolishSuggestionOrder.move(form,slot++,barWords,barScores,barMetas)
                        }
                    }
                    // Re-display the augmented+transformed correction list (D1: possessives persist in
                    // the final swipe bar).
                    bar.setSuggestionsWithScores(barWords, barScores, barMetas)

                    if (gestureEndpoints != null && swipeAccepted && wasSwipeAutoInsert &&
                        committedWord != null && ic != null && editorInfo != null &&
                        observePolishGestures(editorInfo) && !shiftLocked && barLanguages == null) {
                        val trial = GestureProfiles.begin(context,gestureEndpoints,committedWord,barWords)
                        observing = trial?.let { ObservedGesture(it,ic,editorInfo,android.os.SystemClock.elapsedRealtime()) }
                    }

                    // Next-word call-site 3 (audit §4.4): keep the swipe ALTERNATES
                    // (the user may still correct the swipe) and APPEND up to
                    // MAX_SWIPE_APPEND next-word candidates. Per-suggestion NEXT_WORD
                    // metas make the tap path append-after (not replace) for these
                    // entries. Generation runs on the predictionTasks executor (L3 —
                    // the first lookup of a language lazily loads its persisted
                    // n-gram blobs, which janked the UI thread when this ran inline).
                    // W8: no next-word candidates in a password field (the tier gate only sees
                    // the tracked mode, which lags the live EditorInfo before onStartInputView).
                    if (!passwordField) {
                        if (hasReviewLine?.invoke() != true) appendNextWordToSwipeAlternates(bar, barWords, barScores, barMetas, editorInfo)
                    }
                }
            }
        }
        if (!tryHerbertSwipe(surfaceSlate, ic, editorInfo, topLanguage, provider,
                manualLower || shiftActive || shiftLocked || autocapAtCursor || casedPredictions != predictions,
                origin ?: SuggestionOrigin.forSwipeEngineMode(config.swipe_engine_mode), ::publishSwipeSlate)) {
            publishSwipeSlate(surfaceSlate)
        }
    }

    private var herbertExtractionRequest: android.view.inputmethod.ExtractedTextRequest? = null
    private fun herbertSelection(ic: InputConnection): android.view.inputmethod.ExtractedText? {
        val request = herbertExtractionRequest ?: android.view.inputmethod.ExtractedTextRequest().also {
            herbertExtractionRequest = it
        }
        return ic.getExtractedText(request, 0)
    }

    /** Bounded pre-commit trial: source group only, original editor bytes and snapshot identity. */
    private fun tryHerbertSwipe(
        slate: SwipeSurfaceVariants.Slate, ic: InputConnection?, info: EditorInfo?,
        language: String?, provider: LanguageIntelligenceProvider?, protectedCase: Boolean,
        origin: SuggestionOrigin, publish: (SwipeSurfaceVariants.Slate) -> Unit,
    ): Boolean {
        if (!config.herbert_live_enabled || protectedCase || origin != SuggestionOrigin.GEOMETRIC ||
            language != "pl" || provider == null || ic == null || info == null ||
            !fieldAllowsPersonalizedLearning || (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0 ||
            isPasswordMode || SuggestionBar.isPasswordField(info) ||
            !EditorSpacingPolicy.allowsAutomaticSpacing(info, false) || isTermuxEditor(info) ||
            liveEditorProvider == null) return false
        if (HerbertLiveRuntime.state != HerbertLiveRuntime.State.READY) return false
        val group = HerbertLiveSlate.group(slate, provider) ?: return false
        val raw = try { ic.getTextBeforeCursor(HerbertContextWindow.MAX_UNITS + 1, 0)?.toString() } catch (_: Exception) { null }
            ?: return false
        val et = try { herbertSelection(ic) } catch (_: Exception) { null }
            ?: return false
        if (et.selectionStart < 0 || et.selectionStart != et.selectionEnd) return false
        val anchor = et.startOffset + et.selectionStart
        if (anchor < raw.length) return false
        val after = try { ic.getTextAfterCursor(32, 0)?.toString() } catch (_: Exception) { null } ?: return false
        if (after.firstOrNull()?.isLetterOrDigit() == true) return false
        var safeRaw = raw
        // A provider may return fewer bytes than requested. Discard a possibly partial oldest word.
        if (anchor > raw.length && raw.length <= HerbertContextWindow.MAX_UNITS && raw.firstOrNull()?.isWhitespace() == false) {
            safeRaw = raw.dropWhile { !it.isWhitespace() }
        }
        val words = config.herbert_context_words
        val wait = config.herbert_wait_ms
        val enabled = config.herbert_live_enabled
        val showVariants = (config.edit_behavior ?: EditBehaviorOptions()).showCaseVariants
        val contextText = HerbertContextWindow.liveSentence(safeRaw, words)
        if (contextText.isBlank()) return false
        val revision = editorPredictionRevision
        val modelRevision = HerbertLiveRuntime.revision
        val identity = HerbertRequestIdentity(revision, revision, anchor, anchor, revision, "pl",
            provider.packageInfo().toString(), modelRevision, contextText)
        val deadline = System.nanoTime() + wait * 1_000_000L
        val decision = HerbertSwipeDecision(slate, group, identity, deadline)
        fun current(): HerbertRequestIdentity? = try {
            val live = liveEditorProvider?.invoke()
            val currentLanguage = predictionCoordinator.getDictionaryManager()?.getCurrentLanguage()
            val currentProvider = predictionCoordinator.getDictionaryManager()?.getLanguageIntelligenceProvider("pl")
            val selection = herbertSelection(ic)
            if (live == null || live.first !== ic || live.second !== info || editorPredictionRevision != revision ||
                !fieldAllowsPersonalizedLearning || SuggestionBar.isPasswordField(info) ||
                (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0 ||
                !EditorSpacingPolicy.allowsAutomaticSpacing(info, false) ||
                currentLanguage != "pl" || currentProvider !== provider ||
                config.herbert_live_enabled != enabled || config.herbert_context_words != words ||
                config.herbert_wait_ms != wait || (config.edit_behavior ?: EditBehaviorOptions()).showCaseVariants != showVariants ||
                HerbertLiveRuntime.revision != modelRevision ||
                selection == null || selection.startOffset + selection.selectionStart != anchor ||
                selection.selectionStart != selection.selectionEnd ||
                ic.getTextBeforeCursor(HerbertContextWindow.MAX_UNITS + 1, 0)?.toString() != raw ||
                ic.getTextAfterCursor(32, 0)?.toString() != after) null else identity
        } catch (_: Exception) { null }
        lateinit var timeout: Runnable
        fun finish(scores: Map<String, Float>?) {
            val result = decision.finish(scores, current(), System.nanoTime()) ?: return
            mainHandler.removeCallbacks(timeout)
            cancelPendingHerbert = null; pendingHerbertFallback = null
            HerbertLiveRuntime.noteResult(scores != null && System.nanoTime() < deadline)
            publish(result)
        }
        timeout = Runnable { finish(null) }
        if (!HerbertLiveRuntime.rank(contextText, group, words) { scores, token ->
                if (token == modelRevision) finish(scores) else decision.cancel()
            }) return false
        suggestionBar?.clearSuggestions()
        pendingHerbertFallback = { finish(null) }
        cancelPendingHerbert = { decision.cancel(); mainHandler.removeCallbacks(timeout) }
        mainHandler.postDelayed(timeout, wait.toLong())
        return true
    }

    /**
     * Next-word call-site 3 (audit §4.4 recommended composition): after a swipe
     * auto-insert, append up to [NextWordPredictor.MAX_SWIPE_APPEND] next-word
     * candidates (learned tier when open, shipped tier always) AFTER the swipe alternates. The alternates are kept
     * so swipe correction still works; the appended entries carry NEXT_WORD
     * metas, which [onSuggestionSelected] uses to APPEND the tapped word
     * instead of replacing the auto-inserted swipe word.
     *
     * L3 (review 2026-08-06): candidate generation runs on the shared
     * [predictionTasks] executor, not the UI thread — the first lookup of a
     * language lazily LOADS its persisted n-gram blobs, which caused
     * first-swipe jank inline. The append post is guarded by the bar
     * generation (M6): if the bar changed while queued (user typed, new swipe),
     * the stale append is dropped.
     */
    private fun appendNextWordToSwipeAlternates(
        bar: SuggestionBar,
        barWords: MutableList<String>,
        barScores: MutableList<Int>,
        barMetas: MutableList<SuggestionMeta>,
        editorInfo: EditorInfo?
    ) {
        val generationAtSubmit = bar.contentGeneration()
        val revisionAtSubmit = editorPredictionRevision
        val contextWords = contextTracker.getContextWords().toList()
        predictionTasks.cancelAndSubmit {
            if (Thread.currentThread().isInterrupted) return@cancelAndSubmit
            val candidates = generateNextWordCandidates(editorInfo) ?: return@cancelAndSubmit

            val existingLower = barWords.map { it.lowercase() }.toHashSet()
            val appendWords = mutableListOf<String>()
            val appendScores = mutableListOf<Int>()
            val appendMetas = mutableListOf<SuggestionMeta>()
            for (candidate in candidates) {
                if (appendWords.size >= NextWordPredictor.MAX_SWIPE_APPEND) break
                if (candidate.word.lowercase() in existingLower) continue
                appendWords.add(capitalizeIWord(candidate.word))
                appendScores.add(candidate.score)
                appendMetas.add(
                    SuggestionMeta(
                        SuggestionOrigin.NEXT_WORD,
                        note = NextWordPredictor.provenanceNote(candidate, contextWords)
                    )
                )
            }
            if (appendWords.isEmpty() || Thread.currentThread().isInterrupted) return@cancelAndSubmit

            mainHandler.post {
                // M6: the swipe-alternates bar this append targets must still be
                // the live content — abort if anything replaced it while queued.
                if (bar.contentGeneration() != generationAtSubmit) return@post
                if (editorPredictionRevision != revisionAtSubmit || isPasswordMode) return@post
                finishNextWords(appendWords, contextWords, editorInfo, appended = true)
                barWords.addAll(appendWords)
                barScores.addAll(appendScores)
                barMetas.addAll(appendMetas)
                bar.setSuggestionsWithScores(barWords, barScores, barMetas)
            }
        }
    }

    // A next-word chip inserts at a different cursor position from a swipe correction.
    // On the append path, avoid another editor read for ordinary words.
    internal fun finishNextWords(words: MutableList<String>, contextWords: List<String>,
                                info: EditorInfo?, appended: Boolean) {
        if (info == null || !polishProse(info) || words.isEmpty()) return
        val locked = capsLockProvider?.invoke() == true
        val probe = !locked && config.autocapitalisation && (!appended ||
            PolishAbbreviation.keepStreetCase(contextWords.lastOrNull().orEmpty().trimEnd('.').lowercase()))
        val live = if (probe) liveEditorProvider?.invoke()?.takeIf { it.second === info } else null
        val prefix = live?.let { PolishAbbreviation.prefix(it.first,info) }
        val street = prefix != null && !config.herbert_live_enabled && PolishAbbreviation.expectsName(prefix)
        val initial = when {
            live == null -> false
            prefix != null -> PolishAbbreviation.startsSentence(prefix, info, config.auto_space_before_suggestion) ||
                (!config.herbert_live_enabled && config.polish_tiny_v3 &&
                    PolishAbbreviation.newSentence(prefix,TinyPolishRuntime.boundaries))
            appended -> false
            else -> Autocapitalisation.shouldCapitalizeAtCursor(live.first,info,config.autocapitalisation,
                allowAdjacentNumericPeriod = config.auto_space_before_suggestion,
                options = config.edit_behavior ?: EditBehaviorOptions())
        }
        PolishStripCase.finish(words, PolishStripCase.mode(locked,initial,street),
            predictionCoordinator.getDictionaryManager()?.getLanguageIntelligenceProvider("pl"))
    }

    /**
     * The next-word tier decision for the live editor state (maintainer decision 2026-09-26):
     * the STATIC tier needs only the feature pref and the ordinary suggestion-bar guards; the
     * LEARNED tier additionally needs the master learning gate, the context-aware pref and a
     * field that allows personalized learning. See [NextWordPredictor.decideTiers].
     */
    private fun nextWordTiers(editorInfo: EditorInfo?, hasContext: Boolean): NextWordPredictor.TierGate =
        NextWordPredictor.decideTiers(
            featureEnabled = config.next_word_prediction_enabled,
            wordPredictionEnabled = config.word_prediction_enabled,
            isPasswordMode = isPasswordMode,
            specialPromptActive = specialPromptActive,
            inTermuxApp = isTermuxEditor(editorInfo),
            hasContext = hasContext,
            onDeviceLearningEnabled = config.on_device_learning_enabled,
            contextAwareEnabled = config.context_aware_predictions_enabled,
            fieldAllowsPersonalizedLearning = fieldAllowsPersonalizedLearning // M5
        )

    /**
     * Shared gated next-word generation for the swipe append (call-site 3). Returns null when
     * the static-tier guards fail (feature off, password/prompt/Termux, empty context) or
     * nothing survives the filters. The learned stores are read only when the learned tier is
     * open ([NextWordPredictor.candidatesFor]).
     */
    internal var reviewTyped: ((ReviewEdit, Boolean) -> Unit)? = null
    internal var hasReviewLine: (() -> Boolean)? = null

    /** Off the UI thread, using a snapshot of the editor instead of the previous field. */
    internal fun linePrediction(info: EditorInfo, words: List<String>, seeds: List<String>): String? {
        val tiers = nextWordTiers(info,words.isNotEmpty())
        if (!tiers.showStatic) return null
        val predictor = predictionCoordinator.getWordPredictor() ?: return null
        val learned = if (tiers.useLearned) NextWordPredictor.candidatesFor(tiers,words,predictor)
            .firstOrNull { !it.fromStaticSeed && it.word.all(Char::isLetter) }?.word else null
        return learned ?: seeds.firstOrNull {
            !it.equals(words.lastOrNull(),true) && !predictor.isWordDisabled(it) &&
                predictor.isInDictionary(it,false)
        }
    }

    private fun generateNextWordCandidates(editorInfo: EditorInfo?): List<NextWordPredictor.Candidate>? {
        val contextWords = contextTracker.getContextWords().toList()
        val tiers = nextWordTiers(editorInfo, hasContext = contextWords.isNotEmpty())
        if (!tiers.showStatic) return null
        val predictor = predictionCoordinator.getWordPredictor() ?: return null
        return NextWordPredictor.candidatesFor(tiers, contextWords, predictor).ifEmpty { null }
    }

    /**
     * Called when user selects a suggestion from the suggestion bar.
     * Handles autocorrect, text replacement, and context updates.
     *
     * @param word Selected word
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     * @param resources Resources for metrics
     * @param isManualSelection True if user explicitly tapped a suggestion (skip final autocorrect),
     *                          false for auto-insert after swipe (final autocorrect may apply)
     * @return the processed word that was committed (post autocorrect / I-word handling), or null
     *         when nothing was committed (blank input, special-suggestion routes, autocorrect undo,
     *         or no InputConnection). Step 6: the swipe auto-insert path uses this for ML capture.
     */
    fun onSuggestionSelected(
        word: String?,
        ic: InputConnection?,
        editorInfo: EditorInfo?,
        resources: Resources,
        isManualSelection: Boolean = false,
        allowPolishComma: Boolean = false
    ): String? {
        // Null/empty check
        if (word.isNullOrBlank()) return null
        val completion = structuredCompletionOffer?.takeIf { word in it.words }
        if (completion != null) {
            onEditorCursorChanged()
            return commitStructuredCompletion(completion, word, ic, editorInfo)
        }
        structuredCompletionOffer = null
        onEditorCursorChanged()

        // A suggestion tap supersedes an undoable "Added …" confirmation (none can be on screen
        // while a chip is tappable, but a programmatic selection must not leave one armed).
        suggestionBar?.dismissUndoableMessage()

        // Next-word tap (audit §4.4): a whole-bar next-word display OR (call-site
        // 3) a per-suggestion NEXT_WORD meta on a mixed swipe-alternates bar —
        // either way the commit is tagged NEXT_WORD below. Consumed either way —
        // any selection ends the next-word display state.
        val selectedMeta = suggestionBar?.getMetaForSuggestion(word)
        val choice = selectedMeta?.typedChoice
        if (isManualSelection && choice != null &&
            consumeTypedChoice(choice, word, ic, editorInfo)) return null
        val preserveExactCase = selectedMeta?.preserveExactCase == true
        val tappedOrigin = selectedMeta?.origin
        val wasNextWordSelection =
            nextWordSuggestionsActive || tappedOrigin == SuggestionOrigin.NEXT_WORD
        nextWordSuggestionsActive = false
        dismissStartupWords()

        // R3: Route the special-suggestion protocol through the shared typed
        // routing decision (single source of truth) instead of ad-hoc prefix
        // parsing. routeSuggestionSelection is pure and unit-tested.
        when (val route = routeSuggestionSelection(word)) {
            // "Add to dictionary?" tap → add the word to the user dictionary.
            is SelectionRoute.AddToDictionary -> {
                handleAddToDictionary(route.word, ic)
                return null
            }
            // "+word" adds the live exact token to the dictionary without rewriting text.
            is SelectionRoute.ExactAdd -> {
                handleExactWordAdd(route.word, ic, editorInfo)
                return null
            }
            // Swipe-correction offer (audit 2026-09-26): accept → personal dictionary.
            is SelectionRoute.PreferSwipeWord -> {
                handlePreferSwipeWord(route.word)
                return null
            }
            // Swipe-correction offer: "Don't ask" → never offer this word again.
            is SelectionRoute.DeclineSwipePreference -> {
                handleDeclineSwipePreference(route.word)
                return null
            }
            // Ordinary word: fall through to autocorrect/commit handling below.
            is SelectionRoute.CommitWord -> Unit
        }

        val repeatChoice = wordChoices?.takeIf { isManualSelection && !wasNextWordSelection &&
            suggestionBar?.contentGeneration() == it.generation }
        if (repeatChoice != null) {
            if (!keepWordChoices(ic,editorInfo) || suggestionBar?.getCurrentSuggestions()?.contains(word) != true) {
                wordChoices = null
                suggestionBar?.clearSuggestions()
                return null
            }
            if (word == repeatChoice.word) return word
        }
        clearAutocorrectBookmarks()
        // Check if this is an autocorrect undo (user tapped the original word after autocorrect)
        val lastAutocorrectOriginal = contextTracker.getLastAutocorrectOriginalWord()
        if (contextTracker.getLastCommitSource() == PredictionSource.AUTOCORRECT &&
            lastAutocorrectOriginal != null &&
            word.equals(lastAutocorrectOriginal, ignoreCase = true)
        ) {
            if (activeLanguageCode() != "pl") handleAutocorrectUndo(word, lastAutocorrectOriginal, ic, editorInfo)
            return null
        }

        var processedWord: String = word

        // Check if this is a raw prediction (user explicitly selected raw decoder output)
        // Raw predictions should skip autocorrect
        val isRawPrediction = processedWord.startsWith("raw:")

        // Strip "raw:" prefix before processing (v1.33.7: fixed regex to match actual prefix format)
        // Prefix format: "raw:word" not " [raw:0.08]"
        processedWord = processedWord.replace(Regex("^raw:"), "")

        // Issue #72: Capitalize "I" words (i → I, i'm → I'm, i'll → I'll)
        if (!preserveExactCase) processedWord = capitalizeIWord(processedWord)

        // Check if this is a known contraction (already has apostrophes from displayText)
        // If it is, skip autocorrect to prevent fuzzy matching to wrong words
        val isKnownContraction = contractionManager.isKnownContraction(processedWord)

        // v1.1.87 / step 6: also protect contraction KEYS (apostrophe-free forms like "dont",
        // "cest") — they must not be fuzzy-matched to similar words. Parity with the deleted
        // InputCoordinator engine; oracle scenario 11 pins "dont" committing verbatim.
        val isContractionKey = contractionManager.isContractionKey(processedWord)

        // Skip autocorrect for:
        // 1. Known contractions (prevent fuzzy matching)
        // 2. Contraction keys (apostrophe-free forms — same protection)
        // 3. Raw predictions (user explicitly selected this decoder output)
        // 4. Manual selections (user explicitly tapped a swipe prediction - issue #63 fix)
        if (isKnownContraction || isContractionKey || isRawPrediction || isManualSelection || preserveExactCase) {
            if (isKnownContraction) {
                vlog { "KNOWN CONTRACTION: \"$processedWord\" - skipping autocorrect" }
            }
            if (isContractionKey) {
                vlog { "CONTRACTION KEY: \"$processedWord\" - skipping autocorrect" }
            }
            if (isRawPrediction) {
                vlog { "RAW PREDICTION: \"$processedWord\" - skipping autocorrect" }
            }
            if (isManualSelection) {
                vlog { "MANUAL SELECTION: \"$processedWord\" - skipping autocorrect (user chose this word)" }
            }
        } else {
            // v1.33.7: Final autocorrect - second chance autocorrect after beam search
            // Applies when auto-inserting a prediction (even if beam autocorrect was OFF)
            // Useful for correcting vocabulary misses
            // SKIP for known contractions, raw predictions, and manual selections
            if (config.swipe_final_autocorrect_enabled && predictionCoordinator.getWordPredictor() != null) {
                var correctedWord = predictionCoordinator.getWordPredictor()?.autoCorrect(processedWord)

                // If autocorrect found a better match, use it
                if (correctedWord != null && correctedWord != processedWord) {
                    // Preserve capitalization from original prediction
                    correctedWord = preserveCapitalization(processedWord, correctedWord)
                    correctedWord = capitalizeIWord(correctedWord)
                    vlog { "FINAL AUTOCORRECT: \"$processedWord\" → \"$correctedWord\"" }
                    processedWord = correctedWord
                }
            }
        }

        // A spelling correction may have restored a dictionary capital.
        // Keep its spelling but honour the user's explicitly cancelled Shift.
        if (word.firstOrNull()?.isLowerCase() == true && (keyeventhandler.lowerNextWord() ||
                keyeventhandler.lowerTypedWord() && isManualSelection)) {
            processedWord = PolishStripCase.lowerInitial(processedWord)
        }

        // W8 (audit 2026-09-26): with swipe_on_password_fields opted in, swipe commits (and taps
        // on the swipe alternates) reach this method from a password field. The text is still
        // committed — the user asked for that — but NOTHING about it may be learned. Detected
        // from the tracked mode OR the live editor, same rule as the swipe entry's D2 guard.
        val inPasswordField = isPasswordMode || SuggestionBar.isPasswordField(editorInfo)

        // Record user selection for adaptation learning — behind the MASTER
        // on-device-learning gate (Task A): UserAdaptationManager persists
        // selection counts to prefs and previously had NO preference gate.
        // M5: an incognito field (IME_FLAG_NO_PERSONALIZED_LEARNING) suppresses
        // this learning path too.
        // W1 (audit 2026-09-26): only a MANUAL selection (a bar tap) is a selection. The swipe
        // auto-insert also routes through here (isManualSelection=false); recording it taught
        // every mis-swipe as if the user had chosen it, and a corrective tap then only tied
        // the score. The auto-inserted word's other learning (context LM + vocabulary via
        // updateContext below) is kept, and rolled back if the user replaces or undoes it.
        if (isManualSelection && !inPasswordField &&
            LearningGate.canLearnAdaptation(config.on_device_learning_enabled) &&
            fieldAllowsPersonalizedLearning
        ) {
            predictionCoordinator.getAdaptationManager()?.recordSelection(processedWord.trim())
        }

        // CRITICAL: Save swipe flag before resetting for use in spacing logic below
        val isSwipeAutoInsert = contextTracker.wasLastInputSwipe()

        // Store ML data if this was a swipe prediction selection
        // Note: ML data collection is handled by InputCoordinator, not here
        // This handler only deals with suggestion selection logic

        // Reset swipe tracking
        contextTracker.setWasLastInputSwipe(false)

        // Swipe-correction tracking: the auto-inserted swipe word this tap REPLACED, if any.
        var replacedSwipeWord: String? = null
        var keepAlternatives = false

        ic?.let { inputConnection ->
            try {
                // Detect if we're in Termux for special handling
                val inTermuxApp = isTermuxEditor(editorInfo)

                // #151: URI/email/password/number fields never get cursor-sync
                // (shouldSyncForInputType skips them), so deletion counts from the
                // tracker are always (0,0) there. Tapping a suggestion in a browser
                // URL bar must still replace the typed partial token — we detect
                // these fields up front and force the editor-scan fallback.
                val syncSuppressedField = !contextTracker.shouldSyncForInputType(editorInfo)
                val hasEditor = editorInfo != null

                // Next-word call-site 3 (audit §4.4): a NEXT_WORD candidate that
                // was APPENDED after swipe alternates must append after the
                // auto-inserted word — clearing the tracking here prevents the
                // REPLACE branch below from deleting the swiped word.
                if (wasNextWordSelection &&
                    contextTracker.getLastCommitSource() == PredictionSource.SWIPE
                ) {
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                }

                // IMPORTANT: _currentWord tracks typed characters, but they're already committed to input!
                // When typing normally (not swipe), each character is committed immediately via KeyEventHandler
                // So _currentWord is just for tracking - the text is already in the editor
                // We should NOT delete _currentWord characters here because:
                // 1. They're already committed and visible
                // 2. Swipe gesture detection happens AFTER typing completes
                // 3. User expects swipe to ADD a word, not delete what they typed
                //
                // Example bug scenario:
                // - User types "i" (committed to editor, _currentWord="i")
                // - User swipes "think" (without space after "i")
                // - Old code: deletes "i", adds " think " → result: " think " (lost the "i"!)
                // - New code: keeps "i", adds " think " → result: "i think " (correct!)
                //
                // The ONLY time we should delete is when replacing an auto-inserted prediction
                // (handled below via _lastAutoInsertedWord tracking)

                // CRITICAL: If we just auto-inserted a word from a swipe, delete it for replacement
                // This allows user to tap a different prediction instead of appending
                // Only delete if the last commit was from a swipe (not from other sources)
                if (repeatChoice != null || (!contextTracker.getLastAutoInsertedWord().isNullOrEmpty() &&
                    contextTracker.getLastCommitSource() == PredictionSource.SWIPE)
                ) {
                    vlog { "REPLACE: Deleting auto-inserted word: '${contextTracker.getLastAutoInsertedWord()}'" }
                    val rejectedWord = repeatChoice?.word ?: contextTracker.getLastAutoInsertedWord().orEmpty()

                    val before = inputConnection.getTextBeforeCursor(rejectedWord.length + 2, 0)?.toString()
                    val deleteCount = SmartAutoSpace.committedWordDeleteCount(before, rejectedWord)
                        ?: verifiedSwipeDotLength(inputConnection, rejectedWord, before)
                        ?: if (inTermuxApp && before == null) {
                            rejectedWord.length + if (hasEditor && config.auto_space_after_suggestion) 1 else 0
                        } else {
                            // Stale alternate: never erase unrelated text at a moved caret.
                            contextTracker.clearLastAutoInsertedWord()
                            contextTracker.invalidateAutoSpacePending()
                            contextTracker.clearTrailingSpaceWatch()
                            return null
                        }
                    if (inTermuxApp) {
                        repeat(deleteCount) {
                            keyeventhandler.send_key_down_up(KeyEvent.KEYCODE_DEL, 0)
                        }
                    } else {
                        if (!inputConnection.deleteSurroundingText(deleteCount, 0) && repeatChoice != null) {
                            suggestionBar?.clearSuggestions()
                            return null
                        }
                    }
                    // Preserve any existing separator BEFORE the word; the leading-space
                    // decision below adds one only when genuinely needed.

                    // W2 (audit 2026-09-26): the replaced swipe word was REJECTED. Its commit
                    // already ran the learn funnel (prev→rejected, window += rejected); roll that
                    // back before updateContext() below learns the replacement, so the context LM
                    // ends with prev→chosen and never rejected→chosen. Same API and gate contract
                    // as the bar-tap autocorrect undo ([handleAutocorrectUndo]).
                    rollbackRejectedWord(rejectedWord)
                    if (repeatChoice == null) replacedSwipeWord = rejectedWord

                    // Clear the tracking variables
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                }
                // ALSO: If user is selecting a prediction during regular typing, delete the partial word
                // This handles typing "hel" then selecting "hello" - we need to delete "hel" first
                // v1.2.6: Also handles cursor mid-word - need to delete BOTH prefix AND suffix
                // #78: Fall back to scanning the editor when ContextTracker has no composing-region
                // info (Termux/Fennec address bar/Google Keep commit chars without composing-text).
                else if (!isSwipeAutoInsert) {
                    // v1.2.6 FIX: Do immediate cursor sync to get accurate prefix/suffix
                    // The debounced sync may not have completed yet
                    // v1.2.7: CRITICAL - Clear expectingSelectionUpdate flag first!
                    // If a previous deletion set this flag and onUpdateSelection hasn't fired yet,
                    // the sync would be skipped, causing suffix deletion to fail (e.g., "ca|n't" → "canteen n't")
                    contextTracker.expectingSelectionUpdate = false
                    contextTracker.synchronizeWithCursor(
                        inputConnection,
                        config.primary_language,
                        editorInfo
                    )

                    var (prefixDelete, suffixDelete) = contextTracker.getCharsToDeleteForPrediction()

                    // #78 fallback: when ContextTracker reports 0 length, scan the editor
                    // for a partial word ending immediately before the cursor. Treats
                    // letters, digits, apostrophes, and hyphens as word characters so
                    // hyphenated typing ("co-o" → "co-op") works correctly.
                    // #151: also fall back when cursor-sync is suppressed for this input
                    // type (URL bars, email fields) — there currentWord IS tracked from
                    // typing (non-zero), but sync never populated the deletion counts,
                    // so without the scan the typed partial ("exa") was left behind and
                    // the tap produced "exa example ".
                    if (prefixDelete == 0 && suffixDelete == 0 &&
                        (contextTracker.getCurrentWordLength() == 0 || syncSuppressedField)) {
                        try {
                            val before = inputConnection.getTextBeforeCursor(64, 0)?.toString() ?: ""
                            if (before.isNotEmpty()) {
                                val wordStart = before.indexOfLast {
                                    !it.isLetterOrDigit() && it != '\'' && it != '-'
                                } + 1
                                val partialLen = before.length - wordStart
                                if (partialLen in 1..64) {
                                    prefixDelete = partialLen
                                    vlog { "TYPING PREDICTION (#78 fallback): scanned editor, prefixDelete=$partialLen" }
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "TYPING PREDICTION: editor-scan fallback failed", e)
                        }
                    }

                    if (prefixDelete == 0 && suffixDelete == 0) {
                        // Nothing to delete — neither composing-text nor a partial word at cursor.
                    } else {
                        vlog { "TYPING PREDICTION: Deleting partial word - prefix=$prefixDelete, suffix=$suffixDelete" }
                        if (inTermuxApp) {
                            // TERMUX: Use backspace key events
                            // First delete suffix (move right then backspace), then delete prefix
                            if (suffixDelete > 0) {
                                // Move cursor to end of word
                                repeat(suffixDelete) {
                                    keyeventhandler.send_key_down_up(KeyEvent.KEYCODE_DPAD_RIGHT, 0)
                                }
                            }
                            // Delete entire word (prefix + suffix)
                            repeat(prefixDelete + suffixDelete) {
                                keyeventhandler.send_key_down_up(KeyEvent.KEYCODE_DEL, 0)
                            }
                        } else {
                            // NORMAL APPS: Use InputConnection with both prefix AND suffix deletion
                            inputConnection.deleteSurroundingText(prefixDelete, suffixDelete)

                            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                                val debugAfter = inputConnection.getTextBeforeCursor(50, 0)
                                Log.d(TAG, "TYPING PREDICTION: After deleting partial, text before cursor: '$debugAfter'")
                            }
                        }
                    }
                }

                // Add space before word if previous character isn't whitespace.
                // Swipe and tap share both the preference and live-field formatting policy.
                val automaticSpacing = hasEditor && !SmartAutoSpace.continuesUrl(
                    try { inputConnection.getTextBeforeCursor(256, 0) } catch (_: Exception) { null }
                )
                val needsSpaceBefore = if (!automaticSpacing || !config.auto_space_before_suggestion) {
                    false  // User disabled leading space, or the field requires literal spacing
                } else {
                    try {
                        // SAS-1: read TWO chars — straight quotes " and ' are opener vs
                        // possessive/closing depending on the char before them
                        val textBefore = inputConnection.getTextBeforeCursor(2, 0)
                        if (textBefore != null && textBefore.isNotEmpty()) {
                            val prevChar = textBefore.last()
                            val charBeforePrev =
                                if (textBefore.length >= 2) textBefore[textBefore.length - 2] else null
                            // SAS-1: no leading auto-space after opening punctuation
                            // ( [ { " ' “ ‘ ¿ ¡ — `("` + swipe "word" → `(word`, not `( word`
                            !(prevChar == '.' && EditorSpacingPolicy.keepPeriodAttached(editorInfo)) &&
                                SmartAutoSpace.needsLeadingSpace(prevChar, charBeforePrev)
                        } else {
                            false
                        }
                    } catch (e: Exception) {
                        // If getTextBeforeCursor fails, assume we don't need space before
                        false
                    }
                }

                // Existing whitespace/closing punctuation after a replacement stays attached.
                val hasSpaceAfter = try {
                    val textAfter = inputConnection.getTextAfterCursor(1, 0)
                    SmartAutoSpace.hasSeparatorAfter(textAfter?.firstOrNull())
                } catch (e: Exception) {
                    false
                }

                // Apply capitalization if user was typing with shift (first letter uppercase)
                val currentWord = contextTracker.getCurrentWord()
                // Swipe casing already accounts for explicit Shift and the live sentence boundary.
                // A tracked partial belongs to the preceding word on this path.
                val shouldCapitalize = !isSwipeAutoInsert && !wasNextWordSelection &&
                    currentWord.firstOrNull()?.isUpperCase() == true
                val capitalizedWord = if (!preserveExactCase && shouldCapitalize && processedWord.isNotEmpty()) {
                    processedWord.replaceFirstChar {
                        if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                    }
                } else {
                    processedWord
                }

                // Commit the selected word
                // #78: Only skip trailing space when:
                // 1. auto_space_after_suggestion is disabled (user preference #82)
                // 2. OR there's already a space after cursor (mid-sentence replacement)
                // The previous Termux-app override has been removed — Termux users who want
                // no trailing space should disable auto_space_after_suggestion.
                // The decision itself lives in SmartAutoSpace (pure, unit-tested) so it
                // can't drift from AutoSpaceLogicTest.
                val trailingSpaceMode = SmartAutoSpace.decideTrailingSpace(
                    autoSpaceAfterEnabled = automaticSpacing && config.auto_space_after_suggestion,
                    isSwipeAutoInsert = isSwipeAutoInsert,
                    hasSpaceAfter = hasSpaceAfter
                )
                val insertMode: String
                val addDot = trailingSpaceMode == SmartAutoSpace.TrailingSpaceMode.TRAILING_SPACE &&
                    !isRawPrediction && config.smart_punctuation && PolishAbbreviation.eligible(capitalizedWord) &&
                    !(isManualSelection && PolishAbbreviation.streetCandidate(capitalizedWord) &&
                        (replacedSwipeWord == capitalizedWord || currentWord == capitalizedWord)) &&
                    polishProse(editorInfo) && runCatching {
                        val left = inputConnection.getTextBeforeCursor(64,0)?.toString() ?: return@runCatching false
                        (left.isEmpty() || left.last().isWhitespace() || needsSpaceBefore) &&
                            PolishAbbreviation.addPeriod(capitalizedWord,left) &&
                            !SmartAutoSpace.continuesUrl(left) && inputConnection.getSelectedText(0).isNullOrEmpty() &&
                            inputConnection.getTextAfterCursor(1,0)?.isEmpty() == true
                    }.getOrDefault(false)
                val writtenWord = if (addDot) "$capitalizedWord." else capitalizedWord
                val textToInsert = when (trailingSpaceMode) {
                    SmartAutoSpace.TrailingSpaceMode.NO_SPACE_USER_DISABLED -> {
                        // Preference or field policy disables trailing space for both swipe and tap
                        insertMode = "AUTO-SPACE DISABLED"
                        if (needsSpaceBefore) " $capitalizedWord" else capitalizedWord
                    }
                    SmartAutoSpace.TrailingSpaceMode.NO_SPACE_MID_SENTENCE -> {
                        // v1.2.6: Mid-sentence replacement - don't add trailing space (already exists)
                        insertMode = "MID-SENTENCE (hasSpaceAfter=true)"
                        if (needsSpaceBefore) " $capitalizedWord" else capitalizedWord
                    }
                    SmartAutoSpace.TrailingSpaceMode.TRAILING_SPACE -> {
                        // Normal apps (incl. Termux when user opts in) or swipe: Insert word with trailing space
                        insertMode = "NORMAL/SWIPE MODE (needsSpaceBefore=$needsSpaceBefore, isSwipe=$isSwipeAutoInsert, capitalize=$shouldCapitalize)"
                        if (needsSpaceBefore) " $writtenWord " else "$writtenWord "
                    }
                }
                vlog { "$insertMode: textToInsert len=${textToInsert.length}" }

                // v1.2.7: Mark space as auto-inserted for smart punctuation
                // #78: Trailing space is added when neither user-disabled nor mid-sentence applies
                val addedTrailingSpace =
                    trailingSpaceMode == SmartAutoSpace.TrailingSpaceMode.TRAILING_SPACE

                // SAS-1: capture the pre-commit cursor position so the pending
                // auto-space carries a position stamp (validated at punctuation time;
                // -1 when the editor doesn't support ExtractedText → legacy check)
                val preCommitCursorPos = if (addedTrailingSpace) {
                    PredictionContextTracker.currentCursorPosition(inputConnection)
                } else {
                    -1
                }

                vlog { "Committing text: len=${textToInsert.length}" }
                val manualModel = if (isManualSelection && config.polish_auto_comma &&
                    !inPasswordField && !inTermuxApp && !isRawPrediction && automaticSpacing &&
                    !hasSpaceAfter && capitalizedWord == word) tinyFor(editorInfo) else null
                val comma = when {
                    addDot -> null
                    manualModel != null -> PolishComma.insert(inputConnection, capitalizedWord,
                        textToInsert, config.polish_context_level, preCommitCursorPos, manualModel)
                    allowPolishComma && !isManualSelection && automaticSpacing &&
                        !hasSpaceAfter && PolishContextEngine.canPunctuate(capitalizedWord) ->
                        PolishComma.insert(inputConnection, capitalizedWord, textToInsert,
                            config.polish_context_level, preCommitCursorPos)
                    else -> null
                }
                val accepted = comma?.accepted ?: inputConnection.commitText(textToInsert, 1)
                if (!accepted && (comma != null || repeatChoice != null)) return null
                keepAlternatives = accepted && isManualSelection && !wasNextWordSelection && !addDot &&
                    !inPasswordField && !inTermuxApp && !hasSpaceAfter &&
                    (repeatChoice != null || replacedSwipeWord != null || currentWord.isNotEmpty())
                if (accepted && isManualSelection && (replacedSwipeWord != null || repeatChoice != null) &&
                    preCommitCursorPos >= 0 && addedTrailingSpace && !inPasswordField && hasReviewLine?.invoke() == true) {
                    val at = preCommitCursorPos + textToInsert.length + (comma?.delta ?: 0) - 1 - writtenWord.length
                    reviewSlate?.invoke(at,emptyList())
                }
                if (isManualSelection) observing?.let { o ->
                    val old = replacedSwipeWord ?: repeatChoice?.word
                    if (accepted && observationValid(o,inputConnection,editorInfo) &&
                        old?.equals(o.trial.words[o.trial.selected],true) == true && o.trial.choose(capitalizedWord)) {
                        o.tapped = true
                    } else observing = null
                }
                if (accepted && isSwipeAutoInsert) {
                    swipeAccepted = true
                    if (preCommitCursorPos >= 0 && writtenWord == capitalizedWord && addedTrailingSpace)
                        swipeReviewAt = preCommitCursorPos + textToInsert.length + (comma?.delta ?: 0) - 1 - writtenWord.length
                    processedWord = capitalizedWord
                }
                keyeventhandler.noteEditorTextMutation(inputConnection)
                if (accepted) keyeventhandler.suggestionCommitted(textToInsert)
                if (accepted && addDot) keyeventhandler.rememberDot(inputConnection,capitalizedWord,
                    if (preCommitCursorPos < 0) -1 else preCommitCursorPos + textToInsert.length)
                comma?.undo?.let { keyeventhandler.rememberPolishComma(it) }

                if (isSwipeAutoInsert && accepted && automaticSpacing && config.auto_space_after_suggestion) {
                    keyeventhandler.expectNextWordBoundary(inputConnection, writtenWord)
                }
                if (addedTrailingSpace) {
                    contextTracker.markAutoSpacePending(
                        if (preCommitCursorPos >= 0) preCommitCursorPos + textToInsert.length + (comma?.delta ?: 0) else -1
                    )
                    // #151 TSR: some composing-less editors (URL bars, GPTAssist-class
                    // fields) drop the trailing space of this commit app-side. Arm the
                    // trailing-space watch: the next cursor callback landing at stamp−1
                    // is the dropped-space signature, and the next alphanumeric
                    // keystroke then owes a leading space (KeyEventHandler.sendText).
                    contextTracker.markTrailingSpaceWatch(
                        if (preCommitCursorPos >= 0) preCommitCursorPos + textToInsert.length + (comma?.delta ?: 0) else -1,
                        textToInsert.dropLast(1)
                    )
                } else {
                    // SAS-1: a re-commit without a fresh trailing space makes any
                    // previously pending auto-space stale — invalidate it
                    contextTracker.invalidateAutoSpacePending()
                    // #151 TSR: same staleness rule for the trailing-space watch
                    contextTracker.clearTrailingSpaceWatch()
                }

                // Track that this commit was from candidate selection (manual tap)
                // Note: Auto-insertions set this separately to SWIPE
                if (contextTracker.getLastCommitSource() != PredictionSource.SWIPE) {
                    contextTracker.setLastCommitSource(
                        if (wasNextWordSelection) PredictionSource.NEXT_WORD
                        else PredictionSource.CANDIDATE_SELECTION
                    )
                }
            } catch (e: Exception) {
                // Log the failure (type/message only, never committed text) and reset the
                // selection-tracking state so a botched commit can't leave stale context
                // (hardening ported from the deleted InputCoordinator engine, step 6).
                Log.e(TAG, "Error in onSuggestionSelected", e)
                contextTracker.clearLastAutoInsertedWord()
                contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                contextTracker.expectingSelectionUpdate = false
                contextTracker.clearCurrentWordSuffix()
            }

            // The selection REPLACES any typed partial / joiner stem (W5/W7): the selected word
            // is what gets learned, so neither may be flushed later.
            pendingTypedWord = null
            pendingJoinerStem = null

            // Update context with the selected word — never from a password field (W8).
            if (!inPasswordField) updateContext(processedWord)

            // Clear current word
            // NOTE: Don't clear suggestions here - they're re-displayed after auto-insertion
            contextTracker.clearCurrentWord()

            // Swipe corrections: a bar tap over the auto-inserted swipe word IS a correction; any
            // other manual selection is the next committed word (it may resolve a backspace undo).
            // The swipe auto-insert itself (isManualSelection=false) is noted by the caller.
            // When this records the offer-triggering correction, the offer claims the bar and
            // the next-word call below stands down (it honours specialPromptActive).
            if (isManualSelection) {
                val replaced = replacedSwipeWord
                val correction = if (replaced != null) {
                    swipeCorrectionsOrClear(editorInfo)?.onSwipeReplacedFromBar(replaced, processedWord)
                } else {
                    swipeCorrectionsOrClear(editorInfo)?.onWordCommitted(
                        processedWord, editorBeforeCursorFor(inputConnection, processedWord)
                    )
                }
                val offer = recordSwipeCorrection(correction, editorInfo)
                if (keepAlternatives && showWordChoices(inputConnection,editorInfo,processedWord)) {
                    offer?.let { deferSwipeOffer(it) }
                    return processedWord
                }
                (offer ?: takeDeferredSwipeOffer(editorInfo))?.let { showSwipePreferenceOffer(it) }
            }

            // Next-word prediction call-site 2 (audit §4.4): after a MANUAL tap
            // commit the context just grew — chain another round of context-only
            // candidates (this is what makes "want" → tap "to" → suggest
            // "go/see/be" flow). H2 (review 2026-08-06): gated on
            // isManualSelection — the swipe AUTO-INSERT also routes through this
            // method, and an ungated call here replaced the swipe-alternates bar
            // (breaking swipe correction); the auto-insert path composes
            // next-word candidates via call-site 3 (appendNextWordToSwipeAlternates)
            // instead, which APPENDS after the alternates.
            if (isManualSelection) {
                maybeShowNextWordPredictions(editorInfo)
            }
        }

        return if (ic != null) processedWord else null
    }

    /**
     * Next-word prediction (audit 2026-08-06 §4; `next_word_prediction_enabled`, default ON
     * since 2026-09-26): generate context-only candidates — the learned n-gram LM when the
     * learned tier is open, the shipped static LM always — and show them in the (otherwise
     * empty) suggestion bar.
     *
     * Pure gating + generation live in [NextWordPredictor] (unit-tested); this method
     * owns only the impure wiring — config/tracker reads, the shared
     * [predictionTasks] executor (same cancellation semantics as
     * [updatePredictionsForCurrentWord]), and the main-thread bar post. Runs the
     * store lookups off the UI thread.
     *
     * An empty candidate set leaves the bar untouched (empty) — showing nothing
     * is the designed common case (§4.2 confidence floor).
     *
     * @param contextOverride when non-null, use THESE words as the prediction
     *   context instead of the session's committed-word history — the
     *   cursor-park path (L5) supplies the words read from the editor text
     *   before the parked cursor. An EMPTY override means "parked at a
     *   sentence start / empty field": no candidates are generated (the
     *   session context must NOT be used as a fallback there, or parking in
     *   unrelated text would predict from stale session words).
     */
    private fun maybeShowNextWordPredictions(
        editorInfo: EditorInfo?,
        contextOverride: List<String>? = null
    ) {
        if (hasReviewLine?.invoke() == true) return
        val contextWords = contextOverride ?: contextTracker.getContextWords().toList()
        val tiers = nextWordTiers(editorInfo, hasContext = contextWords.isNotEmpty())
        if (!tiers.showStatic) return
        val predictor = predictionCoordinator.getWordPredictor() ?: return

        // M6 (review 2026-08-06): snapshot the bar generation at submit time —
        // any bar-content change between now and the queued post (swipe results,
        // autocorrect prompt, another prediction pass) bumps it, and the post
        // aborts instead of overwriting the newer state.
        val generationAtSubmit = suggestionBar?.contentGeneration() ?: return
        val revisionAtSubmit = editorPredictionRevision

        predictionTasks.cancelAndSubmit {
            if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

            // Learned tier only when `tiers.useLearned`; the shipped tier always (2026-09-26).
            val candidates = NextWordPredictor.candidatesFor(tiers, contextWords, predictor)
            if (candidates.isEmpty()) return@cancelAndSubmit

            // Presentation (§4.4): stored lowercase → restore "I" forms and
            // user-dictionary proper-noun case for display.
            val displayWords = predictor.applyUserWordCaseToList(
                candidates.map { capitalizeIWord(it.word) }
            )
            val scores = candidates.map { it.score }
            // Task B: NEXT_WORD metas with the learned statistics behind each
            // candidate (frequency + conditional probability) as the sheet note.
            val metas = candidates.map { candidate ->
                SuggestionMeta(
                    SuggestionOrigin.NEXT_WORD,
                    note = NextWordPredictor.provenanceNote(candidate, contextWords)
                )
            }

            if (Thread.currentThread().isInterrupted || specialPromptActive) return@cancelAndSubmit
            mainHandler.post {
                // Skip if state moved on while queued: special prompt appeared or the
                // user already started typing the next word.
                if (specialPromptActive || isPasswordMode ||
                    editorPredictionRevision != revisionAtSubmit) return@post
                if (contextTracker.getCurrentWordLength() > 0) return@post
                suggestionBar?.let { bar ->
                    // M6: abort when the bar changed since submit — this post is stale.
                    if (bar.contentGeneration() != generationAtSubmit) return@post
                    nextWordSuggestionsActive = true
                    bar.setShowDebugScores(config.swipe_show_debug_scores)
                    bar.setShowOriginMarkers(config.suggestion_provenance_markers)
                    val visible = displayWords.toMutableList()
                    finishNextWords(visible, contextWords, editorInfo, appended = false)
                    bar.setSuggestionsWithScores(visible, scores, metas)
                }
            }
        }
    }

    /**
     * Next-word call-site 4 (audit §4.4): the cursor parked after existing text
     * with NO partial word under it — e.g. tapping at the end of a sentence.
     * InputCoordinator's empty-prefix cursor-sync branch routes here instead of
     * clearing the bar directly, so context-only candidates can surface exactly
     * like Gboard's tap-into-text behavior. Every next-word guard applies; when
     * the feature is off this degrades to the original clear.
     *
     * L5 (review 2026-08-06 — RESOLVED): candidates derive from the text
     * actually before the parked cursor. [readEditorParkContext] performs a
     * guarded, gate-checked `getTextBeforeCursor` read and tokenizes it via
     * the pure [NextWordPredictor.contextFromEditorText] (sentence-boundary
     * aware), so parking in an unrelated paragraph predicts from THAT
     * paragraph. When the editor cannot be read (no InputConnection, provider
     * failure) the session context is the fallback — the pre-fix behavior.
     */
    fun handleCursorParkPrediction(editorInfo: EditorInfo?, ic: InputConnection? = null) {
        onEditorCursorChanged()
        if (keepWordChoices(ic,editorInfo)) return
        if (preserveAutocorrectPrompt(ic, editorInfo)) return
        if (maybeShowStructuredCompletions(ic, editorInfo)) return
        if (maybeShowStructuredEntryAdd(ic, editorInfo)) return
        if (startupSession != null) { refreshStartupWords(); return }
        // W5: no word before the cursor — nothing typed is pending any more. (A joiner stem
        // survives: right after typing "don'" the sync parks here too; completion re-checks the
        // stem against the editor before learning it.)
        pendingTypedWord = null
        if (isPasswordMode) return
        // The cursor callback that follows the commit which raised a swipe-correction offer lands
        // here (no word at the cursor) — the offer must survive it, as the add-to-dictionary
        // prompt survives via InputCoordinator's preserve branch.
        if (swipePreferenceOffer != null && specialPromptActive) return
        specialPromptActive = false
        suggestionBar?.clearSuggestions()
        // The bar is idle with nothing at the cursor — the moment for an offer deferred from
        // Enter / a field exit / a settled re-swipe (it replaces the next-word candidates).
        takeDeferredSwipeOffer(editorInfo)?.let {
            showSwipePreferenceOffer(it)
            return
        }
        maybeShowNextWordPredictions(editorInfo, readEditorParkContext(ic, editorInfo))
    }

    /**
     * L5: read + tokenize the words before the parked cursor.
     *
     * Guarded on the CHEAP static-tier prerequisites (feature pref, word prediction,
     * password / special prompt / Termux) so a field that can never surface a next-word
     * candidate is never read. Returns null on any read failure so the caller falls back to
     * session context; an empty list is a REAL result ("parked at a sentence start — show
     * nothing").
     *
     * 2026-09-26: the learning gates (master, context-aware, incognito flag) no longer guard
     * this read. The static tier needs the previous word with learning off, and reading the
     * words before the cursor is what every ordinary prediction does in any field, incognito
     * included. The words are used for this one lookup and never recorded: nothing here
     * reaches the learn funnel, and the learned stores are consulted only when
     * [NextWordPredictor.TierGate.useLearned] is true.
     */
    private fun readEditorParkContext(ic: InputConnection?, editorInfo: EditorInfo?): List<String>? {
        if (ic == null) return null
        if (!nextWordTiers(editorInfo, hasContext = true).showStatic) return null
        return try {
            ic.getTextBeforeCursor(EDITOR_PARK_CONTEXT_CHARS, 0)
                ?.let { NextWordPredictor.contextFromEditorText(it) }
        } catch (e: Exception) {
            Log.w(TAG, "Cursor-park editor read failed; falling back to session context", e)
            null
        }
    }

    /**
     * Handle "Add to dictionary?" tap: add the word to user dictionary.
     * Does not modify the input text since the word is already committed.
     *
     * @param wordToAdd The word to add to dictionary
     */
    private fun handleAddToDictionary(wordToAdd: String, ic: InputConnection?) {
        if (wordToAdd.isEmpty()) {
            Log.w(TAG, "ADD TO DICTIONARY: Empty word, ignoring")
            return
        }

        vlog { "ADD TO DICTIONARY: Adding '$wordToAdd'" }

        // Add to user dictionary
        val inserted = predictionCoordinator.getDictionaryManager()?.addUserWord(wordToAdd) ?: false

        // Refresh dictionary so word appears in predictions immediately
        predictionCoordinator.refreshCustomWords()

        // Clear tracking
        contextTracker.clearAutocorrectTracking()
        // v1.2.6: Clear special prompt flag
        specialPromptActive = false

        // Tappable confirmation (bar clears after it instead of restoring the prompt)
        if (inserted) keyeventhandler.expectNextWordAfterAdd(ic, wordToAdd)
        confirmDictionaryAdd(wordToAdd, inserted, R.string.suggestion_added_to_dictionary)
    }

    /**
     * The "Added “[word]” to dictionary" confirmation every IME add path shows (2026-09-26, user
     * request). When the add actually INSERTED ([DictionaryManager.addUserWord] = true) it is
     * the undoable bar message ([SuggestionBar.showUndoableMessage]): first tap arms "Tap again
     * to undo", second tap runs [undoDictionaryAdd]. A no-op add (the word was already stored)
     * gets the plain message — an undo there would delete a word the user already had.
     *
     * Not a Toast: Toasts render beneath the IME window (`ime-visual-feedback` skill) and cannot
     * be tapped; the bar is the one feedback surface the user can act on.
     *
     * @param messageRes the confirmation text, one `%1$s` for [word]
     */
    private fun confirmDictionaryAdd(
        word: String,
        inserted: Boolean,
        messageRes: Int,
    ) {
        val message = context.getString(messageRes, word)
        if (!inserted) {
            suggestionBar?.showTemporaryMessage(message, UndoableBarMessage.MESSAGE_DURATION_MS, clearAfter = true)
            return
        }
        val language = activeLanguageCode()
        suggestionBar?.showUndoableMessage(message, context.getString(R.string.suggestion_tap_again_to_undo)) {
            undoDictionaryAdd(word, language)
        }
    }

    /**
     * Second tap on an undoable "Added …" confirmation: take [word] back out of the personal
     * dictionary for [language] and refresh the predictors, which is everything the add changed
     * there — the tap predictor reloads its custom words, and the swipe engines key their
     * lexicon memo on the `custom_words_<lang>` content ([tribixbite.cleverkeys.swipe.LexiconContentVersion]),
     * so the next swipe no longer carries the user frequency. No text is touched: a word the
     * add path committed ("+word", autocorrect undo) stays in the field.
     *
     * Skipped when the active dictionary language changed since the add: the store is per
     * language, and removing [word] from another language's list could delete the user's own
     * entry there.
     */
    private fun undoDictionaryAdd(word: String, language: String) {
        val dictionary = predictionCoordinator.getDictionaryManager() ?: return
        if (activeLanguageCode() != language) {
            Log.w(TAG, "Dictionary-add undo skipped: language changed since the add")
            return
        }
        vlog { "DICTIONARY UNDO: removing the word just added" }
        dictionary.removeUserWord(word)
        predictionCoordinator.refreshCustomWords()
        suggestionBar?.showTemporaryMessage(
            context.getString(R.string.suggestion_removed_from_dictionary, word), 1500L, clearAfter = true
        )
    }

    // ---------------------------------------------------------- swipe corrections (audit 2026-09-26)

    /**
     * May swipe corrections be observed and recorded right now? The master learning gate
     * ([LearningGate.canLearnSwipeCorrections]), a field that allows personalized learning (M5),
     * and never a password field (tracked mode or the live editor, as W8 does elsewhere).
     */
    private fun swipeCorrectionsAllowed(editorInfo: EditorInfo?): Boolean =
        LearningGate.canLearnSwipeCorrections(config.on_device_learning_enabled) &&
            fieldAllowsPersonalizedLearning &&
            !isPasswordMode &&
            !SuggestionBar.isPasswordField(editorInfo)

    /**
     * The tracker when [swipeCorrectionsAllowed], else null — and the tracker's state is dropped,
     * so nothing observed while a gate was closed can resolve later.
     */
    private fun swipeCorrectionsOrClear(editorInfo: EditorInfo?): SwipeCorrectionTracker? {
        if (swipeCorrectionsAllowed(editorInfo)) return swipeCorrections()
        swipeCorrectionTracker?.clear()
        return null
    }

    /** Text before the cursor, or null when the editor cannot be read. */
    private fun editorTextBeforeCursor(ic: InputConnection?, chars: Int): String? = try {
        ic?.getTextBeforeCursor(chars, 0)?.toString()
    } catch (e: Exception) {
        null
    }

    /** The window [SwipeCorrectionTracker] needs to judge whether [word] sits where an undo left off. */
    private fun editorBeforeCursorFor(ic: InputConnection?, word: String): String? =
        editorTextBeforeCursor(
            ic, SwipeCorrectionTracker.ANCHOR_WINDOW + word.length + SwipeCorrectionTracker.RESOLUTION_SLACK
        )

    /** A swipe auto-inserted [word] (after the commit; the bar shows its alternates). */
    private fun noteSwipeAutoInsert(
        word: String,
        slate: List<String>,
        traceId: String?,
        ic: InputConnection?,
        editorInfo: EditorInfo?
    ) {
        val tracker = swipeCorrectionsOrClear(editorInfo) ?: return
        val settled = tracker.onSwipeAutoInserted(
            SwipeCorrectionTracker.SwipeRecord(word, slate.toList(), traceId),
            editorBeforeCursorFor(ic, word)
        )
        // A re-swipe the user kept is recorded now. Its offer, if due, is NOT shown here: the bar
        // holds this swipe's alternates, which the user may still need to correct it. It is
        // deferred to the bar's next idle moment ([takeDeferredSwipeOffer]).
        recordSwipeCorrection(settled, editorInfo)?.let { deferSwipeOffer(it) }
    }

    /**
     * A swipe auto-insert was removed by backspace (#110 undo) or delete-last-word. [ic] is the
     * editor after the deletion: its text before the cursor is where the replacement must appear.
     */
    private fun noteSwipeUndone(word: String, ic: InputConnection?) {
        observationUndo = observing?.takeIf {
            observationValid(it,ic,it.info) && it.trial.words.first().equals(word,true)
        }
        observing = null
        val tracker = swipeCorrectionsOrClear(null) ?: return
        tracker.onSwipeUndone(word, editorTextBeforeCursor(ic, SwipeCorrectionTracker.ANCHOR_WINDOW))
    }

    /**
     * A TYPED word was committed ([word] as completed; [ic] already shows its separator).
     * @return the offer word when this commit recorded the offer-triggering correction
     */
    private fun noteTypedWordCommitted(word: String, ic: InputConnection?, editorInfo: EditorInfo?): String? {
        val tracker = swipeCorrectionsOrClear(editorInfo) ?: return null
        return recordSwipeCorrection(tracker.onWordCommitted(word, editorBeforeCursorFor(ic, word)), editorInfo)
    }

    /**
     * A sentence boundary, Enter, leaving the field, or a commit that is not what the user typed
     * (autocorrect): an unanswered undo is dropped, a kept re-swipe settles.
     * @return the offer word when the settled re-swipe recorded the offer-triggering correction
     */
    private fun noteSwipeCorrectionBoundary(editorInfo: EditorInfo?): String? {
        val tracker = swipeCorrectionsOrClear(editorInfo) ?: return null
        return recordSwipeCorrection(tracker.settleOrClear(), editorInfo)
    }

    /**
     * Apply [SwipeCorrectionPolicy] to a reported correction and record what survives:
     * c(Y) and c(X → Y) in the per-language store (Feature A) and the relabel of each rejected
     * swipe's ML row (Feature B — only rows that exist, i.e. were stored under the swipe-data
     * consent; the store ignores unknown trace ids).
     *
     * @return the chosen word when [SwipeCorrectionPolicy.shouldOffer] says to offer it now
     */
    private fun recordSwipeCorrection(correction: SwipeCorrectionTracker.Correction?, editorInfo: EditorInfo?): String? {
        if (correction == null || !swipeCorrectionsAllowed(editorInfo)) return null
        val predictor = predictionCoordinator.getWordPredictor() ?: return null
        // A contraction display form (`she'd`) is a real word although every dictionary stores
        // it only apostrophe-free (`shed`) — the joiner case of SwipeCorrectionPolicy rule 3.
        val rejected = SwipeCorrectionPolicy.plausibleRejections(correction) { w ->
            !predictor.isWordDisabled(w) &&
                (predictor.isInDictionary(w) || predictor.isInUserVocabulary(w) ||
                    contractionManager.isKnownContraction(w))
        }
        if (rejected.isEmpty()) {
            vlog { "SWIPE CORRECTION: dropped as implausible (${correction.rejected.size} rejected)" }
            return null
        }
        val chosen = correction.chosen.lowercase(java.util.Locale.ROOT)
        val undo = observationUndo
        observationUndo = null
        if (undo != null && rejected.any { it.word.equals(undo.trial.words.first(),true) }) {
            val live = liveEditorProvider?.invoke()
            if (observationValid(undo,live?.first,live?.second) && undo.trial.choose(chosen)) {
                GestureProfiles.learn(context,undo.trial,GestureLabel.RETYPE)
            }
        }
        val store = correctionStore() ?: return null
        val language = activeLanguageCode()
        val count = try {
            store.recordCorrection(language, chosen, rejected.map { it.word })
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store write failed", e)
            return null
        }
        vlog { "SWIPE CORRECTION: recorded (${rejected.size} rejected → chosen), c=$count" }

        // Feature B: the rows were labelled with the auto-inserted word; the user meant `chosen`.
        predictionCoordinator.getMlDataStore()?.let { mlStore ->
            for (swipe in rejected) swipe.traceId?.let { mlStore.relabelSwipe(it, chosen) }
        }

        val isUserWord = isUserSwipePreference(chosen)
        return chosen.takeIf {
            SwipeCorrectionPolicy.shouldOffer(count, isUserWord, store.isDeclined(language, chosen))
        }
    }

    /**
     * Is there nothing to offer for [word] because the personal dictionary already decides it?
     * True when [word] itself is a user word (any casing), and — for an apostrophe/hyphen word —
     * also when its joiner-free surface is ([SwipeCorrectionPolicy.joinerSurface]): with both
     * readings claimed the swipe display keeps the traced literal, so accepting would change
     * nothing the user could see.
     */
    private fun isUserSwipePreference(word: String): Boolean {
        val dictionary = predictionCoordinator.getDictionaryManager() ?: return false
        if (dictionary.isUserWordIgnoringCase(word)) return true
        val surface = SwipeCorrectionPolicy.joinerSurface(word) ?: return false
        return dictionary.isUserWordIgnoringCase(surface)
    }

    /**
     * Show "Prefer “[word]” when swiping?" + "Don't ask" in the bar — the same prompt surface as
     * the add-to-dictionary prompt, with the same [specialPromptActive] protection so an in-flight
     * prediction or next-word pass cannot overwrite it. It stays until the user taps it, types, or
     * swipes.
     */
    private fun showSwipePreferenceOffer(word: String) {
        predictionTasks.cancelCurrent()
        specialPromptActive = true
        nextWordSuggestionsActive = false
        swipePreferenceOffer = word
        vlog { "SWIPE CORRECTION: offering to prefer the corrected word" }
        suggestionBar?.setSuggestionsWithScores(
            listOf(Suggestion.PreferSwipeWord(word).wire, Suggestion.DeclineSwipePreference(word).wire),
            listOf(0, 0)
        )
    }

    /**
     * Hold [word]'s offer for the bar's next idle moment ([takeDeferredSwipeOffer]) — earned at a
     * point where the bar is gone or busy: a re-swipe settled by the next swipe (the bar holds
     * that swipe's alternates), Enter / the IME action, leaving the field, an autocorrected
     * commit. Scoped to the active language; the newest earned offer wins.
     */
    private fun deferSwipeOffer(word: String) {
        deferredSwipeOffer = DeferredSwipeOffer(word, activeLanguageCode())
        vlog { "SWIPE CORRECTION: offer deferred to the next idle bar" }
    }

    /**
     * The deferred offer, if one is waiting and still due — consumed. Shown where offers already
     * appear (a typed word completed by space / sentence end, a bar tap) and at the cursor park
     * (the idle bar after Enter or in a newly focused field), in any field and session of the
     * SAME language while the learning gates pass.
     *
     * Re-validated against the store at show time, because much can happen in between: the word
     * may have been added to the dictionary or declined, "forget learned data" may have erased
     * the counts (count below the threshold ⇒ dropped). Kept, not consumed, while the language
     * differs or a gate is closed (an incognito/password field is not the user saying no).
     */
    private fun takeDeferredSwipeOffer(editorInfo: EditorInfo?): String? {
        val pending = deferredSwipeOffer ?: return null
        // A bar message (e.g. "Added … to dictionary") swallows bar writes; the offer would be
        // consumed without being seen. Wait for the next idle moment instead.
        if (suggestionBar?.isShowingMessage() == true) return null
        if (!swipeCorrectionsAllowed(editorInfo)) return null
        if (pending.language != activeLanguageCode()) return null
        deferredSwipeOffer = null
        val store = correctionStore() ?: return null
        val isUserWord = isUserSwipePreference(pending.word)
        val due = try {
            SwipeCorrectionPolicy.shouldOffer(
                store.correctionCount(pending.language, pending.word),
                isUserWord,
                store.isDeclined(pending.language, pending.word)
            )
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store read failed", e)
            false
        }
        return pending.word.takeIf { due }
    }

    /** An offer waiting for the bar ([deferredSwipeOffer]): the word and the language it was earned in. */
    private data class DeferredSwipeOffer(val word: String, val language: String)

    /**
     * The user accepted "Prefer “[word]” when swiping?": add [word] to the personal dictionary
     * through the same API the add-to-dictionary prompt and the Dictionary Manager use. A new
     * entry gets [UserWordFrequency.DEFAULT] (255); the CTC lexicon memo keys on the
     * `custom_words_<lang>` content ([tribixbite.cleverkeys.swipe.LexiconContentVersion]), so
     * the next swipe decodes against a lexicon where the word carries the calibrated user
     * frequency (the scale ceiling — ahead of `got`/`for` for the reported `git`), and
     * [SwipeRewarmScheduler] rebuilds it in the background first. The word's correction counts
     * are then dropped: the dictionary entry is the durable record.
     *
     * Accepting is an explicit act on a prompt that only appears while the learning gates pass,
     * so it is not re-gated here (same as the add-to-dictionary prompt).
     */
    private fun handlePreferSwipeWord(word: String) {
        swipePreferenceOffer = null
        specialPromptActive = false
        if (word.isBlank()) return
        vlog { "SWIPE PREFER: adding '$word' to the personal dictionary" }
        val inserted = predictionCoordinator.getDictionaryManager()?.addUserWord(word) ?: false
        predictionCoordinator.refreshCustomWords()
        try {
            correctionStore()?.forgetWord(activeLanguageCode(), word)
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store update failed", e)
        }
        // Undo = the add never happened: the word leaves the dictionary, and its correction state
        // stays as accept left it — counts at 0 (forgotten above) and NOT declined. So it can be
        // offered again, but only after a fresh [SwipeCorrectionPolicy.OFFER_MIN_CORRECTIONS]
        // corrections: an undo says "not now", and re-offering on the very next slip would nag.
        confirmDictionaryAdd(word, inserted, R.string.suggestion_prefer_when_swiping_added)
    }

    /** The user declined the offer for [word]: remember it so it is never offered again. */
    private fun handleDeclineSwipePreference(word: String) {
        swipePreferenceOffer = null
        specialPromptActive = false
        try {
            correctionStore()?.decline(activeLanguageCode(), word)
        } catch (e: Exception) {
            Log.w(TAG, "Swipe-correction store update failed", e)
        }
        suggestionBar?.clearSuggestions()
    }

    /** The active dictionary language — the scope of the personal dictionary and the correction store. */
    override fun polishProse(info: EditorInfo?): Boolean =
        info != null && PolishAbbreviation.field(info) && completionFieldAllowed(info) &&
            activeLanguageCode() == "pl"

    private fun streetChoicesAtCursor(ic: InputConnection?, info: EditorInfo?, partial: String): List<String>? {
        val title = if (partial.firstOrNull()?.isUpperCase() == true && keyeventhandler.automaticStreetInitial())
            PolishAbbreviation.automaticTitle(partial) else null
        if ((!PolishAbbreviation.streetCandidate(title ?: partial) && title == null) || ic == null || !polishProse(info) ||
            contextTracker.getCurrentWordSuffix().isNotEmpty()) return null
        return runCatching {
            if (!ic.getSelectedText(0).isNullOrEmpty() || ic.getTextAfterCursor(1,0)?.isEmpty() != true)
                return null
            val before = ic.getTextBeforeCursor(48,0)?.toString().orEmpty()
            if (title != null && before.endsWith(partial))
                PolishAbbreviation.streetChoices(title, before.dropLast(partial.length)+title)
            else PolishAbbreviation.streetChoices(partial,before)
        }.getOrNull()
    }

    private fun typedPolishCorrection(word: String): String? {
        val predictor = predictionCoordinator.getWordPredictor() ?: return null
        if (predictionCoordinator.getDictionaryManager()?.isUserWordIgnoringCase(word) == true ||
            predictor.isWordDisabled(word.lowercase())) return null
        val spelling = PolishKeys.spelling(word) { predictor.isInDictionary(it,false) }
        if (spelling != null && !predictor.isWordDisabled(spelling)) return spelling
        return predictor.autoCorrect(word)
    }

    override fun polishTypedToken(): String? = pendingTypedWord?.takeIf {
        it == contextTracker.getCurrentWord() && contextTracker.getCurrentWordSuffix().isEmpty() &&
            pendingJoinerStem == null
    }

    private fun activeLanguageCode(): String =
        predictionCoordinator.getDictionaryManager()?.getCurrentLanguage() ?: "en"

    /**
     * The correction store, resolved on first use. Null when it cannot be opened (e.g. the
     * credential-encrypted preferences before the first unlock) — the offer then simply does
     * not run; typing is never affected.
     */
    private fun correctionStore(): SwipeCorrectionStore? = swipeCorrectionStore ?: try {
        SwipeCorrectionStore.getInstance(context).also { swipeCorrectionStore = it }
    } catch (e: Exception) {
        Log.w(TAG, "Swipe-correction store unavailable", e)
        null
    }

    /** The correction tracker, created on first use. */
    private fun swipeCorrections(): SwipeCorrectionTracker =
        swipeCorrectionTracker ?: SwipeCorrectionTracker().also { swipeCorrectionTracker = it }

    /**
     * Shared field-aware separator for ordinary suggestion/undo commits.
     */
    private fun suggestionSpaceSuffix(ic: InputConnection?, info: EditorInfo?): String {
        if (!config.auto_space_after_suggestion ||
            info == null) return ""
        return if (SmartAutoSpace.hasSeparatorAfter(ic?.getTextAfterCursor(1, 0)?.firstOrNull())) "" else " "
    }

    /** Adds the exact token already displayed in the editor, with no text mutation. */
    private fun handleExactWordAdd(exactWord: String, ic: InputConnection?, editorInfo: EditorInfo?) {
        if (exactWord.isEmpty()) {
            Log.w(TAG, "EXACT ADD: Empty word, ignoring")
            return
        }

        // ExactAdd names text ALREADY in the editor. Never delete/recommit it using
        // cached tracker lengths (which can describe text from before cut/paste).
        // Reject a stale chip rather than adding a word unrelated to the live token.
        val matches = try {
            (structuredAddOffer?.token?.word == exactWord && structuredOfferMatches(structuredAddOffer, ic, editorInfo)) ||
            (restoredAutocorrectOffer?.word == exactWord &&
                bookmarkMatches(restoredAutocorrectOffer, ic, editorInfo)) || exactWordMatchesEditor(
                exactWord,
                ic?.getTextBeforeCursor(exactWord.length + 2, 0)?.toString(),
                ic?.getTextAfterCursor(exactWord.length + 1, 0)?.toString(),
                ic?.getSelectedText(0)?.toString()
            )
        } catch (_: Exception) { false }
        if (!matches) {
            structuredAddOffer = null
            restoredAutocorrectOffer = null
            specialPromptActive = false
            suggestionBar?.clearSuggestions()
            return
        }

        // Add to user dictionary
        val inserted = predictionCoordinator.getDictionaryManager()?.addUserWord(exactWord) ?: false
        predictionCoordinator.refreshCustomWords()
        structuredAddOffer = null
        restoredAutocorrectOffer = null

        // Keep the typed word pending until its ordinary completion; adding to the
        // dictionary neither completes a word nor changes the editor or caret.
        specialPromptActive = false
        if (inserted) keyeventhandler.expectNextWordAfterAdd(ic, exactWord)
        confirmDictionaryAdd(exactWord, inserted, R.string.suggestion_added_to_dictionary)
    }

    /**
     * Handle autocorrect undo: replace the autocorrected word with the original.
     * Also adds the original word to dictionary so it won't be autocorrected again.
     *
     * @param tappedWord The word the user tapped (original word before autocorrect)
     * @param originalWord The original word that was autocorrected (for logging)
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    private fun handleAutocorrectUndo(
        tappedWord: String,
        originalWord: String,
        ic: InputConnection?,
        editorInfo: EditorInfo?
    ) {
        val correctedWord = contextTracker.getLastAutoInsertedWord()
        if (correctedWord.isNullOrEmpty()) {
            Log.w(TAG, "AUTOCORRECT UNDO: No corrected word tracked, falling back to normal selection")
            return
        }

        vlog { "AUTOCORRECT UNDO: Replacing '$correctedWord' with '$tappedWord'" }

        ic?.let { inputConnection ->
            // Detect Termux
            val inTermuxApp = isTermuxEditor(editorInfo)

            // Delete the autocorrected word + trailing space
            val deleteCount = correctedWord.length + 1 // Word + space

            if (inTermuxApp) {
                // Termux: Use backspace key events
                repeat(deleteCount) {
                    keyeventhandler.send_key_down_up(android.view.KeyEvent.KEYCODE_DEL, 0)
                }
            } else {
                inputConnection.deleteSurroundingText(deleteCount, 0)
            }

            // Insert the original word with the shared field-aware separator.
            inputConnection.commitText(tappedWord + suggestionSpaceSuffix(inputConnection, editorInfo), 1)
            keyeventhandler.noteEditorTextMutation(inputConnection)

            // Learning rollback (2026-08-06): the REJECTED correction was already
            // fed through the learn funnel when it was committed. Remove it from
            // the rolling window (so the replacement commit below can't learn a
            // bogus "rejected → original" pair) and decrement the n-grams its
            // commit recorded — the final committed word is the ORIGINAL, and
            // the learned stores must reflect that.
            rollbackRejectedWord(correctedWord)

            // Update context with the original word
            updateContext(tappedWord)

            // Add to user dictionary so it won't be autocorrected again
            val inserted = predictionCoordinator.getDictionaryManager()?.addUserWord(tappedWord) ?: false
            vlog { "AUTOCORRECT UNDO: Added '$tappedWord' to user dictionary" }

            // Refresh dictionary so word appears in predictions immediately
            predictionCoordinator.refreshCustomWords()

            // Clear autocorrect tracking
            contextTracker.clearAutocorrectTracking()
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.setLastCommitSource(PredictionSource.CANDIDATE_SELECTION)
            // v1.2.6: Clear special prompt flag
            specialPromptActive = false

            // Tappable confirmation (bar clears after it instead of restoring the prompt). Its undo
            // only takes the word back out of the dictionary: the field keeps the original the
            // user tapped — the text revert was the point of the tap.
            confirmDictionaryAdd(tappedWord, inserted, R.string.suggestion_added_to_dictionary)

            // Clear suggestions after brief delay (message will auto-clear)
        }
    }

    /**
     * Update context with a completed word.
     *
     * NOTE: This is a legacy helper method. New code should use
     * _contextTracker.commitWord() directly with appropriate PredictionSource.
     *
     * @param word Completed word to add to context
     */
    fun updateContext(word: String?) {
        if (word.isNullOrEmpty()) return

        // Use the current source from tracker, or UNKNOWN if not set
        val source = contextTracker.getLastCommitSource() ?: PredictionSource.UNKNOWN

        // Commit word to context tracker (not auto-inserted since this is manual update)
        contextTracker.commitWord(word, source, false)

        // Add word to WordPredictor for language detection + the gated learn
        // funnel. M5: the per-field incognito flag rides along so nothing typed
        // in an IME_FLAG_NO_PERSONALIZED_LEARNING field is learned.
        predictionCoordinator.getWordPredictor()
            ?.addWordToContext(word, fieldAllowsPersonalizedLearning)

        // ARC-006: the UnigramLanguageDetector feed that used to live here was deleted
        // 2026-08-28. It had been write-only since OptimizedVocabulary was removed — every
        // commit paid a lazy 5k-word-per-language asset load and a sliding-window update
        // whose scores nothing read. Re-adding it requires a real CONSUMER first (plus the
        // pure test ADR-011 §E promised), not just the feed.
    }

    /**
     * W2 (learning-system audit 2026-09-26): undo the learn a just-committed word performed,
     * because the user rejected it (tapped an alternate over it, or backspace-undid it).
     *
     * Delegates to [Predictor.rollbackCommittedWord], which removes the word from the rolling
     * learn window and decrements the newest bigram/trigram its commit recorded — under the
     * same gates the learn used, and only when [word] is still the newest window entry, so a
     * word whose learn was suppressed (password, incognito, master off) or already flushed out
     * of the window is never decremented.
     *
     * The predictor also rolls back the personalization-vocabulary +1 the commit recorded
     * (`UserVocabulary.unrecordWordUsage`). The prediction-context tracker drops the rejected
     * word too ([PredictionContextTracker.rollbackLastWord]) so next-word context after the
     * replacement is conditioned on what the user kept — that part is prediction state, not
     * learning, so it runs regardless of the learning gates.
     */
    private fun rollbackRejectedWord(word: String) {
        if (word.isBlank()) return
        predictionCoordinator.getWordPredictor()
            ?.rollbackCommittedWord(word, fieldAllowsPersonalizedLearning)
        contextTracker.rollbackLastWord(word)
    }

    /**
     * W7: does the editor text before the cursor end with [token] + [suffix] as a WHOLE word?
     *
     * Only consulted when a joiner stem is being glued to a later letter run: that join is an
     * inference about the editor (the tracker reset its partial at the joiner), so it is checked
     * against the editor before anything is learned. An editor that reports nothing (no
     * connection, terminal emulators, providers that return null/empty) cannot contradict the
     * inference and is trusted — the pre-W7 path learned without asking the editor at all.
     */
    private fun editorEndsWithWholeToken(ic: InputConnection?, token: String, suffix: String): Boolean {
        val expected = token + suffix
        val before = try {
            ic?.getTextBeforeCursor(expected.length + 1, 0)?.toString()
        } catch (e: Exception) {
            null
        }
        if (before.isNullOrEmpty()) return true
        if (!before.endsWith(expected)) return false
        val charBefore = before.getOrNull(before.length - expected.length - 1) ?: return true
        return !charBefore.isLetterOrDigit() && !isIntraWordJoiner(charBefore)
    }

    /**
     * W5 (learning-system audit 2026-09-26): send the typed-but-not-yet-learned word through
     * the ordinary learn funnel ([updateContext] → gated `addWordToContext`) and forget it.
     *
     * Called where a word ends WITHOUT passing through [handleRegularTyping]'s completion
     * branch: Enter / the IME action ([onEditorWordBoundary]), leaving the field
     * ([flushTypedWordOnFinishInput]) and a swipe that terminates manual typing. Every learn
     * gate still applies — the master pref, the per-field incognito flag (both inside the
     * predictor's funnel) and password mode (here). No autocorrect runs: Enter/finish must not
     * rewrite text, so the word is learned as typed, like a space-completed word autocorrect
     * left alone.
     *
     * Cannot double-learn: [pendingTypedWord] is cleared by every path that learned or replaced
     * the word, and the flush requires it to still equal the tracker's current word (a cursor
     * move elsewhere re-syncs the tracker to a different word — see [handleCursorSyncPrediction]).
     *
     * @return true when a word was learned
     */
    private fun flushPendingTypedWord(ic: InputConnection?): Boolean {
        val typed = pendingTypedWord
        val stem = pendingJoinerStem
        pendingTypedWord = null
        pendingJoinerStem = null
        if (isPasswordMode) return false

        val current = contextTracker.getCurrentWord()
        val rawToken = when {
            typed != null && current.isNotEmpty() && current == typed -> joinedLearnToken(stem, current)
            // "kids'" then Enter: the stem alone is the finished word.
            stem != null && current.isEmpty() -> stem
            else -> return false
        }
        if (stem != null && !editorEndsWithWholeToken(ic, rawToken, "")) return false
        val word = trimJoiners(rawToken)
        if (word.isEmpty()) return false

        vlog { "LEARN FLUSH: typed word completed without a space (len=${word.length})" }
        updateContext(capitalizeIWord(word))
        contextTracker.clearCurrentWord()
        // The flushed word may answer a swipe undo. Enter / leaving the field / a swipe is not a
        // moment to put an offer in the bar — an earned offer waits for the next idle bar.
        noteTypedWordCommitted(word, ic, null)?.let { deferSwipeOffer(it) }
        return true
    }

    /**
     * W5: the input field is finishing (field switch, keyboard hidden). Called by
     * `CleverKeysService.onFinishInputView` BEFORE it clears the tracker and checkpoints the
     * learned stores, so the flushed word is persisted with the rest.
     */
    fun flushTypedWordOnFinishInput(ic: InputConnection?) {
        settleObservation(ic,liveEditorProvider?.invoke()?.second,continued = false)
        dropObservations()
        if (config.polish_gesture_observation) GestureProfiles.flush(context)
        onEditorCursorChanged()
        clearAutocorrectBookmarks()
        specialPromptActive = false
        flushPendingTypedWord(ic)
        // Leaving the field ends every pending swipe correction (a kept re-swipe is recorded; its
        // offer, if earned, waits for the next field's idle bar).
        noteSwipeCorrectionBoundary(null)?.let { deferSwipeOffer(it) }
        swipeCorrectionTracker?.clear()
        swipePreferenceOffer = null
        suggestionBar?.dismissUndoableMessage()
    }

    // ---------------------------------------------------- KeyEventHandler.LearningHooks (W2/W5)

    /**
     * W5: Enter or the IME action is about to be sent. Neither reaches [handleRegularTyping]
     * (they are key events / editor actions, not typed text), so the word before them was never
     * learned. Flush it, then close the learn window: a newline or a "send" separates the text
     * the same way sentence-final punctuation does (audit §4.6 — no bigram across it).
     */
    override fun onEditorWordBoundary(ic: InputConnection?) {
        settleObservation(ic,liveEditorProvider?.invoke()?.second,continued = false)
        clearAutocorrectBookmarks()
        if (!isPasswordMode) suggestionBar?.resetScrollPosition()
        flushPendingTypedWord(ic)
        predictionCoordinator.getWordPredictor()?.onSentenceBoundary()
        // Swipe corrections resolved here are recorded; the offer is not shown now (the editor is
        // about to take a newline / an action, and the bar is not the user's focus) but deferred
        // to the bar's next idle moment — typically the cursor park right after the Enter.
        noteSwipeCorrectionBoundary(null)?.let { deferSwipeOffer(it) }
    }

    /** W2: backspace deleted the just-swiped [word] (#110 swipe undo) — the user rejected it. */
    override fun onSwipeWordUndone(word: String, ic: InputConnection?) {
        rollbackRejectedWord(word)
        noteSwipeUndone(word, ic)
    }

    /**
     * W2: backspace reverted an autocorrect (#110): [correctedWord] was rejected in favour of
     * [originalWord]. Mirrors the bar-tap undo ([handleAutocorrectUndo]): roll the correction
     * out, then learn the original through the normal funnel — but only when the undo restored
     * a COMPLETED word ([originalCompleted], i.e. with its trailing space). Without the space
     * the user is still inside the word, and the typing path will learn it when it completes.
     * Unlike the bar-tap undo this does NOT add the word to the dictionary (#110 semantics).
     */
    override fun onAutocorrectUndone(correctedWord: String, originalWord: String, originalCompleted: Boolean) {
        rollbackRejectedWord(correctedWord)
        if (originalCompleted && !isPasswordMode) {
            updateContext(originalWord)
        }
    }

    override fun canUndoTypedAutocorrect(ic: InputConnection?, info: EditorInfo?): Boolean {
        val bookmark = typedAutocorrectBookmark ?: return false
        if (!bookmarkMatches(bookmark, ic, info) || bookmark.original.isNullOrEmpty()) return false
        // Prediction refreshes can clear their transient replacement state even while
        // the correction still occupies its exact editor/caret bookmark. Restore the
        // pair consumed by KeyEventHandler from this verified transaction, not the bar.
        contextTracker.setLastAutoInsertedWord(bookmark.word)
        contextTracker.setLastAutocorrectOriginalWord(bookmark.original)
        contextTracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
        return true
    }

    override fun onAutocorrectUndoRestored(originalWord: String, ic: InputConnection,
        info: EditorInfo?, originalCompleted: Boolean, expectedCursor: Int) =
        offerRestoredWord(originalWord, ic, info, originalCompleted, expectedCursor, false)

    private fun offerRestoredWord(originalWord: String, ic: InputConnection,
        info: EditorInfo?, originalCompleted: Boolean, expectedCursor: Int, explicitChoice: Boolean) {
        onEditorCursorChanged()
        predictionTasks.cancelCurrent()
        clearAutocorrectBookmarks()
        contextTracker.clearCurrentWord()
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.clearAutocorrectTracking()
        contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
        pendingTypedWord = null
        pendingJoinerStem = null
        nextWordSuggestionsActive = false
        specialPromptActive = false
        val bookmark = AutocorrectBookmark(ic, info, originalWord,
            if (originalCompleted) " " else "", expectedCursor)
        if (!bookmarkMatches(bookmark, ic, info)) {
            suggestionBar?.clearSuggestions()
            return
        }
        if (!explicitChoice) reviewTyped?.invoke(ReviewEdit(expectedCursor-bookmark.separator.length-originalWord.length,
            originalWord,originalWord,ReviewKind.SPELLING),false)
        val predictor = predictionCoordinator.getWordPredictor()
        val dictionary = predictionCoordinator.getDictionaryManager()
        // Selection history just learned the restored word. It must not masquerade
        // as an explicit dictionary entry and suppress this add action.
        val known = predictor?.isInDictionary(originalWord, false) ?: true
        if (!isPasswordMode && config.word_prediction_enabled && (explicitChoice || config.show_exact_typed_word) && originalWord.length >= 2 &&
            !known && dictionary?.isUserWordIgnoringCase(originalWord) != true &&
            predictor?.isWordDisabled(originalWord) != true) {
            restoredAutocorrectOffer = bookmark
            specialPromptActive = true
            suggestionBar?.setSuggestionsWithScores(
                listOf(Suggestion.ExactAdd(originalWord).wire), listOf(0),
                listOf(SuggestionMeta(SuggestionOrigin.EXACT_ADD))
            )
            if ((config.edit_behavior ?: EditBehaviorOptions()).resetSuggestionsOnDelete) {
                suggestionBar?.resetScrollPosition()
            }
        } else suggestionBar?.clearSuggestions()
    }

    /**
     * Handle regular typing predictions (non-swipe).
     * Updates predictions as user types each character.
     *
     * @param text Text being typed
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    fun handleRegularTyping(text: String, ic: InputConnection?, editorInfo: EditorInfo?) {
        val preview = previewBookmark?.takeIf { text == " " && it.connection === ic && it.info === editorInfo }
        settleObservation(ic, editorInfo, continued = text.firstOrNull()?.isLetter() == true, typed = text)
        dismissStartupWords()
        structuredCompletionOffer = null
        structuredAddOffer = null
        onEditorCursorChanged()
        clearAutocorrectBookmarks()
        // Any typing dismisses an undoable "Added …" confirmation — BEFORE the prediction update
        // below, which a showing bar message would otherwise swallow.
        suggestionBar?.dismissUndoableMessage()

        // Handle password mode: update password display, skip predictions
        if (isPasswordMode) {
            handlePasswordText(text)
            return
        }

        if (!config.word_prediction_enabled || predictionCoordinator.getWordPredictor() == null || suggestionBar == null) {
            return
        }

        // Recognized personal identifiers are not prose: don't learn/correct their fragments
        // when a dot, digit or @ is typed. Read the literal editor token for every update.
        if (ic != null && editorInfo != null && completionFieldAllowed(editorInfo) &&
            completionToken(ic)?.prefix?.any { !it.isLetter() } == true &&
            maybeShowStructuredCompletions(ic, editorInfo)) {
            pendingTypedWord = null
            pendingJoinerStem = null
            contextTracker.clearCurrentWord()
            contextTracker.clearCurrentWordSuffix()
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.clearAutocorrectTracking()
            contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
            return
        }

        try {
            // Track current word being typed
            when {
                text.length == 1 && text[0].isLetter() -> {
                    // A typed letter starts/extends a partial — next-word candidates (if
                    // showing) are superseded by ordinary prefix predictions below.
                    nextWordSuggestionsActive = false
                    specialPromptActive = false
                    swipePreferenceOffer = null
                    if (!contextTracker.refreshCurrentWordFromEditor(ic, config.primary_language, editorInfo)) {
                        contextTracker.appendToCurrentWord(text)
                    }
                    val partial = contextTracker.getCurrentWord()
                    if (partial.codePointCount(0, partial.length) == 1) {
                        suggestionBar?.resetScrollPosition()
                    }
                    // Editing ANY token supersedes the previous swipe/autocorrect slate,
                    // including a pasted or cursor-synced token longer than one letter.
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.clearAutocorrectTracking()
                    contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                    // W5: this word is now typed-but-unlearned until something completes it.
                    pendingTypedWord = contextTracker.getCurrentWord()
                    streetChoicesAtCursor(ic,editorInfo,partial)?.let { choices ->
                        suggestionBar?.setSuggestionsWithScores(choices,listOf(0,0),
                            List(2) { SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX,preserveExactCase = true) })
                    }
                    updatePredictionsForCurrentWord()
                }
                // W7 (audit 2026-09-26): an apostrophe/hyphen INSIDE a word ("don'", "co-") does not
                // end the word for LEARNING. It used to fall into the branch below and learn "don",
                // then "t" at the space — a fragment unigram plus the bigram don→t. The tracker, the
                // bar and the predictor reset exactly as before (typing-prediction behaviour is
                // unchanged); only the stem is held so the completed token is learned whole.
                text.length == 1 && isIntraWordJoiner(text[0]) && contextTracker.getCurrentWordLength() > 0 -> {
                    pendingJoinerStem = joinedLearnToken(pendingJoinerStem, contextTracker.getCurrentWord()) + text
                    pendingTypedWord = null
                    contextTracker.clearCurrentWord()
                    predictionCoordinator.getWordPredictor()?.reset()
                    nextWordSuggestionsActive = false
                    suggestionBar?.clearSuggestions()
                }
                text.length == 1 && !text[0].isLetter() -> {
                    // Any non-letter character - update context and reset current word
                    suggestionBar?.resetScrollPosition()

                    // Swipe-correction offer earned by this completion (shown at the end of the branch).
                    var swipeOffer: String? = null

                    // W7: a joiner stem followed directly by a non-letter ("kids'" + space, "word--")
                    // is a finished word — learn the stem without its trailing joiner.
                    val danglingStem = pendingJoinerStem
                    if (danglingStem != null && contextTracker.getCurrentWordLength() == 0) {
                        pendingJoinerStem = null
                        val stemWord = trimJoiners(danglingStem)
                        if (stemWord.isNotEmpty() && editorEndsWithWholeToken(ic, danglingStem, text)) {
                            updateContext(stemWord)
                        }
                    }

                    // If we had a word being typed, add it to context before clearing
                    if (contextTracker.getCurrentWordLength() > 0) {
                        val completedWord = contextTracker.getCurrentWord()

                        // W7: glue a pending joiner stem ("don'") to this letter run ("t"). When the
                        // stem is NOT already merged into the tracker word (cursor-sync merges it by
                        // reading the editor), the tracker word is only the tail after the joiner —
                        // a fragment that must be neither autocorrected nor I-capitalized on its own,
                        // and is learned only as the joined token, only if the editor confirms it.
                        val joinerStem = pendingJoinerStem
                        val stemUnmerged = joinerStem != null && !completedWord.startsWith(joinerStem)
                        val rawLearnToken = joinedLearnToken(joinerStem, completedWord)
                        pendingJoinerStem = null
                        // Learn-once (review of 59bd4159): only a word the user TYPED in this
                        // session is learned here. A word cursor-sync merely re-read from the editor
                        // (the user parked on it — e.g. came back to "hello|" after leaving the field,
                        // where the flush already learned it — and pressed space) was learned when it
                        // was typed; learning it again double-counts it. Typing onto a parked word
                        // makes it pending again (handleCursorSyncPrediction adopts the synced form),
                        // so "cat" + "s" still learns "cats". Text edits below (I-capitalization,
                        // autocorrect) still apply to a parked word; only the learning is skipped.
                        val typedThisSession = pendingTypedWord != null
                        // W5: this word is completed here — never flush it again.
                        pendingTypedWord = null

                        // Auto-correct the typed word if feature is enabled
                        // DISABLED in Termux app due to erratic behavior with terminal input
                        val inTermuxApp = isTermuxEditor(editorInfo)

                        // Issue #72: Auto-capitalize "I" words when completed
                        // Check BEFORE autocorrect so this works even if autocorrect is disabled
                        val capitalizedWord = capitalizeIWord(completedWord)
                        val needsICapitalization = text == " " && !inTermuxApp && !stemUnmerged &&
                            !keyeventhandler.lowerTypedWord() &&
                            capitalizedWord != completedWord

                        if (needsICapitalization) {
                            ic?.let { inputConnection ->
                                // Delete the typed word + space (already committed)
                                inputConnection.deleteSurroundingText(completedWord.length + 1, 0)
                                // Insert the capitalized word with trailing space
                                inputConnection.commitText("$capitalizedWord ", 1)
                                keyeventhandler.noteEditorTextMutation(inputConnection)
                                if (typedThisSession) updateContext(capitalizedWord)
                                noteTypedWordCommitted(capitalizedWord, inputConnection, editorInfo)
                                    ?.let { deferSwipeOffer(it) }
                                contextTracker.clearCurrentWord()
                                contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                                vlog { "I-WORD CAPITALIZE: '$completedWord' → '$capitalizedWord'" }
                                predictionCoordinator.getWordPredictor()?.reset()
                                suggestionBar?.clearSuggestions()
                                return
                            }
                        }

                        // Non-prose guard (2026-07-13): the word tracker only sees
                        // LETTERS, so "teh" inside "foo.teh" / "user@teh" /
                        // "https://teh…" looks identical to prose "teh". The editor
                        // text reveals the real token — skip autocorrect when the
                        // cursor just left a URL/email/path-like token, otherwise
                        // domains and pasted-then-edited URLs get corrupted.
                        val beforeTap = ic?.getTextBeforeCursor(72, 0)
                        val inNonProseToken = AutocorrectContextGuard.isNonProseContext(beforeTap)
                        if (text == " " && typedThisSession && !stemUnmerged && !inTermuxApp &&
                            !keyeventhandler.lowerTypedWord() && config.autocapitalisation &&
                            !config.herbert_live_enabled && ic != null &&
                            beforeTap != null && beforeTap.endsWith("$completedWord ") &&
                            PolishAbbreviation.streetName(beforeTap.dropLast(completedWord.length+1).toString(),completedWord) &&
                            completedWord.first().isLowerCase() && polishProse(editorInfo) &&
                            Build.VERSION.SDK_INT >= 34) {
                            val old = ReviewEditor.read(ic)
                            val edit = old?.let { PolishAbbreviation.typedStreetEdit(it,completedWord) }
                            if (old != null && edit != null && ReviewEditor.submit(ic,old,edit)) {
                                val name = completedWord.replaceFirstChar { it.uppercaseChar() }
                                keyeventhandler.noteEditorTextMutation(ic)
                                updateContext(name)
                                noteTypedWordCommitted(name,ic,editorInfo)?.let { deferSwipeOffer(it) }
                                contextTracker.clearCurrentWord()
                                contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)
                                predictionCoordinator.getWordPredictor()?.reset()
                                suggestionBar?.clearSuggestions()
                                return
                            }
                        }

                        val polishSpace = text == " " && activeLanguageCode() == "pl"
                        if (config.autocorrect_enabled && predictionCoordinator.getWordPredictor() != null &&
                            text == " " && !inTermuxApp && !inNonProseToken && !stemUnmerged &&
                            (!polishSpace || (typedThisSession && polishProse(editorInfo) &&
                                beforeTap?.endsWith("$completedWord ") == true && contextTracker.getCurrentWordSuffix().isEmpty()))) {
                            val cached = preview?.takeIf { polishSpace && it.word == completedWord && ic != null &&
                                autocorrectCursor(ic) == it.cursor + 1 }?.original
                            var correctedWord = cached ?: if (polishSpace) typedPolishCorrection(completedWord)
                                else predictionCoordinator.getWordPredictor()?.autoCorrect(completedWord)

                            // If correction was made, replace the typed word
                            if (correctedWord != null && correctedWord != completedWord) {
                                // Preserve original capitalization pattern
                                correctedWord = preserveCapitalization(completedWord, correctedWord)
                                // Also apply I-word capitalization
                                correctedWord = if (keyeventhandler.lowerTypedWord())
                                    PolishStripCase.lowerInitial(correctedWord) else capitalizeIWord(correctedWord)

                                ic?.let { inputConnection ->
                                    // At this point:
                                    // - The typed word "thid" has been committed via KeyEventHandler.send_text()
                                    // - The space " " has ALSO been committed via handle_text_typed(" ")
                                    // - Editor contains "thid "
                                    // - We need to delete both the word AND the space, then insert corrected word + space

                                    // Delete the typed word + space (already committed)
                                    val beforeCorrectionCursor = autocorrectCursor(inputConnection)
                                    // The extracted caret can still precede the just-typed space.
                                    // Keep the text context so the post-edit position can be verified.
                                    val originalToken = "$completedWord "
                                    val previousPrefix = inputConnection.getTextBeforeCursor(originalToken.length + 32, 0)
                                        ?.toString()?.takeIf { it.endsWith(originalToken) }?.dropLast(originalToken.length)
                                    inputConnection.deleteSurroundingText(completedWord.length + 1, 0)

                                    // Insert the corrected word WITH trailing space (normal apps only)
                                    val correctionAccepted = inputConnection.commitText("$correctedWord ", 1)
                                    keyeventhandler.noteEditorTextMutation(inputConnection)

                                    // Update context with corrected word (learn-once: typed words only)
                                    if (typedThisSession) updateContext(correctedWord)
                                    // Swipe corrections: the committed word is autocorrect's, not the
                                    // user's — it cannot answer a swipe undo. (A kept re-swipe settles;
                                    // the bar is about to show the autocorrect undo, so its offer waits.)
                                    noteSwipeCorrectionBoundary(editorInfo)?.let { deferSwipeOffer(it) }

                                    // Clear current word
                                    contextTracker.clearCurrentWord()

                                    // Track autocorrect state for undo functionality
                                    // When user taps original word in suggestions, we can detect and replace
                                    contextTracker.setLastAutoInsertedWord(correctedWord)
                                    contextTracker.setLastCommitSource(PredictionSource.AUTOCORRECT)
                                    contextTracker.setLastAutocorrectOriginalWord(completedWord)
                                    if (correctionAccepted) {
                                        // Composing-less search editors can discard the trailing
                                        // space of a replacement commit. Stamp the actual verified
                                        // word ending, rather than disarming immediate BS undo.
                                        val start = beforeCorrectionCursor?.minus(originalToken.length)
                                        typedAutocorrectBookmark = listOf(" ", "").mapNotNull { separator ->
                                            val token = correctedWord + separator
                                            val cursor = if (previousPrefix != null) {
                                                val expected = previousPrefix + token
                                                if (inputConnection.getTextBeforeCursor(expected.length, 0)
                                                        ?.toString() != expected) return@mapNotNull null
                                                autocorrectCursor(inputConnection) ?: return@mapNotNull null
                                            } else {
                                                (start ?: return@mapNotNull null) + token.length
                                            }
                                            AutocorrectBookmark(inputConnection, editorInfo, correctedWord,
                                                separator, cursor,
                                                completedWord)
                                        }.firstOrNull { bookmarkMatches(it, inputConnection, editorInfo) }
                                        if (polishSpace) typedAutocorrectBookmark?.let { b ->
                                            reviewTyped?.invoke(ReviewEdit(b.cursor-b.separator.length-b.word.length,
                                                b.word,completedWord,ReviewKind.SPELLING),true)
                                        }
                                    }

                                    vlog { "AUTOCORRECT: '$completedWord' → '$correctedWord' (tracking for undo)" }

                                    // v1.2.6 FIX: Cancel pending prediction task and set flag to prevent overwriting
                                    predictionTasks.cancelCurrent()
                                    specialPromptActive = true

                                    if (polishSpace && typedAutocorrectBookmark == null) {
                                        specialPromptActive = false
                                        suggestionBar?.clearSuggestions()
                                    } else if (polishSpace) {
                                        suggestionBar?.setSuggestionsWithScores(
                                            listOf(correctedWord, completedWord), listOf(0,0),
                                            typedChoiceMetas(completedWord, applied = true))
                                    } else suggestionBar?.setSuggestionsWithScores(
                                        listOf(completedWord, correctedWord), // Original word first for undo
                                        listOf(0, 0),
                                        listOf(
                                            SuggestionMeta(
                                                SuggestionOrigin.AUTOCORRECT,
                                                note = ProvenanceNote.TypedWordUndo
                                            ),
                                            SuggestionMeta(
                                                SuggestionOrigin.AUTOCORRECT,
                                                note = ProvenanceNote.AutocorrectedFrom(completedWord)
                                            )
                                        )
                                    )

                                    // Reset prediction state
                                    predictionCoordinator.getWordPredictor()?.reset()

                                    return // Skip normal text processing - we've handled everything
                                }
                            }
                        }

                        // W7: learn the whole token ("don't", "co-op"), never the post-joiner tail.
                        // An unmerged join the editor contradicts is dropped rather than learned.
                        val learnWord = trimJoiners(rawLearnToken)
                        if (typedThisSession && learnWord.isNotEmpty() &&
                            (!stemUnmerged || editorEndsWithWholeToken(ic, rawLearnToken, text))
                        ) {
                            updateContext(learnWord)
                        }

                        // Swipe corrections: a word typed this session may answer a swipe undo; one
                        // cursor-sync merely re-read cannot (it was not typed in reply to anything).
                        swipeOffer = if (typedThisSession && learnWord.isNotEmpty()) {
                            noteTypedWordCommitted(learnWord, ic, editorInfo)
                        } else {
                            noteSwipeCorrectionBoundary(editorInfo)
                        }

                        // Check if this word is NOT in dictionary - offer to add it
                        // Only prompt if:
                        // 1. Word was just completed with space (text == " ")
                        // 2. Word is at least 3 characters (avoid prompts for short words)
                        // 3. Word is not in dictionary
                        // 4. Not a valid possessive of a known word (UT-2) and not a
                        //    URL/email/path fragment (UT-3) — see
                        //    AutocorrectContextGuard.shouldOfferAddToDictionary.
                        // W7: never offer a post-joiner fragment ("roll" of "rock-n-roll") to the dictionary.
                        if (text == " " && !stemUnmerged && swipeOffer == null) {
                            val wordPredictor = predictionCoordinator.getWordPredictor()
                            val dictionaryManager = predictionCoordinator.getDictionaryManager()
                            val shouldPrompt = AutocorrectContextGuard.shouldOfferAddToDictionary(
                                token = completedWord,
                                inNonProseToken = inNonProseToken,
                                /**
                                 * ARC-101: this UI prompt intentionally asks the exact-case user-word
                                 * view. A differently cased stored word may still offer an additive
                                 * prompt; folding would change prompt timing, not protect any data.
                                 */
                                isKnownWord = { w ->
                                    // Predictor not ready → treat as known (never prompt),
                                    // preserving the original `?: true` behavior. The field flag
                                    // keeps learned selection history (which can also admit a
                                    // word) out of this decision in an incognito field (M5).
                                    (wordPredictor?.isInDictionary(w, fieldAllowsPersonalizedLearning) ?: true) ||
                                        (dictionaryManager?.isUserWord(w) ?: false)
                                },
                                isDisabledWord = { w -> wordPredictor?.isWordDisabled(w) ?: false }
                            )

                            if (shouldPrompt) {
                                // v1.2.6 FIX: Cancel pending prediction task and set flag to prevent overwriting
                                predictionTasks.cancelCurrent()
                                specialPromptActive = true

                                // Store word for add-to-dictionary handling
                                contextTracker.setLastAutocorrectOriginalWord(completedWord)
                                contextTracker.setLastCommitSource(PredictionSource.USER_TYPED_TAP)

                                // Show "Add to dictionary?" prompt. The wire string is
                                // produced by the shared typed model (single source of
                                // truth for the dict_add: protocol).
                                suggestionBar?.setSuggestionsWithScores(
                                    listOf(Suggestion.AddToDictionary(completedWord).wire),
                                    listOf(0)
                                )

                                vlog { "UNKNOWN WORD: '$completedWord' - showing add to dictionary prompt" }

                                // Skip clearing suggestions below
                                contextTracker.clearCurrentWord()
                                predictionCoordinator.getWordPredictor()?.reset()
                                return
                            }
                        }
                    }

                    // Sentence boundary (audit 2026-08-06 §4.6): after `.` `?` `!` the
                    // learned-context window resets so recordSequence never learns
                    // bigrams spanning a sentence boundary (noise for both context
                    // boosting and next-word generation).
                    val internalDot = text[0] == '.' && polishProse(editorInfo) &&
                        PolishAbbreviation.prefix(ic,editorInfo)?.let {
                            !PolishAbbreviation.startsSentence(it,editorInfo,allowAdjacent = true)
                        } == true
                    if ((text[0] == '.' && !internalDot) || text[0] in "?!…") {
                        predictionCoordinator.getWordPredictor()?.onSentenceBoundary()
                        // No word can answer a swipe undo across a sentence end; a kept re-swipe settles.
                        swipeOffer = swipeOffer ?: noteSwipeCorrectionBoundary(editorInfo)
                    }

                    // Reset current word
                    contextTracker.clearCurrentWord()
                    predictionCoordinator.getWordPredictor()?.reset()
                    nextWordSuggestionsActive = false
                    suggestionBar?.clearSuggestions()

                    // Next-word prediction call-site 1 (audit §4.4): after a typed word
                    // completes with a space, offer context-only candidates instead of
                    // leaving the bar empty. Space only — after sentence-final punct the
                    // context was just cleared, and other punctuation keeps the bar empty.
                    // A swipe-correction offer earned by this word takes the bar instead — or, after a
                    // space or sentence end, one deferred from a moment the bar could not show it.
                    // (Not after other characters: a digit or a comma mid-token is no idle moment.)
                    val offerNow = swipeOffer
                        ?: if (text == " " || text[0] == '.' || text[0] == '?' || text[0] == '!') {
                            takeDeferredSwipeOffer(editorInfo)
                        } else {
                            null
                        }
                    if (offerNow != null) {
                        showSwipePreferenceOffer(offerNow)
                    } else if (text == " ") {
                        maybeShowNextWordPredictions(editorInfo)
                    }
                }
                text.length > 1 -> {
                    // Multi-character input (paste, etc) - reset. The typed word / joiner stem it
                    // interrupted is abandoned, not learned (W5/W7: when in doubt, don't learn).
                    pendingTypedWord = null
                    pendingJoinerStem = null
                    contextTracker.clearCurrentWord()
                    predictionCoordinator.getWordPredictor()?.reset()
                    nextWordSuggestionsActive = false
                    suggestionBar?.clearSuggestions()
                }
            }
        } finally {
            if (!maybeShowStructuredCompletions(ic, editorInfo)) maybeShowStructuredEntryAdd(ic, editorInfo)
        }
    }

    /**
     * Handle backspace for prediction tracking.
     * Updates predictions as user deletes characters.
     */
    fun handleBackspace() {
        observing = null
        dismissStartupWords()
        structuredCompletionOffer = null
        structuredAddOffer = null
        onEditorCursorChanged()
        clearAutocorrectBookmarks()
        specialPromptActive = false
        swipePreferenceOffer = null
        suggestionBar?.dismissUndoableMessage()

        // Handle password mode: update password display
        if (isPasswordMode) {
            handlePasswordBackspace()
            return
        }

        try {
            // Backspace dismisses next-word candidates (audit §4.4 replacement
            // semantics — the only new state next-word introduces).
            if (nextWordSuggestionsActive && contextTracker.getCurrentWordLength() == 0) {
                nextWordSuggestionsActive = false
                suggestionBar?.clearSuggestions()
                return
            }

            if (contextTracker.getCurrentWordLength() > 0) {
                contextTracker.deleteLastChar()
                // W5: the pending typed word shrinks with the tracker (and is gone once empty).
                if (pendingTypedWord != null) {
                    pendingTypedWord = contextTracker.getCurrentWord().ifEmpty { null }
                }
                if (contextTracker.getCurrentWordLength() > 0) {
                    updatePredictionsForCurrentWord()
                } else {
                    suggestionBar?.clearSuggestions()
                }
            } else {
                // W7: with no partial, this backspace deleted the joiner (or text before it) — the
                // held stem no longer describes the editor. Abandon it unlearned.
                pendingJoinerStem = null
            }
        } finally {
            liveEditorProvider?.invoke()?.let { (ic, info) ->
                if (!maybeShowStructuredCompletions(ic, info)) maybeShowStructuredEntryAdd(ic, info)
            }
        }
    }

    /**
     * WP9 R-1 steps 5+6 — THE cursor-sync prediction entry. Called by
     * [InputCoordinator.onCursorMoved]'s debounced runnable (unconditionally since step 6), AFTER
     * InputCoordinator has done its cursor bookkeeping ([PredictionContextTracker.onCursorPositionChanged],
     * the 100ms debounce, and [PredictionContextTracker.synchronizeWithCursor] which populates
     * [PredictionContextTracker.currentWord] with the synced rawPrefix). This is the cursor-sync
     * sibling of the tap-path [handleRegularTyping] → it delegates straight into the SAME
     * [updatePredictionsForCurrentWord] pipeline the typing path uses, so cursor-sync now shares
     * ONE contraction-injection / exact-add / I-word-capitalization / capitalization-from-prefix
     * implementation — and, crucially, the [specialPromptActive] guard that lives inside it. That
     * guard is what structurally resolves R-7: a cursor-sync pass can no longer clobber an
     * autocorrect-undo / add-to-dictionary prompt owned by SH, because the SINGLE pipeline both
     * paths share checks the flag before submitting and inside the posted runnable.
     *
     * Structural note on the delegation split (R-1 step 5): InputCoordinator KEEPS
     *   - [PredictionContextTracker.onCursorPositionChanged] (SAS-1 auto-space invalidation),
     *   - the 100ms debounce (oracle scenario 27 pins that two rapid moves collapse to one pass),
     *   - [PredictionContextTracker.synchronizeWithCursor] with the caller's `language` param
     *     (CJK skip + input-type gating — the ONLY consumer of that param; both pipelines then use
     *     the SAME `predictionCoordinator.getWordPredictor()`, so predictor language is preserved),
     *   - the empty-prefix else-branch (preserve-vs-clear the bar on autocorrect-undo / swipe).
     * Only the prediction+post phase moves here — reached exactly when the synced prefix is non-empty,
     * so the empty-prefix branch never reaches SH and there is no double-clear race.
     *
     * Behavior deltas vs. the legacy [InputCoordinator.triggerPredictionsForPrefix] (intentional):
     *   - exact_add now surfaces for an unknown word even when the predictor returns ZERO
     *     predictions. The legacy IC path early-returned on `allResults.isEmpty()` BEFORE its
     *     exact-add branch and additionally post-guarded on `finalWords.isNotEmpty()`; SH's
     *     [updatePredictionsForCurrentWord] runs the exact-add branch on the empty list, so
     *     `finalWords = [exact_add wire]` is posted (oracle scenario 26 flip, step 5).
     *   - the [specialPromptActive] guard (see above) — R-7 resolved structurally.
     * Dictionary possessives are unaffected: they arrive as ordinary predictions on BOTH paths,
     * so there is no gateable possessive delta here (oracle scenario 25 stays as-is).
     */
    fun handleCursorSyncPrediction() {
        onEditorCursorChanged()
        // Password mode: never surface predictions from a cursor move (matches the tap-path guard
        // in handleRegularTyping and handlePredictionResults). synchronizeWithCursor already skips
        // password input types, so currentWord is normally empty here — this is defence in depth.
        if (isPasswordMode) return
        liveEditorProvider?.invoke()?.let { (ic, info) ->
            if (keepWordChoices(ic,info) || preserveAutocorrectPrompt(ic, info)) return
            if (maybeShowStructuredCompletions(ic, info)) return
            if (maybeShowStructuredEntryAdd(ic, info)) return
        }
        clearAutocorrectBookmarks()
        specialPromptActive = false
        swipePreferenceOffer = null
        // W5/W7: cursor-sync REPLACED the tracker word with the word at the cursor. Typing a
        // letter also moves the cursor, so a sync that shows the typed word (possibly with a
        // prefix the user typed onto, "abc" + "d" → "abcd") keeps it pending and adopts the
        // synced form; a sync onto a different word, or into the middle of one, means the
        // cursor moved away and the pending word is abandoned unlearned.
        val synced = contextTracker.getCurrentWord()
        if (synced != contextTracker.getLastAutoInsertedWord() ||
            contextTracker.getCurrentWordSuffixLength() > 0) {
            // A prediction chosen in an edited/pasted token replaces THAT token,
            // rather than taking the stale swipe/autocorrect replacement branch.
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.clearAutocorrectTracking()
            contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
        }
        pendingTypedWord = pendingTypedWord?.takeIf {
            contextTracker.getCurrentWordSuffixLength() == 0 && synced.endsWith(it)
        }?.let { synced }
        pendingJoinerStem = pendingJoinerStem?.takeIf { synced.startsWith(it) }
        updatePredictionsForCurrentWord()
    }

    /**
     * Update predictions based on current partial word.
     *
     * Shared by the typing path ([handleRegularTyping] / [handleBackspace]) and, since WP9 R-1
     * step 5, the cursor-sync path ([handleCursorSyncPrediction]). Reads the partial from
     * [PredictionContextTracker.currentWord], which typing populates letter-by-letter and cursor-sync
     * populates via [PredictionContextTracker.synchronizeWithCursor] (the synced rawPrefix, which may
     * contain an apostrophe — e.g. cursor after "don'"). The apostrophe-stripped secondary search
     * term below is a no-op for the typing path (typed partials are letters-only) and restores the
     * legacy IC cursor-sync's dual-search so contraction bases hidden behind an apostrophe still hit.
     */
    private fun updatePredictionsForCurrentWord() {
        val revisionAtSubmit = ++editorPredictionRevision
        if (contextTracker.getCurrentWordLength() > 0) {
            val partial = contextTracker.getCurrentWord()
            val suffixAtSubmit = contextTracker.getCurrentWordSuffix()
            val previewEligible = config.autocorrect_enabled && partial.length in 2..48 &&
                pendingTypedWord == partial && pendingJoinerStem == null && suffixAtSubmit.isEmpty() &&
                partial.all(Char::isLetter) && polishProse(liveEditorProvider?.invoke()?.second)

            // Check if first letter is uppercase (user typed with Shift, or cursor-synced from a
            // capitalized token). Mirrors the legacy IC cursor-sync rawPrefix capitalization check.
            val shouldCapitalize = partial.isNotEmpty() && partial[0].isUpperCase()

            // Copy context to be thread-safe
            val contextWords = contextTracker.getContextWords().toList()

            // Cancel previous task if running, then submit new prediction task
            predictionTasks.cancelAndSubmit {
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

                // Use contextual prediction (Heavy operation). WP9 step 5: search the partial AND,
                // if it carries an apostrophe (cursor-synced mid-contraction, e.g. "don'"), the
                // apostrophe-free form too — restoring the legacy IC cursor-sync dual-search so a
                // contraction base hidden behind an apostrophe still hits. For the typing path the
                // partial is letters-only, so `noApostrophe == partial` and the second search is
                // skipped entirely (pure no-op — the tap path is byte-identical to before).
                var result = predictionCoordinator.getWordPredictor()?.predictWordsWithContext(partial, contextWords)
                val noApostrophe = partial.replace("'", "").replace("’", "")
                if (noApostrophe != partial && noApostrophe.isNotEmpty() &&
                    (result?.words?.isEmpty() != false)
                ) {
                    // Primary (apostrophe-carrying) search found nothing — retry apostrophe-free.
                    // Only overrides when the primary was empty, so the apostrophe form keeps its
                    // ranking whenever it does produce results.
                    predictionCoordinator.getWordPredictor()
                        ?.predictWordsWithContext(noApostrophe, contextWords)
                        ?.takeIf { it.words.isNotEmpty() }
                        ?.let { result = it }
                }

                // Bind a stable non-null local: `result` is a reassignable `var` captured by the
                // lambda (WP9 step 5 dual-search), so Kotlin can't smart-cast it after the guard.
                val prediction = result ?: return@cancelAndSubmit
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit

                // v1.2.0: Apply contraction transformation (e.g., "dont" -> "don't")
                // Check if the typed partial matches a contraction key
                val contractionWords = mutableListOf<String>()
                val contractionScores = mutableListOf<Int>()

                // Final-list dedup for the injection block. Every injected surface goes
                // through here, so no two injection routes can put the SAME user-visible
                // string in the bar twice. Keyed on the post-[capitalizeIWord] surface
                // (case-sensitive) because that is exactly what the user reads: `i'll` from
                // one route and `I'll` from another are one suggestion, not two. Distinct
                // words are untouched, so ordering semantics are unchanged.
                fun injectContraction(surface: String, score: Int) {
                    if (contractionWords.any { it == surface }) return
                    contractionWords.add(surface)
                    contractionScores.add(score)
                }

                // Check if the exact partial is a non-paired contraction key (e.g., dont → don't)
                val contractionMapping = replaceModeContractionFor(partial)
                if (contractionMapping != null) {
                    // Add contraction as first suggestion with high score
                    // Issue #72: Also capitalize I-contractions (im → I'm, ill → I'll)
                    injectContraction(
                        capitalizeIWord(contractionMapping),
                        prediction.scores.firstOrNull()?.plus(1000) ?: 10000
                    )
                }

                // Check if the exact partial is a paired contraction base (e.g., its → it's).
                // Paired contractions are words where BOTH the base and the contraction are
                // valid, so the variants are APPENDED alongside the literal, never in place of
                // it. Which variants are eligible — and the length floor that keeps possessive
                // noise (t→t's, a→a's) and the high-frequency two-letter pronoun bases
                // (it/we/he/do) out of the bar, while letting `id → i'd` through — is
                // [ContractionInjectionPolicy]; read its KDoc before changing the rule.
                val pairedVariants = ContractionInjectionPolicy.injectableVariants(
                    partial, contractionManager.getPairedContractions(partial)
                )
                if (contractionMapping == null) {
                    // Add paired variants as high-priority suggestions alongside the base word
                    for (variant in pairedVariants) {
                        injectContraction(
                            capitalizeIWord(variant),
                            prediction.scores.firstOrNull()?.plus(500) ?: 5000
                        )
                    }
                }

                // v1.2.6 FIX: Transform ALL predictions through contraction manager
                // e.g., if predictor suggests "cant", transform to "can't"
                // Issue #72: Also capitalize I-words (i → I, i'm → I'm)
                val transformedPredictions = prediction.words.map { word ->
                    val contracted = replaceModeContractionFor(word) ?: word
                    capitalizeIWord(contracted)
                }

                // Merge contraction with predictions (contraction first, then transformed predictions)
                // Filter out duplicates (contraction/paired variants might already be in list).
                // Task B: aligned (word, score, meta) merge — filtering a dup out of the
                // middle keeps each score/meta attached to ITS word (the old
                // `scores.take(filteredCount)` could shift scores past a mid-list dup).
                val injectedLowerSet = contractionWords.map { it.lowercase() }.toSet()
                val mergedWords = contractionWords.toMutableList()
                val mergedScores = contractionScores.toMutableList()
                val mergedMetas = MutableList(contractionWords.size) {
                    SuggestionMeta(SuggestionOrigin.CONTRACTION)
                }
                transformedPredictions.forEachIndexed { i, transformed ->
                    if (transformed.lowercase() in injectedLowerSet) return@forEachIndexed
                    mergedWords.add(transformed)
                    mergedScores.add(prediction.scores.getOrElse(i) { 0 })
                    mergedMetas.add(
                        prediction.metas?.getOrNull(i)
                            ?: SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX)
                    )
                }

                // Apply capitalization transformation if user started with uppercase
                val transformedWords = if (shouldCapitalize) {
                    mergedWords.map { word ->
                        word.replaceFirstChar {
                            if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                        }
                    }
                } else {
                    mergedWords
                }

                val orderedWords = transformedWords.toMutableList()
                // Use the loaded dictionary as swipe does, including after switching languages.
                val typingLanguage = predictionCoordinator.getDictionaryManager()?.getCurrentLanguage()
                    ?: config.primary_language
                if (typingLanguage == "pl" && suffixAtSubmit.isEmpty()) {
                    predictionCoordinator.getWordPredictor()?.let { predictor ->
                        PolishSuggestionOrder.arrange(partial, orderedWords, mergedScores, mergedMetas,
                            predictor, committed = false)
                    }
                }

                // #42: Add exact typed word option if enabled and word is not in predictions
                // This allows users to tap the exact typed word to add it to dictionary
                val finalWords: List<String>
                val finalScores: List<Int>
                val finalMetas: List<SuggestionMeta>
                if (config.show_exact_typed_word && partial.length >= 2) {
                    // Check if the exact partial (with capitalization) is already in predictions
                    val fullTyped = partial + suffixAtSubmit
                    val exactTyped = if (shouldCapitalize) {
                        fullTyped.replaceFirstChar {
                            if (it.isLowerCase()) it.titlecase(java.util.Locale.getDefault()) else it.toString()
                        }
                    } else {
                        fullTyped
                    }
                    val exactLower = exactTyped.lowercase()
                    val alreadyInPredictions = orderedWords.any { it.lowercase() == exactLower }
                    /**
                     * ARC-101: ExactAdd remains exact-case by design. Adding a second casing is
                     * additive and reversible; case-folding here would silently change when this
                     * explicit UI choice appears, rather than fixing a destructive collision.
                     */
                    val isUserWord = predictionCoordinator.getDictionaryManager()?.isUserWord(exactTyped) ?: false
                    val isInDictionary = predictionCoordinator.getWordPredictor()?.isInDictionary(exactTyped) ?: true

                    if (!alreadyInPredictions && !isUserWord && !isInDictionary) {
                        val first = (config.edit_behavior ?: EditBehaviorOptions()).exactAddFirst
                        val chip = listOf(Suggestion.ExactAdd(exactTyped).wire)
                        val chipMeta = listOf(SuggestionMeta(SuggestionOrigin.EXACT_ADD))
                        finalWords = if (first) chip + orderedWords else orderedWords + chip
                        finalScores = if (first) listOf(0) + mergedScores else mergedScores + listOf(0)
                        finalMetas = if (first) chipMeta + mergedMetas else mergedMetas + chipMeta
                        vlog { "EXACT ADD: Added '$exactTyped' as tap-to-add option" }
                    } else {
                        finalWords = orderedWords
                        finalScores = mergedScores
                        finalMetas = mergedMetas
                    }
                } else {
                    finalWords = orderedWords
                    finalScores = mergedScores
                    finalMetas = mergedMetas
                }

                // Share the existing cancellable prediction worker. No spell-service
                // lookup and no synchronous dictionary scan on a letter press.
                if (Thread.currentThread().isInterrupted) return@cancelAndSubmit
                val proposed = if (previewEligible && typingLanguage == "pl")
                    typedPolishCorrection(partial)
                        ?.takeIf { it.isNotBlank() && it != partial && it.all(Char::isLetter) }
                else null
                if ((finalWords.isNotEmpty() || proposed != null) && suggestionBar != null &&
                    !Thread.currentThread().isInterrupted && !specialPromptActive) {
                    // Use Handler.post() instead of View.post() — View.post() silently
                    // drops runnables when the View is not attached to a window
                    mainHandler.post {
                        // v1.2.6: Skip if special prompt became active while queued
                        if (specialPromptActive || isPasswordMode ||
                            editorPredictionRevision != revisionAtSubmit ||
                            contextTracker.getCurrentWord() != partial ||
                            contextTracker.getCurrentWordSuffix() != suffixAtSubmit) return@post

                        suggestionBar?.let { bar ->
                            // Prefix predictions supersede any next-word display state
                            // (covers the cursor-sync path; the typing path already
                            // cleared the flag in the letter branch).
                            nextWordSuggestionsActive = false
                            bar.setShowDebugScores(config.swipe_show_debug_scores)
                            bar.setShowOriginMarkers(config.suggestion_provenance_markers)
                            val live = liveEditorProvider?.invoke()
                            if (live != null && maybeShowStructuredCompletions(live.first, live.second,
                                finalWords, finalScores, finalMetas)) return@post
                            // v1.2.0: Use merged scores that include contraction scores
                            if (live != null && typingLanguage == "pl" && suffixAtSubmit.isEmpty() &&
                                polishProse(live.second) && finalWords.size == finalScores.size && finalWords.size == finalMetas.size) {
                                val prefix = PolishAbbreviation.prefix(live.first,live.second,partial)
                                val streetChoices = streetChoicesAtCursor(live.first,live.second,partial)
                                val compound = streetChoices?.firstOrNull() ?: when {
                                    partial == "ul" || partial == "Ul" -> null
                                    partial == "sw" && prefix != null && PolishAbbreviation.key(prefix) == "ul" -> "św."
                                    else -> PolishAbbreviation.compound(partial)
                                }
                                val manualLower = keyeventhandler.lowerTypedWord() && !shouldCapitalize
                                val streetTitle = !manualLower && config.autocapitalisation && !config.herbert_live_enabled &&
                                    PolishAbbreviation.streetName(prefix,finalWords.firstOrNull().orEmpty())
                                val showVariants = (config.edit_behavior ?: EditBehaviorOptions()).showCaseVariants
                                val paired = !manualLower && prefix != null && PolishAbbreviation.canFinish(prefix) && showVariants
                                val initial = paired && config.autocapitalisation && config.polish_tiny_v3 &&
                                    !config.herbert_live_enabled &&
                                    PolishAbbreviation.newSentence(prefix.orEmpty(),TinyPolishRuntime.boundaries)
                                val provider = predictionCoordinator.getDictionaryManager()?.getLanguageIntelligenceProvider("pl")
                                val w = finalWords.toMutableList()
                                val s = finalScores.toMutableList()
                                val m = finalMetas.toMutableList()
                                if (streetChoices != null) {
                                    streetChoices.forEachIndexed { index, form ->
                                        PolishSuggestionOrder.move(form,index,w,s,m)
                                        m[index] = m[index].copy(preserveExactCase = true)
                                    }
                                } else if (compound != null) {
                                    PolishSuggestionOrder.move(compound,minOf(1,w.size),w,s,m)
                                } else if ((streetTitle || paired) && w.firstOrNull()?.startsWith(partial,true) == true) {
                                    PolishAbbreviation.offerCase(w,s,m,provider,streetTitle || initial,
                                        shouldCapitalize, showAlternative = showVariants,
                                        lowerIsKnown = (streetTitle || paired) && w.first().lowercase() in prediction.words)
                                }
                                val mode = PolishStripCase.mode(capsLockProvider?.invoke() == true,
                                    (shouldCapitalize || initial) && streetChoices == null,streetTitle)
                                if (manualLower && mode != PolishStripCase.Mode.LOCKED) PolishStripCase.lowerChoices(w,s,m)
                                else PolishStripCase.finish(w,mode,provider)
                                if (proposed != null && streetChoices == null && compound == null &&
                                    showTypedChoice(live.first, live.second, partial, proposed, w, s, m)) return@post
                                bar.setSuggestionsWithScores(w,s,m)
                                return@post
                            }
                            bar.setSuggestionsWithScores(finalWords, finalScores, finalMetas)
                        }
                    }
                }
            }
        }
    }

    /**
     * Smart delete last word - deletes the last auto-inserted word or last typed word.
     * Handles edge cases to avoid deleting too much text.
     *
     * @param ic InputConnection for text manipulation
     * @param editorInfo Editor info for app detection
     */
    fun handleDeleteLastWord(ic: InputConnection?, editorInfo: EditorInfo?) {
        suggestionBar?.dismissUndoableMessage()
        if (ic == null) return

        // Check if we're in Termux - if so, use Ctrl+Backspace fallback
        val inTermux = isTermuxEditor(editorInfo)

        // For Termux, use Ctrl+W key event which Termux handles correctly
        // Termux doesn't support InputConnection methods, but processes terminal control sequences
        // (ARC-007: this is the fifth key-event branch the KEEP decision covers — see
        // [isTermuxEditor]. Ctrl+W is the terminal's own kill-word, not an approximation of it.)
        if (inTermux) {
            vlog { "DELETE_LAST_WORD: Using Ctrl+W (^W) for Termux" }
            // Send Ctrl+W which is the standard terminal "delete word backward" sequence
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_W,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            // Clear tracking
            contextTracker.clearLastAutoInsertedWord()
            contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
            return
        }

        // First, try to delete the last auto-inserted word if it exists
        val lastAutoInserted = contextTracker.getLastAutoInsertedWord()
        if (!lastAutoInserted.isNullOrEmpty()) {
            vlog { "DELETE_LAST_WORD: Deleting auto-inserted word: '$lastAutoInserted'" }

            // Get text before cursor to verify
            val textBefore = ic.getTextBeforeCursor(100, 0)
            if (textBefore != null) {
                val beforeStr = textBefore.toString()

                // Check if the last auto-inserted word is actually at the end
                // Account for trailing space that swipe words have
                val hasTrailingSpace = beforeStr.endsWith(" ")
                val lastWord = if (hasTrailingSpace) {
                    beforeStr.substring(0, beforeStr.length - 1).trim()
                } else {
                    beforeStr.trim()
                }

                // Find last word in the text
                val lastSpaceIdx = lastWord.lastIndexOf(' ')
                val actualLastWord = if (lastSpaceIdx >= 0) {
                    lastWord.substring(lastSpaceIdx + 1)
                } else {
                    lastWord
                }

                // Verify this matches our tracked word (case-insensitive to be safe)
                if (actualLastWord.equals(lastAutoInserted, ignoreCase = true)) {
                    // Delete the word + trailing space if present
                    var deleteCount = lastAutoInserted.length
                    if (hasTrailingSpace) deleteCount += 1

                    ic.deleteSurroundingText(deleteCount, 0)
                    vlog { "DELETE_LAST_WORD: Deleted $deleteCount characters" }

                    // W2: deleting the just-inserted word rejects it, exactly like the
                    // backspace swipe-undo — roll its learn back.
                    rollbackRejectedWord(lastAutoInserted)
                    noteSwipeUndone(lastAutoInserted, ic)

                    // Clear tracking
                    contextTracker.clearLastAutoInsertedWord()
                    contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
                    return
                }
            }

            // If verification failed, fall through to delete last word generically
            vlog { "DELETE_LAST_WORD: Auto-inserted word verification failed, using generic delete" }
        }

        // Fallback: Delete the last word before cursor (generic approach)
        val textBefore = ic.getTextBeforeCursor(100, 0)
        if (textBefore.isNullOrEmpty()) {
            vlog { "DELETE_LAST_WORD: No text before cursor, falling back to Ctrl+Backspace" }
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
            return
        }

        val beforeStr = textBefore.toString()
        var cursorPos = beforeStr.length

        // Skip trailing whitespace
        while (cursorPos > 0 && beforeStr[cursorPos - 1].isWhitespace()) {
            cursorPos--
        }

        if (cursorPos == 0) {
            vlog { "DELETE_LAST_WORD: Only whitespace before cursor" }
            return
        }

        // Find the start of the last word
        var wordStart = cursorPos
        while (wordStart > 0 && !beforeStr[wordStart - 1].isWhitespace()) {
            wordStart--
        }

        // Calculate delete count (word + any trailing spaces we skipped)
        var deleteCount = beforeStr.length - wordStart

        // Safety check: don't delete more than 50 characters at once
        if (deleteCount > 50) {
            vlog { "DELETE_LAST_WORD: Refusing to delete $deleteCount characters (safety limit)" }
            deleteCount = 50
        }

        vlog { "DELETE_LAST_WORD: Deleting last word (generic), count=$deleteCount" }
        if (!ic.deleteSurroundingText(deleteCount, 0)) {
            vlog { "DELETE_LAST_WORD: deleteSurroundingText failed, falling back to Ctrl+Backspace" }
            keyeventhandler.send_key_down_up(
                KeyEvent.KEYCODE_DEL,
                KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
            )
        }

        // Clear tracking
        contextTracker.clearLastAutoInsertedWord()
        contextTracker.setLastCommitSource(PredictionSource.UNKNOWN)
    }

    /**
     * Augment predictions with possessive forms.
     *
     * OPTIMIZATION v5 (perftodos5.md): Generate possessives dynamically instead of storing 1700+ entries.
     * For each top prediction (limit to first 3-5), generate possessive form if applicable.
     *
     * @param predictions List of predictions to augment (modified in-place)
     * @param scores List of scores corresponding to predictions (modified in-place)
     * @param languages CK-150-024 — per-word source languages parallel to [predictions] for a
     *   dual-language slate, gating each word individually via [shouldAugmentPossessiveAt]. Null
     *   means the caller already applied the language-wide gate and every word is eligible.
     */
    private fun augmentPredictionsWithPossessives(
        predictions: MutableList<String>,
        scores: MutableList<Int>,
        languages: List<String>?
    ) {
        // Top-3 window, dedupe and scoring live in the pure companion core (pinned by
        // ContractionOverlayTest together with the swipe overlay's possessive splice).
        val additions = possessiveAdditions(predictions, scores, languages) {
            contractionManager.generatePossessive(it)
        }

        // Add possessives to the end of predictions list
        if (additions.isNotEmpty()) {
            for ((possessive, score) in additions) {
                predictions.add(possessive)
                scores.add(score)
            }

            if (BuildConfig.ENABLE_VERBOSE_LOGGING) {
                Log.d(TAG, "Added ${additions.size} possessive forms to predictions")
            }
        }
    }
}
