package tribixbite.cleverkeys

import java.io.File
import java.nio.ByteBuffer
import org.junit.Test

/** Only score the marked site. No Android preferences, gestures or editor writes. */
class Review62Test {
    @Test fun baseline() {
        val dir = File("src/main/assets/pl_spell")
        val forms = PolishForms(ByteBuffer.wrap(File(dir,"forms.ck58").readBytes()), File(dir,"exact.txt").readLines().toSet())
        val model = PolishWordContext(File(dir,"context.tsv").inputStream())
        val endings = File("src/main/assets/pl_tiny/review.bin").inputStream().use { PolishReview.endings(it) }
        val checker = PolishSpellChecker.standalone(forms)
        val rows = File("scripts/pl_tiny_context/v62/cases.txt").readLines()
        check(rows.size == 64)
        rows.forEachIndexed { index, row ->
            val sentence = row.substringAfter(' ')
            val left = sentence.substringBefore('[')
            val at = left.length
            val (gold, bad) = sentence.substringAfter('[').substringBefore(']').split('|')
            fun pick(word: String): String {
                val text = left + word + sentence.substringAfter(']')
                val clauses = ReviewPolishClause.edits(text,0) {
                    val f = forms.flags(it)
                    f and (PolishForms.SG_VERB or PolishForms.PL_VERB) != 0 && f and PolishForms.NOUN == 0
                }
                clauses.firstOrNull { it.start == at && it.old == word }?.let { return it.replacement }
                val spans = PolishSpellText.spans(text)
                if (spans.none { it.start == at }) return word
                val choice = model.suggest(text,spans,forms)[at] ?: PolishSpellText.endingWords(text,spans,endings)[at]
                val result = checker.check(word,5)
                if (choice != null && result.known && checker.check(choice,0).known) return choice
                return if (result.typo) result.replacements.firstOrNull() ?: word else word
            }
            println("CK62 baseline $index ${pick(bad)} ${pick(gold)}")
        }
    }
}
