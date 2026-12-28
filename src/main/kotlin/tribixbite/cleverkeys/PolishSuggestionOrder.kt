package tribixbite.cleverkeys

/** Reorder the visible strip after decoding. Keep scores and provenance with each spelling. */
internal object PolishSuggestionOrder {
    // Horizontal editor spacing only. A newline starts a fresh context.
    fun zeAfter(prefix: String): String? {
        val left = prefix.trimEnd(' ', '\t', '\u00a0', '\u202f')
        if (left.endsWith(',')) return "że"
        if (left.length == prefix.length) return null
        val last = left.takeLastWhile { it.isLetter() }.lowercase()
        return when (last) {
            "mimo", "pomimo", "chyba", "dlatego" -> "że"
            "razem", "wracam", "wróciłem", "wróciłam" -> "ze"
            else -> null
        }
    }

    fun front(word: String, words: MutableList<String>, scores: MutableList<Int>,
              metas: MutableList<SuggestionMeta>) {
        move(word, 0, words, scores, metas)
        // Do not let final swipe autocorrect undo this exact spelling.
        metas[0] = metas[0].copy(preserveExactCase = true)
    }

    fun move(word: String, target: Int, words: MutableList<String>,
             scores: MutableList<Int>, metas: MutableList<SuggestionMeta>) {
        val index = words.indexOf(word)
        if (index == target) return
        val score = if (index >= 0) scores.removeAt(index) else 0
        val meta = if (index >= 0) metas.removeAt(index)
            else SuggestionMeta(SuggestionOrigin.DICTIONARY_PREFIX, preserveExactCase = true)
        if (index >= 0) words.removeAt(index)
        words.add(target, word)
        scores.add(target, score)
        metas.add(target, meta)
    }

    // The full remainder must match. Probe only the short list from this
    // gesture; no second decode, dictionary scan or change to the commit.
    fun missingInitial(keys: String, words: MutableList<String>, scores: MutableList<Int>,
                       metas: MutableList<SuggestionMeta>, predictor: Predictor): Boolean {
        val word = words.firstOrNull() ?: return false
        if (keys.isEmpty() || word.length !in 4..32 || !word.all(Char::isLetter) ||
            !word.drop(1).all(Char::isLowerCase) || words.size != scores.size ||
            words.size != metas.size || (words.size >= 3 && ending(words[1]) == words[2])) return false
        val base = word.lowercase()
        val forms = keys.take(6).map { it + base }
        fun enabled(key: String) = predictor.isInDictionary(key,false) && !predictor.isWordDisabled(key)
        // Prefer a surviving engine candidate. Reuse its score and provenance.
        val existing = words.firstOrNull { it.lowercase() in forms && enabled(it.lowercase()) }
        if (existing != null && words.indexOf(existing) <= 2) return true
        val other = existing ?: forms.firstOrNull(::enabled)?.let {
            if (word.first().isUpperCase()) it.replaceFirstChar { c -> c.uppercaseChar() } else it
        } ?: return false
        move(other,minOf(2,words.size),words,scores,metas)
        return true
    }

    // A neighbouring Y/U release is evidence for an alternative, never an
    // automatic correction. Do not evict an existing paired spelling.
    fun adjacentEnding(words: MutableList<String>, scores: MutableList<Int>,
                       metas: MutableList<SuggestionMeta>, predictor: Predictor) {
        val anchor = words.firstOrNull() ?: return
        if (anchor.length !in 4..32 || !anchor.all { it.isLetter() } ||
            words.size != scores.size || words.size != metas.size) return
        val last = when (anchor.last()) {
            'y' -> 'u'; 'u' -> 'y'; 'Y' -> 'U'; 'U' -> 'Y'; else -> return
        }
        val other = anchor.dropLast(1) + last
        if (words.take(3).any { it.equals(other,true) } ||
            (words.size >= 3 && ending(words[1]) == words[2])) return
        if (predictor.isInDictionary(other.lowercase(),false) && !predictor.isWordDisabled(other.lowercase()))
            move(other,minOf(2,words.size),words,scores,metas)
    }

    // Only on a deliberate tap. Keep real ranked words and add a small
    // bounded set of dictionary-confirmed alternatives with the same stem.
    fun nearbyForms(word: String, previous: List<String>, predictor: Predictor): List<String> {
        val result = linkedSetOf(word)
        val stem = word.dropLast(1)
        val prior = previous.filter { it.length in 1..48 && it.all(Char::isLetter) &&
            !predictor.isWordDisabled(it.lowercase()) }
        if (word.length in 4..32) {
            val endings = when (word.last().lowercaseChar()) {
                'a','ą' -> "aąyęie"
                'e','ę' -> "eęayąi"
                'y','u','i' -> "yuiaąe"
                else -> ""
            }
            for (letter in endings) {
                val form = stem + (if (word.last().isUpperCase()) letter.uppercaseChar() else letter)
                if (form == word) continue
                val key = form.lowercase()
                if (form in prior || predictor.isInDictionary(key,false) && !predictor.isWordDisabled(key))
                    result.add(form)
                if (result.size >= 4) break
            }
        }
        result.addAll(prior)
        return result.toList()
    }

    // The counterpart must be an exact enabled word, never an inferred inflection.
    fun ending(word: String): String? {
        if (word.length !in 3..48 || !word.all { it.isLetter() }) return null
        val last = word.last()
        val other = when (last.lowercaseChar()) {
            'a' -> 'ą'
            'ą' -> 'a'
            'e' -> 'ę'
            'ę' -> 'e'
            else -> return null
        }
        return word.dropLast(1) + if (last.isUpperCase()) other.uppercaseChar() else other
    }

    fun counterpart(word: String, predictor: Predictor): String? {
        val other = ending(word) ?: return null
        val key = other.lowercase()
        return other.takeIf { predictor.isInDictionary(key, false) && !predictor.isWordDisabled(key) }
    }

    // Final display pass, after the commit and SI evidence. A paired spelling
    // hint needs both free slots. An existing pair at the front takes priority.
    fun pairStrip(words: MutableList<String>, scores: MutableList<Int>, metas: MutableList<SuggestionMeta>,
                  predictor: Predictor, hint: String?, preferOther: (String, String) -> Boolean) {
        if (words.isEmpty() || words.size != scores.size || words.size != metas.size) return
        fun place(form: String, index: Int) {
            val actual = words.firstOrNull { it.equals(form, true) } ?: form
            move(actual, index, words, scores, metas)
        }
        val front = words.first()
        counterpart(front, predictor)?.let {
            place(it, 1)
            return
        }
        val spelling = hint?.takeIf { !it.equals(front, true) && counterpart(it, predictor) != null }
        val base = spelling ?: words.getOrNull(1) ?: return
        val other = counterpart(base, predictor) ?: return
        if (other.equals(front, true) || predictor.isWordDisabled(base.lowercase())) return
        val swap = preferOther(base.lowercase(), other.lowercase())
        place(if (swap) other else base, 1)
        place(if (swap) base else other, 2)
    }

    private val families = listOf("aą", "cć", "eę", "lł", "nń", "oó", "sś", "zżź")

    // Bounded fallback for spellings such as drze / drżę. Never scan the dictionary
    // or enumerate all accents of a long word on the input thread.
    private fun findAlternative(anchor: String, known: (String) -> Boolean): String? {
        val letters = anchor.toCharArray()
        var budget = 32
        fun search(end: Int, changes: Int): String? {
            for (i in end - 1 downTo changes - 1) {
                val original = anchor[i]
                val family = families.firstOrNull { original.lowercaseChar() in it } ?: continue
                for (other in family) {
                    if (other == original.lowercaseChar()) continue
                    if (budget-- <= 0) return null
                    letters[i] = if (original.isUpperCase()) other.uppercaseChar() else other
                    val match = if (changes == 1) String(letters).takeIf(known)
                        else search(i, changes - 1)
                    letters[i] = original
                    if (match != null) return match
                }
            }
            return null
        }
        return search(anchor.length, 2) ?: search(anchor.length, 3)
    }

    fun arrange(
        anchor: String, words: MutableList<String>, scores: MutableList<Int>,
        metas: MutableList<SuggestionMeta>, predictor: Predictor, committed: Boolean,
        polishForms: Map<String, List<String>> = emptyMap()
    ) {
        if (words.size != scores.size || words.size != metas.size ||
            anchor.length !in 2..48 || !anchor.all { it.isLetter() }) return

        fun known(word: String) = predictor.isInDictionary(word, false) && !predictor.isWordDisabled(word)
        val anchorIndex = words.indexOf(anchor)
        val showAnchor = committed || known(anchor)

        if (showAnchor && anchorIndex != 0) move(anchor, 0, words, scores, metas)
        val folded = SwipeSurfaceVariants.foldPolish(anchor)
        val nearby = linkedSetOf<String>()
        // Prefer a change in the ending. Probe only single-letter substitutions
        // and require exact dictionary membership, even for very short words.
        for (i in anchor.indices.reversed()) {
            val letter = anchor[i]
            val family = families.firstOrNull { letter.lowercaseChar() in it } ?: continue
            for (alternative in family) {
                if (alternative == letter.lowercaseChar()) continue
                val replacement = if (letter.isUpperCase()) alternative.uppercaseChar() else alternative
                val candidate = anchor.replaceRange(i, i + 1, replacement.toString())
                // Keep the first ranked casing so a duplicate case does not displace another word.
                val existing = words.firstOrNull { it.equals(candidate, true) }
                if (existing != null || known(candidate)) nearby.add(existing ?: candidate)
            }
        }
        // Multi-accent candidates already supplied by the decoder are also valid.
        val seen = nearby.mapTo(mutableSetOf()) { it.lowercase() }
        for (word in words) {
            if (word.length == anchor.length && !word.equals(anchor, true) &&
                SwipeSurfaceVariants.foldPolish(word) == folded && seen.add(word.lowercase())) nearby.add(word)
        }
        // CTC may collapse several accented letters in a single path. Preserve
        // existing decoder candidates and check disabled words again at display time.
        for (form in polishForms[folded].orEmpty()) {
            if (nearby.size >= 2) break
            if (form == anchor.lowercase() || !seen.add(form) || !known(form)) continue
            nearby.add(when {
                anchor.all { it.isUpperCase() } -> form.uppercase()
                anchor.first().isUpperCase() -> form.replaceFirstChar { it.uppercaseChar() }
                else -> form
            })
        }
        if (nearby.isEmpty()) findAlternative(anchor, ::known)?.let { nearby.add(it) }
        val start = if (showAnchor) 1 else 0
        nearby.take(2).forEachIndexed { index, word -> move(word, start + index, words, scores, metas) }
    }
}
