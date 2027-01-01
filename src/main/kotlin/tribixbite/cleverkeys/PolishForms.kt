package tribixbite.cleverkeys

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** SGJP minimal acyclic automaton. Absolute reads only, shared by simultaneous sessions. */
internal class PolishForms(input: ByteBuffer, private val exact: Set<String>) {
    fun recognizes(word: String) = word in exact
    private val data = input.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
    val size: Int
    private val root: Int
    init {
        require(data.limit() in 5..16_777_216 && data[0] == 0x38354c50)
        size = data[1]
        root = data[2]
        require(size in 2_000_000..8_000_000 && root in 1 until data.limit()-3)
        require(root+4+(header(root) and 255) == data.limit())
    }

    private fun header(node: Int) = data[3+node]
    private fun step(node: Int, code: Int): Int {
        var low = 1
        var high = header(node) and 255
        while (low <= high) {
            val mid = (low+high) ushr 1
            val v = header(node+mid)
            val index = v and 63
            when {
                index < code -> low = mid+1
                index > code -> high = mid-1
                else -> return v ushr 6
            }
        }
        return -1
    }

    fun flags(lower: String): Int {
        var node = root
        for (c in lower) {
            val code = ABC.indexOf(c)+1
            if (code == 0) return 0
            node = step(node,code)
            if (node < 0) return 0
        }
        return header(node) ushr 8
    }

    /** Restore diacritics without expanding the dictionary or enumerating unrelated prefixes. */
    fun variants(plain: String, want: Int = 1): List<String> {
        if (plain.length !in 3..48) return emptyList()
        val out = ArrayList<String>(3)
        val buffer = CharArray(plain.length)
        var budget = 160
        fun walk(node: Int, i: Int) {
            if (--budget < 0 || out.size == 6) return
            if (i == plain.length) {
                if ((header(node) ushr 8) and want != 0) out.add(String(buffer))
                return
            }
            val key = plain[i] - 'a'
            if (key !in keys.indices) return
            for (code in keys[key]) {
                val child = step(node,code)
                if (child >= 0) {
                    buffer[i] = ABC[code-1]
                    walk(child,i+1)
                }
            }
        }
        walk(root,0)
        return out
    }

    // Review only a recorded swipe. The masks are unions of readings, so a
    // compatible noun can veto a warning but can never force a substitution.
    fun expandedNouns(text: String, start: Int, slate: List<String>): List<String> {
        val original = slate.firstOrNull() ?: return emptyList()
        if (start !in 1..text.length || original.length !in 4..10 ||
            !text[start-1].isWhitespace() || !original.all(Char::isLowerCase)) return emptyList()
        val mask = flags(original)
        if (mask and NOUN == 0 || mask and (SG_VERB or PL_VERB or ADJ) != 0) return emptyList()
        val words = text.substring(maxOf(0,start-48),start).trimEnd(' ','\t')
        val last = words.takeLastWhile(Char::isLetter)
        if (last.isEmpty() || (words.length > last.length && !words[words.length-last.length-1].isWhitespace()))
            return emptyList()
        val needed = when (last.lowercase()) {
            in genitivePrepositions -> GEN
            in possessives -> {
                val before = words.dropLast(last.length).trimEnd(' ','\t')
                val verb = before.takeLastWhile(Char::isLetter)
                if (verb.lowercase() !in singularCopulas ||
                    (before.length > verb.length && !before[before.length-verb.length-1].isWhitespace())) return emptyList()
                NEUT or NOM or SG_NOUN
            }
            else -> return emptyList()
        }
        if (mask and needed == needed) return emptyList()
        fun path(word: String) = buildString(word.length) { for (c in word) append(BASE[ABC.indexOf(c)]) }
        val seed = path(original)
        return slate.drop(1).take(4).filter { word ->
            if (word.length != seed.length+2 || !word.all(Char::isLowerCase)) return@filter false
            val f = flags(word)
            if (f and NOUN == 0 || f and needed != needed) return@filter false
            val expanded = path(word)
            (1 until seed.length).any { i -> expanded.removeRange(i,i+2) == seed }
        }.distinct()
    }

    companion object {
        private val genitivePrepositions = setOf("do","od","bez","dla","według","wśród","obok","zamiast","oprócz","wobec")
        private val possessives = setOf("moje","twoje","swoje","nasze","wasze")
        private val singularCopulas = setOf("jest","było","będzie")
        const val NOUN = 2
        const val INFINITIVE = 4
        const val LOWER = 8
        const val SG_NOUN = 16
        const val PL_NOUN = 32
        const val SG_VERB = 64
        const val PL_VERB = 128
        // All possible readings, unioned by surface form (spell58.py).
        const val MASC = 1 shl 8
        const val FEM = 1 shl 9
        const val NEUT = 1 shl 10
        const val NOM = 1 shl 11
        const val GEN = 1 shl 12
        const val DAT = 1 shl 13
        const val ACC = 1 shl 14
        const val INST = 1 shl 15
        const val LOC = 1 shl 16
        const val VOC = 1 shl 17
        const val PARTICIPLE = 1 shl 18
        const val ADJ = 1 shl 19
        const val NAME_VOC = 1 shl 20
        const val IMPERATIVE = 1 shl 21
        const val ADVERB = 1 shl 22
        const val PREP = 1 shl 23
        private const val ABC = "abcdefghijklmnopqrstuvwxyząćęłńóśźż"
        private const val BASE = "abcdefghijklmnopqrstuvwxyzacelnoszz"
        private val keys = Array(26) { i ->
            ABC.indices.filter { BASE[it]-'a' == i }.map { it+1 }.toIntArray()
        }
    }
}

/** Compact companion to the flags trie. Generated from the same SGJP release.
 * Only loaded by the opt-in spelling process. No mutable document state. */
internal class PolishSyntax615(private val data: String) {
    private val offsets = IntArray(data.count { it == '\n' }+1).also { a ->
        require(a.size in 2..1_000_000 && data.endsWith('\n'))
        for (i in 1 until a.size) a[i] = data.indexOf('\n',a[i-1])+1
    }
    fun get(key: String): String? {
        var a = 0
        var b = offsets.lastIndex
        while (a < b) {
            val m = (a+b) ushr 1
            val start = offsets[m]
            val split = data.indexOf('\t',start)
            val delta = data.substring(start,split).compareTo(key)
            if (delta == 0) return data.substring(split+1,offsets[m+1]-1)
            if (delta < 0) a = m+1 else b = m
        }
        return null
    }

    // Only reconsider the original slate after the writer supplies context.
    // Abstain on ties, mismatched parts of speech and explicit punctuation.
    fun gesture(text: String, ms: List<MatchResult>, i: Int, choices: List<String>,
                forms: PolishForms): String? {
        if (i !in ms.indices || choices.size < 2 || choices.first() != ms[i].value) return null
        val old = choices.first()
        if (old.drop(1).any(Char::isUpperCase) || old.first().isUpperCase() && i != 0) return null
        fun word(j: Int): String {
            if (j !in ms.indices) return ""
            for (p in minOf(i,j) until maxOf(i,j))
                if (text.substring(ms[p].range.last+1,ms[p+1].range.first) != " ") return ""
            return ms[j].value.lowercase()
        }
        fun role(w: String) = get("R"+w)?.split(',').orEmpty()
        val left = role(word(i-1))
        val r = word(i+1)
        val recipient = r in listOf("mi","ci","mu","jej","nam","wam","im","mnie","sobie")
        val item = word(if (recipient) i+2 else i+1)
        val obj = role(item)
        val wanted = when {
            "submit" in left && r == "o" && forms.flags(word(i+2)) and PolishForms.ACC != 0 -> "document"
            "weather" in obj && !recipient && forms.flags(item) and PolishForms.NOM != 0 -> "motion"
            recipient && "physical" in obj && forms.flags(item) and PolishForms.ACC != 0 -> "transfer"
            "text" in obj && !recipient && forms.flags(item) and PolishForms.ACC != 0 -> "message"
            else -> return null
        }
        val original = old.lowercase()
        val kind = if (wanted == "document") PolishForms.ACC else
            forms.flags(original) and (PolishForms.SG_VERB or PolishForms.PL_VERB or PolishForms.INFINITIVE)
        val roles = role(original)
        if (kind == 0 || wanted in roles || wanted != "document" && roles.isEmpty()) return null
        // Texts can be handed over as well as written, including books.
        if (wanted == "message" && "transfer" in roles ||
            wanted == "transfer" && "message" in roles && "text" in obj) return null
        if (wanted == "document" && !original.endsWith("nie") && !original.endsWith("cie")) return null
        val candidate = choices.drop(1).take(4).map { it.lowercase() }.distinct().singleOrNull {
            it.length >= 3 && it.first() == original.first() && it.last() == original.last() &&
                forms.flags(it) and kind == kind && wanted in role(it) &&
                (wanted == "document" || it.takeLast(2) == original.takeLast(2))
        } ?: return null
        return if (old.first().isUpperCase()) candidate.replaceFirstChar { it.uppercaseChar() } else candidate
    }
}

/** Bounded, opt-in proposals for the review strip. Never edits the input
 * connection or changes decoder scores. Keep spans absolute and reversible. */
internal object PolishLanguage615 {
    private val lexical = Regex("""[a-zA-ZąćęłńóśźżĄĆĘŁŃÓŚŹŻ]+""")
    private val technical = Regex("""[@#_:/\\=]|[\p{L}]\.[\p{L}]|[\p{L}]['’\-][\p{L}]""")
    private val measure = Regex("""(?<![\p{L}\d.,+-])(\d{1,6}(?:,\d{1,3})?)(kg|mg|g|km|cm|mm|ml|m|km/h|kW|kWh|Hz|MHz|°C|h|min)(?=[ ,.!?)]|$)""")
    private val date = Regex("""(?<!\S)([0-3]?\d) (stycznia|lutego|marca|kwietnia|maja|czerwca|lipca|sierpnia|września|października|listopada|grudnia) ((?:19|20)\d\d) ?r(?= |$|[,!?])""")
    private val months = "stycznia lutego marca kwietnia maja czerwca lipca sierpnia września października listopada grudnia".split(' ')
    private val title = Regex("""(?<!\S)([Pp]rof|[Ii]nż|[Hh]ab|[Kk]s|[Śś]w)(?= [A-ZĄĆĘŁŃÓŚŹŻ][a-ząćęłńóśźż]+(?:[ ,.!?]|$))""")
    private val numbers = Regex("""(?<!\S)(art|ust|godz|str|poz|tel)(?= \d)""")
    private val genitive = setOf("do","od","dla","bez","wśród","obok","zamiast","według","wobec","oprócz","koło")
    private val longPronoun = genitive + setOf("na","o","przez","we","przy","ku","dzięki","przeciwko","po","za")
    private val short = setOf("mi","ci","mu","go","się","jej","ich","nam","im","wam")
    private val avoidDuplicate = setOf("to","że","co","jak","czy","tak","nie","i","albo","ani","jeszcze","bardzo","już","sam","sama")
    private val splitPrefix = setOf("na","po","w","z","za","od","do","bez","przy")
    private val subjectPronouns = setOf("on","ona","ono","to","ktoś","kto","nikt","coś","nic")
    private val oblique = setOf("z","ze","w","we","na","do","u","o","od","po","za","przy","przez")
    private val clauseStarts = setOf("że","bo","lecz","ale","gdy","jeśli","ponieważ")
    private val beforeObject = Regex(""".+(?:łem|łam|łeś|łaś|liśmy|łyśmy|liście|łyście)""")

    fun merge(marks: MutableList<ReviewEdit>, proposals: List<ReviewEdit>) {
        for (e in proposals) {
            fun overlaps(other: ReviewEdit) = other.start < e.start+e.old.length &&
                other.start+maxOf(1,other.old.length) > e.start
            // An exact token or phrase beats a typo guess. Never hide a
            // contextual alternative, a punctuation decision or a user edit.
            if (marks.any { overlaps(it) && it.kind != ReviewKind.SPELLING }) continue
            marks.removeAll { overlaps(it) }
            marks.add(e)
        }
    }

    fun edits(text: String, base: Int, forms: PolishForms, index: PolishSyntax615): List<ReviewEdit> {
        // ReviewScope.parts includes the final line separator. Preserve all
        // offsets, never allow a match to cross into a different line.
        if (text.length !in 3..1024) return emptyList()
        val line = text.trimEnd('\r','\n')
        if (line.length < 3) return emptyList()
        return lineEdits(line,base,forms,index)
    }

    private fun lineEdits(text: String, base: Int, forms: PolishForms, index: PolishSyntax615): List<ReviewEdit> {
        if (text.any { it in "@#_=\\\n\r" } ||
            text.contains("://") || text.contains("www.",true)) return emptyList()
        val out = ArrayList<ReviewEdit>()
        fun propose(a: Int, old: String, value: String, ending: Boolean = false, group: Int = -1) {
            if (old == value || old.length !in 1..48 || value.length !in 1..48 ||
                out.any { it.start < base+a+old.length && it.start+it.old.length > base+a }) return
            out.add(ReviewEdit(base+a,old,value,ReviewKind.ALTERNATIVE,ending=ending,previewOnly=true,groupAt=group))
        }
        for (m in measure.findAll(text)) {
            if (m.range.first > 0 && text[m.range.first-1] !in " (") continue
            propose(m.range.first,m.value,m.groupValues[1]+" "+m.groupValues[2])
        }
        if (technical.containsMatchIn(text)) return out
        for (m in date.findAll(text)) {
            val (day,month,year) = m.destructured
            val y = year.toInt()
            val days = when (months.indexOf(month)+1) {
                2 -> if (y%4 == 0 && (y%100 != 0 || y%400 == 0)) 29 else 28
                4,6,9,11 -> 30
                else -> 31
            }
            if (day.toInt() in 1..days) propose(m.range.first,m.value,"$day $month $year r.")
        }
        for (pattern in listOf(title,numbers)) for (m in pattern.findAll(text))
            propose(m.range.first,m.value,m.value+".")
        val ms = lexical.findAll(text).take(97).toList()
        if (ms.size !in 1..96) return out
        val w = ms.map { it.value.lowercase() }
        val f = IntArray(w.size) { forms.flags(w[it]) }
        fun has(i: Int, mask: Int) = i in f.indices && f[i] and mask != 0
        fun next(i: Int) = i in 1..ms.lastIndex && text.substring(ms[i-1].range.last+1,ms[i].range.first) == " "
        fun noun(i: Int) = has(i,PolishForms.NOUN)
        fun finite(i: Int) = has(i,PolishForms.SG_VERB or PolishForms.PL_VERB) && !noun(i) ||
            i in w.indices && beforeObject.matches(w[i])
        fun plain(i: Int) = i in ms.indices && ms[i].value == w[i]
        fun name(x: String): String = x.replaceFirstChar { it.uppercaseChar() }
        fun onlyName(x: String): Boolean {
            val reading = forms.flags(x)
            return reading != 0 && reading and PolishForms.LOWER == 0
        }
        // The apparent subject can be an object before a singular verb.
        // Look through modifiers for a possible postposed subject. A
        // preposition governs its own noun, not the rest of the clause.
        fun possibleSubjectAfter(left: Int, verb: Int): Boolean {
            if (!has(left,PolishForms.ACC or PolishForms.GEN or PolishForms.DAT)) return false
            var governed = false
            for (p in verb+1 until w.size) {
                if (!next(p)) {
                    // A number or other unparsed material may introduce a subject.
                    return text.substring(ms[p-1].range.last+1,ms[p].range.first).any(Char::isDigit)
                }
                val t = w[p]
                if (t in clauseStarts) break
                if (t == "się" || t == "nie") continue
                if (t in oblique ||
                    has(p,PolishForms.PREP) && !noun(p)) {
                    governed = true
                    continue
                }
                if (governed) {
                    if (noun(p) && !has(p,PolishForms.ADJ)) governed = false
                    continue
                }
                if (!plain(p) || t in subjectPronouns) return true
                if (has(p,PolishForms.SG_NOUN) && has(p,PolishForms.NOM)) {
                    // Allow an inflected animate object only when its lemma
                    // has corpus support and the competing subject does not.
                    if (p == verb+1 && has(p,PolishForms.ACC) &&
                        !has(p,PolishForms.ADJ) && index.get("A"+t) != null) continue
                    return true
                }
                if (t.length >= 3 && !has(p,PolishForms.LOWER)) return true
            }
            return false
        }
        // Match a contiguous phrase from the head noun backwards. Every
        // replacement comes from a single SGJP paradigm, never a suffix guess.
        for (i in 1 until w.size) {
            if (!next(i) || !plain(i) || !noun(i) ||
                text.getOrNull(ms[i].range.last+1)?.let { it !in " ,.?!»)”" } == true) continue
            val l = w[i-1]
            val raw = ms[i-1].value
            if (l in setOf("dwa","dwie") && raw.drop(1) == l.drop(1) &&
                has(i,PolishForms.PL_NOUN) && has(i,PolishForms.ACC) &&
                !has(i,PolishForms.ADJ) && (i == 1 || next(i-1) && (finite(i-2) || w[i-2] == "mam"))) {
                val numeral = when (index.get("P"+w[i])) {
                    "f" -> "dwie"
                    "m" -> "dwa"
                    else -> continue
                }
                propose(ms[i-1].range.first,raw,if (raw == l) numeral else name(numeral),true)
                continue
            }
            if (!has(i,PolishForms.SG_NOUN) || has(i,PolishForms.PL_NOUN) ||
                !has(i-1,PolishForms.ADJ)) continue
            var start = i
            val rows = mutableMapOf<Int,List<String>>()
            while (start > 0 && next(start) && i-start < 3 && has(start-1,PolishForms.ADJ)) {
                val p = start-1
                if (!plain(p) && (p != 0 || ms[p].value != name(w[p]))) break
                val variants = index.get("Q"+w[p])?.split(',') ?: break
                if (variants.size != 5) break
                rows[p] = variants
                start--
            }
            if (start == i) continue
            val first = start == 0 && text.take(ms[start].range.first).isBlank()
            val gov = if (next(start)) w[start-1] else ""
            val gender = f[i] and (PolishForms.MASC or PolishForms.FEM or PolishForms.NEUT)
            val slot = when {
                first && has(i,PolishForms.NOM) && !has(i,PolishForms.ADJ) &&
                    next(i+1) && has(i+1,PolishForms.SG_VERB) && !has(i+1,PolishForms.PL_VERB) ->
                    when (gender) {
                        PolishForms.MASC -> 0
                        PolishForms.FEM -> 1
                        PolishForms.NEUT -> 2
                        else -> continue
                    }
                gender == PolishForms.FEM && !has(i,PolishForms.NOM or PolishForms.GEN) &&
                    has(i,PolishForms.ACC) && w[i].endsWith("ę") &&
                    (gov == "przez" || beforeObject.matches(gov)) -> 3
                gender == PolishForms.FEM && !has(i,PolishForms.NOM or PolishForms.GEN) &&
                    has(i,PolishForms.INST) && w[i].endsWith("ą") && gov in setOf("z","ze") -> 4
                else -> continue
            }
            val edits = (start until i).filter { rows.getValue(it)[slot] != w[it] }
            val group = if (edits.size > 1) base+ms[start].range.first else -1
            for (p in edits) {
                val value = rows.getValue(p)[slot]
                propose(ms[p].range.first,ms[p].value,if (plain(p)) value else name(value),true,group)
            }
        }
        for ((i,m) in ms.withIndex()) {
            val a = m.range.first
            val x = w[i]
            val raw = m.value
            if (raw.drop(1).any(Char::isUpperCase) ||
                a > 0 && text[a-1] !in " («„" ||
                text.getOrNull(m.range.last+1)?.let { it !in " ,.?!»)”" } == true) continue
            val l = if (next(i)) w[i-1] else ""
            val r = if (next(i+1)) w[i+1] else ""
            val prefix = text.take(a).isBlank()
            fun suggest(value: String, ending: Boolean = false) =
                propose(a,raw,if (raw != x) name(value) else value,ending)
            if (x == r && plain(i+1) && x !in avoidDuplicate &&
                (x in short || x in genitive || x in setOf("w","z","na","przez","przy") ||
                    noun(i) && !has(i,PolishForms.ADJ or PolishForms.ADVERB or PolishForms.SG_VERB or PolishForms.PL_VERB)) &&
                w.getOrNull(i+2) != x && l != x)
                propose(a,raw+" "+r,raw)
            if (x == "mi" && (l in longPronoun || prefix && r.isNotEmpty() && finite(i+1))) suggest("mnie")
            if (x == "że" && r in setOf("mną","sobą","wszystkimi","swym","swoim","swoją") &&
                l.isNotEmpty() && finite(i-1) && (i+2 until w.size).none { finite(it) }) suggest("ze")
            if (l in genitive || l in setOf("w","we","przy")) {
                val key = if (l in genitive) "G" else "L"
                if (raw == x && x.length >= 5 && index.get("C"+key+x) != null) {
                    // A following adjective can describe a common noun with
                    // the very same surface form as a geographic name.
                    if (!(noun(i) && next(i+1) && has(i+1,PolishForms.ADJ))) suggest(name(x))
                } else if (x.length >= 3) {
                    // A lowercase common noun may share a geographic name.
                    // Require a travel verb and an unambiguous geographic
                    // paradigm, and never override a valid genitive here.
                    val destination = l == "do" && raw == x && x.length >= 6 &&
                        next(i-1) && has(i,PolishForms.NOM) &&
                        !has(i,PolishForms.GEN or PolishForms.PREP or PolishForms.ADJ) &&
                        index.get("J"+w[i-2]) != null && index.get("D"+x) != null
                    if (onlyName(x) || raw != x || destination) {
                        val candidate = index.get(key+x)
                        if (candidate != null && forms.flags(candidate) != 0) suggest(name(candidate),true)
                        else if (raw == x && onlyName(x)) suggest(name(x))
                    }
                }
            } else if (plain(i) && !prefix && x.length >= 4 && onlyName(x) && l.isNotEmpty() &&
                (finite(i-1) || r.isNotEmpty() && finite(i+1))) suggest(name(x))
            if ((prefix || l in setOf("że","jeśli","kiedy","gdy","bo","ponieważ")) &&
                has(i,PolishForms.PL_NOUN) && has(i,PolishForms.NOM) &&
                !has(i,PolishForms.SG_NOUN or PolishForms.ADJ) && r.isNotEmpty()) {
                val j = if (r == "nie" || r == "się") i+2 else i+1
                if (next(j) && plain(j) && has(j,PolishForms.SG_VERB) && !has(j,PolishForms.PL_VERB) &&
                    (j+1 until w.size).none { finite(it) } && !possibleSubjectAfter(i,j)) {
                    val plural = index.get("V"+w[j]) ?: when (index.get("P"+x)) {
                        "p" -> index.get("B"+w[j])?.substringBefore(',')
                        "m","n","f" -> index.get("B"+w[j])?.substringAfter(',')
                        else -> null
                    }
                    if (plural != null && forms.flags(plural) and PolishForms.PL_VERB != 0)
                        propose(ms[j].range.first,w[j],plural,true)
                }
            }
            if (x.endsWith('a') && raw == x && x.length >= 3) {
                val target = x.dropLast(1)+"ą"
                val mask = forms.flags(target)
                if (l.isNotEmpty() && (l.endsWith("ym") || l.endsWith("im") || l.endsWith("ą")) &&
                    next(i-1) && w[i-2] in setOf("z","ze","nad","przed","pod") &&
                    has(i-1,PolishForms.ADJ) && has(i,PolishForms.NOM) && noun(i) &&
                    !has(i,PolishForms.INST) && mask and PolishForms.INST != 0) suggest(target,true)
                if (has(i,PolishForms.ADJ) && mask and PolishForms.ADJ != 0 && r.endsWith("ę") &&
                    has(i+1,PolishForms.FEM) && has(i+1,PolishForms.ACC) && !has(i+1,PolishForms.NOM) &&
                    (l == "przez" || l.isNotEmpty() && finite(i-1))) suggest(target,true)
            }
            // A name-only reading can collide with a negated first-person
            // verb at the start of a sentence. Preserve names elsewhere.
            if (x.startsWith("nie") && x.length >= 6 && !forms.recognizes(x)) {
                val rest = x.drop(3)
                val mask = forms.flags(rest)
                if (f[i] != 0 && !(prefix && onlyName(x) && (rest.endsWith('m') || rest.endsWith('ę')) &&
                        mask and PolishForms.SG_VERB != 0 && (r.isEmpty() || plain(i+1)))) continue
                if (mask and (PolishForms.INFINITIVE or PolishForms.SG_VERB or PolishForms.PL_VERB) != 0 &&
                    mask and (PolishForms.NOUN or PolishForms.ADJ) == 0) suggest("nie "+rest)
            }
            if (x == "nie" && r.length >= 3 && plain(i+1) && has(i+1,PolishForms.ADJ) &&
                !has(i+1,PolishForms.SG_VERB or PolishForms.PL_VERB) &&
                forms.flags(x+r) and PolishForms.ADJ != 0 && l !in setOf("wcale","bynajmniej","zupełnie") &&
                (i+2 until w.size).none { w[it] in setOf("ale","lecz","tylko","a","ani") })
                propose(a,raw+" "+r,raw+r)
            if (f[i] == 0 && x.length >= 6 && !forms.recognizes(x)) {
                val split = splitPrefix.singleOrNull { pre ->
                    if (!x.startsWith(pre)) false else {
                        val tail = x.drop(pre.length)
                        val mask = forms.flags(tail)
                        tail.length >= 4 && mask and PolishForms.LOWER != 0 &&
                            (mask and (PolishForms.ADVERB or PolishForms.ADJ) != 0 ||
                             mask and PolishForms.NOUN != 0 && mask and PolishForms.GEN != 0 && pre in genitive)
                    }
                }
                if (split != null) suggest(split+" "+x.drop(split.length))
            }
        }
        return out
    }
}
