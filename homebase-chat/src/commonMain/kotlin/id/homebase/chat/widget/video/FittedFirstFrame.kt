package id.homebase.chat.widget.video

/**
 * Reports a video's first frame once, only after it has both rendered and been fitted to the video's size, in either
 * order. A new size un-fits it; once closed it reports nothing. Main thread only.
 */
internal class FittedFirstFrame(private val report: () -> Unit) {
    private var rendered = false
    private var fitted = false
    private var done = false

    fun rendered() {
        rendered = true
        reportOnce()
    }

    fun fitted() {
        fitted = true
        reportOnce()
    }

    fun resized() {
        fitted = false
    }

    fun close() {
        done = true
    }

    private fun reportOnce() {
        if (!rendered || !fitted || done) return
        done = true
        report()
    }
}
