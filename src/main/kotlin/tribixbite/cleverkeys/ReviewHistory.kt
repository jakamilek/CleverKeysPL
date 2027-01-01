package tribixbite.cleverkeys

/** In-memory inverse edits, owned by a single InputConnection. All offsets are UTF-16. */
internal class ReviewHistory {
    data class Entry(val edit: ReviewEdit, val applied: Boolean, val visible: Boolean = true)
    var entries: List<Entry> = emptyList()
        private set
    private var previous: String? = null
    private var floor = 0
    private var armed = false
    private val pending = ArrayList<Entry>()

    // Current editor only. Store candidate spellings, never touch coordinates.
    private val swipes = LinkedHashMap<Int,List<String>>()
    fun recordSwipe(at: Int, words: List<String>) {
        // An explicit choice retires the slate even if the spelling is unchanged.
        if (words.isEmpty()) {
            swipes.remove(at)
            return
        }
        if (at !in 0 until ReviewScope.MAX || words.size !in 1..5 ||
            words.any { it.length !in 3..32 || !it.all(Char::isLetter) }) return
        if (swipes.size >= 24) swipes.remove(swipes.keys.first())
        swipes[at] = words
    }

    fun slates(doc: ReviewText): Map<Int,List<String>> {
        swipes.entries.removeAll { (at,words) ->
            !ReviewOps.valid(doc,ReviewEdit(at,words.first(),words.first(),ReviewKind.SPELLING))
        }
        return swipes.toMap()
    }

    fun clear() {
        swipes.clear()
        entries = emptyList()
        previous = null
        pending.clear()
        armed = false
    }

    // A verified typed correction can arrive before the editor notifies us about its space.
    fun typed(edit: ReviewEdit, applied: Boolean) {
        if (pending.size >= 32) pending.removeAt(0)
        pending.add(Entry(edit,applied,edit.old != edit.replacement))
    }

    fun observe(doc: ReviewText) {
        val text = doc.text
        val old = previous
        if (old == null) floor = text.length
        else if (old != text) {
            val left = old.commonPrefixWith(text).length
            val tail = old.substring(left).commonSuffixWith(text.substring(left)).length
            val delta = text.length-old.length
            // Never reuse a candidate at a shifted or retyped occurrence.
            if (left < old.length) swipes.keys.removeAll { it >= left }
            // Never search for the same spelling elsewhere in the editor.
            entries = entries.mapNotNull { item ->
                val e = item.edit
                val at = when {
                    e.start+e.old.length <= left -> e.start
                    e.start >= old.length-tail -> e.start+delta
                    else -> return@mapNotNull null
                }
                item.copy(edit=e.copy(start=at)).takeIf { valid(doc,it.edit) }
            }
            floor = minOf(floor,left)
            // A swiped token normally owns a trailing space. Finishing the
            // sentence may replace it with ". ", "." or a newline. A shared
            // blank suffix is not evidence of an edit inside the document.
            val closing = old.endsWith(' ') && left == old.lastIndex &&
                text.length-left in 1..4 && text[left] in ".!?…\n" &&
                (left+1 until text.length).all { text[it] in " \r\n" }
            armed = (if (closing) armed else delta > 0 && tail == 0) &&
                doc.start == text.length && doc.end == doc.start
        }
        if (doc.start != text.length || doc.start != doc.end) armed = false
        previous = text
        for (item in pending) if (valid(doc,item.edit)) put(item)
        pending.clear()
    }

    private fun valid(doc: ReviewText, e: ReviewEdit): Boolean {
        if (!ReviewOps.valid(doc,e)) return false
        if (e.kind == ReviewKind.ABBREVIATION || ReviewOps.phrase(e)) return true
        if (ReviewOps.isWord(e)) return e.old.all(Char::isLetter)
        val before = doc.text.getOrNull(e.start-1)
        val after = doc.text.getOrNull(e.start+e.old.length)
        return before != null && !before.isWhitespace() && (after == null || after.isWhitespace())
    }

    fun item(e: ReviewEdit) = entries.firstOrNull { it.edit == e }
    fun blocked(e: ReviewEdit) = entries.any { it.edit.start == e.start }
    private fun put(item: Entry) {
        entries = (entries.filterNot { it.edit.start == item.edit.start } + item).takeLast(256)
    }
    fun ignore(e: ReviewEdit) {
        if (!blocked(e)) put(Entry(e,false,false))
    }

    fun plan(doc: ReviewText, edits: List<ReviewEdit>, settled: Boolean): List<ReviewEdit> {
        if (!armed || doc.text != previous || doc.start != doc.end || doc.end != doc.text.length) return emptyList()
        val text = doc.text
        // Avoid committing a prefix of a word or resetting live composing suggestions.
        if (text.lastOrNull()?.isLetter() == true && !settled) return emptyList()
        val last = text.indexOfLast { !it.isLetter() } + 1
        val out = ArrayList<ReviewEdit>()
        var end = maxOf(floor,text.length-1024)
        for (e in edits.sortedBy { it.start }) {
            if (e.previewOnly || e.start < end || blocked(e) || e.old == e.replacement || !ReviewOps.valid(doc,e)) continue
            if (ReviewOps.isWord(e)) {
                if (e.start >= last || e.replacement.length !in 1..48 ||
                    !e.replacement.all(Char::isLetter) || !e.old.all(Char::isLetter)) continue
            } else when (e.kind) {
                ReviewKind.TERMINAL -> continue
                ReviewKind.ABBREVIATION -> if (e.old.isNotEmpty() || e.replacement != ".") continue
                ReviewKind.COMMA -> if (e.start+1 >= last || e.replacement != ",") continue
                ReviewKind.DELETE -> if (e.old.any { it != ',' } || e.replacement.isNotEmpty()) continue
                else -> continue
            }
            out.add(e)
            end = e.start + maxOf(1,e.old.length)
            if (out.size == 32) break
        }
        return out.takeIf { entries.size + it.size <= 256 }.orEmpty()
    }

    fun stop() { armed = false }

    /** Publish only after the editor confirms the exact output. Keep unrelated entries. */
    fun committed(after: ReviewText, changes: List<ReviewEdit>, automatic: Boolean) {
        val ordered = changes.sortedBy { it.start }
        val first = ordered.firstOrNull()?.start
        if (first != null && swipes.isNotEmpty()) {
            // Only our confirmed comma-only transaction owns the exact delta.
            // Keep the conservative invalidation in observe() for external edits.
            if (ordered.all { (it.old == "" && it.replacement == ",") ||
                    (it.old == "," && it.replacement == "") }) {
                val savedSwipes = swipes.toList()
                swipes.clear()
                for ((at,words) in savedSwipes) {
                    val pos = at + ordered.filter { it.start < at }.sumOf { it.replacement.length-it.old.length }
                    if (ReviewOps.valid(after,ReviewEdit(pos,words.first(),words.first(),ReviewKind.SPELLING)))
                        swipes[pos] = words
                }
            } else swipes.keys.removeAll { it >= first }
        }
        val saved = entries
        entries = saved.mapNotNull { item ->
            val e = item.edit
            if (ordered.any { it.start == e.start }) return@mapNotNull null
            val shift = ordered.filter { it.start < e.start }.sumOf { it.replacement.length-it.old.length }
            item.copy(edit=e.copy(start=e.start+shift)).takeIf { valid(after,it.edit) }
        }
        var delta = 0
        for (e in ordered) {
            val inverse = e.copy(start=e.start+delta,old=e.replacement,replacement=e.old)
            val former = saved.firstOrNull { it.edit == e }
            if (valid(after,inverse)) put(Entry(inverse,former?.applied != true))
            delta += e.replacement.length-e.old.length
        }
        previous = after.text
        floor = floor.coerceAtMost(after.text.length)
        armed = automatic && ordered.none { it.kind == ReviewKind.TERMINAL }
    }

    fun restore(doc: ReviewText, saved: List<Entry>) {
        swipes.clear()
        entries = saved.filter { valid(doc,it.edit) }
        previous = doc.text
        armed = false
    }
}
