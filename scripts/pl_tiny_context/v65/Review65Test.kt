package tribixbite.cleverkeys

import java.io.File
import org.junit.Test

/** Only public text. Exercise the same Kotlin code and local weights as the APK. */
class Review65Test {
    @Test fun replayInternalCommas() {
        val assets = File("src/main/assets/pl_tiny")
        val model = PolishReview.punctuation(assets.resolve("review.bin").inputStream(),
            assets.resolve("v5.bin").inputStream())
        val rows = File("sign65.tsv").readLines().filter {
            it.substringBefore('\t') in setOf("normal","complex","questions")
        }
        check(rows.size == 835)
        var needed = 0
        var hits = 0
        var extra = 0
        var directHits = 0
        var directExtra = 0
        for (row in rows) {
            val text = row.substringAfter('\t')
            val gold = mutableSetOf<Int>()
            for ((i,c) in text.withIndex()) if (c == ',') gold.add(i-gold.size)
            val bare = text.replace(",","")
            val candidates = model.suggest(ReviewScope(0,bare,true)).filter { it.kind == ReviewKind.COMMA }
            val marked = candidates.map { it.start }.toSet()
            check(marked.size == candidates.size)
            val words = bare.dropLast(1).split(" ")
            var offset = words.first().length
            for (i in 1 until words.size) {
                val rule = PolishKeys.boundary(words,i)
                if (rule == true) {
                    check(offset in marked)
                    if (offset in gold) directHits++ else directExtra++
                }
                if (rule == false) check(offset !in marked)
                offset += words[i].length+1
            }
            needed += gold.size
            hits += marked.intersect(gold).size
            extra += (marked-gold).size
        }
        check(needed == 583)
        println("CK67 comma replay sentences="+rows.size+" needed="+needed+" hits="+hits+" extra="+extra+
            " directHits="+directHits+" directExtra="+directExtra)
    }

    @Test fun checkExistingMarks() {
        val assets = File("src/main/assets/pl_tiny")
        val model = PolishReview.punctuation(assets.resolve("review.bin").inputStream(),
            assets.resolve("v5.bin").inputStream())
        fun hints(text: String): List<ReviewEdit> {
            val doc = ReviewText(text,text.length,text.length)
            val history = ReviewHistory()
            history.observe(ReviewText("",0,0))
            history.observe(doc)
            val edits = model.suggest(ReviewScope(0,text,true)).filter { it.kind == ReviewKind.TERMINAL }
            check(edits.all { it.previewOnly && it.old.length == 1 && ReviewOps.valid(doc,it) })
            check(history.plan(doc,edits,true).isEmpty())
            return edits
        }
        val groups = File("sign65.tsv").readLines().groupBy({ it.substringBefore('\t') },{ it.substringAfter('\t') })
        check(groups.values.sumOf { it.size } == 1243)
        for ((group,lines) in groups) {
            var cleanHints = 0
            var periods = 0
            var questions = 0
            var periodHits = 0
            var questionHits = 0
            for (s in lines) {
                val paused = group == "pause"
                val body = if (paused) s else s.dropLast(1)
                for (tail in listOf("", " ", "  ", "\n", "!", "…", "...", "?!"))
                    check(hints(body+tail).isEmpty())
                if (paused) continue
                if (hints(s).isNotEmpty()) cleanHints++
                val question = s.endsWith('?')
                if (question) questions++ else periods++
                val wrong = body + (if (question) "." else "?")
                val marks = hints(wrong)
                if (marks.isEmpty()) continue
                val edit = marks.single()
                val doc = ReviewText(wrong,wrong.length,wrong.length)
                check(ReviewOps.replace(doc,edit,edit.replacement,false) == ReviewText(s,s.length,s.length))
                if (question) questionHits++ else periodHits++
            }
            println("CK65 $group rows=${lines.size} cleanHints=$cleanHints periodHits=$periodHits/$periods questionHits=$questionHits/$questions")
        }
    }
}
