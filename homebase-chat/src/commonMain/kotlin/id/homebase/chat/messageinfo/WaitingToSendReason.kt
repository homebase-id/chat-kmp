package id.homebase.chat.messageinfo

import id.homebase.api.client.serverReason
import id.homebase.core.util.FailureReason
import id.homebase.core.util.failureReason
import id.homebase.resources.MR
import id.homebase.resources.error_server_busy
import id.homebase.resources.error_storage_full
import id.homebase.resources.error_unknown
import id.homebase.resources.error_unreachable
import id.homebase.resources.msg_storage_full
import id.homebase.resources.msg_waiting_last_attempt_failed
import id.homebase.resources.msg_waiting_server_busy
import id.homebase.resources.msg_waiting_unreachable

/** [failureReason] for a send the outbox retries by itself: never "try again", and it quotes only the server. */
internal fun Throwable.waitingToSendReason(): FailureReason = when (val reason = failureReason()) {
    is FailureReason.Quoted ->
        if (serverReason() != null) reason else FailureReason.Known(MR.string.msg_waiting_last_attempt_failed)

    is FailureReason.Known -> FailureReason.Known(
        when (reason.res) {
            MR.string.error_unreachable -> MR.string.msg_waiting_unreachable
            MR.string.error_server_busy -> MR.string.msg_waiting_server_busy
            MR.string.error_storage_full -> MR.string.msg_storage_full
            MR.string.error_unknown -> MR.string.msg_waiting_last_attempt_failed
            else -> reason.res
        },
    )
}
