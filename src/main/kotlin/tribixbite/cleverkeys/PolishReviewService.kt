package tribixbite.cleverkeys

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process

/** One bounded request at a time per keyboard session. No text is persisted or logged. */
class PolishReviewService : Service() {
    private val worker = HandlerThread("PolishReview",Process.THREAD_PRIORITY_BACKGROUND)
    private lateinit var inbox: Messenger
    private var owner: IBinder? = null
    private var window = ReviewWindow()

    override fun onCreate() {
        super.onCreate()
        worker.start()
        inbox = Messenger(Handler(worker.looper) { request ->
            if (request.sendingUid != Process.myUid()) return@Handler true
            val client = request.replyTo ?: return@Handler true
            val reply = Message.obtain(null,0,request.arg1,0)
            runCatching {
                val b = request.data
                val scope = ReviewScope(b.getInt("at"),requireNotNull(b.getString("text")),b.getBoolean("first"))
                require(scope.offset in 0..ReviewScope.MAX && scope.text.length <= ReviewScope.MAX-scope.offset)
                if (owner != client.binder) {
                    owner = client.binder
                    window = ReviewWindow()
                }
                val swipes = HashMap<Int,List<String>>()
                for (at in b.getIntArray("sites") ?: intArrayOf()) {
                    val words = b.getStringArrayList("s$at") ?: continue
                    if (at >= scope.offset && words.size in 1..5 &&
                        scope.text.startsWith(words.first(),at-scope.offset)) swipes[at] = words
                }
                val report = PolishReviewEngine.get(this).review(scope,b.getBoolean("words"),swipes,window)
                val result = report.edits
                val data = Bundle().apply {
                    putBoolean("partial",report.partial)
                    putBoolean("more",report.more)
                }
                for ((i,e) in result.withIndex()) {
                    data.putBundle(i.toString(),Bundle().apply {
                        putInt("at",e.start)
                        putInt("kind",e.kind.ordinal)
                        putBoolean("ending",e.ending)
                        putBoolean("preview",e.previewOnly)
                        putInt("group",e.groupAt)
                        putString("old",e.old)
                        putString("new",e.replacement)
                        putStringArrayList("choices",ArrayList(e.choices.take(5)))
                    })
                }
                reply.data = data
                reply.arg2 = result.size
                reply.what = 1
            }
            runCatching { client.send(reply) }
            true
        })
    }

    override fun onBind(intent: Intent): IBinder = inbox.binder
    override fun onDestroy() {
        worker.quit()
        super.onDestroy()
    }
}

internal class ReviewClient(private val context: Context) : ServiceConnection {
    private var bound = false
    private var remote: Messenger? = null
    private var serial = 0
    private var queued: Message? = null
    private var callback: ((ReviewReport?) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private val timeout = Runnable { fail() }
    private val replies = Messenger(Handler(Looper.getMainLooper()) { msg ->
        if (msg.arg1 == serial && callback != null) {
            val result = runCatching {
                require(msg.what == 1 && msg.arg2 in 0..256)
                val edits = List(msg.arg2) { i ->
                    val b = requireNotNull(msg.data.getBundle(i.toString()))
                    ReviewEdit(b.getInt("at"),requireNotNull(b.getString("old")),
                        requireNotNull(b.getString("new")),ReviewKind.values()[b.getInt("kind")],
                        b.getStringArrayList("choices").orEmpty(),b.getBoolean("ending"),b.getBoolean("preview"),
                        b.getInt("group",-1))
                }
                ReviewReport(edits,msg.data.getBoolean("partial"),msg.data.getBoolean("more"))
            }.getOrNull()
            val done = callback
            cancel()
            done?.invoke(result)
        }
        true
    })

    fun check(scope: ReviewScope, words: Boolean, swipes: Map<Int,List<String>>, done: (ReviewReport?) -> Unit) {
        cancel()
        callback = done
        queued = Message.obtain(null,1,serial,0).apply {
            replyTo = replies
            data = Bundle().apply {
                putInt("at",scope.offset)
                putString("text",scope.text)
                putBoolean("first",scope.beginsSentence)
                putBoolean("words",words)
                putIntArray("sites",swipes.keys.toIntArray())
                for ((at,slate) in swipes) putStringArrayList("s$at",ArrayList(slate))
            }
        }
        main.postDelayed(timeout,8000)
        if (!bound) {
            bound = runCatching {
                context.bindService(Intent(context,PolishReviewService::class.java),this,Context.BIND_AUTO_CREATE)
            }.getOrDefault(false)
            if (!bound) { fail(); return }
        }
        send()
    }

    private fun send() {
        val service = remote ?: return
        val request = queued ?: return
        queued = null
        runCatching { service.send(request) }.onFailure { fail() }
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        if (!bound) return
        remote = Messenger(binder)
        send()
    }
    override fun onServiceDisconnected(name: ComponentName) = fail()
    override fun onBindingDied(name: ComponentName) = fail()
    override fun onNullBinding(name: ComponentName) = fail()

    private fun fail() {
        val done = callback
        close()
        done?.invoke(null)
    }
    fun cancel() {
        serial++
        main.removeCallbacks(timeout)
        callback = null
        queued = null
    }
    fun close() {
        cancel()
        if (bound) runCatching { context.unbindService(this) }
        bound = false
        remote = null
    }
}
