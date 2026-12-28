package tribixbite.cleverkeys

import android.app.Activity
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.style.SuggestionSpan
import android.view.textservice.SentenceSuggestionsInfo
import android.view.textservice.SpellCheckerSession
import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import android.view.textservice.TextServicesManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.util.Locale
import java.util.concurrent.Executors

/** A fixed probe, independent of the current IME and the text in other apps.
 * The editor must receive real OS spans. Never paint the expected results here.
 */
class PolishSpellTestActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val ui = Handler(Looper.getMainLooper())
    private var generation = 0
    private var session: SpellCheckerSession? = null
    private lateinit var local: TextView
    private lateinit var system: TextView
    private lateinit var marks: TextView
    private lateinit var editor: EditText
    private lateinit var contextResult: TextView
    private val examples = listOf(
        Triple("Czy ktoś może mi pomoc?", "pomoc", "pomóc"),
        Triple("Nie wiem, kutry wybrać.", "kutry", "który"),
        Triple("Dziękuję za pomoc.", "pomoc", ""),
        Triple("Te kutry są duże.", "kutry", ""))
    private val options by lazy { getSharedPreferences(PolishWordContext.PREFS, MODE_PRIVATE) }
    private val sample = "ktury rzaba. Dalej."
    private val expected = mapOf(0 to "który", 6 to "żaba")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.pl_spell_test)
        local = findViewById(R.id.pl_result_local)
        system = findViewById(R.id.pl_result_session)
        marks = findViewById(R.id.pl_result_editor)
        editor = findViewById(R.id.pl_sample)
        contextResult = findViewById(R.id.pl_result_context)
        findViewById<android.widget.CheckBox>(R.id.pl_context).apply {
            isEnabled = Build.VERSION.SDK_INT >= 31
            isChecked = isEnabled && options.getBoolean(PolishWordContext.ENABLED,false)
            setOnCheckedChangeListener { _, value ->
                options.edit().putBoolean(PolishWordContext.ENABLED,value).apply()
                runProbe()
            }
        }
        findViewById<Button>(R.id.pl_repeat).setOnClickListener { runProbe() }
        findViewById<Button>(R.id.pl_leave).setOnClickListener { finish() }
    }

    override fun onResume() {
        super.onResume()
        ui.post { runProbe() }
    }

    private fun stopProbe() {
        generation++
        ui.removeCallbacksAndMessages(null)
        session?.close()
        session = null
    }

    override fun onPause() {
        stopProbe()
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }

    private fun report(found: Set<Int>): String =
        "${found.size}/2   " + expected.entries.joinToString("   ") { (at,target) ->
            (if (at in found) "✓ " else "– ") + target
        }

    private fun runProbe() {
        stopProbe()
        val attempt = generation
        val extended = Build.VERSION.SDK_INT >= 31 && options.getBoolean(PolishWordContext.ENABLED,false)
        contextResult.visibility = if (extended) android.view.View.VISIBLE else android.view.View.GONE
        contextResult.setText(R.string.pl_spell_wait)
        local.setText(R.string.pl_spell_wait)
        system.setText(R.string.pl_spell_wait)
        marks.setText(R.string.pl_spell_wait)
        worker.execute {
            val engine = PolishSpellPack.current(applicationContext)
            val hits = expected.filter { (at, word) ->
                engine?.check(sample.substring(at,at+5),5)?.let { it.typo && word in it.replacements } == true
            }.keys
            ui.post {
                if (attempt != generation) return@post
                if (engine == null) local.setText(R.string.pl_spell_missing) else {
                    val count = engine.forms?.size
                    local.text = if (count == null) report(hits) else getString(R.string.pl_index_size,report(hits),count)
                }
            }
        }
        val manager = getSystemService(TextServicesManager::class.java)
        if (manager == null || (Build.VERSION.SDK_INT >= 31 &&
                (!manager.isSpellCheckerEnabled || manager.currentSpellCheckerInfo?.packageName != packageName))) {
            contextResult.visibility = android.view.View.GONE
            system.setText(R.string.pl_spell_disabled)
            marks.text = "—"
            editor.text.clear()
            return
        }
        var requestId = 0
        fun connect(retry: Boolean) {
            val serial = ++requestId
            val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
                override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit
                override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
                    val hits = mutableSetOf<Int>()
                    var passed = 0
                    for ((index,sentence) in results.orEmpty().withIndex()) {
                        if (index > 0) {
                            val (s,target,fix) = examples.getOrNull(index-1) ?: continue
                            for (i in 0 until sentence.suggestionsCount) {
                                if (sentence.getOffsetAt(i) != s.indexOf(target) || sentence.getLengthAt(i) != target.length) continue
                                val a = sentence.getSuggestionsInfoAt(i) ?: continue
                                if (a.cookie != 58 || a.sequence != attempt) continue
                                val flags = a.suggestionsAttributes
                                val ok = if (fix.isEmpty()) flags and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0
                                    else flags and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR != 0 &&
                                        a.suggestionsCount > 0 && a.getSuggestionAt(0) == fix
                                if (ok) passed++
                                break
                            }
                            continue
                        }
                        for (i in 0 until sentence.suggestionsCount) {
                            val at = sentence.getOffsetAt(i)
                            val word = expected[at] ?: continue
                            val answer = sentence.getSuggestionsInfoAt(i) ?: continue
                            if (answer.cookie != 57 || answer.sequence != attempt || sentence.getLengthAt(i) != 5) continue
                            if (answer.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO != 0 &&
                                (0 until answer.suggestionsCount).any { answer.getSuggestionAt(it) == word }) hits.add(at)
                        }
                    }
                    ui.post {
                        if (generation == attempt && serial == requestId && session != null) {
                            system.text = report(hits)
                            if (extended) contextResult.text = getString(R.string.pl_context_result,passed)
                            session?.close()
                            session = null
                        }
                    }
                }
            }
            session = runCatching {
                if (Build.VERSION.SDK_INT >= 31 && extended) {
                    val params = SpellCheckerSession.SpellCheckerSessionParams.Builder()
                        .setLocale(Locale("pl","PL"))
                        .setShouldReferToSpellCheckerLanguageSettings(false)
                        .setSupportedAttributes(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY or
                            SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO or
                            SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_GRAMMAR_ERROR)
                        .build()
                    manager.newSpellCheckerSession(params,mainExecutor,listener)
                } else manager.newSpellCheckerSession(null, Locale("pl","PL"),listener,false)
            }.getOrNull()
            if (session == null) {
                system.setText(R.string.pl_spell_failed)
                contextResult.visibility = android.view.View.GONE
            } else {
                val checks = mutableListOf(TextInfo(sample,57,attempt))
                if (extended) checks.addAll(examples.map { TextInfo(it.first,58,attempt) })
                session?.getSentenceSuggestions(checks.toTypedArray(),5)
            }
            // Only retry a disconnected diagnostic session. Never close another
            // editor or replay a request that is still being processed.
            if (!retry && session != null) ui.postDelayed({
                if (generation == attempt && session?.isSessionDisconnected == true) {
                    session?.close()
                    session = null
                    system.setText(R.string.pl_spell_retrying)
                    connect(true)
                }
            }, 5000L)
        }
        connect(false)

        editor.requestFocus()
        editor.text.clear()
        // AOSP resolves the spelling locale asynchronously. The first edit can
        // open a session without checking the new range. Simulate distinct edits
        // with the caret away from both words, and never overwrite a user edit.
        editor.append(sample.substring(13))
        editor.setSelection(editor.length())
        for ((delay,from,to) in listOf(Triple(700L,6,13),Triple(1400L,0,6))) {
            ui.postDelayed({
                if (generation == attempt && sample.substring(to).contentEquals(editor.text)) {
                    editor.text.insert(0,sample.substring(from,to))
                    editor.setSelection(editor.length())
                }
            },delay)
        }
        for (delay in listOf(2700L,5000L,8000L,12000L)) ui.postDelayed({
            if (attempt != generation) return@postDelayed
            if (delay == 12000L && session != null) {
                system.setText(if (session?.isSessionDisconnected == true)
                    R.string.pl_spell_unbound else R.string.pl_spell_timeout)
                contextResult.visibility = android.view.View.GONE
                session?.close()
                session = null
            }
            val text = editor.text
            if (!sample.contentEquals(text)) {
                marks.setText(R.string.pl_spell_edited)
                return@postDelayed
            }
            val hits = text.getSpans(0,text.length,SuggestionSpan::class.java).mapNotNull { span ->
                val at = text.getSpanStart(span)
                at.takeIf { it in expected && text.getSpanEnd(span) == it+5 &&
                    span.flags and SuggestionSpan.FLAG_MISSPELLED != 0 }
            }.toSet()
            marks.text = report(hits)
        },delay)
    }
}
