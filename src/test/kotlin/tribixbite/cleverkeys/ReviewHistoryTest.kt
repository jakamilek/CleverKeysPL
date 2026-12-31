package tribixbite.cleverkeys

import org.junit.Assert.*
import org.junit.Test

class ReviewHistoryTest {
    @Test fun predicateComplementsUseMorphologyAndKeepQuestionPhrasesTogether() {
        val tags = mapOf("oczywiste" to PolishForms.ADJ, "pożyteczne" to PolishForms.ADJ,
            "zadziwiające" to PolishForms.ADJ, "niesamowite" to PolishForms.ADJ,
            "niezwykle" to PolishForms.ADVERB, "próba" to PolishForms.NOM,
            "słusznie" to PolishForms.ADVERB, "stać" to PolishForms.INFINITIVE,
            "zaczekać" to PolishForms.INFINITIVE, "mieszkasz" to PolishForms.SG_VERB,
            "odjedzie" to PolishForms.SG_VERB, "zniknie" to PolishForms.SG_VERB)
        fun check(s: String, offset: Int = 0, hint: Int? = null): List<ReviewEdit> {
            val out = mutableListOf<ReviewEdit>()
            if (hint != null) out.add(ReviewEdit(hint,"",",",ReviewKind.COMMA))
            PolishPunctuation.analyze(s,offset) { tags[it] ?: 0 }.apply(out)
            return out
        }
        for (s in listOf("Oczywiste, że zniknie.", "Słusznie, że tak postąpiłeś.",
            "Niezwykle zadziwiające, o której odjedzie.", "Niesamowite, która to już próba.",
            "Nie pamiętam, z kim mieszkasz.", "Powiedz, gdzie stać.", "Wiem, na kogo zaczekać.")) {
            val bare = s.replace(",","")
            val e = check(bare,17).single()
            assertEquals(s,17+s.indexOf(','),e.start)
            assertFalse(s,e.previewOnly)
            assertEquals(s,",",e.replacement)
            assertTrue(s,check(s).isEmpty())
        }
        for (s in listOf("Pożyteczne czy zadziwiające?", "Oczywiste jak słońce.",
            "Oczywiste że zniknie", "Nie pamiętam z kim", "Nie wiem co", "Powiedz gdzie",
            "Nie wiem czy", "O której odjedzie?", "Nie pamiętam z kim, ale zniknie.")) assertTrue(s,check(s).isEmpty())
        val s = "Nie wiem z kim mieszkasz."
        assertEquals(s.indexOf(" z"),check(s,hint=s.indexOf(" kim")).single().start)
        assertTrue(check("Nie wiem kiedy.",hint=8).isEmpty())
    }

    private fun punctuation68(text: String, initial: List<ReviewEdit> = emptyList()): List<ReviewEdit> {
        val tags = mapOf("samochód" to (PolishForms.SG_NOUN or PolishForms.MASC),
            "dokument" to (PolishForms.SG_NOUN or PolishForms.MASC),
            "droga" to (PolishForms.SG_NOUN or PolishForms.FEM),
            "pracownicy" to PolishForms.PL_NOUN, "wracając" to PolishForms.PARTICIPLE,
            "kamilu" to PolishForms.NAME_VOC, "wrócę" to PolishForms.SG_VERB,
            "możesz" to PolishForms.SG_VERB, "spotkałem" to PolishForms.SG_VERB,
            "zadzwonię" to PolishForms.SG_VERB, "przyjechał" to PolishForms.SG_VERB,
            "była" to PolishForms.SG_VERB,"padało" to PolishForms.SG_VERB,
            "kawa" to PolishForms.NOUN,"herbata" to PolishForms.NOUN,
            "domem" to PolishForms.NOUN,"szkołą" to PolishForms.NOUN,
            "wysiadł" to PolishForms.SG_VERB,"piknął" to PolishForms.SG_VERB,
            "zacznie" to PolishForms.SG_VERB,"dostrzegać" to PolishForms.INFINITIVE,
            "oddając" to PolishForms.PARTICIPLE,"będą" to PolishForms.PL_VERB)
        val out = initial.toMutableList()
        PolishPunctuation.analyze(text,0) { tags[it] ?: 0 }.apply(out)
        return out
    }

    @Test fun distinguishRestrictiveParticlesFromConjunctions() {
        for (text in listOf("Szkoda tylko, że padało.", "Nie wie tylko, że przyjechał.",
                "Powiedziałem tylko, że wrócę.", "Wysiadł, więc zadzwonię.")) {
            val bare = text.replace(",","")
            assertEquals(text,doc(bare).edit(punctuation68(bare)).text)
            assertTrue(text,punctuation68(text).isEmpty())
        }
        for (text in listOf("Wrócę, tylko że później.", "Tylko że padało.",
                "Wysiadł więc i piknął pilotem.", "Jeśli zacznie to dostrzegać, zadzwonię.",
                "Oddając dokumenty, które tam będą potrzebne, zadzwonię.")) {
            assertTrue(text,punctuation68(text).isEmpty())
        }
        for ((text,gap) in listOf("Szkoda tylko, że padało." to " tylko",
                "Wrócę, tylko że później." to " że", "Wysiadł więc i piknął pilotem." to " więc")) {
            val e = ReviewEdit(text.indexOf(gap),"",",",ReviewKind.COMMA)
            assertTrue(text,punctuation68(text,listOf(e)).isEmpty())
        }
    }

    @Test fun automaticCommasKeepBothSentencesAndAbsoluteOffsets() {
        val first = "Wracając do domu spotkałem kolegę."
        val second = "Kamilu możesz mi pomóc?"
        val text = "Gotowe.\n$first \n$second\nKoniec."
        val before = doc(text)
        val marks = ReviewScope.parts(text).flatMap { r ->
            punctuation68(text.substring(r)).map { it.copy(start=it.start+r.first) }
        }
        assertEquals(2,marks.size)
        assertTrue(marks.none { it.previewOnly })
        val scope = requireNotNull(ReviewOps.markedScope(before,before,marks))
        assertEquals("$first \n$second",scope.text)
        assertTrue(marks.all { ReviewOps.inside(scope,it) })
        assertEquals("Gotowe.\nWracając do domu, spotkałem kolegę. \nKamilu, możesz mi pomóc?\nKoniec.",
            before.edit(marks).text)
        assertEquals("Gotowe.\n$first \nKamilu, możesz mi pomóc?\nKoniec.",
            before.edit(marks.takeLast(1)).text)
        assertNull(ReviewOps.markedScope(doc(text+" "),before,marks))
        assertNull(ReviewOps.markedScope(before.copy(start=0),before,marks))
        assertNull(ReviewOps.markedScope(before,before,emptyList()))
    }

    @Test fun countedSuggestionsKeepBothSentencesAndAbsoluteOffsets() {
        val first = "Och jak pięknie!"
        val second = "Przyszedłem zwyciężyłem."
        val text = "Gotowe.\n$first \n$second\nKoniec."
        val before = doc(text)
        val marks = ReviewScope.parts(text).flatMap { r ->
            punctuation68(text.substring(r)).map { it.copy(start=it.start+r.first) }
        }
        assertEquals(2,marks.size)
        assertTrue(marks.all { it.previewOnly })
        val scope = requireNotNull(ReviewOps.markedScope(before,before,marks))
        assertEquals("$first \n$second",scope.text)
        assertTrue(marks.all { ReviewOps.inside(scope,it) })
        assertEquals("Gotowe.\nOch, jak pięknie! \nPrzyszedłem, zwyciężyłem.\nKoniec.",
            before.edit(marks).text)
        assertEquals("Gotowe.\n$first \nPrzyszedłem, zwyciężyłem.\nKoniec.",
            before.edit(marks.takeLast(1)).text)
        assertNull(ReviewOps.markedScope(doc(text+" "),before,marks))
        assertNull(ReviewOps.markedScope(before.copy(start=0),before,marks))
        assertNull(ReviewOps.markedScope(before,before,emptyList()))
    }

    @Test fun morphologyGeneralizesAndClosesClauses() {
        for (text in listOf("Samochód, który kupiłem, jest sprawny.",
            "Droga, którą jechałem, była pusta.", "Dokument, o którym wspominałem.",
            "Pracownicy, którym zapłaciłem.", "Wszystko, co napisałem.",
            "Gdy tylko wrócę, zadzwonię do ciebie.", "Przyjechał, mimo że padało.",
            "Mimo że padało, zadzwonię.", "Kamilu, możesz mi pomóc?",
            "Wracając do domu, spotkałem kolegę.")) {
            val bare = text.replace(",","")
            assertEquals(text,doc(bare).edit(punctuation68(bare)).text)
            assertTrue(text,punctuation68(text).isEmpty())
        }
    }

    @Test fun redundantAndMisplacedCommasAreReversibleSuggestions() {
        for ((text,expected) in listOf("Przyjechał mimo, że padało." to "Przyjechał, mimo że padało.",
            "Mimo, że padało." to "Mimo że padało.",
            "Sprawdzam wszystko, co godzinę." to "Sprawdzam wszystko co godzinę.")) {
            val h = fresh()
            val before = doc(text)
            h.observe(before)
            val e = punctuation68(text).single()
            assertTrue(e.previewOnly)
            assertTrue(h.plan(before,listOf(e),true).isEmpty())
            val after = ReviewOps.replace(before,e,e.replacement,false)!!
            assertEquals(expected,after.text)
            h.committed(after,listOf(e),false)
            assertEquals(before,after.edit(listOf(h.entries.single().edit)))
        }
    }

    @Test fun protectModelBoundariesAndTechnicalText() {
        for ((s,lead) in listOf("Sprawdzam wszystko co godzinę." to " co", "Kawa czy herbata?" to " czy",
            "Między domem a szkołą." to " a", "Mimo że padało." to " że")) {
            val suggestion = ReviewEdit(s.indexOf(lead),"",",",ReviewKind.COMMA)
            assertTrue(s,punctuation68(s,listOf(suggestion)).isEmpty())
        }
        for (s in listOf("a@b.pl mimo że padało.", "Samochód który", "Wszystko co", "https://x.pl",
            "Kawa czy herbata?", "Przyjechał mimo że", "Wszystko co godzinę."))
            assertTrue(s,punctuation68(s).isEmpty())
    }


    @Test fun punctuationHasSoftMarginsButWordsKeepTheirOwnRange() {
        val s = "wiem\u2009,\u2009 kiedy"
        assertEquals("m\u2009,\u2009 k",s.substring(ReviewOps.highlight(s,5,6,ReviewKind.COMMA)))
        assertEquals("wiem",s.substring(ReviewOps.highlight(s,0,4,ReviewKind.ALTERNATIVE)))
        assertEquals(0..1,ReviewOps.highlight("a?\nb",1,2,ReviewKind.TERMINAL))
        assertEquals(0..2,ReviewOps.highlight(", b",0,1,ReviewKind.DELETE))
        assertEquals(1..3,ReviewOps.highlight("ab ,!",3,4,ReviewKind.COMMA))
    }

    @Test fun parentheticalDoubtKeepsTheEnclosingSentence() {
        for (text in listOf("To podobno (?) działa.", "To (!) działa.", "To (czy aby na pewno?) działa.")) {
            assertEquals(listOf(text.indices),ReviewScope.parts(text))
        }
        assertTrue(PolishAbbreviation.inlineAside("To (?) "))
        assertTrue(ReviewScope.parts("To (?) ",true).isEmpty())
        assertFalse(PolishAbbreviation.inlineAside("(Czy działa?) "))
        assertFalse(PolishAbbreviation.inlineAside("To (?)\n"))
        assertEquals(2,ReviewScope.parts("(Czy działa?) Tak.").size)
        assertEquals(2,ReviewScope.parts("Czy działa? Tak.").size)
        assertEquals(2,ReviewScope.parts("To (chyba) działa! Tak.").size)
    }

    @Test fun knownWordNeedsEvidenceOfAnIndirectQuestion() {
        fun shouldFix(input: String): Boolean {
            val seq = input.split(" ")
            return PolishWordContext.indirectQuestion(seq,seq.indexOf("wiek")) { it in setOf("wracasz","przyjdzie") }
        }
        assertTrue(shouldFix("nie wiek , kiedy wracasz"))
        assertTrue(shouldFix("nie wiek czy jutro przyjdzie"))
        assertFalse(shouldFix("nie wiek ale doświadczenie"))
        assertFalse(shouldFix("to nie wiek , kiedy wracasz"))
        assertFalse(shouldFix("nie wiek , kiedy"))
        assertFalse(shouldFix("wiek , kiedy wracasz"))
    }

    @Test fun neuralCommaIsInsertOnlyAndWeakerSignalsNeedATap() {
        assertNull(DewpointComma.eligible("Adres https://example.pl i dalej"))
        assertNull(DewpointComma.eligible("Wynik 3.4 i dalej"))
        assertNotNull(DewpointComma.eligible(" Nie wiem, kiedy wracasz."))
        assertNull(DewpointComma.candidate(3,.64f,true))
        assertTrue(DewpointComma.candidate(3,.89f,true)!!.previewOnly)
        assertTrue(DewpointComma.candidate(3,.99f,false)!!.previewOnly)
        assertEquals(ReviewEdit(3,"",",",ReviewKind.COMMA),DewpointComma.candidate(3,.91f,true))
    }

    @Test fun exportedVocabularyPreservesWordOffsets() {
        val file = java.io.File("src/main/assets/pl_spell/bpe66.bin")
        if (!file.exists() && System.getenv("PL58_REQUIRED") != "true") return
        val bpe = java.io.DataInputStream(file.inputStream().buffered()).use { PolishBpe(it) }
        val offsets = IntArray(4)
        assertArrayEquals(longArrayOf(1,3042,3673,103231,37700,9411,2846,103233,0),
            bpe.encode(listOf("nie","wiek","kiedy","wracasz"),offsets))
        assertArrayEquals(intArrayOf(1,2,4,5),offsets)
        assertNull(bpe.encode(listOf("🙂"),IntArray(1)))
        assertNull(bpe.encode(List(63) { "a" },IntArray(63)))
    }

    @Test fun directCommaChecksTheActualBoundary() {
        fun commas(s: String) = punctuation.suggest(ReviewScope(0,s,true))
            .filter { it.kind == ReviewKind.COMMA }.map { it.start }
        for (rel in listOf("który","którego","któremu","którym")) {
            assertTrue(PolishKeys.quick("To człowiek ",rel))
            assertTrue(8 in commas("Człowiek $rel znam"))
        }
        assertFalse(PolishKeys.quick("To człowiek, ","którego"))
        assertTrue(8 in commas("Człowiek z którym pracuję."))
        assertFalse(10 in commas("Człowiek z którym pracuję."))
        assertTrue(8 in commas("Wszystko co zostało wpisane."))
        assertFalse(8 in commas("Wszystko co godzinę."))
        assertFalse(8 in commas("Wszystko co"))
        assertFalse(8 in commas("Wszystko, co wiem."))
        assertTrue(4 in commas("Wiem że wracasz."))
    }

    @Test fun listPeriodIsIndependentOfClosingParenthesis() {
        assertTrue(PolishAbbreviation.typedPeriod("(itp","itp"))
        assertTrue(PolishKeys.closesList("to i inne itp"))
        assertFalse(PolishKeys.closesList("katalog.itp"))
        assertFalse(PolishKeys.closesList("itp."))
        val before = doc("Lista (itp)")
        val edit = punctuation.suggest(ReviewScope(0,before.text,true)).single { it.kind == ReviewKind.ABBREVIATION }
        val h = fresh()
        h.observe(before)
        val changes = h.plan(before,listOf(edit),true)
        val after = before.edit(changes)
        assertEquals("Lista (itp.)",after.text)
        h.committed(after,changes,true)
        assertEquals(before,after.edit(listOf(h.entries.single().edit)))
    }

    @Test fun spellingFallbackRequiresOneKnownResult() {
        assertEquals("żaba",PolishKeys.spelling("Rzaba") { it == "żaba" })
        assertNull(PolishKeys.spelling("morze") { it in setOf("morze","może") })
        assertNull(PolishKeys.spelling("rzuca") { it in setOf("żuca","rzóca") })
        assertNull(PolishKeys.spelling("RZABA") { true })
    }

    @Test fun cachedCommasNeverJumpAcrossRevisions() {
        val window = ReviewWindow()
        window.begin()
        var calls = 0
        fun read(s: String) = window.get(s) { calls++; emptyList() }
        read("Pierwsze.")
        read("Drugie.")
        window.begin()
        read("Drugie.")
        read("Zmienione.")
        assertEquals(3,calls)
        window.begin()
        read("Pierwsze.")
        assertEquals(4,calls)
    }

    @Test fun swipeCandidatesExpireOnReplacementAndNeverMoveToRepeatedWord() {
        val history = fresh()
        val words = listOf("zalane","zależne","zadane")
        val s = doc("To zalane ")
        history.observe(s)
        history.recordSwipe(3,words)
        assertEquals(words,history.slates(s)[3])
        val next = doc("To zalane od wody.")
        history.observe(next)
        assertEquals(words,history.slates(next)[3])
        val edited = doc("To zależne od wody. To zalane")
        history.observe(edited)
        assertTrue(history.slates(edited).isEmpty())
    }

    @Test fun swipeSpaceBecomingPeriodStillAllowsAnEarlierComma() {
        for (ending in listOf(". ", ".", "? ", "! ", "\n", ". \n")) {
            val h = fresh()
            val s = "Pierwsze zdanie. \nDobrze że jesteś"
            val comma = ReviewEdit(s.indexOf(" że"),"",",",ReviewKind.COMMA)
            h.observe(doc(s+" "))
            val final = doc(s+ending)
            h.observe(final)
            assertEquals(ending,listOf(comma),h.plan(final,listOf(comma),false))
            val saved = ReviewHistory()
            saved.observe(doc(s+" "))
            saved.observe(final)
            assertTrue(saved.plan(final,listOf(comma),true).isEmpty())
            h.stop()
            h.observe(doc(s+" "))
            h.observe(final)
            assertTrue(h.plan(final,listOf(comma),false).isEmpty())
        }
    }

    @Test fun commaTransactionKeepsOnlyTheSameCompleteSwipe() {
        val h = fresh()
        val before = doc("Nie wiem z kim rozmawiasz ")
        val words = listOf("rozmawiasz","rozmawiam")
        val at = before.text.indexOf(words.first())
        h.observe(before)
        h.recordSwipe(at,words)
        val comma = ReviewEdit(8,"",",",ReviewKind.COMMA)
        val after = before.edit(listOf(comma))
        h.committed(after,listOf(comma),true)
        assertEquals(words,h.slates(after)[at+1])
        assertTrue(ReviewOps.keepsSwipe(before,after,words.first()))
        assertTrue(ReviewOps.keepsSwipe(after,before,words.first()))
        assertFalse(ReviewOps.keepsSwipe(before,after.copy(start=0),words.first()))
        assertFalse(ReviewOps.keepsSwipe(before,after,"mawiasz"))
        assertFalse(ReviewOps.keepsSwipe(before,doc("Nie wiem, o kim rozmawiasz "),words.first()))
        assertFalse(ReviewOps.keepsSwipe(before,doc("Nie wiem, z kim rozmawiam "),words.first()))
        h.observe(doc("Tak. "+after.text))
        assertTrue(h.slates(doc("Tak. "+after.text)).isEmpty())
    }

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
