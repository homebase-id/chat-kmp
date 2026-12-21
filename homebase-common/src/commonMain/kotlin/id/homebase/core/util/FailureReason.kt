package id.homebase.core.util

import id.homebase.api.client.FailureKind
import id.homebase.api.client.lostConnection
import id.homebase.api.client.serverAnswer
import id.homebase.api.client.serverReason
import id.homebase.core.localization.TranslationUtil
import id.homebase.resources.MR
import id.homebase.resources.error_server_busy
import id.homebase.resources.error_unknown
import id.homebase.resources.error_unreachable
import org.jetbrains.compose.resources.StringResource

/** Why a step failed, for its "%1$s" (UI_BEHAVIORS.md §3): never the engine's text for a lost connection or a server answer. */
sealed interface FailureReason {
    data class Known(val res: StringResource) : FailureReason
    data class Quoted(val text: String) : FailureReason
}

fun Throwable.failureReason(): FailureReason {
    if (lostConnection()) return FailureReason.Known(MR.string.error_unreachable)
    serverReason()?.let { return FailureReason.Quoted(it) }
    return when {
        FailureKind.of(this) == FailureKind.Server -> FailureReason.Known(MR.string.error_server_busy)
        serverAnswer() != null -> FailureReason.Known(MR.string.error_unknown)
        else -> message?.takeIf { it.isNotBlank() }?.let { FailureReason.Quoted(it) } ?: FailureReason.Known(MR.string.error_unknown)
    }
}

suspend fun FailureReason.text(): String = when (this) {
    is FailureReason.Known -> TranslationUtil.getString(res)
    is FailureReason.Quoted -> text
}

suspend fun Throwable.failureText(): String = failureReason().text()
