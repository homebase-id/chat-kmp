package id.homebase.core.ui.screens.filesync

import id.homebase.core.contacts.LocalPeopleNames
import id.homebase.core.contacts.PeopleNames
import id.homebase.core.widget.ScrollbarLazyColumn
import id.homebase.resources.filesync_sharing_turning_on
import id.homebase.core.widget.BusyIcon
import id.homebase.core.widget.BusyLabel
import id.homebase.core.widget.ConfirmDialog
import androidx.compose.material3.ButtonDefaults
import id.homebase.resources.filesync_share_changing
import id.homebase.resources.filesync_sharing_opening
import id.homebase.resources.filesync_sharing_page_not_opened
import id.homebase.resources.filesync_share_sending
import id.homebase.api.util.truncateToCodePoints
import id.homebase.chat.fileshare.FileShareDescriptor
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.UploadFile
import io.github.vinceglb.filekit.dialogs.FileKitMode
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import id.homebase.resources.filesync_replace
import id.homebase.resources.filesync_upload
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.common.OdinId
import id.homebase.core.contacts.ConnectionService
import id.homebase.common.util.formatBytes
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.util.formatMediumDate
import id.homebase.core.widget.AdaptiveSheet
import id.homebase.core.widget.MinimalSearchTextField
import id.homebase.core.widget.SettingsRow
import id.homebase.core.widget.SettingsRowAction
import id.homebase.resources.MR
import id.homebase.resources.filesync_download
import id.homebase.resources.cancel
import id.homebase.resources.filesync_access_edit
import id.homebase.resources.filesync_access_view
import id.homebase.resources.filesync_change_expiry
import id.homebase.resources.filesync_expires_in_days
import id.homebase.resources.filesync_expires_never
import id.homebase.resources.filesync_expires_on
import id.homebase.resources.filesync_expires_within_day
import id.homebase.resources.filesync_expiry_day
import id.homebase.resources.filesync_expiry_month
import id.homebase.resources.filesync_expiry_never
import id.homebase.resources.filesync_expiry_title
import id.homebase.resources.filesync_expiry_week
import id.homebase.resources.filesync_expiry_year
import id.homebase.resources.filesync_group_edit_members
import id.homebase.resources.filesync_group_members_body
import id.homebase.resources.filesync_group_members_title
import id.homebase.resources.filesync_group_name
import id.homebase.resources.filesync_group_new_instead
import id.homebase.resources.filesync_group_same_people
import id.homebase.resources.filesync_share_access_edit
import id.homebase.resources.filesync_share_access_view
import id.homebase.resources.filesync_share_groups
import id.homebase.resources.filesync_share_no_people
import id.homebase.resources.filesync_share_note
import id.homebase.resources.filesync_share_people
import id.homebase.resources.filesync_share_person
import id.homebase.resources.filesync_share_search
import id.homebase.resources.filesync_share_send
import id.homebase.resources.filesync_share_with
import id.homebase.resources.filesync_shared_by_none
import id.homebase.resources.filesync_shared_files_failed
import id.homebase.resources.filesync_shared_with
import id.homebase.resources.filesync_shared_with_me
import id.homebase.resources.filesync_sync_sharer
import id.homebase.resources.filesync_sync_sharer_hint
import id.homebase.resources.filesync_share_grant
import id.homebase.resources.filesync_share_options_failed
import id.homebase.resources.filesync_share_options_retry
import id.homebase.resources.filesync_share_needs_permission
import id.homebase.resources.filesync_shared_with_failed
import id.homebase.resources.filesync_shared_with_none
import id.homebase.resources.filesync_sharing_body
import id.homebase.resources.filesync_sharing_title
import id.homebase.resources.filesync_sharing_turn_on
import id.homebase.resources.filesync_stop_all
import id.homebase.resources.filesync_stop_all_body
import id.homebase.resources.filesync_stop_all_body_groups
import id.homebase.resources.filesync_stop_all_body_person
import id.homebase.resources.filesync_stop_all_busy
import id.homebase.resources.filesync_stop_all_title
import id.homebase.resources.filesync_unshare
import id.homebase.resources.filesync_view_close
import id.homebase.resources.filesync_view_from_body
import id.homebase.resources.filesync_view_from_title
import id.homebase.resources.filesync_view_to_body
import id.homebase.resources.filesync_view_to_none
import id.homebase.resources.filesync_view_to_title
import id.homebase.resources.filesync_you_shared_with
import id.homebase.resources.menu_back
import id.homebase.resources.save
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

private val FilesyncAccess.choice: StringResource
    get() = when (this) {
        FilesyncAccess.View -> MR.string.filesync_share_access_view
        FilesyncAccess.Edit -> MR.string.filesync_share_access_edit
    }

private val FilesyncAccess.label: StringResource
    get() = when (this) {
        FilesyncAccess.View -> MR.string.filesync_access_view
        FilesyncAccess.Edit -> MR.string.filesync_access_edit
    }

private val FilesyncExpiry.choice: StringResource
    get() = when (this) {
        FilesyncExpiry.Day -> MR.string.filesync_expiry_day
        FilesyncExpiry.Week -> MR.string.filesync_expiry_week
        FilesyncExpiry.Month -> MR.string.filesync_expiry_month
        FilesyncExpiry.Year -> MR.string.filesync_expiry_year
        FilesyncExpiry.Never -> MR.string.filesync_expiry_never
    }

@Composable
private fun expiryText(expiresAt: Long?): String {
    expiresAt ?: return stringResource(MR.string.filesync_expires_never)
    val days = ((expiresAt - Clock.System.now().toEpochMilliseconds()) / 1.days.inWholeMilliseconds).toInt()
    return when {
        days < 1 -> stringResource(MR.string.filesync_expires_within_day)
        days <= 60 -> pluralStringResource(MR.plurals.filesync_expires_in_days, days, days)
        else -> stringResource(MR.string.filesync_expires_on, formatMediumDate(Instant.fromEpochMilliseconds(expiresAt)))
    }
}

internal const val FILESYNC_SHARE_SEND_TAG = "filesyncShareSend"
internal const val FILESYNC_STOP_ALL_TAG = "filesyncStopAll"
internal const val FILESYNC_TURN_ON_SHARING_TAG = "filesyncTurnOnSharing"
internal const val FILESYNC_PAGE_NOT_OPENED_TAG = "filesyncPageNotOpened"
internal const val FILESYNC_GROUP_SAVE_TAG = "filesyncGroupSave"
internal const val FILESYNC_SHARED_WITH_FAILED_TAG = "filesyncSharedWithFailed"

/** Whom to share the files with, and how; first asks to turn sharing on when it's off. */
@Composable
internal fun FilesyncShareWithSheet(sharing: FilesyncSharingState, snackbarHostState: SnackbarHostState, onTurnOn: () -> Unit, onAction: (FilesyncUiAction) -> Unit) {
    AdaptiveSheet(onDismiss = { onAction(FilesyncUiAction.DismissShareWith) }, dismissible = !sharing.sending, expandFully = true, maxWidth = 420.dp) {
        Box {
            Column(modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (sharing.on) {
                    PersonPicker(sharing, onTurnOn, onAction)
                } else {
                    TurnOnSharing(sharing, onTurnOn, onAction)
                }
            }
            // The screen's own messages: its host is under the sheet, where a failed share's reason can't be seen.
            SnackbarHost(snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
private fun TurnOnSharing(sharing: FilesyncSharingState, onTurnOn: () -> Unit, onAction: (FilesyncUiAction) -> Unit) {
    Text(stringResource(MR.string.filesync_sharing_title), style = MaterialTheme.typography.titleMedium)
    val body = if (sharing.needsPermission) MR.string.filesync_share_needs_permission else MR.string.filesync_sharing_body
    Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (sharing.pageFailed) PageNotOpened()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = { onAction(FilesyncUiAction.DismissShareWith) }) { Text(stringResource(MR.string.cancel)) }
        // Clickable again while waiting: a page left unfinished sends nothing back.
        Button(onClick = onTurnOn, modifier = Modifier.testTag(FILESYNC_TURN_ON_SHARING_TAG)) {
            val idle = if (sharing.needsPermission) MR.string.filesync_share_grant else MR.string.filesync_sharing_turn_on
            BusyLabel(sharing.turningOn, idle, MR.string.filesync_sharing_turning_on)
        }
    }
}

@Composable
private fun PageNotOpened() {
    Text(
        stringResource(MR.string.filesync_sharing_page_not_opened),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.testTag(FILESYNC_PAGE_NOT_OPENED_TAG),
    )
}

@Composable
private fun ColumnScope.PersonPicker(sharing: FilesyncSharingState, onTurnOn: () -> Unit, onAction: (FilesyncUiAction) -> Unit) {
    val search = rememberTextFieldState()
    var chosenGroup by rememberSaveable { mutableStateOf<String?>(null) }
    var chosenPeople by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var groupName by rememberSaveable { mutableStateOf("") }
    var newGroupInstead by rememberSaveable { mutableStateOf(false) }
    var access by rememberSaveable { mutableStateOf(FilesyncAccess.View) }
    var expiry by rememberSaveable { mutableStateOf(FilesyncExpiry.Default) }
    var note by rememberSaveable { mutableStateOf("") }
    val query = search.text.toString().trim()
    val names = LocalPeopleNames.current
    val groups = remember(sharing.recipients, query, names) {
        sharing.recipients.filterIsInstance<FilesyncAudience.Group>().filter { group ->
            query.isEmpty() || group.name.contains(query, ignoreCase = true) || group.members.any { names.matches(it, query) }
        }
    }
    val people = rememberPeople(query, names, first = sharing.recipients.filterIsInstance<FilesyncAudience.Person>().mapTo(HashSet()) { it.odinId.domainName })
    // Picking the people of a group already made shares with it, unless a new one is asked for.
    val sameGroup = remember(sharing.recipients, chosenPeople) {
        chosenPeople.toSet().takeIf { it.size > 1 }?.let { picked ->
            sharing.recipients.filterIsInstance<FilesyncAudience.Group>().firstOrNull { g -> g.members.map { it.domainName }.toSet() == picked }
        }
    }
    val audience: FilesyncAudience? = when {
        chosenGroup != null -> sharing.recipients.filterIsInstance<FilesyncAudience.Group>().firstOrNull { it.circleId.toString() == chosenGroup }
        chosenPeople.size == 1 -> FilesyncAudience.Person(OdinId(chosenPeople.single()))
        sameGroup != null && !newGroupInstead -> sameGroup
        else -> null
    }
    val makesGroup = audience == null && chosenPeople.size > 1
    val offered = sharing.offered.orEmpty()
    LaunchedEffect(offered) { if (access !in offered) offered.firstOrNull()?.let { access = it } }

    // Everything but the buttons scrolls, so a short sheet (a small window, a keyboard) never squeezes them.
    Column(
        modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(MR.string.filesync_share_with), style = MaterialTheme.typography.titleMedium)
        MinimalSearchTextField(textFieldState = search, placeHolderText = stringResource(MR.string.filesync_share_search), modifier = Modifier.fillMaxWidth())
        if (groups.isEmpty() && people.isEmpty()) {
            Text(stringResource(MR.string.filesync_share_no_people), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        ScrollbarLazyColumn(Modifier.heightIn(max = 320.dp)) {
            if (groups.isNotEmpty()) {
                item(key = "groups") { PickerHeading(MR.string.filesync_share_groups) }
                items(groups, key = { it.circleId.toString() }) { group ->
                    val selected = chosenGroup == group.circleId.toString()
                    val members = names.of(group.members)
                    ListItem(
                        supportingContent = { Text(members, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        leadingContent = { AudienceAvatar(group, 36.dp) },
                        trailingContent = { RadioButton(selected = selected, onClick = null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.selectable(selected = selected, enabled = !sharing.sending, role = Role.RadioButton) {
                            chosenGroup = group.circleId.toString()
                            chosenPeople = emptyList()
                        },
                    ) { Text(group.name) }
                }
            }
            if (people.isNotEmpty()) {
                item(key = "people") { PickerHeading(MR.string.filesync_share_people) }
                items(people, key = { it.domainName }) { person ->
                    val checked = person.domainName in chosenPeople
                    PersonCheckRow(person, names[person], checked, enabled = !sharing.sending) {
                        chosenGroup = null
                        newGroupInstead = false
                        chosenPeople = if (checked) chosenPeople - person.domainName else chosenPeople + person.domainName
                    }
                }
            }
        }
        if (sameGroup != null && !newGroupInstead) {
            Text(stringResource(MR.string.filesync_group_same_people, sameGroup.name), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { newGroupInstead = true }, enabled = !sharing.sending) { Text(stringResource(MR.string.filesync_group_new_instead)) }
        }
        if (makesGroup) {
            OutlinedTextField(
                value = groupName,
                onValueChange = { groupName = it },
                label = { Text(stringResource(MR.string.filesync_group_name)) },
                enabled = !sharing.sending,
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        when {
            sharing.offerFailed -> {
                Text(stringResource(MR.string.filesync_share_options_failed), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = onTurnOn) {
                    BusyLabel(sharing.turningOn, MR.string.filesync_share_options_retry, MR.string.filesync_sharing_turning_on)
                }
            }
            sharing.offered == null -> CircularProgressIndicator(modifier = Modifier.size(24.dp))
            sharing.offered.isEmpty() -> {
                Text(stringResource(MR.string.filesync_share_needs_permission), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                if (sharing.pageFailed) PageNotOpened()
                // Clickable again while waiting, as turning on is.
                TextButton(onClick = onTurnOn) {
                    BusyLabel(sharing.turningOn, MR.string.filesync_share_grant, MR.string.filesync_sharing_opening)
                }
            }
        }
        offered.forEach { option ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().selectable(selected = access == option, enabled = !sharing.sending, role = Role.RadioButton) { access = option },
            ) {
                RadioButton(selected = access == option, onClick = null)
                Text(stringResource(option.choice), modifier = Modifier.padding(start = 8.dp))
            }
        }
        Text(stringResource(MR.string.filesync_expiry_title), style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilesyncExpiry.entries.forEach { option ->
                FilterChip(selected = expiry == option, onClick = { expiry = option }, enabled = !sharing.sending, label = { Text(stringResource(option.choice)) })
            }
        }
        OutlinedTextField(
            value = note,
            // The chat message carries no more.
            onValueChange = { note = it.truncateToCodePoints(FileShareDescriptor.MAX_NOTE_CODEPOINTS) },
            label = { Text(stringResource(MR.string.filesync_share_note)) },
            enabled = !sharing.sending,
            maxLines = 4,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
        TextButton(onClick = { onAction(FilesyncUiAction.DismissShareWith) }, enabled = !sharing.sending) { Text(stringResource(MR.string.cancel)) }
        Button(
            modifier = Modifier.testTag(FILESYNC_SHARE_SEND_TAG),
            enabled = (audience != null || (makesGroup && groupName.isNotBlank())) && access in offered && !sharing.sending && (audience == null || audience.id != sharing.stoppingAll),
            onClick = {
                when {
                    audience != null -> onAction(FilesyncUiAction.ShareWith(audience, access, expiry, note))
                    makesGroup -> onAction(FilesyncUiAction.ShareWithNewGroup(groupName.trim(), chosenPeople.map(::OdinId), access, expiry, note))
                }
            },
        ) {
            BusyLabel(sharing.sending, MR.string.filesync_share_send, MR.string.filesync_share_sending)
        }
    }
}

/** The info pane's "Shared with": the people the file is shared with, each with a way to stop. */
@Composable
internal fun FilesyncSharedWithSection(node: FilesyncNode, sharing: FilesyncSharingState, onAction: (FilesyncUiAction) -> Unit) {
    val names = LocalPeopleNames.current
    LaunchedEffect(node.nodeId) { onAction(FilesyncUiAction.ShowSharedWith(node.nodeId)) }
    val shown = sharing.sharedWith?.takeIf { it.nodeId == node.nodeId }
    val recipients = shown?.recipients
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(MR.string.filesync_shared_with), style = MaterialTheme.typography.titleSmall)
        when {
            !sharing.on -> Unit
            shown?.failed == true -> Text(
                stringResource(MR.string.filesync_shared_with_failed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag(FILESYNC_SHARED_WITH_FAILED_TAG),
            )
            recipients == null -> CircularProgressIndicator(modifier = Modifier.size(24.dp))
            recipients.isEmpty() -> Text(
                stringResource(MR.string.filesync_shared_with_none),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> remember(recipients, names) { recipients.sortedWith(compareBy(names.audienceOrder) { it.audience }) }.forEach { recipient ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AudienceAvatar(recipient.audience, 32.dp)
                    Column(modifier = Modifier.weight(1f)) {
                        Text(names[recipient.audience], style = MaterialTheme.typography.bodyMedium)
                        val terms = listOf(stringResource(recipient.access.label), expiryText(recipient.expiresAt)).joinToString(" · ")
                        Text(
                            terms,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    UnshareButton(names[recipient.audience], busy = (node.nodeId to recipient.audience.id) in sharing.working) {
                        onAction(FilesyncUiAction.Unshare(node, recipient.audience))
                    }
                }
            }
        }
        TextButton(onClick = { onAction(FilesyncUiAction.ShareWithConnection(listOf(node))) }) {
            Icon(Icons.Outlined.PersonAdd, contentDescription = null, modifier = Modifier.size(18.dp))
            Text(stringResource(MR.string.filesync_share_person), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

/** Below the root's own nodes: the people who share files with this identity, each opened like a folder. */
internal fun LazyListScope.sharerRows(sharers: List<OdinId>, names: PeopleNames, onAction: (FilesyncUiAction) -> Unit) {
    if (sharers.isEmpty()) return
    item(key = "sharers") {
        Column {
            HorizontalDivider(modifier = Modifier.padding(top = 12.dp, start = 16.dp, end = 16.dp))
            Text(
                stringResource(MR.string.filesync_shared_with_me),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp),
            )
        }
    }
    items(sharers, key = { "sharer:${it.domainName}" }) { sharer ->
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { onAction(FilesyncUiAction.OpenSharer(sharer)) }
                .padding(horizontal = 16.dp),
        ) {
            IdentityAvatar(sharer, AvatarOptions(size = FilesyncTileSize))
            Text(names[sharer], style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun SharerSyncSwitch(sharer: OdinId, name: String, synced: Boolean, onAction: (FilesyncUiAction) -> Unit, modifier: Modifier = Modifier) {
    SettingsRow(
        icon = Icons.Outlined.Computer,
        title = stringResource(MR.string.filesync_sync_sharer),
        // The folder on computers is named after the Homebase ID, not the contact name.
        supportingText = stringResource(MR.string.filesync_sync_sharer_hint, name, sharer.domainName),
        action = SettingsRowAction.Toggle(synced) { onAction(FilesyncUiAction.SetSharerSync(sharer, it)) },
        containerColor = Color.Transparent,
        modifier = modifier,
    )
}

@Composable
private fun PickerHeading(text: StringResource) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
    )
}

/** A person's avatar, or for a group a round tile with the groups icon. */
@Composable
internal fun AudienceAvatar(audience: FilesyncAudience, size: Dp) {
    when (audience) {
        is FilesyncAudience.Person -> IdentityAvatar(audience.odinId, AvatarOptions(size = size))
        is FilesyncAudience.Group -> Surface(shape = CircleShape, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.size(size)) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Outlined.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.size(size * 0.6f))
            }
        }
    }
}

/** The wide sidebar's "Shared with": each group and person this identity shares files with; one shows those files. */
@Composable
internal fun ColumnScope.FilesyncRecipientsSidebar(sharing: FilesyncSharingState, onAction: (FilesyncUiAction) -> Unit) {
    if (sharing.sharedWithNow.isEmpty()) return
    val names = LocalPeopleNames.current
    HorizontalDivider(modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp))
    Text(
        text = stringResource(MR.string.filesync_you_shared_with),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 16.dp, bottom = 6.dp),
    )
    val sorted = remember(sharing.sharedWithNow, names) {
        sharing.sharedWithNow.sortedWith(names.audienceOrder)
    }
    sorted.forEach { recipient ->
        NavigationDrawerItem(
            label = { Text(names[recipient], maxLines = 1, overflow = TextOverflow.Ellipsis) },
            icon = { AudienceAvatar(recipient, 24.dp) },
            selected = sharing.recipient == recipient,
            onClick = { onAction(FilesyncUiAction.OpenRecipient(recipient)) },
            modifier = Modifier.height(40.dp),
        )
    }
}

/** The wide browser's centre while a person is picked in the sidebar: their files shared with this identity, or the reverse. */
@Composable
internal fun FilesyncShareView(
    sharing: FilesyncSharingState,
    transfer: FilesyncTransfer?,
    uploads: List<FilesyncUpload>,
    onAction: (FilesyncUiAction) -> Unit,
) {
    val shown = sharing.sharer?.let { FilesyncAudience.Person(it) } ?: sharing.recipient ?: return
    val names = LocalPeopleNames.current
    val incoming = sharing.sharer != null
    val shownName = names[shown]
    val writes = rememberSharedWrites(onAction)
    var editingMembers by rememberSaveable { mutableStateOf(false) }
    var askStopAll by rememberSaveable { mutableStateOf(false) }
    val stopping = sharing.stoppingAll == shown.id
    if (askStopAll) {
        // A person stays in their groups: what those are given isn't ended here, and the list of them may not be read yet.
        val person = shown as? FilesyncAudience.Person
        val groups = person?.let { sharing.sharedWithNow.filterIsInstance<FilesyncAudience.Group>().filter { g -> it.odinId in g.members }.joinToString { g -> g.name } }.orEmpty()
        ConfirmDialog(
            title = stringResource(MR.string.filesync_stop_all_title, shownName),
            text = when {
                person == null -> stringResource(MR.string.filesync_stop_all_body, shownName)
                groups.isEmpty() -> stringResource(MR.string.filesync_stop_all_body_person, shownName)
                else -> stringResource(MR.string.filesync_stop_all_body_groups, shownName, groups)
            },
            confirmLabel = stringResource(MR.string.filesync_stop_all),
            destructive = true,
            onConfirm = {
                askStopAll = false
                onAction(FilesyncUiAction.StopSharingAll)
            },
            onDismiss = { askStopAll = false },
        )
    }
    if (editingMembers && shown is FilesyncAudience.Group) {
        GroupMembersSheet(shown, onDismiss = { editingMembers = false }) { members ->
            editingMembers = false
            onAction(FilesyncUiAction.SetGroupMembers(shown, members))
        }
    }
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.padding(16.dp)) {
                AudienceAvatar(shown, 40.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        stringResource(if (incoming) MR.string.filesync_view_from_title else MR.string.filesync_view_to_title, shownName),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        stringResource(if (incoming) MR.string.filesync_view_from_body else MR.string.filesync_view_to_body),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    if (!incoming && shown is FilesyncAudience.Group) {
                        Text(names.of(shown.members), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (!incoming) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (shown is FilesyncAudience.Group) {
                                TextButton(onClick = { editingMembers = true }, enabled = !stopping) { Text(stringResource(MR.string.filesync_group_edit_members)) }
                            }
                            TextButton(
                                onClick = { askStopAll = true },
                                // Not while a share is being written or another stop runs: that write could land after this one.
                                enabled = sharing.stoppingAll == null && !sharing.sending && sharing.working.none { it.second == shown.id },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                modifier = Modifier.testTag(FILESYNC_STOP_ALL_TAG),
                            ) { BusyLabel(stopping, MR.string.filesync_stop_all, MR.string.filesync_stop_all_busy) }
                        }
                    }
                }
                if (incoming && sharing.canAddHere) FilesyncUploadButton(writes.pickToAdd)
                TextButton(onClick = { onAction(FilesyncUiAction.CloseShareView) }) { Text(stringResource(MR.string.filesync_view_close)) }
            }
        }
        // Below the card, not on it: the row's surface roles don't sit on secondaryContainer.
        sharing.syncSwitchFor?.let { SharerSyncSwitch(it, names[it], it in sharing.syncedSharers, onAction, modifier = Modifier.padding(horizontal = 8.dp)) }
        if (incoming) {
            IncomingFiles(sharing, transfer, uploads, writes, onAction, gutter = 16.dp, listModifier = Modifier.fillMaxSize().padding(horizontal = 8.dp))
        } else SharedFilesBody(sharing.recipientFilesFailed, sharing.recipientFiles?.size, MR.string.filesync_view_to_none) {
            ScrollbarLazyColumn(Modifier.fillMaxSize().padding(horizontal = 8.dp)) {
                items(sharing.recipientFiles.orEmpty(), key = { it.node.nodeId }) { share ->
                    FilesyncNodeRow(
                        node = share.node,
                        details = listOf(stringResource(share.access.label), expiryText(share.expiresAt), share.node.sharedDetails())
                            .filter { it.isNotEmpty() }.joinToString(" · "),
                        trailing = {
                            val busy = stopping || (share.node.nodeId to shown.id) in sharing.working
                            ExpiryMenu(enabled = !busy, onPick = { onAction(FilesyncUiAction.ChangeExpiry(share.node.nodeId, it)) })
                            UnshareButton(shownName, busy) { onAction(FilesyncUiAction.StopSharing(share.node.nodeId)) }
                        },
                    )
                }
            }
        }
    }
}

/** Connected people whose name or Homebase ID has [query], and [extra] who may no longer be connected; those in [first] first, then by name. */
@Composable
private fun rememberPeople(query: String, names: PeopleNames, first: Set<String>, extra: List<OdinId> = emptyList()): List<OdinId> {
    val connectionService: ConnectionService = koinInject()
    val connections by connectionService.connections.collectAsStateWithLifecycle()
    return remember(connections, query, names, first, extra) {
        (connections.map.values.filter { it.status == ConnectionStatus.Connected }.map { it.odinId } + extra).distinct()
            .filter { names.matches(it, query) }
            .sortedWith(compareBy<OdinId> { it.domainName !in first }.then(names.personOrder))
    }
}

@Composable
private fun PersonCheckRow(person: OdinId, name: String, checked: Boolean, enabled: Boolean = true, onToggle: () -> Unit) {
    ListItem(
        leadingContent = { IdentityAvatar(person, AvatarOptions(size = 36.dp)) },
        trailingContent = { Checkbox(checked = checked, onCheckedChange = null) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.toggleable(value = checked, enabled = enabled, role = Role.Checkbox) { onToggle() },
        // The ID under a name, as Contacts shows it: two contacts can share a name.
        supportingContent = if (!name.equals(person.domainName, ignoreCase = true)) ({ Text(person.domainName) }) else null,
    ) { Text(name) }
}

// A shared list's failure, loading and empty states; [list] once there is something to show.
@Composable
private fun SharedFilesBody(failed: Boolean, count: Int?, empty: StringResource, list: @Composable () -> Unit) {
    when {
        failed -> Text(
            stringResource(MR.string.filesync_shared_files_failed),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 24.dp),
        )
        count == null -> CircularProgressIndicator(modifier = Modifier.padding(horizontal = 24.dp).size(24.dp))
        count == 0 -> Text(stringResource(empty), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 24.dp))
        else -> list()
    }
}

/** Picks [group]'s members from the connections, the ones in it now first; at least one stays. */
@Composable
internal fun GroupMembersSheet(group: FilesyncAudience.Group, onDismiss: () -> Unit, onSave: (List<OdinId>) -> Unit) {
    val search = rememberTextFieldState()
    var chosen by rememberSaveable { mutableStateOf(group.members.map { it.domainName }) }
    val names = LocalPeopleNames.current
    val people = rememberPeople(search.text.toString().trim(), names, first = group.members.mapTo(HashSet()) { it.domainName }, extra = group.members)
    AdaptiveSheet(onDismiss = onDismiss, expandFully = true, maxWidth = 420.dp) {
        Column(modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Everything but the buttons scrolls, so a short sheet (a small window, a keyboard) never squeezes them.
            Column(
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(stringResource(MR.string.filesync_group_members_title, group.name), style = MaterialTheme.typography.titleMedium)
                Text(stringResource(MR.string.filesync_group_members_body, group.name), style = MaterialTheme.typography.bodyMedium)
                MinimalSearchTextField(textFieldState = search, placeHolderText = stringResource(MR.string.filesync_share_search), modifier = Modifier.fillMaxWidth())
                ScrollbarLazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(people, key = { it.domainName }) { person ->
                        val checked = person.domainName in chosen
                        PersonCheckRow(person, names[person], checked) { chosen = if (checked) chosen - person.domainName else chosen + person.domainName }
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onDismiss) { Text(stringResource(MR.string.cancel)) }
                Button(
                    modifier = Modifier.testTag(FILESYNC_GROUP_SAVE_TAG),
                    enabled = chosen.isNotEmpty() && chosen.toSet() != group.members.mapTo(HashSet()) { it.domainName },
                    onClick = { onSave(chosen.map(::OdinId)) },
                ) { Text(stringResource(MR.string.save)) }
            }
        }
    }
}

// A shared folder opens in place; a shared file saves.
@Composable
private fun IncomingRow(
    node: FilesyncNode,
    path: List<FilesyncCrumb>,
    transfer: FilesyncTransfer?,
    onAction: (FilesyncUiAction) -> Unit,
    onReplace: ((FilesyncNode) -> Unit)? = null,
) {
    if (node.isFolder) {
        FilesyncNodeRow(
            node = node,
            details = "",
            modifier = Modifier.clickable(role = Role.Button) { onAction(FilesyncUiAction.OpenSharedFolder(path + FilesyncCrumb(node.nodeId, node.name))) },
        )
        return
    }
    FilesyncNodeRow(
        node = node,
        details = node.sharedDetails(),
        trailing = {
            if (onReplace != null) {
                IconButton(onClick = { onReplace(node) }) {
                    Icon(Icons.Outlined.UploadFile, contentDescription = stringResource(MR.string.filesync_replace, node.name))
                }
            }
            TransferButton(
                progress = transfer.progressOf(node.nodeId),
                icon = Icons.Outlined.Download,
                label = MR.string.filesync_download,
                onClick = { onAction(FilesyncUiAction.SaveShared(node)) },
                onCancel = { onAction(FilesyncUiAction.CancelTransfer) },
            )
        },
    )
}

/** What the sharer shows, below any of this identity's files on their way there. */
@Composable
private fun IncomingFiles(
    sharing: FilesyncSharingState,
    transfer: FilesyncTransfer?,
    uploads: List<FilesyncUpload>,
    writes: SharedWrites,
    onAction: (FilesyncUiAction) -> Unit,
    gutter: Dp,
    listModifier: Modifier,
) {
    if (uploads.isNotEmpty()) UploadStrip(uploads, onAction, Modifier.padding(horizontal = gutter).padding(bottom = 8.dp))
    if (sharing.sharerPath.any { it.notOnComputers }) NotOnComputersBanner()
    SharedFilesBody(sharing.sharedFilesFailed, sharing.sharedFiles?.size, MR.string.filesync_shared_by_none) {
        ScrollbarLazyColumn(listModifier) {
            items(sharing.sharedFiles.orEmpty(), key = { it.nodeId }) { node ->
                IncomingRow(node, sharing.sharerPath, transfer, onAction, onReplace = writes.pickToReplace.takeIf { node.nodeId in sharing.editableIds })
            }
        }
    }
}

/** The pickers for adding files to the sharer's folder shown and replacing one of theirs. */
private class SharedWrites(val pickToAdd: () -> Unit, val pickToReplace: (FilesyncNode) -> Unit)

@Composable
private fun rememberSharedWrites(onAction: (FilesyncUiAction) -> Unit): SharedWrites {
    val add = rememberFilePickerLauncher(type = FileKitType.File(), mode = FileKitMode.Multiple()) { files ->
        if (!files.isNullOrEmpty()) onAction(FilesyncUiAction.AddToShared(files))
    }
    var replacing by remember { mutableStateOf<FilesyncNode?>(null) }
    val replace = rememberFilePickerLauncher(type = FileKitType.File(), mode = FileKitMode.Single) { file ->
        val node = replacing
        replacing = null
        if (file != null && node != null) onAction(FilesyncUiAction.ReplaceShared(node, file))
    }
    return remember(add, replace) {
        SharedWrites(pickToAdd = { add.launch() }, pickToReplace = { node ->
            replacing = node
            replace.launch()
        })
    }
}

@Composable
internal fun FilesyncUploadButton(onClick: () -> Unit) {
    Button(onClick = onClick) {
        Icon(Icons.Outlined.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(MR.string.filesync_upload))
    }
}

@Composable
private fun ExpiryMenu(enabled: Boolean, onPick: (FilesyncExpiry) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, enabled = enabled) {
            Icon(Icons.Outlined.Schedule, contentDescription = stringResource(MR.string.filesync_change_expiry))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            FilesyncExpiry.entries.forEach { option ->
                DropdownMenuItem(text = { Text(stringResource(option.choice)) }, onClick = {
                    open = false
                    onPick(option)
                })
            }
        }
    }
}

@Composable
private fun FilesyncNode.sharedDetails(): String =
    listOfNotNull(sizeBytes?.let { formatBytes(it) }, modifiedMs?.let { formatDayTime(it) }).joinToString(" · ")

/** What [FilesyncSharingState.sharer] shares with this identity, each file to save. */
@Composable
internal fun FilesyncSharedFilesSheet(
    sharing: FilesyncSharingState,
    transfer: FilesyncTransfer?,
    uploads: List<FilesyncUpload>,
    onAction: (FilesyncUiAction) -> Unit,
) {
    val sharer = sharing.sharer ?: return
    val sharerName = LocalPeopleNames.current[sharer]
    val writes = rememberSharedWrites(onAction)
    AdaptiveSheet(onDismiss = { onAction(FilesyncUiAction.CloseShareView) }, maxWidth = 520.dp) {
        Column(modifier = Modifier.padding(bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = if (isDialog) 0.dp else 12.dp, bottom = 12.dp)) {
                val path = sharing.sharerPath
                if (path.isNotEmpty()) {
                    IconButton(onClick = { onAction(FilesyncUiAction.OpenSharedFolder(path.dropLast(1))) }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(MR.string.menu_back))
                    }
                }
                IdentityAvatar(sharer, AvatarOptions(size = 36.dp))
                Text(path.lastOrNull()?.name ?: sharerName, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                if (sharing.canAddHere) FilesyncUploadButton(writes.pickToAdd)
            }
            sharing.syncSwitchFor?.let { SharerSyncSwitch(it, sharerName, it in sharing.syncedSharers, onAction, modifier = Modifier.padding(horizontal = 8.dp)) }
            IncomingFiles(sharing, transfer, uploads, writes, onAction, gutter = 24.dp, listModifier = Modifier.heightIn(max = 480.dp))
        }
    }
}

@Composable
private fun UnshareButton(audience: String, busy: Boolean, onClick: () -> Unit) {
    IconButton(onClick = onClick, enabled = !busy) {
        if (busy) BusyIcon(MR.string.filesync_share_changing)
        else Icon(Icons.Outlined.Close, contentDescription = stringResource(MR.string.filesync_unshare, audience))
    }
}
