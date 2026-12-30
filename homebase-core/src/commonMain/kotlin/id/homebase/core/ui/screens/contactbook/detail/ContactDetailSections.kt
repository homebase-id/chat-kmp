@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.contactbook.detail

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.WavingHand
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.mohamedrejeb.richeditor.annotation.ExperimentalRichTextApi
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.material3.RichText
import id.homebase.api.client.drives.files.RichTextNode
import kotlinx.coroutines.launch
import id.homebase.chat.conversationsettings.ConversationOverview
import id.homebase.chat.conversationsettings.GroupInCommonItem
import id.homebase.chat.conversationsettings.SharedMediaItem
import id.homebase.chat.widget.MediaItem
import id.homebase.chat.widget.SharedMediaHero
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.ConversationAvatar
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.ui.screens.contactbook.CircleAccessState
import id.homebase.core.ui.screens.contactbook.components.CircleLabel
import id.homebase.core.ui.screens.contactbook.components.formatPhoneForDisplay
import id.homebase.api.client.contacts.ContactExperience
import id.homebase.api.client.contacts.ContactSocialNetwork
import id.homebase.core.ui.screens.contactbook.model.ContactBookEntry
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.circle_access_awaiting_app
import id.homebase.resources.contactbook_circle_disabled
import id.homebase.resources.circle_access_awaiting_named
import id.homebase.resources.circle_access_awaiting_unknown_circle
import id.homebase.resources.circle_access_awaiting_you
import id.homebase.resources.circle_access_incomplete
import id.homebase.resources.contact_access_revoked_body
import id.homebase.resources.contact_review_action
import id.homebase.resources.contact_review_prompt_body
import id.homebase.resources.contact_review_prompt_title
import id.homebase.resources.contact_access_revoked_title
import id.homebase.resources.circle_member_pending
import id.homebase.resources.contactbook_detail_bio
import id.homebase.resources.contactbook_detail_social
import id.homebase.resources.contactbook_detail_circles
import id.homebase.resources.edit
import id.homebase.resources.contactbook_detail_circles_connect
import id.homebase.resources.contactbook_detail_circles_empty
import id.homebase.resources.contactbook_detail_contact_details
import id.homebase.resources.contactbook_detail_experience
import id.homebase.resources.contactbook_detail_location
import id.homebase.resources.contactbook_detail_name
import id.homebase.resources.contactbook_detail_override_none
import id.homebase.resources.contactbook_detail_override_synced
import id.homebase.resources.contactbook_edit_birthday
import id.homebase.resources.contactbook_edit_organization
import id.homebase.resources.contactbook_edit_email
import id.homebase.resources.contactbook_edit_phone
import id.homebase.resources.contactbook_detail_groups_connect
import id.homebase.resources.contactbook_detail_groups_empty
import id.homebase.resources.contactbook_detail_less
import id.homebase.resources.contactbook_detail_more
import id.homebase.resources.contactbook_detail_none
import id.homebase.resources.contactbook_detail_no_recent_media
import id.homebase.resources.contactbook_detail_recent_media
import id.homebase.resources.connections_introduced_by
import id.homebase.resources.conversation_groups_in_common
import id.homebase.resources.conversation_media_see_all
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi

/**
 * Shared-content overview for the 1:1 conversation: a recent-media strip plus a "See all" that
 * reaches the full shared-content screen (media, files, audio, dice rolls, locations). "See all"
 * shows whenever there's *any* shared content — not just media — so non-media items are reachable
 * even when there's nothing to strip. The empty state shows only when there's truly nothing.
 */
@Composable
fun RecentMediaSection(
    overview: ConversationOverview?,
    hero: SharedMediaHero,
    onMediaClick: (SharedMediaItem) -> Unit,
    onSeeAll: () -> Unit,
) {
    val media = overview?.media.orEmpty()
    val hasAnything = overview != null && (
        overview.media.isNotEmpty() || overview.files.isNotEmpty() ||
            overview.audio.isNotEmpty() || overview.diceRolls.isNotEmpty() ||
            overview.locations.isNotEmpty()
        )

    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(MR.string.contactbook_detail_recent_media),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        if (hasAnything) {
            TextButton(onClick = onSeeAll) {
                Text(stringResource(MR.string.conversation_media_see_all))
            }
        }
    }
    when {
        media.isNotEmpty() -> LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(media.take(50), key = { "${it.fileId}_${it.payload.key}" }) { item ->
                SharedMediaThumb(item, size = 84.dp, hero = hero) { onMediaClick(item) }
            }
        }
        // Has non-media shared content but no media to strip: "See all" above leads to it.
        hasAnything -> Unit
        else -> Text(
            text = stringResource(MR.string.contactbook_detail_no_recent_media),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/**
 * "Groups in common" list. Always shows the header; falls back to an empty state, or a
 * "must be connected" hint when [isConnected] is false and there's nothing to show.
 */
@Composable
fun GroupsInCommonSection(
    groups: List<GroupInCommonItem>,
    isConnected: Boolean,
    onOpenGroup: (kotlin.uuid.Uuid) -> Unit,
) {
    Spacer(modifier = Modifier.height(20.dp))
    Text(
        text = stringResource(MR.string.conversation_groups_in_common),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
    Spacer(modifier = Modifier.height(8.dp))
    when {
        groups.isNotEmpty() -> groups.forEach { group ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenGroup(group.conversationId) }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ConversationAvatar(avatarModel = group.avatarModel, options = AvatarOptions(size = 40.dp))
                Spacer(modifier = Modifier.width(12.dp))
                Text(text = group.name, style = MaterialTheme.typography.bodyLarge)
            }
        }

        !isConnected -> SectionHint(stringResource(MR.string.contactbook_detail_groups_connect))
        else -> SectionHint(stringResource(MR.string.contactbook_detail_groups_empty))
    }
}

/**
 * User-defined circles this contact belongs to (real or pending), as tappable chips — tap opens
 * the circle-detail dialog. Always shows the header; falls back to an empty state, or a "must be
 * connected" hint when [isConnected] is false.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CirclesSection(
    circles: List<ContactCircleUi>,
    isConnected: Boolean,
    onCircleClicked: (String) -> Unit,
    /** Null while the contact's access can't be changed from here. */
    onEdit: (() -> Unit)? = null,
) {
    Spacer(modifier = Modifier.height(20.dp))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(MR.string.contactbook_detail_circles),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.weight(1f),
        )
        if (onEdit != null) TextButton(onClick = onEdit) { Text(stringResource(MR.string.edit)) }
    }
    Spacer(modifier = Modifier.height(8.dp))
    when {
        circles.isNotEmpty() -> FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            circles.forEach { circle ->
                CircleChip(circle, onClick = { onCircleClicked(circle.id) })
            }
        }

        !isConnected -> SectionHint(stringResource(MR.string.contactbook_detail_circles_connect))
        else -> SectionHint(stringResource(MR.string.contactbook_detail_circles_empty))
    }
}

/**
 * Prompt for a connection the owner has never reviewed. Sits with the revoked banner at the top
 * of the tab: both qualify everything below them, and both are states the rest of the screen
 * gives no sign of.
 */
@Composable
fun NeedsReviewBanner(onReview: () -> Unit) {
    Spacer(modifier = Modifier.height(12.dp))
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        // The button sits under the copy rather than beside it: as a trailing item it squeezed
        // the body text into a narrow ragged column, and the two competed for the same row.
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.WavingHand, contentDescription = null)
                Text(
                    text = stringResource(MR.string.contact_review_prompt_title),
                    style = MaterialTheme.typography.titleSmall,
                )
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = stringResource(MR.string.contact_review_prompt_body),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(modifier = Modifier.height(16.dp))
            Button(onClick = onReview, modifier = Modifier.align(Alignment.End)) {
                Text(stringResource(MR.string.contact_review_action))
            }
        }
    }
    Spacer(modifier = Modifier.height(20.dp))
}

/**
 * Shown when the contact's access has been revoked wholesale. Nothing else on the screen reveals
 * it — they are still connected, still listed in circles — so without this the screen states
 * access the contact does not have.
 */
@Composable
fun AccessRevokedBanner() {
    Spacer(modifier = Modifier.height(12.dp))
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Outlined.Block, contentDescription = null)
            Column {
                Text(
                    text = stringResource(MR.string.contact_access_revoked_title),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = stringResource(MR.string.contact_access_revoked_body),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
    Spacer(modifier = Modifier.height(20.dp))
}

/** Tappable pill showing a circle name, with a "Pending" mark when this contact's grant on it
 *  is still a sealed deposit rather than a real membership. */
@Composable
private fun CircleChip(circle: ContactCircleUi, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.clickable(onClick = onClick),
    ) {
        Row(
            // A fixed height, because an emoji glyph is taller than a line of text: without it
            // the chips that have one stand proud of the ones that don't, and nothing in a row
            // of pills lines up.
            modifier = Modifier
                .heightIn(min = 32.dp)
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            CircleLabel(
                emoji = circle.emoji,
                name = circle.name.ifBlank {
                    stringResource(MR.string.circle_access_awaiting_unknown_circle)
                },
                style = MaterialTheme.typography.labelLarge,
            )
            // A bare name claims access the contact may not have. Active needs no mark; the two
            // states that overstate the grant do.
            val mark = when {
                circle.disabled -> stringResource(MR.string.contactbook_circle_disabled)

                circle.pending || circle.accessState == CircleAccessState.Pending ->
                    stringResource(MR.string.circle_member_pending)

                // Name who has to act. "Waiting" alone was the best we could do before the
                // server carried names, and it left the owner with nothing to chase.
                circle.accessState == CircleAccessState.AwaitingApp -> when {
                    circle.awaitsOwner -> stringResource(MR.string.circle_access_awaiting_you)
                    // Not "Moments · Waiting on Moments" — when the app shares the circle's
                    // name, repeating it says nothing.
                    circle.awaitingAppName != null &&
                        !circle.awaitingAppName.equals(circle.name, ignoreCase = true) ->
                        stringResource(MR.string.circle_access_awaiting_named, circle.awaitingAppName)

                    else -> stringResource(MR.string.circle_access_awaiting_app)
                }

                circle.accessState == CircleAccessState.Incomplete ->
                    stringResource(MR.string.circle_access_incomplete)

                else -> null
            }
            if (mark != null) {
                Text(
                    text = mark,
                    style = MaterialTheme.typography.labelMedium,
                    color = HomebaseTheme.extendedColors.warning,
                )
            }
        }
    }
}

/**
 * Friendly, centered empty state for a whole tab that currently has nothing to show. Tabs are
 * always present, so this explains why one is blank rather than leaving an empty pane.
 */
@Composable
fun TabEmptyMessage(text: String) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

/** "Introduced by X" line shown above the contact details, when the connection originated
 *  from an introduction. */
@Composable
fun IntroducedBySection(introducedByName: String) {
    Text(
        text = stringResource(MR.string.connections_introduced_by, introducedByName),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
    Spacer(modifier = Modifier.height(12.dp))
}

/** Muted single-line hint used by sections for their empty / not-connected states. */
@Composable
private fun SectionHint(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
    )
}

/**
 * Contact fields, visible without entering edit mode. Shows the first couple of
 * present fields and tucks the rest behind a "More" toggle.
 */
@Composable
fun ContactFieldsSection(
    entry: ContactBookEntry,
    expanded: Boolean,
    onToggleMore: () -> Unit,
) {
    Text(
        text = stringResource(MR.string.contactbook_detail_contact_details),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )

    // Labels resolved here (stringResource can't be called inside the buildList builder).
    val lblName = stringResource(MR.string.contactbook_detail_name)
    val lblPhone = stringResource(MR.string.contactbook_edit_phone)
    val lblEmail = stringResource(MR.string.contactbook_edit_email)
    val lblLocation = stringResource(MR.string.contactbook_detail_location)
    val lblBirthday = stringResource(MR.string.contactbook_edit_birthday)
    val lblOrganization = stringResource(MR.string.contactbook_edit_organization)

    // Each field carries its synced original ([DetailFieldRow.synced]) when the user has overridden
    // it, so a small peek icon can reveal "their profile says …". The full name comes first so an
    // identity contact shows its real details; the rest tuck behind "More". The Homebase ID isn't
    // repeated here — it's already shown under the name in the header.
    val o = entry.syncedOverlay
    val syncedLocation = o?.let { ov ->
        if (ov.city != null || ov.country != null) {
            listOfNotNull(ov.city?.ifBlank { null }, ov.country?.ifBlank { null }).joinToString(", ")
        } else {
            null
        }
    }
    // First and last name on one line.
    val fullName = listOfNotNull(
        entry.givenName?.ifBlank { null },
        entry.surname?.ifBlank { null },
    ).joinToString(" ").ifBlank { null }
    // Synced "their profile says …" original, only when given/surname was overridden; the
    // non-overridden part falls back to the entry's own value so the peek shows the whole name.
    val syncedName = if (o?.givenName != null || o?.surname != null) {
        listOfNotNull(
            (o.givenName ?: entry.givenName)?.ifBlank { null },
            (o.surname ?: entry.surname)?.ifBlank { null },
        ).joinToString(" ").ifBlank { null }
    } else {
        null
    }
    val fields = buildList {
        fullName?.let { add(DetailFieldRow(Icons.Outlined.Person, lblName, it, syncedName)) }
        // Phones are stored E.164; format them country-aware for display ("+1 (415) 555-0123").
        entry.phone?.takeIf { it.isNotBlank() }?.let {
            add(DetailFieldRow(Icons.Outlined.Call, lblPhone, formatPhoneForDisplay(it), o?.phone?.let(::formatPhoneForDisplay)))
        }
        // App-local additional phones (no synced counterpart) render as plain extra rows.
        entry.additionalPhones.filter { it.isNotBlank() }
            .forEach { add(DetailFieldRow(Icons.Outlined.Call, lblPhone, formatPhoneForDisplay(it), null)) }
        entry.email?.takeIf { it.isNotBlank() }
            ?.let { add(DetailFieldRow(Icons.Outlined.Email, lblEmail, it, o?.email)) }
        entry.additionalEmails.filter { it.isNotBlank() }
            .forEach { add(DetailFieldRow(Icons.Outlined.Email, lblEmail, it, null)) }
        entry.location?.takeIf { it.isNotBlank() }?.let {
            // Prefer the address's own label ("Home" / "Work") over the generic "Location".
            val addressLabel = entry.locationLabel?.takeIf { l -> l.isNotBlank() } ?: lblLocation
            add(DetailFieldRow(Icons.Outlined.LocationOn, addressLabel, it, syncedLocation))
        }
        entry.birthday?.takeIf { it.isNotBlank() }
            ?.let { add(DetailFieldRow(Icons.Outlined.Cake, lblBirthday, it, o?.birthday)) }
        // App-local like the additional rows: ContactContent has no organization leaf, so there is
        // no synced counterpart to compare against.
        entry.organization?.takeIf { it.isNotBlank() }
            ?.let { add(DetailFieldRow(Icons.Outlined.Business, lblOrganization, it, null)) }
    }
    if (fields.isEmpty()) {
        Text(
            text = stringResource(MR.string.contactbook_detail_none),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        )
        return
    }

    val visible = if (expanded) fields else fields.take(2)
    Column(modifier = Modifier.animateContentSize(MaterialTheme.motionScheme.defaultSpatialSpec())) {
        visible.forEach { DetailField(it.icon, it.label, it.value, it.synced) }
    }

    if (fields.size > 2) {
        TextButton(
            onClick = onToggleMore,
            modifier = Modifier.padding(start = 8.dp),
        ) {
            Text(
                stringResource(
                    if (expanded) MR.string.contactbook_detail_less
                    else MR.string.contactbook_detail_more
                )
            )
        }
    }
}

/** Short free-text bio/tagline, in its own section. Renders nothing when the contact has none. */
@Composable
fun BioSection(shortBio: String?) {
    val bio = shortBio?.takeIf { it.isNotBlank() } ?: return
    Spacer(modifier = Modifier.height(20.dp))
    Text(
        text = stringResource(MR.string.contactbook_detail_bio),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
    Spacer(modifier = Modifier.height(8.dp))
    Text(
        text = bio,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
}

/**
 * The synced "Experience" attribute (from the contact's `ext_data` payload): an optional image, a
 * short title, the Plate/Slate.js `full_bio` rendered as real rich text, and a link. Renders
 * nothing when absent.
 */
@OptIn(ExperimentalRichTextApi::class)
@Composable
fun ExperienceSection(experience: ContactExperience?, image: ByteArray?) {
    val exp = experience ?: return
    val title = exp.title?.takeIf { it.isNotBlank() }
    val bio = exp.fullBio?.takeIf { it.isNotEmpty() }
    val link = exp.link?.takeIf { it.isNotBlank() }
    if (title == null && bio == null && link == null && image == null) return

    Spacer(modifier = Modifier.height(20.dp))
    Text(
        text = stringResource(MR.string.contactbook_detail_experience),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        image?.let {
            AsyncImage(
                model = it,
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 200.dp)
                    .clip(RoundedCornerShape(12.dp)),
            )
        }
        title?.let {
            Text(text = it, style = MaterialTheme.typography.titleSmall)
        }
        bio?.let { nodes ->
            val html = remember(nodes) { nodes.toExperienceHtml() }
            val state = remember(html) {
                RichTextState().apply {
                    config.listIndent = 12
                    setHtml(html)
                }
            }
            RichText(
                state = state,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        link?.let {
            val uriHandler = getUriHandler()
            val url = if (it.contains("://")) it else "https://$it"
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.clickable { uriHandler.openUrl(url) },
            )
        }
    }
}

/** Convert a Plate/Slate.js node tree to the small HTML subset [RichTextState.setHtml] renders. */
private fun List<RichTextNode>.toExperienceHtml(): String =
    joinToString("") { it.toExperienceHtml() }

private fun RichTextNode.toExperienceHtml(): String {
    text?.let { return escapeExperienceHtml(it) }
    val inner = children?.joinToString("") { it.toExperienceHtml() }
        ?: value?.let { escapeExperienceHtml(it) }
        ?: ""
    return when (type) {
        "ul" -> "<ul>$inner</ul>"
        "ol" -> "<ol>$inner</ol>"
        "li" -> "<li>$inner</li>"
        "h1" -> "<h1>$inner</h1>"
        "h2" -> "<h2>$inner</h2>"
        "h3" -> "<h3>$inner</h3>"
        "blockquote" -> "<blockquote>$inner</blockquote>"
        // Slate "a" links carry no href in this data, so render their text inline rather than as a
        // dead link; the contact's experience_link is shown as a real link separately.
        "a", null -> inner
        else -> "<p>$inner</p>"
    }
}

private fun escapeExperienceHtml(s: String): String =
    s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * The contact's social/gaming handles (resolved to known networks), in its own section. Each row
 * shows the network name over the bare handle. Renders nothing when there are none.
 */
@Composable
fun SocialSection(handles: List<Pair<ContactSocialNetwork, String>>) {
    if (handles.isEmpty()) return
    Spacer(modifier = Modifier.height(20.dp))
    Text(
        text = stringResource(MR.string.contactbook_detail_social),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    )
    handles.forEach { (network, handle) ->
        ListItem(
            leadingContent = { Icon(Icons.Outlined.AlternateEmail, contentDescription = null) },
            overlineContent = { Text(network.label) },
        ) { Text(handle) }
    }
}

@Composable
private fun SharedMediaThumb(item: SharedMediaItem, size: Dp, hero: SharedMediaHero, onClick: () -> Unit) {
    hero.Tile(item, Modifier.size(size)) { sharedTransitionScope, animatedVisibilityScope ->
        MediaItem(
            payload = item.payload,
            fileId = item.fileId,
            driveId = chatTargetDrive.alias,
            previewThumbnail = item.previewThumbnail,
            keyHeader = item.keyHeader,
            isSticker = item.isSticker,
            modifier = Modifier.fillMaxSize(),
            shape = RoundedCornerShape(12.dp),
            onClick = onClick,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
        )
    }
}

/** One contact-detail row. [synced] is non-null when the user overrode this field — it holds the
 *  synced (peer-profile) original, surfaced behind a peek icon. */
private data class DetailFieldRow(
    val icon: ImageVector,
    val label: String,
    val value: String,
    val synced: String?,
)

@Composable
private fun DetailField(icon: ImageVector, label: String, value: String?, synced: String?) {
    if (value.isNullOrBlank()) return
    ListItem(
        leadingContent = { Icon(icon, contentDescription = null) },
        overlineContent = { Text(label) },
        trailingContent = synced?.let { { SyncedValuePeek(it) } },
    ) {
        // Wrap the value so it can be long-pressed/drag-selected and copied (phone, email,
        // address, …). Per-row scope keeps selection inside one value at a time.
        SelectionContainer { Text(value) }
    }
}

/**
 * A small icon beside an overridden field that reveals the synced (peer-profile) value on hover
 * (desktop) or tap (touch). The value is the user's; this is just the "their profile says …" peek.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SyncedValuePeek(syncedValue: String) {
    val shown = syncedValue.ifBlank { stringResource(MR.string.contactbook_detail_override_none) }
    val label = stringResource(MR.string.contactbook_detail_override_synced, shown)
    val tooltipState = rememberTooltipState(isPersistent = false)
    val scope = rememberCoroutineScope()
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(
            TooltipAnchorPosition.Above,
        ),
        tooltip = { PlainTooltip { Text(label) } },
        state = tooltipState,
    ) {
        IconButton(onClick = { scope.launch { tooltipState.show() } }) {
            Icon(
                Icons.Outlined.Sync,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

