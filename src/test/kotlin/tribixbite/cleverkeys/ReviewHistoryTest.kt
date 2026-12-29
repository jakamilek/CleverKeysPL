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

    @Test fun commaAndWordShiftIndependentlyAndTerminalCanBeUndone() {
        val h = fresh()
        val d = doc("rzaba gdy pada")
        h.observe(d)
        val changes = listOf(typo(0),ReviewEdit(5,"",",",ReviewKind.COMMA),
            ReviewEdit(d.end,"","?",ReviewKind.TERMINAL))
        val planned = h.plan(d,changes,true)
        assertEquals(changes,planned)
        val applied = d.edit(planned)
        assertEquals(doc("żaba, gdy pada?"),applied)
        h.committed(applied,planned,true)
        val comma = h.entries[1].edit
        val next = applied.edit(listOf(comma))
        assertEquals(doc("żaba gdy pada?"),next)
        h.committed(next,listOf(comma),false)
        val terminal = h.entries.first { it.edit.kind == ReviewKind.TERMINAL }.edit
        assertEquals(doc("żaba gdy pada"),next.edit(listOf(terminal)))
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

    @Test fun sentenceEndPreservesTheSpaceInsertedByASwipe() {
        val h = fresh()
        val d = doc("Kiedy wracasz do domu ")
        h.observe(d)
        val q = ReviewEdit(d.end-1,"","?",ReviewKind.TERMINAL)
        assertTrue(h.plan(d,listOf(q),false).isEmpty())
        val changes = h.plan(d,listOf(q),true)
        val fixed = d.edit(changes)
        assertEquals(doc("Kiedy wracasz do domu? "),fixed)
        h.committed(fixed,changes,true)
        assertEquals(d,fixed.edit(listOf(h.entries.single().edit)))
    }

    @Test fun weakSentenceBoundariesStayAsHintsWithTheShippedWeights() {
        val model = java.io.File("src/main/assets/pl_tiny/v5.bin").inputStream().use {
            ReviewV5(it,boundariesOnly=true)
        }
        fun candidate(s: String) = model.reviewEnd(s.lowercase().split(' '),s.length)
        for (s in listOf("Chcę sprawdzić jak będzie działać automatyczne",
                "Zapisał małe a","To jest koniec pracy")) {
            val hint = checkNotNull(candidate(s))
            assertEquals(".",hint.replacement)
            assertTrue(hint.previewOnly)
            val h = fresh()
            val d = doc(s)
            h.observe(d)
            assertTrue(h.plan(d,listOf(hint),true).isEmpty())
            assertEquals(doc(s+"."),d.edit(listOf(hint)))
        }
        assertNull(candidate("Jeszcze nie wiem czy"))
        assertNull(candidate("Mam pomysł i"))
        assertNull(candidate("za kilka"))
        for ((s,mark) in listOf("Mamy bardzo dobry wynik" to ".", "Czy on jest w domu" to "?")) {
            val edit = checkNotNull(candidate(s))
            assertEquals(mark,edit.replacement)
            assertFalse(edit.previewOnly)
        }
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
