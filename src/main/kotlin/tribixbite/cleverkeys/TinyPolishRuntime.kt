package tribixbite.cleverkeys

import android.content.Context

/** One immutable weight table per process. Loading never delays a swipe. */
internal object TinyPolishRuntime {
    @Volatile var model: TinyPolishModel? = null
        private set
    @Volatile var boundaries: ReviewV5? = null
        private set
    private var started = false

    @Synchronized fun warm(context: Context, config: Config) {
        if (started || !config.polish_tiny_v3 || config.herbert_live_enabled) return
        val app = context.applicationContext ?: return
        started = true
        kotlin.concurrent.thread(name = "TinyPolishLoad", isDaemon = true) {
            try {
                model = app.assets.open("pl_tiny/v3.bin").use { TinyPolishModel.from(it) }
                boundaries = app.assets.open("pl_tiny/v5.bin").use { ReviewV5(it) }
            } catch (_: java.io.IOException) {
                // A missing or unreadable optional asset leaves the stock ranking in effect.
            }
        }
    }
}
