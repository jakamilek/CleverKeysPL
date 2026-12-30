package tribixbite.cleverkeys

/** Cheap decisions at a word boundary. No model loads or editor operations. */
internal object PolishKeys {
    private val masculine = setOf("człowiek","człowieka","człowiekowi","człowiekiem","człowieku",
        "mężczyzna","mężczyznę","mężczyzny","chłopak","chłopaka","pan","pana","panem")
    private val feminine = setOf("osoba","osobę","osobą","osoby","kobieta","kobietę","kobietą","pani")
    private val plural = setOf("ludzie","ludzi","ludziom","ludźmi","osoby","osób","kobiety","kobiet")
    private val mascRel = setOf("który","którego","któremu","którym")
    private val femRel = setOf("która","którą","której")
    private val pluralRel = setOf("którzy","które","których","którym","którymi")
    private val prep = setOf("z","ze","do","od","u","o","na","w","we","dla","przez","przy","bez",
        "dzięki","nad","pod","przed","po","za","między")
    private val heads = setOf("wiem","wiesz","wiemy","myślę","uważam","powiedział","powiedziała",
        "powiedziałem","powiedziałam","sądzę","widzę","czuję","pamiętam","wierzę")
    private val request = setOf("proszę","poprosiłem","poprosiłam","chcę")
    private val contrast = setOf("chciałem","chciałam","chcę","mogę","próbowałem","próbowałam")
    private val frequency = setOf("dzień","dzien","dnia","godzinę","godzine","godzina","tydzień","tydzien","miesiąc",
        "rok","chwilę","chwila","chwile","minutę","minute","sekundę","rano","wieczór","noc","raz",
        "poniedziałek","wtorek","środę","czwartek","piątek","sobotę","niedzielę","dwa","dwie","trzy","kilka")
    fun frequencyWord(word: String) = word in frequency
    private val closable = Regex("""(?:^|[\s(\[])((?:[Ii]tp|[Ii]td))$""")
    fun closesList(before: String): Boolean = closable.containsMatchIn(before)

    private fun relative(noun: String, word: String) = (noun in masculine && word in mascRel) ||
        (noun in feminine && word in femRel) || (noun in plural && word in pluralRel)

    fun direct(left: String, word: String) = relative(left,word) ||
        (left in heads && word == "że") || (left in contrast && word == "ale") ||
        (left in heads && word == "ponieważ") ||
        (left in request && word == "żeby")

    fun quick(before: String, word: String): Boolean {
        val s = before.removeSuffix(" ")
        val left = s.takeLastWhile { it.isLetter() }
        val prev = s.getOrNull(s.length-left.length-1)
        return left.isNotEmpty() && (prev == null || prev.isWhitespace() || prev == '(') &&
            (direct(left.lowercase(),word) || PolishPunctuation.quick(left.lowercase(),word))
    }

    // True = direct insertion. False = block a false positive, null = leave to SI.
    fun boundary(ws: List<String>, i: Int): Boolean? {
        val left = ws.getOrNull(i-1) ?: return null
        val w = ws.getOrNull(i) ?: return null
        if (direct(left,w)) return true
        if (w in prep && relative(left,ws.getOrNull(i+1).orEmpty())) return true
        if (left in prep && w.startsWith("któr")) return false
        if (left == "wszystko" && w == "co") {
            val next = ws.getOrNull(i+1) ?: return false
            if (next in frequency) return false
            if (next in setOf("jest","było","będzie","zostało","zostanie","da","się","mam","masz","mamy","wiem","wiesz","wiemy",
                    "mogę","można","trzeba","chcę","chcesz","zrobiłem","zrobiłam","powiedział","powiedziała"))
                return true
        }
        return null
    }

    // Offer a single dictionary-confirmed spelling only. A real word is never
    // replaced on spelling evidence alone. Keep casing in the existing caller.
    fun spelling(value: String, known: (String) -> Boolean): String? {
        if (value.length !in 4..24 || value.drop(1).any { !it.isLowerCase() }) return null
        val s = value.lowercase()
        if (known(s)) return null
        var result: String? = null
        var probes = 0
        for ((a,b) in swaps) {
            var i = s.indexOf(a)
            while (i >= 0) {
                if (++probes > 8) return null
                val candidate = s.replaceRange(i,i+a.length,b)
                if (known(candidate)) {
                    if (result != null && result != candidate) return null
                    result = candidate
                }
                i = s.indexOf(a,i+1)
            }
        }
        return result
    }
    private val swaps = listOf("rz" to "ż","ż" to "rz","ch" to "h","h" to "ch","u" to "ó","ó" to "u")
}
