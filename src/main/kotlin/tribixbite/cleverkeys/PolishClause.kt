package tribixbite.cleverkeys

/** Left context only. Each head licenses a type of subordinate clause.
 * No corpus-derived weights, editor history or lookup outside this object. */
internal object PolishClause {
    private enum class Frame { REPORT, KNOW, REQUEST, ASK, APPEAR, REFLECT, HAVE, SAY, VERIFY, NOTICE, BE }
    private val forms = HashMap<String, Frame>()
    private val past = HashMap<String, Frame>()
    private val plural = HashMap<String, Frame>()
    private val plainForms = HashMap<String, Frame>()
    private val plainPast = HashMap<String, Frame>()
    private val plainPlural = HashMap<String, Frame>()
    private val singularEnd = "łybyśmy łybyście łyśmy łyście łyby ły łabym łabyś łobyś łobym łaby łoby łem łeś łam łaś ła ło łbym łbyś łby ł".split(' ')
    private val pluralEnd = "libyśmy libyście liśmy liście liby li".split(' ')
    private val bridge = "mi ci mu jej nam wam im mnie sobie też już jednak wtedy wczoraj dziś dzisiaj właśnie jasno wyraźnie dobrze teraz wcześniej jeszcze zawsze nigdy przecież chyba ostatnio wielokrotnie".split(' ').toSet()
    // Generate exact forms once. Never infer a question from a prefix such as "jak".
    private val questions = buildSet<String> {
        addAll("czy kiedy gdzie jak dlaczego skąd dokąd którędy odkąd".split(' '))
        addAll("kto kogo komu kim co czego czemu czym ile ilu iloma".split(' '))
        for (ending in "a e ą ego emu ej".split(' ')) {
            add("któr" + ending)
            add("czyj" + ending)
        }
        for (ending in "ym ych ymi".split(' ')) add("któr" + ending)
        for (ending in "a ie ą iego iemu iej".split(' ')) add("jak" + ending)
        for (ending in "i im ich imi".split(' ')) {
            add("jak" + ending)
            add("czy" + ending)
        }
        addAll(listOf("który", "którzy", "czyj", "jacy"))
    }
    private val certainty = setOf("pewien", "pewny", "pewna", "pewne", "pewni",
        "przekonany", "przekonana", "przekonane", "przekonani")
    fun isQuestion(word: String) = word in questions
    fun canPunctuate(word: String) =
        word in questions || word == "że" || word == "żeby" || word == "aby"
    private val boundaries = setOf(' ', '\t', '\u00a0', '\u202f')
    private fun register(frame: Frame, present: String, stem: String, pluralStem: String) {
        for (s in present.split(' ')) forms[s] = frame
        for (s in stem.split(' ')) past[s] = frame
        for (s in pluralStem.split(' ')) plural[s] = frame
    }
    init {
        register(Frame.BE, "jestem jesteś jest jesteśmy jesteście są będę będziesz będzie będziemy będziecie będą być", "by", "by")
        register(Frame.KNOW, "wiem wiesz wie wiemy wiecie wiedzą wiedzieć pamiętam pamiętasz pamięta pamiętamy pamiętacie pamiętają pamiętać rozumiem rozumiesz rozumie rozumiemy rozumiecie rozumieją rozumieć", "wiedzia pamięta rozumia", "wiedzie pamięta rozumie")
        register(Frame.SAY, "powiem powiesz powie powiemy powiecie powiedzą powiedzieć mówię mówisz mówi mówimy mówicie mówią mówić napiszę napiszesz napisze napiszemy napiszecie napiszą napisać piszę piszesz pisze piszemy piszecie piszą", "powiedzia mówi napisa pisa", "powiedzie mówi napisa pisa")
        register(Frame.REPORT, "myślę myślisz myśli myślimy myślicie myślą uważam uważasz uważa uważamy uważacie uważają sądzę sądzisz sądzi sądzimy sądzicie sądzą twierdzę twierdzisz twierdzi twierdzimy twierdzicie twierdzą wierzę wierzysz wierzy wierzymy wierzycie wierzą przypuszczam przypuszczasz przypuszcza przypuszczamy przypuszczają czuję czujesz czuje czujemy czujecie czują informuje informują informujemy zapewnia zapewniają zapewniam przyznaję przyznaje przyznają podkreśla podkreślają oznacza wynika wiadomo pewien pewna przekonany przekonana przekonani szkoda", "myśla pomyśla uważa sądzi twierdzi wierzy przypuszcza czu informowa poinformowa zapewnia zapewni przyzna podkreśli oznacza wynika uzna przypomnia stwierdzi doda zaznaczy wyjaśni udowodni zdradzi potwierdzi zapowiedzia pokaza", "myśle pomyśle uważa sądzi twierdzi wierzy przypuszcza czu informowa poinformowa zapewnia zapewni przyzna podkreśli oznacza wynika uzna przypomnie stwierdzi doda zaznaczy wyjaśni udowodni zdradzi potwierdzi zapowiedzie pokaza")
        register(Frame.NOTICE, "widzę widzisz widzi widzimy widzicie widzą słyszę słyszysz słyszy słyszymy słyszycie słyszą widać słychać", "widzia słysza zobaczy zauważy", "widzie słysze zobaczy zauważy")
        register(Frame.REQUEST, "chcę chcesz chce chcemy chcecie chcą prosić proszę prosisz prosi prosimy prosicie proszą wolę wolisz woli wolimy wolicie wolą pragnę pragniesz pragnie", "chcia prosi poprosi wola pragnę", "chcie prosi poprosi wole pragnę")
        register(Frame.ASK, "pytam pytasz pyta pytamy pytacie pytają zapytaj zapytajcie zapytam zapyta zapytać powiedz powiedzcie napisz napiszcie", "pyta zapyta dopytywa", "pyta zapyta dopytywa")
        register(Frame.VERIFY, "sprawdź sprawdźcie sprawdzę sprawdzisz sprawdzi sprawdzimy sprawdzą sprawdzić sprawdzam sprawdza", "sprawdzi sprawdza", "sprawdzi sprawdza")
        register(Frame.APPEAR, "wydaje wydawać okazuje okaże cieszę cieszysz cieszy cieszymy cieszycie cieszą obawiam obawia obawiamy dowiem dowiesz dowie dowiedzieć", "wydawa wyda okaza cieszy obawia dowiedzia przekona", "wydawa wyda okaza cieszy obawia dowiedzie przekona")
        register(Frame.REFLECT, "zastanawiam zastanawiasz zastanawia zastanawiamy zastanawiacie zastanawiają", "zastanawia zastanowi", "zastanawia zastanowi")
        register(Frame.HAVE, "mam masz ma mamy macie mają mieć", "mia", "mie")
        for ((key, f) in forms) plainForms[SwipeSurfaceVariants.foldPolish(key)] = f
        for ((key, f) in past) plainPast[SwipeSurfaceVariants.foldPolish(key)] = f
        for ((key, f) in plural) plainPlural[SwipeSurfaceVariants.foldPolish(key)] = f
    }
    private val plainSingularEnd = singularEnd.map { SwipeSurfaceVariants.foldPolish(it) }
    private val plainPluralEnd = pluralEnd.map { SwipeSurfaceVariants.foldPolish(it) }
    private fun frame(w: String): Frame? {
        forms[w]?.let { return it }
        for (ending in singularEnd) if (w.endsWith(ending)) past[w.dropLast(ending.length)]?.let { return it }
        for (ending in pluralEnd) if (w.endsWith(ending)) plural[w.dropLast(ending.length)]?.let { return it }
        // ASCII-only editors. Do not mix partially accented spellings.
        if (w.all { it in 'a'..'z' }) {
            plainForms[w]?.let { return it }
            for (ending in plainSingularEnd) if (w.endsWith(ending)) plainPast[w.dropLast(ending.length)]?.let { return it }
            for (ending in plainPluralEnd) if (w.endsWith(ending)) plainPlural[w.dropLast(ending.length)]?.let { return it }
        }
        return null
    }

    fun supports(before: String, word: String, level: Int): Boolean {
        if (before.isEmpty() || before.endsWith("  ")) return false
        val s = before.trimEnd { it in boundaries }.lowercase()
        var i = s.length
        var reflexive = false
        var hope = false
        val question = word in questions && (level >= 2 || word == "czy")
        var needsCopula = false
        var demonstrative = false
        repeat(5) { offset ->
            val end = i
            while (i > 0 && s[i - 1].isLetter()) i--
            if (end == i || (i > 0 && s[i - 1] !in boundaries)) return false
            val token = s.substring(i, end)
            while (i > 0 && s[i - 1] in boundaries) i--
            when {
                demonstrative -> return token == "o" &&
                    (question || word == "że" || word == "żeby" || word == "aby")
                offset == 0 && token == "tym" -> demonstrative = true
                needsCopula -> when (token) {
                    "zupełnie", "całkiem", "jeszcze", "już", "tego", "absolutnie" -> Unit
                    else -> return frame(token) == Frame.BE
                }
                offset == 0 && token in certainty && (question || (word == "że" && token !in forms)) ->
                    needsCopula = true
                offset == 0 && (token == "nadzieję" || token == "nadzieje") -> hope = true
                (token == "się" || token == "sie") && !reflexive -> reflexive = true
                token in bridge -> Unit
                else -> {
                    val f = frame(token) ?: return false
                    if (hope) return !reflexive && f == Frame.HAVE && word == "że"
                    if (reflexive) return (f == Frame.APPEAR && word == "że") ||
                        (f == Frame.REFLECT && question)
                    // A standalone conversational prompt can end at "co?".
                    if (word == "co" && offset == 0 && (token == "wiesz" || token == "wiecie")) {
                        val endPrev = i
                        while (i > 0 && s[i - 1].isLetter()) i--
                        if (i > 0 && s[i - 1] !in boundaries) return false
                        val prev = s.substring(i, endPrev)
                        if (prev != "nie" && prev != "czy") return false
                    }
                    return when (f) {
                        Frame.KNOW, Frame.SAY, Frame.NOTICE -> word == "że" || question
                        Frame.REPORT -> word == "że"
                        Frame.REQUEST -> word == "żeby" || word == "aby"
                        Frame.ASK, Frame.VERIFY -> question
                        else -> false
                    }
                }
            }
        }
        return false
    }
}
