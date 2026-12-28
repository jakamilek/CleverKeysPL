package tribixbite.cleverkeys

import android.service.textservice.SpellCheckerService
import android.system.Os
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import java.io.File
import tribixbite.cleverkeys.langpack.LanguagePackManager

/** Shared by the service and its local self-test in :pl_spell. No editor data. */
internal object PolishSpellPack {
    private data class PackId(val device: Long, val inode: Long, val size: Long, val modified: Long)
    private var loaded: PackId? = null
    private var checker: PolishSpellChecker? = null

    private var attempted = false
    private var extended: PolishSpellChecker? = null

    private fun loadForms(context: android.content.Context): PolishSpellChecker? = try {
        context.assets.openFd("pl_spell/forms.ck58").use { asset ->
            require(asset.length in 16..32_000_000L)
            val fd = android.os.ParcelFileDescriptor.dup(asset.fileDescriptor)
            android.os.ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                val data = input.channel.map(java.nio.channels.FileChannel.MapMode.READ_ONLY,
                    asset.startOffset, asset.length)
                val exact = context.assets.open("pl_spell/exact.txt").bufferedReader().useLines { it.toSet() }
                PolishSpellChecker.standalone(PolishForms(data,exact))
            }
        }
    } catch (_: Exception) { null }

    private fun identity(file: File): PackId {
        val stat = Os.stat(file.absolutePath)
        return PackId(stat.st_dev, stat.st_ino, stat.st_size, stat.st_mtime)
    }

    // Only called on request threads. The pack manager replaces its directory by rename.
    // Stat once per batch, so sessions also notice replacement and deletion across processes.
    @Synchronized fun current(context: android.content.Context): PolishSpellChecker? {
        if (!attempted) {
            extended = loadForms(context)
            attempted = true
        }
        try {
            val file = LanguagePackManager.getInstance(context).getDictionaryPath("pl")
            val id = file?.let(::identity)
            if (id == loaded) return checker ?: extended
            checker = null
            loaded = null
            if (file == null || id == null || id.size !in 48L..PolishSpellChecker.MAX_BYTES.toLong()) return extended
            val bytes = ByteArray(id.size.toInt())
            java.io.DataInputStream(file.inputStream()).use {
                it.readFully(bytes)
                require(it.read() == -1)
            }
            if (identity(file) != id) return extended
            loaded = id
            checker = try {
                PolishSpellChecker.fromPack(bytes, extended?.forms)
            } catch (_: IllegalArgumentException) {
                null // Do not repeatedly parse a malformed pack until the file changes.
            } catch (_: java.nio.BufferUnderflowException) {
                null
            }
            return checker ?: extended
        } catch (_: Exception) {
            // Missing, inaccessible or being replaced. Do not retain or log submitted text.
            loaded = null
            checker = null
            return extended
        }
    }

}

/** The system binds in :pl_spell. Never start the IME, ML runtimes or learning stores. */
class PolishSpellCheckerService : SpellCheckerService() {
    private val endings by lazy {
        try {
            assets.open("pl_tiny/review.bin").use { PolishReview.endings(it) }
        } catch (_: Exception) {
            null // An unavailable grammar model must not disable spelling.
        }
    }

    private val classifier by lazy {
        try {
            assets.open("pl_spell/context.tsv").use { PolishWordContext(it) }
        } catch (_: Exception) { null }
    }

    override fun createSession(): Session = PolishSession()

    private inner class PolishSession : Session() {
        override fun onCreate() = Unit

        private fun dictionary(): PolishSpellChecker? {
            val code = locale.orEmpty().substringBefore('_').substringBefore('-')
            return if (code.isEmpty() || code.equals("pl",true)) PolishSpellPack.current(this@PolishSpellCheckerService) else null
        }

        private fun result(info: TextInfo, verdict: SpellVerdict): SuggestionsInfo {
            val flags = when {
                verdict.known -> SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY
                verdict.typo -> SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO
                else -> 0
            }
            return SuggestionsInfo(flags, verdict.replacements.toTypedArray(), info.cookie, info.sequence)
        }

        override fun onGetSuggestions(textInfo: TextInfo, suggestionsLimit: Int): SuggestionsInfo =
            result(textInfo, dictionary()?.check(textInfo.text, suggestionsLimit) ?: SpellVerdict())

        override fun onGetSentenceSuggestionsMultiple(
            textInfos: Array<out TextInfo>?, suggestionsLimit: Int
        ): Array<SentenceSuggestionsInfo> {
            if (textInfos.isNullOrEmpty()) return emptyArray()
            val engine = dictionary()
            val grammar = engine != null && android.os.Build.VERSION.SDK_INT >= 31 &&
                (supportedAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR) != 0
            val contextual = grammar && engine?.forms != null &&
                getSharedPreferences(PolishWordContext.PREFS, MODE_PRIVATE)
                    .getBoolean(PolishWordContext.ENABLED,false)
            var remaining = 256
            return Array(textInfos.size) { i ->
                val info = textInfos[i]
                val text = info.text
                val spans = if (remaining > 0) PolishSpellText.spans(text).take(remaining) else emptyList()
                remaining -= spans.size
                val forms = if (grammar && spans.isNotEmpty() && text.length <= 1024) {
                    val endingsOnly = endings?.let { PolishSpellText.endingWords(text, spans, it) }.orEmpty()
                    val dictionary = engine?.forms
                    if (contextual && dictionary != null) {
                        endingsOnly + classifier?.suggest(text, spans, dictionary).orEmpty()
                    } else endingsOnly
                } else emptyMap()
                val answers = Array(spans.size) { j ->
                    val span = spans[j]
                    val word = text.substring(span.start, span.start + span.length)
                    val verdict = engine?.check(word, suggestionsLimit) ?: SpellVerdict()
                    val form = forms[span.start]
                    if (android.os.Build.VERSION.SDK_INT >= 31 && form != null && verdict.known &&
                        engine?.check(form, 0)?.known == true) {
                        SuggestionsInfo(SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR,
                            if (suggestionsLimit > 0) arrayOf(form) else emptyArray(), info.cookie, info.sequence)
                    } else result(info, verdict)
                }
                SentenceSuggestionsInfo(answers, IntArray(spans.size) { spans[it].start },
                    IntArray(spans.size) { spans[it].length })
            }
        }
    }
}
