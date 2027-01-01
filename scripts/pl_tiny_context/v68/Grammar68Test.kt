package tribixbite.cleverkeys

import java.io.File
import java.nio.ByteBuffer
import org.junit.Test

/** Only public corpora and checked-in examples. Compare the same boundaries on each pass. */
class Grammar68Test {
    private val dir = File("src/main/assets/pl_spell")
    private val forms = PolishForms(ByteBuffer.wrap(dir.resolve("forms.ck58").readBytes()), emptySet())
    private val tiny = File("src/main/assets/pl_tiny")
    private val model = PolishReview.punctuation(tiny.resolve("review.bin").inputStream(),
        tiny.resolve("v5.bin").inputStream())

    @Test fun addressAndParticipleAtOffsets() {
        val references = listOf("Dzień dobry, panie Kamilu.", "Dziękuję, panie profesorze.",
            "Jak się czujesz, Aniu?", "Czy możesz, Kamilu, mi pomóc?", "Panie Kamilu, proszę usiąść.",
            "Wracając do domu, spotkałem kolegę.", "Te panie przyszły wcześniej.",
            "Dziękuję pani za pomoc.", "Rozmawiałem o Kamilu.", "Szanowni Państwo!",
            "Witam państwa serdecznie.", "Nie lubię szpinaku.", "Nie wiem z kim.")
        val prefix = "Wiadomość.\n"
        for (reference in references) {
            for (raw in listOf(reference,reference.replace(",",""),reference.replaceFirst(",",""),
                    reference.reversed().replaceFirst(",","").reversed()).distinct()) {
                val changes = mutableListOf<ReviewEdit>()
                PolishPunctuation.analyze(raw,prefix.length,forms::flags).apply(changes)
                val before = prefix+raw
                val result = ReviewText(before,before.length,before.length).edit(changes.filterNot { it.previewOnly })
                check(result.text == prefix+reference && changes.none { it.previewOnly }) {
                    "CK70 CHECK offset $raw -> ${result.text} $changes"
                }
            }
        }
        for (raw in listOf("Dzień dobry panie Kam","Te panie","Jutro w","Kamilu","Panie Kamilu",
                "Nie mam", "Dzień dobry", "Pani Anno", "Tak naprawdę nie wiem.",
                "Ważne jest to pytanie.", "Ich wyniki poznamy w przyszłym tygodniu.",
                "Tak spędziliśmy całe lato.", "Nie lubię cukru.", "Idę do domu.")) {
            val changes = mutableListOf<ReviewEdit>()
            PolishPunctuation.analyze(raw,0,forms::flags).apply(changes)
            check(changes.isEmpty()) { "CK70 CHECK partial $raw $changes" }
        }
    }

    @Test fun exampleListsAndLongerRelatives() {
        val references = listOf("Kup owoce, jak: jabłka, gruszki i śliwki.",
            "Kup owoce, jak jabłka, gruszki i śliwki.",
            "Dom był duży, jasny i wygodny.", "Dom, który kupiłem wczoraj, jest gotowy.",
            "Przyjedziesz jutro, mamo?", "Widziałem duży biały samochód.",
            "Był szybki jak wiatr.", "To jest nowy budynek mieszkalny.",
            "Telefon: numer prywatny.", "Jasne jak słońce.")
        for (reference in references) {
            val bare = if (':' in reference) reference.replace(", jak:", " jak:") else reference.replace(",","")
            for (raw in listOf(bare,reference,reference.replace("wczoraj,","wczoraj"))) {
                val marks = mutableListOf<ReviewEdit>()
                PolishPunctuation.analyze(raw,0,forms::flags).apply(marks)
                val result = ReviewText(raw,raw.length,raw.length).edit(marks)
                println("CK70 list $raw -> ${result.text} $marks")
                check(result.text == reference) { "CK70 CHECK expected $reference got ${result.text}" }
            }
        }
    }

    @Test fun incrementalConjunctionsKeepTheirInternalSpaces() {
        val samples = listOf("Wyjdę, pod warunkiem że przestanie padać.",
            "Pojadę, pod warunkiem że będzie ciepło.",
            "Przyjechałem, mimo że padał deszcz.")
        for (reference in samples) for (sgjp in listOf(false,true)) {
            val prefix = "Gotowe.\n"
            var value = prefix
            fun doc() = ReviewText(value,value.length,value.length)
            val history = ReviewHistory()
            history.observe(doc())
            val words = reference.dropLast(1).replace(",","").split(" ")
            for ((i,word) in words.withIndex()) {
                history.recordSwipe(value.length,listOf(word))
                value += word+" "
                val before = doc()
                history.observe(before)
                val marks = model.suggest(requireNotNull(ReviewScope.paused(before))).toMutableList()
                val raw = marks.filter { it.kind == ReviewKind.COMMA }.map { it.start-prefix.length }
                val sentence = value.removePrefix(prefix)
                val plan = PolishPunctuation.analyze(sentence,prefix.length) { if (sgjp) forms.flags(it) else 0 }
                plan.apply(marks)
                val changes = history.plan(before,marks,false).filter { it.kind == ReviewKind.COMMA }
                val after = before.edit(changes)
                if (changes.isNotEmpty()) history.committed(after,changes,true)
                value = after.text
                val current = value.removePrefix(prefix)
                println("CK6101 sgjp=$sgjp step=$i raw=$raw result=$current")
                if (word == "że") check(current == reference.substringBefore(" że ")+" że ") { current }
                check(current.replace(",","") == words.take(i+1).joinToString(" ")+" ") { value }
                check(current.none { it == ',' } || reference.startsWith(current.trimEnd())) { value }
            }
            check(value.trimEnd()+"." == prefix+reference) { value }
        }
        // Even a positive vote from another stage must not split a phrase.
        for (text in listOf("Wyjdę pod warunkiem że", "Wyjdę pod warunkiem że ",
                "Wyjdę pod warunkiem że prze", "Pod warunkiem że ", "Pójdę mimo że ")) {
            val at = text.indexOf(" że")
            val marks = mutableListOf(ReviewEdit(at,"",",",ReviewKind.COMMA))
            PolishPunctuation.analyze(text,0) { 0 }.apply(marks)
            check(marks.none { it.start == at }) { "$text $marks" }
        }
        val typed = "Wyjdę pod warunkiem, że przestanie padać."
        val moves = mutableListOf<ReviewEdit>()
        PolishPunctuation.analyze(typed,0,forms::flags).apply(moves)
        check(moves.size == 1 && moves.single().previewOnly)
        check(ReviewText(typed,typed.length,typed.length).edit(moves).text == samples.first())
    }

    @Test fun nounEvidenceForConfusableSwipes() {
        val genitives = listOf("panią","pisania","podania","pisanie","panie")
        val neuters = listOf("panie","podanie","pisanie","pytanie","panią")
        fun choices(before: String, slate: List<String>) =
            forms.expandedNouns(before+slate.first(),before.length,slate)
        check(choices("Wracam do ",genitives) == listOf("pisania","podania"))
        check(choices("To jest moje ",neuters) == listOf("podanie","pisanie","pytanie"))
        check(choices("To było nasze ",neuters) == listOf("podanie","pisanie","pytanie"))
        for (prefix in listOf("Rozmawiam z ","Widzę ","Wracam do, ","do\n","samochodo "))
            check(choices(prefix,genitives).isEmpty()) { prefix }
        for (prefix in listOf("Te ","To są moje ","Dzień dobry, ","To jest, moje ","To jest\nmoje "))
            check(choices(prefix,neuters).isEmpty()) { prefix }
        check(choices("Wracam do ",listOf("pisania","podania")).isEmpty())
        check(choices("Wracam do ",listOf("panią","pani","panien","pytanie")).isEmpty())
        check(choices("To jest moje ",listOf("panie","zadanie","zdanie")).isEmpty())
        check(choices("To jest moje ",listOf("panie")).isEmpty())
        println("CK612 SGJP verified alternatives and abstentions")
        check(forms.flags("panią") and PolishForms.GEN == 0)
        check(forms.flags("panie") and PolishForms.NEUT == 0)
        check(forms.flags("podania") and PolishForms.GEN != 0)
        check(forms.flags("podanie") and PolishForms.NEUT != 0)
    }

    @Test fun sentenceRulesAndRestoration() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val prefix = "Start.\n"
        val pairs = listOf(
            "Jadę do Warszawa." to "Jadę do Warszawy.",
            "Jadę do Kraków." to "Jadę do Krakowa.",
            "Mieszkam w warszawie." to "Mieszkam w Warszawie.",
            "Rozmawiam z dobrym kolega." to "Rozmawiam z dobrym kolegą.",
            "Widzę piękna kobietę." to "Widzę piękną kobietę.",
            "Dzieci bawi się na dworze." to "Dzieci bawią się na dworze.",
            "Dzieci idzie do domu." to "Dzieci idą do domu.",
            "To nieprawidłowe." to "To nieprawidłowe.",
            "Niewiem jak wrócić." to "Nie wiem jak wrócić.",
            "To nie dobry pomysł." to "To niedobry pomysł.",
            "Dla mi to ważne." to "Dla mnie to ważne.",
            "Wracam do do domu." to "Wracam do domu.",
            "Podaj mi mi wodę." to "Podaj mi wodę.",
            "Rozmawia że mną." to "Rozmawia ze mną.",
            "To prof Kowalski." to "To prof. Kowalski.",
            "To art 15." to "To art. 15.",
            "Było 29 lutego 2024r i 5km." to "Było 29 lutego 2024 r. i 5 km.",
            "Masa 2,5kg." to "Masa 2,5 kg.",
            "Waga 5kg i 3kg." to "Waga 5 kg i 3 kg.")
        val controls = listOf("Pomóż mi proszę.", "Rozmawiam ze znajomym.", "Jadę do Warszawy.",
            "Dzieci bawią się na dworze.", "Dziecko bawi się.", "Do miłego zobaczenia.",
            "Dzieci nauczyciel uczy.", "Ten dom jest bardzo bardzo duży.", "Wiem że wracasz.",
            "To nie dobry lecz zły wybór.", "Nie wolno.", "Nie wiem.", "Niedziela.",
            "To jest 29 lutego 2023r.", "https://test.pl/5km", "a@5km.pl", "Kod X5kg.",
            "Mam 5 m.", "Piszemy w domu.", "Na pewno.", "Moje miasto.", "To jest to.",
            "Pan Niewiem wrócił.", "To nie dobry, lecz zły wybór.", "Nieład.", "Nieprawda.")
        val failures = mutableListOf<String>()
        for ((raw,expected) in pairs + controls.map { it to it }) {
            val marks = PolishLanguage615.edits(raw,prefix.length,forms,index)
            val s = prefix+raw
            val doc = ReviewText(s,s.length,s.length)
            val result = doc.edit(marks)
            if (result.text != prefix+expected) failures.add("$raw -> ${result.text.drop(prefix.length)}")
            check(marks.all { it.previewOnly && ReviewOps.valid(doc,it) })
            check(result.end == result.text.length)
            for (e in marks) {
                val changed = checkNotNull(ReviewOps.replace(doc,e,e.replacement,false))
                val undo = e.copy(old=e.replacement,replacement=e.old)
                check(ReviewOps.replace(changed,undo,e.old,false) == doc)
                if (ReviewOps.phrase(e)) check(ReviewOps.replace(doc,e,"x",false) == null)
            }
        }
        println("CK615 language "+(pairs.size+controls.size)+" errors "+failures)
        check(failures.isEmpty()) { failures }
    }

    @Test fun syntaxAndCommasTogether() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val examples = listOf("Padał deszcz, ulice były mokre.", "Kupiłem chleb, mleko, masło i ser.",
            "Kamil, mój sąsiad, kupił samochód.", "Ten samochód, moim zdaniem, jest za drogi.",
            "Szedłem powoli, trzymając ręce w kieszeniach.", "Kupię albo samochód, albo motocykl.",
            "Wiem, że jeśli przyjedziesz, wszystko się uda.", "Droga, którą jechałem, była pusta.",
            "To mój sąsiad kupił samochód.", "Kupiłem chleb i mleko.", "Czekam na autobus.",
            "Stoję przed domem i patrzę w niebo.", "Jest silny jak niedźwiedź.",
            "Sprawdzam wszystko co godzinkę.", "Nie było mnie w domu, wobec tego nie odebrałem przesyłki.")
        val failures = mutableListOf<String>()
        for (reference in examples) for (raw in listOf(reference,reference.replace(",","")).distinct()) {
            val marks = mutableListOf<ReviewEdit>()
            PolishPunctuation.analyze(raw,0,forms::flags).apply(marks)
            val result = ReviewText(raw,raw.length,raw.length).edit(marks)
            if (result.text != reference) failures.add("$raw -> ${result.text}")
        }
        val raw = "Wiem że dzieci bawi się na dworze."
        val merged = mutableListOf<ReviewEdit>()
        PolishLanguage615.merge(merged,PolishLanguage615.edits(raw,0,forms,index))
        PolishPunctuation.analyze(raw,0,forms::flags).apply(merged)
        val result = ReviewText(raw,raw.length,raw.length).edit(merged)
        if (result.text != "Wiem, że dzieci bawią się na dworze.") failures.add(result.text)
        println("CK615 punctuation errors "+failures)
        check(failures.isEmpty()) { failures }
    }

    @Test fun contextualSlates() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val verbs = listOf("Pisał","Podał","Padał")
        val results = mutableListOf<String>()
        for ((raw,slate,target) in listOf(
            Triple("Pisał mi rękę.",verbs,"Podał"),
            Triple("Padał mi rękę.",verbs.reversed(),"Podał"),
            Triple("Podał deszcz.",listOf("Podał","Padał"),"Padał"),
            Triple("Podał śnieg.",listOf("Podał","Padał"),"Padał"),
            Triple("Podał list.",listOf("Podał","Pisał"),null),
            Triple("Pisał mi książkę.",verbs,null),
            Triple("Pisał mi rękę.",listOf("Pisał","Podał","Przekazał"),null),
            Triple("Pisał mi rękę.",listOf("Pisał","Pisała","Padał","Pisałem","Pisały","Podał"),null),
            Triple("Podał mi list.",listOf("Podał","Pisał"),null),
            Triple("Pisał do mnie wczoraj.",verbs,null),
            Triple("Pisał mi rękę.",listOf("Pisał","Padał"),null),
            Triple("Pisał, mi rękę.",verbs,null),
            Triple("Złożyłem pisanie o pracę.",listOf("pisanie","podanie"),"podanie"),
            Triple("Lubię pisanie wiadomości.",listOf("pisanie","podanie"),null))) {
            val ms = Regex("""\p{L}+""").findAll(raw).toList()
            val out = index.gesture(raw,ms,ms.indexOfFirst { it.value == slate.first() },slate,forms)
            if (out != target) results.add("$raw -> $out")
        }
        println("CK615 gesture errors "+results)
        check(results.isEmpty()) { results }
    }

    @Test fun explicitChoiceAndMultilinePreview() {
        val history = ReviewHistory()
        fun doc(s: String) = ReviewText(s,s.length,s.length)
        val before = doc("Pisał ")
        history.observe(before)
        history.recordSwipe(0,listOf("Pisał","Podał"))
        check(history.slates(before).size == 1)
        history.recordSwipe(0,emptyList())
        val after = doc("Pisał mi rękę.")
        history.observe(after)
        check(history.slates(after).isEmpty())
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val raw = doc("do Warszawa.\nmasa 5kg.")
        val marks = ReviewScope.parts(raw.text).flatMap {
            PolishLanguage615.edits(raw.text.substring(it),it.first,forms,index)
        }
        history.observe(raw)
        check(marks.size == 2 && marks.all { it.previewOnly })
        check(ReviewOps.markedScope(raw,raw,marks)?.text == raw.text)
        check(history.plan(raw,marks,true).isEmpty())
        val edited = raw.edit(marks)
        check(edited == doc("do Warszawy.\nmasa 5 kg."))
        history.committed(edited,marks,false)
        check(edited.edit(history.entries.map { it.edit }) == raw)
        history.clear()
        history.observe(raw)
        history.ignore(marks.last())
        history.observe(raw)
        check(history.blocked(marks.last()) && !history.blocked(marks.first()))
        println("CK615 explicit choice, two lines, undo and rejection OK")
    }

    @Test fun proposalsSurviveLineBreaks() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val examples = listOf("Jadę do warszawa." to "Jadę do Warszawy.",
            "Dzieci bawi się" to "Dzieci bawią się",
            "Niewiem jak wrócić" to "Nie wiem jak wrócić",
            "Masa 2,5kg." to "Masa 2,5 kg.")
        for (sep in listOf("\n"," \n","\r\n"," \r\n")) {
            val prefix = "Padał deszcz, ulice były mokre."+sep
            val raw = prefix+examples.joinToString(sep) { it.first }+sep
            val doc = ReviewText(raw,raw.length,raw.length)
            val marks = ReviewScope.parts(raw).flatMap {
                PolishLanguage615.edits(raw.substring(it),it.first,forms,index)
            }
            check(marks.size == 4 && marks.all { it.previewOnly && ReviewOps.valid(doc,it) }) { marks }
            val edited = doc.edit(marks)
            check(edited.text == prefix+examples.joinToString(sep) { it.second }+sep) { edited }
            val h = ReviewHistory()
            h.observe(doc)
            h.committed(edited,marks,false)
            check(edited.edit(h.entries.map { it.edit }) == doc)
        }
        for (text in listOf("Jadę do szkoły.", "Wracam do domu.", "To warszawa.",
                "Jadę do miasta rodzinnego.", "Jadę do pracy.", "do\nwarszawa", "Dzieci\nbawi się")) {
            val edits = PolishLanguage615.edits(text,0,forms,index)
            check(edits.isEmpty()) { "$text $edits" }
        }
        println("CK6151 four proposals, CRLF, LF, trailing spaces and controls OK")
    }

    @Test fun subjectAfterVerb() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val controls = listOf("Dzieci bawi mama", "Dzieci bawi klaun.", "Dzieci bawi ich mama.",
            "Dzieci bawi dziś tata.", "Dzieci nie bawi ten film.", "Dzieci bawi Anna.",
            "Dzieci bawi w parku klaun.", "Dzieci bawią mamę.", "Dzieci bawią się.",
            "Wiem, że dzieci bawi mama.", "Psy goni kot.", "Psy goni mały kot.",
            "Psy goni samochód.", "Psy gonią kota.", "Dzieci uczy nauczyciel.",
            "Dzieci prowadzi nauczycielka.", "Dzieci widzi lekarz.", "Dzieci bawi ona.")
        val fixes = listOf("Dzieci bawi się" to "bawią", "Dzieci nie bawi się." to "bawią",
            "Dzieci bawi się na dworze." to "bawią", "Psy goni kota." to "gonią",
            "Psy goni piłkę." to "gonią", "Dzieci widzi mamę." to "widzą",
            "Dzieci uczy się w domu." to "uczą", "Uczniowie czyta książkę." to "czytają")
        val errors = mutableListOf<String>()
        for ((raw,expected) in fixes + controls.map { it to "" }) {
            val prefix = "Start.\n"
            val marks = PolishLanguage615.edits(raw,prefix.length,forms,index)
            val actual = marks.filter { it.ending }.map { it.replacement }
            if (actual != listOf(expected).filter { it.isNotEmpty() }) errors.add("$raw -> $marks")
            check(marks.all { it.previewOnly && ReviewOps.valid(ReviewText(prefix+raw,0,0),it) })
        }
        println("CK616 agreement controls="+controls.size+" fixes="+fixes.size+" errors="+errors)
        check(errors.isEmpty()) { errors }
    }

    @Test fun phrases617() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val prefix = "Start.\n"
        val pairs = listOf(
            "Moja samochód stoi przed domem." to "Mój samochód stoi przed domem.",
            "Mam dwa książki." to "Mam dwie książki.",
            "Widziałem piękny kobietę." to "Widziałem piękną kobietę.",
            "Dzieci poszedł do szkoły." to "Dzieci poszły do szkoły.",
            "Uczniowie poszedł do szkoły." to "Uczniowie poszli do szkoły.",
            "Rozmawiałem z moja dobra znajomą." to "Rozmawiałem z moją dobrą znajomą.",
            "Moja dobra dom stoi." to "Mój dobry dom stoi.")
        val controls = listOf("Nie mam czasu na takie rzeczy.", "Dzieci bawił klaun.",
            "Moja dobra znajoma wraca.", "Z mojej dobrej szkoły.", "Mam dwa psy.",
            "Dzieci poszły do domu.", "Dzieci bawi mama.", "Moja, dobra znajoma.",
            "Moja\nsamochód stoi.", "Mam dwa przykłady.", "www.moja.dom")
        val errors = mutableListOf<String>()
        fun review(s: String) = PolishLanguage615.edits(s,prefix.length,forms,index)
        for ((raw,expected) in pairs + (controls+pairs.map { it.second }).map { it to it }) {
            val doc = ReviewText(prefix+raw,0,0)
            val edits = review(raw)
            if (doc.edit(edits).text != prefix+expected ||
                edits.any { !it.previewOnly || !ReviewOps.valid(doc,it) }) errors.add("$raw -> $edits")
            if (edits.size == 2) {
                check(edits.map { it.groupAt }.distinct().single() == edits.first().start)
                for (one in edits) {
                    val partial = doc.edit(listOf(one))
                    val remaining = review(partial.text.removePrefix(prefix))
                    check(remaining.size == 1 && remaining.single().groupAt == -1 &&
                        partial.edit(remaining).text == prefix+expected) { "$partial $remaining" }
                }
            }
        }
        println("CK617 agreement errors=$errors")
        check(errors.isEmpty()) { errors }
    }

    @Test fun growingSentence617() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val part = ReviewScope(3,"Dzieci bawi ",true)
        check(part.stillApplies("A. Dzieci bawi  "))
        check(!part.stillApplies("A. Dzieci bawi mama."))
        check(ReviewScope(0,"Wiem.",true).stillApplies("Wiem. Dalej."))
        for ((tail,expected) in listOf("" to true,"mama." to false,"się." to true,"ich mama." to false)) {
            val edits = PolishLanguage615.edits(part.text+tail,part.offset,forms,index)
            check(edits.any { it.replacement == "bawią" } == expected) { "$tail $edits" }
        }
    }

    @Test fun punctuation617() {
        val rawExample = "Mówi o przeszłości używając czasu teraźniejszego."
        val at = rawExample.indexOf(" używając")
        val supplied = ReviewEdit(at,"",",",ReviewKind.COMMA)
        val existing = mutableListOf(supplied)
        PolishPunctuation.analyze(rawExample,0,forms::flags).apply(existing)
        check(existing == listOf(supplied)) { existing }
        for (reference in listOf("Pomogli mu, podnieśli torbę.", "Czyta książkę, ogląda film.",
                "Proszę, nie podpisuj dokumentu.", "Wiem, od kiedy pracuje.",
                "Od kiedy pracuje?", "Pojadę, o ile zdążę.", "Jest silny jak niedźwiedź.", "Sprawdzam wszystko co godzinkę.",
                "Czyta książkę i ogląda film.", "Nie wiem, jak wrócić.")) {
            for (raw in listOf(reference,reference.replace(",","")).distinct()) {
                val marks = mutableListOf<ReviewEdit>()
                PolishPunctuation.analyze(raw,0,forms::flags).apply(marks)
                val result = ReviewText(raw,0,0).edit(marks)
                println("CK617 commas $raw -> ${result.text} $marks")
                check(result.text == reference) { "$raw $marks" }
            }
        }
    }

    @Test fun pairedSlates617() {
        val index = PolishSyntax615(dir.resolve("syntax615.tsv").readText())
        val totals = sortedMapOf<String,IntArray>()
        for (line in File("slates617.tsv").readLines()) {
            val fields = line.split('\t')
            val words = fields[1].split(' ')
            val i = fields[2].toInt()
            val gold = words[i]
            val alt = fields[3]
            for (top in listOf(gold,alt)) {
                val other = if (top == gold) alt else gold
                val raw = words.toMutableList().apply { set(i,top) }.joinToString(" ")
                val ms = Regex("""\p{L}+""").findAll(raw).toList()
                val rule = index.gesture(raw,ms,i,listOf(top,other),forms)
                for ((method,choice) in listOf("rule" to rule,"left" to fields[4],"both" to fields[5])) {
                    val t = totals.getOrPut(fields[0]+" "+method) { IntArray(3) }
                    if (choice == null || choice == "-" || choice == top) t[2]++
                    else if (choice == gold) t[0]++ else t[1]++
                    if (fields[0] == "probe" && top != gold)
                        println("CK617 probe $method $raw -> $choice gold=$gold")
                }
            }
        }
        for ((key,t) in totals) println("CK617 paired $key fixed=${t[0]} harmed=${t[1]} kept=${t[2]}")
        check(totals.size == 6)
    }

    @Test fun morphology() {
        for ((word,mask) in listOf("droga" to PolishForms.FEM,"samochód" to PolishForms.MASC,
                "dziecko" to PolishForms.NEUT,"kamilu" to PolishForms.NAME_VOC,
                "wracając" to PolishForms.PARTICIPLE,"klawiatury" to PolishForms.GEN)) {
            check(forms.flags(word) and mask != 0) { word }
        }
    }

    // Same punctuation and history paths as the review strip, with context disabled.
    // Feed fixed public fixtures at once and incrementally, including a space before Enter.
    @Test fun offlineRelativeClauses() {
        val fixtures = listOf("Samochód, który kupiłem, jest sprawny.",
            "Droga, którą jechałem, była pusta.", "Wszystko, co napisałeś, jest ważne.")
        fun doc(s: String) = ReviewText(s,s.length,s.length)
        for (incremental in listOf(false,true)) {
            val history = ReviewHistory()
            var value = ""
            history.observe(doc(value))
            for ((idx,expected) in fixtures.withIndex()) {
                val bare = expected.replace(",","")
                val prefix = value
                val chunks = if (incremental) bare.dropLast(1).split(" ").map { "$it " } else listOf(bare)
                fun step() {
                    val before = doc(value)
                    history.observe(before)
                    val scope = requireNotNull(ReviewScope.paused(before))
                    val marks = model.suggest(scope).toMutableList()
                    for (r in ReviewScope.parts(scope.text).asReversed()) {
                        PolishPunctuation.analyze(scope.text.substring(r),r.first,forms::flags).apply(marks)
                    }
                    val changes = history.plan(before,marks,false)
                    if (changes.isNotEmpty()) {
                        val after = before.edit(changes)
                        history.committed(after,changes,true)
                        value = after.text
                    }
                }
                for (chunk in chunks) {
                    if (incremental) history.recordSwipe(value.length,listOf(chunk.trim()))
                    value += chunk
                    step()
                }
                if (incremental) {
                    value = value.trimEnd()+". "
                    step()
                }
                println("CK68 offline incremental=$incremental sample=$idx result="+value.removePrefix(prefix))
                check(value.trimEnd() == prefix+expected) { value }
                value += "\n"
                step()
            }
        }
    }

    // The IME usually adds a space after a swipe. A period replaces that
    // space before a delayed punctuation report arrives. Run the real SGJP
    // and light scorer through history at this point, not just the raw plan.
    @Test fun severalSwipedLinesWithLateReview() {
        fun doc(s: String) = ReviewText(s,s.length,s.length)
        val lines = listOf("Ciekawe, który to już test.", "Dobrze, że jesteś.",
            "Ważne, żeby zdążyć.", "Nie wiem, jak zacząć.", "Powiedz, o której wrócisz.",
            "Nie wiem, z kim rozmawiasz.", "Ciekawe czy nudne książki.", "Jasne jak słońce.")
        for (enter in listOf(false,true)) {
            var value = ""
            val history = ReviewHistory()
            history.observe(doc(value))
            for (expected in lines) {
                val prefix = value
                for (word in expected.dropLast(1).replace(",","").split(" ")) {
                    history.recordSwipe(value.length,listOf(word))
                    value += word+" "
                    history.observe(doc(value))
                }
                value = value.dropLast(1)+". "
                if (!enter) history.observe(doc(value))
                if (enter) value = value.dropLast(1)+"\n"
                val before = doc(value)
                history.observe(before)
                val marks = model.suggest(requireNotNull(ReviewScope.paused(before))).toMutableList()
                for (r in ReviewScope.parts(value)) {
                    PolishPunctuation.analyze(value.substring(r),r.first,forms::flags).apply(marks)
                }
                val edits = history.plan(before,marks,false).filter { it.kind == ReviewKind.COMMA }
                val after = before.edit(edits)
                if (edits.isNotEmpty()) history.committed(after,edits,true)
                value = after.text
                println("CK691 delayed enter=$enter "+value.removePrefix(prefix).trimEnd())
                check(value.trimEnd() == prefix+expected) { "edits=$edits marks=$marks actual=$value" }
                if (!enter) value += "\n"
                history.observe(doc(value))
            }
        }
    }

    @Test fun comparisonsAreNotCoordination() {
        for (text in listOf("Kupuję zarówno owoce świeże, jak i suszone.",
            "Zarówno mali, jak i duzi ucieszyli się z prezentów.", "Zarówno dziś, jak i jutro.")) {
            val bare = text.replace(",","")
            val changes = mutableListOf<ReviewEdit>()
            PolishPunctuation.analyze(bare,0,forms::flags).apply(changes)
            check(changes.single().let { it.start == text.indexOf(',') && it.replacement == "," && !it.previewOnly }) { text }
            changes.clear()
            PolishPunctuation.analyze(text,0,forms::flags).apply(changes)
            check(changes.isEmpty()) { text }
        }
        for (text in listOf("Zielone jak trawa.", "Siedzieć czy biegać?", "Czytać książki czy oglądać filmy?")) {
            val at = text.indexOf(if (" czy " in text) " czy " else " jak ")
            val changes = mutableListOf(ReviewEdit(at,"",",",ReviewKind.COMMA))
            PolishPunctuation.analyze(text,0,forms::flags).apply(changes)
            check(changes.isEmpty()) { text }
        }
    }

    @Test fun incompleteNominalQuestion() {
        // With only particles and no nominal head, wait until the thought is
        // complete and ask for confirmation. Never guess a replacement noun.
        val bare = "Ciekawe który to już też."
        val pending = mutableListOf<ReviewEdit>()
        PolishPunctuation.analyze(bare.dropLast(1),0,forms::flags).apply(pending)
        check(pending.isEmpty())
        PolishPunctuation.analyze(bare,0,forms::flags).apply(pending)
        val edit = pending.single()
        println("CK69 nominal uncertain $edit")
        check(edit.start == 7 && edit.replacement == "," && edit.previewOnly)
    }

    @Test fun evaluate() {
        val totals = sortedMapOf<String,IntArray>()
        val rows = File("scores68.tsv").readLines()
        check(rows.count { it.startsWith("UD\t") } == 835)
        var elapsed = 0L
        var cleanDeletes = 0
        for (row in rows) {
            val (group,text,scores) = row.split('\t')
            val probabilities = scores.split(" ").map { it.toFloat() }
            val gold = mutableSetOf<Int>()
            for ((i,c) in text.withIndex()) if (c == ',') gold.add(i-gold.size)
            val bare = text.replace(",","")
            val ws = bare.dropLast(1).lowercase().split(" ")
            check(ws.size == probabilities.size)
            val old = model.suggest(ReviewScope(0,bare,true)).filter { it.kind == ReviewKind.COMMA }.toMutableList()
            val clauses = ReviewPolishClause.edits(bare,0) {
                val f = forms.flags(it)
                f and (PolishForms.SG_VERB or PolishForms.PL_VERB) != 0 && f and PolishForms.NOUN == 0
            }.filter { it.kind == ReviewKind.COMMA }
            for (e in clauses) if (e !in old) old.add(e)
            val light = old.toMutableList()
            val neural = mutableListOf<ReviewEdit>()
            val rules = clauses.toMutableList()
            val deep = clauses.toMutableList()
            var pos = ws.first().length
            for (i in 1 until ws.size) {
                val rule = PolishKeys.boundary(ws,i)
                val hint = DewpointComma.candidate(pos,probabilities[i-1],true)
                if (hint != null) {
                    neural.add(hint)
                    if (rule != false && ws[i] != "ze" && !ReviewV5.letterName(ws,i) &&
                        old.none { it.start == pos }) old.add(hint)
                }
                if (rule == true && deep.none { it.start == pos }) deep.add(ReviewEdit(pos,"",",",ReviewKind.COMMA))
                if (hint != null && rule != false && ws[i] != "ze" && !ReviewV5.letterName(ws,i) &&
                    deep.none { it.start == pos }) deep.add(hint)
                if (rule == true && rules.none { it.start == pos }) rules.add(ReviewEdit(pos,"",",",ReviewKind.COMMA))
                pos += ws[i].length+1
            }
            val combined = old.toMutableList()
            // If heavy scores are present, measure agreement before changing app policy.
            val supported = combined.map { e ->
                if (e.previewOnly || neural.any { it.start == e.start } || rules.any { it.start == e.start }) e
                else e.copy(previewOnly = true)
            }.toMutableList()
            val start = System.nanoTime()
            val plan = PolishPunctuation.analyze(bare,0,forms::flags)
            plan.apply(combined)
            elapsed += System.nanoTime()-start
            plan.apply(rules)
            plan.apply(supported)
            for (e in old) if (e.start in gold && combined.none { it.start == e.start })
                println("CK69 lost at="+e.start+" preview="+e.previewOnly+" "+text)
            plan.apply(light)
            plan.apply(deep)
            val clean = mutableListOf<ReviewEdit>()
            PolishPunctuation.analyze(text,0,forms::flags).apply(clean)
            if (group == "boundaries" && clean.isNotEmpty()) println("CK70 clean $text $clean")
            if (group == "syntax" && clean.isNotEmpty())
                println("CK69 clean changed $text $clean")
            cleanDeletes += clean.count { it.old.isNotEmpty() }
            if (clean.any { it.old.isNotEmpty() }) println("CK68 clean repair $text $clean")
            for ((name,marks) in listOf("v67" to old,"rules" to rules,"mmbert" to neural,"light" to light,"deep" to deep,"supported" to supported,"v68" to combined)) {
                for (auto in listOf(true,false)) {
                    val selected = marks.filter { !auto || !it.previewOnly }.map { it.start }.toSet()
                    val label = group+" "+name+if (auto) " auto" else " all"
                    val t = totals.getOrPut(label) { IntArray(5) }
                    t[0] += selected.intersect(gold).size
                    t[1] += (selected-gold).size
                    t[2] += (gold-selected).size
                    if (selected == gold) t[3]++
                    t[4]++
                    if (group == "boundaries" && name in setOf("rules","v68") &&
                        selected != gold && (!auto || name == "rules"))
                        println("CK70 $name auto=$auto gold=$gold got=$selected $text")
                    if (group == "UD" && name == "v68" && !auto && (gold-selected).isNotEmpty())
                        println("CK70 residual ${gold-selected} $text")
                    if (group == "syntax" && (auto || (selected-gold).isNotEmpty()) && name in setOf("rules","v68") && selected != gold)
                        println("CK69 $name auto=$auto expected=$gold got=$selected $text")
                    if (group == "examples" && name == "v68" && !auto && selected != gold)
                        println("CK68 missed $text expected=$gold got=$selected")
                    if (!auto && name in setOf("rules","v68")) for (e in marks) {
                        val j = bare.take(e.start).count { it == ' ' }
                        val oldMark = old.firstOrNull { it.start == e.start }
                        val impact = when {
                            e.start !in gold -> "extra"
                            name == "rules" && e.previewOnly -> "weakHit"
                            name == "v68" && (oldMark == null || oldMark.previewOnly && !e.previewOnly) -> "gain"
                            else -> continue
                        }
                        println("CK68 $name $impact at="+e.start+" p="+probabilities[j]+
                            " preview="+e.previewOnly+" previous="+oldMark?.previewOnly+" "+text)
                    }
                }
            }
        }
        for ((k,t) in totals) println("CK68 $k TP FP FN exact n "+t.joinToString(" "))
        println("CK68 redundant/move suggestions in reference texts=$cleanDeletes ruleTimeNs=$elapsed")
        check(totals.getValue("UD v68 auto").let { it[0]+it[2] == 583 })
        for (mode in listOf("auto","all")) {
            val before = totals.getValue("UD v67 $mode")
            val after = totals.getValue("UD v68 $mode")
            check(after[1] <= before[1]) { "More extra commas in $mode" }
        }
        check(totals.getValue("UD v68 auto")[0] > totals.getValue("UD v67 auto")[0])
        check(totals.getValue("examples v68 all").let { it[3] == it[4] })
        check(totals.getValue("syntax rules auto").let { it[0] == 34 && it[1] == 0 && it[3] == it[4] })
        check(totals.getValue("syntax v68 all").let { it[3] == it[4] })
        check(totals.getValue("UD v68 auto").let { it[0] >= 343 && it[1] <= 15 })
        check(totals.getValue("UD v68 all").let { it[0] >= 447 && it[1] <= 30 })
        check(totals.getValue("boundaries v68 auto").let { it[0] >= 36 && it[1] == 0 })
        check(totals.getValue("boundaries v68 all").let { it[0] >= 60 && it[1] == 0 })
        check(cleanDeletes == 0) { "Unexpected repair of a reference comma" }
    }
}
