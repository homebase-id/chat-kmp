package id.homebase.core.feed.services

import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/**
 * Comment threads by post id, in memory only. A thread younger than [freshFor] is served as is; an older
 * refreshable one is served and reloaded in the background. An unobserved thread is dropped once older than
 * [keepFor], and the least recently used unobserved ones go when there are more than [maxEntries]. Not
 * thread-safe: callers hold their own lock.
 */
internal class CommentThreadCache<V : Any>(
    private val timeSource: TimeSource,
    private val maxEntries: Int,
    private val freshFor: Duration,
    private val keepFor: Duration,
    private val isObserved: (V) -> Boolean,
) {
    enum class Load { None, Cold, Refresh }

    private class Entry<V>(val value: V) {
        var loadedAt: TimeMark? = null
        var loading = true
    }

    // Insertion order is recency: an access moves the entry to the end.
    private val entries = LinkedHashMap<Uuid, Entry<V>>()

    val values: List<V> get() = entries.values.map { it.value }

    operator fun get(key: Uuid): V? = entries[key]?.value

    fun acquire(key: Uuid, refreshable: Boolean, create: () -> V): Pair<V, Load> {
        sweep()
        val existing = entries.remove(key)
        if (existing != null) {
            entries[key] = existing
            val due = refreshable && !existing.loading &&
                existing.loadedAt.let { it == null || it.elapsedNow() >= freshFor }
            if (due) existing.loading = true
            return existing.value to if (due) Load.Refresh else Load.None
        }
        val fresh = Entry(create())
        entries[key] = fresh
        trim(keep = fresh)
        return fresh.value to Load.Cold
    }

    // A failed load leaves the old timestamp, so the next acquire retries.
    fun loaded(key: Uuid, value: V, success: Boolean) {
        val entry = entries[key]?.takeIf { it.value === value } ?: return
        entry.loading = false
        if (success) entry.loadedAt = timeSource.markNow()
    }

    fun clear(): List<V> = values.also { entries.clear() }

    private fun sweep() {
        entries.entries.removeAll { (_, e) ->
            !isObserved(e.value) && e.loadedAt.let { it != null && it.elapsedNow() >= keepFor }
        }
    }

    private fun trim(keep: Entry<V>) {
        if (entries.size <= maxEntries) return
        val iterator = entries.values.iterator()
        var excess = entries.size - maxEntries
        while (excess > 0 && iterator.hasNext()) {
            val entry = iterator.next()
            if (entry !== keep && !isObserved(entry.value)) {
                iterator.remove()
                excess--
            }
        }
    }
}
