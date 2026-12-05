package tribixbite.cleverkeys

import android.content.res.Resources
import android.content.Context
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.ExtractedText
import android.view.inputmethod.ExtractedTextRequest
import com.google.common.truth.Truth.assertWithMessage
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.spyk
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.objenesis.ObjenesisStd
import tribixbite.cleverkeys.contextaware.BigramStore
import tribixbite.cleverkeys.contextaware.ContextModel
import tribixbite.cleverkeys.contextaware.TrigramStore
import tribixbite.cleverkeys.persist.InMemoryLearnedStorage
import tribixbite.cleverkeys.personalization.PersonalizationEngine
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Learn-funnel BOOKKEEPING (learning-system audit 2026-09-26, W1 / W2 / W5 / W7 / W8): the
 * learned stores must record what the user actually MEANT, not every string the IME briefly
 * put in the editor.
 *
 * # Harness
 *
 * Mock tier, but the parts that decide what gets learned are REAL:
 *  - [SuggestionHandler] — Objenesis-allocated, the production commit/undo/typing bodies
 *    (same allocation pattern as [SwipeAutocapCommitTest]);
 *  - [PredictionContextTracker] — real, so REPLACE / autocorrect tracking is stateful;
 *  - [WordPredictor] — Objenesis-allocated and seeded with a real [ContextModel] over real
 *    [BigramStore]/[TrigramStore] on [InMemoryLearnedStorage] (the substrate
 *    [OnDeviceLearningPrivacyTest] uses), so `addWordToContext` / `rollbackCommittedWord`
 *    run their production bodies and the assertions read real n-gram frequencies. It is
 *    wrapped in a `spyk` ONLY to answer dictionary-membership questions (the add-to-dictionary
 *    prompt), which would otherwise need a loaded dictionary;
 *  - the editor is a tiny fake [InputConnection] over a StringBuilder (cursor at the end).
 *
 * Seams that stay mocks: the personalization engine (recorded via `recordWordTyped`), the
 * selection-adaptation manager (recorded via `recordSelection`), the suggestion bar, the
 * contraction manager and the prediction executor.
 */
class LearningFunnelBookkeepingTest {

    private val objenesis = ObjenesisStd()
    private val scheduler = ScheduledThreadPoolExecutor(1)

    private lateinit var config: Config
    private lateinit var tracker: PredictionContextTracker
    private lateinit var bigramStore: BigramStore
    private lateinit var predictor: WordPredictor
    private lateinit var contractions: ContractionManager
    private lateinit var personalization: PersonalizationEngine
    private lateinit var adaptation: UserAdaptationManager
    private lateinit var coordinator: PredictionCoordinator
    private lateinit var dictionary: DictionaryManager
    private lateinit var bar: SuggestionBar
    private lateinit var inputCoordinator: InputCoordinator
    private lateinit var resources: Resources
    private lateinit var handler: SuggestionHandler

    /** The fake editor's content; the cursor is always at the end. */
    private val editor = StringBuilder()
    private lateinit var ic: InputConnection

    /** Words the handler last pushed to the bar; `getTopSuggestion` answers from it. */
    private var barWords: List<String> = emptyList()

    @Before
    fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.d(any(), any<String>(), any()) } returns 0
        every { Log.i(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>(), any()) } returns 0

        // Config's prefs are @JvmField, so a relaxed mock stores real values here.
        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.primary_language = "en"
        config.on_device_learning_enabled = true
        config.context_aware_predictions_enabled = true
        config.personalized_learning_enabled = true
        config.word_prediction_enabled = true
        config.auto_space_after_suggestion = true
        config.auto_space_before_suggestion = true
        config.autocapitalize_i_words = true
        config.autocapitalisation = false
        config.autocorrect_enabled = false
        config.swipe_final_autocorrect_enabled = false
        config.next_word_prediction_enabled = false
        config.swipe_context_rescoring = false
        config.swipe_on_password_fields = false
        config.backspace_undo_swipe = true
        config.backspace_undo_autocorrect = true
        every { Config.globalConfig() } returns config

        tracker = PredictionContextTracker()

        bigramStore = BigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        val trigramStore = TrigramStore(InMemoryLearnedStorage(), 60_000, 120_000, scheduler)
        personalization = mockk(relaxed = true)
        val real = objenesis.newInstance(WordPredictor::class.java)
        real.setField("recentWords", mutableListOf<String>())
        real.setField("config", config)
        real.setField("contextModel", ContextModel(bigramStore, trigramStore, "en"))
        real.setField("personalizationEngine", personalization)
        real.setField("userWordOriginalCase", ConcurrentHashMap<String, String>())
        real.setField("languageDetector", null)
        real.setField("multiLanguageManager", null)
        predictor = spyk(real)
        every { predictor.isInDictionary(any()) } returns true
        every { predictor.isInDictionary(any(), any()) } returns true
        every { predictor.isWordDisabled(any()) } returns false
        every { predictor.reset() } just runs

        adaptation = mockk(relaxed = true)
        dictionary = mockk<DictionaryManager>(relaxed = true)
        every { dictionary.getCurrentLanguage() } returns "en"
        every { dictionary.getStructuredCompletions(any()) } returns emptyList()
        coordinator = mockk(relaxed = true)
        every { coordinator.getWordPredictor() } returns predictor
        every { coordinator.getAdaptationManager() } returns adaptation
        every { coordinator.getDictionaryManager() } returns dictionary

        barWords = emptyList()
        bar = mockk(relaxed = true)
        every { bar.getMetaForSuggestion(any()) } returns null
        every { bar.setSuggestionsWithScores(any(), any(), any()) } answers {
            barWords = firstArg<List<String>>().toList()
        }
        every { bar.getTopSuggestion() } answers { barWords.firstOrNull() }

        inputCoordinator = mockk(relaxed = true)
        every { inputCoordinator.getCurrentSwipeData() } returns null
        resources = mockk(relaxed = true)

        editor.setLength(0)
        ic = mockk(relaxed = true)
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            val n = firstArg<Int>()
            editor.substring(maxOf(0, editor.length - n))
        }
        every { ic.getTextAfterCursor(any(), any()) } returns ""
        every { ic.commitText(any(), any()) } answers {
            editor.append(firstArg<CharSequence>())
            true
        }
        every { ic.deleteSurroundingText(any(), any()) } answers {
            val before = firstArg<Int>()
            editor.setLength(maxOf(0, editor.length - before))
            true
        }
        every { ic.getCursorCapsMode(any()) } returns 0

        contractions = mockk<ContractionManager>(relaxed = true)
        every { contractions.isKnownContraction(any()) } returns false
        every { contractions.isContractionKey(any()) } returns false
        every { contractions.generatePossessive(any()) } returns null

        handler = objenesis.newInstance(SuggestionHandler::class.java)
        handler.setField("contextTracker", tracker)
        handler.setField("predictionCoordinator", coordinator)
        handler.setField("suggestionBar", bar)
        handler.setField("config", config)
        handler.setField("contractionManager", contractions)
        handler.setField("keyeventhandler", mockk<KeyEventHandler>(relaxed = true))
        handler.setField("predictionTasks", mockk<PredictionTaskRunner>(relaxed = true))
        // Objenesis leaves booleans false; production's default for an ordinary field is true.
        handler.setField("fieldAllowsPersonalizedLearning", true)
    }

    @After
    fun teardown() {
        scheduler.shutdownNow()
        scheduler.awaitTermination(2, TimeUnit.SECONDS)
        unmockkAll()
    }

    @Test fun startingTheNextTypedWordResetsTheStripWithoutResettingEachLetter() {
        config.edit_behavior = EditBehaviorOptions(resetSuggestionsOnDelete = false)
        type("olej")
        verify(exactly = 1) { bar.resetScrollPosition() }
        type(" ")
        type("mleko")
        verify(exactly = 3) { bar.resetScrollPosition() }
    }

    @Test fun eachNewSwipeResetsTheStripEvenWhenTheCandidateSlateRepeats() {
        swipe("olej", "Olek")
        swipe("olej", "Olek")
        verify(exactly = 2) { bar.resetScrollPosition() }
    }

    @Test fun aTypedWordAfterASwipeResetsTheStripAndEnterEndsTheWord() {
        swipe("olej", "Olek")
        type("mleko")
        verify(exactly = 2) { bar.resetScrollPosition() }
        handler.onEditorWordBoundary(ic)
        verify(exactly = 3) { bar.resetScrollPosition() }
    }

    @Test fun explicitWholeEmailAddKeepsTextAndSpaceAndSurvivesCursorSync() {
        val field = attachAutocorrectEditor()
        val word = "przykład.ten@gmail.com"
        every { predictor.isInDictionary(word, false) } returns false
        type(word + " ", field)
        assertWithMessage("whole email add offered").that(barWords).containsExactly(Suggestion.ExactAdd(word).wire)
        tracker.synchronizeWithCursor(ic, "en", field)
        handler.handleCursorParkPrediction(field, ic)
        assertWithMessage("idle sync retains whole offer").that(barWords).containsExactly(Suggestion.ExactAdd(word).wire)
        tap(Suggestion.ExactAdd(word).wire, field)
        verify(exactly = 1) { dictionary.addUserWord(word) }
        verify(exactly = 0) { dictionary.addUserWord("com") }
        assertWithMessage("add never rewrites email or space").that(editor.toString()).isEqualTo(word + " ")
    }

    @Test fun hyphenatedWordIsExplicitlyOfferedWholeBeforeCompletion() {
        val field = attachAutocorrectEditor()
        val word = "czarno-biały"
        every { predictor.isInDictionary(word, false) } returns false
        type(word, field)
        assertWithMessage("hyphenated full entry").that(barWords).containsExactly(Suggestion.ExactAdd(word).wire)
        handler.handleCursorSyncPrediction()
        tap(Suggestion.ExactAdd(word).wire, field)
        verify(exactly = 1) { dictionary.addUserWord(word) }
        assertWithMessage("typed joiner preserved").that(editor.toString()).isEqualTo(word)
    }

    @Test fun changedEmailOrEditorRejectsStaleWholeEntryAdd() {
        val field = attachAutocorrectEditor()
        val word = "przykład.ten@gmail.com"
        every { predictor.isInDictionary(word, false) } returns false
        type(word, field)
        editor.setLength(0); editor.append("inny@host.pl")
        tap(Suggestion.ExactAdd(word).wire, field)
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        editor.setLength(0); editor.append(word)
        handler.handleCursorSyncPrediction()
        val other = textField()
        handler.liveEditorProvider = { ic to other }
        tap(Suggestion.ExactAdd(word).wire, other)
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        assertWithMessage("stale add never deletes text").that(editor.toString()).isEqualTo(word)
    }

    @Test fun savedWholeEntriesDoNotGetAnotherAddOffer() {
        val field = attachAutocorrectEditor()
        val word = "czarno-biały"
        every { predictor.isInDictionary(word, false) } returns false
        every { dictionary.isUserWordIgnoringCase(word) } returns true
        type(word, field)
        assertWithMessage("known explicit entry not offered").that(barWords).doesNotContain(Suggestion.ExactAdd(word).wire)
    }

    /** Real indexed entries and editor selection/replacement; ordinary executor remains a seam. */
    private fun completionEditor(vararg entries: String): EditorInfo {
        val field = attachAutocorrectEditor()
        val index = PersonalDictionaryCompletion(entries.toList())
        every { dictionary.getStructuredCompletions(any()) } answers { index.matches(firstArg()) }
        var range: Pair<Int, Int>? = null
        every { ic.setSelection(any(), any()) } answers {
            range = firstArg<Int>() to secondArg<Int>()
            true
        }
        every { ic.commitText(any(), any()) } answers {
            val text = firstArg<CharSequence>().toString()
            range?.let { editor.replace(it.first, it.second, text) } ?: editor.append(text)
            range = null
            true
        }
        return field
    }

    @Test fun savedEmailLeadsFromFirstLetterAndTapReplacesPrefixLiterally() {
        val word = "jan.kowalski@Example.com"
        val field = completionEditor(word)
        type("j", field)
        assertWithMessage("explicit address reachable immediately").that(barWords).containsExactly(word)
        type("an", field)
        tap(word, field)
        assertWithMessage("literal saved spelling and normal spacing").that(editor.toString()).isEqualTo(word + " ")
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        verify(exactly = 0) { personalization.recordWordTyped(word, any()) }
    }

    @Test fun addressCompletesAcrossDotAtAndDigitsInEmailFieldWithConfiguredSeparator() {
        config.auto_space_after_suggestion = true
        val word = "jan2.kowalski@Example.com"
        val field = completionEditor(word).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS
        }
        type("jan2.kowalski@E", field)
        assertWithMessage("full address not a domain fragment").that(barWords).containsExactly(word)
        tap(word, field)
        assertWithMessage("preserve the complete saved address and append the configured separator")
            .that(editor.toString()).isEqualTo(word + " ")
        verify(exactly = 0) { personalization.recordWordTyped(any(), any()) }
    }

    @Test fun hyphenatedCompletionSurvivesCursorSyncAndBackspace() {
        val word = "czarno-biały"
        val field = completionEditor(word)
        type("czarno-b", field)
        handler.handleCursorSyncPrediction()
        assertWithMessage("joiner sync retains whole completion").that(barWords).containsExactly(word)
        editor.setLength(editor.length - 1)
        handler.handleBackspace()
        assertWithMessage("BS rereads whole literal prefix").that(barWords).containsExactly(word)
        tap(word, field)
        assertWithMessage("no duplicated stem").that(editor.toString()).isEqualTo(word + " ")
    }

    @Test fun middleAddressCompletionReplacesEntireTokenAndPreservesSurroundingText() {
        val word = "jan.kowalski@example.com"
        val field = completionEditor(word)
        editor.append("tekst jan.ko|walski@example.com dalej".replace("|", ""))
        val cursor = "tekst jan.ko".length
        every { ic.getTextBeforeCursor(any(), any()) } answers {
            editor.substring(maxOf(0, cursor - firstArg<Int>()), cursor)
        }
        every { ic.getTextAfterCursor(any(), any()) } answers {
            editor.substring(cursor).take(firstArg<Int>())
        }
        every { ic.getExtractedText(any(), any()) } answers {
            objenesis.newInstance(ExtractedText::class.java).apply {
                startOffset = 0; selectionStart = cursor; selectionEnd = cursor
            }
        }
        handler.handleCursorSyncPrediction()
        tap(word, field)
        assertWithMessage("both token halves replaced, surrounding space kept").that(editor.toString())
            .isEqualTo("tekst $word dalej")
    }

    @Test fun staleRemovedOrDisabledPersonalCompletionCannotMutateEditor() {
        val word = "jan.kowalski@example.com"
        val field = completionEditor(word)
        type("jan", field)
        every { dictionary.getStructuredCompletions(any()) } returns emptyList()
        tap(word, field)
        assertWithMessage("removed entry not committed").that(editor.toString()).isEqualTo("jan")
        every { dictionary.getStructuredCompletions(any()) } returns listOf(word)
        handler.handleCursorSyncPrediction()
        every { predictor.isWordDisabled(word) } returns true
        tap(word, field)
        assertWithMessage("disabled entry not committed").that(editor.toString()).isEqualTo("jan")
        every { predictor.isWordDisabled(word) } returns false
        handler.handleCursorSyncPrediction()
        handler.liveEditorProvider = { ic to textField() }
        tap(word, field)
        assertWithMessage("switched editor rejects old completion").that(editor.toString()).isEqualTo("jan")
    }

    @Test fun privateFieldAndSelectionSuppressPersonalCompletions() {
        val word = "jan.kowalski@example.com"
        val field = completionEditor(word).apply { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        type("jan", field)
        assertWithMessage("private field hides personal address").that(barWords).doesNotContain(word)
        field.imeOptions = 0
        every { ic.getSelectedText(0) } returns "jan"
        handler.handleCursorSyncPrediction()
        assertWithMessage("selected editor text is not a completion prefix").that(barWords).doesNotContain(word)
    }

    @Test fun refusedPersonalCompletionCommitKeepsPrefixInsteadOfDeletingIt() {
        val word = "jan.kowalski@example.com"
        val field = completionEditor(word)
        type("jan", field)
        every { ic.commitText(any(), any()) } returns false
        tap(word, field)
        assertWithMessage("refused atomic replacement preserves text").that(editor.toString()).isEqualTo("jan")
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
    }

    @Test fun queuedProseResultsRetainPersonalCompletionAheadOfOrdinaryWords() {
        val word = "jan.kowalski@example.com"
        val field = completionEditor(word)
        val posts = startupUi()
        every { predictor.predictWordsWithContext("j", any()) } returns
            WordPredictor.PredictionResult(listOf("jest", "jaki"), listOf(200, 100))
        every { contractions.getNonPairedMapping(any()) } returns null
        every { contractions.getPairedContractions(any()) } returns emptyList()
        type("j", field)
        while (posts.isNotEmpty()) posts.removeAt(0).run()
        assertWithMessage("personal entry remains first, prose options retained").that(barWords)
            .containsExactly(word, "jest", "jaki").inOrder()
        verify { bar.setSuggestionsWithScores(listOf(word, "jest", "jaki"), listOf(0, 200, 100), any()) }
        assertWithMessage("ranking does not edit text").that(editor.toString()).isEqualTo("j")
    }

    private fun startupUi(): MutableList<Runnable> {
        val posts = mutableListOf<Runnable>()
        val main = mockk<android.os.Handler>(relaxed = true)
        every { main.post(any()) } answers { posts.add(firstArg()); true }
        handler.setField("mainHandler", main)
        val tasks = mockk<PredictionTaskRunner>(relaxed = true)
        every { tasks.cancelAndSubmit(any()) } answers { firstArg<Runnable>().run() }
        handler.setField("predictionTasks", tasks)
        every { predictor.getStartupWords(any(), any()) } returns listOf("tak", "dzięki", "cześć")
        return posts
    }

    @Test fun startupWordsSurviveInitialParkAndAppendOnTap() {
        val field = attachAutocorrectEditor()
        val posts = startupUi()
        handler.startStartupWords(ic, field)
        handler.handleCursorParkPrediction(field, ic)
        while (posts.isNotEmpty()) posts.removeAt(0).run()
        assertWithMessage("startup top words").that(barWords).containsExactly("tak", "dzięki", "cześć").inOrder()
        tap("tak", field)
        assertWithMessage("startup word appends").that(editor.toString()).isEqualTo("tak ")
        assertWithMessage("tagged as next word").that(tracker.getLastCommitSource()).isEqualTo(PredictionSource.NEXT_WORD)
    }

    @Test fun aQueuedStartupResultCannotOverwriteFirstTypedWord() {
        val field = attachAutocorrectEditor()
        val posts = startupUi()
        // The inline task seam also runs typing prediction. Its dictionary/Android
        // Trace implementation is outside this editor-lifecycle test; keep the
        // real handler's prefix publish, but supply the predictor's result here.
        every { predictor.predictWordsWithContext("g", any()) } returns
            WordPredictor.PredictionResult(listOf("grzeje"), listOf(200))
        // Relaxed nullable String mocks answer ""; neither prefix nor candidate
        // has a contraction here, so explicitly supply the real no-mapping result.
        every { contractions.getNonPairedMapping("g") } returns null
        every { contractions.getNonPairedMapping("grzeje") } returns null
        every { contractions.getPairedContractions("g") } returns emptyList()
        handler.startStartupWords(ic, field)
        posts.removeAt(0).run() // Result is now queued on main.
        type("g", field)
        while (posts.isNotEmpty()) posts.removeAt(0).run()
        assertWithMessage("typing result replaces startup words").that(barWords).containsExactly("grzeje")
        verify(exactly = 1) { predictor.predictWordsWithContext("g", any()) }
        assertWithMessage("typed word intact").that(editor.toString()).isEqualTo("g")
    }

    @Test fun aQueuedStartupResultCannotCrossToAnotherEditor() {
        val field = attachAutocorrectEditor()
        val posts = startupUi()
        handler.startStartupWords(ic, field)
        posts.removeAt(0).run()
        handler.liveEditorProvider = { ic to textField() }
        while (posts.isNotEmpty()) posts.removeAt(0).run()
        assertWithMessage("different editor blocks stale words").that(barWords).isEmpty()
    }

    @Test fun privateStartupPassesClosedPersonalReadGateAndPasswordsDoNotQuery() {
        val field = attachAutocorrectEditor().apply { imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING }
        val posts = startupUi()
        handler.startStartupWords(ic, field)
        while (posts.isNotEmpty()) posts.removeAt(0).run()
        verify(exactly = 1) { predictor.getStartupWords(3, false) }
        field.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        handler.startStartupWords(ic, field)
        while (posts.isNotEmpty()) posts.removeAt(0).run()
        verify(exactly = 1) { predictor.getStartupWords(any(), any()) }
    }

    @Test fun startupBackendRanksActualCountsAndActiveLexiconOnly() {
        predictor.setField("dictionary", java.util.concurrent.atomic.AtomicReference(mutableMapOf("tak" to 100, "boston" to 1, "nie" to 90)))
        predictor.setField("customAndUserWords", emptySet<String>())
        predictor.setField("userWordOriginalCase", ConcurrentHashMap(mapOf("boston" to "Boston")))
        every { personalization.getTopWords(any()) } returns listOf(
            tribixbite.cleverkeys.personalization.UserWordUsage("tak", 2, 0),
            tribixbite.cleverkeys.personalization.UserWordUsage("boston", 10, 0),
            tribixbite.cleverkeys.personalization.UserWordUsage("foreign", 100, 0))
        assertWithMessage("counts then dictionary fallback").that(predictor.getStartupWords(3, true)).containsExactly("Boston", "tak", "nie").inOrder()
    }

    @Test fun startupBackendDoesNotReadUsageWithLearningOffOrPrivateField() {
        predictor.setField("dictionary", java.util.concurrent.atomic.AtomicReference(mutableMapOf("tak" to 100)))
        predictor.setField("customAndUserWords", emptySet<String>())
        config.on_device_learning_enabled = false
        assertWithMessage("static fallback with master off").that(predictor.getStartupWords(3, true)).containsExactly("tak")
        config.on_device_learning_enabled = true
        assertWithMessage("static fallback in private field").that(predictor.getStartupWords(3, false)).containsExactly("tak")
        config.personalized_learning_enabled = false
        predictor.getStartupWords(3, true)
        verify(exactly = 0) { personalization.getTopWords(any()) }
    }

    // ------------------------------------------------------------------ fixtures

    private fun textField(): EditorInfo = objenesis.newInstance(EditorInfo::class.java).apply {
        packageName = "com.example.notes"
        inputType = InputType.TYPE_CLASS_TEXT
    }

    private fun passwordField(): EditorInfo = objenesis.newInstance(EditorInfo::class.java).apply {
        packageName = "com.example.bank"
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
    }

    /** Production order: KeyEventHandler commits the char, THEN reports it as typed. */
    private fun type(text: String, field: EditorInfo = textField()) {
        for (c in text) {
            editor.append(c)
            handler.handleRegularTyping(c.toString(), ic, field)
        }
    }

    /**
     * Like [type], but lets the 100 ms cursor-sync debounce elapse after every key, the way
     * typing slower than ~10 keys/s behaves on a device: InputCoordinator re-reads the word at
     * the cursor from the editor and routes to the sync (word) or park (no word) entry.
     */
    private fun typeWithCursorSync(text: String) {
        for (c in text) {
            editor.append(c)
            handler.handleRegularTyping(c.toString(), ic, textField())
            tracker.synchronizeWithCursor(ic, "en", textField())
            if (tracker.getCurrentWord().isNotEmpty()) {
                handler.handleCursorSyncPrediction()
            } else {
                handler.handleCursorParkPrediction(textField(), ic)
            }
        }
    }

    /** Swipe decode → auto-insert of the top candidate (InputCoordinator sets the swipe flag). */
    private fun swipe(vararg slate: String, field: EditorInfo = textField()) {
        tracker.setWasLastInputSwipe(true)
        handler.handleSwipePredictionResults(
            slate.toList(), slate.indices.map { 100 - it }, ic, field, resources,
            false, false, inputCoordinator
        )
    }

    /** A bar tap (SuggestionBridge passes isManualSelection = true). */
    private fun tap(word: String, field: EditorInfo = textField()) {
        handler.onSuggestionSelected(word, ic, field, resources, isManualSelection = true)
    }

    /** Learned bigram frequency of (w1 → w2) in the real store; 0 when absent. */
    private fun bigram(w1: String, w2: String): Int =
        bigramStore.getAllBigrams("en", w1).firstOrNull { it.word2 == w2 }?.frequency ?: 0

    private fun learnWindow(): List<String> = predictor.getRecentWords()

    private fun attachAutocorrectEditor(): EditorInfo {
        val field = textField()
        handler.liveEditorProvider = { ic to field }
        handler.setField("herbertExtractionRequest", mockk<ExtractedTextRequest>(relaxed = true))
        every { ic.getExtractedText(any(), any()) } answers {
            objenesis.newInstance(ExtractedText::class.java).apply {
                startOffset = 0
                selectionStart = editor.length
                selectionEnd = editor.length
            }
        }
        every { ic.getSelectedText(0) } returns null
        config.show_exact_typed_word = true
        every { predictor.isInDictionary("grzeje", false) } returns false
        val context = mockk<Context>(relaxed = true)
        every { context.getString(any(), *anyVararg()) } returns "Added"
        handler.setField("context", context)
        return field
    }

    @Test fun typedCorrectionSurvivesItsCursorAcknowledgementButNotAChangeOfEditor() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect(any()) } answers { firstArg() }
        every { predictor.autoCorrect("grzeje") } returns "grzeją"
        type("grzeje ", field)
        assertWithMessage("correction was committed").that(editor.toString()).isEqualTo("grzeją ")
        assertWithMessage("immediate BS exception").that(handler.canUndoTypedAutocorrect(ic, field)).isTrue()
        tracker.synchronizeWithCursor(ic, "en", field)
        handler.handleCursorParkPrediction(field, ic)
        assertWithMessage("editor acknowledgement is harmless").that(handler.canUndoTypedAutocorrect(ic, field)).isTrue()
        assertWithMessage("same word in another field cannot be undone")
            .that(handler.canUndoTypedAutocorrect(ic, textField())).isFalse()
        editor.append("x")
        handler.onEditorCursorChanged()
        editor.setLength(editor.length - 1)
        assertWithMessage("changed text permanently disarms the bookmark")
            .that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
    }

    private fun tapBackspace(field: EditorInfo) {
        val receiver = mockk<KeyEventHandler.IReceiver>(relaxed = true)
        every { receiver.getCurrentInputConnection() } returns ic
        every { receiver.getCurrentEditorInfo() } returns field
        every { receiver.getLastAutoInsertedWord() } answers { tracker.getLastAutoInsertedWord() }
        every { receiver.getLastAutocorrectOriginalWord() } answers { tracker.getLastAutocorrectOriginalWord() }
        val request = KeyEventHandler::class.java.getDeclaredField("moveCursorReq").apply { isAccessible = true }
        request.set(null, mockk<ExtractedTextRequest>(relaxed = true))
        try {
            KeyEventHandler(receiver).apply { learningHooks = handler }
                .key_up(KeyValue.getKeyByName("backspace"), Pointers.Modifiers.EMPTY, false)
        } finally { request.set(null, null) }
    }

    @Test fun backspaceRestoresUnknownWordWithPartialEditorQueries() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzejemy"
        editor.append("fix ")
        var range: Pair<Int, Int>? = null
        every { ic.setSelection(any(), any()) } answers { range = firstArg<Int>() to secondArg<Int>(); true }
        every { ic.getExtractedText(any(), any()) } answers {
            if (editor.toString() == "fix grzeje ") null else objenesis.newInstance(ExtractedText::class.java).apply {
                startOffset = 4
                text = editor.substring(4)
                selectionStart = (range?.first ?: editor.length) - startOffset
                selectionEnd = (range?.second ?: editor.length) - startOffset
            }
        }
        every { ic.commitText(any(), any()) } answers {
            val replacement = firstArg<CharSequence>().toString()
            range?.let { editor.replace(it.first, it.second, replacement) } ?: editor.append(replacement)
            range = null
            true
        }
        type("grzeje ", field)
        assertWithMessage("replacement happened").that(editor.toString()).isEqualTo("fix grzejemy ")
        tapBackspace(field)
        assertWithMessage("exact original spelling restored").that(editor.toString()).isEqualTo("fix grzeje ")
    }

    @Test fun unavailableCursorAfterCorrectionLeavesTheCommittedWordIntact() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzejemy"
        every { ic.getExtractedText(any(), any()) } throws IllegalStateException("cursor unavailable")
        type("grzeje ", field)
        assertWithMessage("correction was committed once").that(editor.toString()).isEqualTo("grzejemy ")
        assertWithMessage("undo requires a verified position").that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
    }

    @Test fun delayedSpaceCaretStillAllowsUndoOfShorterCorrection() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("ggfdd") } returns "grze"
        every { ic.getExtractedText(any(), any()) } answers {
            objenesis.newInstance(ExtractedText::class.java).apply {
                val caret = if (editor.toString() == "ggfdd ") 5 else editor.length
                selectionStart = caret
                selectionEnd = caret
            }
        }
        every { ic.replaceText(0, 5, "ggfdd ", 1, null) } answers {
            editor.replace(0, 5, "ggfdd ")
            true
        }
        type("ggfdd ", field)
        assertWithMessage("shorter correction committed").that(editor.toString()).isEqualTo("grze ")
        handler.handleCursorParkPrediction(field, ic)
        // android.jar reports SDK 0 in mock tests. Exercise the Android 15 dispatch.
        val sdk = android.os.Build.VERSION::class.java.getField("SDK_INT")
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val fieldClass = java.lang.reflect.Field::class.java
        val base = unsafeClass.getMethod("staticFieldBase", fieldClass).invoke(unsafe, sdk)
        val offset = unsafeClass.getMethod("staticFieldOffset", fieldClass).invoke(unsafe, sdk)
        val putInt = unsafeClass.getMethod("putInt", Any::class.java, Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType)
        val previous = android.os.Build.VERSION.SDK_INT
        try {
            putInt.invoke(unsafe, base, offset, 35)
            assertWithMessage("fixture simulates Android 15").that(android.os.Build.VERSION.SDK_INT).isEqualTo(35)
            tapBackspace(field)
        } finally {
            putInt.invoke(unsafe, base, offset, previous)
        }
        verify(exactly = 1) { ic.replaceText(0, 5, "ggfdd ", 1, null) }
        verify(exactly = 0) { ic.setSelection(any(), any()) }
        assertWithMessage("one tap restores the typed word").that(editor.toString()).isEqualTo("ggfdd ")
    }

    @Test fun ordinaryFieldBackspaceRestoresCorrectionAndSpaceAfterPredictionStateReset() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzejemy"
        editor.append("fix ")
        var range: Pair<Int, Int>? = null
        every { ic.setSelection(any(), any()) } answers { range = firstArg<Int>() to secondArg<Int>(); true }
        every { ic.getSelectedText(0) } answers { range?.let { editor.substring(it.first, it.second) } }
        every { ic.commitText(any(), any()) } answers {
            val replacement = firstArg<CharSequence>().toString()
            range?.let { editor.replace(it.first, it.second, replacement) } ?: editor.append(replacement)
            range = null
            true
        }
        type("grzeje ", field)
        assertWithMessage("different-length correction after preceding text")
            .that(editor.toString()).isEqualTo("fix grzejemy ")
        tracker.synchronizeWithCursor(ic, "en", field)
        tracker.clearAutocorrectTracking()
        tracker.clearLastAutoInsertedWord()
        tracker.setLastCommitSource(PredictionSource.UNKNOWN)
        // No handler park callback has rebuilt the tracker before this actual BS tap.
        tapBackspace(field)
        assertWithMessage("first BS restores whole original and keeps exactly one space")
            .that(editor.toString()).isEqualTo("fix grzeje ")
        assertWithMessage("restoration is single-use").that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
        val chip = Suggestion.ExactAdd("grzeje").wire
        assertWithMessage("unknown original remains available to add").that(barWords).containsExactly(chip)
        tracker.synchronizeWithCursor(ic, "en", field)
        handler.handleCursorParkPrediction(field, ic)
        tap(chip, field)
        verify(exactly = 1) { dictionary.addUserWord("grzeje") }
        assertWithMessage("adding never removes text or its space")
            .that(editor.toString()).isEqualTo("fix grzeje ")
    }

    @Test fun predictionStateResetCannotResurrectCorrectionAfterFurtherTyping() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzeją"
        type("grzeje ", field)
        type("x", field)
        editor.setLength(editor.length - 1)
        tracker.clearLastAutoInsertedWord()
        tracker.clearAutocorrectTracking()
        tracker.setLastCommitSource(PredictionSource.UNKNOWN)
        assertWithMessage("same suffix after deleting a new letter is not immediate undo")
            .that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
        assertWithMessage("rejected bookmark does not reseed original")
            .that(tracker.getLastAutocorrectOriginalWord()).isNull()
    }

    @Test fun resetPredictionStateCannotUndoInAnotherFieldOrAtAnotherCaret() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzeją"
        type("grzeje ", field)
        tracker.clearLastAutoInsertedWord()
        tracker.clearAutocorrectTracking()
        tracker.setLastCommitSource(PredictionSource.UNKNOWN)
        assertWithMessage("other field is still rejected").that(handler.canUndoTypedAutocorrect(ic, textField())).isFalse()
        every { ic.getExtractedText(any(), any()) } answers {
            objenesis.newInstance(ExtractedText::class.java).apply {
                startOffset = 0; selectionStart = 1; selectionEnd = 1
            }
        }
        handler.onEditorCursorChanged()
        assertWithMessage("moved caret stays rejected after prediction reset")
            .that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
        assertWithMessage("rejected bookmark never reseeds replacement")
            .that(tracker.getLastAutoInsertedWord()).isNull()
    }

    @Test fun searchEditorDroppingCorrectionSpaceStillAllowsImmediateBackspaceUndoAndAdd() {
        val field = attachAutocorrectEditor().apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzeją"
        var range: Pair<Int, Int>? = null
        every { ic.setSelection(any(), any()) } answers { range = firstArg<Int>() to secondArg<Int>(); true }
        every { ic.getSelectedText(0) } answers { range?.let { editor.substring(it.first, it.second) } }
        every { ic.commitText(any(), any()) } answers {
            val replacement = firstArg<CharSequence>().toString().removeSuffix(" ")
            range?.let { editor.replace(it.first, it.second, replacement) } ?: editor.append(replacement)
            range = null
            true
        }
        type("grzeje ", field)
        assertWithMessage("editor dropped correction space").that(editor.toString()).isEqualTo("grzeją")
        handler.onEditorCursorChanged()
        tracker.clearAutocorrectTracking()
        tracker.clearLastAutoInsertedWord()
        handler.handleCursorParkPrediction(field, ic)
        assertWithMessage("space-free bookmark survived cursor acknowledgement")
            .that(handler.canUndoTypedAutocorrect(ic, field)).isTrue()
        val receiver = mockk<KeyEventHandler.IReceiver>(relaxed = true)
        every { receiver.getCurrentInputConnection() } returns ic
        every { receiver.getCurrentEditorInfo() } returns field
        every { receiver.getLastAutoInsertedWord() } answers { tracker.getLastAutoInsertedWord() }
        every { receiver.getLastAutocorrectOriginalWord() } answers { tracker.getLastAutocorrectOriginalWord() }
        val request = KeyEventHandler::class.java.getDeclaredField("moveCursorReq").apply { isAccessible = true }
        request.set(null, mockk<ExtractedTextRequest>(relaxed = true))
        try {
            KeyEventHandler(receiver).apply { learningHooks = handler }
                .key_up(KeyValue.getKeyByName("backspace"), Pointers.Modifiers.EMPTY, false)
        } finally { request.set(null, null) }
        assertWithMessage("BS restored the complete original without adding a space")
            .that(editor.toString()).isEqualTo("grzeje")
        val chip = Suggestion.ExactAdd("grzeje").wire
        assertWithMessage("restored word can be added").that(barWords).containsExactly(chip)
        tracker.synchronizeWithCursor(ic, "en", field)
        handler.handleCursorParkPrediction(field, ic)
        assertWithMessage("offer survives later editor sync").that(barWords).containsExactly(chip)
        tap(chip, field)
        verify(exactly = 1) { dictionary.addUserWord("grzeje") }
        assertWithMessage("add never changes the field").that(editor.toString()).isEqualTo("grzeje")
    }

    @Test fun spaceFreeCorrectionStillDisarmsAfterTypingOrChangingField() {
        val field = attachAutocorrectEditor().apply { imeOptions = EditorInfo.IME_ACTION_SEARCH }
        config.autocorrect_enabled = true
        every { predictor.autoCorrect("grzeje") } returns "grzeją"
        every { ic.commitText(any(), any()) } answers { editor.append(firstArg<CharSequence>().toString().removeSuffix(" ")); true }
        type("grzeje ", field)
        assertWithMessage("still at correction").that(handler.canUndoTypedAutocorrect(ic, field)).isTrue()
        assertWithMessage("different field cannot undo").that(handler.canUndoTypedAutocorrect(ic, textField())).isFalse()
        editor.append("x"); handler.onEditorCursorChanged()
        editor.setLength(editor.length - 1)
        assertWithMessage("typing permanently disarms correction").that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
    }

    @Test fun restoredUnknownWordSurvivesCursorSyncAndAddingItNeverChangesTextOrSpace() {
        val field = attachAutocorrectEditor()
        editor.append("fix grzeje ")
        handler.onAutocorrectUndone("grzeją", "grzeje", originalCompleted = true)
        handler.onAutocorrectUndoRestored("grzeje", ic, field, true, editor.length)
        val chip = Suggestion.ExactAdd("grzeje").wire
        assertWithMessage("restored original is the first add chip").that(barWords).containsExactly(chip)
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        tracker.synchronizeWithCursor(ic, "en", field)
        tracker.clearAutocorrectTracking()
        tracker.clearLastAutoInsertedWord()
        handler.handleCursorParkPrediction(field, ic)
        assertWithMessage("normal cursor acknowledgement retains the offer").that(barWords).containsExactly(chip)
        tap(chip, field)
        verify(exactly = 1) { dictionary.addUserWord("grzeje") }
        verify(exactly = 0) { ic.commitText(any(), any()) }
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
        verify(exactly = 0) { ic.setSelection(any(), any()) }
        assertWithMessage("adding is storage only").that(editor.toString()).isEqualTo("fix grzeje ")
    }

    @Test fun staleRestoredWordOfferCannotAddOrModifyACutAndPastedToken() {
        val field = attachAutocorrectEditor()
        editor.append("grzeje ")
        handler.onAutocorrectUndoRestored("grzeje", ic, field, true, editor.length)
        editor.setLength(0)
        editor.append("inny ")
        tap(Suggestion.ExactAdd("grzeje").wire, field)
        verify(exactly = 0) { dictionary.addUserWord(any()) }
        verify(exactly = 0) { ic.commitText(any(), any()) }
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
        assertWithMessage("cut/paste is preserved").that(editor.toString()).isEqualTo("inny ")
    }

    @Test fun movingTheCaretOrSelectingTextDisarmsTypedAutocorrect() {
        val field = attachAutocorrectEditor()
        config.autocorrect_enabled = true
        every { predictor.autoCorrect(any()) } answers { firstArg() }
        every { predictor.autoCorrect("grzeje") } returns "grzeją"
        type("grzeje ", field)
        every { ic.getSelectedText(0) } returns "grzeją"
        assertWithMessage("selection is not immediate undo").that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
        every { ic.getSelectedText(0) } returns null
        every { ic.getExtractedText(any(), any()) } answers {
            objenesis.newInstance(ExtractedText::class.java).apply {
                startOffset = 0; selectionStart = 1; selectionEnd = 1
            }
        }
        handler.onEditorCursorChanged()
        assertWithMessage("moved caret is not immediate undo").that(handler.canUndoTypedAutocorrect(ic, field)).isFalse()
    }

    // ================================================================ W1

    @Test
    fun swipeAutoInsertIsNotRecordedAsAUserSelection() {
        editor.append("fix ")
        swipe("got", "git")

        assertWithMessage("the auto-insert must still reach the editor")
            .that(editor.toString()).isEqualTo("fix got ")
        verify(exactly = 0) { adaptation.recordSelection(any()) }
    }

    @Test
    fun aManualBarTapIsRecordedAsASelection() {
        editor.append("fix ")
        tap("git")

        verify(exactly = 1) { adaptation.recordSelection("git") }
    }

    // ================================================================ W2 (bar REPLACE)

    /**
     * The audit's `git` scenario end to end: swipe → `got` auto-inserted → user taps `git`.
     * Required: context LM holds prev→git (+1) and neither got→git nor prev→got; selection
     * adaptation saw only `git`.
     */
    @Test
    fun replacingAnAutoInsertedSwipeWordRollsTheRejectedWordOutOfTheContextLm() {
        editor.append("fix ")
        handler.updateContext("fix")

        swipe("got", "git")
        tap("git")

        assertWithMessage("editor").that(editor.toString()).isEqualTo("fix git ")
        assertWithMessage("fix→git must be learned once").that(bigram("fix", "git")).isEqualTo(1)
        assertWithMessage("the rejected fix→got must be rolled back").that(bigram("fix", "got")).isEqualTo(0)
        assertWithMessage("the replacement must not chain onto the rejected word")
            .that(bigram("got", "git")).isEqualTo(0)
        assertWithMessage("learn window").that(learnWindow()).containsExactly("fix", "git").inOrder()
        verify(exactly = 1) { personalization.recordWordTyped("git", any()) }
        verify(exactly = 0) { adaptation.recordSelection("got") }
        verify(exactly = 1) { adaptation.recordSelection("git") }
    }

    // ================================================================ W5 (typed word terminated by a swipe)

    @Test
    fun aTypedWordTerminatedByASwipeIsLearnedBeforeTheSwipedWord() {
        editor.append("so ")
        handler.updateContext("so")
        type("we")
        swipe("think")

        assertWithMessage("editor").that(editor.toString()).isEqualTo("so we think ")
        assertWithMessage("so→we").that(bigram("so", "we")).isEqualTo(1)
        assertWithMessage("we→think").that(bigram("we", "think")).isEqualTo(1)
    }

    // ================================================================ W7

    @Test
    fun aTapTypedContractionIsLearnedAsOneTokenNeverAsFragments() {
        editor.append("i ")
        handler.updateContext("i")
        type("don't ")

        assertWithMessage("no fragment bigram don→t").that(bigram("don", "t")).isEqualTo(0)
        assertWithMessage("no fragment bigram i→don").that(bigram("i", "don")).isEqualTo(0)
        assertWithMessage("the whole token follows the context").that(bigram("i", "don't")).isEqualTo(1)
        verify(exactly = 0) { personalization.recordWordTyped("don", any()) }
        verify(exactly = 0) { personalization.recordWordTyped("t", any()) }
        verify(exactly = 1) { personalization.recordWordTyped("don't", any()) }
    }

    /**
     * Against a real, non-empty lexicon that — like the shipped `en_enhanced.json` — has no
     * hyphenated entries (review of 59bd4159: the previous version passed only because the
     * predictor had no lexicon, so the typo policy failed open and accepted everything).
     */
    @Test
    fun aHyphenatedWordIsLearnedWhole() {
        seedLexicon("a", "co", "op")
        editor.append("a ")
        handler.updateContext("a")
        type("co-op ")

        assertWithMessage("a→co-op").that(bigram("a", "co-op")).isEqualTo(1)
        assertWithMessage("no fragment co→op").that(bigram("co", "op")).isEqualTo(0)
        verify(exactly = 0) { personalization.recordWordTyped("co", any()) }
        verify(exactly = 0) { personalization.recordWordTyped("op", any()) }

        // The lexicon is live: a compound with a misspelled part is still held back.
        type("co-pq ")
        assertWithMessage("co-op→co-pq (typo part)").that(bigram("co-op", "co-pq")).isEqualTo(0)
    }

    @Test
    fun aTrailingPossessiveApostropheLearnsTheStem() {
        editor.append("the ")
        handler.updateContext("the")
        type("kids' ")

        assertWithMessage("the→kids").that(bigram("the", "kids")).isEqualTo(1)
        verify(exactly = 1) { personalization.recordWordTyped("kids", any()) }
    }

    @Test
    fun aSlowlyTypedContractionMergedByCursorSyncIsStillLearnedOnce() {
        // Typing slower than the 100 ms sync debounce: the tracker is re-read from the editor
        // after every key, so after "t" it holds "don't" — the stem must not be glued twice.
        editor.append("i ")
        handler.updateContext("i")
        typeWithCursorSync("don't ")

        assertWithMessage("i→don't").that(bigram("i", "don't")).isEqualTo(1)
        assertWithMessage("no double-glued token").that(bigram("i", "don'don't")).isEqualTo(0)
        verify(exactly = 1) { personalization.recordWordTyped("don't", any()) }
        verify(exactly = 0) { personalization.recordWordTyped("don", any()) }
    }

    // ================================================================ W2 (backspace undos)

    @Test
    fun backspaceUndoOfASwipeRollsTheWordBack() {
        editor.append("fix ")
        handler.updateContext("fix")
        swipe("got", "git")

        // KeyEventHandler.handleBackspaceUndoSwipe deletes "got " and reports it.
        editor.setLength(editor.length - "got ".length)
        handler.onSwipeWordUndone("got", ic)

        assertWithMessage("fix→got rolled back").that(bigram("fix", "got")).isEqualTo(0)
        assertWithMessage("learn window").that(learnWindow()).containsExactly("fix")
    }

    /**
     * Review of 59bd4159 (LOW): swipe "got", type "." (a sentence boundary clears the learn
     * window), backspace twice — the #110 swipe undo still fires (the editor again ends with
     * the swiped word), but the rollback found an empty window and did nothing, so fix→got
     * and the vocabulary +1 stayed while the tracker dropped the word. The undo keeps working
     * and now rolls the learning back from a one-slot record of the last commit.
     */
    @Test
    fun backspaceUndoOfASwipeAfterASentenceBoundaryStillRollsTheWordBack() {
        editor.append("fix ")
        handler.updateContext("fix")
        swipe("got", "git")
        assertWithMessage("fix→got learned by the auto-insert").that(bigram("fix", "got")).isEqualTo(1)

        type(".")
        assertWithMessage("the period closed the learn window").that(learnWindow()).isEmpty()

        // Backspace 1 deletes "."; backspace 2 is KeyEventHandler's swipe undo, which deletes
        // "got " and reports the rejected word.
        editor.setLength(editor.length - 1)
        handler.handleBackspace()
        editor.setLength(editor.length - "got ".length)
        handler.onSwipeWordUndone("got", ic)

        assertWithMessage("fix→got rolled back").that(bigram("fix", "got")).isEqualTo(0)
        verify(exactly = 1) { personalization.unrecordWordTyped("got") }

        // A second report of the same word (nothing left to undo) must not decrement again.
        handler.onSwipeWordUndone("got", ic)
        verify(exactly = 1) { personalization.unrecordWordTyped("got") }
    }

    @Test
    fun backspaceUndoOfAnAutocorrectLearnsTheOriginalInstead() {
        config.autocorrect_enabled = true
        every { predictor.autoCorrect(any()) } answers { firstArg() }
        every { predictor.autoCorrect("teh") } returns "the"
        editor.append("fix ")
        handler.updateContext("fix")
        type("teh ")
        assertWithMessage("autocorrect ran").that(editor.toString()).isEqualTo("fix the ")
        assertWithMessage("fix→the learned by the correction").that(bigram("fix", "the")).isEqualTo(1)

        // KeyEventHandler.handleBackspaceUndoAutocorrect restores "teh " and reports it.
        editor.setLength(editor.length - "the ".length)
        editor.append("teh ")
        handler.onAutocorrectUndone("the", "teh", originalCompleted = true)

        assertWithMessage("fix→the rolled back").that(bigram("fix", "the")).isEqualTo(0)
        assertWithMessage("fix→teh learned").that(bigram("fix", "teh")).isEqualTo(1)
        assertWithMessage("learn window").that(learnWindow()).containsExactly("fix", "teh").inOrder()
    }

    @Test
    fun anAutocorrectUndoThatLeavesTheWordOpenDoesNotLearnItYet() {
        editor.append("fix ")
        handler.updateContext("fix")
        handler.updateContext("the")

        handler.onAutocorrectUndone("the", "teh", originalCompleted = false)

        assertWithMessage("fix→the rolled back").that(bigram("fix", "the")).isEqualTo(0)
        assertWithMessage("teh not learned while still being typed").that(bigram("fix", "teh")).isEqualTo(0)
    }

    // ================================================================ W5 (Enter / action / field switch)

    @Test
    fun enterLearnsTheTypedWordAndClosesTheWindow() {
        editor.append("see ")
        handler.updateContext("see")
        type("you")

        handler.onEditorWordBoundary(ic)

        assertWithMessage("see→you").that(bigram("see", "you")).isEqualTo(1)
        verify(exactly = 1) { personalization.recordWordTyped("you", any()) }
        assertWithMessage("a newline/send is a context boundary").that(learnWindow()).isEmpty()

        // Leaving the field right after must not learn it a second time.
        handler.flushTypedWordOnFinishInput(ic)
        verify(exactly = 1) { personalization.recordWordTyped("you", any()) }
    }

    @Test
    fun enterAfterASpaceCompletedWordDoesNotDoubleLearn() {
        type("you ")
        handler.onEditorWordBoundary(ic)

        verify(exactly = 1) { personalization.recordWordTyped("you", any()) }
    }

    @Test
    fun leavingTheFieldLearnsTheTypedWordOnce() {
        editor.append("see ")
        handler.updateContext("see")
        typeWithCursorSync("later")

        handler.flushTypedWordOnFinishInput(ic)
        handler.flushTypedWordOnFinishInput(ic)

        assertWithMessage("see→later").that(bigram("see", "later")).isEqualTo(1)
        verify(exactly = 1) { personalization.recordWordTyped("later", any()) }
    }

    @Test
    fun enterAfterATrailingApostropheLearnsTheStem() {
        editor.append("the ")
        handler.updateContext("the")
        type("kids'")

        handler.onEditorWordBoundary(ic)

        assertWithMessage("the→kids").that(bigram("the", "kids")).isEqualTo(1)
    }

    @Test
    fun theFlushRespectsTheIncognitoFieldAndTheMasterGate() {
        handler.setField("fieldAllowsPersonalizedLearning", false)
        editor.append("see ")
        handler.updateContext("see")
        type("secret")
        handler.onEditorWordBoundary(ic)

        handler.setField("fieldAllowsPersonalizedLearning", true)
        config.on_device_learning_enabled = false
        type("private")
        handler.flushTypedWordOnFinishInput(ic)

        verify(exactly = 0) { personalization.recordWordTyped(any(), any()) }
        assertWithMessage("no bigram learned").that(bigramStore.getTotalBigramCount("en")).isEqualTo(0)
    }

    /**
     * Review of 59bd4159 (LOW): the space-completion branch learned whatever the tracker held,
     * including a word cursor-sync merely re-read from the editor. Type "hello", leave the
     * field (flushed and learned), come back with the cursor at "hello|", press space: the
     * word was learned a second time.
     */
    @Test
    fun aFlushedWordReSyncedByTheCursorIsNotLearnedAgainBySpace() {
        editor.append("see ")
        handler.updateContext("see")
        type("hello")
        handler.flushTypedWordOnFinishInput(ic)
        verify(exactly = 1) { personalization.recordWordTyped("hello", any()) }

        // Back in the field: cursor-sync re-reads "hello" at the cursor; the user presses space.
        tracker.synchronizeWithCursor(ic, "en", textField())
        handler.handleCursorSyncPrediction()
        type(" ")

        verify(exactly = 1) { personalization.recordWordTyped("hello", any()) }
        assertWithMessage("see→hello").that(bigram("see", "hello")).isEqualTo(1)
    }

    @Test
    fun aParkedOnWordTheUserExtendsIsLearnedAsTheExtendedWord() {
        editor.append("the cat")
        tracker.synchronizeWithCursor(ic, "en", textField())
        handler.handleCursorSyncPrediction()
        type("s ")

        verify(exactly = 1) { personalization.recordWordTyped("cats", any()) }
        verify(exactly = 0) { personalization.recordWordTyped("cat", any()) }
    }

    @Test
    fun aWordTheCursorMovedAwayFromIsNotFlushed() {
        editor.append("hello world")
        type("hel")
        // The user taps into "wor|ld": cursor-sync re-reads the editor at the new position.
        val elsewhere = mockk<InputConnection>(relaxed = true)
        every { elsewhere.getTextBeforeCursor(any(), any()) } returns "hello wor"
        every { elsewhere.getTextAfterCursor(any(), any()) } returns "ld"
        tracker.synchronizeWithCursor(elsewhere)
        handler.handleCursorSyncPrediction()

        handler.onEditorWordBoundary(elsewhere)

        verify(exactly = 0) { personalization.recordWordTyped(any(), any()) }
    }

    // ================================================================ W8

    @Test
    fun swipingIntoAPasswordFieldNeverLearns() {
        config.auto_space_after_suggestion = true
        config.swipe_on_password_fields = true
        handler.setPasswordMode(true)

        swipe("hunter", "hunted", field = passwordField())

        assertWithMessage("opted-in password swipe commits the word and configured separator")
            .that(editor.toString()).isEqualTo("hunter ")
        assertWithMessage("learn window").that(learnWindow()).isEmpty()
        assertWithMessage("session context").that(tracker.getContextWords()).isEmpty()
        verify(exactly = 0) { personalization.recordWordTyped(any(), any()) }
        verify(exactly = 0) { adaptation.recordSelection(any()) }
    }

    @Test
    fun aPasswordFieldDetectedOnlyFromTheEditorAlsoNeverLearns() {
        // Before onStartInputView sets the tracked mode, the live EditorInfo is the only signal.
        config.swipe_on_password_fields = true

        swipe("hunter", "hunted", field = passwordField())
        tap("hunted", field = passwordField())

        assertWithMessage("learn window").that(learnWindow()).isEmpty()
        verify(exactly = 0) { personalization.recordWordTyped(any(), any()) }
        verify(exactly = 0) { adaptation.recordSelection(any()) }
    }

    // ------------------------------------------------------------------ reflection

    private fun removalOffer(word: String = "grzeje"): () -> Unit {
        val listener = io.mockk.slot<SuggestionBar.OnSuggestionInspectedListener>()
        val remove = io.mockk.slot<() -> Unit>()
        every { bar.setOnSuggestionInspectedListener(capture(listener)) } just runs
        every { bar.getCurrentSuggestions() } returns listOf(word)
        every { bar.showSuggestionRemovalPopup(word, capture(remove)) } just runs
        every { dictionary.removeSuggestionWord(word) } returns true
        handler.setSuggestionBar(bar)
        listener.captured.onSuggestionInspected(0, word, null)
        verify(exactly = 0) { dictionary.removeSuggestionWord(any()) }
        verify(exactly = 0) { bar.showProvenancePopup(any()) }
        return remove.captured
    }

    @Test fun holdingSuggestionOffersRemovalAndConfirmingLeavesEditorUntouched() {
        attachAutocorrectEditor()
        editor.append("grzeje ")
        val remove = removalOffer()
        remove()
        assertWithMessage("dictionary action keeps typed text").that(editor.toString()).isEqualTo("grzeje ")
        verify(exactly = 1) { dictionary.removeSuggestionWord("grzeje") }
        verify(exactly = 1) { coordinator.refreshCustomWords() }
        verify(exactly = 0) { ic.commitText(any(), any()) }
        verify(exactly = 0) { ic.deleteSurroundingText(any(), any()) }
        remove() // A stale/double action cannot repeat the removal.
        verify(exactly = 1) { dictionary.removeSuggestionWord("grzeje") }
    }

    @Test fun removalCannotApplyAfterLanguageSlateOrEditorChanges() {
        val field = attachAutocorrectEditor()
        val remove = removalOffer()
        every { dictionary.getCurrentLanguage() } returns "pl"
        remove()
        every { dictionary.getCurrentLanguage() } returns "en"
        every { bar.contentGeneration() } returns 2
        remove()
        every { bar.contentGeneration() } returns 0
        handler.liveEditorProvider = { mockk<InputConnection>(relaxed = true) to field }
        remove()
        verify(exactly = 0) { dictionary.removeSuggestionWord(any()) }
    }

    @Test fun removalCannotApplyAfterCaretRevisionOrPrivateModeChanges() {
        attachAutocorrectEditor()
        val remove = removalOffer()
        handler.setField("editorPredictionRevision", 1L)
        remove()
        handler.setField("editorPredictionRevision", 0L)
        handler.setField("fieldAllowsPersonalizedLearning", false)
        remove()
        verify(exactly = 0) { dictionary.removeSuggestionWord(any()) }
    }

    @Test fun exactAddPromptAndPasswordDoNotOpenRemoval() {
        val listener = io.mockk.slot<SuggestionBar.OnSuggestionInspectedListener>()
        every { bar.setOnSuggestionInspectedListener(capture(listener)) } just runs
        handler.setSuggestionBar(bar)
        listener.captured.onSuggestionInspected(0, Suggestion.ExactAdd("grzeje").wire, null)
        handler.setField("isPasswordMode", true)
        listener.captured.onSuggestionInspected(0, "grzeje", null)
        verify(exactly = 0) { bar.showSuggestionRemovalPopup(any(), any()) }
        verify(exactly = 0) { dictionary.removeSuggestionWord(any()) }
    }

    @Test fun failedDictionaryRemovalDoesNotAnnounceSuccessOrRefresh() {
        attachAutocorrectEditor()
        val remove = removalOffer()
        every { dictionary.removeSuggestionWord(any()) } returns false
        remove()
        verify(exactly = 0) { coordinator.refreshCustomWords() }
        verify(exactly = 0) { bar.showTemporaryMessage(any(), any(), any()) }
    }

    /** Real dictionary mutation over fake prefs: merge/case/cache behavior is production code. */
    private fun removalDictionary(entries: Map<String, Int>): Triple<DictionaryManager, () -> Map<String, Int>, () -> Set<String>> {
        val gson = com.google.gson.Gson()
        var json = gson.toJson(entries)
        var disabled = setOf("other")
        val prefs = mockk<android.content.SharedPreferences>()
        val edit = mockk<android.content.SharedPreferences.Editor>(relaxed = true)
        every { prefs.getString("custom_words_pl", any()) } answers { json }
        every { prefs.getStringSet("disabled_words_pl", any()) } answers { disabled }
        every { prefs.edit() } returns edit
        every { edit.putString("custom_words_pl", any()) } answers { json = secondArg(); edit }
        every { edit.putStringSet("disabled_words_pl", any()) } answers { disabled = secondArg<Set<String>>().toSet(); edit }
        val real = objenesis.newInstance(DictionaryManager::class.java)
        real.setField("prefs", prefs)
        real.setField("gson", gson)
        real.setField("currentLanguage", "pl")
        real.setField("userWords", entries.keys.toMutableSet())
        val read = {
            val type = object : com.google.gson.reflect.TypeToken<Map<String, Int>>() {}.type
            gson.fromJson<Map<String, Int>>(json, type)
        }
        return Triple(real, read, { disabled })
    }

    @Test fun removingSavedEmailInvalidatesPrefixCacheAndPreservesForeignEntries() {
        val word = "przykład.ten@gmail.com"
        val (real, stored, disabled) = removalDictionary(mapOf(word to 255, "obcy" to 17))
        assertWithMessage("before removal").that(real.getStructuredCompletions("prz")).contains(word)
        assertWithMessage("removed").that(real.removeSuggestionWord(word)).isTrue()
        assertWithMessage("new index").that(real.getStructuredCompletions("prz")).isEmpty()
        assertWithMessage("other frequency").that(stored()).containsExactly("obcy", 17)
        assertWithMessage("base exclusion").that(disabled()).containsExactly("other", word)
    }

    @Test fun removalResolvesDisplayCaseButKeepsSeparatelyOwnedCaseAndDiacritics() {
        val (real, stored, disabled) = removalDictionary(mapOf("foo" to 19, "Foo" to 41, "łódź" to 255))
        assertWithMessage("ambiguous casing must not choose").that(real.removeSuggestionWord("FOO")).isFalse()
        assertWithMessage("exact case removed").that(real.removeSuggestionWord("Foo")).isTrue()
        assertWithMessage("remaining ownership").that(stored()).containsExactly("foo", 19, "łódź", 255)
        assertWithMessage("remaining owned case stays enabled").that(disabled()).containsExactly("other")
        assertWithMessage("unique capitalized display").that(real.removeSuggestionWord("Łódź")).isTrue()
        assertWithMessage("accented key").that(disabled()).containsExactly("other", "łódź")
        assertWithMessage("diacritics are not stripped").that(stored()).containsExactly("foo", 19)
    }

    @Test fun baseRemovalUsesLanguageScopedDisabledSetWithoutEditingStoredWords() {
        val (real, stored, disabled) = removalDictionary(mapOf("email@example.com" to 255))
        assertWithMessage("base exclusion").that(real.removeSuggestionWord("Praca")).isTrue()
        assertWithMessage("base exclusion repeat").that(real.removeSuggestionWord("praca")).isTrue()
        assertWithMessage("blank rejected").that(real.removeSuggestionWord(" ")).isFalse()
        assertWithMessage("lowercase key").that(disabled()).containsExactly("other", "praca")
        assertWithMessage("personal dictionary preserved").that(stored()).containsExactly("email@example.com", 255)
    }

    /**
     * Give the predictor a real, NON-EMPTY lexicon so its [LearnableWordPolicy] judges words.
     * Without this the Objenesis-allocated predictor has no dictionary, and the production
     * policy fails OPEN (learns everything) — right for the tests that pin WHICH commits reach
     * the funnel, but vacuous for a test about which words the funnel accepts. Seeds the
     * spy's own fields (spyk copies the delegate's state at creation) and drops the lazily
     * built policy so it is rebuilt over this lexicon.
     */
    private fun seedLexicon(vararg words: String) {
        predictor.setField(
            "dictionary",
            java.util.concurrent.atomic.AtomicReference<MutableMap<String, Int>>(
                words.associateWith { 200 }.toMutableMap()
            )
        )
        predictor.setField("customAndUserWords", emptySet<String>())
        predictor.setField("learnableWordPolicyCache", null)
    }

    private fun Any.setField(name: String, value: Any?) {
        var cls: Class<*>? = javaClass
        while (cls != null) {
            val field = cls.declaredFields.firstOrNull { it.name == name }
            if (field != null) {
                field.isAccessible = true
                field.set(this, value)
                return
            }
            cls = cls.superclass
        }
        throw AssertionError("field '$name' not found on ${javaClass.simpleName}")
    }
}
