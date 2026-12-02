package id.homebase.api.platform

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * A short OS-granted window to keep running after the app leaves the foreground.
 *
 * iOS suspends the process about a second after backgrounding, which freezes an in-flight
 * upload POST mid-transfer; its in-process timeout can't fire while suspended, so the
 * outbox row stays checked out until the user foregrounds the app again — observed as
 * 9h stalls for uploads that need 10 seconds (#1467).
 *
 * Ceiling: iOS grants tens of seconds (~30s), while an upload POST may run as long as it
 * keeps sending. An upload still running when the grant lapses suspends mid-POST exactly as
 * before — the expiry path logs it so the residual case stays distinguishable from the fix.
 * Eliminating that class needs a background NSURLSession, which is its own change.
 *
 * [end] must be called on every path — iOS terminates an app that lets an assertion expire,
 * which is why the iOS actual ends the task from its expiration handler.
 *
 * A send holds one window from its first step to the end of its upload, so nothing in between
 * runs uncovered; work inside it finds the window as a [HeldBackgroundExecution] and opens none.
 */
interface BackgroundExecutionAssertion {
    fun end()

    fun reportProgress(fraction: Float) = Unit
}

/**
 * A non-null [continuedProcessingTitle] marks user-initiated work: on iOS 26+ it runs as a
 * `BGContinuedProcessingTask`, which isn't capped at ~30s but must report progress or the
 * system expires it as stalled.
 */
expect fun beginBackgroundExecutionAssertion(
    name: String,
    continuedProcessingTitle: String? = null,
): BackgroundExecutionAssertion

/** The window the caller holds: work in this coroutine context reports progress into it and leaves ending it to the caller. */
class HeldBackgroundExecution(val assertion: BackgroundExecutionAssertion) :
    AbstractCoroutineContextElement(HeldBackgroundExecution) {
    companion object Key : CoroutineContext.Key<HeldBackgroundExecution>
}

/** For platforms that don't suspend a process out from under an in-flight request. */
internal object NoBackgroundExecutionAssertion : BackgroundExecutionAssertion {
    override fun end() = Unit
}
