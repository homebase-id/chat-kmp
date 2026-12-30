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

@Immutable
data class AccessEditState(
    /** The circles the sheet lists that the contact is in now, or about to be. */
    val held: Set<String> = emptySet(),
    val selected: Set<String> = held,
    val showingCircles: Boolean = false,
    /** What the owner still has to say yes to, because it takes something away. */
    val asking: AccessRequest? = null,
    val isSubmitting: Boolean = false,
    val failure: AccessFailure? = null,
    val done: Boolean = false,
) {
    val change: AccessChange get() = AccessChange(add = selected - held, remove = held - selected)

    /** Worked out from [held] each time, so a yes covers a circle that arrived while the question was up. */
    val confirming: AccessChange? get() = asking?.let(::changeFor)

    fun changeFor(request: AccessRequest): AccessChange = when (request) {
        AccessRequest.JustChat -> AccessChange(remove = held)
        AccessRequest.Save -> change
    }

    /** The contact's circles changed under the sheet: the owner's own switches stay switched. */
    fun withHeld(now: Set<String>): AccessEditState =
        copy(held = now, selected = now + change.add - change.remove)

    fun failed(failure: AccessFailure): AccessEditState =
        copy(isSubmitting = false, selected = held, failure = failure)
}

enum class AccessRequest { JustChat, Save }

sealed interface AccessEditAction {
    data class ShowCircles(val show: Boolean) : AccessEditAction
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
    if ((isSubmitting || done) && action != AccessEditAction.Dismissed) return this to null
    return when (action) {
        is AccessEditAction.ShowCircles -> copy(showingCircles = action.show, failure = null) to null
        is AccessEditAction.Toggle ->
            copy(selected = if (action.circleId in selected) selected - action.circleId else selected + action.circleId) to null
        is AccessEditAction.CircleCreated -> copy(selected = selected + action.circleId) to null
        AccessEditAction.JustChat -> ask(AccessRequest.JustChat)
        AccessEditAction.Save -> ask(AccessRequest.Save)
        AccessEditAction.ConfirmRemoval -> confirming?.let(::send) ?: (this to null)
        AccessEditAction.CancelRemoval -> copy(asking = null) to null
        AccessEditAction.Dismissed -> null to null
    }
}

private fun AccessEditState.ask(request: AccessRequest): Pair<AccessEditState, AccessChange?> {
    val change = changeFor(request)
    return if (change.remove.isEmpty()) send(change) else copy(asking = request) to null
}

private fun AccessEditState.send(change: AccessChange): Pair<AccessEditState, AccessChange?> =
    if (change.isEmpty) copy(asking = null, done = true) to null
    else copy(asking = null, isSubmitting = true, failure = null) to change
