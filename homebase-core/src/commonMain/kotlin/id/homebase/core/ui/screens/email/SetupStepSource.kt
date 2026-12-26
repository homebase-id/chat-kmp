package id.homebase.core.ui.screens.email

import id.homebase.api.sync.FirstSync
import id.homebase.core.ui.screens.email.model.EmailCredential
import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import id.homebase.core.ui.screens.email.setup.resolveSetupStep
import id.homebase.api.youauth.PermissionCheckResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/** [step], and whether it's known yet: until the first sync has ended, what was done elsewhere may still be on its way. */
data class EmailSetup(val step: EmailSetupStep, val firstSync: FirstSync)

/**
 * The setup step, as a flow for the screen and as [current] for setup's advance check.
 *
 * The check must not read [setup].value: a stateIn value is a dispatch behind its inputs whenever
 * the reader was itself resumed on the main dispatcher by another coroutine, and then the step
 * that just completed still looks current.
 */
internal class SetupStepSource(
    scope: CoroutineScope,
    private val uiState: StateFlow<EmailUiState>,
    private val grant: StateFlow<PermissionCheckResult>,
    // Credential files on the drive: the last setup step's signal.
    private val credentials: StateFlow<List<EmailCredential>>,
    firstSync: StateFlow<FirstSync>,
) {
    fun current(): EmailSetupStep = stepOf(uiState.value, grant.value)

    val setup: StateFlow<EmailSetup> = combine(uiState, grant, credentials, firstSync) { state, grant, _, sync -> EmailSetup(stepOf(state, grant), sync) }
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), EmailSetup(EmailSetupStep.NeedsPermissions, firstSync.value))

    private fun stepOf(state: EmailUiState, grant: PermissionCheckResult): EmailSetupStep = resolveSetupStep(
        hasPermissions = grant == PermissionCheckResult.AllGranted,
        driveActivated = state.driveActivated == true,
        status = state.serverStatus,
        // As they are now: they're read before the first sync's end is heard, which may reach the combine ahead of them.
        credentialCount = credentials.value.size,
    )
}
