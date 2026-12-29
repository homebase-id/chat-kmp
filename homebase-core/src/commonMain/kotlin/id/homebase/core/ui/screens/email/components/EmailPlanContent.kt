package id.homebase.core.ui.screens.email.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.MailOutline
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Unsubscribe
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import id.homebase.api.client.storage.HostingProvider
import id.homebase.core.ui.screens.email.EmailLostNotice
import id.homebase.core.util.formatLongDateNoYear
import id.homebase.resources.MR
import id.homebase.resources.email_plan_address
import id.homebase.resources.email_plan_ask_host
import id.homebase.resources.email_plan_lost_ask_host
import id.homebase.resources.email_plan_lost_body
import id.homebase.resources.email_plan_lost_offer
import id.homebase.resources.email_plan_lost_title
import id.homebase.resources.email_plan_off_body
import id.homebase.resources.email_plan_off_offer
import id.homebase.resources.email_plan_off_title
import id.homebase.resources.email_plan_offer
import id.homebase.resources.email_plan_see_plans
import id.homebase.resources.email_plan_title
import id.homebase.resources.email_plan_verify
import org.jetbrains.compose.resources.stringResource

private val ContentMaxWidth = 360.dp
// Narrower than the buttons, so a line doesn't end in one word left over.
private val TextMaxWidth = 330.dp

/** In place of onboarding and setup while the plan doesn't include email: what it is, and how to get it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun EmailPlanContent(
    address: String,
    provider: HostingProvider?,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(modifier = Modifier.widthIn(max = ContentMaxWidth), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    modifier = Modifier.size(128.dp).background(colors.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.MailOutline,
                        contentDescription = null,
                        tint = colors.onPrimaryContainer,
                        modifier = Modifier.size(64.dp),
                    )
                }
                Spacer(modifier = Modifier.height(32.dp))
                Text(
                    text = stringResource(MR.string.email_plan_title),
                    style = MaterialTheme.typography.headlineMediumEmphasized,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = TextMaxWidth),
                )
                Spacer(modifier = Modifier.height(16.dp))
                AddressSentence(address, Modifier.widthIn(max = TextMaxWidth))
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = stringResource(if (provider != null) MR.string.email_plan_offer else MR.string.email_plan_ask_host),
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.widthIn(max = TextMaxWidth),
                )
                if (provider != null) {
                    Spacer(modifier = Modifier.height(40.dp))
                    Button(
                        onClick = { provider.verifyUrl?.let(onOpen) },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) {
                        Text(stringResource(MR.string.email_plan_verify), style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    TextButton(
                        onClick = { provider.upgradeUrl?.let(onOpen) },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                    ) {
                        Text(stringResource(MR.string.email_plan_see_plans), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

/** One sentence, read as one; the [address] has a line of its own and shrinks rather than breaks. */
@Composable
private fun AddressSentence(address: String, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val sentence = stringResource(MR.string.email_plan_address, address)
    Column(
        modifier = modifier.clearAndSetSemantics { text = AnnotatedString(sentence) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = sentence.substringBefore(address).trim(),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Text(
            text = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.primary, fontWeight = FontWeight.SemiBold)) { append(address) }
                append(sentence.substringAfter(address, missingDelimiterValue = ""))
            },
            autoSize = TextAutoSize.StepBased(
                minFontSize = MaterialTheme.typography.bodySmall.fontSize,
                maxFontSize = MaterialTheme.typography.titleLarge.fontSize,
            ),
            style = MaterialTheme.typography.titleLarge,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.MiddleEllipsis,
        )
    }
}

/** Above the email home of someone who lost email: what still works and until when, and how to get it back. */
@Composable
internal fun EmailPlanNotice(notice: EmailLostNotice?, provider: HostingProvider?, onOpen: (String) -> Unit) {
    val motion = MaterialTheme.motionScheme
    AnimatedContent(
        targetState = notice,
        transitionSpec = {
            fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) using
                SizeTransform { _, _ -> motion.defaultSpatialSpec() }
        },
    ) { shown ->
        if (shown != null) EmailLostCard(shown, provider, onOpen, Modifier.padding(bottom = 16.dp)) else Spacer(Modifier.fillMaxWidth())
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EmailLostCard(notice: EmailLostNotice, provider: HostingProvider?, onOpen: (String) -> Unit, modifier: Modifier) {
    val title: String
    val body: String
    val offer: String
    when (notice) {
        is EmailLostNotice.StillReceiving -> {
            title = stringResource(MR.string.email_plan_lost_title)
            body = stringResource(MR.string.email_plan_lost_body, formatLongDateNoYear(notice.until))
            offer = stringResource(if (provider != null) MR.string.email_plan_lost_offer else MR.string.email_plan_lost_ask_host)
        }
        EmailLostNotice.Off -> {
            title = stringResource(MR.string.email_plan_off_title)
            body = stringResource(MR.string.email_plan_off_body)
            offer = stringResource(if (provider != null) MR.string.email_plan_off_offer else MR.string.email_plan_ask_host)
        }
    }
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shape = MaterialTheme.shapes.medium,
    ) {
        Row(modifier = Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Icon(
                imageVector = if (notice is EmailLostNotice.StillReceiving) Icons.Outlined.Schedule else Icons.Outlined.Unsubscribe,
                contentDescription = null,
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = title, style = MaterialTheme.typography.titleMedium)
                Text(text = body, style = MaterialTheme.typography.bodyMedium)
                Text(text = offer, style = MaterialTheme.typography.bodyMedium)
                if (provider != null) {
                    // Wraps on a narrow phone.
                    FlowRow(modifier = Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { provider.verifyUrl?.let(onOpen) }) { Text(stringResource(MR.string.email_plan_verify)) }
                        TextButton(onClick = { provider.upgradeUrl?.let(onOpen) }) { Text(stringResource(MR.string.email_plan_see_plans)) }
                    }
                }
            }
        }
    }
}
