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
    private val sample = "ktury rzaba. Dalej."
    private val expected = mapOf(0 to "który", 6 to "żaba")

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        setContentView(R.layout.pl_spell_test)
        local = findViewById(R.id.pl_result_local)
        system = findViewById(R.id.pl_result_session)
        marks = findViewById(R.id.pl_result_editor)
        editor = findViewById(R.id.pl_sample)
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
                if (engine == null) local.setText(R.string.pl_spell_missing) else local.text = report(hits)
            }
        }
        val manager = getSystemService(TextServicesManager::class.java)
        if (manager == null || (Build.VERSION.SDK_INT >= 31 &&
                (!manager.isSpellCheckerEnabled || manager.currentSpellCheckerInfo?.packageName != packageName))) {
            system.setText(R.string.pl_spell_disabled)
            marks.text = "—"
            editor.text.clear()
            return
        }
        val listener = object : SpellCheckerSession.SpellCheckerSessionListener {
            override fun onGetSuggestions(results: Array<out SuggestionsInfo>?) = Unit
            override fun onGetSentenceSuggestions(results: Array<out SentenceSuggestionsInfo>?) {
                val hits = mutableSetOf<Int>()
                for (sentence in results.orEmpty()) {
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
                    if (generation == attempt) {
                        system.text = report(hits)
                        session?.close()
                        session = null
                    }
                }
            }
        }
        session = runCatching {
            manager.newSpellCheckerSession(null, Locale("pl","PL"),listener,false)
        }.getOrNull()
        if (session == null) system.setText(R.string.pl_spell_failed)
        else session?.getSentenceSuggestions(arrayOf(TextInfo(sample,57,attempt)),5)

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
                system.setText(R.string.pl_spell_timeout)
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
