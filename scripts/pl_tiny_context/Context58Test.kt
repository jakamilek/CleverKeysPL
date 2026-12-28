package tribixbite.cleverkeys

import java.io.File
import java.nio.ByteBuffer
import org.junit.Test

/** Separate from training and application assets. Aggregate results only. */
class Context58Test {
    @Test fun heldOut() {
        val dir = File("src/main/assets/pl_spell")
        val forms = PolishForms(ByteBuffer.wrap(File(dir,"forms.ck58").readBytes()), File(dir,"exact.txt").readLines().toSet())
        val model = PolishWordContext(File(dir,"context.tsv").inputStream())
        val spelling = PolishSpellChecker.standalone(forms)
        val data = File("heldout58.txt").readLines().distinct()
        val cases = mapOf("który" to "kutry", "pomóc" to "pomoc", "pomoc" to "pomóc")
        val total = mutableMapOf<String,Int>()
        val recovered = mutableMapOf<String,Int>()
        var count = 0
        var context = 0
        var marked = 0
        var known = 0
        var sentences = 0
        var skipped = 0
        var ns = 0L
        var swaps = 0
        var top1 = 0
        var top3 = 0
        for (text in data) {
            val spans = PolishSpellText.spans(text)
            val then = System.nanoTime()
            val changes = model.suggest(text,spans,forms)
            ns += System.nanoTime()-then
            if (changes.isNotEmpty()) sentences++
            context += changes.size
            for (s in spans) {
                count++
                val word = text.substring(s.start,s.start+s.length)
                val result = spelling.check(word,3)
                if (result.known) known++
                if (result.typo) marked++
                val bad = cases[word]
                if (bad != null) {
                    val corrupted = text.replaceRange(s.start,s.start+s.length,bad)
                    if (corrupted in data) { skipped++; continue }
                    val fix = model.suggest(corrupted, PolishSpellText.spans(corrupted),forms)
                    total[word] = (total[word] ?: 0)+1
                    if (fix[s.start] == word) recovered[word] = (recovered[word] ?: 0)+1
                }
                if (word.length in 5..24 && word.all { it.isLowerCase() } && result.known) {
                    val i = word.length/2
                    if (word[i] == word[i-1]) continue
                    val perturbed = word.substring(0,i-1)+word[i]+word[i-1]+word.substring(i+1)
                    val response = spelling.check(perturbed,3)
                    if (response.known) continue
                    swaps++
                    if (response.replacements.firstOrNull() == word) top1++
                    if (word in response.replacements) top3++
                }
            }
        }
        check(data.size > 1000 && count > 5000 && swaps > 1000)
        println("PL58 audit LFG unique sentences="+data.size+" eligible="+count+" known="+known+" spellingFlags="+marked)
        println("PL58 audit context flaggedSentences="+sentences+" flaggedWords="+context+" timeNs="+ns)
        println("PL58 audit real-word corruptions samples="+total+" restored="+recovered+" skipped="+skipped)
        println("PL58 audit transposed eligible="+swaps+" top1="+top1+" top3="+top3)
    }
}
