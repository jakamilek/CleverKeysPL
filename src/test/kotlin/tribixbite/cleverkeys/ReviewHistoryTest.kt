package tribixbite.cleverkeys

import org.junit.Assert.*
import org.junit.Test

class ReviewHistoryTest {
    private fun doc(s: String) = ReviewText(s,s.length,s.length)
    private fun fresh() = ReviewHistory().apply { observe(doc("")) }
    private fun typo(at: Int) = ReviewEdit(at,"rzaba","żaba",ReviewKind.SPELLING)

    @Test fun correctionsRemainIndependentAcrossFurtherTypingAndRepeatedWords() {
        val history = fresh()
        val initial = doc("🙂 rzaba i rzaba.")
        history.observe(initial)
        val edits = listOf(typo(3),typo(initial.text.lastIndexOf("rzaba")))
        val plan = history.plan(initial,edits,false)
        assertEquals(edits,plan)
        val fixed = initial.edit(plan)
        history.committed(fixed,plan,true)
        val longer = doc(fixed.text+" Dalej.")
        history.observe(longer)
        val undo = history.entries.last().edit
        val reverted = longer.edit(listOf(undo))
        assertEquals(doc("🙂 żaba i rzaba. Dalej."),reverted)
        history.committed(reverted,listOf(undo),false)
        val more = doc(reverted.text+" OK.")
        history.observe(more)
        val redo = history.entries.last().edit
        assertTrue(history.plan(more,listOf(redo),false).isEmpty())
        assertFalse(history.entries.last().applied)
        assertEquals(doc("🙂 żaba i żaba. Dalej. OK."),more.edit(listOf(redo)))
    }

    @Test fun commaAndWordShiftIndependentlyWithoutInventingAnEnding() {
        val h = fresh()
        val d = doc("rzaba gdy pada")
        h.observe(d)
        val changes = listOf(typo(0),ReviewEdit(5,"",",",ReviewKind.COMMA))
        val guess = ReviewEdit(d.end,"","?",ReviewKind.TERMINAL)
        assertFalse(ReviewOps.valid(d,guess))
        val planned = h.plan(d,changes + guess,true)
        assertEquals(changes,planned)
        val applied = d.edit(planned)
        assertEquals(doc("żaba, gdy pada"),applied)
        h.committed(applied,planned,true)
        val comma = h.entries[1].edit
        val next = applied.edit(listOf(comma))
        assertEquals(doc("żaba gdy pada"),next)
        h.committed(next,listOf(comma),false)
        assertEquals(applied,next.edit(listOf(h.entries.last().edit)))
    }

    @Test fun existingDraftPartialWordSelectionAndWrongFieldAreNeverAutoEdited() {
        val h = ReviewHistory()
        val d = doc("rzaba ")
        h.observe(d)
        assertTrue(h.plan(d,listOf(typo(0)),false).isEmpty())
        val next = doc("rzaba rzaba")
        h.observe(next)
        assertTrue(h.plan(next,listOf(typo(0),typo(6)),true).isEmpty())
        val finished = doc(next.text+" ")
        h.observe(finished)
        assertEquals(listOf(typo(6)),h.plan(finished,listOf(typo(0),typo(6)),false))
        assertTrue(h.plan(finished.copy(start=0),listOf(typo(6)),false).isEmpty())
        h.clear()
        h.observe(finished)
        assertTrue(h.plan(finished,listOf(typo(6)),true).isEmpty())
    }

    @Test fun keepLiteralAndTypedCorrectionSurviveUntilTheirWordIsEdited() {
        val h = fresh()
        val d = doc("rzaba żaba ")
        h.typed(typo(0),false)
        h.typed(ReviewEdit(6,"żaba","rzaba",ReviewKind.SPELLING),true)
        h.observe(d)
        assertTrue(h.plan(d,listOf(typo(0)),false).isEmpty())
        assertEquals(2,h.entries.size)
        h.observe(doc("🙂 "+d.text))
        assertEquals(listOf(3,9),h.entries.map { it.edit.start })
        h.observe(doc("🙂 rzaba żabka "))
        assertEquals(listOf(3),h.entries.map { it.edit.start })
    }

    @Test fun contextChangeRespectsUndo() {
        val h = fresh()
        val d = doc("Czy może mi pomoc?")
        h.observe(d)
        val change = ReviewEdit(d.text.indexOf("pomoc"),"pomoc","pomóc",ReviewKind.ALTERNATIVE)
        assertEquals(listOf(change),h.plan(d,listOf(change),false))
        val revised = d.edit(listOf(change))
        h.committed(revised,listOf(change),true)
        assertEquals(d,revised.edit(listOf(h.entries.single().edit)))
        h.restore(d,emptyList())
        assertTrue(h.plan(d,listOf(change),true).isEmpty())
    }

    private val punctuation by lazy {
        val assets = java.io.File("src/main/assets/pl_tiny")
        PolishReview.punctuation(assets.resolve("review.bin").inputStream(),
            assets.resolve("v5.bin").inputStream())
    }

    private fun marks(s: String, offset: Int = 0, begins: Boolean = true) =
        punctuation.suggest(ReviewScope(offset,s,begins)).filter { it.kind == ReviewKind.TERMINAL }

    @Test fun unfinishedAndAlreadyCorrectTextNeverGetsAnEnding() {
        for (s in listOf("Mamy bardzo dobry wynik", "To jest dobry kot", "Czy on jest w domu",
            "Kiedy będziesz w domu", "Nie wiem, kiedy będziesz w domu", "Zapisał małe a")) {
            for (tail in listOf("", " ", "  ", "\n", ",", "…", "...", "!", "?!", "??"))
                assertTrue(s+tail,marks(s+tail).isEmpty())
        }
        for (s in listOf("Kiedy będziesz w domu?", "Czy on jest w domu?",
            "Nie wiem, kiedy będziesz w domu.", "Jesteś w domu?", "Spotkamy się jutro?",
            "Wracamy do domu?", "Idziemy razem na spacer?", "Możemy się spotkać jutro?",
            "Będziesz za godzinę w domu?", "Czy możesz mi pomóc w tej sprawie?",
            "Kiedy wrócisz, zadzwoń.",
            "Czy to jest ul. Długa?", "Czy to jest np.", "Czy to jest A.",
            "Czy to jest 45,67.", "Czy to jest www.domena.pl.", "Czy to jest adres@test.pl."))
            assertTrue(s,marks(s).isEmpty())
        assertTrue(marks("kiedy będziesz w domu.",8,false).isEmpty())
    }

    @Test fun existingWrongSignNeedsConfirmationAndPreservesPositionsAndUndo() {
        val s = "Czy on jest w domu. "
        val original = doc(s)
        val mark = marks(s).single()
        assertTrue(mark.previewOnly)
        assertEquals(".",mark.old)
        assertEquals("?",mark.replacement)
        val h = fresh()
        h.observe(original)
        for (settled in listOf(false,true)) {
            assertTrue(h.plan(original,listOf(mark.copy(previewOnly=false)),settled).isEmpty())
        }
        assertFalse(ReviewOps.valid(doc(s.trimEnd()+".."),mark))
        assertNull(ReviewOps.replace(original,mark,"!",false))
        val fixed = checkNotNull(ReviewOps.replace(original,mark,"?",false))
        assertEquals(doc("Czy on jest w domu? "),fixed)
        h.committed(fixed,listOf(mark),false)
        assertEquals(original,fixed.edit(listOf(h.entries.single().edit)))
    }

    @Test fun repeatedReviewChecksPreviousSignsAndLeavesCurrentSentenceOpen() {
        val s = "Kiedy będziesz w domu. Nie wiem, kiedy będziesz w domu? Czy on jest w domu"
        val prefix = "🙂 "
        val changes = marks(s,prefix.length)
        assertEquals(listOf("?","."),changes.map { it.replacement })
        assertTrue(changes.all { it.previewOnly })
        val fixed = doc(prefix+s).edit(changes)
        assertEquals(doc(prefix+"Kiedy będziesz w domu? Nie wiem, kiedy będziesz w domu. Czy on jest w domu"),fixed)
        assertTrue(marks(fixed.text.drop(prefix.length)).isEmpty())
        assertEquals("?",marks("Czy ktoś może mi pomóc.").single().replacement)
        assertEquals(".",marks("Dziękuję za przesłaną odpowiedź?").single().replacement)
        assertEquals("?",marks("A czy możesz mi pomóc.").single().replacement)
    }

    @Test fun reportNeedsAClauseAndRespectsAnExistingComma() {
        fun fix(s: String): String {
            val original = doc("🙂 "+s)
            val edits = ReviewPolishClause.edits(s,3) { it in setOf("działa","wracasz","przyjedzie") }
            return original.edit(edits).text.removePrefix("🙂 ")
        }
        assertEquals("Program uznaje, że zakończyłem pracę.",fix("Program uznaje ze zakończyłem pracę."))
        assertEquals("Wiem, że to działa.",fix("Wiem ze to działa."))
        assertEquals("Wiem, że wracasz.",fix("Wiem, ze wracasz."))
        assertEquals("Powiedział mi, że przyjedzie.",fix("Powiedział mi że przyjedzie."))
        for (s in listOf("Wracam ze szkoły.","Wiem ze słyszenia.","Wiem ze źródła, że wracasz.",
            "Chodzi ze mną.","Myślę ze smutkiem o pracy.","Powiedział ze sceny kilka słów.",
            "Nie zmienił ze na że.","Jestem ze Szczecina.","Wiem ze ","Wiem ze to ","Wiem ze to.działa")) {
            assertEquals(s,fix(s))
        }
    }
}
