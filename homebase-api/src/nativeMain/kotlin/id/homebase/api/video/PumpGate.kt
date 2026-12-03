package id.homebase.api.video

import kotlinx.atomicfu.atomic

/** Tells a pump that's waiting on its writer, which can be ended at once, from one that's inside the reader or writer, which can't. */
internal class PumpGate {
    private val state = atomic(IDLE)

    fun enter(): Boolean = state.compareAndSet(IDLE, BUSY)

    fun leave() {
        state.compareAndSet(BUSY, IDLE)
    }

    fun finish() {
        state.value = DONE
    }

    /** Runs [onHalted] once if the pump was idle; a busy pump is left to end itself. */
    fun halt(onHalted: () -> Unit) {
        if (state.compareAndSet(IDLE, DONE)) onHalted()
    }

    private companion object {
        const val IDLE = 0
        const val BUSY = 1
        const val DONE = 2
    }
}
