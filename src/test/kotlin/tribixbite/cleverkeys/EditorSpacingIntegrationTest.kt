package tribixbite.cleverkeys

import android.os.Handler
import android.text.InputType
import android.util.Log
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/** Real key-up routing with a text buffer, including field switches and deletion refusal. */
class EditorSpacingIntegrationTest {
    private lateinit var recv: KeyEventHandler.IReceiver
    private lateinit var conn: InputConnection
    private lateinit var info: EditorInfo
    private lateinit var config: Config
    private lateinit var handler: KeyEventHandler
    private var before = ""
    private var after = ""
    private var deletionAccepted = true

    @Before fun setup() {
        mockkStatic(Log::class)
        every { Log.d(any(), any<String>()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.e(any(), any<String>()) } returns 0
        mockkObject(Config.Companion)
        config = mockk(relaxed = true)
        config.smart_punctuation = true
        config.double_space_to_period = true
        every { Config.globalConfig() } returns config
        info = mockk(relaxed = true)
        info.inputType = InputType.TYPE_CLASS_TEXT
        info.packageName = "example.notes"
        recv = mockk(relaxed = true)
        conn = mockk(relaxed = true)
        every { recv.getHandler() } returns mockk<Handler>(relaxed = true)
        every { recv.getCurrentInputConnection() } returns conn
        every { recv.getCurrentEditorInfo() } returns info
        // Relaxed MockK returns an empty String for this nullable method; the real
        // receiver returns null unless an editor-dropped trailing space is owed.
        every { recv.takeOwedTrailingSpace() } returns null
        every { conn.getTextBeforeCursor(any(), any()) } answers { before.takeLast(firstArg<Int>()) }
        every { conn.getTextAfterCursor(any(), any()) } answers { after.take(firstArg<Int>()) }
        every { conn.getExtractedText(any(), any()) } returns null
        every { conn.deleteSurroundingText(any(), any()) } answers {
            if (deletionAccepted) before = before.dropLast(firstArg<Int>())
            deletionAccepted
        }
        every { conn.commitText(any(), any()) } answers {
            before += firstArg<CharSequence>().toString()
            true
        }
        handler = KeyEventHandler(recv)
    }
    @After fun teardown() = unmockkAll()
    private fun type(char: Char) =
        handler.key_up(KeyValue.makeCharKey(char), Pointers.Modifiers.EMPTY, false)
    @Test fun dictionaryAddSeparatesTheNextLetterOnce() {
        config.auto_space_after_suggestion = true
        every { conn.getSelectedText(0) } returns null
        before = "neologizm"
        handler.expectNextWordAfterAdd(conn, before)
        assertEquals("neologizm", before)
        type('a'); type('b')
        assertEquals("neologizm ab", before)
    }

    @Test fun typedLetterAfterCommaBeforeNewlineGetsItsOwnSpace() {
        every { conn.getSelectedText(0) } returns null
        before = "list"; after = "\n"
        type(','); type('i')
        assertEquals("list, i", before)
        assertEquals("\n", after)
    }

    @Test fun ordinaryCommaUsesTheActualManualSpace() {
        before = "Łódź "; type(',')
        assertEquals("Łódź, ", before)
        verify { recv.markAutoSpacePending(any()) }
    }
    @Test fun ordinaryPunctuationWithoutSpaceStillGetsATrailingSpace() {
        before = "malina"; type(':')
        assertEquals("malina: ", before)
    }
    @Test fun existingSpaceAfterTheCaretIsNotDoubled() {
        before = "Łódź "; after = " dalej"; type(',')
        assertEquals("Łódź,", before)
        assertEquals(" dalej", after)
    }
    @Test fun questionAndExclamationFormOneCluster() {
        before = "Co "; type('?'); type('!')
        assertEquals("Co?! ", before)
    }
    @Test fun numberLayerDoesNotFormatSeparatorsEvenBeforeTheNextDigitArrives() {
        before = "12"
        handler.onPolishSymbol(',')
        assertEquals("12,",before)
        "50+3.14=15.64".forEach { handler.onPolishSymbol(it) }
        assertEquals("12,50+3.14=15.64",before)
        verify(exactly = 0) { recv.markAutoSpacePending(any()) }
        before = "Dobrze"
        type('!')
        assertEquals("Dobrze! ",before)
    }

    @Test fun decimalTypingKeepsDigitsTogether() {
        before = "3"; type(','); type('1'); type('4')
        assertEquals("3,14", before)
    }
    @Test fun searchActionUsesOrdinaryPunctuation() {
        info.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_FULLSCREEN
        before = "Łódź "; type(',')
        assertEquals("Łódź, ", before)
    }
    @Test fun passwordVariantsFollowPunctuationPreferences() {
        for (variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD)) {
            info.inputType = InputType.TYPE_CLASS_TEXT or variation
            before = "ab "; type('.')
            assertEquals("ab. ", before)
        }
    }
    @Test fun technicalAndNumericFieldsFollowPunctuationPreferences() {
        for (type in listOf(InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
                InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME)) {
            info.inputType = type
            before = "ab "; type(',')
            assertEquals("ab, ", before)
        }
    }
    @Test fun searchPeriodAttachesAndNextLetterFollowsImmediately() {
        before = "Łódź"; type(',')
        info.imeOptions = EditorInfo.IME_ACTION_SEARCH
        before = "Test "; type('.')
        assertEquals("Test.", before)
        type('p'); type('l')
        assertEquals("Test.pl", before)
    }
    @Test fun typingBothDotsInABareWebAddressKeepsTheWholeHostTogether() {
        for (c in "www.chatgpt.com") type(c)
        assertEquals("www.chatgpt.com", before)
        for (c in " Koniec.") type(c)
        assertEquals("www.chatgpt.com Koniec. ", before)
    }

    @Test fun continuousTypingKeepsTheHostWhenOnlyTheCurrentLabelIsReadable() {
        every { conn.getTextBeforeCursor(any(), any()) } answers {
            before.substringAfterLast('.').takeLast(firstArg<Int>())
        }
        for (c in "www.chatgpt.pl") type(c)
        assertEquals("www.chatgpt.pl", before)
    }

    @Test fun secondPeriodUsesCaretContextWhenEditorReturnsOnlyTheCurrentLabel() {
        before = "www.chatgpt"
        every { conn.getTextBeforeCursor(any(), any()) } returns "chatgpt"
        val snapshot = mockk<android.view.inputmethod.ExtractedText>(relaxed = true)
        snapshot.text = "www.chatgpt dalej"
        snapshot.selectionStart = before.length
        snapshot.selectionEnd = before.length
        // android.jar constructor stubs throw before the fake connection is reached.
        val request = mockk<android.view.inputmethod.ExtractedTextRequest>()
        KeyEventHandler::class.java.getDeclaredField("addressContextRequest").apply {
            isAccessible = true
            set(handler, request)
        }
        every { conn.getExtractedText(request, 0) } returns snapshot
        type('.')
        assertEquals("www.chatgpt.", before)
        verify { conn.getExtractedText(request, 0) }
        verify { conn.commitText(".", 1) }
    }

    @Test fun addressAndFilterFieldsKeepThePeriodAttached() {
        for ((variation, action) in listOf(
                InputType.TYPE_TEXT_VARIATION_URI to EditorInfo.IME_ACTION_DONE,
                InputType.TYPE_TEXT_VARIATION_FILTER to EditorInfo.IME_ACTION_NONE,
                InputType.TYPE_TEXT_VARIATION_NORMAL to EditorInfo.IME_ACTION_GO,
                InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT to EditorInfo.IME_ACTION_GO)) {
            info.inputType = InputType.TYPE_CLASS_TEXT or variation
            info.imeOptions = action or EditorInfo.IME_FLAG_NO_FULLSCREEN
            before = "adres "; type('.'); type('p'); type('l')
            assertEquals("adres.pl", before)
        }
    }

    @Test fun multilineMessageStillAddsASpaceAfterPeriod() {
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        info.imeOptions = EditorInfo.IME_ACTION_GO
        before = "Zdanie"; type('.')
        assertEquals("Zdanie. ", before)
    }

    @Test fun disabledPreferenceAndMissingEditorRemainLiteral() {
        config.smart_punctuation = false
        before = "word "; type(',')
        assertEquals("word ,", before)
        config.smart_punctuation = true
        every { recv.getCurrentEditorInfo() } returns null
        before = "word "; type(',')
        assertEquals("word ,", before)
        assertFalse(EditorSpacingPolicy.allowsAutomaticSpacing(null))
    }
    @Test fun refusedDeletionFallsBackToLiteralKey() {
        before = "word "; deletionAccepted = false; type(',')
        assertEquals("word ,", before)
    }
    @Test fun inlineSearchNeverReachesTheAppConnection() {
        every { recv.isClipboardSearchMode() } returns true
        before = "word "; type(',')
        assertEquals("word ", before)
        verify { recv.appendToClipboardSearch(",") }
        verify(exactly = 0) { conn.commitText(any(), any()) }
    }
    @Test fun swipeApostropheKeepsTheLexicalJoinerBehavior() {
        every { recv.wasLastSpaceAutoInserted() } returns true
        every { recv.getAutoSpaceStampedPosition() } returns -1
        before = "kids "; type('\'')
        assertEquals("kids'", before)
    }
    @Test fun ordinaryLettersDoNotFetchPunctuationContext() {
        before = "hel"; type('i')
        assertEquals("heli", before)
        verify(exactly = 0) { conn.getTextBeforeCursor(500, any()) }
        verify(exactly = 0) { conn.getTextAfterCursor(any(), any()) }
    }
    @Test fun searchPreferenceDoesNotOverrideUniformPunctuation() {
        config.edit_behavior = EditBehaviorOptions(formatSearchFields = true)
        info.imeOptions = EditorInfo.IME_ACTION_SEARCH
        before = "Łódź "; type(',')
        assertEquals("Łódź, ", before)
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        before = "ab "; type(',')
        assertEquals("ab, ", before)
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        before = "ab "; type(',')
        assertEquals("ab, ", before)
    }
    @Test fun punctuationAttachmentAndFollowingSpaceCanBeChangedSeparately() {
        config.edit_behavior = EditBehaviorOptions(punctuationAddSpace = false)
        before = "word "; type(','); assertEquals("word,", before)
        config.edit_behavior = EditBehaviorOptions(punctuationRemoveSpace = false)
        before = "word "; type(','); assertEquals("word , ", before)
    }
    @Test fun staleOwedSpaceCannotLeakIntoSearch() {
        info.imeOptions = EditorInfo.IME_ACTION_SEARCH
        every { recv.takeOwedTrailingSpace() } returns "word"
        before = "word"; type('a')
        assertEquals("worda", before)
    }
}
