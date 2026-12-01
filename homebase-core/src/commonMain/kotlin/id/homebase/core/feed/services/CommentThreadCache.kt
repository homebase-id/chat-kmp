package id.homebase.core.feed.services

import kotlin.time.Duration
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

// In memory only, and not thread-safe: callers hold their own lock. An observed thread is never evicted.
internal class CommentThreadCache<V : Any>(
    private val timeSource: TimeSource,
    private val maxEntries: Int,
    private val freshFor: Duration,
    private val keepFor: Duration,
    private val isObserved: (V) -> Boolean,
) {
    enum class Load { None, Cold, Refresh }

    private class Entry<V>(val value: V, val createdAt: TimeMark) {
        var loadedAt: TimeMark? = null
        var loading = true
    }

    // Insertion order is recency: an access moves the entry to the end.
    private val entries = LinkedHashMap<Uuid, Entry<V>>()

    val values: Sequence<V> get() = entries.values.asSequence().map { it.value }

    operator fun get(key: Uuid): V? = entries[key]?.value

    fun acquire(key: Uuid, refreshable: Boolean, create: () -> V): Pair<V, Load> {
        sweep(except = key)
        val existing = entries.remove(key)
        if (existing != null) {
            entries[key] = existing
            // A thread whose last load failed is retried whether or not it is refreshable.
            val due = !existing.loading &&
                existing.loadedAt.let { it == null || (refreshable && it.elapsedNow() >= freshFor) }
            if (due) existing.loading = true
            return existing.value to if (due) Load.Refresh else Load.None
        }
        val fresh = Entry(create(), timeSource.markNow())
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

    fun clear(): List<V> = values.toList().also { entries.clear() }

    // The key being acquired is spared: reopening an old thread shows it while it refreshes.
    private fun sweep(except: Uuid) {
        entries.entries.removeAll { (key, e) ->
            key != except && !isObserved(e.value) && (e.loadedAt ?: e.createdAt).elapsedNow() >= keepFor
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
