package tribixbite.cleverkeys

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PolishSpellCheckerTest {
    @Test fun reviewReplacesOnlyTheTouchedOccurrenceAndKeepsTheRest() {
        val text = "🙂 rzaba, rzaba i kot"
        val doc = ReviewText(text,text.length,text.length)
        val issue = ReviewEdit(text.lastIndexOf("rzaba"),"rzaba","żaba",ReviewKind.SPELLING)
        val corrected = checkNotNull(ReviewOps.replace(doc,issue,"żaba",false))
        assertEquals("🙂 rzaba, żaba i kot",corrected.text)
        assertEquals(corrected.text.length,corrected.start)
        assertEquals("🙂 rzaba, żabą i kot",ReviewOps.replace(doc,issue,"żabą",false)?.text)
        val typed = checkNotNull(ReviewOps.replace(doc,issue,"k",true))
        assertEquals("🙂 rzaba, k i kot",typed.text)
        assertEquals(issue.start+1,typed.start)
        assertEquals(typed.start,typed.end)
        assertNull(ReviewOps.replace(doc.copy(text=text.replace("rzaba","rzabami")),issue,"pies",true))
        assertNull(ReviewOps.replace(doc,issue,"dwa wyrazy",true))
        assertNull(ReviewOps.replace(doc,issue.copy(start=-1),"x",false))
    }

    @Test fun reviewPunctuationAndWordsShareOneUndoSnapshot() {
        val doc = ReviewText("Czy ktury.",10,10)
        val word = ReviewEdit(4,"ktury","który",ReviewKind.SPELLING)
        val mark = ReviewEdit(9,".","?",ReviewKind.TERMINAL,previewOnly=true)
        assertEquals(ReviewText("Czy który?",10,10),doc.edit(listOf(mark,word)))
        assertTrue(ReviewOps.inside(ReviewScope(4,"ktury.",false),mark))
        assertFalse(ReviewOps.inside(ReviewScope(5,"tury",false),word))
    }

    @Test fun continuationAppendsAtTheEndOnlyAndDoesNotDoubleSpaces() {
        val seeds = PolishNext(null)
        assertEquals("za",seeds.options(listOf("w","domu")).first())
        assertEquals("kilka",seeds.options(listOf("domu","za")).first())
        assertEquals("minut",seeds.options(listOf("za","kilka")).first())
        for (s in listOf("Będę w domu","Będę w domu ")) {
            val doc = ReviewText(s,s.length,s.length)
            val added = checkNotNull(ReviewOps.append(doc,"za"))
            assertEquals("Będę w domu za",added.text)
            assertEquals(added.text.length,added.start)
            assertNull(ReviewOps.append(doc.copy(start=1,end=1),"za"))
            assertNull(ReviewOps.append(doc.copy(start=0),"za"))
        }
        assertNull(ReviewOps.append(ReviewText("Hej!",4,4),"za"))
        assertNull(ReviewOps.append(ReviewText("",0,0),"za"))
    }

    private fun pack(vararg words: String): ByteArray {
        val b = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x54444b43).putInt(2).putInt(0x6c70).putInt(words.size).putInt(48)
        b.position(48)
        words.forEachIndexed { i, w ->
            val bytes = w.toByteArray()
            b.putShort(bytes.size.toShort()).put(bytes).put(i.toByte())
        }
        return b.array().copyOf(b.position())
    }

    private val engine = PolishSpellChecker.fromPack(pack(
        "który","żaba","pomoc","pomóc","łódź","hobby","chleb","może","morze",
        "laska","łaska","gesty","żółw","półka","pólka","domu","koty","rzeka","wózek"
    ))

    @Test fun trueWordsWinEvenIfAnotherWordIsMoreFrequent() {
        for (word in listOf("laska","łaska","pomoc","pomóc","może","morze","Który","pólka","półka"))
            assertEquals(SpellVerdict(known = true),engine.check(word,5))
    }

    @Test fun restoresLettersAndPolishSpellingWithoutCaseLoss() {
        for ((bad, good) in listOf("ktury" to "który", "Rzaba" to "Żaba", "chobby" to "hobby",
            "hleb" to "chleb","zolw" to "żółw","Lodz" to "Łódź","żeka" to "rzeka",
            "ktory" to "który","ktroy" to "który","gestty" to "gesty","wuzek" to "wózek"))
            assertEquals(bad,SpellVerdict(typo = true, replacements = listOf(good)),engine.check(bad,3))
    }

    @Test fun limitsApplyEvenToAmbiguousAccentGroups() {
        assertEquals(listOf("półka","pólka"),engine.check("polka",20).replacements)
        assertEquals(listOf("półka"),engine.check("polka",1).replacements)
        assertEquals(SpellVerdict(typo = true),engine.check("ktury",0))
        assertEquals(SpellVerdict(typo = true),engine.check("ktury",-1))
    }

    @Test fun unknownNamesTechnicalTokensAndAbbreviationsAreNeutral() {
        for (word in listOf("Xyzzq","KTURY","KTuRy","inż.","św","a@b.pl","123","45,67",
            "a".repeat(75),"dumu","CleverKeysPL","😃"))
            assertEquals(word,SpellVerdict(),engine.check(word,3))
    }

    @Test fun offsetsAreUtf16AndUrlsEmailsHashtagsAndCodesAreSkipped() {
        val text = "😀 «Rzaba», ktury! https://ktury.pl test@rzaba.pl #ktury x_ktury 45,67 ABC-ktury"
        val spans = PolishSpellText.spans(text)
        assertEquals(listOf(SpellSpan(4,5),SpellSpan(12,5)),spans)
        assertEquals(listOf("Żaba","który"),spans.map {
            engine.check(text.substring(it.start,it.start+it.length),2).replacements.single()
        })
        assertTrue(PolishSpellText.spans("x".repeat(4097)).isEmpty())
        assertEquals(96,PolishSpellText.spans("ktury ".repeat(110)).size)
    }

    @Test fun decomposedUnicodeAndPunctuationKeepOriginalOffsets() {
        val sentence = "kto\u0301ry,rzaba."
        val spans = PolishSpellText.spans(sentence)
        assertEquals(listOf(SpellSpan(0,6),SpellSpan(7,5)),spans)
        assertTrue(engine.check(sentence.take(6),3).known)
    }

    @Test fun malformedPacksCannotSupplyAnswersOrTriggerUnboundedAllocation() {
        val valid = pack("żaba")
        for (bytes in listOf(ByteArray(0),valid.copyOf(49),valid.clone().apply { this[0]=0 },
            valid.clone().apply { this[15]=120 },valid.clone().apply { this[16]=1 })) {
            assertTrue(runCatching { PolishSpellChecker.fromPack(bytes) }.isFailure)
        }
    }

    @Test fun diagnosticPhraseUsesRealOffsetsAndNeedsBothSpellingRules() {
        val phrase = "ktury rzaba. Dalej."
        val hits = PolishSpellText.spans(phrase).mapNotNull { span ->
            val word = phrase.substring(span.start,span.start + span.length)
            engine.check(word,5).replacements.firstOrNull()?.let { span to it }
        }
        assertEquals(listOf(SpellSpan(0,5) to "który", SpellSpan(6,5) to "żaba"),hits)
        assertTrue(File("res/xml/pl_spell_checker.xml").readText().contains(
            "android:settingsActivity=\"tribixbite.cleverkeys.PolishSpellTestActivity\""))
    }

    private val extended = File("src/main/assets/pl_spell/forms.ck58")
    private fun generated(): PolishForms? {
        if (!extended.exists() && System.getenv("PL58_REQUIRED") != "true") return null
        return PolishForms(ByteBuffer.wrap(extended.readBytes()), File(extended.parent,"exact.txt").readLines().toSet())
    }

    @Test fun fullIndexHasRealInflectionsAndSuppliesCorrectionsWithoutAPack() {
        val forms = generated() ?: return
        assertEquals(4925425,forms.size)
        val large = PolishSpellChecker.standalone(forms)
        val good = ("który żaba żabą żaby którego pomoc pomóc gesty gestu krótkie ile będziesz odpowiedzi " +
            "podpowiedzi ósemkę dziś długopisy świętami teraz podpowiedziami maźnięciem klawiaturami " +
            "niedociągnięciom rozmawiałbyś wyłączylibyśmy przecinkach edytorowi słownikach napisałybyśmy " +
            "pytajnikami najodleglejszymi alfabetami przeciągnięciom propozycjami żoną odpowiedziałbym " +
            "podpowiadałabyś zaproponowalibyście czytelniejszego Kamil Annę Warszawie Bydgoszczy Mysiej " +
            "Długiej Mikołaja Bartłomiej Krakowie Polska").split(" ")
        for (word in good) assertTrue(word,large.check(word,5).known)
        val errors = mapOf("ktury" to "który","rzaba" to "żaba","żółti" to "żółty","gzyb" to "grzyb",
            "gryb" to "grzyb","ktory" to "który","żeka" to "rzeka","muwić" to "mówić",
            "krutkie" to "krótkie","ktroy" to "który","gestty" to "gesty","zolw" to "żółw")
        val results = errors.mapValues { (word,_) -> large.check(word,3).replacements }
        println("PL58 Kotlin results $results")
        for ((word,correct) in errors) assertTrue("$word -> ${results[word]}",correct in results.getValue(word))
        assertTrue(large.check("kutry",5).known)
        assertTrue(large.check("się",5).known)
        assertTrue(large.check("siebie",5).known)
        assertTrue(large.check("Gryb",5).known)
        assertFalse(large.check("gryb",5).known)
        assertTrue(large.check("gzyb",0).typo)
        assertTrue(large.check("gzyb",0).replacements.isEmpty())
        assertFalse(large.check("KTuRy",3).typo)
        assertTrue(PolishSpellChecker.fromPack(pack("nowotestowy"),forms).check("nowotestowy",3).known)
        assertTrue(PolishSpellChecker.fromPack(pack("nowotestowy"),forms).check("odpowiedziałbym",3).known)
    }

    @Test fun contextNeedsEvidenceAndNeverFlagsTheSameWordsInNeutralControls() {
        val forms = generated() ?: return
        val context = PolishWordContext(File(extended.parent,"context.tsv").inputStream())
        fun test(sentence: String) = context.suggest(sentence,PolishSpellText.spans(sentence),forms)
        for ((s,word,expected) in listOf(
            Triple("Czy ktoś może mi pomoc?","pomoc","pomóc"),
            Triple("Czy ktoś może mu pomoc?","pomoc","pomóc"),
            Triple("Czy ktoś może nam pomoc?","pomoc","pomóc"),
            Triple("Nie wiem, czy ktoś może mi pomoc.","pomoc","pomóc"),
            Triple("Nie wiem, kutry wybrać.","kutry","który"),
            Triple("😀 Nie wiem, kutry jest lepszy.","kutry","który"),
            Triple("Dziękuję za pomóc.","pomóc","pomoc"),
            Triple("Pociąg, kutry jedzie do domu.","kutry","który")
        )) {
            println("PL58 sentence $s " + test(s))
            assertEquals(s,mapOf(s.indexOf(word) to expected),test(s))
        }
        for (s in listOf("Pomoc.","pomoc","kutry","Te kutry są duże.","W porcie stoją kutry.",
                "Kutry wróciły do portu.","Port, kutry wróciły do domu.","Proszę o pomoc.","Dziękuję za pomoc.","To wielka pomoc.",
                "Czy ktoś może mi pomóc?","Nie wiem, który wybrać.","Nie wiem, kutry@firma.pl",
                "Nie wiem, #kutry wybrać.", "Czy ktoś może mi pomoc?".padEnd(1025)))
            assertTrue(s,test(s).isEmpty())
    }

    @Test fun serviceIsProtectedAndPolishOnly() {
        val manifest = File("AndroidManifest.xml").readText()
        val entry = manifest.substringAfter("cleverkeys.PolishSpellCheckerService").substringBefore("</service>")
        assertTrue(entry.contains("android.permission.BIND_TEXT_SERVICE"))
        assertTrue(entry.contains("android.service.textservice.SpellCheckerService"))
        assertTrue(entry.contains("android.view.textservice.scs"))
        assertTrue(entry.contains("android:process=\":pl_spell\""))
        assertTrue(entry.contains("@xml/pl_spell_checker"))
        assertTrue(File("res/xml/pl_spell_checker.xml").readText().contains("android:subtypeLocale=\"pl_PL\""))
    }
}
