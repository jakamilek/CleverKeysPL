package tribixbite.cleverkeys

/**
 * One pass per sentence, in :pl_spell only. All candidate sources use the
 * same gap decisions. SGJP bits are possible readings, not a syntax tree.
 */
internal object PolishPunctuation {
    private val token = Regex("[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+")
    private val personal = Regex(".{2,}(?:łem|łam|łeś|łaś|liśmy|łyśmy|liście|łyście)")
    private val compound = setOf("mimo że","pomimo że","chyba że","zwłaszcza że",
        "jako że","podczas gdy","zwłaszcza gdy","zwłaszcza kiedy","zwłaszcza jeżeli","tym bardziej że")
    private val time = setOf("gdy","jeśli","jeżeli","kiedy","zanim","skoro","chociaż","choć","dopóki","aż")
    private val link = setOf("ale","lecz","więc","toteż","czyli","ponieważ","gdyż","żeby","aby","bo","że","iż")
    private val rel = mapOf("który" to PolishForms.MASC, "którego" to (PolishForms.MASC or PolishForms.NEUT),
        "któremu" to (PolishForms.MASC or PolishForms.NEUT), "która" to PolishForms.FEM,
        "którą" to PolishForms.FEM, "której" to PolishForms.FEM, "którym" to (PolishForms.MASC or PolishForms.NEUT),
        "które" to PolishForms.NEUT, "którzy" to 0, "których" to 0, "którymi" to 0)
    private val many = setOf("którzy","które","których","którym","którymi")
    private val preps = setOf("z","ze","do","od","u","o","na","w","we","dla","przez","przy","bez",
        "dzięki","nad","pod","przed","po","za","między","pomiędzy","przeciwko","według","wśród")
    private val verbs = setOf("ma","są","da","wie","jest","był","była","było","będzie","będą","mam",
        "można","trzeba","chcę","wiem","chcesz","wiesz","daj","idź","zrób","powiedz","zadzwoń")
    // Function words only. Content words are classified using the SGJP index.
    private val copulas = setOf("jest","było","będzie","byłoby")
    private val focus = setOf("nawet","tylko","dopiero","zwłaszcza","właśnie","wtedy","także","aż")
    private val ungoverned = setOf("czy","jak","dlaczego","skąd","dokąd","którędy","odkąd")
    private val auxiliary = setOf("będę","będzie","będziesz","będziemy","będziecie","będą")
    private val correlative = setOf("wszystko","wszystkim","wszystkiego","nic","niczego","tym","tego","to")
    private val joins = setOf("i","lub","albo","ani","czy","oraz","a","że","gdy","jak","ale","bo","aby","żeby")
    private val frequency = Regex("(?:dni|godzin|minut|tygodni|sekund|lat|miesięcy|kilometrów|metrów|miesiące|lata|godziny|minuty|tygodnie)")
    private val asides = setOf("jak już wspomniałem","jak już wspomniałam","jak wspomniałem",
        "jak wspomniałam","jak wiadomo","jak sądzę","moim zdaniem","rzecz jasna")
    private val compares = setOf("silny","silna","szybki","szybka","biały","biała","czarny","czarna",
        "zimny","zimna","prosty","prosta","jasne","blady","lekki","wolny","twardy")

    // RJP §12. Closed classes of function words. Content words are checked
    // against the same SGJP flags as the other clause rules.
    private val equal = setOf("i","oraz","tudzież","albo","lub","ani","ni","bądź","czy")
    private val opposed = setOf("a","ale","lecz","natomiast","jednak","jednakże","zaś","tymczasem","wszakże","aliści")
    private val result = setOf("zatem","przeto","tedy","dlatego","stąd")
    private val conditional = Regex("(?:gdy|jeśli|choć|jak)by(?:m|ś|śmy|ście)?")
    private val dependent = time + setOf("że","iż","aby","żeby","bo","ponieważ","gdyż","choćby",
        "odkąd","nim","jakby","jak","niż","gdyby")
    private val boundaries = opposed + equal + result + link + dependent + rel.keys
    private val greetings = setOf("dzień dobry","dobry wieczór","do widzenia","do zobaczenia","dobranoc")
    private val titles = setOf("panie","pani","państwo","panowie")
    private val politeReplies = setOf("dziękuję","dziękujemy","dzięki","proszę","przepraszam","przepraszamy")
    private val calls = setOf("och","ach","hej","halo","oj","ojej","ej","ech","hurra","hura")
    private val comparisons = setOf("jak","jakby","jako","niby","niczym","niż")
    private val fillers = setOf("owszem","niestety","oczywiście","zapewne","rzeczywiście","naturalnie",
        "niewątpliwie","przeciwnie","przypuszczam","sądzę")
    private val insertions = asides + setOf("jak widać","jak się okazuje","jak się zdaje","jak zapewne wiesz",
        "jak widzisz","jak wiesz","jak pamiętam","jak myślę","że tak powiem","bez wątpienia",
        "innymi słowy","ściśle mówiąc","krótko mówiąc","nawiasem mówiąc")
    private val asideHeads = insertions.map { it.substringBefore(' ') }.toSet()
    private val groups = compound + setOf("o ile","pod warunkiem że","z chwilą gdy","w miarę jak",
        "tym bardziej iż","tyle że","zamiast żeby","mimo iż","pomimo iż","zwłaszcza jeśli",
        "nawet jeśli","nawet jeżeli","nawet gdyby","w razie gdyby","z uwagi na to że")
    private val tails = groups.map { it.substringAfterLast(' ') }.toSet()
    // Some conjunctions are identifiable as soon as the last function
    // word arrives. Others (e.g. "o ile") still need a clause on the right.
    private val immediate = groups.filterTo(HashSet()) {
        it in compound || it != "tyle że" &&
            it.substringAfterLast(' ') in setOf("że","iż","żeby","aby")
    }
    private val prefixes = immediate.groupBy({ it.substringAfterLast(' ') }, { it.substringBeforeLast(' ') })

    // Also used by the direct swipe / manual selection path. No SGJP
    // dependency here. A relative edit at the caret cannot move punctuation
    // to the beginning of a phrase, so let sentence review handle it.
    fun insideConjunction(before: String, word: String): Boolean {
        val options = prefixes[word.lowercase()] ?: return false
        val end = before.length - if (before.endsWith(" ")) 1 else 0
        return options.any { prefix ->
            val start = end - prefix.length
            start >= 0 && (start == 0 || !before[start-1].isLetterOrDigit()) &&
                before.regionMatches(start,prefix,0,prefix.length,ignoreCase = true)
        }
    }
    private val consequences = setOf("wobec tego","skutkiem tego","wskutek tego","a więc","a zatem",
        "a jednak","a mianowicie")
    private val pronouns = setOf("mnie","ciebie","sobie","tobie","jego","jej","nimi","ich","nam","was","wam","nią")
    private val calendar = setOf("dziś","dzisiaj","wczoraj","jutro","pojutrze","przedwczoraj")
    private val weekdays = setOf("poniedziałek","wtorek","środę","czwartek","piątek","sobotę","niedzielę")
    private val person = Regex(".{2,}(?:esz|isz|ysz|asz|eś|aś|cie|ę|my|am)")
    private val past = Regex(".{2,}(?:ł|ła|ło|li|ły|łem|łam|łeś|łaś|liśmy|łyśmy|liście|łyście)")

    // A gap is named by the token to its right. Never change a word or the
    // punctuation the writer has already supplied. Reuse the tokenization.
    private class Sentence(
        val w: List<String>, val f: IntArray, val ms: List<MatchResult>,
        val text: String, val comma: BooleanArray,
        val offer: (Int,Boolean) -> Unit, val supplement: (Int) -> Unit, val veto: (Int) -> Unit
    ) {
        private val n = w.size
        private val complete = text.trimEnd().last() in ".!?"
        private fun word(i: Int) = w.getOrNull(i).orEmpty()
        private fun has(i: Int, mask: Int) = i in f.indices && f[i] and mask != 0
        private fun capital(i: Int) = i in ms.indices && ms[i].value.first().isUpperCase()
        private fun closed(i: Int) = i in ms.indices && ms[i].range.last < text.lastIndex
        private fun prep(i: Int) = word(i) in preps || has(i,PolishForms.PREP)
        private fun noun(i: Int) = has(i,PolishForms.NOUN)
        private fun sub(i: Int) = word(i) in dependent || conditional.matches(word(i))
        private fun pred(i: Int): Boolean {
            val x = word(i)
            if (x.isEmpty() || x in boundaries || x in pronouns || prep(i)) return false
            return x in verbs || personal.matches(x) || !noun(i) && !has(i,PolishForms.ADJ) &&
                has(i,PolishForms.SG_VERB or PolishForms.PL_VERB or PolishForms.IMPERATIVE)
        }
        private fun first(a: Int,b: Int) = (maxOf(a,0) until minOf(n,b)).firstOrNull { pred(it) && closed(it) }
        private fun last(a: Int,b: Int) = (maxOf(a,0) until minOf(n,b)).lastOrNull { pred(it) }
        private fun simple(a: Int,b: Int) = (a until b).none { comma[it] || w[it] in boundaries || sub(it) }
        private fun span(a: Int,b: Int,preview: Boolean) {
            if (a !in w.indices || b !in a+1..n || !closed(b-1) || b < n && !closed(b)) return
            if ((a+1 until b).any { comma[it] }) return
            for (j in a+1 until b) veto(j)
            if (a > 0) offer(a,preview)
            if (b < n) offer(b,preview)
        }

        // Proper names may share a vocative with the locative. A title
        // alone can also be a plural subject or an indirect object.
        private fun address(i: Int) {
            val x = w[i]
            if (x in boundaries || x in calls || prep(i) || prep(i-1) || word(i-1) in titles) return
            val title = x in titles
            val group = has(i,PolishForms.ADJ) && word(i+1) in titles && capital(i+1) &&
                !has(i+2,PolishForms.NAME_VOC or PolishForms.VOC) && x.last() in "iye"
            val at = if (title || group) i+1 else i
            if (!closed(at) || i == 0 && at == n-1) return
            val oblique = !has(at,PolishForms.NOM or PolishForms.ACC)
            val greeting = i in 1..2 && w.subList(0,i).joinToString(" ") in greetings
            val name = has(at,PolishForms.NAME_VOC) && !has(at,PolishForms.ADJ) && word(at).last() in "ueo" &&
                (capital(at) || title && greeting) && oblique
            val role = has(at,PolishForms.VOC) && oblique &&
                (title || !has(at,PolishForms.LOC or PolishForms.GEN or PolishForms.ADJ or PolishForms.DAT) &&
                    (capital(at) || word(at).endsWith('o') && has(at,PolishForms.FEM)))
            if (!group && !name && !role) return
            if (!title && !group && i > 0 && has(i-1,PolishForms.ADJ) && !greeting) return
            val end = at+1
            val next = word(end)
            val response = next == "czy" || pred(end) || (next == "nie" && pred(end+1))
            val p = last(i-6,i)
            val direct = p != null && (person.matches(w[p]) || has(p,PolishForms.IMPERATIVE))
            val anchored = greeting || (i == 1 && word(0) in calls) || direct
            if (i == 0 && !response && !(complete && (title || group) && first(end,end+5) != null)) return
            if (i > 0 && !anchored && !(title && (p != null || response || first(end,end+4) != null))) return
            if (end < n && i > 0 && !response && next !in setOf("mi","mnie","nam","się","go","to","jeszcze","już") &&
                !has(end,PolishForms.INFINITIVE) && !(title && first(end,end+5) != null)) return
            span(i,end,!(group || title || name && (response || anchored)))
        }

        private fun conjunction(i: Int) {
            val x = w[i]
            val l = word(i-1)
            val r = word(i+1)
            if (i == 0) return
            // Preserve a conjunction cluster, but close its internal condition.
            if ((l in equal || l in rel || l == "a" || l == "ale" || l == "lecz" || l == "że" || l == "iż") &&
                (sub(i) || x in rel || x == "więc" || x == "zatem")) {
                veto(i)
                if (l in equal && (0 until i-1).any { w[it] == x }) veto(i-1)
                if (x in time || conditional.matches(x)) {
                    val p = first(i+1,i+7) ?: return
                    val q = first(p+1,p+4) ?: (p+3).takeIf { k ->
                        word(p+1) in setOf("wszystko","nic","to") && word(p+2) in setOf("się","nie") &&
                            closed(k) && has(k,PolishForms.SG_VERB or PolishForms.PL_VERB)
                    } ?: return
                    if (w[p] !in auxiliary && simple(p+1,q) &&
                        (q == p+1 || q == p+2 && word(p+1) == "nie" ||
                         q == p+3 && w[p+1] in setOf("wszystko","nic","to") &&
                            w[p+2] in setOf("się","nie") && !comma[q])) {
                        if (l == "że" || l == "iż" || l == "a") offer(i-1,false)
                        offer(p+1,false)
                    }
                }
                return
            }
            if (x == "a" && (l == r || (maxOf(0,i-6) until i).any {
                    w[it] in setOf("między","pomiędzy") && simple(it+1,i)
                })) {
                veto(i)
                return
            }
            if (!closed(i+1) || l in boundaries || l in preps) return
            if (x !in boundaries && !conditional.matches(x) && x != "zamiast" && "$x $r" !in consequences) return
            val left = last(i-9,i)
            val right = first(i+1,i+9)
            val linked = left != null && right != null && simple(left+1,i) &&
                simple(i+1,right) && (i+1..right).none { comma[it] }
            if (x == "dlatego" && r in setOf("że","iż") && !comma[i+1] && left != null && right != null) {
                if (l !in focus && l != "nie") {
                    veto(i+1)
                    offer(i,true)
                } else veto(i)
                return
            }
            if ("$x $r" in consequences && left != null && right != null && !comma[i+1]) {
                veto(i+1)
                offer(i,false)
                return
            }
            if (x in result && linked) offer(i,x == "stąd")
            if (x in opposed && (linked || x == "a" && left != null && sub(i+1))) {
                val internal = x !in setOf("a","ale","lecz","natomiast") && left != null &&
                    (left < i-1 && noun(i-1) || w[left] in auxiliary || has(i+1,PolishForms.INFINITIVE))
                if (!internal) offer(i,x !in setOf("a","ale","lecz","natomiast"))
            }
            if ((x == "ale" || x == "lecz") && (r in setOf("także","też","również","i") &&
                    (1 until i).any { w[it] == "tylko" && w[it-1] == "nie" } ||
                    has(i-1,PolishForms.ADJ) && has(i+1,PolishForms.ADJ))) offer(i,false)
            if (linked && (x == "niż" && !noun(i-1) || conditional.matches(x) || x == "odkąd" || x == "nim"))
                offer(i,x == "nim" || x == "jakby" && l in copulas)
            if (x in time && l == "wtedy" && left != null && right != null) offer(i,false)
            if (x == "zamiast" && has(i+1,PolishForms.INFINITIVE) && left != null) offer(i,true)
            if (x in equal && (r == "raczej" || r == "lepiej" || x == "ani" && r in setOf("też","nawet") ||
                    x == "i" && r == "to" && prep(i+2)) && left != null && closed(i+2)) offer(i,true)
        }

        private fun parallel(i: Int) {
            val x = w[i]
            if (i > 0 && x == w[i-1] && closed(i) && x.length >= 3 &&
                (has(i,PolishForms.ADVERB or PolishForms.ADJ) || pred(i)) &&
                !prep(i) && x !in boundaries) offer(i,true)
            if (x !in equal || i < 2 || !closed(i+1)) return
            val a = (maxOf(0,i-8)..i-2).lastOrNull { w[it] == x } ?: return
            if (!simple(a+1,i)) return
            val paired = prep(a+1) && prep(i+1) && closed(i+2) && i >= a+3 &&
                first(a+2,i) == null && !pred(i+2)
            val symmetric = i == a+2 && !pred(a+1) && !pred(i+1) && !prep(a+1) &&
                (noun(a+1) && noun(i+1) || has(a+1,PolishForms.ADJ) && has(i+1,PolishForms.ADJ))
            if (paired || symmetric) offer(i,x !in setOf("ani","ni","albo","bądź"))
        }

        private fun participle(i: Int) {
            if (!has(i,PolishForms.PARTICIPLE) || !closed(i) || w[i] == "wyjąwszy") return
            val a = if (word(i-1) == "nie") i-1 else i
            if (a < i) veto(i)
            val prev = word(a-1)
            val joined = prev in boundaries || prev == "co" || prev == "jaki"
            if (joined) veto(a)
            if (prep(a-1)) return
            val p = first(i+1,i+9)
            val head = last(a-8,a)
            if (p != null && (i+1 until p).none { comma[it] || w[it] in boundaries ||
                    has(it,PolishForms.PARTICIPLE) }) {
                var end = p
                if (word(end-1) == "nie" && end-1 > i) {
                    veto(end)
                    end--
                }
                if (word(end-1) in preps) return
                if (a == 0 || joined || head == null && (noun(a-1) || capital(a-1))) {
                    val firm = personal.matches(w[p]) || has(p,PolishForms.IMPERATIVE) ||
                        i+1 == end || (a == 0 && i+1 < end && prep(i+1) && !noun(p))
                    if (a > 0 && !joined && (firm || first(p+1,n) == null || capital(a-1))) offer(a,!firm)
                    offer(end,!firm)
                    return
                }
            }
            if (a > 0 && !joined && head != null && last(0,head) == null && simple(head+1,a) && complete &&
                (i+1 until n).none { comma[it] || w[it] in boundaries || pred(it) }) {
                if (a == head+1 || prev == "się" || a == head+2 && (noun(a-1) || has(a-1,PolishForms.ADVERB)))
                    offer(a,a != head+1 && prev != "się")
                else if (a == head+3 && prep(a-2) && noun(a-1) &&
                    has(a-1,PolishForms.LOC or PolishForms.INST)) supplement(a)
            }
        }

        private fun aside(i: Int) {
            val x = w[i]
            val r = word(i+1)
            if (i == 0) {
                if (x in calls && r !in calls && r !in setOf("to","ty","wy") && closed(1))
                    offer(1,true)
                if (closed(1) && ((x == "tak" && person.matches(r) && !past.matches(r) || x == "owszem") && pred(1) ||
                        x == "nie" && r in politeReplies && n == 2 && complete)) offer(1,true)
                if (x in calendar && r in setOf("w","we") && word(2) in weekdays &&
                    pred(3) && complete) span(1,3,true)
                return
            }
            if (i == n-1 || !closed(i)) return
            val l = w[i-1]
            val head = noun(i-1) || l in setOf("to","ten","ona","on")
            if (head && x in fillers && pred(i+1) && closed(i+1) && !pred(i-1))
                span(i,i+1,true)
            if (x == "czyli" || x == "to" && (r == "znaczy" || r == "jest")) {
                val b = if (x == "czyli") i+1 else i+2
                if (!closed(b) || l in boundaries || prep(i-1) || x == "to" &&
                    (last(0,i) == null || l == "co" || l in copulas || r == "jest" && !noun(i-1))) return
                if (b == i+2) veto(i+1)
                offer(i,x == "to" && r == "jest")
                if (prep(b) && noun(b+1) && (pred(b+2) || prep(b+2) && closed(b+3)) && closed(b+2))
                    offer(b+2,true)
                else if (noun(b) && pred(b+1) && !pred(b) && last(0,i) == null && closed(b+1))
                    offer(b+1,true)
            }
            if (x !in asideHeads) return
            for (end in i+2..minOf(i+3,n-1)) {
                if (!closed(end) || w.subList(i,end).joinToString(" ") !in insertions) continue
                if (head && (pred(end) || word(end) == "nie" && pred(end+1))) span(i,end,x != "jak")
                else if (last(0,i) != null && pred(end)) span(i,end,true)
            }
        }

        // A series after a copula differs from a sequence of attributes
        // before a noun. Require a final coordinated member of the same kind.
        private fun enumeration(i: Int) {
            if (!complete || i+4 >= n) return
            val example = w[i] == "jak" && noun(i-1) && !has(i-1,PolishForms.ADJ)
            val predicative = w[i] in copulas || w[i] in setOf("był","była","byli","były","są")
            if (!example && !predicative) return
            fun item(j: Int) = if (example) noun(j) && !has(j,PolishForms.ADJ) && !pred(j)
                else has(j,PolishForms.ADJ) && !pred(j)
            if (!item(i+1) || !item(i+2)) return
            var end = i+3
            while (end < n-2 && end-i <= 8 && item(end)) end++
            if (end != n-2 || w[end] !in setOf("i","oraz","lub") || !item(end+1)) return
            if (example) {
                val common = f[i+1] and f[i+2] and f[end+1] and (PolishForms.NOM or PolishForms.ACC)
                if (common == 0) return
                offer(i,true)
            }
            for (gap in i+2 until end) offer(gap,true)
            veto(end)
        }

        // Without full dependency parsing, lists and juxtaposed finite
        // predicates are offers only. Require compatible case or clear
        // predicate boundaries and stop at the first other structure.
        private fun series(i: Int) {
            if (!pred(i) || w[i] in auxiliary || w[i] in copulas) return
            if (i+1 < n && pred(i+1) && closed(i+1) &&
                !has(i+1,PolishForms.INFINITIVE) && !has(i,PolishForms.INFINITIVE) &&
                (past.matches(w[i]) && past.matches(w[i+1]) ||
                 has(i,PolishForms.IMPERATIVE) && has(i+1,PolishForms.IMPERATIVE))) offer(i+1,true)
            if (word(i+1) == "się" && pred(i+2) && closed(i+2) &&
                past.matches(w[i]) && past.matches(w[i+2])) offer(i+2,true)
            if (word(i-1) == "nie" && word(i+1) == "nie" && pred(i+2) && closed(i+2)) offer(i+1,true)
            if (past.matches(w[i]) || has(i,PolishForms.IMPERATIVE)) {
                val p = first(i+2,i+6)
                // Do not guess which predicate governs two consecutive
                // arguments or which one a new subject belongs to.
                if (p != null && simple(i+1,p) && !pred(i+1) && !prep(p-1) &&
                    (p == i+2 && !has(p-1,PolishForms.NOM) ||
                     p == i+3 && prep(i+1) || p == i+5 && word(i+1) == "się" && prep(i+2)) &&
                    (past.matches(w[i]) && past.matches(w[p]) ||
                     has(i,PolishForms.IMPERATIVE) && has(p,PolishForms.IMPERATIVE)) &&
                    noun(p-1) && has(p-1,PolishForms.ACC or PolishForms.GEN or PolishForms.INST or PolishForms.LOC) &&
                    w[p-1] !in pronouns && (0 until i).none { sub(it) || w[it] in rel || comma[it] })
                    offer(p,true)
            }
            if (i+3 >= n || !has(i+1,PolishForms.ACC) || !noun(i+1)) return
            var end = i+1
            while (end < minOf(i+9,n) && noun(end) && has(end,PolishForms.ACC) &&
                !has(end,PolishForms.ADJ or PolishForms.GEN) && !pred(end) && !prep(end) &&
                w[end] !in boundaries) end++
            if (end < i+3 || !closed(end-1)) return
            if (end == n && end >= i+4 && complete ||
                word(end) in equal && noun(end+1) && has(end+1,PolishForms.ACC) && closed(end+1))
                for (gap in i+2 until end) offer(gap,true)
        }

        // Two separate subjects, an apposition, or another independent
        // predicate. These boundaries need confirmation even with SGJP.
        private fun independent(i: Int) {
            if (!complete || i == 0 || !closed(i)) return
            val nominal = has(i,PolishForms.NOM) && noun(i) && !prep(i) && !pred(i) &&
                !has(i,PolishForms.ADJ) && w[i] !in boundaries
            if (i == 1 && capital(0) && w[0] !in setOf("to","ten","ta","te","tam","czy","tylko","tutaj") && !pred(0) && !prep(0) &&
                w[i] in setOf("mój","moja","nasz","nasza","twój","twoja","wasz","wasza") &&
                has(i+1,PolishForms.NOM) && !has(i+1,PolishForms.ADJ) &&
                pred(i+2) && !has(i+2,PolishForms.IMPERATIVE) && !comma[i+1] &&
                (has(0,PolishForms.NOM) || f[0] != 0 && !has(0,PolishForms.LOWER)))
                span(i,i+2,true)
            if (comma[i] || w[i-1] in boundaries || prep(i-1)) return
            val left = last(i-9,i) ?: return
            if (w[left] in auxiliary || !simple(left+1,i) || (0 until i).any { sub(it) || w[it] in rel }) return
            // A result connector already introduces the next clause. An
            // instrumental phrase can modify the following predicate.
            if ("${word(i-2)} ${word(i-1)}" in consequences ||
                has(i-2,PolishForms.ADJ) && has(i-1,PolishForms.INST)) return
            val neg = w[i] == "nie"
            val right = if (neg) i+1 else i
            if (pred(right) && closed(right) && right > left+1 && !comma[right] &&
                !has(right,PolishForms.INFINITIVE) && w[i-1] !in setOf("nie","by","aby") &&
                (neg && (has(right,PolishForms.IMPERATIVE) && has(left,PolishForms.IMPERATIVE) ||
                        past.matches(w[left]) && past.matches(w[right])) ||
                    i > left+1 && personal.matches(w[left]) && personal.matches(w[right]) ||
                    i > left+1 && past.matches(w[left]) && past.matches(w[right]) &&
                        word(right+1) == "się" && !comma[right+1] && noun(i-1)))
                offer(i,true)
            if (i <= left+1 || !nominal || !noun(i-1) ||
                !(pred(i+1) || word(i+1) in setOf("był","była","było","byli","były")) || comma[i+1] ||
                !closed(i+1) || has(i,PolishForms.GEN) || has(i-1,PolishForms.ADJ) ||
                has(i+1,PolishForms.IMPERATIVE) || !past.matches(w[i+1])) return
            // A number switch is a useful discriminator for adjacent nouns.
            val leftPlural = has(left,PolishForms.PL_VERB)
            val rightPlural = has(i+1,PolishForms.PL_VERB)
            if (leftPlural != rightPlural && has(i,if (rightPlural) PolishForms.PL_NOUN else PolishForms.SG_NOUN) &&
                (has(left,PolishForms.SG_VERB or PolishForms.PL_VERB) || past.matches(w[left])))
                offer(i,true)
        }

        // Additional boundaries are proposals only. Require a completed
        // clause, parallel finite verbs and a recognizable intervening object.
        private fun sequences(i: Int) {
            if (w[i] == "kiedy" && word(i-1) in setOf("od","do")) {
                veto(i)
                if (i > 1 && !comma[i] && pred(i-2) && first(i+1,i+7) != null) supplement(i-1)
            }
            if (!complete) return
            if (i == 0 && w[i] == "proszę" && word(1) == "nie" && has(2,PolishForms.IMPERATIVE)) {
                veto(2)
                supplement(1)
            }
            if (i == 0 && w[i] == "cóż" && noun(1) && has(1,PolishForms.NOM) &&
                word(2) in copulas && !comma[2]) supplement(1)
            if (!pred(i) || w[i] in auxiliary || w[i] in copulas ||
                (0 until i).any { sub(it) || w[it] in rel }) return
            val p = first(i+1,i+5) ?: return
            if (p < i+2 || !simple(i+1,p) || comma[p] || w[p] in auxiliary ||
                w[p] in copulas || capital(p) || (i+1 until p).any { w[it] == "nie" }) return
            if (p == i+2 && w[i+1] in setOf("mi","mu","ci","go","im","nam","wam","ją") &&
                past.matches(w[i]) && past.matches(w[p])) supplement(p)
            if (p == i+3 && has(i,PolishForms.IMPERATIVE) && has(p,PolishForms.IMPERATIVE) &&
                has(i+1,PolishForms.ADJ) && has(i+2,PolishForms.ACC) && word(p+1) == "się") supplement(p)
            if (!has(i,PolishForms.SG_VERB) || !has(p,PolishForms.SG_VERB) ||
                past.matches(w[i]) || past.matches(w[p]) || has(p,PolishForms.IMPERATIVE) ||
                !noun(p-1) || prep(p-1) || has(p-1,PolishForms.ADJ or PolishForms.ADVERB) ||
                w[p-1] in tails || w[p-1] in pronouns || PolishClause.isQuestion(w[p-1])) return
            if (p == i+2 && has(p-1,PolishForms.ACC) && !has(p-1,PolishForms.NOM) ||
                p == i+3 && prep(i+1) && has(p-1,PolishForms.ACC or PolishForms.LOC) ||
                p == i+4 && has(i+1,PolishForms.ACC) && prep(i+2) && has(p-1,PolishForms.INST))
                supplement(p)
        }

        private fun protect(i: Int) {
            if (i == 0) return
            val x = w[i]
            val l = w[i-1]
            val r = word(i+1)
            if ((x == "jak" && r == "się" && word(i+2) == "patrzy" ||
                    x == "co" && r == "się" && word(i+2) == "zowie") && i+3 == n && noun(i-1)) veto(i)
            if (x in comparisons && r.isNotEmpty() && r != "i" && !pred(i+1) &&
                !has(i+1,PolishForms.INFINITIVE) && (has(i-1,PolishForms.ADJ or PolishForms.ADVERB) ||
                    x == "jako" || l == "się") &&
                (i+1 until n).none { pred(it) || has(it,PolishForms.INFINITIVE or PolishForms.SG_VERB or PolishForms.PL_VERB) || comma[it] } &&
                !(w.first() == "zarówno" || x == "jak" && r in setOf("widać","wiadomo"))) veto(i)
            if (x in equal && x != "czy" && pred(i+1) &&
                (pred(i-1) || l == "się" && pred(i-2) || noun(i-1) && last(i-6,i-1) != null) &&
                (0 until i).none { w[it] == x || w[it] in rel || sub(it) || comma[it] }) veto(i)
            if (x in equal && i+1 < n && l !in boundaries && r !in boundaries &&
                (noun(i-1) && noun(i+1) || has(i-1,PolishForms.ADJ) && has(i+1,PolishForms.ADJ)) &&
                !pred(i-1) && !pred(i+1) && (0 until i).none { w[it] == x || sub(it) || w[it] in rel } &&
                (x != "czy" || first(i+1,n) == null && last(0,i) == null)) veto(i)
            if (x in setOf("kto","co","jak","gdzie","kiedy","dokąd","skąd","kim") &&
                (l == "wie" && word(i-2) in setOf("kto","bóg") || l == "wiadomo" && word(i-2) == "nie") &&
                first(i+1,n) == null && (i+1 until n).none { has(it,PolishForms.INFINITIVE) }) veto(i)
        }

        fun apply() {
            for (i in w.indices) {
                address(i)
                conjunction(i)
                parallel(i)
                participle(i)
                aside(i)
                enumeration(i)
                series(i)
                independent(i)
                sequences(i)
                protect(i)
            }
        }
    }

    // IME fast path. No SGJP load and no look-ahead on the gesture thread.
    fun quick(left: String, right: String) = left !in joins && left !in preps &&
        right in setOf("ponieważ","gdyż","toteż") && left.length >= 3

    class Plan {
        private val vetoed = hashSetOf<Int>()
        private val edits = linkedMapOf<Int,ReviewEdit>()
        private val supplements = linkedMapOf<Int,ReviewEdit>()
        fun supplement(e: ReviewEdit) { supplements[e.start] = e }
        fun protect(at: Int) { vetoed.add(at) }
        fun offer(e: ReviewEdit) {
            if (edits[e.start]?.previewOnly != false) edits[e.start] = e
        }
        fun apply(marks: MutableList<ReviewEdit>) {
            if (vetoed.isEmpty() && edits.isEmpty() && supplements.isEmpty()) return
            marks.removeAll { it.kind == ReviewKind.COMMA && it.start in vetoed }
            for (e in edits.values) {
                if (e.start in vetoed && e.old.isEmpty()) continue
                val end = e.start + maxOf(1,e.old.length)
                if (marks.any { it.start < end && it.start + maxOf(1,it.old.length) > e.start &&
                        (it.kind != ReviewKind.COMMA || it.old.isNotEmpty()) }) continue
                marks.removeAll { it.kind == ReviewKind.COMMA && it.start in e.start until end }
                marks.add(e)
            }
            // These fallback suggestions must not downgrade an existing
            // automatic decision or overlap a phrase repair.
            for (e in supplements.values) {
                if (e.start !in vetoed && marks.none { e.start in it.start until it.start+maxOf(1,it.old.length) })
                    marks.add(e)
            }
        }
    }

    fun analyze(text: String, base: Int, forms: (String) -> Int): Plan {
        val plan = Plan()
        if (text.length !in 3..1024) return plan
        val ms = token.findAll(text).take(97).toList()
        val n = ms.size
        if (n !in 2..96 || text.take(ms.first().range.first).isNotBlank() ||
            text.drop(ms.last().range.last+1).trim() !in setOf("",".","?","!")) return plan
        val ws = ms.map { it.value.lowercase() }
        val comma = BooleanArray(n)
        val offsets = IntArray(n)
        var exampleList = -1
        for (i in 1 until n) {
            val pos = ms[i-1].range.last+1
            offsets[i] = base+pos
            when (text.substring(pos,ms[i].range.first)) {
                " " -> Unit
                ", " -> comma[i] = true
                ": " -> if (i >= 2 && ws[i-1] == "jak" && exampleList < 0) exampleList = i-1 else return plan
                else -> return plan
            }
        }
        val flags = IntArray(n) { forms(ws[it]) }
        fun has(i: Int, mask: Int) = i in ws.indices && flags[i] and mask != 0
        fun noun(i: Int) = has(i,PolishForms.NOUN)
        fun verb(i: Int) = i in ws.indices && (ws[i] in verbs || personal.matches(ws[i]) ||
            !noun(i) && has(i,PolishForms.SG_VERB or PolishForms.PL_VERB or PolishForms.IMPERATIVE))
        fun finite(a: Int,b: Int) = (maxOf(a,0) until minOf(n,b)).firstOrNull { verb(it) }
        fun closed(i: Int) = i in ws.indices && ms[i].range.last < text.lastIndex
        fun add(i: Int, preview: Boolean = false) {
            if (i !in 1 until n || comma[i] || !closed(i) || ReviewV5.letterName(ws,i)) return
            plan.offer(ReviewEdit(offsets[i],"",",",ReviewKind.COMMA,previewOnly=preview))
        }
        fun block(i: Int, redundant: Boolean = false) {
            if (i !in 1 until n) return
            plan.protect(offsets[i])
            if (redundant && comma[i]) plan.offer(ReviewEdit(offsets[i],",","",ReviewKind.DELETE,previewOnly=true))
        }
        // Allow exactly one list marker, never general colon-delimited
        // text. Do not mix the introductory clause with the example items.
        if (exampleList > 0) {
            val a = exampleList
            if (noun(a-1) && noun(a+1) && closed(n-1) &&
                (a+2 until n).any { (comma[it] && noun(it)) ||
                    (ws[it] in equal && noun(it+1)) }) add(a)
            return plan
        }
        // Move as one reversible suggestion. Never auto-insert a second comma.
        fun phrase(a: Int,b: Int) {
            if ((a+1..b).any { comma[it] }) {
                val wrong = (a+1..b).filter { comma[it] }
                for (j in a+1..b) block(j,a == 0 || comma[a])
                if (a > 0 && !comma[a]) {
                    block(a)
                    if (wrong.size == 1) {
                        val old = text.substring(offsets[a]-base,offsets[wrong.first()]-base+1)
                        plan.offer(ReviewEdit(offsets[a],old,","+old.dropLast(1),ReviewKind.COMMA,previewOnly=true))
                    }
                }
            } else {
                for (j in a+1..b) block(j)
                if (closed(b)) add(a) else block(a)
            }
        }
        fun agrees(i: Int,w: String): Boolean {
            val gender = rel[w] ?: return false
            return has(i,PolishForms.SG_NOUN) && has(i,gender) ||
                has(i,PolishForms.PL_NOUN) && w in many
        }
        // A short predicate may lack a copula. Require a neuter-looking
        // adjective confirmed by SGJP, or an adverb with a complementizer.
        // Do not mistake modifiers inside a noun phrase for predicates.
        fun predicateHead(end: Int, conjunction: Boolean): Boolean {
            val head = end-1
            if (head !in 0..3) return false
            val adj = has(head,PolishForms.ADJ) && ws[head].endsWith('e')
            val adv = has(head,PolishForms.ADVERB)
            if (!adj && !(conjunction && adv)) return false
            for (j in 0 until head) {
                if (comma[j+1]) return false
                val prefix = ws[j]
                if (prefix != "to" && prefix != "nie" && prefix !in copulas &&
                    !has(j,PolishForms.ADVERB)) return false
            }
            return true
        }
        // Keep the entire fronted phrase together, including its preposition.
        // An interrogative by itself is insufficient ("nie wiem kiedy").
        fun complement(i: Int) {
            val w = ws[i]
            val question = PolishClause.isQuestion(w)
            val assertion = w == "że" || w == "iż" || w == "żeby" || w == "aby"
            if (!question && !assertion && w != "gdy") return
            val prep = question && w !in ungoverned &&
                (ws[i-1] in preps || has(i-1,PolishForms.PREP))
            val a = if (prep) i-1 else i
            if (a == 0 || comma[a] || comma[i]) return
            val prior = ws[a-1]
            if (prior in joins || prior in preps || prior in time || prior in rel || prior in focus) return
            val before = text.take(offsets[a]-base)
            val licensed = PolishClause.supports(before,w,2)
            val impersonal = predicateHead(a,assertion || w == "gdy") ||
                (question && a <= 2 && !verb(a-1) && !noun(a-1) &&
                    (a == 1 || ws[0] == "nie") && PolishClause.supports(before,"że",2))
            if (!licensed && !impersonal) return
            if (prep) block(i)
            val start = i+1
            if (start == n) {
                if (question && licensed) block(a)
                return
            }
            // Alternative adjective/adverb phrases can share a later verb.
            if (w == "czy" && impersonal && !licensed &&
                (has(a-1,PolishForms.ADJ) && has(start,PolishForms.ADJ) ||
                 has(a-1,PolishForms.ADVERB) && has(start,PolishForms.ADVERB)) &&
                 !verb(start)) {
                if (ws[start].last() == prior.last() || !has(start,PolishForms.ADJ)) {
                    block(a)
                    return
                }
            }
            val stop = minOf(n,start+7)
            for (j in start until stop) {
                if (comma[j] || ws[j] in joins || ws[j] in link || ws[j] in rel || ws[j] in time) break
                if (!closed(j)) break
                if (verb(j) || (j == start+1 && ws[start] == "to" && has(j,PolishForms.SG_VERB or PolishForms.PL_VERB)) ||
                    (question || w == "żeby" || w == "aby") && has(j,PolishForms.INFINITIVE)) {
                    add(a)
                    return
                }
            }
            // Nominal questions have no finite verb. Anchor on the pronoun,
            // copular "to" and a completed nominal expression.
            if (question && !prep && w !in ungoverned && ws[start] == "to" &&
                n-start in 2..5 && closed(n-1) && (start+1 until n).none {
                    comma[it] || ws[it] in joins || ws[it] in link || ws[it] in rel
                }) {
                if (has(n-1,PolishForms.NOM)) add(a)
                else if (text.trimEnd().last() in ".?!") add(a,true)
            }
        }
        // Only a narrow set of resumptions is safe to attach to a relative clause.
        fun closeAfter(first: Int, relative: Boolean) {
            var p = finite(first,first+7) ?: return
            if (ws[p] in auxiliary && verb(p+1)) p++
            val q = finite(p+1,p+7) ?: return
            if (ws[p] in auxiliary || (p+1..q).any { comma[it] || ws[it] in joins || ws[it] in rel ||
                    ws[it] in time || ws[it] in link || ws[it] in preps }) return
            if (q == p+1 || q == p+2 && ws[p+1] == "się") {
                if (!relative || has(q,PolishForms.SG_VERB or PolishForms.PL_VERB) || ws[q] in verbs) add(q)
            } else if (q == p+2 && ws[p+1] == "nie") add(q-1,true)
            else if (relative && q == p+2 && ws[p+1] in calendar &&
                ws[q] in copulas && closed(q+1) && has(q+1,PolishForms.ADJ)) add(q,true)
        }
        var opener = if (ws.first() in time || conditional.matches(ws.first())) 1 else -1
        for (i in ws.indices) {
            val w = ws[i]
            val l = ws.getOrNull(i-1)
            val r = ws.getOrNull(i+1)
            val right = finite(i+1,i+8)?.takeIf { closed(it) }
            val left = finite(i-8,i)
            // A restrictive particle can qualify a reporting verb. In contrastive
            // use "tylko że" starts the next clause. Preserve either marked reading.
            if (w == "że" && l == "tylko") {
                val a = i-1
                when {
                    a == 0 || comma[a] -> block(i)
                    comma[i] -> block(a)
                    ws[a-1] in setOf("szkoda","ważne","dobrze","źle","pewne") ||
                        PolishClause.supports(text.take(offsets[a]-base),w,2) -> {
                        block(a)
                        if (right != null) add(i)
                    }
                    // Without a governing predicate, leave the choice to context.
                    else -> Unit
                }
                continue
            }
            if (w in tails) {
                val a = (maxOf(0,i-4) until i).firstOrNull { ws.subList(it,i+1).joinToString(" ") in groups }
                if (a != null) {
                    val group = ws.subList(a,i+1).joinToString(" ")
                    if (right != null || group in immediate) {
                        // Never split the group while waiting for the first
                        // word of its clause. Preserve the existing behaviour
                        // for connectors already licensed without look-ahead.
                        if (right == null && group !in compound && !(closed(i) && group.endsWith(" że")) && !closed(i+1)) {
                            for (gap in a..i) block(gap)
                        } else {
                            phrase(a,i)
                            if (a == 0) opener = i+1
                        }
                        continue
                    }
                }
            }
            if (i == 0) continue
            // A repeated subordinator belongs to the coordinating conjunction.
            if (l in setOf("i","lub","albo","oraz","ani") && (w in rel || w == "że" || w == "jak") &&
                (0 until i-1).any { ws[it] == w }) block(i)
            complement(i)
            if (w in rel) {
                val a = if (l in preps) i-1 else i
                if (a < i) block(i)
                if (a > 0 && agrees(a-1,w) && right != null) {
                    phrase(a,i)
                    if (left == null) closeAfter(i+1,true)
                }
            }
            if (w == "co") {
                val repeat = r == null || PolishKeys.frequencyWord(r) || frequency.matches(r) ||
                    ws.getOrNull(i+2)?.let { frequency.matches(it) } == true && r in setOf("pięć","sześć","dziesięć")
                if (l in correlative && right == null && noun(i+1) && has(i+1,PolishForms.ACC) &&
                    !has(i+1,PolishForms.SG_VERB or PolishForms.PL_VERB) && !repeat) block(i)
                else if (repeat && l in correlative) block(i,r != null && l == "wszystko" && right == null)
                else if (l in correlative && right != null && (l != "to" || i == 1 || ws.getOrNull(i-2) in preps)) {
                    add(i)
                    if (i == 1) closeAfter(i+1,true)
                }
            }
            if (w == "gdzie" && l == "tam" && right != null) add(i)
            // A postposed "więc" may share the first predicate. A verb behind
            // a coordinating conjunction does not license a new clause here.
            val internalWiec = w == "więc" && right != null &&
                (i+1 until right).any { ws[it] in joins || comma[it] }
            if (internalWiec) block(i)
            if (!internalWiec && w in link && l !in joins && l !in preps && r != null && w != "że" && w != "iż" && l !in setOf("po","tak","tylko","chyba") &&
                (left != null || w == "czyli") && (right != null || w in setOf("czyli","ale","lecz"))) add(i)
            if (w in time && left != null && right != null && l !in joins && l !in preps &&
                l !in focus &&
                w != "aż" && (w != "kiedy" || l !in setOf("od","do"))) add(i)
            if (w == "to" && opener > 0 && left != null && right != null && l !in joins &&
                (i == left+1 || i == left+2 && l == "się") &&
                !has(i+1,PolishForms.INFINITIVE) && (i+1..right).none { comma[it] }) add(i,true)
            if (w == "tym" && ws.first() == "im" && left != null && right != null) add(i)
            if (w in setOf("albo","bądź","ani","czy","i") && l !in joins && r != null) {
                val prev = ws.subList(0,i).lastIndexOf(w)
                if (prev >= 0 && (prev+1 until i).none { comma[it] }) {
                    if (prev == 0 && w != "i" && left != null && right != null) add(i)
                    else if (i == prev+2 && noun(i-1) && noun(i+1) && !verb(i+1)) add(i,true)
                } else if (prev < 0 && noun(i-1) && noun(i+1) && !verb(i-1) && !verb(i+1) &&
                    (0 until i).none { comma[it] } && right == null) block(i)
            }
            if (w == "a" && (maxOf(0,i-4) until i).any { ws[it] == "między" || ws[it] == "pomiędzy" } &&
                noun(i-1) && noun(i+1) && (0 until i).none { comma[it] }) {
                // Only suggest deletion for two confirmed instrumental forms.
                block(i,has(i-1,PolishForms.INST) && has(i+1,PolishForms.INST) && l != r)
            }
            if (w == "jak" && r == "i") {
                // Additive coordination is not a simple comparison. Only an
                // explicit first member licenses insertion by this rule.
                block(i+1)
                val first = ws.subList(0,i).lastIndexOf("zarówno")
                if (first >= 0 && first+1 < i && closed(i+2) &&
                    (first+1 until i).none { comma[it] || ws[it] == "jak" }) add(i)
            } else if (w == "jak" && right == null) {
                if ((l == "tak" || has(i-1,PolishForms.ADJ)) &&
                    (i+1 until n).none { has(it,PolishForms.INFINITIVE or PolishForms.SG_VERB or PolishForms.PL_VERB) })
                    block(i)
                if (l in compares && noun(i+1)) block(i,true)
            }
            // Two parallel infinitives with a single disjunctive conjunction.
            if (w == "czy" && has(i+1,PolishForms.INFINITIVE) &&
                has(0,PolishForms.INFINITIVE) && (1 until i).none {
                    comma[it] || ws[it] in joins || ws[it] in link || ws[it] in time || verb(it)
                }) block(i)
            if (w == "tylko" && right == null && (noun(i+1) || r in setOf("jeden","dwa","trzy","cztery","pięć"))) block(i)
            if (w == "gdzie" && l == "tam" && opener > 0 && right != null) {
                val resume = (right+1 until minOf(n,right+7)).firstOrNull { ws[it] == "to" }
                if (resume != null && finite(resume+1,resume+5) != null &&
                    (right+1 until resume).all { noun(it) && !comma[it] }) {
                    add(resume,true)
                    for (j in right+2 until resume) if (has(j,PolishForms.GEN)) block(j)
                }
            }
        }
        if (opener > 0) closeAfter(opener,false)
        if (has(0,PolishForms.PARTICIPLE) && ws[0] != "wyjąwszy") {
            val p = finite(1,8)
            if (p != null && (1 until p).none { comma[it] || ws[it] in joins || ws[it] in rel || ws[it] in time } &&
                ws[p-1] !in joins && ws[p-1] !in preps && ws[p-1] != "nie") add(p,true)
        }
        if (ms[0].value.first().isUpperCase() && has(0,PolishForms.NAME_VOC or PolishForms.VOC) &&
            (has(0,PolishForms.NAME_VOC) || !has(0,PolishForms.NOM or PolishForms.ACC)) &&
            (has(1,PolishForms.IMPERATIVE) || ws[1] in setOf("możesz","proszę","pomożesz","czy"))) add(1,true)
        for (i in 1 until n-2) {
            if (ws[i] in setOf("jak","moim","rzecz")) {
                for (end in i+2..minOf(n-1,i+3)) if (ws.subList(i,end).joinToString(" ") in asides &&
                    noun(i-1) && verb(end)) {
                    add(i,true)
                    add(end,true)
                }
            }
            if (noun(i) && noun(i+1) && noun(i+2) && verb(i-1) &&
                (i..i+2).all { has(it,PolishForms.ACC) && !has(it,PolishForms.ADJ or PolishForms.GEN) } &&
                (i+3 == n || ws[i+3] in setOf("i","oraz","lub"))) {
                add(i+1,true)
                add(i+2,true)
            }
        }
        fun additional(i: Int) {
            if (i in 1 until n && !comma[i] && closed(i) && !ReviewV5.letterName(ws,i))
                plan.supplement(ReviewEdit(offsets[i],"",",",ReviewKind.COMMA,previewOnly=true))
        }
        Sentence(ws,flags,ms,text,comma,::add,::additional) { block(it) }.apply()
        return plan
    }
}
