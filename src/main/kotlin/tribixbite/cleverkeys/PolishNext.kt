package tribixbite.cleverkeys

import android.content.Context
import java.io.InputStream

/** Read-only Polish continuations, loaded on the next-word worker. */
internal class PolishNext(input: InputStream?) {
    private val seeds = HashMap<String,List<String>>()
    init {
        input?.bufferedReader()?.useLines { lines ->
            for (s in lines) {
                val parts = s.split('\t')
                if (parts.size in 2..5) seeds[parts.first()] = parts.drop(1)
            }
        }
        // Common short messages supplement the written LFG register.
        for (s in listOf(
            "będę w domu za kilka minut", "za chwilę wracam", "wracam do domu",
            "nie wiem czy będę", "nie ma sprawy", "daj mi znać kiedy będziesz",
            "jak się masz", "co u ciebie", "czy możesz mi pomóc", "czy ktoś może mi pomóc",
            "proszę o kontakt", "bardzo dziękuję za pomoc", "dziękuję za wiadomość",
            "do zobaczenia jutro rano", "o której godzinie", "w takim razie",
            "mam nadzieję że", "życzę miłego dnia", "na pewno", "wszystko jest dobrze"
        )) {
            val words = s.split(' ')
            for (i in 1 until words.size) for (n in 1..minOf(i,2)) {
                val k = words.subList(i-n,i).joinToString(" ")
                val existing = seeds[k].orEmpty()
                seeds[k] = (if (n == 2) listOf(words[i])+existing else existing+words[i]).distinct()
            }
        }
    }

    fun options(words: List<String>): List<String> {
        val last = words.lastOrNull() ?: return emptyList()
        return (seeds[words.takeLast(2).joinToString(" ")].orEmpty()+seeds[last].orEmpty()).distinct()
    }

    companion object {
        @Volatile private var model: PolishNext? = null
        fun get(context: Context): PolishNext = model ?: synchronized(this) {
            model ?: PolishNext(runCatching { context.assets.open("pl_spell/next.tsv") }.getOrNull())
                .also { model = it }
        }
    }
}
