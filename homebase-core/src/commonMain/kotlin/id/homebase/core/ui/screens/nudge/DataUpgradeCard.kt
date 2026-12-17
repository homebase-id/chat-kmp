package id.homebase.core.ui.screens.nudge

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Upgrade
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.pending_upgrade_card_action
import id.homebase.resources.pending_upgrade_card_body
import id.homebase.resources.pending_upgrade_card_later
import id.homebase.resources.pending_upgrade_card_title
import org.jetbrains.compose.resources.stringResource

@Composable
fun DataUpgradeCard(upgradeUrl: String?, enabled: Boolean, onLater: () -> Unit, modifier: Modifier = Modifier) {
    val uriHandler = getUriHandler()
    FloatingNudge(visible = enabled && upgradeUrl != null, modifier = modifier) {
        FloatingNudgeCard(
            icon = Icons.Outlined.Upgrade,
            title = stringResource(MR.string.pending_upgrade_card_title),
            body = stringResource(MR.string.pending_upgrade_card_body),
            action = stringResource(MR.string.pending_upgrade_card_action),
            later = stringResource(MR.string.pending_upgrade_card_later),
            onAction = { upgradeUrl?.let(uriHandler::openUrl) },
            onLater = onLater,
        )
    }
}
