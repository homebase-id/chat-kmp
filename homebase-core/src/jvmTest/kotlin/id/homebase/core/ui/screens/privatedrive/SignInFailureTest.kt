package id.homebase.core.ui.screens.privatedrive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// An app-wide sign-in's failure: it lasts the run unless something ends it.
class SignInFailureTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val token = MutableStateFlow<String?>("first")
    private val failure = SignInFailure(token, scope)

    @AfterTest
    fun tearDown() = scope.cancel()

    @Test
    fun aSignInArrivingEndsIt() {
        failure.report(true)

        token.value = "second"

        assertFalse(failure.failed.value, "a working sign-in still showed the old failure")
    }

    @Test
    fun aSignOutKeepsIt() {
        failure.report(true)

        token.value = null

        assertTrue(failure.failed.value)
    }
}
