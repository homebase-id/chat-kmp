package id.homebase.core.ui.screens.email

import id.homebase.core.ui.screens.email.setup.EmailSetupStep
import id.homebase.core.ui.screens.email.setup.resolveSetupStep
import id.homebase.api.youauth.PermissionCheckResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * The setup step, as a flow for the screen and as [current] for setup's advance check.
 *
 * The check must not read [step].value: a stateIn value is a dispatch behind its inputs whenever
 * the reader was itself resumed on the main dispatcher by another coroutine, and then the step
 * that just completed still looks current.
 */
internal class SetupStepSource(
    scope: CoroutineScope,
    private val uiState: StateFlow<EmailUiState>,
    private val grant: StateFlow<PermissionCheckResult>,
) {
    fun current(): EmailSetupStep = stepOf(uiState.value, grant.value)

    val step: StateFlow<EmailSetupStep> = combine(uiState, grant, ::stepOf)
        .stateIn(scope, SharingStarted.WhileSubscribed(5_000), EmailSetupStep.NeedsPermissions)

    private fun stepOf(state: EmailUiState, grant: PermissionCheckResult): EmailSetupStep = resolveSetupStep(
        hasPermissions = grant == PermissionCheckResult.AllGranted,
        driveActivated = state.driveActivated == true,
        status = state.serverStatus,
        credentialCount = state.credentialCount,
    )
}
