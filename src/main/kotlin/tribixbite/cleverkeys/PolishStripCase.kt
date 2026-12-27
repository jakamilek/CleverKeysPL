package tribixbite.cleverkeys

import tribixbite.cleverkeys.langpack.LanguageIntelligenceProvider

/** The slot owner chooses a mode. Never infer it from the winning word:
 * a proper name in mid-sentence does not capitalize its competitors.
 * Apply only to words for the same position, before appending next words.
 */
internal object PolishStripCase {
    // A one-word override applies to initials only. Preserve acronyms,
    // internal capitals and the suggestion bar's non-word actions.
    fun lowerInitial(word: String): String {
        if (word.firstOrNull()?.isUpperCase() != true ||
            !word.drop(1).all { it.isLowerCase() }) return word
        return word.replaceFirstChar { it.lowercaseChar() }
    }

    fun lowerChoices(words: MutableList<String>, scores: MutableList<Int>,
                     metas: MutableList<SuggestionMeta>, committed: Boolean = false) {
        if (words.isEmpty() || words.size != metas.size || words.size != scores.size) return
        val first = lowerInitial(words.first())
        if (!committed && first != words.first() && first in words)
            PolishSuggestionOrder.move(first,0,words,scores,metas)
        val available = words.toHashSet()
        for (i in (if (committed) 1 else 0) until words.size) {
            val lower = lowerInitial(words[i])
            if (lower != words[i] && available.add(lower)) words[i] = lower
        }
    }

    enum class Mode { ORDINARY, INITIAL, STREET, LOCKED }

    fun mode(locked: Boolean, initial: Boolean, street: Boolean): Mode = when {
        locked -> Mode.LOCKED
        initial -> Mode.INITIAL
        street -> Mode.STREET
        else -> Mode.ORDINARY
    }

    /** Presentation only. Keep indices aligned with scores and origins. Never
     * rewrite the committed anchor, an explicit case choice or an action chip.
     */
    fun finish(words: MutableList<String>, mode: Mode,
               provider: LanguageIntelligenceProvider? = null,
               committed: Boolean = false) {
        if (words.isEmpty() || (mode == Mode.ORDINARY && provider == null)) return
        val shown = words.toHashSet()
        for (i in (if (committed) 1 else 0) until words.size) {
            val word = words[i]
            if (word.length !in 1..48 || !word.all { it.isLetter() }) continue
            if (mode != Mode.LOCKED && !word.all { it.isLowerCase() }) continue
            if (mode == Mode.STREET && PolishAbbreviation.keepStreetCase(word)) continue
            val form = when (mode) {
                Mode.LOCKED -> word.uppercase()
                Mode.INITIAL, Mode.STREET -> word.replaceFirstChar { it.uppercaseChar() }
                Mode.ORDINARY -> {
                    // Only unanimous name metadata. Do not guess for homonyms.
                    val surface = provider?.lookup(word)?.capitalization?.variants
                        ?.singleOrNull()?.surface ?: continue
                    if (surface.firstOrNull()?.isUpperCase() != true ||
                        !surface.equals(word,ignoreCase = true)) continue
                    surface
                }
            }
            // A separately available spelling is intentional (e.g. Łódź / łódź).
            if (form != word && shown.add(form)) words[i] = form
        }
    }
}
