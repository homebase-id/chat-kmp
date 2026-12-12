package id.homebase.api.client.websockets

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.uuid.Uuid

/** One worker per drive, made on the drive's first file event. None once closed: the next client's connect syncs what's left. */
internal class DriveWorkers<W : Any>(private val cancel: (W) -> Unit) {
    private val lock = SynchronizedObject()
    private val workers = mutableMapOf<Uuid, W>()
    private var closed = false

    fun of(drive: Uuid, make: () -> W): W? = synchronized(lock) {
        if (closed) null else workers.getOrPut(drive, make)
    }

    fun close() {
        val all = synchronized(lock) {
            closed = true
            workers.values.toList().also { workers.clear() }
        }
        all.forEach(cancel)
    }
}
