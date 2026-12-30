package id.homebase.core.ui.screens.contactbook.detail

import androidx.compose.runtime.Immutable

/** The circles a save puts the contact in and takes them out of. */
@Immutable
data class AccessChange(val add: Set<String> = emptySet(), val remove: Set<String> = emptySet()) {
    val isEmpty: Boolean get() = add.isEmpty() && remove.isEmpty()
}

/** [names] are the circles that didn't change, blank for one that is gone. */
@Immutable
data class AccessFailure(val names: List<String>, val reason: String)

/** Open state for the change-access sheet. */
@Immutable
data class AccessEditState(
    val introducedBy: String? = null,
    /** When the connection was made, epoch-millis. */
    val connectedAtMs: Long? = null,
    /** The circles the sheet lists that the contact is in now, or about to be. */
    val held: Set<String> = emptySet(),
    val selected: Set<String> = held,
    /** Names of the circles they are in that the sheet doesn't list. */
    val unlisted: List<String> = emptyList(),
    /** On the circle list, past the first two choices. */
    val choosing: Boolean = false,
    /** Takes something away, so it waits for the owner's yes. */
    val confirming: AccessChange? = null,
    val isSubmitting: Boolean = false,
    val failure: AccessFailure? = null,
    val done: Boolean = false,
) {
    val change: AccessChange get() = AccessChange(add = selected - held, remove = held - selected)

    /** The contact's circles changed under the sheet: the owner's own switches stay switched. */
    fun withHeld(now: Set<String>): AccessEditState =
        copy(held = now, selected = now + change.add - change.remove)

    fun failed(failure: AccessFailure): AccessEditState =
        copy(isSubmitting = false, selected = held, failure = failure)
}

sealed interface AccessEditAction {
    data class ChooseAccess(val choosing: Boolean) : AccessEditAction
    data class Toggle(val circleId: String) : AccessEditAction
    data class CircleCreated(val circleId: String) : AccessEditAction
    data object JustChat : AccessEditAction
    data object Save : AccessEditAction
    data object ConfirmRemoval : AccessEditAction
    data object CancelRemoval : AccessEditAction
    data object Dismissed : AccessEditAction
}

/** The state after [action], and the change to send, if it asks for one now. */
internal fun AccessEditState.on(action: AccessEditAction): Pair<AccessEditState?, AccessChange?> {
    if (action == AccessEditAction.Dismissed) return null to null
    if (isSubmitting || done) return this to null
    return when (action) {
        is AccessEditAction.ChooseAccess -> copy(choosing = action.choosing, failure = null) to null
        is AccessEditAction.Toggle ->
            copy(selected = if (action.circleId in selected) selected - action.circleId else selected + action.circleId) to null
        is AccessEditAction.CircleCreated -> copy(selected = selected + action.circleId) to null
        AccessEditAction.JustChat -> ask(AccessChange(remove = held))
        AccessEditAction.Save -> ask(change)
        AccessEditAction.ConfirmRemoval -> confirming?.let(::send) ?: (this to null)
        AccessEditAction.CancelRemoval -> copy(confirming = null) to null
        AccessEditAction.Dismissed -> null to null
    }
}

private fun AccessEditState.ask(change: AccessChange): Pair<AccessEditState, AccessChange?> = when {
    change.isEmpty -> copy(done = true) to null
    change.remove.isNotEmpty() -> copy(confirming = change) to null
    else -> send(change)
}

private fun AccessEditState.send(change: AccessChange): Pair<AccessEditState, AccessChange?> =
    copy(confirming = null, isSubmitting = true, failure = null) to change
