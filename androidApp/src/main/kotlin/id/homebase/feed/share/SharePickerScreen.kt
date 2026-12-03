package id.homebase.feed.share

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.fadeIn
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Redeem
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.util.truncateToCodePoints
import id.homebase.api.client.auth.synthesizeOwnerSession
import id.homebase.chat.services.convo.ConversationEnricher
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.EnrichedConversationUiModel
import id.homebase.chat.services.convo.contact.ContactService
import id.homebase.chat.services.convo.matchesShareQuery
import id.homebase.chat.services.convo.selfDisplayLabel
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.ConversationAvatar
import id.homebase.core.widget.StyledSearchTextField
import id.homebase.resources.MR
import id.homebase.resources.chat_search_placeholder
import id.homebase.resources.contactbook_self_you
import id.homebase.resources.contacts
import id.homebase.resources.conversations_selected
import id.homebase.resources.groups
import id.homebase.resources.number_of_members
import id.homebase.resources.recents
import id.homebase.resources.sending_to_conversations
import id.homebase.core.share.ShareDestination
import id.homebase.resources.share_picker_feed
import id.homebase.resources.share_picker_feed_subtitle
import id.homebase.resources.share_picker_filesync
import id.homebase.resources.share_picker_filesync_subtitle
import id.homebase.resources.share_picker_vault
import id.homebase.resources.share_picker_vault_subtitle
import id.homebase.resources.share_picker_new_moment
import id.homebase.resources.share_picker_new_moment_subtitle
import id.homebase.resources.share_picker_new_webdrop
import id.homebase.resources.share_picker_new_webdrop_subtitle
import id.homebase.resources.share_picker_next
import id.homebase.resources.share_picker_send
import id.homebase.resources.share_to
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val RECENTS_COUNT = 5
private const val COLD_TAG = "ShareCold"

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalUuidApi::class, ExperimentalFoundationApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun SharePickerScreen(
    conversationStream: ConversationStream,
    contactService: ContactService,
    ownerSessionRepository: OwnerSessionRepository,
    credentialsManager: CredentialsManager,
    sharedContent: SharedContent,
    hasFiles: Boolean,
    isSending: Boolean,
    showNewMomentOption: Boolean,
    showNewWebDropOption: Boolean,
    appTargets: List<ShareDestination>,
    onTargetSelected: (ShareTarget) -> Unit,
    onCancel: () -> Unit,
) {
    val conversationsData by conversationStream.conversations.collectAsStateWithLifecycle()
    val contactsState by contactService.contacts.collectAsStateWithLifecycle()
    val ownerSession by ownerSessionRepository.user.collectAsStateWithLifecycle()
    val credentials by credentialsManager.credentialsFlow.collectAsStateWithLifecycle()
    val searchFieldState = remember { TextFieldState() }
    var selectedIds by remember { mutableStateOf(emptySet<Uuid>()) }
    val enricher = remember { ConversationEnricher() }

    // Enrich conversations with contact names — same pattern as ConversationListViewModel.
    //
    // Prefer the fully-resolved owner session, but fall back to a minimal one
    // synthesized from the active credentials when the async profile load hasn't
    // landed yet. credentialsFlow is set synchronously at login/restore, so it
    // fills the gap before OwnerSessionRepository.load() runs.
    //
    // This matters in the share-activity cold start: conversationStream.start()
    // reads the local DB and flips dataReady=true fast, but OwnerSessionRepository
    // .load() runs last in the auth bootstrap (after connect + driveRegistry), so
    // ownerSession is null for a window — or indefinitely if connect stalls.
    // Gating on `ownerSession != null` left the conversation list empty while the
    // New Moment row (which only needs dataReady) still showed: the user could
    // share to a moment but not to a conversation.
    val effectiveSession by remember {
        derivedStateOf { synthesizeOwnerSession(ownerSession, credentials) }
    }
    val enrichedConversations by remember {
        derivedStateOf {
            val session = effectiveSession ?: return@derivedStateOf emptyList()
            val contactMap = contactsState.associateBy { it.odinId }
            conversationsData.items.map { enricher.enrich(it, contactMap, session) }
        }
    }

    val searchQuery by remember {
        derivedStateOf { searchFieldState.text.toString() }
    }
    val isSearchActive by remember {
        derivedStateOf { searchQuery.isNotBlank() }
    }

    val filteredConversations by remember {
        derivedStateOf {
            if (!isSearchActive) {
                enrichedConversations
            } else {
                enrichedConversations.filter {
                    it.matchesShareQuery(searchQuery, effectiveSession)
                }
            }
        }
    }

    val recents by remember {
        derivedStateOf {
            enrichedConversations
                .sortedByDescending { it.conversation.latestMessageTimestamp }
                .take(RECENTS_COUNT)
        }
    }

    val recentIds by remember {
        derivedStateOf { recents.map { it.conversation.id }.toSet() }
    }

    val contacts by remember {
        derivedStateOf {
            enrichedConversations
                .filter { !it.conversation.isGroupConversation && it.conversation.id !in recentIds }
                .sortedByDescending { it.conversation.latestMessageTimestamp }
                .distinctBy { it.getDisplayName().lowercase() }
                .sortedBy { it.getDisplayName().lowercase() }
        }
    }

    val groups by remember {
        derivedStateOf {
            enrichedConversations
                .filter { it.conversation.isGroupConversation && it.conversation.id !in recentIds }
                .sortedBy { it.getDisplayName().lowercase() }
        }
    }

    // Diagnostic breadcrumbs: log each gating signal as it changes so we can see
    // which dependency is missing if the picker hangs again. Cheap (one log per
    // transition, not per recomposition).
    LaunchedEffect(conversationsData.dataReady) {
        Logger.d(tag = COLD_TAG) {
            "picker: dataReady=${conversationsData.dataReady} items=${conversationsData.items.size}"
        }
    }
    LaunchedEffect(ownerSession == null) {
        Logger.d(tag = COLD_TAG) { "picker: ownerSession=${if (ownerSession == null) "null" else "loaded"}" }
    }
    LaunchedEffect(contactsState.isEmpty()) {
        Logger.d(tag = COLD_TAG) { "picker: contactsState size=${contactsState.size}" }
    }
    LaunchedEffect(enrichedConversations.size) {
        Logger.d(tag = COLD_TAG) { "picker: enrichedConversations size=${enrichedConversations.size}" }
    }

    val motion = MaterialTheme.motionScheme
    val toggleSelected: (Uuid) -> Unit = { id ->
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    val optionRowEnter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec())
    val optionRowExit = shrinkVertically(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec())
    Scaffold(
        // Edge-to-edge, so adjustResize leaves the IME to insets: without this the send bar
        // and the last search results sit behind the keyboard.
        modifier = Modifier.imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(MR.string.share_to)) },
                navigationIcon = {
                    IconButton(onClick = onCancel) {
                        Icon(Icons.Default.Close, contentDescription = "Cancel")
                    }
                },
            )
        },
        bottomBar = {
            AnimatedVisibility(
                visible = selectedIds.isNotEmpty() && !isSending,
                enter = slideInVertically(motion.defaultSpatialSpec()) { it } +
                    fadeIn(motion.defaultEffectsSpec()),
                exit = slideOutVertically(motion.fastSpatialSpec()) { it } +
                    fadeOut(motion.fastEffectsSpec()),
            ) {
                ShareSendBar(
                    count = selectedIds.size,
                    buttonText = if (hasFiles) stringResource(MR.string.share_picker_next) else stringResource(MR.string.share_picker_send),
                    onSend = { onTargetSelected(ShareTarget.Conversations(selectedIds)) },
                )
            }
        },
    ) { paddingValues ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Search bar
            StyledSearchTextField(
                textFieldState = searchFieldState,
                placeHolderText = stringResource(MR.string.chat_search_placeholder),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )

            // Shared content preview
            SharedContentPreview(
                sharedContent = sharedContent,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            HorizontalDivider()

            // "New WebDrop" and "New Moment" destinations sit above the
            // conversation list (each only when files are present and its
            // feature is activated). They are actions, not selectable checkbox
            // rows, so they dispatch immediately rather than joining the
            // multi-select set. WebDrop first: it is the newer, outward-facing
            // share (files leave the identity as a link).
            AnimatedVisibility(
                visible = showNewWebDropOption && !isSending && conversationsData.dataReady,
                enter = optionRowEnter,
                exit = optionRowExit,
            ) {
                Column {
                    NewWebDropRow(onClick = { onTargetSelected(ShareTarget.NewWebDrop) })
                    HorizontalDivider()
                }
            }
            AnimatedVisibility(
                visible = showNewMomentOption && !isSending && conversationsData.dataReady,
                enter = optionRowEnter,
                exit = optionRowExit,
            ) {
                Column {
                    NewMomentRow(onClick = { onTargetSelected(ShareTarget.NewMoment) })
                    HorizontalDivider()
                }
            }

            appTargets.forEach { destination ->
                AnimatedVisibility(
                    visible = !isSending && conversationsData.dataReady,
                    enter = optionRowEnter,
                    exit = optionRowExit,
                ) {
                    Column {
                        ShareAppRow(destination, onClick = { onTargetSelected(ShareTarget.App(destination)) })
                        HorizontalDivider()
                    }
                }
            }

            val mode = when {
                isSending -> PickerMode.Sending
                !conversationsData.dataReady -> PickerMode.Loading
                isSearchActive -> PickerMode.Search
                else -> PickerMode.Sections
            }
            AnimatedContent(
                targetState = mode,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                },
                label = "pickerMode",
            ) { target ->
                when (target) {
                    PickerMode.Sending -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(modifier = Modifier.height(16.dp))
                                Text(pluralStringResource(MR.plurals.sending_to_conversations, selectedIds.size, selectedIds.size))
                            }
                        }
                    }

                    PickerMode.Loading -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }

                    PickerMode.Search -> {
                        // The surfaced self row reads as the user ("Name (you)"), consistent with
                        // the create-conversation self-search affordance (#902).
                        val selfLabel = effectiveSession?.let {
                            stringResource(MR.string.contactbook_self_you, it.selfDisplayLabel())
                        }
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            items(
                                items = filteredConversations,
                                key = { it.conversation.id },
                            ) { enriched ->
                                ConversationPickerItem(
                                    modifier = pickerItemMotion(motion),
                                    enriched = enriched,
                                    selfLabel = selfLabel,
                                    isSelected = enriched.conversation.id in selectedIds,
                                    onClick = { toggleSelected(enriched.conversation.id) },
                                )
                            }
                        }
                    }

                    PickerMode.Sections -> {
                        LazyColumn(modifier = Modifier.fillMaxSize()) {
                            if (recents.isNotEmpty()) {
                                stickyHeader(key = "header_recents") {
                                    SectionHeader(stringResource(MR.string.recents))
                                }
                                items(
                                    items = recents,
                                    key = { "recent_${it.conversation.id}" },
                                ) { enriched ->
                                    ConversationPickerItem(
                                        modifier = pickerItemMotion(motion),
                                        enriched = enriched,
                                        isSelected = enriched.conversation.id in selectedIds,
                                        onClick = { toggleSelected(enriched.conversation.id) },
                                    )
                                }
                            }

                            if (contacts.isNotEmpty()) {
                                stickyHeader(key = "header_contacts") {
                                    SectionHeader(stringResource(MR.string.contacts))
                                }
                                items(
                                    items = contacts,
                                    key = { "contact_${it.conversation.id}" },
                                ) { enriched ->
                                    ConversationPickerItem(
                                        modifier = pickerItemMotion(motion),
                                        enriched = enriched,
                                        isSelected = enriched.conversation.id in selectedIds,
                                        onClick = { toggleSelected(enriched.conversation.id) },
                                    )
                                }
                            }

                            if (groups.isNotEmpty()) {
                                stickyHeader(key = "header_groups") {
                                    SectionHeader(stringResource(MR.string.groups))
                                }
                                items(
                                    items = groups,
                                    key = { "group_${it.conversation.id}" },
                                ) { enriched ->
                                    ConversationPickerItem(
                                        modifier = pickerItemMotion(motion),
                                        enriched = enriched,
                                        isSelected = enriched.conversation.id in selectedIds,
                                        onClick = { toggleSelected(enriched.conversation.id) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class PickerMode { Sending, Loading, Search, Sections }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun LazyItemScope.pickerItemMotion(motion: MotionScheme) = Modifier.animateItem(
    fadeInSpec = motion.defaultEffectsSpec(),
    placementSpec = motion.defaultSpatialSpec(),
    fadeOutSpec = motion.fastEffectsSpec(),
)

@Composable
private fun ShareSendBar(
    count: Int,
    buttonText: String,
    onSend: () -> Unit,
) {
    Column(modifier = Modifier.background(MaterialTheme.colorScheme.surface)) {
        HorizontalDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = pluralStringResource(MR.plurals.conversations_selected, count, count),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(onClick = onSend) {
                Text(buttonText)
            }
        }
    }
}

@Composable
private fun NewWebDropRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Redeem,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(MR.string.share_picker_new_webdrop),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(MR.string.share_picker_new_webdrop_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun ShareAppRow(destination: ShareDestination, onClick: () -> Unit) {
    val (icon, title, subtitle) = when (destination) {
        ShareDestination.Filesync -> Triple(Icons.Outlined.FolderOpen, MR.string.share_picker_filesync, MR.string.share_picker_filesync_subtitle)
        ShareDestination.Vault -> Triple(Icons.Outlined.Lock, MR.string.share_picker_vault, MR.string.share_picker_vault_subtitle)
        else -> Triple(Icons.Outlined.DynamicFeed, MR.string.share_picker_feed, MR.string.share_picker_feed_subtitle)
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(title),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NewMomentRow(onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 28.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(MaterialTheme.colorScheme.primaryContainer, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.AutoAwesome,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.size(24.dp),
            )
        }

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(MR.string.share_picker_new_moment),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text = stringResource(MR.string.share_picker_new_moment_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    )
}

@OptIn(ExperimentalSharedTransitionApi::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ConversationPickerItem(
    enriched: EnrichedConversationUiModel,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selfLabel: String? = null,
) {
    val motion = MaterialTheme.motionScheme
    val selectedBackground by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
        else Color.Transparent,
        animationSpec = motion.defaultEffectsSpec(),
        label = "selectedBackground",
    )
    val conversation = enriched.conversation
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .background(selectedBackground, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConversationAvatar(
            avatarModel = conversation.avatarModel,
            options = AvatarOptions(size = 48.dp),
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = if (conversation.isWithSelf && selfLabel != null) selfLabel else enriched.getDisplayName(),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (conversation.isGroupConversation) {
                Text(
                    text = stringResource(MR.string.number_of_members, conversation.participants.size.toString()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        AnimatedVisibility(
            visible = isSelected,
            enter = scaleIn(motion.fastSpatialSpec()) + fadeIn(motion.fastEffectsSpec()),
            exit = scaleOut(motion.fastSpatialSpec()) + fadeOut(motion.fastEffectsSpec()),
        ) {
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .background(MaterialTheme.colorScheme.primary, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun SharedContentPreview(
    sharedContent: SharedContent,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        if (sharedContent.hasText) {
            Text(
                text = sharedContent.text?.truncateToCodePoints(200) ?: "",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (sharedContent.hasFiles) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val fileCount = sharedContent.files.size
                val imageCount = sharedContent.files.count { it.mimeType.startsWith("image/") }
                val videoCount = sharedContent.files.count { it.mimeType.startsWith("video/") }
                val otherCount = fileCount - imageCount - videoCount

                val parts = mutableListOf<String>()
                if (imageCount > 0) parts.add("$imageCount image${if (imageCount > 1) "s" else ""}")
                if (videoCount > 0) parts.add("$videoCount video${if (videoCount > 1) "s" else ""}")
                if (otherCount > 0) parts.add("$otherCount file${if (otherCount > 1) "s" else ""}")

                Text(
                    text = parts.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}
