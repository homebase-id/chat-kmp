package id.homebase.api.client

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ServerReasonTest {
    private fun problem(title: String?) = ProblemDetails(title = title)

    @Test
    fun theServersTitleIsTheReason() {
        assertEquals("Folder is full", ServerException(500, null, problem("Folder is full")).serverReason())
    }

    @Test
    fun aWrappedFailureStillGivesItsReason() {
        val wrapped = IllegalStateException("upload step", ServerException(500, null, problem("Folder is full")))
        assertEquals("Folder is full", wrapped.serverReason())
    }

    @Test
    fun aRefusalsWordsAreNotQuoted() {
        assertNull(ForbiddenException(problem("bob.id isn't granted the drive Read")).serverReason())
    }

    @Test
    fun noWordsNoReason() {
        assertNull(ServerException(500, null, problem("  ")).serverReason())
        assertNull(ServerException(500, null, null).serverReason())
        assertNull(RuntimeException("connection reset").serverReason())
    }
}
