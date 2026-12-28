package tribixbite.cleverkeys

import org.junit.Assert.*
import org.junit.Test

class PolishSpellTargetTest {
    private fun at(s: String, a: Int, b: Int = a) = PolishSpellTarget.locate(s,0,a,b)

    @Test fun requestsRequireExplicitSelection() {
        for (i in 0..11) assertFalse(PolishSpellTarget.explicitSelection(i,i))
        assertFalse(PolishSpellTarget.explicitSelection(-1,4))
        assertFalse(PolishSpellTarget.explicitSelection(0,2))
        assertFalse(PolishSpellTarget.explicitSelection(0,49))
        assertTrue(PolishSpellTarget.explicitSelection(6,11))
        assertTrue(PolishSpellTarget.explicitSelection(11,6))
        assertNull(at("ktury rzaba",6,10))
        assertNull(at("ktury rzaba",0,11))
        assertEquals("rzaba",at("ktury rzaba",11,6)?.word)
    }

    @Test fun bothTyposAtAnyPosition() {
        val s = "ktury rzaba"
        for (i in 0..5) assertEquals("ktury",at(s,i)?.word)
        for (i in 6..11) assertEquals("rzaba",at(s,i)?.word)
    }

    @Test fun previousWordRetainsItsDecimalFreePunctuationAndSpaces() {
        for (tail in listOf(" ",", ",". ","!","?","\u00a0","… ")) {
            val text = "To rzaba" + tail
            val doc = ReviewText(text,text.length,text.length)
            val corrected = checkNotNull(at(text,text.length)).edit(doc,"żaba")
            assertEquals(ReviewText("To żaba" + tail,text.length-1,text.length-1),corrected)
        }
    }

    @Test fun replacingAnInteriorWordDoesNotEatNeighbours() {
        val doc = ReviewText("Ala ma rzaba, a ja nie.",8,8)
        val match = checkNotNull(at(doc.text,8))
        assertEquals(ReviewText("Ala ma żaba, a ja nie.",11,11),match.edit(doc,"żaba"))
    }

    @Test fun selectAWholeWordEvenBackwards() {
        val t = "ktury rzaba?"
        val range = checkNotNull(at(t,11,6))
        assertEquals(ReviewText("ktury żaba?",10,10),range.edit(ReviewText(t,11,6),"żaba"))
        assertNull(at(t,6,9))
        assertNull(at(t,0,11))
    }

    @Test fun supersededOrMovedOffersNeverApply() {
        val t = "ktury ktury"
        val hit = checkNotNull(at(t,1))
        assertNull(hit.edit(ReviewText(t,7,7),"który"))
        assertNull(hit.edit(ReviewText("ktury inny",1,1),"który"))
        assertNull(hit.edit(ReviewText("ktory ktury",1,1),"który"))
        assertNull(hit.edit(ReviewText(t,1,1),"dwa słowa"))
    }

    @Test fun androidSurroundingOffsetsAgreeWithFullDocumentAndEmoji() {
        val t = "tekst ".repeat(20) + "😀 rzaba, " + "dalej ".repeat(20)
        val caret = t.indexOf("rzaba")+3
        val w = PolishSpellTarget.WINDOW
        val hit = checkNotNull(PolishSpellTarget.locate(t.substring(caret-w,caret+w),caret-w,w,w))
        assertEquals(at(t,caret),hit)
        assertEquals(t.indexOf("rzaba"),hit.start)
        assertEquals(t.replace("rzaba","żaba"),hit.edit(ReviewText(t,caret,caret),"żaba")?.text)
    }

    @Test fun skipTechnicalTokensAndInvalidPositions() {
        for (t in listOf("45,67", "a@rzaba.pl", "https://rzaba.pl", "ktury_12", "#rzaba", "a-ktury",
            "x".repeat(49),"ktury\n","rzaba    ")) assertNull(t,at(t,t.length))
        assertNull(at("ktury",-1))
        assertNull(at("ktury",2,6))
        assertNull(PolishSpellTarget.locate("ktury",-1,3,3))
    }
}
