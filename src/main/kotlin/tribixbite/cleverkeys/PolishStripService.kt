package tribixbite.cleverkeys

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process

/** App-private endpoint. Reuse the system checker's pack without sending text to
 * whichever third-party spelling provider the user may have selected in Android. */
class PolishStripService : Service() {
    private val thread = HandlerThread("PolishStrip", Process.THREAD_PRIORITY_BACKGROUND)
    private lateinit var inbox: Messenger

    override fun onCreate() {
        super.onCreate()
        thread.start()
        inbox = Messenger(Handler(thread.looper) { request ->
            val client = request.replyTo ?: return@Handler true
            val word = request.data.getString("word") ?: return@Handler true
            if (request.sendingUid != Process.myUid() || word.length !in 3..48) return@Handler true
            val words = PolishSpellPack.current(applicationContext)?.check(word,3)?.replacements.orEmpty()
            val response = Message.obtain(null,1,request.arg1,0).apply {
                data = Bundle().apply { putStringArrayList("words", ArrayList(words)) }
            }
            runCatching { client.send(response) }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = inbox.binder

    override fun onDestroy() {
        thread.quit()
        super.onDestroy()
    }
}
