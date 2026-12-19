package id.homebase.core.ui.screens.moments

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class InitialMomentTest {

    private val a = Uuid.random()
    private val b = Uuid.random()
    private val c = Uuid.random()

    @Test
    fun opensTheTopmostOfTheRunThatIsInTheStream() {
        assertEquals(InitialMoment.Open(c), initialMoment(listOf(a, b, c), listOf(c, b), isLoading = false, loadFailed = false))
        assertEquals(InitialMoment.Open(b), initialMoment(listOf(a, b), listOf(c, b, a), isLoading = false, loadFailed = false))
    }

    @Test
    fun waitsWhileLoading_afterAFailedRead_andOnAnEmptyStream() {
        assertEquals(InitialMoment.Wait, initialMoment(listOf(a), listOf(a), isLoading = true, loadFailed = false))
        assertEquals(InitialMoment.Wait, initialMoment(listOf(a), emptyList(), isLoading = false, loadFailed = true))
        assertEquals(InitialMoment.Wait, initialMoment(listOf(a), emptyList(), isLoading = false, loadFailed = false))
    }

    @Test
    fun missingWhenNoneOfTheRunIsInALoadedStream() {
        assertEquals(InitialMoment.Missing, initialMoment(listOf(a, b), listOf(c), isLoading = false, loadFailed = false))
    }

    @Test
    fun nothingAskedNothingOpened() {
        assertEquals(InitialMoment.None, initialMoment(emptyList(), listOf(c), isLoading = false, loadFailed = false))
    }
}
