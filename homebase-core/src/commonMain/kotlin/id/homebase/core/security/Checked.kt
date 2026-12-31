package id.homebase.core.security

import co.touchlab.kermit.Logger
import id.homebase.api.client.ForbiddenException
import id.homebase.api.client.causes
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import id.homebase.resources.MR
import id.homebase.resources.security_server_refused
import kotlinx.coroutines.CancellationException

/** An answer from the server, or why there is none: a failed check is never shown as healthy. */
sealed interface Checked<out T> {
    data object Checking : Checked<Nothing>
    /** [refused] when the server answered that the app may not ask. */
    data class Failed(val reason: FailureReason, val refused: Boolean = false) : Checked<Nothing>
    data class Answer<T>(val value: T) : Checked<T>
}

fun <T> Checked<T>.orNull(): T? = (this as? Checked.Answer)?.value

private fun Throwable.isRefusal() = causes().any { it is ForbiddenException }

/** Asking for access can't help here: which routes the Chat app may call is the server's own rule. */
fun Throwable.checkFailureReason(): FailureReason =
    if (isRefusal()) FailureReason.Known(MR.string.security_server_refused) else failureReason()

/** [ask]'s answer, or why there is none; [what] names it in the log. */
suspend fun <T> checked(what: String, ask: suspend () -> T): Checked<T> = try {
    Checked.Answer(ask())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(tag = "SecurityCheck", throwable = e) { "check failed: $what" }
    Checked.Failed(e.checkFailureReason(), refused = e.isRefusal())
}
