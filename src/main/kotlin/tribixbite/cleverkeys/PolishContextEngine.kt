package tribixbite.cleverkeys

/** Polish Hybrid only. The caller validates the field, exact dictionary membership,
 * disabled words and manual/learned choices. Never retain editor text here. */
internal object PolishContextEngine {
    private val direct = mapOf(
        "ja" to "widzę widziałem widziałam znam spotkałem spotkałam lubię kocham zapytaj zabierz znalazłem znalazłam".toSetOfWords(),
        "ta" to "idę jadę jedziemy pójdę pojedź".toSetOfWords(),
        "te" to "wybrałem wybrałam otwórz zamknij".toSetOfWords(),
        "sa" to "oni one wszyscy ludzie dzieci gdzie jakie".toSetOfWords(),
        "ma" to "on ona ono kto każdy nikt".toSetOfWords(),
        "chce" to "on ona ono kto każdy nikt ja".toSetOfWords(),
        "zeby" to "chcę chciałbym chciałabym proszę wolę myję myjesz umyj bolą szczotkuję".toSetOfWords(),
        "sad" to "wysoki najwyższy rejonowy okręgowy owocowy".toSetOfWords(),
        "swiat" to "wesołych spokojnych zdrowych cały nasz".toSetOfWords(),
        "paczki" to "smaczne świeżutkie nadane wysłane doręczone".toSetOfWords(),
        "kat" to "prosty ostry rozwarty".toSetOfWords(),
        "droga" to "tą którą każdą nową starą naszą ta każda nowa stara nasza".toSetOfWords()
    )
    private fun String.toSetOfWords() = split(' ').toSet()
    private val that = "wiem myślę sądzę czuję uważam widzę wierzę mówi powiedział powiedziała powiedziałem powiedziałam twierdzi przyznaję słyszałem słyszałam przypuszczam pamiętam rozumiem".toSetOfWords()
    private val wish = "chcę chciałbym chciałabym proszę wolę".toSetOfWords()
    private val ask = "sprawdź sprawdzę powiedz zapytaj pytam zapytał zapytała".toSetOfWords()
    private val town = "miasto miejscowość kierunek".toSetOfWords()
    private val boat = "drewniana motorowa mała rybacka".toSetOfWords()
    private val modifiers = "moja twoja nasza wasza swoja cała dobra nowa stara piękna duża mała druga ważna pierwsza ostatnia kolejna następna wielka jedyna inna każda".toSetOfWords().associateBy { SwipeSurfaceVariants.foldPolish(it) }
    private val instrumental = "z ze przed pod nad za między pomiędzy".toSetOfWords()
    private val commaWords = setOf("że", "żeby", "czy", "kiedy", "gdzie", "jak", "dlaczego", "aby")
    private val question = setOf("czy", "kiedy", "gdzie", "jak", "dlaczego")
    private val restricted = setOf("ja","ta","sa","ma","chce","zeby","swiat","droga")

    fun canPunctuate(word: String) = word in commaWords

    fun relevant(word: String, level: Int, caps: Boolean, commas: Boolean): Boolean {
        if (word.length !in 2..16) return false
        if (word == "ze" || word == "że" || (commas && (word in commaWords || word == "zęby"))) return true
        if (caps && (word == "łódź" || word == "Łódź")) return true
        if (level == 0) return false
        val key = SwipeSurfaceVariants.foldPolish(word)
        return key in direct || key in modifiers
    }

    private fun left(before: String) = before.trimEnd(' ', '\t', '\u00a0', '\u202f')
    private fun lastWord(text: String) = text.takeLastWhile { it.isLetter() }.lowercase()

    fun choose(before: String, word: String, level: Int, caps: Boolean): String? {
        if (word == "ze" || word == "że") return PolishSuggestionOrder.zeAfter(before)
        val text = left(before)
        val comma = text.endsWith(',')
        if (!comma && text.length == before.length) return null
        val prev = lastWord(if (comma) left(text.dropLast(1)) else text)
        if (caps && !comma && (word == "łódź" || word == "Łódź")) return when (prev) {
            in town -> "Łódź"
            in boat -> "łódź"
            else -> null
        }
        if (level == 0 || (word != "SA" && word.any { it.isUpperCase() })) return null
        val key = SwipeSurfaceVariants.foldPolish(word)
        if (key == "zeby" && prev in wish) return "żeby"
        if (comma) return null
        if (level >= 2 && prev in instrumental) {
            modifiers[key]?.let { return it.dropLast(1) + "ą" }
            if (key == "ta") return "tą"
        }
        if (key == "ja" && prev == "jestem") return "ja"
        if (prev !in (direct[key] ?: return null)) return null
        if (level == 1 && key !in restricted) return null
        return when (key) {
            "ja" -> "ją"
            "ta" -> if (level == 3) "tą" else null
            "te" -> if (level == 3) "tę" else null
            "sa" -> "są"
            "ma" -> "ma"
            "chce" -> if (prev == "ja") "chcę" else "chce"
            "zeby" -> "zęby"
            "sad" -> if (prev == "owocowy") "sad" else "sąd"
            "swiat" -> if (prev == "cały" || prev == "nasz") "świat" else "świąt"
            "paczki" -> if (prev == "smaczne" || prev == "świeżutkie") "pączki" else "paczki"
            "kat" -> "kąt"
            "droga" -> if (prev.endsWith('ą')) "drogą" else "droga"
            else -> null
        }
    }

    // Only positive phrase matches. Never infer a comma from a conjunction alone.
    fun comma(before: String, word: String, level: Int): Boolean {
        if (word !in commaWords || before.endsWith("  ")) return false
        val text = before.removeSuffix(" ").lowercase()
        val last = lastWord(text)
        if (last.isEmpty() || (text.length > last.length && !text[text.length-last.length-1].isWhitespace())) return false
        fun phrase(s: String) = text == s || text.endsWith(" " + s) || text.endsWith("\n" + s)
        return when (word) {
            "że" -> last in that || phrase("mam nadzieję") || phrase("okazuje się") ||
                phrase("wydaje mi się") || phrase("cieszę się")
            "żeby", "aby" -> last in wish
            in question -> (word == "czy" || level >= 2) &&
                (phrase("nie wiem") || last in ask || phrase("zastanawiam się"))
            else -> false
        }
    }
}
