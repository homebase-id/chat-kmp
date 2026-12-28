package id.homebase.chat.messageinfo

import androidx.compose.runtime.Immutable
import id.homebase.api.client.auth.OwnerSession
import id.homebase.api.sync.database.OutboxSync
import id.homebase.chat.data.MessageUiModel
import id.homebase.chat.services.ChatDeliveryStatus
import id.homebase.core.util.FailureReason
import id.homebase.resources.MR
import id.homebase.resources.msg_outbox_checked_out_stuck
import id.homebase.resources.msg_status_sending
import kotlin.coroutines.cancellation.CancellationException
import org.jetbrains.compose.resources.StringResource

data class RecipientStatusUiModel(
    val odinId: String,
    val displayName: String,
    val deliveryStatus: ChatDeliveryStatus,
    val errorDetailRes: StringResource? = null,
)

data class ReactionUiModel(
    val odinId: String,
    val displayName: String,
    val emoji: String,
)

/** High-level send status for an *outgoing* (own) message, shown as the single
 *  status row in Message Info. Null for inbound messages (which keep the
 *  sender-sent / we-received rows instead). [Queued] means an outbox row still
 *  exists for the message — it WILL be sent (possibly after a backoff wait), so
 *  the affordance is "Try now", never "Retry". [Failed] is a local send failure
 *  (the file never settled on our server, no outbox row left); [DeliveryFailed]
 *  is recipient-level (the file settled, but ≥1 recipient transfer failed) —
 *  distinct wording, matching the bubble's orange failed indicator. */
enum class OutgoingSendState { Sending, Queued, Sent, Failed, DeliveryFailed }

/** What a retry does: [Create] = re-upload a never-landed file; [Update] = re-push
 *  an edit/update against a file the server already has; [SendAgain] = have our
 *  server send the file it has to the recipients who didn't get it. */
enum class RetryMode { Create, Update, SendAgain }

/** Result of the by-uniqueId server existence check. [Unknown] = not yet
 *  checked, still loading, or the check failed (e.g. offline). */
enum class ServerPresence { Unknown, Present, Absent }

/**
 * Map a by-uniqueId server existence probe to a [ServerPresence].
 *
 * Folds any thrown error (offline DNS hiccup, IO) into
 * [ServerPresence.Unknown] — the probe must never surface an exception into
 * the UI, only an "unknown" outcome that leaves a pending message reading
 * "Sending…" rather than blowing up. Coroutine cancellation is deliberately
 * re-thrown (not swallowed) so a navigated-away check tears down cleanly.
 *
 * Extracted from the ViewModel so this — the one piece with real branching —
 * is unit-testable without constructing the VM or faking its heavy deps.
 */
suspend fun resolveServerPresence(
    existsOnServer: suspend () -> Boolean,
    onError: (Throwable) -> Unit = {},
): ServerPresence = try {
    if (existsOnServer()) ServerPresence.Present else ServerPresence.Absent
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    onError(e)
    ServerPresence.Unknown
}

@Immutable
data class MessageInfoUiState(
    val isLoading: Boolean = true,
    val isTransferHistoryLoading: Boolean = false,
    val isReactionsLoading: Boolean = false,
    val message: MessageUiModel? = null,
    val recipients: List<RecipientStatusUiModel> = emptyList(),
    val canSendAgain: Boolean = false,
    /** From a Retry tap until its send has been handed over or refused. */
    val isRetrying: Boolean = false,
    val reactions: List<ReactionUiModel> = emptyList(),
    val ownerSession: OwnerSession? = null,
    /** True when the active identity authored this message (outgoing). */
    val isOwnMessage: Boolean = false,
    /** Server-side existence of the message file, keyed by uniqueId. */
    val serverPresence: ServerPresence = ServerPresence.Unknown,
    /** The message's outbox row, if it has one;
     *  non-null means the send is still queued → Queued state + Try-now. */
    val outboxRow: OutboxSync.PendingRowSnapshot? = null,
    /** True while the by-uniqueId server existence check is in flight. */
    val isServerCheckLoading: Boolean = false,
    /** Status row for own messages; null for inbound. */
    val sendState: OutgoingSendState? = null,
    /** True when the transfer-history load threw — distinguishes "no
     *  recipients" from "couldn't load the per-recipient delivery details". */
    val transferHistoryFailed: Boolean = false,
    /** Intent a retry would carry; null when no retry is offered. */
    val retryMode: RetryMode? = null,
    /** Whether to surface the Try-now affordance (Queued message, not in flight). */
    val canTryNow: Boolean = false,
    /** A Try now is being handled; the button and the countdown stay away until it is. */
    val isTryingNow: Boolean = false,
    /** Attempt about to run (= failed attempts + 1); shown only after several. */
    val attemptNumber: Int? = null,
    /** Cap shown next to [attemptNumber] before the row is dropped. */
    val maxAttempts: Int = OutboxSync.MAX_ATTEMPTS,
    /** Absolute ms-epoch the next attempt is due — the target a live countdown
     *  ticks toward; null = no meaningful deadline (in-flight / fresh / legacy
     *  row) → no countdown. */
    val nextAttemptAtMs: Long? = null,
    /** True when this queued message is blocked behind an earlier unsent one. */
    val waitingOnEarlierMessage: Boolean = false,
    /** Why the last send attempt failed. */
    val waitingReason: FailureReason? = null,
    /** The last attempt's whole technical error, under the id of the message it was for: copied for a bug report, never shown. */
    val failureDetails: String? = null,
    /** Snapshot of the earlier message this one is blocked on (when
     *  [waitingOnEarlierMessage]) — its progress is what's shown, since it's the
     *  message that actually has to send before this one can. */
    val blockingRow: OutboxSync.PendingRowSnapshot? = null,
    /** The effective row (this message, or the blocker when waiting) is checked
     *  out in the DB. Note: this alone doesn't mean it's uploading — see
     *  [isActivelyUploading]. */
    val isCheckedOut: Boolean = false,
    /** A live worker is genuinely uploading the effective row right now (exact,
     *  no time guess). `isCheckedOut && !isActivelyUploading` ⇒ a stuck zombie. */
    val isActivelyUploading: Boolean = false,
    /** The message reads Sent/Delivered, yet a (dead/lingering) outbox row still
     *  exists for it — surfaced honestly with a Try-now to clear it. */
    val hasLingeringOutboxRow: Boolean = false,
    /** The outbox is offline (no connection), so a queued message can't even
     *  attempt — show "waiting for connection" instead of a backoff countdown. */
    val outboxIsOffline: Boolean = false,
) {
    val canRetry: Boolean get() = retryMode != null

    val isOnItsWay: Boolean get() = sendState == OutgoingSendState.Sending || sendState == OutgoingSendState.Queued

    /** The status row of a message on its way has the screen's one spinner. */
    val showsDetailsLoading: Boolean
        get() = (isTransferHistoryLoading || isReactionsLoading) && !isOnItsWay

    /** What a checked-out effective row is doing; null when it only waits. */
    val checkedOutText: StringResource?
        get() = when {
            isActivelyUploading -> MR.string.msg_status_sending
            isCheckedOut -> MR.string.msg_outbox_checked_out_stuck
            else -> null
        }
}

sealed interface MessageInfoUiEvent {
    object Back : MessageInfoUiEvent

    /** Surface [messageRes], with [args] for its placeholders, as a snackbar. */
    data class RetryFailed(val messageRes: StringResource, val args: List<FailureReason> = emptyList()) : MessageInfoUiEvent
}

/** Derived send-status fields for the Message Info status row + retry stub. */
data class SendStatusResult(
    val sendState: OutgoingSendState?,
    val retryMode: RetryMode?,
) {
    val canRetry: Boolean get() = retryMode != null
}

/**
 * Pure mapping of (own/inbound, local tag state, delivery state, server
 * presence) → what the Message Info screen shows. See the scenario matrix in
 * the plan.
 *
 * - Inbound → no status row (keeps the legacy sent/received rows), no retry.
 * - Failed send (`isFailedSend`) → Failed + retry. Retry intent is Create when
 *   the server has no copy (never landed) and Update otherwise.
 * - Pending send (`isPendingSend`) → Sent if the server already has it
 *   (the pending tag just hasn't cleared — e.g. opened info too fast),
 *   otherwise Sending. An edit still in the outbox ([isEditQueued]) is Sending: the server has the message it changes. No retry while still in the outbox.
 * - Settled + `deliveryFailed` → DeliveryFailed: our upload landed but ≥1
 *   recipient transfer failed (the bubble's orange state). Retry sends it again
 *   to those it can still go to ([canSendAgain]).
 * - Settled otherwise → Sent.
 *
 * The local tags win over `deliveryFailed`: they describe whether *our* upload
 * settled, and an optimistic/pending file has no transfer history anyway
 * (`MessageAppData.deliveryStatus` defaults to Sent).
 */
fun deriveSendStatus(
    isOwnMessage: Boolean,
    isPendingSend: Boolean,
    isFailedSend: Boolean,
    deliveryFailed: Boolean,
    serverPresence: ServerPresence,
    canSendAgain: Boolean = false,
    isRetrying: Boolean = false,
    isEditQueued: Boolean = false,
): SendStatusResult = when {
    !isOwnMessage -> SendStatusResult(null, null)
    isRetrying -> SendStatusResult(OutgoingSendState.Sending, null)
    isFailedSend -> SendStatusResult(
        sendState = OutgoingSendState.Failed,
        retryMode = if (serverPresence == ServerPresence.Absent) RetryMode.Create else RetryMode.Update,
    )
    isPendingSend -> SendStatusResult(
        sendState = if (serverPresence == ServerPresence.Present && !isEditQueued) OutgoingSendState.Sent else OutgoingSendState.Sending,
        retryMode = null,
    )
    deliveryFailed ->
        SendStatusResult(OutgoingSendState.DeliveryFailed, if (canSendAgain) RetryMode.SendAgain else null)
    else -> SendStatusResult(OutgoingSendState.Sent, null)
}

/** [deriveSendStatus]'s fields plus the outbox-row overlay (Try-now). */
data class RetryUiState(
    val sendState: OutgoingSendState?,
    val retryMode: RetryMode?,
    val canTryNow: Boolean,
) {
    val canRetry: Boolean get() = retryMode != null
}

/** Below this raw `nextRunTime`, the value can't be a current ms-epoch: it's a
 *  fresh-insert sentinel (0 / 42) or a legacy seconds-epoch row written before
 *  the checkInFailed unit fix. Either way the row is due "shortly". */
private const val MIN_PLAUSIBLE_MS_EPOCH = 100_000_000_000L // 2001-09-09 in ms

/**
 * Layer the outbox-row reality on top of [deriveSendStatus]'s tag/server view.
 *
 * An existing outbox row is authoritative "still sending": the queued item WILL
 * run again (after its backoff), so the screen shows **Queued** with a **Try now** button — never Retry (the message is not
 * failed) and never the bare Sending spinner (which reads as "in flight" when
 * the item may be hours of backoff away).
 *
 * - No row → [base] passes through untouched.
 * - Base already settled (Sent / DeliveryFailed) but a row lingers → DON'T
 *   relabel it "Queued": a delivered message can still carry a dead/zombie
 *   outbox row (the row lifecycle is decoupled from server-confirmed delivery).
 *   Keep the settled status and just expose **Try now** to clear the row, which
 *   goes before any retry.
 * - Otherwise (a not-yet-settled send) → **Queued**.
 * - Row genuinely uploading ([isActivelyUploading]) → no Try-now (resetting a
 *   live upload is a no-op). A checked-out row that is NOT uploading is a zombie
 *   → Try-now is offered (it revives it).
 */
fun retryUiState(
    base: SendStatusResult,
    inOutbox: Boolean,
    isActivelyUploading: Boolean,
): RetryUiState {
    if (!inOutbox) {
        return RetryUiState(base.sendState, base.retryMode, canTryNow = false)
    }
    // Try-now helps unless a worker is genuinely uploading the row right now.
    val canTryNow = !isActivelyUploading
    val settled = base.sendState == OutgoingSendState.Sent ||
        base.sendState == OutgoingSendState.DeliveryFailed
    return RetryUiState(
        sendState = if (settled) base.sendState else OutgoingSendState.Queued,
        retryMode = null,
        canTryNow = canTryNow,
    )
}

/**
 * Absolute ms-epoch deadline for the queued message's next attempt — the target
 * a live countdown ticks toward — or null when there's no meaningful deadline:
 * the row is in flight (checked out), or [nextRunTimeRaw] is a fresh-insert
 * sentinel / legacy seconds-epoch value below [MIN_PLAUSIBLE_MS_EPOCH]. Null
 * shows no countdown.
 */
fun nextAttemptDeadlineMs(isCheckedOut: Boolean, nextRunTimeRaw: Long?): Long? = when {
    isCheckedOut -> null
    nextRunTimeRaw == null || nextRunTimeRaw < MIN_PLAUSIBLE_MS_EPOCH -> null
    else -> nextRunTimeRaw
}
