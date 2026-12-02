package id.homebase.chat.services.calling

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StartNativeTest {
    @Test
    fun aNativeErrorBecomesAnExceptionAfterItsCleanup() {
        var cleaned = false
        val failure = assertFailsWith<IllegalStateException> { startNative("camera", onFailure = { cleaned = true }) { throw Error() } }
        assertTrue(cleaned)
        assertIs<Error>(failure.cause)
        assertEquals("camera could not be started: Error", failure.message)
    }

    @Test
    fun theJvmsOwnErrorsPassThrough() {
        var cleaned = false
        assertFailsWith<OutOfMemoryError> { startNative("camera", onFailure = { cleaned = true }) { throw OutOfMemoryError() } }
        assertEquals(false, cleaned)
    }
}
