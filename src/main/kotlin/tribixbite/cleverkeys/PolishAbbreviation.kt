package tribixbite.cleverkeys

import android.text.InputType
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import tribixbite.cleverkeys.langpack.LanguageIntelligenceProvider

/** The lexical spelling, punctuation and sentence boundary are separate decisions. */
internal object PolishAbbreviation {
    private val open = setOf("itp", "itd")
    private val professional = setOf("prof", "inż")
    private val automatic = open + professional + setOf("np","dot","tj","tzn","tzw","godz","ul")
    private val multi = setOf("m.in","p.n.e","n.e","p.o")
    private val known = automatic + multi + setOf("hab","arch","im","dr","mgr","ok","art","ust","nr",
        "św","ds","poz","zob","tel","al","str","min")
    private val token = Regex("""(?:^|[\s\u00a0\u202f(„«"])([\p{L}.]{1,10})\.$""")
    private val words = Regex("""\p{L}+""")

    fun field(info: EditorInfo?): Boolean = info != null &&
        EditorSpacingPolicy.allowsAutomaticSpacing(info) && !EditorSpacingPolicy.keepPeriodAttached(info) &&
        (info.inputType and InputType.TYPE_MASK_VARIATION) in setOf(InputType.TYPE_TEXT_VARIATION_NORMAL,
            InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
            InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT)

    fun automatic(word: String) = word in automatic ||
        (word != "Dot" && word.replaceFirstChar { it.lowercaseChar() } in automatic)

    // The dot is preferred everywhere. These cues are for review segmentation
    // only: "na ul. Długiej" continues, "To był ul. Potem ..." may end a sentence.
    private val street = Regex("""(?i)(?:^|[\s\u00a0\u202f(„«"])(?:przy|na|do|od|z|ze)[ \t\u00a0\u202f]*\z""")
    fun streetContext(left: String): Boolean = street.containsMatchIn(left.takeLast(48))
    fun eligible(word: String) = automatic(word) || word in dottedTitles || word in chain

    fun addPeriod(word: String, left: String): Boolean =
        automatic(word) ||
            (word in dottedTitles && key(left) == "ul") ||
            (word == "hab" && bareTitle(left) == "dr") ||
            (word == "arch" && key(left) == "inż")

    fun typedPeriod(before: String, word: String): Boolean {
        if (!before.endsWith(word)) return false
        val left = before.dropLast(word.length)
        return (left.isEmpty() || left.last().isWhitespace() || left.last() in "([") && addPeriod(word,left)
    }

    fun streetPrefix(before: String): Boolean {
        if (key(before) != "ul") return false
        val left = before.trimEnd(' ', '\t', '\u00a0', '\u202f').dropLast(3)
        return left.lastOrNull()?.isWhitespace() == true && streetContext(left)
    }

    // A name can follow ul. directly or a title such as ul. gen. or ul. św.
    // These are title abbreviations, not a list of street names.
    // Require a preceding street abbreviation. Some titles, e.g. gen,
    // have unrelated meanings outside addresses. Leave case-dependent
    // contractions (dr, płk, bp...) and the ordinary word marsz alone.
    private val dottedTitles = setOf("św","gen","ks","prof","kpt","por","ppor",
        "kard","bł","inż","adm","plut","sierż","prym")
    private val bare = setOf("dr", "mgr")
    private val chain = setOf("hab", "arch")
    private val titles = dottedTitles + bare + chain + setOf("płk","ppłk","mjr","bp","abp","marsz")

    // Titles can introduce a proper name without introducing a sentence.
    // Keep this separate from address detection and the review segmenter.
    private val bareEnd = Regex("""(?i)(?:^|[\s\u00a0\u202f(„«"])(dr|mgr)[ \t\u00a0\u202f]*\z""")
    private fun bareTitle(before: String): String? =
        bareEnd.find(before.takeLast(48))?.groupValues?.get(1)?.lowercase()

    fun expectsName(before: String): Boolean =
        afterStreet(before) || key(before).let { it in professional || it in chain } ||
            bareTitle(before) != null

    fun bareTitleCommit(text: String): Boolean = text.trim().lowercase() in bare
    fun titleContinuation(lower: String, left: String): Boolean =
        expectsName(left) && (lower in bare || addPeriod(lower, left))

    fun automaticTitle(word: String): String? =
        word.lowercase().takeIf { (it in dottedTitles || it in bare || it in chain) && word == it.replaceFirstChar { c -> c.uppercaseChar() } }

    fun streetCandidate(word: String): Boolean = word == "ul" || word == "Ul" || word in dottedTitles || word in chain ||
            (word.lowercase() in professional && automatic(word))

    fun offerPeriod(word: String, left: String?): Boolean =
        streetCandidate(word) && addPeriod(word, left.orEmpty())
    private val address = Regex("""(?i)(?:^|[\s\u00a0\u202f(„«"])ul\.([ \t\u00a0\u202f]+[\p{L}]{1,6}\.?)?[ \t\u00a0\u202f]*\z""")

    fun afterStreet(before: String): Boolean {
        val match = address.find(before.takeLast(48)) ?: return false
        val title = match.groupValues[1].trim().lowercase()
        return title.isEmpty() || (title.removeSuffix(".") in titles &&
            (title.endsWith('.') || title == "dr" || title == "bp"))
    }

    fun streetName(before: String?, word: String): Boolean =
        before != null && word.length in 2..48 && word.all { it.isLetter() } &&
            (word == word.lowercase() || word.drop(1).all { it.isLowerCase() }) &&
            word.lowercase() !in titles && expectsName(before)

    // Only the just-completed token, at the end of the field. ReviewEditor
    // verifies the editor snapshot again before changing a single character.
    fun typedStreetEdit(old: ReviewText, word: String): ReviewText? {
        if (old.start != old.end || old.end != old.text.length || !old.text.endsWith("$word ") ||
            word.firstOrNull()?.isLowerCase() != true) return null
        val at = old.end - word.length - 1
        if (at <= 0 || !old.text[at-1].isWhitespace() ||
            !streetName(old.text.substring(maxOf(0,at-48),at),word)) return null
        val value = old.text.replaceRange(at,at+1,word.first().uppercaseChar().toString())
        return ReviewText(value,old.start,old.end)
    }

    fun key(before: String): String? {
        val tail = before.takeLast(24).trimEnd(' ', '\t', '\u00a0', '\u202f')
        if (!tail.endsWith('.') || before.endsWith('\n') || before.endsWith('\r')) return null
        return token.find(tail)?.groupValues?.get(1)?.lowercase()?.takeIf { it in known }
    }

    // The following word isn't available when Shift is latched. Prefer a new
    // sentence for a standalone reply or a predicate ("jest ok."), otherwise
    // keep the approximation reading ("za ok. godzinę"). No sentence list.
    private val predicateCues = setOf("jest","są","jestem","jesteś","jesteśmy","jesteście",
        "był","była","było","byli","były","będzie","będą","być","wszystko")

    private fun reply(before: String): Boolean {
        if (key(before) != "ok") return false
        val left = before.trimEnd().dropLast(3).trimEnd(' ', '\t', '\u00a0', '\u202f')
        if (left.isEmpty() || left.last() in ".!?…\n\r") return true
        return left.takeLastWhile { it.isLetter() }.lowercase() in predicateCues
    }

    private fun ellipsis(before: String): Boolean {
        val end = before.trimEnd(' ', '\t', '\u00a0', '\u202f')
        val stem = when {
            end.endsWith('…') -> end.dropLast(1)
            end.endsWith("...") -> end.dropLast(3)
            else -> return false
        }.takeLastWhile { !it.isWhitespace() }
        return !SmartAutoSpace.continuesUrl(stem) && stem.none { it in "@/\\_=" }
    }

    // An editorial (?) or (!) and a short parenthetical question inside
    // running prose do not end the enclosing sentence. Do not cross a line.
    fun inlineAside(before: String): Boolean {
        val end = before.takeLast(192).trimEnd(' ', '\t', '\u00a0', '\u202f')
        if (!end.endsWith(')')) return false
        val open = end.lastIndexOf('(')
        if (open < 1) return false
        val inside = end.substring(open+1,end.lastIndex)
        if (inside.any { it in ")\r\n" } || inside.trimEnd().lastOrNull() !in listOf('?','!')) return false
        val left = end.substring(0,open).trimEnd(' ', '\t', '\u00a0', '\u202f')
        return left.isNotEmpty() && left.last() !in ".!?…\r\n"
    }

    fun startsSentence(before: String, info: EditorInfo?, allowAdjacent: Boolean = false): Boolean {
        if (info == null || (info.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES) == 0 ||
            (!allowAdjacent && before.lastOrNull()?.isWhitespace() != true)) return false
        return ellipsis(before) || reply(before)
    }

    fun prefix(ic: InputConnection?, info: EditorInfo?, partial: String = ""): String? {
        if (ic == null || !field(info)) return null
        return runCatching {
            val text = ic.getTextBeforeCursor(192 + partial.length, 0)?.toString() ?: return null
            if (!text.endsWith(partial)) return null
            val left = text.dropLast(partial.length)
            if ((key(left) == null && !expectsName(left) && !ellipsis(left) && !inlineAside(left)) || !ic.getSelectedText(0).isNullOrEmpty() ||
                ic.getTextAfterCursor(1,0)?.isEmpty() != true) return null
            left
        }.getOrNull()
    }

    fun canFinish(before: String): Boolean {
        val abbreviation = key(before)
        return abbreviation in open || abbreviation == "ok" || ellipsis(before)
    }
    fun newSentence(before: String, model: ReviewV5?): Boolean {
        if (model == null || key(before) !in open) return false
        val body = before.trimEnd().dropLast(1).takeLastWhile { it !in ".?!…\r\n" }
        val context = words.findAll(body.lowercase()).map { it.value }.toList().takeLast(10)
        return model.terminal(context) != null
    }

    fun internalPeriod(before: String, rest: String): Boolean {
        if (afterStreet(before) && (key(before) != "ul" || streetPrefix(before) ||
                before.trim().equals("ul.",true) || before.trimEnd().endsWith(": ul.",true))) return true
        val k = key(before) ?: return false
        return !((k in open || k in setOf("ul","im","ust","ok","min","nr","dr","mgr","p.n.e","n.e")) &&
            rest.trimStart(' ', '\t', '\u00a0', '\u202f').firstOrNull()?.isUpperCase() == true)
    }

    // Only mask whole tokens for the address check, preserving real links elsewhere.
    private val dotted = Regex("""(?i)(?<!\S)(?:m\.in|p\.n\.e|n\.e|p\.o|itp|itd|np|dot|tj|tzn|tzw|godz|prof|inż|hab|arch)\.(?=[,;:]?(?:\s|$))""")
    fun mask(s: String) = dotted.replace(s) { " ".repeat(it.value.length) }

    fun compound(partial: String): String? = when (partial) {
        "min" -> "m.in."
        "pne" -> "p.n.e."
        "dot" -> "dot."
        "ul","Ul","im","ust","art","ok","inż" -> "$partial."
        else -> null
    }

    fun streetChoices(partial: String, before: String): List<String>? {
        if ((!streetCandidate(partial) && partial !in bare) || !before.endsWith(partial)) return null
        val left = before.dropLast(partial.length)
        if (partial in bare && expectsName(left)) return listOf(partial)
        if (!offerPeriod(partial,left)) return null
        if (left.isNotEmpty() && !left.last().isWhitespace()) return null
        return if (addPeriod(partial,left)) listOf("$partial.",partial) else listOf(partial,"$partial.")
    }

    fun keepStreetCase(word: String) = word in titles || word in known

    fun offerCase(list: MutableList<String>, scores: MutableList<Int>, metas: MutableList<SuggestionMeta>,
                  provider: LanguageIntelligenceProvider?, preferUpper: Boolean, manual: Boolean,
                  showAlternative: Boolean = true, lowerIsKnown: Boolean = false) {
        if (list.isEmpty() || list.size != scores.size || list.size != metas.size) return
        val word = list.first()
        if (word.length !in 2..48 || !word.all { it.isLetter() }) return
        val lower = word.lowercase()
        val title = lower.replaceFirstChar { it.uppercaseChar() }
        if (word != lower && word != title) return
        val entry = provider?.lookup(word)
        val variants = entry?.capitalization?.variants?.map { it.surface }.orEmpty()
        // Never derive a lowercase spelling from a name alone.
        val ordinary = if (variants.isNotEmpty()) lower in variants
            else (entry?.canonicalForm ?: if (lowerIsKnown) lower else word) == lower
        if (!ordinary) {
            if (title in variants || entry?.canonicalForm == title) {
                for (i in list.lastIndex downTo 0) if (list[i] == lower) {
                    if (title !in list) list[i] = title
                    else { list.removeAt(i); scores.removeAt(i); metas.removeAt(i) }
                }
                PolishSuggestionOrder.front(title,list,scores,metas)
            }
            return
        }
        val upper = if (manual) word == title else preferUpper || word == title
        PolishSuggestionOrder.front(if (upper) title else lower,list,scores,metas)
        if (!showAlternative) return
        PolishSuggestionOrder.move(if (upper) lower else title,1,list,scores,metas)
        metas[1] = metas[1].copy(preserveExactCase = true)
    }
}
