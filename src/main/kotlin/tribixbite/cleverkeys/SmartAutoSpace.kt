package tribixbite.cleverkeys

/** Pure spacing decisions shared by suggestion commits and punctuation key handling.
 * Current field-aware behavior: docs/specs/editor-spacing.md.
 * isSwallowEligible retains the legacy stamped-space predicate for existing callers/tests;
 * punctuationEdit verifies actual surrounding text and also normalizes manual plain spaces.
 */
object SmartAutoSpace {

    private val urlPrefix = Regex("""[A-Za-z][A-Za-z0-9+.-]*://\S*$""")

    private val wwwHost = Regex("""(?:^|[\s(\[<"'„«])www\.(?:[\p{L}\p{M}\p{N}-]+\.)*[\p{L}\p{M}\p{N}-]*\z""",
        RegexOption.IGNORE_CASE)

    /** Match the address being entered immediately before the caret. */
    fun continuesUrl(before: CharSequence?): Boolean {
        if (before == null) return false
        return (before.contains("://") && urlPrefix.containsMatchIn(before)) ||
            (before.contains("www.", ignoreCase = true) && wwwHost.containsMatchIn(before))
    }

    /** Characters that ALWAYS open a group — never valid as closers. */
    private val UNAMBIGUOUS_OPENERS = setOf('(', '[', '{', '“', '„', '‘', '«', '¿', '¡')

    /**
     * Closing punctuation that swallows a pending automatic trailing space.
     *
     * Straight double quote `"` is deliberately absent: it is ambiguous
     * (opening vs closing) and is disambiguated by the caller via quote-count
     * parity (KeyEventHandler.isClosingQuote). Straight apostrophe `'` IS
     * included: mid-word apostrophes (don't, it's) never reach the swallow
     * path (the char before the cursor is a letter, not the pending space),
     * so an apostrophe typed right after an auto-space is a possessive or
     * closing quote in virtually all real input (`kids ` + `'` → `kids'`).
     */
    private val CLOSING_PUNCTUATION =
        setOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '”', '’', '…', '\'')

    /**
     * Feature A: is [prevChar] (the char immediately before the insertion
     * point) opening punctuation that should suppress the leading auto-space?
     *
     * Straight quotes `"` and `'` are ambiguous. Disambiguation by the char
     * BEFORE the quote ([charBeforePrev]):
     * - start of field, whitespace, or another opener → opening quote
     *   (`He said "` + swipe → `He said "word`)
     * - anything else (letter/digit/closer) → possessive or closing quote —
     *   keep the space (`kids'` + swipe → `kids' toys`, `said."` → `said." Next`)
     */
    fun isOpeningPunctuation(prevChar: Char, charBeforePrev: Char?): Boolean {
        if (prevChar in UNAMBIGUOUS_OPENERS) return true
        if (prevChar == '"' || prevChar == '\'') {
            return charBeforePrev == null ||
                charBeforePrev.isWhitespace() ||
                charBeforePrev in UNAMBIGUOUS_OPENERS
        }
        return false
    }

    /**
     * Feature A: should a leading space be inserted before the committed word,
     * given the character(s) before the insertion point? (Pref gating —
     * auto_space_before_suggestion, #151 sync-suppressed fields — is applied
     * by the callers BEFORE consulting this.)
     */
    fun needsLeadingSpace(prevChar: Char, charBeforePrev: Char?): Boolean =
        !prevChar.isWhitespace() && !isOpeningPunctuation(prevChar, charBeforePrev)

    /** Feature B: closing punctuation that attaches to the previous word. */
    fun isClosingPunctuation(c: Char): Boolean = c in CLOSING_PUNCTUATION

    /**
     * Feature B: may the pending automatic trailing space be swallowed?
     *
     * Verify-at-use, never trust-the-flag (the expectingSelectionUpdate-style
     * trust-the-flag approach caused cross-app leaks before — see CLAUDE.md):
     * - [autoSpacePending]: the transient flag set when the auto-space was committed
     * - [actualPrevChar]: the char actually before the cursor RIGHT NOW — must be
     *   exactly ' ' (a plain space; tabs/newlines/manual edits are never eaten)
     * - [stampedPosition]/[actualPosition]: cursor position expected right after
     *   the auto-space commit vs the cursor position now. A mismatch means the
     *   user moved the cursor — the space before the new position is NOT ours.
     *   Unknown positions (-1, editors without ExtractedText support) degrade
     *   to the legacy flag+space check rather than breaking those editors.
     */
    fun isSwallowEligible(
        autoSpacePending: Boolean,
        stampedPosition: Int,
        actualPrevChar: Char?,
        actualPosition: Int
    ): Boolean {
        if (!autoSpacePending) return false
        if (actualPrevChar != ' ') return false
        // Position stamp check — only enforced when both sides are known
        return stampedPosition < 0 || actualPosition < 0 || actualPosition == stampedPosition
    }

    private val FORMATTING_CLOSERS = setOf('.', ',', ';', ':', '!', '?', '…', ')', ']', '}', '”', '»')
    fun isFormattingPunctuation(char: Char): Boolean = char in FORMATTING_CLOSERS || char == '"' || char == '\''

    /** A bounded edit around the caret; never removes tabs, newlines or indentation. */
    data class PunctuationEdit(val deleteBefore: Int, val text: String, val addedSpace: Boolean)

    fun punctuationEdit(char: Char, before: String?, after: String?,
        removeSpace: Boolean = true, followingSpace: Boolean = true): PunctuationEdit? {
        if (before == null || after == null) return null
        // Opening quotes/brackets and lexical apostrophes/hyphens remain literal.
        val closingQuote = char == '"' && before.count { it == '"' } % 2 == 1
        val closer = char in FORMATTING_CLOSERS || closingQuote
        if (!closer) return null
        val trimmed = before.trimEnd(' ')
        if (trimmed.isEmpty() || trimmed.last().isWhitespace()) return null
        val spaces = before.length - trimmed.length
        // A truncated run of spaces, or indentation after a newline, isn't ours to edit.
        if (spaces > 8) return null
        val token = trimmed.takeLastWhile { !it.isWhitespace() }
        if (char == '.' && (token.equals("www", ignoreCase = true) || continuesUrl(trimmed))) {
            return PunctuationEdit(if (removeSpace) spaces else 0, ".", false)
        }
        if (token.any { it in "@/\\_=\u0060" } || token.contains("://") ||
            ((char == ':' || char == '.') && token.lowercase() in setOf("http", "https", "ftp", "www"))) return null
        // Conservative numeric policy: decimal separators/time/version punctuation stay literal.
        if (char in setOf('.', ',', ':') && trimmed.last().isDigit()) return null
        if (trimmed.last() in UNAMBIGUOUS_OPENERS) return null
        val next = after.firstOrNull()
        val addSpace = followingSpace && (next == null || (!next.isWhitespace() &&
            !isClosingPunctuation(next) && next != '"' && next != '»'))
        return PunctuationEdit(if (removeSpace) spaces else 0, if (addSpace) "$char " else char.toString(), addSpace)
    }

    /** Verify a swipe replacement's actual suffix instead of assuming a trailing space. */
    fun committedWordDeleteCount(before: String?, word: String): Int? = when {
        word.isEmpty() || before == null -> null
        before.endsWith("$word ") -> word.length + 1
        before.endsWith(word) -> word.length
        else -> null
    }

    /** A number-ending period is a sentence boundary once a separator/next word is requested.
     * Keep an unfinished decimal literal; this never inserts or removes numeric punctuation.
     */
    fun numericPeriodStartsSentence(before: String?, after: String?, allowAdjacent: Boolean = false): Boolean {
        if (before == null || after == null) return false
        val trimmed = before.trimEnd()
        if (!allowAdjacent && trimmed.length == before.length) return false
        if (!trimmed.endsWith('.') || after.firstOrNull()?.isDigit() == true) return false
        val token = trimmed.dropLast(1).takeLastWhile { !it.isWhitespace() }
            .trimStart('(', '[', '{', '„', '“', '"', '«')
        return NUMERIC_SENTENCE_TOKEN.matches(token)
    }

    private val NUMERIC_SENTENCE_TOKEN = Regex("[+-]?[\\p{Nd}]+(?:[.,][\\p{Nd}]+)?")

    fun hasSeparatorAfter(after: Char?): Boolean =
        after != null && (after.isWhitespace() || isClosingPunctuation(after) || after == '"' || after == '»')

    /**
     * Trailing-space decision (#78/#82) — the outcome of committing a chosen
     * suggestion. This is the SINGLE source of truth for the trailing-space
     * branch that SuggestionHandler.onSuggestionSelected consumes.
     *
     * Note: the former Termux-app override was removed in #78 — Termux users who
     * want no trailing space disable [autoSpaceAfterEnabled] instead. Do NOT
     * re-add a termux branch here without re-adding it to SuggestionHandler.
     */
    enum class TrailingSpaceMode {
        /**
         * Branch 1: user turned off auto-space (#82) — applies to BOTH tap and swipe.
         * WP9 R-1 step 6: the swipe commit now runs through SuggestionHandler; the
         * production swipe behavior being preserved is InputCoordinator's, which
         * respected the pref for swipe auto-inserts. The earlier "tap only — swipe
         * bypasses it" semantic existed only on SH's legacy auto-insert entry, which
         * had no production callers.
         */
        NO_SPACE_USER_DISABLED,

        /** Branch 2: a space already follows the cursor (mid-sentence replacement). */
        NO_SPACE_MID_SENTENCE,

        /** Branch 3: normal — a trailing space is appended after the word. */
        TRAILING_SPACE
    }

    /**
     * Decide whether (and why) a trailing space is appended after a committed
     * suggestion. Mirrors — and is CALLED BY — SuggestionHandler's
     * `textToInsert` branch:
     *
     *   if (!auto_space_after)  → NO_SPACE_USER_DISABLED   (#82, tap AND swipe — step 6)
     *   else if (hasSpaceAfter) → NO_SPACE_MID_SENTENCE     (v1.2.6)
     *   else                    → TRAILING_SPACE           (normal/swipe)
     *
     * @param autoSpaceAfterEnabled config.auto_space_after_suggestion (#82 toggle)
     * @param isSwipeAutoInsert     true when the commit came from a swipe auto-insert
     *                              (no longer affects branch 1; retained for call-site
     *                              clarity and future branch needs)
     * @param hasSpaceAfter         true when the char after the cursor is whitespace
     */
    fun decideTrailingSpace(
        autoSpaceAfterEnabled: Boolean,
        isSwipeAutoInsert: Boolean,
        hasSpaceAfter: Boolean
    ): TrailingSpaceMode = when {
        !autoSpaceAfterEnabled -> TrailingSpaceMode.NO_SPACE_USER_DISABLED
        hasSpaceAfter -> TrailingSpaceMode.NO_SPACE_MID_SENTENCE
        else -> TrailingSpaceMode.TRAILING_SPACE
    }

    /**
     * Whether the commit actually added a trailing space (used to arm the
     * smart-punctuation "swallow" via markAutoSpacePending). Exactly the
     * complement of the two NO_SPACE modes — kept as a derived helper so the
     * `addedTrailingSpace` flag can never drift from [decideTrailingSpace].
     */
    fun addsTrailingSpace(
        autoSpaceAfterEnabled: Boolean,
        isSwipeAutoInsert: Boolean,
        hasSpaceAfter: Boolean
    ): Boolean =
        decideTrailingSpace(autoSpaceAfterEnabled, isSwipeAutoInsert, hasSpaceAfter) ==
            TrailingSpaceMode.TRAILING_SPACE
}

