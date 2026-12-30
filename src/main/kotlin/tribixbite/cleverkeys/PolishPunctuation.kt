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

    // IME fast path. No SGJP load and no look-ahead on the gesture thread.
    fun quick(left: String, right: String) = left !in joins && left !in preps &&
        right in setOf("ponieważ","gdyż","toteż") && left.length >= 3

    class Plan {
        private val vetoed = hashSetOf<Int>()
        private val edits = linkedMapOf<Int,ReviewEdit>()
        fun protect(at: Int) { vetoed.add(at) }
        fun offer(e: ReviewEdit) {
            if (edits[e.start]?.previewOnly != false) edits[e.start] = e
        }
        fun apply(marks: MutableList<ReviewEdit>) {
            if (vetoed.isEmpty() && edits.isEmpty()) return
            marks.removeAll { it.kind == ReviewKind.COMMA && it.start in vetoed }
            for (e in edits.values) {
                if (e.start in vetoed && e.old.isEmpty()) continue
                val end = e.start + maxOf(1,e.old.length)
                if (marks.any { it.start < end && it.start + maxOf(1,it.old.length) > e.start &&
                        (it.kind != ReviewKind.COMMA || it.old.isNotEmpty()) }) continue
                marks.removeAll { it.kind == ReviewKind.COMMA && it.start in e.start until end }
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
        for (i in 1 until n) {
            val pos = ms[i-1].range.last+1
            offsets[i] = base+pos
            when (text.substring(pos,ms[i].range.first)) {
                " " -> Unit
                ", " -> comma[i] = true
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
        }
        var opener = if (ws.first() in time) 1 else -1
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
            if (w == "że" || w == "gdy" || w == "kiedy" || w == "jeżeli") {
                val a = (maxOf(0,i-2) until i).firstOrNull { ws.subList(it,i+1).joinToString(" ") in compound }
                if (a != null) {
                    phrase(a,i)
                    if (a == 0) opener = i+1
                    continue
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
        return plan
    }
}
