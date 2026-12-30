package id.homebase.core.util

import androidx.compose.runtime.Composable
import id.homebase.api.client.FailureKind
import id.homebase.api.client.OdinApiException
import id.homebase.api.client.causes
import id.homebase.api.client.lostConnection
import id.homebase.api.client.serverAnswer
import id.homebase.api.client.serverReason
import id.homebase.api.sync.database.UploadFailure
import id.homebase.core.localization.TranslationUtil
import id.homebase.resources.MR
import id.homebase.resources.drive_sync_free_up_space_body
import id.homebase.resources.error_no_access
import id.homebase.resources.error_server_busy
import id.homebase.resources.error_sign_in_again
import id.homebase.resources.error_storage_full
import id.homebase.resources.error_unknown
import id.homebase.resources.error_unreachable
import id.homebase.resources.msg_storage_full
import id.homebase.resources.msg_waiting_last_attempt_failed
import id.homebase.resources.msg_waiting_server_busy
import id.homebase.resources.msg_waiting_unreachable
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

/** Why a step failed, for its "%1$s" (UI_BEHAVIORS.md §3): never the engine's text for a lost connection or a server answer. */
sealed interface FailureReason {
    data class Known(val res: StringResource) : FailureReason
    data class Quoted(val text: String) : FailureReason
}

fun Throwable.failureReason(): FailureReason {
    if (lostConnection()) return FailureReason.Known(MR.string.error_unreachable)
    serverReason()?.let { return FailureReason.Quoted(it) }
    val kind = FailureKind.of(this)
    // An IOException counts as Network, but this one didn't lose the connection.
    if (kind != FailureKind.Network) kind.knownText?.let { return FailureReason.Known(it) }
    if (serverAnswer() != null) return FailureReason.Known(MR.string.error_unknown)
    // An OdinApiException's message carries its status and code; its title doesn't.
    val own = causes().firstNotNullOfOrNull { (it as? OdinApiException)?.problem?.title } ?: message
    return own?.takeIf { it.isNotBlank() }?.let { FailureReason.Quoted(it) } ?: FailureReason.Known(MR.string.error_unknown)
}

/** Null for a kind that says nothing of its own cause. */
val FailureKind.knownText: StringResource?
    get() = when (this) {
        FailureKind.Network -> MR.string.error_unreachable
        FailureKind.Server -> MR.string.error_server_busy
        FailureKind.SessionExpired, FailureKind.NoDriveKey -> MR.string.error_sign_in_again
        FailureKind.PermissionDenied -> MR.string.error_no_access
        FailureKind.StorageFull -> MR.string.error_storage_full
        FailureKind.LocalDatabase -> MR.string.drive_sync_free_up_space_body
        FailureKind.Other -> null
    }

/** [failureReason] for a message the outbox sends again by itself: never "try again", and it quotes only the server. */
fun UploadFailure.waitingToSendReason(): FailureReason = when {
    lostConnection -> FailureReason.Known(MR.string.msg_waiting_unreachable)
    serverReason != null -> FailureReason.Quoted(serverReason!!)
    else -> FailureReason.Known(
        when (kind) {
            FailureKind.Server -> MR.string.msg_waiting_server_busy
            FailureKind.StorageFull -> MR.string.msg_storage_full
            FailureKind.SessionExpired, FailureKind.NoDriveKey -> MR.string.error_sign_in_again
            FailureKind.PermissionDenied -> MR.string.error_no_access
            FailureKind.Network, FailureKind.LocalDatabase, FailureKind.Other -> MR.string.msg_waiting_last_attempt_failed
        },
    )
}

suspend fun FailureReason.text(): String = when (this) {
    is FailureReason.Known -> TranslationUtil.getString(res)
    is FailureReason.Quoted -> text
}

@Composable
fun FailureReason.shownText(): String = when (this) {
    is FailureReason.Known -> stringResource(res)
    is FailureReason.Quoted -> text
}

suspend fun Throwable.failureText(): String = failureReason().text()
