package id.homebase.core.ui.screens.nudge

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Security
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import id.homebase.core.security.SecurityHint
import id.homebase.core.ui.screens.security.text
import id.homebase.core.util.isCompactHeight
import id.homebase.resources.MR
import id.homebase.resources.security_card_domain_body
import id.homebase.resources.security_card_email_body
import id.homebase.resources.security_card_friend_body
import id.homebase.resources.security_card_later
import id.homebase.resources.security_card_login_body
import id.homebase.resources.security_card_mail_body
import id.homebase.resources.security_card_review
import id.homebase.resources.security_card_unrecoverable_body
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

@Composable
fun SecurityCard(hint: SecurityHint?, onReview: (SecurityHint) -> Unit, onLater: () -> Unit, modifier: Modifier = Modifier) {
    // Keeps its text while it slides away.
    var last by remember { mutableStateOf(hint) }
    if (hint != null) last = hint
    FloatingNudge(visible = hint != null && !isCompactHeight(), modifier = modifier) {
        last?.let { shown ->
            FloatingNudgeCard(
                icon = Icons.Outlined.Security,
                title = stringResource(shown.text),
                body = shown.cardBody?.let { stringResource(it) }.orEmpty(),
                action = stringResource(MR.string.security_card_review),
                later = stringResource(MR.string.security_card_later),
                onAction = { onReview(shown) },
                onLater = onLater,
                modifier = Modifier.testTag("securityCard"),
            )
        }
    }
}

private val SecurityHint.cardBody: StringResource?
    get() = when (this) {
        SecurityHint.FriendWaiting -> MR.string.security_card_friend_body
        SecurityHint.RecoveryNeedsLogin -> MR.string.security_card_login_body
        SecurityHint.RecoveryNotPossible -> MR.string.security_card_unrecoverable_body
        SecurityHint.RecoveryEmailNotVerified -> MR.string.security_card_email_body
        SecurityHint.DomainBroken -> MR.string.security_card_domain_body
        SecurityHint.EmailBroken -> MR.string.security_card_mail_body
        // Dots only.
        SecurityHint.RecoveryNotSetUp, SecurityHint.PhraseNeverStored, SecurityHint.PasswordOld,
        SecurityHint.PhraseOld, SecurityHint.RecoveryEmailOld, SecurityHint.DnssecIncomplete,
        -> null
    }
