package tribixbite.cleverkeys

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class PolishSpellCheckerTest {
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
