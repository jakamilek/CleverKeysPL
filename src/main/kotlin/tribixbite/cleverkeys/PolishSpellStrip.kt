package tribixbite.cleverkeys

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.view.inputmethod.InputConnection

/** One instance per editor. Only a single eligible word crosses the private process boundary. */
internal class PolishSpellStrip(
    private val context: Context,
    private val bar: SuggestionBar,
    private val ic: InputConnection,
    private val active: () -> Boolean,
    private val accepts: (PolishSpellTarget) -> Boolean,
    private val enabledWord: (String) -> Boolean,
    private val applied: () -> Unit
) : ServiceConnection {
    private val main = Handler(Looper.getMainLooper())
    private var bound = false
    private var closed = false
    private var generation = 0
    private var remote: Messenger? = null
    private var target: PolishSpellTarget? = null
    private val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.sendingUid == android.os.Process.myUid() && message.arg1 == generation && live()) {
            val current = target
            val words = message.data.getStringArrayList("words").orEmpty().filter(enabledWord)
            if (current != null && words.isNotEmpty() && accepts(current) && read() == current) {
                val revision = generation
                bar.spelling(words) { picked ->
                    if (revision == generation && picked in words && live() &&
                        enabledWord(picked) && accepts(current) && read() == current) {
                        clear()
                        if (replace(current, picked)) applied()
                    }
                }
            }
        }
        true
    })

    private fun live() = !closed && bar.isShown && active()

    fun clear() {
        main.removeCallbacksAndMessages(null)
        generation++
        target = null
        bar.spelling(emptyList())
    }

    fun selection(start: Int, end: Int) {
        clear()
        // Gate before scheduling an editor read, binding the service or sending a word.
        if (closed || !PolishSpellTarget.explicitSelection(start,end)) return
        main.postDelayed({
            if (!live()) return@postDelayed
            val snapshot = read() ?: return@postDelayed
            if (snapshot.left != minOf(start,end) || snapshot.right != maxOf(start,end) ||
                !accepts(snapshot)) return@postDelayed
            target = snapshot
            if (remote != null) send()
            else if (!bound) {
                bound = runCatching {
                    context.bindService(Intent(context, PolishStripService::class.java),
                        this, Context.BIND_AUTO_CREATE)
                }.getOrDefault(false)
                if (!bound) target = null
            }
        }, 240L)
    }

    private fun send() {
        val snapshot = target ?: return
        if (!live()) return
        val request = Message.obtain(null,1,generation,0).apply {
            data = Bundle().apply { putString("word",snapshot.word) }
            replyTo = reply
        }
        runCatching { remote?.send(request) }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (closed) return
        remote = Messenger(binder)
        send()
    }

    override fun onServiceDisconnected(name: ComponentName) {
        remote = null
        clear()
    }

    fun close() {
        closed = true
        clear()
        if (bound) runCatching { context.unbindService(this) }
        bound = false
        remote = null
    }

    private fun read(): PolishSpellTarget? {
        if (Build.VERSION.SDK_INT >= 31) {
            val count = PolishSpellTarget.WINDOW
            val window = runCatching { ic.getSurroundingText(count,count,0) }.getOrNull()
            if (window != null && window.offset >= 0) {
                if (window.text.length > 2*count+48) return null
                return PolishSpellTarget.locate(window.text.toString(),window.offset,
                    window.selectionStart,window.selectionEnd)
            }
        }
        val doc = ReviewEditor.read(ic) ?: return null
        return PolishSpellTarget.locate(doc.text,0,doc.start,doc.end)
    }

    private fun replace(snapshot: PolishSpellTarget, replacement: String): Boolean {
        val doc = ReviewEditor.read(ic)
        if (doc != null) {
            val next = snapshot.edit(doc, replacement) ?: return false
            return ReviewEditor.submit(ic,doc,next)
        }
        // Some editors provide a bounded surrounding range but no ExtractedText.
        // On older APIs refuse instead of attempting a delete followed by an insert.
        if (Build.VERSION.SDK_INT < 34) return false
        return runCatching {
            val range = ic.getSurroundingText(80,80,InputConnection.GET_TEXT_WITH_STYLES) ?: return false
            if (range.offset < 0 || range.text.length > 208 ||
                PolishSpellTarget.locate(range.text.toString(),range.offset,
                    range.selectionStart,range.selectionEnd) != snapshot) return false
            val styled = range.text
            if (styled is android.text.Spanned &&
                styled.getSpans(snapshot.start-range.offset,snapshot.end-range.offset,
                    android.text.style.CharacterStyle::class.java)
                    .any { it !is android.text.style.SuggestionSpan }) return false
            ic.beginBatchEdit()
            try {
                if (!ic.replaceText(snapshot.start,snapshot.end,replacement,1,null)) return false
                val caret = snapshot.caretAfter(replacement)
                if (snapshot.right > snapshot.end) ic.setSelection(caret,caret)
                true
            } finally { ic.endBatchEdit() }
        }.getOrDefault(false)
    }
}
