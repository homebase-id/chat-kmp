package id.homebase.chat.widget

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateDp
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconButtonShapes
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import id.homebase.api.client.auth.initials
import id.homebase.chat.archivedconversations.ArchivedConversationsUiState
import id.homebase.chat.conversationlist.ConversationListContentModel
import id.homebase.chat.conversationlist.ConversationListContentState
import id.homebase.chat.conversationlist.ConversationListUiAction
import id.homebase.chat.conversationlist.ConversationListUiState
import id.homebase.chat.conversationlist.resolveTopConversationId
import id.homebase.chat.conversationlist.shouldScrollToTop
import id.homebase.chat.data.ConversationState
import id.homebase.core.util.StayAtTop
import id.homebase.core.util.isAtTop
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.OwnerAvatar
import id.homebase.core.ui.assets.FeatherEdit
import id.homebase.core.ui.theme.Dimens
import id.homebase.core.util.isExpandedLayout
import id.homebase.core.util.usesPointerUx
import id.homebase.core.widget.HomebaseVerticalScrollbar
import id.homebase.core.widget.MinimalSearchTextField
import id.homebase.core.widget.rememberTabSlideFade
import id.homebase.resources.MR
import id.homebase.resources.action_retry
import id.homebase.resources.app_name
import id.homebase.resources.chat_archived_chats
import id.homebase.resources.chat_archived_chats_empty
import id.homebase.resources.chat_filter_by_unread_clear_button
import id.homebase.resources.chat_filter_by_unread_description
import id.homebase.resources.chat_initial_sync_failed
import id.homebase.resources.chat_message_camera
import id.homebase.resources.chat_new_conversation
import id.homebase.resources.chat_options
import id.homebase.resources.chat_search_empty_description
import id.homebase.resources.chat_search_placeholder
import id.homebase.resources.chat_search_result_empty
import id.homebase.resources.loading
import id.homebase.resources.menu_back
import id.homebase.resources.remove
import id.homebase.resources.search
import kotlin.uuid.Uuid
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun Modifier.paneTrailingEdge(): Modifier {
    val twoPaneWindow = isExpandedLayout()
    val paneEdgeColor = MaterialTheme.colorScheme.outlineVariant
    return drawWithContent {
        drawContent()
        if (!twoPaneWindow) return@drawWithContent
        val stroke = 1.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Rtl) stroke / 2f
        else size.width - stroke / 2f
        drawLine(
            color = paneEdgeColor,
            start = Offset(x, 0f),
            end = Offset(x, size.height),
            strokeWidth = stroke,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
fun ConversationListPane(
    uiState: ConversationListUiState,
    searchTextState: TextFieldState,
    searchFocusRequester: FocusRequester? = null,
    archivedUiState: ArchivedConversationsUiState = ArchivedConversationsUiState(),
    listPaneVisible: Boolean = true,
    newUserWelcome: (@Composable () -> Unit)? = null,
    onProfileClick: () -> Unit,
    onUiAction: (ConversationListUiAction) -> Unit,
) {
    val twoPaneWindow = isExpandedLayout()
    val persistentSearch = usesPointerUx() && !uiState.showArchived
    val searchActive = isSearchingConversations(uiState, searchTextState)
    val paneContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val topBarState = rememberTopAppBarState()
    val scrollBehavior = TopAppBarDefaults.pinnedScrollBehavior(topBarState)
    val listState = rememberLazyListState()
    // Its own state, so opening Archived neither lands mid-list nor costs the main list its place.
    val archivedListState = rememberLazyListState()
    // A fresh state per search, so the next one doesn't open where the last was scrolled.
    val searchListState = rememberSaveable(searchActive && uiState.searchContent != null, saver = LazyListState.Saver) {
        LazyListState()
    }
    val enterFade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val exitFade = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val resize = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    val tabSlideFade = rememberTabSlideFade()
    val focusRequesterNone = remember { FocusRequester() }
    val focusRequesterSearch = remember { FocusRequester() }
    var showMenu by remember { mutableStateOf(false) }
    val capture = rememberChatListCapture(onUiAction)

    val rows = (uiState.conversationsContent as? ConversationListContentState.Items)?.list

    // Null while the LazyColumn is showing something other than the conversation list — the
    // archived thread list or search results, whose #1 row is not comparable to the list's.
    val topConversationId = if (searchActive || uiState.showArchived) null else rows?.let(::resolveTopConversationId)

    StayAtTop(archivedListState, firstRow = archivedUiState.conversations.firstOrNull()?.conversation?.id)
    // The unread filter's chip is above the rows.
    StayAtTop(listState, firstRow = if (uiState.filterByUnread) UNREAD_FILTER else rows?.firstOrNull()?.listKey)

    // The saved scroll position is an index, so a list that reordered while the user was away
    // restores them onto a different conversation. Land at the top instead, once per return,
    // whenever the #1 conversation is no longer the one they last saw.
    var checkTopOnReturn by remember { mutableStateOf(true) }
    LaunchedEffect(listPaneVisible) { if (listPaneVisible) checkTopOnReturn = true }
    LifecycleEventEffect(Lifecycle.Event.ON_START) { checkTopOnReturn = true }
    LaunchedEffect(checkTopOnReturn, listPaneVisible, topConversationId) {
        if (!checkTopOnReturn || !listPaneVisible || topConversationId == null) {
            return@LaunchedEffect
        }
        checkTopOnReturn = false
        if (shouldScrollToTop(uiState.listTopSnapshotId, topConversationId, listState.isAtTop)) {
            listState.requestScrollToItem(0)
        }
        onUiAction(ConversationListUiAction.SnapshotListTop)
    }

    // Request focus on box element to prevent soft keyboard popping up
    LaunchedEffect(Unit) { focusRequesterNone.requestFocus() }
    LaunchedEffect(uiState.isSearchActive) {
        if (uiState.isSearchActive) {
            focusRequesterSearch.requestFocus()
        }
    }

    @Suppress("DEPRECATION") BackHandler(enabled = uiState.isSearchActive) {
        onUiAction(ConversationListUiAction.SearchBackClicked)
        searchTextState.clearText()
    }

    BoxWithConstraints(modifier = Modifier.focusRequester(focusRequesterNone).focusable()) {
        val iconOnlyMode by derivedStateOf { maxWidth <= 96.dp }
        Scaffold(
            modifier = Modifier
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .paneTrailingEdge(),
            topBar = {
                if (uiState.showArchived) {
                    TopAppBar(
                        scrollBehavior = scrollBehavior,
                        title = {
                            Text(stringResource(MR.string.chat_archived_chats))
                        },
                        navigationIcon = {
                            IconButton(onClick = { onUiAction(ConversationListUiAction.ArchiveBackClicked) }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(MR.string.menu_back)
                                )
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = paneContainerColor,
                            scrolledContainerColor = paneContainerColor,
                        ),
                    )
                } else if (!iconOnlyMode) {
                    Column {
                        TopAppBar(title = {
                            Box(modifier = Modifier.fillMaxWidth()) {
                                // Title row - keep it in place but fade out
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    AnimatedVisibility(
                                        visible = !uiState.isSearchActive,
                                        enter = fadeIn(enterFade),
                                        exit = fadeOut(exitFade)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            uiState.ownerSession?.let { session ->
                                                OwnerAvatar(
                                                    odinId = session.odinId,
                                                    profileImageData = null,
                                                    initials = session.initials(),
                                                    connectionStatus = uiState.connectionStatus,
                                                    driveIsSyncing = uiState.driveIsSyncing,
                                                    hasDriveError = uiState.hasDriveError,
                                                    needsAttention = uiState.needsAttention,
                                                    options = AvatarOptions(
                                                        size = 32.dp, fontSize = 12.sp, onClick = {
                                                            onProfileClick()
                                                        }),
                                                    animatedVisibilityScope = this@AnimatedVisibility,
                                                    sharedTransitionScope = null,
                                                )
                                            }

                                            Spacer(modifier = Modifier.width(16.dp))

                                            Text(
                                                text = stringResource(MR.string.app_name),
                                                style = MaterialTheme.typography.titleLarge,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1,
                                                modifier = Modifier.weight(1f, fill = false),
                                                autoSize = TextAutoSize.StepBased(
                                                    minFontSize = 14.sp,
                                                    maxFontSize = 22.sp,
                                                )
                                            )
                                            Spacer(modifier = Modifier.width(8.dp))
                                        }
                                    }
                                }
                                // Search field - positioned absolutely on top
                                // Qualified: the wrapping Column's overload would otherwise win
                                // here, and @LayoutScopeMarker then rejects the outer receiver.
                                androidx.compose.animation.AnimatedVisibility(
                                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxWidth()
                                        .padding(end = 16.dp),
                                    visible = uiState.isSearchActive,
                                    enter = fadeIn(enterFade) + expandHorizontally(
                                        animationSpec = resize, expandFrom = Alignment.End
                                    ),
                                    exit = fadeOut(exitFade) + shrinkHorizontally(
                                        animationSpec = resize, shrinkTowards = Alignment.End
                                    )
                                ) {
                                    MinimalSearchTextField(
                                        textFieldState = searchTextState,
                                        modifier = Modifier.fillMaxWidth()
                                            .focusRequester(focusRequesterSearch),
                                        placeHolderText = stringResource(
                                            MR.string.chat_search_placeholder
                                        ),
                                        showBackButton = true,
                                        onBackButtonClick = {
                                            onUiAction(
                                                ConversationListUiAction.SearchBackClicked
                                            )
                                            searchTextState.clearText()
                                        })
                                }
                            }
                        }, actions = {
                            if (twoPaneWindow) {
                                FilledTonalIconButton(
                                    onClick = {
                                        onUiAction(
                                            ConversationListUiAction.NewConversationClicked
                                        )
                                    },
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    ),
                                ) {
                                    Icon(
                                        imageVector = FeatherEdit,
                                        contentDescription = stringResource(
                                            MR.string.chat_new_conversation
                                        ),
                                        // Feather artwork runs to the edge of its 24dp viewport;
                                        // Material glyphs keep a keyline, so match their ink, not
                                        // their nominal size.
                                        modifier = Modifier.size(20.dp),
                                    )
                                }
                            }
                            // Shrinks as well as fades: the actions bound the title slot the search
                            // field fills, so a fade-only exit snaps the field wider when it ends.
                            AnimatedVisibility(
                                visible = !uiState.isSearchActive,
                                enter = fadeIn(enterFade) + expandHorizontally(resize, expandFrom = Alignment.End),
                                exit = fadeOut(exitFade) + shrinkHorizontally(resize, shrinkTowards = Alignment.End),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    // One pin, either direction (#1012): I'm sharing with anyone OR anyone
                                    // is sharing with me. Tapping opens the live map.
                                    LiveShareIndicator(
                                        untilMs = uiState.liveSharePinAnyUntilMs,
                                        onClick = {
                                            onUiAction(ConversationListUiAction.OpenLiveLocationMap)
                                        },
                                    )
                                    if (!persistentSearch) {
                                        IconButton(
                                            onClick = {
                                                onUiAction(
                                                    ConversationListUiAction.SearchClicked
                                                )
                                            },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Search,
                                                contentDescription = stringResource(MR.string.search),
                                            )
                                        }
                                    }
                                    Box {
                                        IconButton(onClick = { showMenu = true }) {
                                            Icon(
                                                imageVector = Icons.Default.MoreVert,
                                                contentDescription = stringResource(
                                                    MR.string.chat_options
                                                )
                                            )
                                        }
                                        ConversationListMenu(
                                            showMenu = showMenu,
                                            dismissMenu = { showMenu = false },
                                            isFilteringUnread = uiState.filterByUnread,
                                            onMarkAllAsRead = {
                                                // TODO
                                                showMenu = false
                                            },
                                            onFilterUnread = {
                                                onUiAction(
                                                    ConversationListUiAction.FilterByUnreadClicked
                                                )
                                                showMenu = false
                                            },
                                            onClearFilterUnread = {
                                                onUiAction(
                                                    ConversationListUiAction.ClearFilterByUnreadClicked
                                                )
                                                showMenu = false
                                            },
                                            onSettings = {
                                                onProfileClick()
                                                showMenu = false
                                            })
                                    }
                                }
                            }
                        }, scrollBehavior = scrollBehavior,
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = paneContainerColor,
                                scrolledContainerColor = paneContainerColor,
                            ))
                        if (persistentSearch) {
                            MinimalSearchTextField(
                                textFieldState = searchTextState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = Dimens.Spacing.gutter,
                                        end = Dimens.Spacing.gutter,
                                        bottom = Dimens.Spacing.item,
                                    )
                                    .then(
                                        searchFocusRequester?.let { Modifier.focusRequester(it) }
                                            ?: Modifier
                                    )
                                    .onPreviewKeyEvent { keyEvent ->
                                        if (keyEvent.type == KeyEventType.KeyDown &&
                                            keyEvent.key == Key.Escape &&
                                            searchTextState.text.isNotEmpty()
                                        ) {
                                            searchTextState.clearText()
                                            true
                                        } else {
                                            false
                                        }
                                    },
                                placeHolderText = stringResource(MR.string.chat_search_placeholder),
                            )
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Spacer(modifier = Modifier.height(16.dp))
                        IconButton(
                            onClick = {
                                onUiAction(ConversationListUiAction.NewConversationClicked)
                            }) {
                            Icon(
                                imageVector = FeatherEdit,
                                contentDescription = stringResource(MR.string.chat_new_conversation)
                            )
                        }
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                }
            },
            floatingActionButton = {
                if (!iconOnlyMode && !twoPaneWindow && !uiState.showArchived && !searchActive) {
                    ChatListActionButtons(
                        showCamera = !usesPointerUx(),
                        onCameraClick = capture.openCameraFrom,
                        onNewChatClick = { onUiAction(ConversationListUiAction.NewConversationClicked) },
                    )
                }
            },
            containerColor = paneContainerColor,
        ) { innerPadding ->
            AnimatedContent(
                targetState = uiState.showArchived,
                transitionSpec = {
                    tabSlideFade.transform(targetState)
                },
            ) { archived ->
                Box {
                    val listSettled = uiState.conversationsContent !is ConversationListContentState.Loading &&
                        !(uiState.conversationsContent is ConversationListContentState.Empty && uiState.initialSyncFailed)
                    val searchContent = uiState.searchContent?.takeIf { searchActive && listSettled }
                    val content = searchContent ?: uiState.conversationsContent
                    val shownListState = when {
                        archived -> archivedListState
                        searchContent != null -> searchListState
                        else -> listState
                    }
                    LazyColumn(
                        modifier = Modifier.fillMaxSize().padding(innerPadding)
                            .consumeWindowInsets(innerPadding),
                        state = shownListState,
                    ) {
                        if (archived) {
                            archivedConversationItems(
                                archivedUiState = archivedUiState,
                                selectedConversationId = uiState.selectedConversationId,
                                iconOnlyMode = iconOnlyMode,
                                onUiAction = onUiAction,
                            )
                            return@LazyColumn
                        }
                        if (uiState.filterByUnread) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    InputChip(
                                        onClick = {
                                            onUiAction(
                                                ConversationListUiAction.ClearFilterByUnreadClicked
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = stringResource(
                                                    MR.string.chat_filter_by_unread_description
                                                )
                                            )
                                        },
                                        selected = true,
                                        trailingIcon = {
                                            Icon(
                                                Icons.Default.Close,
                                                contentDescription = stringResource(MR.string.remove),
                                                // Modifier.size(InputChipDefaults.AvatarSize)
                                            )
                                        },
                                    )
                                }
                            }
                        }
                        when (content) {
                            is ConversationListContentState.Loading -> {
                                item {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        CircularProgressIndicator()
                                        Spacer(modifier = Modifier.height(16.dp))
                                        Text(
                                            text = stringResource(
                                                MR.string.loading
                                            ),
                                            modifier = Modifier.padding(24.dp),
                                        )
                                    }
                                }
                            }

                            is ConversationListContentState.Empty -> if (uiState.initialSyncFailed) {
                                item {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        Text(
                                            text = stringResource(MR.string.chat_initial_sync_failed),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.padding(horizontal = 24.dp),
                                        )
                                        TextButton(
                                            onClick = { onUiAction(ConversationListUiAction.RetryInitialSync) },
                                        ) {
                                            Text(text = stringResource(MR.string.action_retry))
                                        }
                                    }
                                }
                            } else if (!uiState.welcomesNewUser) {
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                MR.string.chat_search_empty_description
                                            ),
                                            modifier = Modifier.padding(24.dp),
                                        )
                                    }
                                }
                            }

                            is ConversationListContentState.EmptySearch -> {
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                                        horizontalArrangement = Arrangement.Center,
                                    ) {
                                        Text(
                                            text = stringResource(
                                                MR.string.chat_search_result_empty,
                                                content.query
                                            )
                                        )
                                    }
                                }
                            }

                            is ConversationListContentState.Items -> {
                                items(
                                    content.list,
                                    key = { it.listKey },
                                    // Conversation rows, message-search hits and headers are three
                                    // different shapes; without a contentType the list tries to reuse
                                    // one as another and rebuilds the composition instead. See the
                                    // matching note on the message list in ConversationContent.kt.
                                    contentType = { listItem ->
                                        when (listItem) {
                                            is ConversationListContentModel.Conversation -> "conversation"
                                            is ConversationListContentModel.Message -> "message"
                                            is ConversationListContentModel.Header -> "header"
                                        }
                                    }
                                ) { listItem ->
                                    Box(modifier = Modifier.animateItem()) {
                                        ConversationLisContentItem(
                                            listItem = listItem,
                                            selectedConversationId = uiState.selectedConversationId,
                                            iconOnlyMode = iconOnlyMode,
                                            // Search results are a tap target, not a swipe target.
                                            allowSwipeActions = !searchActive,
                                            // Live search text drives the highlight in
                                            // message-search rows; empty when not searching.
                                            searchQuery = if (searchActive)
                                                searchTextState.text.toString()
                                            else "",
                                            onUiAction = onUiAction,
                                        )
                                    }
                                }
                            }
                        }

                        if (newUserWelcome != null) {
                            item(key = NEW_USER_WELCOME) {
                                // The bottom room keeps the last button clear of the floating ones.
                                Box(Modifier.animateItem().padding(start = 24.dp, end = 24.dp, top = 32.dp, bottom = 152.dp)) {
                                    newUserWelcome()
                                }
                            }
                        }

                        if (uiState.archivedCount > 0 && !searchActive) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    TextButton(
                                        onClick = {
                                            onUiAction(ConversationListUiAction.ShowArchivedMessagesClicked)
                                        },
                                    ) {
                                        Text(text = stringResource(MR.string.chat_archived_chats) + " (${uiState.archivedCount})")
                                    }
                                }
                            }
                        }

                        if (uiState.filterByUnread) {
                            item {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                                    horizontalArrangement = Arrangement.Center,
                                ) {
                                    ElevatedButton(
                                        onClick = {
                                            onUiAction(
                                                ConversationListUiAction.ClearFilterByUnreadClicked
                                            )
                                        },
                                        colors = ButtonDefaults.elevatedButtonColors(
                                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                        ),
                                    ) {
                                        Text(
                                            text = stringResource(
                                                MR.string.chat_filter_by_unread_clear_button
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        item { Spacer(modifier = Modifier.height(72.dp)) }
                    }
                    HomebaseVerticalScrollbar(
                        modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                        state = shownListState
                    )
                }
            }
        }
    }
}

private fun LazyListScope.archivedConversationItems(
    archivedUiState: ArchivedConversationsUiState,
    selectedConversationId: Uuid?,
    iconOnlyMode: Boolean,
    onUiAction: (ConversationListUiAction) -> Unit,
) {
    if (archivedUiState.isLoading) {
        item {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                CircularProgressIndicator()
            }
        }
        return
    }
    if (archivedUiState.conversations.isEmpty()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 24.dp),
                horizontalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = stringResource(MR.string.chat_archived_chats_empty),
                    modifier = Modifier.padding(24.dp),
                )
            }
        }
        return
    }
    items(
        archivedUiState.conversations,
        key = { it.conversation.id },
        contentType = { "conversation" },
    ) { conversation ->
        Box(modifier = Modifier.animateItem()) {
            ConversationLisContentItem(
                listItem = ConversationListContentModel.Conversation(conversation),
                selectedConversationId = selectedConversationId,
                iconOnlyMode = iconOnlyMode,
                searchQuery = "",
                onUiAction = onUiAction,
            )
        }
    }
}

@Composable
fun ConversationLisContentItem(
    listItem: ConversationListContentModel,
    selectedConversationId: Uuid?,
    iconOnlyMode: Boolean,
    searchQuery: String,
    onUiAction: (ConversationListUiAction) -> Unit,
    allowSwipeActions: Boolean = true,
) {
    when (listItem) {
        is ConversationListContentModel.Header -> {
            Text(
                text = stringResource(listItem.resource),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 2,
                autoSize = TextAutoSize.StepBased(
                    minFontSize = 12.sp,
                    maxFontSize = 16.sp,
                ),
            )
        }

        is ConversationListContentModel.Conversation -> {
            if (iconOnlyMode) {
                ConversationAvatarItem(
                    conversation = listItem.conversation.conversation,
                    onClick = {
                        onUiAction(
                            ConversationListUiAction.ConversationClicked(
                                listItem.conversation.conversation.id, null
                            )
                        )
                    },
                    isSelected = listItem.conversation.conversation.id == selectedConversationId,
                )
            } else {
                ConversationItem(
                    enrichedData = listItem.conversation,
                    onClick = {
                        onUiAction(
                            ConversationListUiAction.ConversationClicked(
                                listItem.conversation.conversation.id,
                                null
                            )
                        )
                    },
                    onContactClick = {
                        onUiAction(ConversationListUiAction.ShowConversationSettings(listItem.conversation.conversation))
                    },
                    onArchiveClick = {
                        val convo = listItem.conversation.conversation
                        if (convo.conversationState == ConversationState.Archived) {
                            onUiAction(ConversationListUiAction.UnarchiveConversation(convo.id))
                        } else {
                            onUiAction(ConversationListUiAction.ArchiveConversation(convo.id))
                        }
                    },
                    onTogglePinClick = {
                        onUiAction(ConversationListUiAction.TogglePinConversation(listItem.conversation.conversation.id))
                    },
                    onMarkAsReadClick = {
                        onUiAction(
                            ConversationListUiAction.MarkAsRead(
                                listItem.conversation.conversation.id,
                                messages = null,
                            )
                        )
                    },

                    isSelected = listItem.conversation.conversation.id == selectedConversationId,
                    allowSwipeActions = allowSwipeActions,
                )
            }
        }

        is ConversationListContentModel.Message -> {
            MessageSearchItem(
                memberName = listItem.message.displayName,
                message = listItem.message.content,
                searchQuery = searchQuery,
                contactOdinId = listItem.message.originalAuthor,
                timestamp = listItem.message.userDate,
                onClick = {
                    onUiAction(
                        ConversationListUiAction.ConversationClicked(
                            listItem.message.conversationId, listItem.message.id
                        )
                    )
                },
                onContactClick = { odinId ->
                    onUiAction(ConversationListUiAction.ShowContactInfo(odinId.domainName))
                },
            )
        }
    }
}

private val ActionButtonSize = 56.dp
private val ActionButtonSpacing = 16.dp
private val ActionButtonShapes = IconButtonShapes(shape = RoundedCornerShape(18.dp), pressedShape = RoundedCornerShape(12.dp))

// Signal's MainFloatingActionButtons: two equal tonal buttons on one centre line, the camera sliding out of the compose button.
@Composable
private fun ChatListActionButtons(showCamera: Boolean, onCameraClick: (Rect) -> Unit, onNewChatClick: () -> Unit) {
    val stackHeight = ActionButtonSize * 2 + ActionButtonSpacing
    val stackHeightPx = with(LocalDensity.current) { stackHeight.roundToPx() }
    val fromPrimary = { height: Int -> stackHeightPx - height }
    Box(Modifier.height(stackHeight)) {
        val cameraShown = remember { MutableTransitionState(false) }.apply { targetState = showCamera }
        AnimatedVisibility(
            visibleState = cameraShown,
            modifier = Modifier.align(Alignment.TopCenter),
            enter = slideInVertically(MaterialTheme.motionScheme.defaultSpatialSpec(), fromPrimary),
            exit = slideOutVertically(MaterialTheme.motionScheme.fastSpatialSpec(), fromPrimary),
        ) {
            val elevation by transition.animateDp { if (it == EnterExitState.Visible) 4.dp else 0.dp }
            var bounds by remember { mutableStateOf<Rect?>(null) }
            ActionButton(
                onClick = { bounds?.let(onCameraClick) },
                elevation = elevation,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ),
                modifier = Modifier
                    .onGloballyPositioned { bounds = it.boundsInWindow() }
                    .testTag("chat_list_camera_button"),
            ) {
                Icon(Icons.Default.PhotoCamera, contentDescription = stringResource(MR.string.chat_message_camera))
            }
        }
        ActionButton(onClick = onNewChatClick, elevation = 4.dp, modifier = Modifier.align(Alignment.BottomCenter)) {
            Icon(Icons.Outlined.Edit, contentDescription = stringResource(MR.string.chat_new_conversation))
        }
    }
}

@Composable
private fun ActionButton(
    onClick: () -> Unit,
    elevation: Dp,
    modifier: Modifier = Modifier,
    colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(),
    content: @Composable () -> Unit,
) {
    FilledTonalIconButton(
        onClick = onClick,
        shapes = ActionButtonShapes,
        colors = colors,
        modifier = modifier.size(ActionButtonSize).shadow(elevation, ActionButtonShapes.shape),
        content = content,
    )
}

private const val UNREAD_FILTER = "unread-filter"
private const val NEW_USER_WELCOME = "new-user-welcome"

private val ConversationListContentModel.listKey: Any
    get() = when (this) {
        is ConversationListContentModel.Conversation -> conversation.conversation.id
        is ConversationListContentModel.Message -> message.id
        is ConversationListContentModel.Header -> resource.key
    }

/** On a desktop the search field is always there, so typing in it is what starts a search. */
@Composable
internal fun isSearchingConversations(uiState: ConversationListUiState, searchTextState: TextFieldState): Boolean {
    val typing by remember(searchTextState) { derivedStateOf { searchTextState.text.isNotEmpty() } }
    return uiState.isSearchActive || (usesPointerUx() && !uiState.showArchived && typing)
}
