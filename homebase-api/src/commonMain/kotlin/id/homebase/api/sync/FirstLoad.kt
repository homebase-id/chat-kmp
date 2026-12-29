package id.homebase.api.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlin.uuid.Uuid

/**
 * A first load is a session whose first sync finds the drive the chat list is made of without a cursor: a first sign-in, or a
 * database that doesn't outlive the app. The chat list, the login screen and every other own drive's round wait for [Ready];
 * any other session is [NotOne], where each waits as it does without this.
 */
sealed interface FirstLoad {
    /** The drives whose part is written though their round goes on. */
    val written: Set<Uuid> get() = emptySet()

    /** Also before the session's first sync is started, which is what tells. */
    data object NotOne : FirstLoad

    data class Running(val awaited: Set<Uuid>, override val written: Set<Uuid> = emptySet()) : FirstLoad

    /**
     * It stays so until the sign-out, whatever syncs again. [listWritten]: the list's drive wrote what its fresh start reads
     * first, false when its round ended before that.
     */
    data class Ready(val listWritten: Boolean, override val written: Set<Uuid> = emptySet()) : FirstLoad
}

/**
 * One session's [FirstLoad], held in one value that changes in one step. A drive's part in it is over once what its fresh
 * start reads first is [written], or its round has [ended] in any way.
 */
internal class FirstLoadGate(private val of: Uuid?, also: Set<Uuid>) {
    /** The drives a first load waits for, in a session that is one or not. */
    val drives: Set<Uuid> = if (of == null) emptySet() else also + of

    private val _state = MutableStateFlow<FirstLoad>(FirstLoad.NotOne)
    val state: StateFlow<FirstLoad> = _state.asStateFlow()

    // Only decide() and reset() touch it, and their caller holds one lock for both.
    private var decided = false

    /**
     * Once per session: a later call changes nothing. [startsFresh]: the list's drive has no cursor. [canStart]: whether a
     * round of a drive can, as one that can't would never end.
     */
    fun decide(startsFresh: Boolean, canStart: (Uuid) -> Boolean) {
        if (decided) return
        decided = true
        if (startsFresh) _state.value = FirstLoad.Running(drives.filterTo(HashSet(), canStart)).settled()
    }

    fun written(driveId: Uuid) = change { if (driveId in it.awaited) it.copy(awaited = it.awaited - driveId, written = it.written + driveId) else it }

    fun ended(driveId: Uuid) = change { it.copy(awaited = it.awaited - driveId) }

    fun endedAll() = change { it.copy(awaited = emptySet()) }

    /** Whether an own drive's round waits for the chat list to open. */
    fun holds(driveId: Uuid): Boolean = _state.value is FirstLoad.Running && driveId !in drives

    fun reset() {
        decided = false
        _state.value = FirstLoad.NotOne
    }

    private fun change(next: (FirstLoad.Running) -> FirstLoad.Running) = _state.update { (it as? FirstLoad.Running)?.let(next)?.settled() ?: it }

    private fun FirstLoad.Running.settled(): FirstLoad = if (awaited.isEmpty()) FirstLoad.Ready(listWritten = of in written, written) else this
}
