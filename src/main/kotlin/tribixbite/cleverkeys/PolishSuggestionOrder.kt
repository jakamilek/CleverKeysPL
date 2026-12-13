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
