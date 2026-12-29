# Cursor-Aware Predictions

## Polish review line v6.1

[Automatic correction](../../scripts/pl_tiny_context/V61.md) supersedes the
v6.0 tap sequence for confirmed edits. Tap an applied edit to restore the
original and suppress that occurrence. Tap it again to redo. Hold a word
to expose the alternatives and route a captured swipe or the first typed
letter to the same editor range. A drag must cancel the hold. A pending
suggestion can still be selected and accepted by a second tap.

Keep the five category modes separate from the on-space correction and
from the optional offline context switch in the spelling service. The
automatic path requires the visible line, automatic SI and a collapsed
end-of-field caret. Preserve the existing draft on initial attachment.
History is bounded and scoped to the current editor. Recompute unaffected
offsets for confirmed batches, clear invalid targets on overlapping edits
and block automatic reapplication of a rejected edit. Ghost punctuation
and the optional green continuation are never part of editor coordinates.

## Polish review line v6.0

The [Polish review line](../../scripts/pl_tiny_context/V60.md) can operate even
when a host editor does not request Android spelling spans. It needs a readable
editor snapshot, Polish suggestions and manual or automatic SI review.
The first tap holds one edit by offset in that snapshot. The host selection
stays intact. The second tap accepts the proposed change. Alternatives, the
first typed letter and a captured swipe can also replace a selected word.
For a typed letter the caret follows that letter. For the other choices the
original caret is remapped across the change. Compare the full text and
selection before submitting and confirm the result before offering undo.
Dismiss the target on pane switches. Discard late responses from the previous
selection, including asynchronous swipe retries. Preserve the existing
selected-word action for actual selections in the editor.

## Polish spelling actions v5.8

[Offline spelling and contextual review](../../scripts/pl_tiny_context/V58.md)
run in :pl_spell. The IME never maps the SGJP index or loads the LFG word-class
model. An opt-in in PolishSpellTestActivity enables context suggestions on
supported sentence requests. Single-word checks and strip actions do not run
context scoring. The typed-word preview continues to use the typing dictionary.

## Polish spelling actions v5.7.3

[Device checks and scope](../../scripts/pl_tiny_context/V573.md). When enabled,
PolishSpellStrip checks a single whole selected word after an idle period.
A collapsed selection never schedules an editor read for this feature. Only the word
crosses the private service boundary. The IME rejects stale replies by generation,
editor identity, cursor range and a bounded surrounding text comparison. The strip
uses independent action views, so the normal suggestion indices and swipe labels
are preserved. The replacement reuses ReviewEditor when a full snapshot is available.

TypedChoice metadata is independent of PolishSpellStrip. It keeps the proposed
space correction and the literal adjacent. The literal can be kept before space
or restored immediately after space. Both actions verify the editor bookmark.
A separate ExactAdd tap is required for a dictionary write.

## Overview

System for synchronizing prediction context with cursor position. When user moves cursor mid-word, the prediction system rebuilds state from InputConnection to enable accurate predictions and proper deletion of both prefix and suffix when selecting a suggestion.

## Key Files

| File | Class/Function | Purpose |
|------|----------------|---------|
| `src/main/kotlin/tribixbite/cleverkeys/PredictionContextTracker.kt` | `synchronizeWithCursor()` | Reads text around cursor, rebuilds prefix/suffix |
| `src/main/kotlin/tribixbite/cleverkeys/InputCoordinator.kt` | `onSuggestionSelected()` | Deletes both prefix AND suffix |
| `src/main/kotlin/tribixbite/cleverkeys/CleverKeysService.kt` | `onUpdateSelection()` | Triggers cursor sync on position change |

## Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                     onUpdateSelection()                      │
│  Fires when cursor position changes (tap, arrow, paste)     │
└─────────────────────────────────────────────────────────────┘
                            │
                            ▼ (100ms debounce)
┌─────────────────────────────────────────────────────────────┐
│              PredictionContextTracker.synchronizeWithCursor  │
│  1. getTextBeforeCursor(50)  →  extract prefix              │
│  2. getTextAfterCursor(50)   →  extract suffix              │
│  3. Store both normalized (for lookup) and raw (for delete) │
└─────────────────────────────────────────────────────────────┘
                            │
                            ▼
┌─────────────────────────────────────────────────────────────┐
│                     Swipe Predictions                        │
│  Uses the normalized prefix for lexicon lookup              │
└─────────────────────────────────────────────────────────────┘
                            │
                            ▼
┌─────────────────────────────────────────────────────────────┐
│               onSuggestionSelected(word)                     │
│  deleteSurroundingText(prefixLength, suffixLength)          │
│  commitText(selectedWord)                                   │
└─────────────────────────────────────────────────────────────┘
```

## Configuration

| Setting | Value | Description |
|---------|-------|-------------|
| `SYNC_DEBOUNCE_MS` | 100 | Delay before syncing after cursor move |
| Max text fetch | 50 chars | Characters fetched in each direction |

## Implementation Details

### Word Boundary Detection

```kotlin
private val WORD_BOUNDARIES = setOf(
    ' ', '\t', '\n', '\r',       // Whitespace
    '.', ',', ';', ':', '!', '?' // Sentence punctuation
)

fun isWordChar(char: Char, language: String, text: String, pos: Int): Boolean {
    if (char.isLetter()) return true
    if (char == '\'') {
        val before = text.getOrNull(pos - 1)
        val after = text.getOrNull(pos + 1)
        return before?.isLetter() == true && after?.isLetter() == true
    }
    return false
}
```

### Prefix/Suffix Extraction

```kotlin
fun synchronizeWithCursor(ic: InputConnection?, language: String) {
    ic ?: return
    if (!shouldSyncForInputType(editorInfo)) return
    if (isCJKLanguage(language)) return  // Skip for CJK scripts

    val beforeText = ic.getTextBeforeCursor(50, 0)?.toString() ?: ""
    val afterText = ic.getTextAfterCursor(50, 0)?.toString() ?: ""

    val (prefix, rawPrefix) = extractWordPrefix(beforeText, language)
    val (suffix, rawSuffix) = extractWordSuffix(afterText, language)

    currentWord.clear().append(prefix)
    currentWordSuffix.clear().append(suffix)
    rawPrefixForDeletion = rawPrefix
    rawSuffixForDeletion = rawSuffix
}
```

### Dual Deletion on Selection

```kotlin
fun onSuggestionSelected(word: String, ic: InputConnection) {
    val (prefixDelete, suffixDelete) = contextTracker.getCharsToDeleteForPrediction()

    if (prefixDelete > 0 || suffixDelete > 0) {
        contextTracker.expectingSelectionUpdate = true
        ic.deleteSurroundingText(prefixDelete, suffixDelete)
    }

    ic.commitText(word, 1)
}
```

### Accent Handling

Normalized matching for prediction lookup, raw character count for deletion:

```kotlin
val (normalizedPrefix, rawPrefix) = extractWordPrefix(beforeText, language)

// Use normalized for prediction
predictions = wordPredictor.predict(normalizedPrefix)

// Use raw for deletion (preserves actual char count)
ic.deleteSurroundingText(rawPrefix.length, rawSuffix.length)
```

## Cursor Sync Prediction Pipeline

When cursor sync fires, `InputCoordinator.triggerPredictionsForPrefix()` runs a full
prediction pipeline that mirrors `SuggestionHandler.updatePredictionsForCurrentWord()`:

1. **Predict**: `wordPredictor.predictWordsWithContext(prefix, contextWords)`
2. **Non-paired contractions**: `contractionManager.getNonPairedMapping(prefix)` (e.g., dont → don't)
3. **Paired contractions**: `contractionManager.getPairedContractions(prefix)` if prefix >= 3 chars
4. **Transform predictions**: Map all results through non-paired contraction mapping + I-word capitalization
5. **Merge & deduplicate**: Contraction words first, then filtered predictions
6. **Capitalize**: Apply sentence-start capitalization if raw prefix started uppercase
7. **exact_add**: Append `exact_add:$word` for non-dictionary words (if `config.show_exact_typed_word`)
8. **Post to SuggestionBar**: Via `Handler(Looper.getMainLooper()).post{}`

### Safety Mechanisms

- `ic ?: return` at the top of `synchronizeWithCursor()` — null InputConnection = early return
- `contextTracker.clearAll()` in `onFinishInputView()` — prevents cross-app text leaking
- `Handler.post()` instead of `View.post()` — detached views silently drop runnables
- SuggestionBar deduplication — skips re-render if new suggestions match existing ones

## Edge Cases

| Case | prefix | suffix | Behavior |
|------|--------|--------|----------|
| Cursor at end: `hello\|` | "hello" | "" | Normal predictions |
| Cursor mid-word: `hel\|lo` | "hel" | "lo" | Delete both on select |
| Cursor at start: `\|hello` | "" | "hello" | Clear predictions |
| After space: `hello \|` | "" | "" | Cursor-park next-word predictions (see below) |
| After emoji: `hi 👋 \|` | "" | "" | Reset prediction |
| Numbers: `test\|123` | "test" | "" | Numbers break word |
| Contraction: `don'\|t` | "don'" | "t" | Treated as single word |
| Short prefix: `t\|` | "t" | "" | Predictions but no paired contractions (< 3 chars) |
| Non-dict word: `xyzq\|` | "xyzq" | "" | Predictions + exact_add entry |
| App switch: new field | "" | "" | contextTracker.clearAll() resets state |

## Language Handling

| Language Type | Behavior |
|--------------|----------|
| Space-delimited (Latin) | Standard word boundary detection |
| CJK (Chinese, Japanese, Thai) | Skip cursor sync entirely |
| RTL (Arabic, Hebrew) | Normal - InputConnection is logical order |
| German compounds | Treated as single word |
| French elision (l'homme) | Single unit treatment |

## Cursor-Park Next-Word Predictions (2026-08-06)

When cursor sync resolves an EMPTY prefix (cursor parked after existing text with no
partial word under it), InputCoordinator's empty-prefix branch no longer just clears the
bar — it routes to `SuggestionHandler.handleCursorParkPrediction(editorInfo)`, which runs
the fully-gated next-word pipeline (`NextWordPredictor.shouldShow` — opt-in
`next_word_prediction_enabled`, master `on_device_learning_enabled`, incognito-field flag,
password/prompt/Termux guards). With the feature off (default) this degrades to the
original clear.

SCOPE (review L5, accepted): candidates derive from the SESSION's committed-word context
(`contextTracker`), not the editor text preceding the parked cursor — parking into text
typed in an earlier session usually shows nothing. See
`docs/specs/context-learning-and-next-word.md` for the full next-word system.

## Performance

- **Debouncing**: 100ms delay prevents rapid fire during drag selection
- **IPC Optimization**: Single call per direction, max 50 chars
- **State Caching**: Skip sync if position unchanged

## Current Polish trial overrides (2026-10-03)

The legacy pipeline description above is historical. Cursor prediction presentation is owned by SuggestionHandler, not a duplicate InputCoordinator pipeline. See [editor-prediction-integrity.md](editor-prediction-integrity.md) for the authoritative current behavior: revisions reject stale UI posts, all collapsed caret notifications trigger synchronization, pending own-edit acknowledgements do not swallow reads, and ExactAdd is a dictionary-only action for the full live token shown first in the bar. It does not delete or recommit editor text.

## Polish Hybrid display alternatives (v5.9)

The optional suggestion for an interior key uses only the current stroke and the
unmerged Polish pack. PolishSpelling builds a sorted array of path hashes and
frequency ordinals in the background. Every hit requires an exact folded-path
comparison. A more frequent reading wins for identical paths. Check at most one
neighbour substitution inside 5–12-letter, non-repeating paths, subject to a full
32-point distance comparison, ambiguity margin and custom-word guards. The offer
shares the existing shortPolishHint display slot. It does not change model scores,
the insertion or the personal gesture profile. The profile only observes endpoints.
The system spell checker and optional context model remain outside gesture decoding.

The diagnostic screen in :pl_spell requests a fresh session once after 5 seconds
only if disconnected. It invalidates stale callbacks and still stops waiting at
12 seconds. The editable sample only counts actual Android SuggestionSpan marks.
See [device checks and limitations](../../scripts/pl_tiny_context/V59.md).
