package id.homebase.core.notifications

import id.homebase.api.client.RetryConfig
import id.homebase.api.client.RetryResult
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.withRetryResult

/** What moving push from a replaced sign-in to the current one needs; the server calls behind [handOverPush]. */
internal interface PushHandoverSteps {
    /** False where the platform has no push at all (desktop). */
    val hasPush: Boolean
    /** This device's push token now, or null when it has none (web push, or none yet). */
    suspend fun pushToken(): String?
    suspend fun subscribeCurrent(token: String)
    /** Succeeds when [replaced] has no subscription (404) too. */
    suspend fun unsubscribeReplaced(replaced: ApiCredentials)
    suspend fun deleteReplaced(replaced: ApiCredentials)
    /** Record that [replaced] still needs its push removed — retried on the next start. */
    fun markPendingRemoval(replaced: ApiCredentials) = Unit
    /** Clear any pending-removal record. */
    fun clearPendingRemoval() = Unit
}

/**
 * After signing in again, push moves to the current sign-in and the replaced one is deleted. When the
 * replaced subscription can't be removed, it is recorded for retry on the next start rather than undoing
 * ours — a temporary double-subscription window is accepted over having none.
 */
internal suspend fun handOverPush(replaced: ApiCredentials, steps: PushHandoverSteps, retryDelayMs: Long = 2_000) {
    suspend fun attempt(what: String, block: suspend () -> Unit) =
        withRetryResult(RetryConfig(maxRetries = RETRIES - 1, initialDelayMs = retryDelayMs), "$TAG: push hand-over, $what") {
            block()
        } is RetryResult.Success

    if (steps.hasPush) {
        val token = steps.pushToken() ?: return
        if (!attempt("subscribing this sign-in") { steps.subscribeCurrent(token) }) return
        if (!attempt("unsubscribing the replaced sign-in") { steps.unsubscribeReplaced(replaced) }) {
            // Can't remove the old subscription now. Record it for retry on the next start
            // instead of undoing ours — undoing leaves NO subscription, and the next start
            // re-subscribes us while the old one is still there (double notifications).
            steps.markPendingRemoval(replaced)
            return
        }
    }
    steps.clearPendingRemoval()
    attempt("deleting the replaced sign-in") { steps.deleteReplaced(replaced) }
}

private const val RETRIES = 3
private const val TAG = "NotificationService"
