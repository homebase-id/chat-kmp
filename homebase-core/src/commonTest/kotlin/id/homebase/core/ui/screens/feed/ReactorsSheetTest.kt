package id.homebase.core.ui.screens.feed

import id.homebase.api.client.FailureKind
import id.homebase.api.client.NetworkException
import id.homebase.core.widget.ReactionDisplayItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

class ReactorsSheetTest {

    private val alice = ReactionDisplayItem("alice.example", "alice.example", "❤️")
    private val bob = ReactionDisplayItem("bob.example", "bob.example", "👍")

    @Test
    fun aSlowLoadForPostA_neverFillsTheSheetOpenedForPostB() = runTest {
        val sheet = ReactorsSheet(this)
        val slowA = CompletableDeferred<List<ReactionDisplayItem>>()
        sheet.show(emptyMap(), {}) { slowA.await() }
        runCurrent()
        sheet.dismiss()
        sheet.show(mapOf("👍" to 1), {}) { listOf(bob) }
        runCurrent()

        slowA.complete(listOf(alice))
        advanceUntilIdle()

        assertEquals(listOf(bob), sheet.state.value.list)
        assertEquals(mapOf("👍" to 1), sheet.state.value.counts)
    }

    @Test
    fun postAFailingLate_leavesPostBSheetOpen() = runTest {
        val sheet = ReactorsSheet(this)
        val slowA = CompletableDeferred<List<ReactionDisplayItem>>()
        val failures = mutableListOf<Exception>()
        sheet.show(emptyMap(), { failures += it }) { slowA.await() }
        runCurrent()
        sheet.show(emptyMap(), { failures += it }) { listOf(bob) }
        runCurrent()

        slowA.completeExceptionally(IllegalStateException("A failed"))
        advanceUntilIdle()

        assertEquals(listOf(bob), sheet.state.value.list)
        assertEquals(emptyList(), failures)
    }

    @Test
    fun dismissWhileLoading_staysClosed() = runTest {
        val sheet = ReactorsSheet(this)
        val slow = CompletableDeferred<List<ReactionDisplayItem>>()
        sheet.show(emptyMap(), {}) { slow.await() }
        runCurrent()
        sheet.dismiss()

        slow.complete(listOf(alice))
        advanceUntilIdle()

        assertNull(sheet.state.value.list)
    }

    @Test
    fun aCancellationFromTheClientNotTheSheet_isShownAsAFailure() = runTest {
        val sheet = ReactorsSheet(this)
        val failures = mutableListOf<Exception>()
        sheet.show(emptyMap(), { failures += it }) { throw CancellationException("client closed") }
        advanceUntilIdle()

        assertEquals(FailureKind.Other, sheet.state.value.failure?.kind)
        assertEquals(1, failures.size)
    }

    @Test
    fun aFailedLoad_keepsTheSheetOpenAndSaysWhy() = runTest {
        val sheet = ReactorsSheet(this)
        sheet.show(mapOf("❤️" to 1), {}) { throw NetworkException(RuntimeException("offline")) }
        advanceUntilIdle()

        val state = sheet.state.value
        assertEquals(emptyList(), state.list)
        assertFalse(state.loading)
        assertEquals(FailureKind.Network, state.failure?.kind)
    }

    @Test
    fun retry_loadsAgainAndClearsTheFailure() = runTest {
        val sheet = ReactorsSheet(this)
        var calls = 0
        sheet.show(emptyMap(), {}) {
            if (calls++ == 0) throw NetworkException(RuntimeException("offline")) else listOf(alice)
        }
        advanceUntilIdle()

        sheet.retry()
        advanceUntilIdle()

        assertEquals(listOf(alice), sheet.state.value.list)
        assertNull(sheet.state.value.failure)
    }

    @Test
    fun retryAfterDismiss_doesNotReopenTheSheet() = runTest {
        val sheet = ReactorsSheet(this)
        var calls = 0
        sheet.show(emptyMap(), {}) { calls++; throw NetworkException(RuntimeException("offline")) }
        advanceUntilIdle()
        sheet.dismiss()

        sheet.retry()
        advanceUntilIdle()

        assertNull(sheet.state.value.list)
        assertEquals(1, calls)
    }
}
