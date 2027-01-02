@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)

package id.homebase.core.ui.screens.contactbook.detail

import id.homebase.core.ui.screens.contactbook.contactUniqueId
import id.homebase.core.util.formatMediumDate
import id.homebase.core.widget.BusyLabel
import id.homebase.resources.contactbook_detail_following_since
import id.homebase.resources.contactbook_detail_followed_by_since
import id.homebase.core.contacts.RequestDirection
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import id.homebase.resources.contactbook_detail_you_follow
import id.homebase.resources.contactbook_detail_follows_you
import id.homebase.resources.contactbook_detail_follow_mutual
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.ScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContactEmergency
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.PersonAddAlt1
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DynamicFeed
import androidx.compose.material.icons.outlined.PersonRemove
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.WavingHand
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.Videocam
import id.homebase.resources.call_button_video
import id.homebase.resources.call_button_voice
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Tab
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.connections.ConnectionStatus
import id.homebase.api.common.OdinId
import id.homebase.chat.widget.AvatarViewerHost
import id.homebase.chat.widget.ChatMediaFullScreenHost
import id.homebase.core.config.chatTargetDrive
import id.homebase.core.connections.ConnectRequestAction
import id.homebase.core.media.subsample.SubSamplingImageSource
import id.homebase.core.connections.ConnectRequestBottomSheet
import id.homebase.core.ui.screens.contactbook.components.ChangeAccessSheet
import id.homebase.core.ui.screens.contactbook.components.joinedCircleNames
import id.homebase.core.ui.screens.contactbook.components.CircleMembersSheet
import id.homebase.core.connections.ConnectRequestViewModel
import id.homebase.core.ui.screens.contactbook.components.ContactBookAvatar
import id.homebase.core.ui.screens.contactbook.components.ContactEditSheet
import id.homebase.core.util.formatTimestamp
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.contactbook_action_blocked
import id.homebase.resources.contactbook_action_request_accepted
import id.homebase.resources.contactbook_action_request_cancelled
import id.homebase.resources.contactbook_action_request_rejected
import id.homebase.resources.contactbook_action_request_withdrawn
import id.homebase.resources.contactbook_action_sync_started
import id.homebase.resources.contactbook_action_conversation_rebuilt
import id.homebase.resources.contactbook_action_conversation_rebuild_not_needed
import id.homebase.resources.contactbook_action_conversation_rebuild_queued
import id.homebase.resources.contactbook_error_conversation_rebuild
import id.homebase.resources.contactbook_detail_rebuild_conversation
import id.homebase.resources.contactbook_action_disconnected
import id.homebase.resources.contactbook_detail_emergency_badge
import id.homebase.resources.contactbook_detail_location_data_as_of
import id.homebase.resources.contactbook_action_unblocked
import id.homebase.resources.contactbook_connected
import id.homebase.resources.contactbook_detail_about_empty
import id.homebase.resources.contactbook_detail_activity_empty
import id.homebase.resources.contactbook_detail_block
import id.homebase.resources.contactbook_detail_block_message
import id.homebase.resources.contactbook_detail_block_title
import id.homebase.resources.contactbook_detail_blocked
import id.homebase.resources.contactbook_detail_connect
import id.homebase.resources.contactbook_error_follow
import id.homebase.resources.feed_following_follow
import id.homebase.resources.feed_following_unfollow
import id.homebase.resources.contactbook_detail_delete
import id.homebase.resources.contactbook_detail_delete_message
import id.homebase.resources.contactbook_detail_delete_message_blocked
import id.homebase.resources.contactbook_detail_delete_message_connected
import id.homebase.resources.contactbook_detail_delete_title
import id.homebase.resources.contactbook_detail_disconnect
import id.homebase.resources.contactbook_detail_disconnect_message
import id.homebase.resources.contactbook_detail_disconnect_title
import id.homebase.resources.contactbook_detail_edit
import id.homebase.resources.contactbook_detail_manage
import id.homebase.resources.contactbook_detail_message
import id.homebase.resources.contactbook_detail_sync
import id.homebase.resources.contactbook_detail_tab_about
import id.homebase.resources.contactbook_detail_tab_activity
import id.homebase.resources.contactbook_detail_tab_details
import id.homebase.resources.contactbook_detail_unblock
import id.homebase.resources.contactbook_detail_remove_blocked
import id.homebase.resources.contactbook_detail_remove_blocked_message
import id.homebase.resources.contactbook_detail_remove_blocked_title
import id.homebase.resources.contactbook_action_blocked_connection_removed
import id.homebase.resources.contactbook_action_not_blocked
import id.homebase.resources.contactbook_action_disconnect_blocked
import id.homebase.resources.contactbook_detail_cancel_request
import id.homebase.resources.contactbook_detail_not_connected
import id.homebase.resources.contactbook_detail_pending
import id.homebase.resources.contactbook_detail_request_outgoing
import id.homebase.resources.contactbook_error_connection_forbidden
import id.homebase.resources.contactbook_error_delete
import id.homebase.resources.contactbook_error_delete_forbidden
import id.homebase.resources.contactbook_error_forbidden
import id.homebase.resources.chat_contact_card_partial_additions
import id.homebase.resources.contactbook_error_clear_unsupported
import id.homebase.resources.contactbook_error_photo
import id.homebase.resources.contactbook_error_save
import id.homebase.resources.menu_back
import id.homebase.core.ui.screens.contactbook.components.ReviewConnectionSheet
import id.homebase.resources.contact_review_failed
import id.homebase.resources.contact_unreview_action
import id.homebase.resources.contact_unreview_blocked
import id.homebase.resources.contact_unreview_blocked_title
import id.homebase.resources.contact_unreview_body
import id.homebase.resources.contact_unreview_confirm
import id.homebase.resources.contact_unreview_remove_and_confirm
import id.homebase.resources.contact_unreview_busy
import id.homebase.resources.contact_unreview_failed
import id.homebase.resources.contact_unreview_title
import id.homebase.resources.contact_unreview_remove_failed
import id.homebase.resources.contact_unreview_remove_failed_title
import org.jetbrains.compose.resources.StringResource
import androidx.compose.ui.graphics.vector.ImageVector
import id.homebase.resources.contactbook_detail_rebuild_conversation_hint
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

@Composable
fun ContactDetailScreen(
    viewModel: ContactDetailViewModel,
    connectRequestViewModel: ConnectRequestViewModel,
    onBack: () -> Unit,
    // Separate from onBack: fired only when the contact was actually deleted, so the
    // contact book can clear a search whose only match may just have disappeared (#876).
    onDeleted: () -> Unit = onBack,
    onOpenConversation: (Uuid) -> Unit,
    onSeeAllMedia: (conversationId: String) -> Unit,
    onOpenContact: (uniqueId: String, odinId: String?) -> Unit,
    onStartCall: ((odinId: String, video: Boolean) -> Unit)? = null,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    val errSave = stringResource(MR.string.contactbook_error_save)
    val errFollow = stringResource(MR.string.contactbook_error_follow)
    val errPhoto = stringResource(MR.string.contactbook_error_photo)
    val errClearUnsupported = stringResource(MR.string.contactbook_error_clear_unsupported)
    val errAdditionsFailed = stringResource(MR.string.chat_contact_card_partial_additions)
    val errForbidden = stringResource(MR.string.contactbook_error_forbidden)
    val errDelete = stringResource(MR.string.contactbook_error_delete)
    val errDeleteForbidden = stringResource(MR.string.contactbook_error_delete_forbidden)
    val errConnectionForbidden = stringResource(MR.string.contactbook_error_connection_forbidden)
    val msgBlocked = stringResource(MR.string.contactbook_action_blocked)
    val msgUnblocked = stringResource(MR.string.contactbook_action_unblocked)
    val msgDisconnected = stringResource(MR.string.contactbook_action_disconnected)
    val msgBlockedRemoved = stringResource(MR.string.contactbook_action_blocked_connection_removed)
    val msgNotBlocked = stringResource(MR.string.contactbook_action_not_blocked)
    val msgSyncStarted = stringResource(MR.string.contactbook_action_sync_started)
    val msgConversationRebuilt = stringResource(MR.string.contactbook_action_conversation_rebuilt)
    val msgRebuildNotNeeded = stringResource(MR.string.contactbook_action_conversation_rebuild_not_needed)
    val msgRebuildQueued = stringResource(MR.string.contactbook_action_conversation_rebuild_queued)
    val errRebuild = stringResource(MR.string.contactbook_error_conversation_rebuild)
    val msgRequestAccepted = stringResource(MR.string.contactbook_action_request_accepted)
    val msgRequestRejected = stringResource(MR.string.contactbook_action_request_rejected)
    val msgRequestCancelled = stringResource(MR.string.contactbook_action_request_cancelled)
    val msgRequestWithdrawn = stringResource(MR.string.contactbook_action_request_withdrawn)

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ContactDetailEvent.OpenConversation -> onOpenConversation(event.conversationId)
                is ContactDetailEvent.SeeAllMedia -> onSeeAllMedia(event.conversationId)
                ContactDetailEvent.Back -> onBack()
                ContactDetailEvent.ReviewCompleted -> Unit
                ContactDetailEvent.DeletedAndBack -> onDeleted()
                ContactDetailEvent.Error -> snackbarHostState.showSnackbar(errSave)
                ContactDetailEvent.FollowFailed -> snackbarHostState.showSnackbar(errFollow)
                ContactDetailEvent.Forbidden -> snackbarHostState.showSnackbar(errForbidden)
                ContactDetailEvent.DeleteError -> snackbarHostState.showSnackbar(errDelete)
                ContactDetailEvent.DeleteForbidden ->
                    snackbarHostState.showSnackbar(errDeleteForbidden)
                ContactDetailEvent.ConnectionForbidden ->
                    snackbarHostState.showSnackbar(errConnectionForbidden)
                ContactDetailEvent.PhotoError -> snackbarHostState.showSnackbar(errPhoto)
                ContactDetailEvent.ClearUnsupported ->
                    snackbarHostState.showSnackbar(errClearUnsupported)
                ContactDetailEvent.AdditionsFailed ->
                    snackbarHostState.showSnackbar(errAdditionsFailed)
                ContactDetailEvent.Blocked -> snackbarHostState.showSnackbar(msgBlocked)
                ContactDetailEvent.Unblocked -> snackbarHostState.showSnackbar(msgUnblocked)
                ContactDetailEvent.Disconnected -> snackbarHostState.showSnackbar(msgDisconnected)
                is ContactDetailEvent.DisconnectRefusedBlocked -> snackbarHostState.showSnackbar(
                    getString(MR.string.contactbook_action_disconnect_blocked, event.name),
                )
                ContactDetailEvent.BlockedConnectionRemoved ->
                    snackbarHostState.showSnackbar(msgBlockedRemoved)
                ContactDetailEvent.NotBlocked -> snackbarHostState.showSnackbar(msgNotBlocked)
                ContactDetailEvent.SyncStarted -> snackbarHostState.showSnackbar(msgSyncStarted)
                ContactDetailEvent.ConversationRebuilt -> snackbarHostState.showSnackbar(msgConversationRebuilt)
                ContactDetailEvent.ConversationRebuildNotNeeded -> snackbarHostState.showSnackbar(msgRebuildNotNeeded)
                ContactDetailEvent.ConversationRebuildQueued -> snackbarHostState.showSnackbar(msgRebuildQueued)
                ContactDetailEvent.ConversationRebuildFailed -> snackbarHostState.showSnackbar(errRebuild)
                ContactDetailEvent.RequestAccepted -> snackbarHostState.showSnackbar(msgRequestAccepted)
                ContactDetailEvent.RequestRejected -> snackbarHostState.showSnackbar(msgRequestRejected)
                ContactDetailEvent.RequestCancelled -> snackbarHostState.showSnackbar(msgRequestCancelled)
                ContactDetailEvent.RequestWithdrawn -> snackbarHostState.showSnackbar(msgRequestWithdrawn)
                is ContactDetailEvent.OpenOtherContact -> onOpenContact(event.uniqueId, event.odinId)
            }
        }
    }

    // The contact's photo opened full-screen. Kept out of [uiState.fullScreenMedia]:
    // that one is a chat attachment, this is a profile image. Null = closed.
    var fullScreenAvatar by remember { mutableStateOf<SubSamplingImageSource?>(null) }

    val entryId = uiState.entry?.uniqueId
    var detailsExpanded by rememberSaveable(entryId) { mutableStateOf(false) }
    var selectedTab by rememberSaveable(entryId) { mutableStateOf(ContactDetailTab.DETAILS) }
    val currentTab = if (selectedTab in contactDetailTabs) selectedTab else ContactDetailTab.DETAILS
    // Fresh scroll position per tab. Above the viewer host: it isn't saved, so the swap would lose it.
    val tabScroll = remember(currentTab) { ScrollState(0) }

    // The viewer replaces the screen rather than drawing inside the Scaffold's content slot: it
    // brings its own top bar, which would otherwise take the status-bar inset a second time.
    AvatarViewerHost(fullScreenAvatar, title = uiState.entry?.displayName.orEmpty(), onClose = { fullScreenAvatar = null }) { sharedTransitionScope, animatedVisibilityScope ->
        ContactDetailContent(
            uiState = uiState,
            snackbarHostState = snackbarHostState,
            onAction = viewModel::onAction,
            onAvatarClick = { fullScreenAvatar = it },
            onStartCall = onStartCall,
            onConnect = {
                uiState.entry?.odinId?.let { domain ->
                    runCatching { OdinId(domain) }.getOrNull()?.let {
                        connectRequestViewModel.onAction(
                            ConnectRequestAction.OpenDialogWithRecipient(it)
                        )
                    }
                }
            },
            currentTab = currentTab,
            onSelectTab = { selectedTab = it },
            detailsExpanded = detailsExpanded,
            onToggleDetails = { detailsExpanded = !detailsExpanded },
            tabScroll = tabScroll,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
        )
    }

    if (uiState.editOpen) {
        ContactEditSheet(
            editing = uiState.entry,
            onSave = { draft, addPhones, addEmails, photo ->
                viewModel.onAction(
                    ContactDetailAction.SaveContact(draft, addPhones, addEmails, photo),
                )
            },
            onDismiss = { viewModel.onAction(ContactDetailAction.CloseEdit) },
            odinIdLocked = uiState.isConnected,
        )
    }

    val reviewCompleted = remember(viewModel) {
        viewModel.events.filter { it == ContactDetailEvent.ReviewCompleted }.map { }
    }
    uiState.review?.let { review ->
        val entry = uiState.entry
        ReviewConnectionSheet(
            displayName = entry?.displayName.orEmpty(),
            odinId = entry?.odinId,
            avatar = entry?.let { { ContactBookAvatar(entry = it, size = 52.dp) } },
            introducedBy = review.introducedBy,
            connectedAtMs = review.connectedAtMs,
            groups = uiState.reviewCircleGroups,
            alreadyHeldCircleIds = review.alreadyHeldCircleIds,
            isSubmitting = review.isSubmitting,
            completed = reviewCompleted,
            errorText = if (review.failed) {
                stringResource(MR.string.contact_review_failed)
            } else null,
            onSubmit = { ids -> viewModel.onAction(ContactDetailAction.ReviewSubmitted(ids)) },
            onDismiss = { viewModel.onAction(ContactDetailAction.ReviewDismissed) },
        )
    }

    uiState.access?.let { access ->
        val entry = uiState.entry
        ChangeAccessSheet(
            displayName = entry?.displayName.orEmpty(),
            odinId = entry?.odinId,
            avatar = entry?.let { { ContactBookAvatar(entry = it, size = 52.dp) } },
            groups = uiState.reviewCircleGroups,
            unlistedCircles = uiState.unlistedCircles,
            connectedAtMs = uiState.connectedAtMs,
            introducedBy = uiState.introducedByName,
            state = access,
            onAction = { viewModel.onAction(ContactDetailAction.AccessChanged(it)) },
        )
    }

    uiState.circleDetail?.let { detail ->
        CircleMembersSheet(
            state = detail,
            connectionStatuses = uiState.connectionStatuses,
            onDismiss = { viewModel.onAction(ContactDetailAction.CircleDetailDismiss) },
            onMemberClick = { viewModel.onAction(ContactDetailAction.CircleMemberClicked(it)) },
            onAddMemberClick = {},
            onRemoveMemberClick = {},
            onEnabledChange = { viewModel.onAction(ContactDetailAction.CircleEnabledChanged(detail.circleId, it)) },
        )
    }

    // Connection-request dialog (sheet), opened by the "Send connection request" button.
    ConnectRequestBottomSheet(
        viewModel = connectRequestViewModel,
        snackbarHostState = snackbarHostState,
        onOpenContact = {
            val domain = it.domainName
            if (!domain.equals(uiState.entry?.odinId, ignoreCase = true)) {
                onOpenContact(contactUniqueId(domain), domain)
            }
        },
        onNavigateToConversation = onOpenConversation,
    )

    uiState.unreview?.let { unreview ->
        UnreviewDialog(
            displayName = uiState.entry?.displayName.orEmpty(),
            state = unreview,
            onConfirm = { viewModel.onAction(ContactDetailAction.UnreviewConfirmed) },
            onLeaveCircles = { viewModel.onAction(ContactDetailAction.UnreviewLeavingCirclesConfirmed) },
            onDismiss = { viewModel.onAction(ContactDetailAction.UnreviewDismissed) },
        )
    }

    uiState.confirm?.let { confirm ->
        ConfirmDialog(
            confirm = confirm,
            isConnected = uiState.isConnected,
            isBlocked = uiState.isBlocked,
            name = uiState.displayName,
            onConfirm = { viewModel.onAction(ContactDetailAction.ConfirmYes) },
            onDismiss = { viewModel.onAction(ContactDetailAction.ConfirmDismiss) },
        )
    }
}

@Composable
private fun ContactDetailContent(
    uiState: ContactDetailUiState,
    snackbarHostState: SnackbarHostState,
    onAction: (ContactDetailAction) -> Unit,
    onAvatarClick: (SubSamplingImageSource) -> Unit,
    onConnect: () -> Unit,
    onStartCall: ((odinId: String, video: Boolean) -> Unit)?,
    currentTab: ContactDetailTab,
    onSelectTab: (ContactDetailTab) -> Unit,
    detailsExpanded: Boolean,
    onToggleDetails: () -> Unit,
    tabScroll: ScrollState,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    ChatMediaFullScreenHost(
        item = uiState.fullScreenMedia,
        driveId = chatTargetDrive.alias,
        title = uiState.entry?.displayName.orEmpty(),
        snackbarHostState = snackbarHostState,
        onDismiss = { onAction(ContactDetailAction.CloseMedia) },
    ) { hero ->
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {},
                    navigationIcon = {
                        IconButton(onClick = { onAction(ContactDetailAction.BackClicked) }) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(MR.string.menu_back),
                            )
                        }
                    },
                    actions = {
                        // Edit + the management menu (block/disconnect/delete) act on a saved
                        // contact — meaningless for a not-yet-accepted incoming request, whose
                        // only actions are Accept/Reject in the profile card below (#921).
                        // A save before the collector lands has no synced baseline to diff against.
                        if (uiState.requestReview == null && !uiState.isLoading) {
                            IconButton(onClick = { onAction(ContactDetailAction.EditClicked) }) {
                                Icon(
                                    Icons.Outlined.Edit,
                                    contentDescription = stringResource(MR.string.contactbook_detail_edit),
                                )
                            }
                            if (uiState.entry != null) {
                                ManagementMenu(uiState = uiState, onAction = onAction)
                            }
                        }
                    },
                )
            },
        ) { padding ->
            Box(modifier = Modifier.fillMaxSize().padding(padding)) {
                val entry = uiState.entry
                when {
                    entry == null && uiState.isLoading -> Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) { CircularProgressIndicator() }

                    entry == null -> {}

                    // A pending incoming request has no connection-scoped data (contact fields,
                    // groups-in-common, circles are empty; Activity needs a conversation and About
                    // needs synced ext_data — none exist before connecting). Show a self-contained
                    // public-profile card to inform Accept/Reject instead of the placeholder tabs
                    // (#921). Once accepted, this same screen flips to the full detail below.
                    uiState.requestReview != null -> PendingRequestProfile(
                        entry = entry,
                        review = uiState.requestReview,
                        reviewCircleGroups = uiState.reviewCircleGroups,
                        onReviewSubmit = { ids -> onAction(ContactDetailAction.RequestReviewSubmitted(ids)) },
                        onReject = { onAction(ContactDetailAction.RejectRequestClicked) },
                        onAvatarClick = onAvatarClick,
                        sharedTransitionScope = sharedTransitionScope,
                        animatedVisibilityScope = animatedVisibilityScope,
                    )

                    else -> {
                        Column(modifier = Modifier.fillMaxSize()) {
                            DetailHeader(
                                uiState = uiState,
                                onAction = onAction,
                                onAvatarClick = onAvatarClick,
                                onConnect = onConnect,
                                onStartCall = onStartCall,
                                sharedTransitionScope = sharedTransitionScope,
                                animatedVisibilityScope = animatedVisibilityScope,
                            )

                            // The seeded header carries the push morph; the rest waits for real state.
                            if (!uiState.isLoading) {
                                if (contactDetailTabs.size > 1) {
                                    Spacer(modifier = Modifier.height(8.dp))
                                    PrimaryTabRow(selectedTabIndex = contactDetailTabs.indexOf(currentTab)) {
                                        contactDetailTabs.forEach { tab ->
                                            Tab(
                                                selected = tab == currentTab,
                                                onClick = { onSelectTab(tab) },
                                                text = { Text(stringResource(tab.labelRes)) },
                                            )
                                        }
                                    }
                                }

                                Column(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(tabScroll),
                                ) {
                                    Spacer(
                                        modifier = Modifier.height(
                                            if (contactDetailTabs.size > 1) 12.dp else 20.dp
                                        )
                                    )
                                    val tabFade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
                                    AnimatedContent(
                                        targetState = currentTab,
                                        transitionSpec = { fadeIn(tabFade) togetherWith fadeOut(tabFade) },
                                        label = "contactDetailTab",
                                    ) { tab ->
                                        Column {
                                            when (tab) {
                                                ContactDetailTab.DETAILS -> {
                                                    if (uiState.isAccessRevoked) AccessRevokedBanner()
                                                    if (uiState.needsReview) {
                                                        NeedsReviewBanner(
                                                            onReview = {
                                                                onAction(ContactDetailAction.ReviewClicked)
                                                            },
                                                        )
                                                    }
                                                    uiState.introducedByName?.let { IntroducedBySection(it) }
                                                    ContactFieldsSection(
                                                        entry = entry,
                                                        expanded = detailsExpanded,
                                                        onToggleMore = onToggleDetails,
                                                    )
                                                    // Circles + groups-in-common only apply to Homebase identities.
                                                    if (uiState.hasOdinId) {
                                                        GroupsInCommonSection(
                                                            groups = uiState.groupsInCommon,
                                                            isConnected = uiState.isConnected,
                                                            onOpenGroup = {
                                                                onAction(ContactDetailAction.OpenGroup(it))
                                                            },
                                                        )
                                                        CirclesSection(
                                                            circles = uiState.circles,
                                                            isConnected = uiState.isConnected,
                                                            onCircleClicked = {
                                                                onAction(ContactDetailAction.CircleClicked(it))
                                                            },
                                                            onEdit = if (uiState.canEditAccess) {
                                                                { onAction(ContactDetailAction.EditAccessClicked) }
                                                            } else null,
                                                        )
                                                    }
                                                }

                                                ContactDetailTab.ABOUT -> {
                                                    if (uiState.hasAboutContent) {
                                                        // Bio, then social handles, then experience. All text here
                                                        // is selectable/copyable (one selection scope for the whole
                                                        // tab — it reads like a profile page).
                                                        SelectionContainer {
                                                            Column {
                                                                BioSection(entry.shortBio)
                                                                SocialSection(entry.socialHandles)
                                                                ExperienceSection(
                                                                    uiState.experience,
                                                                    uiState.experienceImage,
                                                                )
                                                            }
                                                        }
                                                    } else {
                                                        TabEmptyMessage(
                                                            stringResource(MR.string.contactbook_detail_about_empty),
                                                        )
                                                    }
                                                }

                                                ContactDetailTab.ACTIVITY -> {
                                                    if (uiState.hasActivityContent) {
                                                        RecentMediaSection(
                                                            overview = uiState.overview,
                                                            hero = hero,
                                                            onMediaClick = {
                                                                onAction(ContactDetailAction.OpenMedia(it))
                                                            },
                                                            onSeeAll = {
                                                                onAction(ContactDetailAction.SeeAllMediaClicked)
                                                            },
                                                        )
                                                    } else {
                                                        TabEmptyMessage(
                                                            stringResource(MR.string.contactbook_detail_activity_empty),
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    Spacer(modifier = Modifier.height(24.dp))
                                }
                            }
                        }
                    }
                }

                AnimatedVisibility(
                    visible = uiState.actionInProgress,
                    enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()),
                    exit = fadeOut(MaterialTheme.motionScheme.defaultEffectsSpec()),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f))
                            .pointerInput(Unit) {
                                // Swallow taps so the action can't be re-triggered while it runs.
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent().changes.forEach { it.consume() }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        ContainedLoadingIndicator()
                    }
                }
            }
        }
    }
}

/** Tabs on the contact detail screen; shown only when they have content. */
private enum class ContactDetailTab(val labelRes: StringResource) {
    DETAILS(MR.string.contactbook_detail_tab_details),
    ABOUT(MR.string.contactbook_detail_tab_about),
    ACTIVITY(MR.string.contactbook_detail_tab_activity),
}

// Always show all three; each renders a friendly empty state when it has nothing, so the
// contact's layout stays consistent.
private val contactDetailTabs = listOf(
    ContactDetailTab.DETAILS,
    ContactDetailTab.ACTIVITY,
    ContactDetailTab.ABOUT,
)

@Composable
private fun ManagementMenu(
    uiState: ContactDetailUiState,
    onAction: (ContactDetailAction) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    IconButton(onClick = { open = true }) {
        Icon(
            Icons.Default.MoreVert,
            contentDescription = stringResource(MR.string.contactbook_detail_manage),
        )
    }
    DropdownMenuPopup(expanded = open, onDismissRequest = { open = false }) {
        ManagementMenuGroups(uiState) { open = false; onAction(it) }
    }
}

private class ManagementEntry(
    val label: StringResource,
    val icon: ImageVector,
    val action: ContactDetailAction,
    val destructive: Boolean = false,
    val hint: StringResource? = null,
)

private fun managementGroups(s: ContactDetailUiState): List<List<ManagementEntry>> {
    val maintenance = buildList {
        if (s.hasOdinId) {
            add(ManagementEntry(MR.string.contactbook_detail_sync, Icons.Outlined.Sync, ContactDetailAction.SyncClicked))
            if (s.conversationId != null) {
                add(
                    ManagementEntry(
                        MR.string.contactbook_detail_rebuild_conversation,
                        Icons.Outlined.Healing,
                        ContactDetailAction.RebuildConversationClicked,
                        hint = MR.string.contactbook_detail_rebuild_conversation_hint,
                    ),
                )
            }
        }
    }
    val relationship = buildList {
        if (s.hasOdinId && s.isConnected && !s.needsReview) {
            add(ManagementEntry(MR.string.contact_unreview_action, Icons.Outlined.WavingHand, ContactDetailAction.UnreviewClicked))
        }
        if (s.hasOdinId && s.isBlocked) {
            add(ManagementEntry(MR.string.contactbook_detail_unblock, Icons.Outlined.Block, ContactDetailAction.UnblockClicked))
        }
    }
    val destructive = buildList {
        if (s.hasOdinId) {
            if (s.isConnected) {
                add(ManagementEntry(MR.string.contactbook_detail_disconnect, Icons.Outlined.PersonRemove, ContactDetailAction.DisconnectClicked, destructive = true))
            }
            add(
                if (s.isBlocked) {
                    ManagementEntry(MR.string.contactbook_detail_remove_blocked, Icons.Outlined.PersonRemove, ContactDetailAction.RemoveBlockedClicked, destructive = true)
                } else {
                    ManagementEntry(MR.string.contactbook_detail_block, Icons.Outlined.Block, ContactDetailAction.BlockClicked, destructive = true)
                },
            )
        }
        add(ManagementEntry(MR.string.contactbook_detail_delete, Icons.Outlined.Delete, ContactDetailAction.DeleteClicked, destructive = true))
    }
    return listOf(maintenance, relationship, destructive).filter { it.isNotEmpty() }
}

@Composable
internal fun ManagementMenuGroups(
    uiState: ContactDetailUiState,
    onAction: (ContactDetailAction) -> Unit,
) {
    val groups = managementGroups(uiState)
    val error = MaterialTheme.colorScheme.error
    val destructiveColors = MenuDefaults.itemColors(textColor = error, leadingIconColor = error)
    groups.forEachIndexed { groupIndex, entries ->
        if (groupIndex > 0) Spacer(Modifier.height(6.dp))
        DropdownMenuGroup(
            shapes = MenuDefaults.groupShape(groupIndex, groups.size),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            entries.forEachIndexed { index, entry ->
                DropdownMenuItem(
                    onClick = { onAction(entry.action) },
                    text = { Text(stringResource(entry.label)) },
                    shape = MenuDefaults.itemShape(index, entries.size).shape,
                    leadingIcon = { Icon(entry.icon, contentDescription = null) },
                    supportingText = entry.hint?.let { hint ->
                        {
                            Text(
                                stringResource(hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    colors = if (entry.destructive) destructiveColors else MenuDefaults.itemColors(),
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailHeader(
    uiState: ContactDetailUiState,
    onAction: (ContactDetailAction) -> Unit,
    onAvatarClick: (SubSamplingImageSource) -> Unit,
    onConnect: () -> Unit,
    onStartCall: ((odinId: String, video: Boolean) -> Unit)?,
    sharedTransitionScope: SharedTransitionScope? = null,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    val entry = uiState.entry ?: return
    val status = uiState.connectionStatus
    val connected = status == ConnectionStatus.Connected
    val blocked = status == ConnectionStatus.Blocked
    val pending = status == ConnectionStatus.None
    // No incoming-request state here: a pending incoming request takes over the whole body with
    // [PendingRequestProfile] (the review, whose submit accepts), so this header
    // only ever renders once that request is gone — accepted, rejected, or never there.
    val requestOutgoing = uiState.requestDirection == RequestDirection.OUTGOING
    // Has a Homebase identity but no active connection, pending request, or block.
    val canConnect = uiState.hasOdinId && !connected && !blocked && !pending &&
        uiState.requestDirection == null

    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ContactBookAvatar(
            entry = entry,
            size = 88.dp,
            morphAcrossNav = true,
            onClick = onAvatarClick,
            sharedTransitionScope = sharedTransitionScope,
            animatedVisibilityScope = animatedVisibilityScope,
        )
        Spacer(modifier = Modifier.height(8.dp))
        // Name and Homebase ID are selectable so they can be copied (the ID especially).
        SelectionContainer {
            Text(
                text = entry.displayName,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
            )
        }
        entry.odinId?.let {
            SelectionContainer {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Free-text status/tagline the contact set, under the odinId.
        entry.status?.takeIf { it.isNotBlank() }?.let {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = it,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
        }

        // Connection status line (only for Homebase contacts), with a small inline "sync profile"
        // affordance — identity contacts pull their details from the profile, so a quick re-sync
        // belongs right next to the status.
        if (uiState.hasOdinId && !uiState.isLoading) {
            val statusColor = when {
                connected -> MaterialTheme.colorScheme.primary
                blocked -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(
                        when {
                            connected -> MR.string.contactbook_connected
                            requestOutgoing -> MR.string.contactbook_detail_request_outgoing
                            pending -> MR.string.contactbook_detail_pending
                            blocked -> MR.string.contactbook_detail_blocked
                            else -> MR.string.contactbook_detail_not_connected
                        }
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                )
                IconButton(
                    onClick = { onAction(ContactDetailAction.SyncClicked) },
                    modifier = Modifier.size(28.dp),
                ) {
                    Icon(
                        Icons.Outlined.Sync,
                        contentDescription = stringResource(MR.string.contactbook_detail_sync),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // Emergency-contact indicator — visible whenever this contact is one of our emergency
        // contacts (independent of connection state).
        if (entry.iCanLocate) {
            Spacer(modifier = Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Outlined.ContactEmergency,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.width(4.dp))
                Text(
                    text = stringResource(MR.string.contactbook_detail_emergency_badge),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // Freshness of the data we can see, from the last Sync-time temporal-access preflight.
            uiState.locateNewestDataAt?.let { newest ->
                val asOf = formatTimestamp(Instant.fromEpochMilliseconds(newest.milliseconds))
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(MR.string.contactbook_detail_location_data_as_of, asOf),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // Until the collector lands the status is unknown; a default would offer Connect to a connection,
        // and the status line above would read Not connected.
        if (!uiState.isLoading) {
            // Following is independent of connecting, and of blocking: anyone with a Homebase identity can be
            // followed, and a blocked contact still shows how you follow each other.
            val canFollow = uiState.hasOdinId && !uiState.isSelf
            val isFollowing = uiState.isFollowing.takeIf { canFollow }
            val followedBy = uiState.isFollowedBy.takeIf { canFollow }
            val hasPrimary = connected || canConnect || requestOutgoing

            if (hasPrimary || isFollowing != null) {
                Spacer(modifier = Modifier.height(12.dp))
                // Side by side; wraps on a narrow screen rather than squeezing the labels
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    when {
                        connected -> FilledTonalButton(
                            onClick = { onAction(ContactDetailAction.MessageClicked) },
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Message, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(MR.string.contactbook_detail_message))
                        }
                        canConnect -> FilledTonalButton(
                            onClick = onConnect,
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Outlined.PersonAddAlt1, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(MR.string.contactbook_detail_connect))
                        }
                        requestOutgoing -> OutlinedButton(
                            onClick = { onAction(ContactDetailAction.CancelRequestClicked) },
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(stringResource(MR.string.contactbook_detail_cancel_request))
                        }
                    }
                    if (onStartCall != null && connected && uiState.hasOdinId && !uiState.isSelf) {
                        val odinId = entry.odinId.orEmpty()
                        FilledTonalIconButton(onClick = { onStartCall(odinId, false) }) {
                            Icon(Icons.Outlined.Call, contentDescription = stringResource(MR.string.call_button_voice))
                        }
                        FilledTonalIconButton(onClick = { onStartCall(odinId, true) }) {
                            Icon(Icons.Outlined.Videocam, contentDescription = stringResource(MR.string.call_button_video))
                        }
                    }
                    if (isFollowing != null) {
                        OutlinedButton(
                            onClick = { onAction(ContactDetailAction.FollowToggled) },
                            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                if (isFollowing) Icons.Outlined.Check else Icons.Outlined.DynamicFeed,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                stringResource(
                                    if (isFollowing) MR.string.feed_following_unfollow else MR.string.feed_following_follow
                                )
                            )
                        }
                    }
                }
            }

            followStatusText(isFollowing, followedBy)?.let { status ->
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = stringResource(status),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Since when, each direction on its own line; a server too old to say leaves it out
            for ((since, line) in listOf(
                uiState.followingSince.takeIf { isFollowing == true } to MR.string.contactbook_detail_following_since,
                uiState.followedBySince.takeIf { followedBy == true } to MR.string.contactbook_detail_followed_by_since,
            )) {
                if (since == null) continue
                Text(
                    text = stringResource(line, formatMediumDate(Instant.fromEpochMilliseconds(since))),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// Both directions in one line. Null when neither is known, or neither holds and the button already says Follow.
private fun followStatusText(isFollowing: Boolean?, followedBy: Boolean?): StringResource? = when {
    isFollowing == true && followedBy == true -> MR.string.contactbook_detail_follow_mutual
    followedBy == true -> MR.string.contactbook_detail_follows_you
    isFollowing == true -> MR.string.contactbook_detail_you_follow
    else -> null
}

@Composable
private fun UnreviewDialog(
    displayName: String,
    state: UnreviewState,
    onConfirm: () -> Unit,
    onLeaveCircles: () -> Unit,
    onDismiss: () -> Unit,
) {
    val blocked = state.blockingCircles.isNotEmpty()
    val circleNames = joinedCircleNames(state.blockingCircles.map { it.name.orEmpty() })
    val cancel: @Composable () -> Unit = {
        TextButton(onClick = onDismiss, enabled = !state.isSubmitting) { Text(stringResource(MR.string.cancel)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = if (blocked) {
            { Icon(Icons.Outlined.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
        } else null,
        title = {
            Text(
                stringResource(
                    when {
                        blocked && state.failed -> MR.string.contact_unreview_remove_failed_title
                        blocked -> MR.string.contact_unreview_blocked_title
                        else -> MR.string.contact_unreview_title
                    }
                )
            )
        },
        text = {
            Text(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                text = when {
                    blocked && state.failed -> stringResource(MR.string.contact_unreview_remove_failed, displayName, circleNames)
                    blocked -> stringResource(MR.string.contact_unreview_blocked, displayName, circleNames)
                    state.failed -> stringResource(MR.string.contact_unreview_failed)
                    // Says plainly that nothing is revoked. "Remove access" would be a lie:
                    // every circle and grant survives, only the vouching is withdrawn.
                    else -> stringResource(MR.string.contact_unreview_body, displayName)
                }
            )
        },
        // Once refused, the removal is a separate red button on the other side: a second tap on the first can't land on it.
        confirmButton = if (blocked) cancel else {
            {
                TextButton(onClick = onConfirm, enabled = !state.isSubmitting) {
                    BusyLabel(state.isSubmitting, MR.string.contact_unreview_confirm, MR.string.contact_unreview_busy)
                }
            }
        },
        dismissButton = if (!blocked) cancel else {
            {
                TextButton(
                    onClick = onLeaveCircles,
                    enabled = !state.isSubmitting,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    BusyLabel(state.isSubmitting, MR.string.contact_unreview_remove_and_confirm, MR.string.contact_unreview_busy)
                }
            }
        },
    )
}

@Composable
private fun ConfirmDialog(
    confirm: ContactDetailConfirm,
    isConnected: Boolean,
    isBlocked: Boolean,
    name: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val (title, message, action) = when (confirm) {
        ContactDetailConfirm.BLOCK -> Triple(
            MR.string.contactbook_detail_block_title,
            MR.string.contactbook_detail_block_message,
            MR.string.contactbook_detail_block,
        )
        ContactDetailConfirm.DISCONNECT -> Triple(
            MR.string.contactbook_detail_disconnect_title,
            MR.string.contactbook_detail_disconnect_message,
            MR.string.contactbook_detail_disconnect,
        )
        ContactDetailConfirm.DELETE -> Triple(
            MR.string.contactbook_detail_delete_title,
            when {
                isConnected -> MR.string.contactbook_detail_delete_message_connected
                isBlocked -> MR.string.contactbook_detail_delete_message_blocked
                else -> MR.string.contactbook_detail_delete_message
            },
            MR.string.contactbook_detail_delete,
        )
        ContactDetailConfirm.REMOVE_BLOCKED -> Triple(
            MR.string.contactbook_detail_remove_blocked_title,
            MR.string.contactbook_detail_remove_blocked_message,
            MR.string.contactbook_detail_remove_blocked,
        )
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        // Titles without a placeholder ignore [name].
        title = { Text(stringResource(title, name)) },
        text = { Text(stringResource(message)) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(action), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(MR.string.cancel)) }
        },
    )
}
