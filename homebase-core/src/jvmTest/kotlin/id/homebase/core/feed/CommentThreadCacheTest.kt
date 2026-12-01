package id.homebase.core.feed

import id.homebase.core.feed.services.CommentThreadCache
import id.homebase.core.feed.services.CommentThreadCache.Load
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource
import kotlin.uuid.Uuid

class CommentThreadCacheTest {

    private class FakeThread { var observed = false }

    private val clock = TestTimeSource()

    private fun cache(maxEntries: Int = 10) = CommentThreadCache<FakeThread>(
        timeSource = clock,
        maxEntries = maxEntries,
        freshFor = 2.minutes,
        keepFor = 30.minutes,
        isObserved = { it.observed },
    )

    private fun CommentThreadCache<FakeThread>.open(key: Uuid, refreshable: Boolean = true) =
        acquire(key, refreshable) { FakeThread() }

    @Test
    fun withinTheTtl_servesTheCache_afterIt_servesTheCacheAndRefreshesOnce() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, first) = cache.open(key)
        assertEquals(Load.Cold, first)
        cache.loaded(key, thread, success = true)

        clock += 1.minutes
        assertEquals(thread to Load.None, cache.open(key))

        clock += 2.minutes
        assertEquals(thread to Load.Refresh, cache.open(key), "a stale thread is still served, then refreshed")
        assertEquals(thread to Load.None, cache.open(key), "one refresh at a time")

        cache.loaded(key, thread, success = true)
        assertEquals(thread to Load.None, cache.open(key))
    }

    @Test
    fun aFailedLoad_isRetriedOnTheNextOpen() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, _) = cache.open(key)
        cache.loaded(key, thread, success = false)

        assertEquals(thread to Load.Refresh, cache.open(key))
    }

    @Test
    fun aNonRefreshableThread_isNeverRefreshed() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, _) = cache.open(key, refreshable = false)
        cache.loaded(key, thread, success = true)

        clock += 10.minutes
        assertEquals(thread to Load.None, cache.open(key, refreshable = false))
    }

    @Test
    fun aNonRefreshableThreadWhoseLoadFailed_isRetried() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, _) = cache.open(key, refreshable = false)
        cache.loaded(key, thread, success = false)

        assertEquals(thread to Load.Refresh, cache.open(key, refreshable = false))
    }

    @Test
    fun overTheCap_theLeastRecentlyUsedUnobservedThreadGoes() {
        val cache = cache(maxEntries = 2)
        val (a, b, c) = List(3) { Uuid.random() }
        val threadA = cache.open(a).first
        cache.open(b)
        cache.open(a)
        cache.open(c)

        assertNull(cache[b])
        assertSame(threadA, cache[a])
    }

    @Test
    fun anObservedThread_isNeverEvicted() {
        val cache = cache(maxEntries = 1)
        val (a, b) = List(2) { Uuid.random() }
        val threadA = cache.open(a).first.apply { observed = true }
        cache.loaded(a, threadA, success = true)
        cache.open(b)

        clock += 31.minutes
        cache.open(Uuid.random())

        assertSame(threadA, cache[a])
    }

    @Test
    fun anUnobservedThreadPastItsKeepTime_isDroppedOnTheNextOpenOfAnotherThread() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, _) = cache.open(key)
        cache.loaded(key, thread, success = true)

        clock += 31.minutes
        cache.open(Uuid.random())

        assertNull(cache[key])
    }

    @Test
    fun aThreadThatNeverLoaded_isDroppedByAgeToo() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, _) = cache.open(key)
        cache.loaded(key, thread, success = false)

        clock += 31.minutes
        cache.open(Uuid.random())

        assertNull(cache[key])
    }

    @Test
    fun reopeningAThreadPastItsKeepTime_servesItAndRefreshes() {
        val cache = cache()
        val key = Uuid.random()
        val (thread, _) = cache.open(key)
        cache.loaded(key, thread, success = true)

        clock += 31.minutes

        assertEquals(thread to Load.Refresh, cache.open(key))
    }
}
