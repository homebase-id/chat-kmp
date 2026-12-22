package id.homebase.core.ui.screens.email.mode

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.KeyOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.PhonelinkLock
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.mail.MailAppStatus
import id.homebase.api.client.mail.MailboxMode
import id.homebase.core.ui.screens.settings.AppsContentMaxWidth
import id.homebase.core.widget.SettingsTopBar
import id.homebase.resources.MR
import id.homebase.resources.email_mode_acknowledge
import id.homebase.resources.email_mode_confirm_to_encrypted
import id.homebase.resources.email_mode_confirm_to_standard
import id.homebase.resources.email_mode_failed
import id.homebase.resources.email_mode_load_failed
import id.homebase.resources.email_mode_row_title
import id.homebase.resources.email_mode_switch_to_encrypted_title
import id.homebase.resources.email_mode_switch_to_standard_title
import id.homebase.resources.email_mode_switching
import id.homebase.resources.email_mode_to_encrypted_apps
import id.homebase.resources.email_mode_to_encrypted_existing
import id.homebase.resources.email_mode_to_encrypted_future
import id.homebase.resources.email_mode_to_encrypted_key
import id.homebase.resources.email_mode_to_encrypted_shared
import id.homebase.resources.email_mode_to_standard_back
import id.homebase.resources.email_mode_to_standard_existing
import id.homebase.resources.email_mode_to_standard_future
import id.homebase.resources.email_mode_to_standard_key
import id.homebase.resources.email_mode_to_standard_readers
import id.homebase.resources.email_mode_type_address
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource

@Composable
fun EmailModeSwitchScreen(
    viewModel: EmailModeSwitchViewModel,
    status: MailAppStatus?,
    onBackClick: () -> Unit,
    onSwitched: () -> Unit,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            when (event) {
                EmailModeSwitchUiEvent.Switched -> onSwitched()
                is EmailModeSwitchUiEvent.Failed ->
                    snackbarHostState.showSnackbar(getString(MR.string.email_mode_failed, event.reason))
            }
        }
    }

    EmailModeSwitchUi(
        target = status?.takeIf { it.mailboxProvisioned }?.effectiveMode?.let {
            if (it == MailboxMode.Encrypted) MailboxMode.Standard else MailboxMode.Encrypted
        },
        address = status?.primaryEmailAddress.orEmpty(),
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onAction = viewModel::onAction,
        onBackClick = onBackClick,
    )
}

@Composable
fun EmailModeSwitchUi(
    target: MailboxMode?,
    address: String,
    uiState: EmailModeSwitchUiState,
    snackbarHostState: SnackbarHostState,
    onAction: (EmailModeSwitchUiAction) -> Unit,
    onBackClick: () -> Unit,
) {
    Scaffold(
        topBar = { SettingsTopBar(title = stringResource(MR.string.email_mode_row_title), onBack = onBackClick) },
        bottomBar = {
            if (target != null) ConfirmBar(target = target, address = address, uiState = uiState, onAction = onAction)
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding),
        ) {
            if (target == null) {
                Text(
                    text = stringResource(MR.string.email_mode_load_failed),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.align(Alignment.Center).padding(24.dp),
                )
            } else {
                SwitchForm(target = target, address = address, uiState = uiState, onAction = onAction)
            }
        }
    }
}

private class Direction(
    val title: StringResource,
    val summary: StringResource,
    val icon: ImageVector,
    val confirm: StringResource,
    val consequences: List<Pair<ImageVector, StringResource>>,
)

private val ToEncrypted = Direction(
    title = MR.string.email_mode_switch_to_encrypted_title,
    summary = MR.string.email_mode_to_encrypted_future,
    icon = Icons.Outlined.Lock,
    confirm = MR.string.email_mode_confirm_to_encrypted,
    consequences = listOf(
        Icons.Outlined.PhonelinkLock to MR.string.email_mode_to_encrypted_apps,
        Icons.Outlined.Group to MR.string.email_mode_to_encrypted_shared,
        Icons.Outlined.Key to MR.string.email_mode_to_encrypted_key,
        Icons.Outlined.History to MR.string.email_mode_to_encrypted_existing,
    ),
)

private val ToStandard = Direction(
    title = MR.string.email_mode_switch_to_standard_title,
    summary = MR.string.email_mode_to_standard_future,
    icon = Icons.Outlined.LockOpen,
    confirm = MR.string.email_mode_confirm_to_standard,
    consequences = listOf(
        Icons.Outlined.Visibility to MR.string.email_mode_to_standard_readers,
        Icons.Outlined.History to MR.string.email_mode_to_standard_existing,
        Icons.Outlined.KeyOff to MR.string.email_mode_to_standard_key,
        Icons.Outlined.SwapHoriz to MR.string.email_mode_to_standard_back,
    ),
)

private fun MailboxMode.direction(): Direction = when (this) {
    MailboxMode.Standard -> ToStandard
    MailboxMode.Encrypted -> ToEncrypted
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SwitchForm(
    target: MailboxMode,
    address: String,
    uiState: EmailModeSwitchUiState,
    onAction: (EmailModeSwitchUiAction) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val direction = target.direction()
    val risky = target == MailboxMode.Standard
    val enabled = !uiState.busy

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(modifier = Modifier.widthIn(max = AppsContentMaxWidth).fillMaxWidth()) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(72.dp)
                    .background(
                        if (risky) colors.errorContainer else colors.primaryContainer,
                        MaterialShapes.Cookie9Sided.toShape(),
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = direction.icon,
                    contentDescription = null,
                    tint = if (risky) colors.onErrorContainer else colors.onPrimaryContainer,
                    modifier = Modifier.size(36.dp),
                )
            }
            Spacer(modifier = Modifier.height(20.dp))
            Text(
                text = stringResource(direction.title),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(direction.summary),
                style = MaterialTheme.typography.bodyLarge,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            Spacer(modifier = Modifier.height(24.dp))

            Card(
                shape = MaterialTheme.shapes.large,
                colors = CardDefaults.cardColors(
                    containerColor = if (risky) colors.errorContainer else colors.surfaceContainer,
                    contentColor = if (risky) colors.onErrorContainer else colors.onSurface,
                ),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                ) {
                    direction.consequences.forEach { (icon, text) ->
                        Consequence(icon = icon, text = text, iconTint = if (risky) LocalContentColor.current else colors.primary)
                    }
                }
            }
            Spacer(modifier = Modifier.height(16.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .toggleable(
                        value = uiState.acknowledged,
                        enabled = enabled,
                        role = Role.Checkbox,
                        onValueChange = { onAction(EmailModeSwitchUiAction.AcknowledgedChanged(it)) },
                    )
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(checked = uiState.acknowledged, onCheckedChange = null, enabled = enabled)
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = stringResource(MR.string.email_mode_acknowledge),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))

            OutlinedTextField(
                value = uiState.typedAddress,
                onValueChange = { onAction(EmailModeSwitchUiAction.TypedAddressChanged(it)) },
                label = { Text(stringResource(MR.string.email_mode_type_address)) },
                supportingText = { Text(address) },
                singleLine = true,
                enabled = enabled,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Email,
                    capitalization = KeyboardCapitalization.None,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun Consequence(icon: ImageVector, text: StringResource, iconTint: Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(imageVector = icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(24.dp))
        Text(text = stringResource(text), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConfirmBar(
    target: MailboxMode,
    address: String,
    uiState: EmailModeSwitchUiState,
    onAction: (EmailModeSwitchUiAction) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.surface) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Button(
                onClick = { onAction(EmailModeSwitchUiAction.ConfirmClicked(target)) },
                enabled = !uiState.busy && canConfirmModeSwitch(uiState.acknowledged, uiState.typedAddress, address),
                shapes = ButtonDefaults.shapes(),
                colors = if (target == MailboxMode.Standard) {
                    ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
                } else {
                    ButtonDefaults.buttonColors()
                },
                contentPadding = ButtonDefaults.contentPaddingFor(ButtonDefaults.MediumContainerHeight),
                modifier = Modifier
                    .widthIn(max = AppsContentMaxWidth)
                    .fillMaxWidth()
                    .heightIn(min = ButtonDefaults.MediumContainerHeight),
            ) {
                val textStyle = ButtonDefaults.textStyleFor(ButtonDefaults.MediumContainerHeight)
                if (uiState.busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = LocalContentColor.current,
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(stringResource(MR.string.email_mode_switching), style = textStyle)
                } else {
                    Text(stringResource(target.direction().confirm), style = textStyle)
                }
            }
        }
    }
}
