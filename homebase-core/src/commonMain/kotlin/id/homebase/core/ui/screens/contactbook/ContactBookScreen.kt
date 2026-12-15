package id.homebase.core.ui.screens.contactbook

import id.homebase.chat.widget.ExtendPermissionDialog
import androidx.compose.animation.AnimatedContent
import org.jetbrains.compose.resources.pluralStringResource
import androidx.compose.material3.Surface
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AddIcCall
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.auth.initials
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.OwnerAvatar
import id.homebase.core.connections.ConnectRequestBottomSheet
import id.homebase.core.connections.ConnectRequestViewModel
import id.homebase.core.ui.screens.contactbook.components.CircleMembersSheet
import id.homebase.core.ui.screens.contactbook.components.ContactEditSheet
import id.homebase.auth.login.CREATE_ACCOUNT_URL
import id.homebase.core.ui.screens.contactbook.components.InviteFriendSheet
import id.homebase.resources.MR
import id.homebase.resources.contactbook_action_add
import id.homebase.resources.contactbook_invite_message
import id.homebase.resources.contactbook_label
import id.homebase.resources.contactbook_requests_banner_more
import id.homebase.resources.contactbook_requests_banner_one
import id.homebase.resources.contactbook_search_hint
import id.homebase.core.ui.screens.contactbook.onboarding.ContactBookOnboardingContent
import id.homebase.resources.contactbook_tab_calls
import id.homebase.resources.calls_new_call
import id.homebase.resources.contactbook_tab_circles
import id.homebase.resources.contactbook_tab_known
import id.homebase.resources.contactbook_tab_new
import id.homebase.resources.clear_input
import id.homebase.resources.menu_back
import id.homebase.resources.search
import id.homebase.core.ui.screens.contactbook.components.ContactBookAvatar
import id.homebase.core.ui.screens.contactbook.components.ReviewConnectionSheet
import id.homebase.resources.contact_review_failed
import id.homebase.core.widget.rememberTabSlideFade
import org.jetbrains.compose.resources.getString
import org.jetbrains.compose.resources.stringResource
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

/** The Calls tab, supplied by the chat module so this screen needs none of its types. */
class CallsTabSlot(
    val missedCount: Int,
    val content: @Composable (SnackbarHostState) -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ContactBookScreen(
    viewModel: ContactBookViewModel,
    connectRequestViewModel: ConnectRequestViewModel,
    onboardingComplete: Boolean,
    calls: CallsTabSlot?,
    onProfileClick: () -> Unit,
    onOpenConversation: (Uuid) -> Unit,
    onShareCard: (() -> Unit)?,
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val tabs = contactTabs(calls != null)
    val shown = uiState.selectedTab.takeIf { it in tabs } ?: ContactTab.KNOWN
    val onboarding = shown.showsOnboarding(onboardingComplete)
    val snackbarHostState = remember { SnackbarHostState() }
    var showInviteSheet by rememberSaveable { mutableStateOf(false) }
    val inviteMessage = uiState.ownerSession?.let {
        stringResource(MR.string.contactbook_invite_message, CREATE_ACCOUNT_URL, it.odinId.domainName)
    }
    ExtendPermissionDialog(viewModel = viewModel.contactsPermission)
    LaunchedEffect(viewModel) { viewModel.checkOwnPermissions() }

    LaunchedEffect(Unit) {
        viewModel.events.collect { event ->
            when (event) {
                is ContactBookUiEvent.OpenConversation -> { /* navigation handled in AppNavHost */ }
                is ContactBookUiEvent.OpenDetail -> { /* navigation handled in AppNavHost */ }
                ContactBookUiEvent.OpenAddContact -> { /* navigation handled in AppNavHost */ }
                is ContactBookUiEvent.OpenCircleMemberAdd -> { /* navigation handled in AppNavHost */ }
                ContactBookUiEvent.OpenEnrollmentCandidates -> { /* navigation handled in AppNavHost */ }
                is ContactBookUiEvent.Error ->
                    snackbarHostState.showSnackbar(getString(event.error.messageRes()))
                ContactBookUiEvent.CloseOnboarding -> { /* handled in AppNavHost */ }
                ContactBookUiEvent.ReviewCompleted -> Unit
            }
        }
    }

    // Returning from the member picker (or elsewhere) asks the server for fresh circle data;
    // the ViewModel's circles collector picks up the change.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshOpenCircle()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val newCircle = rememberNewCircleAction { id -> viewModel.onAction(ContactBookUiAction.CircleCreated(id)) }

    // Search is hidden behind a top-bar icon; it expands into the app-bar title when tapped
    // and collapses (clearing the query) on back/close. Mirrors the conversation-list pattern.
    var searchActive by rememberSaveable { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }

    val collapseSearch = {
        searchActive = false
        viewModel.onAction(ContactBookUiAction.SearchChanged(""))
    }

    LaunchedEffect(shown) {
        if (shown == ContactTab.CALLS && searchActive) collapseSearch()
    }
    LaunchedEffect(searchActive) {
        if (searchActive) searchFocusRequester.requestFocus()
    }
    @Suppress("DEPRECATION") BackHandler(enabled = searchActive) { collapseSearch() }

    val enterFade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val exitFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    // Hoisted so each tab keeps its scroll position while another tab is shown.
    val knownListState = rememberLazyListState()
    val newListState = rememberLazyListState()
    val circlesListState = rememberLazyListState()

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            AnimatedContent(
                targetState = searchActive,
                transitionSpec = { fadeIn(enterFade) togetherWith fadeOut(exitFade) },
            ) { searching ->
                if (searching) {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = collapseSearch) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(MR.string.menu_back),
                                )
                            }
                        },
                        title = {
                            TextField(
                                value = uiState.searchQuery,
                                onValueChange = { viewModel.onAction(ContactBookUiAction.SearchChanged(it)) },
                                placeholder = { Text(stringResource(MR.string.contactbook_search_hint)) },
                                singleLine = true,
                                trailingIcon = {
                                    if (uiState.searchQuery.isNotEmpty()) {
                                        IconButton(onClick = {
                                            viewModel.onAction(ContactBookUiAction.SearchChanged(""))
                                        }) {
                                            Icon(
                                                Icons.Filled.Close,
                                                contentDescription = stringResource(MR.string.clear_input),
                                            )
                                        }
                                    }
                                },
                                colors = TextFieldDefaults.colors(
                                    focusedContainerColor = Color.Transparent,
                                    unfocusedContainerColor = Color.Transparent,
                                    focusedIndicatorColor = Color.Transparent,
                                    unfocusedIndicatorColor = Color.Transparent,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(searchFocusRequester),
                            )
                        },
                    )
                } else {
                    TopAppBar(
                        // Owner avatar on the left links to settings — mirrors the Moments header.
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Spacer(modifier = Modifier.width(4.dp))
                                AnimatedVisibility(
                                    visible = uiState.ownerSession != null,
                                    enter = fadeIn(enterFade),
                                    exit = fadeOut(exitFade),
                                ) {
                                    uiState.ownerSession?.let { session ->
                                        OwnerAvatar(
                                            odinId = session.odinId,
                                            profileImageData = null,
                                            initials = session.initials(),
                                            connectionStatus = uiState.connectionStatus,
                                            driveIsSyncing = uiState.driveIsSyncing,
                                            hasDriveError = uiState.hasDriveError,
                                            options = AvatarOptions(
                                                size = 32.dp,
                                                fontSize = 12.sp,
                                                onClick = onProfileClick,
                                            ),
                                            animatedVisibilityScope = this@AnimatedVisibility,
                                            sharedTransitionScope = null,
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(16.dp))
                                Text(stringResource(MR.string.contactbook_label))
                            }
                        },
                        actions = {
                            if (shown != ContactTab.CALLS && !onboarding) {
                                IconButton(onClick = { searchActive = true }) {
                                    Icon(
                                        Icons.Filled.Search,
                                        contentDescription = stringResource(MR.string.search),
                                    )
                                }
                            }
                        },
                    )
                }
            }
        },
        floatingActionButton = {
            ContactBookFab(
                shown = shown,
                onboarding = onboarding,
                onAdd = { viewModel.onAction(ContactBookUiAction.AddClicked) },
                onNewCall = { viewModel.onAction(ContactBookUiAction.TabSelected(ContactTab.KNOWN)) },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .consumeWindowInsets(innerPadding)
                .padding(innerPadding),
        ) {
            ContactTabRow(
                tabs = tabs,
                selected = shown,
                onSelect = { viewModel.onAction(ContactBookUiAction.TabSelected(it)) },
                waiting = uiState.newContacts.size + uiState.incomingRequestCount,
                hasEnrollmentCandidates = uiState.enrollmentCandidateCount > 0,
                missedCalls = calls?.missedCount ?: 0,
            )

            val newestRequester = uiState.newestIncomingRequestOdinId
            AnimatedVisibility(
                visible = newestRequester != null && shown != ContactTab.NEW,
                enter = expandVertically() + fadeIn(enterFade),
                exit = shrinkVertically() + fadeOut(exitFade),
            ) {
                ConnectionRequestsBanner(
                    newestOdinId = newestRequester.orEmpty(),
                    count = uiState.incomingRequestCount,
                    onClick = { viewModel.onAction(ContactBookUiAction.TabSelected(ContactTab.NEW)) },
                )
            }

            val tabSlideFade = rememberTabSlideFade()
            AnimatedContent(
                targetState = shown,
                modifier = Modifier.weight(1f),
                transitionSpec = {
                    tabSlideFade.transform(targetState.ordinal > initialState.ordinal)
                },
            ) { tab ->
                if (tab.showsOnboarding(onboardingComplete)) {
                    ContactBookOnboardingContent(viewModel = viewModel)
                    return@AnimatedContent
                }
                when (tab) {
                    ContactTab.CALLS -> calls?.content?.invoke(snackbarHostState)
                    ContactTab.KNOWN -> ContactBookContent(
                        uiState = uiState,
                        onAction = viewModel::onAction,
                        listState = knownListState,
                        onInviteClick = { showInviteSheet = true }.takeIf { inviteMessage != null },
                        onShareCardClick = onShareCard,
                    )
                    ContactTab.NEW -> ContactBookContent(
                        uiState = uiState,
                        onAction = viewModel::onAction,
                        showNew = true,
                        listState = newListState,
                    )
                    ContactTab.CIRCLES -> CirclesTabContent(
                        onNewCircle = newCircle,
                        circles = uiState.circles,
                        loading = uiState.circlesLoading,
                        onAction = viewModel::onAction,
                        candidateCount = uiState.enrollmentCandidateCount,
                        listState = circlesListState,
                    )
                }
            }
        }
    }

    val reviewCompleted = remember(viewModel) {
        viewModel.events.filter { it == ContactBookUiEvent.ReviewCompleted }.map { }
    }
    when (val overlay = uiState.overlay) {
        is ContactBookOverlay.Edit -> ContactEditSheet(
            editing = overlay.entry,
            onSave = { draft, addPhones, addEmails, photo ->
                viewModel.onAction(
                    ContactBookUiAction.SaveContact(draft, overlay.entry, addPhones, addEmails, photo),
                )
            },
            onDismiss = { viewModel.onAction(ContactBookUiAction.CloseOverlay) },
            odinIdLocked = overlay.entry?.odinId?.lowercase() in uiState.connectedOdinIds,
        )

        is ContactBookOverlay.Review -> ReviewConnectionSheet(
            displayName = overlay.entry.displayName,
            odinId = overlay.entry.odinId,
            avatar = { ContactBookAvatar(entry = overlay.entry, size = 52.dp) },
            introducedBy = overlay.introducedBy,
            connectedAtMs = overlay.connectedAtMs,
            groups = uiState.reviewCircleGroups,
            alreadyHeldCircleIds = overlay.alreadyHeldCircleIds,
            isSubmitting = overlay.isSubmitting,
            completed = reviewCompleted,
            errorText = if (overlay.failed) stringResource(MR.string.contact_review_failed) else null,
            onSubmit = { ids ->
                viewModel.onAction(ContactBookUiAction.ReviewSubmitted(overlay.entry, ids))
            },
            onDismiss = { viewModel.onAction(ContactBookUiAction.CloseOverlay) },
        )

        null -> {}
    }

    uiState.circleMembers?.let { members ->
        CircleMembersSheet(
            state = members,
            connectionStatuses = uiState.connectionStatuses,
            onDismiss = { viewModel.onAction(ContactBookUiAction.CircleMembersDismiss) },
            onMemberClick = { viewModel.onAction(ContactBookUiAction.ContactClicked(it)) },
            onAddMemberClick = {
                viewModel.onAction(ContactBookUiAction.CircleAddMemberClicked(members.circleId, members.circleName))
            },
            onRemoveMemberClick = {
                viewModel.onAction(ContactBookUiAction.CircleRemoveMemberClicked(members.circleId, it))
            },
            onEnabledChange = {
                viewModel.onAction(ContactBookUiAction.CircleEnabledChanged(members.circleId, it))
            },
            onDeleteCircle = {
                viewModel.onAction(ContactBookUiAction.CircleDeleteConfirmed(members.circleId))
            },
        )
    }

    if (showInviteSheet && inviteMessage != null) {
        InviteFriendSheet(message = inviteMessage, onDismiss = { showInviteSheet = false })
    }

    // Compose-a-new-request sheet, opened by the FAB while the Requests pill is active.
    ConnectRequestBottomSheet(
        viewModel = connectRequestViewModel,
        snackbarHostState = snackbarHostState,
        onNavigateToConversation = onOpenConversation,
    )
}

@Composable
internal fun ContactBookFab(shown: ContactTab, onboarding: Boolean, onAdd: () -> Unit, onNewCall: () -> Unit) {
    val enter = scaleIn(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec())
    val exit = scaleOut(MaterialTheme.motionScheme.fastSpatialSpec()) + fadeOut(MaterialTheme.motionScheme.fastEffectsSpec())
    // Composing a brand-new connection request to any Homebase ID doesn't need its own
    // FAB entry point — Add Contact already offers "Send connection request" once an
    // entered ID resolves to someone not yet connected.
    AnimatedVisibility(
        visible = (shown == ContactTab.KNOWN || shown == ContactTab.NEW) && !onboarding,
        enter = enter,
        exit = exit,
    ) {
        FloatingActionButton(onClick = onAdd) {
            Icon(
                Icons.Filled.Add,
                contentDescription = stringResource(MR.string.contactbook_action_add),
            )
        }
    }
    AnimatedVisibility(
        visible = shown == ContactTab.CALLS,
        enter = enter,
        exit = exit,
    ) {
        FloatingActionButton(onClick = onNewCall) {
            Icon(
                Icons.Filled.AddIcCall,
                contentDescription = stringResource(MR.string.calls_new_call),
            )
        }
    }
}

@Composable
private fun ConnectionRequestsBanner(newestOdinId: String, count: Int, onClick: () -> Unit) {
    val others = count - 1
    val text = if (others > 0) {
        pluralStringResource(MR.plurals.contactbook_requests_banner_more, others, newestOdinId, others)
    } else {
        stringResource(MR.string.contactbook_requests_banner_one, newestOdinId)
    }
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Icon(Icons.Filled.PersonAdd, contentDescription = null)
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
        }
    }
}

@Composable
internal fun ContactTabRow(
    tabs: List<ContactTab>,
    selected: ContactTab,
    onSelect: (ContactTab) -> Unit,
    waiting: Int,
    hasEnrollmentCandidates: Boolean,
    missedCalls: Int,
) {
    // Scrollable: four labels plus badges do not fit a 360dp phone at the standard tab padding.
    PrimaryScrollableTabRow(selectedTabIndex = tabs.indexOf(selected).coerceAtLeast(0), edgePadding = 0.dp) {
        tabs.forEach { tab ->
            Tab(
                selected = selected == tab,
                onClick = { onSelect(tab) },
                text = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(stringResource(tab.labelRes()), maxLines = 1)
                        if (tab == ContactTab.NEW && waiting > 0) {
                            Badge { Text(waiting.toString()) }
                        }
                        if (tab == ContactTab.CALLS && missedCalls > 0) {
                            Badge { Text(missedCalls.toString()) }
                        }
                        // A dot, not a count: the number of people who could join a
                        // circle is not a backlog to work through, only a reason to look.
                        if (tab == ContactTab.CIRCLES && hasEnrollmentCandidates) {
                            Badge()
                        }
                    }
                },
            )
        }
    }
}

private fun ContactTab.labelRes() = when (this) {
    ContactTab.KNOWN -> MR.string.contactbook_tab_known
    ContactTab.CALLS -> MR.string.contactbook_tab_calls
    ContactTab.NEW -> MR.string.contactbook_tab_new
    ContactTab.CIRCLES -> MR.string.contactbook_tab_circles
}
