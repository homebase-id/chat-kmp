package id.homebase.core.ui.screens.email

import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailboxMode
import id.homebase.api.sync.FirstSync
import id.homebase.core.ui.screens.email.model.EmailCredential
import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import id.homebase.api.youauth.PermissionCheckResult
import kotlin.uuid.Uuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

class SetupStepSourceTest {

    private fun status(mailbox: Boolean) = MailAppStatus(
        tenantMailEnabled = true,
        driveProvisioned = true,
        mailboxProvisioned = mailbox,
        mode = MailboxMode.Encrypted,
    )

    // Unconfined, like Dispatchers.Main.immediate: a resume from another coroutine on the same
    // thread runs the resumed one inside an event loop that queues every other resumption.
    @Test
    fun currentStepSeesAStatusWrittenByACoroutineResumedOnTheSameDispatcher() = runTest {
        val scope = CoroutineScope(UnconfinedTestDispatcher(testScheduler))
        val uiState = MutableStateFlow(EmailUiState(driveActivated = true, serverStatus = status(mailbox = false)))
        val source = SetupStepSource(scope, uiState, MutableStateFlow(PermissionCheckResult.AllGranted), MutableStateFlow(emptyList()), MutableStateFlow(FirstSync.Ended))
        scope.launch { source.setup.collect { } }
        assertEquals(EmailSetupStep.NeedsMailbox, source.setup.value.step)

        val response = CompletableDeferred<MailAppStatus>()
        val observed = CompletableDeferred<Pair<EmailSetupStep, EmailSetupStep>>()
        scope.launch {
            val fresh = response.await()
            uiState.update { it.copy(serverStatus = fresh) }
            observed.complete(source.setup.value.step to source.current())
        }
        scope.launch { response.complete(status(mailbox = true)) }

        val (flowValue, current) = observed.await()
        assertEquals(EmailSetupStep.NeedsKey, current)
        // What the advance check used to read: still the step that just completed.
        assertEquals(EmailSetupStep.NeedsMailbox, flowValue)
        assertEquals(EmailSetupStep.NeedsKey, source.setup.value.step)
        scope.cancel()
    }

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    @Test
    fun theEndOfTheFirstSyncComesWithTheCredentialsItBroughtEvenAheadOfTheirOwnEmission() = runTest {
        val ready = status(mailbox = true).copy(mode = MailboxMode.Standard)
        val credentials = MutableStateFlow(emptyList<EmailCredential>())
        // Read by the step, but never heard to change: the slowest their emission could be.
        val unheard = object : StateFlow<List<EmailCredential>> by credentials {
            override suspend fun collect(collector: FlowCollector<List<EmailCredential>>): Nothing {
                collector.emit(emptyList())
                awaitCancellation()
            }
        }
        val firstSync = MutableStateFlow<FirstSync>(FirstSync.Running)
        val source = SetupStepSource(
            backgroundScope, MutableStateFlow(EmailUiState(driveActivated = true, serverStatus = ready)), MutableStateFlow(PermissionCheckResult.AllGranted), unheard, firstSync,
        )
        val heard = mutableListOf<EmailSetup>()
        backgroundScope.launch { source.setup.collect { heard += it } }
        runCurrent()
        assertEquals(EmailSetup(EmailSetupStep.NeedsAppPassword, FirstSync.Running), heard.last())

        credentials.value = listOf(EmailCredential(Uuid.random(), "id", "phone", "secret", "mail@frodo.example.com", 0))
        firstSync.value = FirstSync.Ended
        runCurrent()

        assertEquals(EmailSetup(EmailSetupStep.Complete, FirstSync.Ended), heard.last())
        assertEquals(emptyList(), heard.filter { it.firstSync == FirstSync.Ended && it.step != EmailSetupStep.Complete })
    }
}
