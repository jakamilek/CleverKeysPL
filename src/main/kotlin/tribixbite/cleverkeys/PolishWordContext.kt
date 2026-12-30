package tribixbite.cleverkeys

import java.io.InputStream

/** Local LFG classifier. Candidates must be dictionary readings before scoring. */
internal class PolishWordContext(input: InputStream) {
    private val types = HashMap<String,String>()
    private val weights = HashMap<String,IntArray>()
    private val relatives = ArrayList<String>()
    private val token = Regex("[a-ząćęłńóśźżA-ZĄĆĘŁŃÓŚŹŻ]+|[,!?….\r\n]|\\S")

    init {
        input.bufferedReader().useLines { lines ->
            for (line in lines) {
                val parts = line.split('\t')
                when (parts[0]) {
                    "A" -> relatives.add(parts[1])
                    "T" -> types[parts[1]] = parts[2]
                    "W" -> weights[parts[1]] = intArrayOf(parts[2].toInt(),parts[3].toInt())
                    else -> error("Invalid Polish context model")
                }
            }
        }
        require("b" in weights && relatives.size in 1..128)
    }

    private fun score(seq: List<String>, at: Int): IntArray {
        val result = IntArray(2)
        fun add(key: String) {
            val w = weights[key] ?: return
            result[0] += w[0]
            result[1] += w[1]
        }
        add("b")
        for (side in intArrayOf(-1,1)) {
            var history = ""
            for (d in 1..3) {
                val raw = seq.getOrNull(at+side*d)
                val word = if (raw == null || raw in stops) "#" else raw
                val type = types[word] ?: if (word == "#") "#" else "_"
                val pos = (d*side).toString()
                add(pos+"w"+word)
                add(pos+"t"+type)
                if (word.length >= 3) add(pos+"s"+word.takeLast(2))
                history += "/"+type
                if (d > 1) add(pos+"h"+history)
                if (word == "#") break
            }
        }
        return result
    }

    // Only structurally close forms, with one unambiguous alternative.
    private fun consonants(w: String) = PolishSpellChecker.fold(w).filterNot { it in "aeiouy" }

    // A plural-only noun followed by an unambiguously singular verb is
    // suspicious after a comma. Stop at possible intervening subjects.
    private fun numberConflict(seq: List<String>, at: Int, forms: PolishForms, flags: Int): Boolean {
        if (flags and (PolishForms.SG_NOUN or PolishForms.PL_NOUN) != PolishForms.PL_NOUN) return false
        val before = seq.getOrNull(at-2) ?: return false
        if (forms.flags(before) and PolishForms.SG_NOUN == 0) return false
        for (i in at+1..at+3) {
            val word = seq.getOrNull(i) ?: return false
            val v = forms.flags(word)
            if (v and PolishForms.PL_VERB != 0) return false
            if (v and PolishForms.SG_VERB != 0) return true
            if (types[word] !in modifiers) return false
        }
        return false
    }

    fun suggest(text: String, spans: List<SpellSpan>, forms: PolishForms): Map<Int,String> {
        if (text.length !in 3..1024 || spans.isEmpty()) return emptyMap()
        val words = token.findAll(text).toList()
        val seq = words.map { it.value.lowercase() }
        val allowed = spans.associate { it.start to it.length }
        val result = HashMap<Int,String>()
        for ((i,match) in words.withIndex()) {
            val w = seq[i]
            if (allowed[match.range.first] != w.length || match.value != w || w.length !in 4..32) continue
            if (w == "wiek" && indirectQuestion(seq,i) { word ->
                    val f = forms.flags(word)
                    f and (PolishForms.SG_VERB or PolishForms.PL_VERB) != 0 && f and PolishForms.NOUN == 0
                }) {
                result[match.range.first] = "wiem"
                continue
            }
            val flags = forms.flags(w)
            val noun = flags and PolishForms.NOUN != 0
            val infinitive = flags and PolishForms.INFINITIVE != 0
            if (noun == infinitive) continue
            val left = seq.getOrNull(i-1)
            val right = seq.getOrNull(i+1)
            if (left == null || left in stops) continue
            val base = PolishSpellChecker.fold(w)
            val other = if (noun) PolishForms.INFINITIVE else PolishForms.NOUN
            val twin = forms.variants(base,other).singleOrNull()
            val relative = if (noun && left == "," && right?.firstOrNull()?.isLetter() == true && w.length >= 5)
                relatives.singleOrNull { it.length == w.length && it.first() == w.first() && it.last() == w.last() &&
                    consonants(it) == consonants(w) && it != w && forms.flags(it) != 0 }
            else null
            if (twin == null && relative == null) continue
            val (inf,pron) = score(seq,i)
            val fix = when {
                relative != null && (pron >= 200 && pron > inf || numberConflict(seq,i,forms,flags)) -> relative
                twin != null && noun && inf >= 120 && inf > pron && types[left] in governors -> twin
                twin != null && infinitive && inf <= -500 && pron < 0 && types[left] == "ADP" -> twin
                else -> continue
            }
            result[match.range.first] = fix
        }
        return result
    }

    companion object {
        const val PREFS = "pl_spell_options"
        const val ENABLED = "context_v58"
        private val stops = setOf(".","!","?","…","\n","\r")
        // Both words exist. Require sentence-initial negation, an indirect
        // question and an actual finite verb, even when the comma is missing.
        private val questions = setOf("kiedy","czy","gdzie","dlaczego","czemu","jak","skąd","dokąd",
            "kto","co","ile","kogo","komu","czego","czym")
        private val particles = setOf("ty","on","ona","oni","one","się","nie","to","już","teraz","jutro")
        fun indirectQuestion(seq: List<String>, at: Int, verb: (String) -> Boolean): Boolean {
            if (seq.getOrNull(at-1) != "nie" || (at > 1 && seq[at-2] !in stops)) return false
            val q = if (seq.getOrNull(at+1) == ",") at+2 else at+1
            if (seq.getOrNull(q) !in questions) return false
            for (j in q+1..q+3) {
                val word = seq.getOrNull(j) ?: return false
                if (word !in particles) return verb(word)
            }
            return false
        }

        private val modifiers = setOf("ADV","PART")
        private val governors = setOf("VERB","AUX","PRON","INF","ADV")
    }
}
