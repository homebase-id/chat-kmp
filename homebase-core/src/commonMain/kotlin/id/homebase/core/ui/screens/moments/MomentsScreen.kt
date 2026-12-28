package id.homebase.core.ui.screens.moments

import id.homebase.api.client.drives.files.PayloadDescriptor
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import id.homebase.api.common.OdinId
import id.homebase.chat.moments.momentHeroKey
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsSource
import id.homebase.core.moments.services.MomentsVideoSession
import id.homebase.core.media.subsample.landed
import id.homebase.core.ui.navigation.LocalNavAnimatedVisibilityScope
import id.homebase.core.ui.navigation.navSharedBounds
import id.homebase.core.ui.navigation.navSharedCover
import id.homebase.core.ui.screens.moments.widget.MomentDatePill
import id.homebase.core.ui.screens.moments.widget.MomentInlineVideoTile
import id.homebase.core.ui.screens.moments.widget.MomentMediaGallery
import id.homebase.core.ui.screens.moments.widget.SenderAvatarBadge
import id.homebase.core.ui.screens.moments.widget.MaxFeedMediaAspect
import id.homebase.core.ui.screens.moments.widget.aspectRatioFor
import id.homebase.core.ui.screens.moments.widget.feedMediaMaxHeight
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.material3.SnackbarHostState
import id.homebase.core.util.StayAtTop
import id.homebase.resources.moments_chat_moment_unavailable
import androidx.compose.foundation.layout.navigationBarsPadding
import org.jetbrains.compose.resources.getString
import androidx.compose.material3.SnackbarHost
import id.homebase.core.util.isDesktopOrWeb
import id.homebase.resources.MR
import kotlin.time.Instant
import kotlin.uuid.Uuid
import id.homebase.resources.moments_label
import id.homebase.resources.moments_empty_none
import id.homebase.resources.you
import id.homebase.resources.menu_back
import id.homebase.resources.moments_post_open
import id.homebase.resources.moments_welcome
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun MomentsAdaptiveContent(
    uiState: MomentsFeedUiState,
    onOpenMoment: (momentId: String, payloadKey: String?) -> Unit,
    onAddReaction: (Uuid, String) -> Unit,
    momentsSource: MomentsSource,
    detailPane: @Composable (Uuid) -> Unit,
    header: @Composable (Modifier) -> Unit,
    onFeedPaneWidthChange: (Dp) -> Unit = {},
    initialMomentIds: List<Uuid> = emptyList(),
    onInitialMomentMissing: () -> Unit = {},
    onMomentsShown: (List<MomentFeedItem>) -> Unit = {},
) {
    val listState = rememberLazyListState()
    var initialMomentOpened by rememberSaveable { mutableStateOf(false) }
    // Follows the stored width, and leads it during a drag so the store is written once per gesture.
    var feedPaneWidth by remember(uiState.feedPaneWidth) { mutableStateOf(uiState.feedPaneWidth) }
    var selectedMomentId by remember { mutableStateOf<Uuid?>(null) }
    val momentIds = remember(uiState.moments) { uiState.moments.map { it.id } }
    val initial = if (initialMomentOpened) {
        InitialMoment.None
    } else {
        initialMoment(initialMomentIds, momentIds, uiState.isLoading, uiState.loadFailed)
    }
    val effectiveSelectedId = remember(selectedMomentId, momentIds, initial) {
        MomentsLayoutSpec.resolveSelection((initial as? InitialMoment.Open)?.id ?: selectedMomentId, momentIds)
    }
    // Opened at a moment, that one stays in view.
    StayAtTop(listState, firstRow = momentIds.firstOrNull().takeIf { initialMomentIds.isEmpty() })
    // Applied before the frame is measured, not in an effect: the first frame with the moments is already at
    // the one asked for, in the list and in the pane. A request, not scrollToItem, so nothing remeasures here.
    SideEffect {
        when (initial) {
            InitialMoment.None, InitialMoment.Wait -> Unit
            InitialMoment.Missing -> onInitialMomentMissing().also { initialMomentOpened = true }
            is InitialMoment.Open -> {
                initialMomentOpened = true
                selectedMomentId = initial.id
                listState.requestScrollToItem(momentIds.indexOf(initial.id))
            }
        }
    }

    val momentsShown by rememberUpdatedState(onMomentsShown)
    // By key from the last layout, not by index: a moment synced in on top hasn't been drawn yet.
    LaunchedEffect(listState, uiState.moments) {
        val byKey = uiState.moments.associateBy { it.id.toString() }
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { byKey[it.key] } }
            .collect { shown -> if (shown.isNotEmpty()) momentsShown(shown) }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val availableWidth = maxWidth
        // A moment asked for keeps the pane through the read, so the layout doesn't split once it lands.
        val showPane = (momentIds.isNotEmpty() || (uiState.isLoading && initial == InitialMoment.Wait)) &&
            MomentsLayoutSpec.showsDetailPane(availableWidth)
        val wide = availableWidth >= MomentsLayoutSpec.FeedMaxWidth
        // Pins the default so a newly synced moment cannot swap the pane mid-draft.
        LaunchedEffect(showPane, momentIds) {
            if (showPane) MomentsLayoutSpec.resolveSelection(selectedMomentId, momentIds)?.let { selectedMomentId = it }
        }
        val feed: @Composable (Modifier) -> Unit = { feedModifier ->
            CompactMomentsLayout(
                moments = uiState.moments,
                isLoading = uiState.isLoading,
                selfOdinId = uiState.ownerSession?.odinId,
                onOpenMoment = if (showPane) {
                    { id, _ -> selectedMomentId = Uuid.parse(id) }
                } else {
                    onOpenMoment
                },
                onAddReaction = onAddReaction,
                momentsSource = momentsSource,
                listState = listState,
                selectedMomentId = if (showPane) effectiveSelectedId else null,
                feedPlays = !showPane,
                wide = wide,
                header = header,
                columnInset = if (showPane) {
                    0.dp
                } else {
                    MomentsLayoutSpec.feedColumnInset(availableWidth)
                },
                modifier = feedModifier,
            )
        }
        val motion = MaterialTheme.motionScheme
        val feedPaneRange = MomentsLayoutSpec.feedPaneWidthRange(availableWidth)
        val shownFeedPaneWidth = MomentsLayoutSpec.feedPaneWidth(availableWidth, feedPaneWidth)
        // One Row for both layouts: moving the feed between call sites would dispose its open sheet mid-layout.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .then(if (showPane) Modifier.background(MaterialTheme.colorScheme.background) else Modifier),
        ) {
            feed(
                if (showPane) {
                    Modifier
                        .width(shownFeedPaneWidth)
                        .fillMaxHeight()
                } else {
                    Modifier.fillMaxSize()
                },
            )
            if (showPane) {
                MomentsPaneDivider(
                    feedWidth = shownFeedPaneWidth,
                    range = feedPaneRange,
                    onResizeBy = { delta ->
                        val from = MomentsLayoutSpec.feedPaneWidth(availableWidth, feedPaneWidth)
                        feedPaneWidth = MomentsLayoutSpec.feedPaneWidth(availableWidth, from + delta)
                    },
                    onResizeFinished = { feedPaneWidth?.let(onFeedPaneWidthChange) },
                    modifier = Modifier.windowInsetsPadding(
                        WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Bottom),
                    ),
                )
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(
                                WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom,
                            ),
                        )
                        .padding(
                            top = MomentsLayoutSpec.DetailPaneMargin,
                            end = MomentsLayoutSpec.DetailPaneMargin,
                            bottom = MomentsLayoutSpec.DetailPaneMargin,
                        )
                        .clip(MaterialTheme.shapes.extraLarge)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                ) {
                    AnimatedContent(
                        targetState = effectiveSelectedId,
                        modifier = Modifier.fillMaxSize(),
                        transitionSpec = {
                            fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                        },
                    ) { momentId ->
                        if (momentId != null) detailPane(momentId)
                    }
                }
            }
        }
    }
}

/**
 * Hosts the docked detail pane for the selected moment. The detail view model
 * reads its moment id once at construction, so each selection needs a fresh
 * instance; the disposable store clears it as soon as the selection changes,
 * so clicking through moments does not accumulate view models.
 */
@Composable
private fun MomentDetailPaneHost(momentId: Uuid, momentsSource: MomentsSource) {
    DisposableViewModelStoreOwner {
        val detailVm: MomentDetailViewModel = koinViewModel(
            key = "moment-detail-pane-$momentId",
        ) { parametersOf(momentId, null, momentsSource) }
        MomentDetailPane(
            viewModel = detailVm,
            // The pane is the only player in this layout; desktop keeps playback manual.
            isActivePage = !isDesktopOrWeb(),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactMomentsLayout(
    moments: List<MomentFeedItem>,
    isLoading: Boolean,
    selfOdinId: OdinId?,
    onOpenMoment: (momentId: String, payloadKey: String?) -> Unit,
    onAddReaction: (Uuid, String) -> Unit,
    momentsSource: MomentsSource,
    listState: LazyListState,
    selectedMomentId: Uuid?,
    feedPlays: Boolean,
    wide: Boolean,
    header: @Composable (Modifier) -> Unit,
    columnInset: Dp,
    modifier: Modifier = Modifier,
) {
    val openLabel = stringResource(MR.string.moments_post_open)
    Scaffold(
        modifier = modifier,
        topBar = {
            header(Modifier.padding(horizontal = columnInset))
        },
    ) { innerPadding ->
        val contentModifier = Modifier
            .fillMaxSize()
            .consumeWindowInsets(innerPadding)
            .padding(innerPadding)
        if (moments.isEmpty()) {
            if (isLoading) {
                // A quick read would flash it during the open.
                Box(modifier = contentModifier, contentAlignment = Alignment.Center) { if (rememberIsSlow()) LoadingIndicator() }
            } else {
                EmptyMomentsState(wide = wide, modifier = contentModifier)
            }
        } else {
            Box(modifier = contentModifier, contentAlignment = Alignment.TopCenter) {
                MomentsFeedList(
                    moments = moments,
                    selfOdinId = selfOdinId,
                    onOpenMoment = onOpenMoment,
                    onAddReaction = onAddReaction,
                    openLabel = openLabel,
                    selectedMomentId = selectedMomentId,
                    feedPlays = feedPlays,
                    capMediaHeight = wide,
                    listState = listState,
                    momentsSource = momentsSource,
                    modifier = Modifier.fillMaxHeight().widthIn(max = MomentsLayoutSpec.FeedMaxWidth).fillMaxWidth(),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MomentsFeedList(
    moments: List<MomentFeedItem>,
    selfOdinId: OdinId?,
    onOpenMoment: (momentId: String, payloadKey: String?) -> Unit,
    onAddReaction: (Uuid, String) -> Unit,
    openLabel: String,
    selectedMomentId: Uuid?,
    // False beside the docked pane, which is then the only player: no second surface, no doubled audio.
    feedPlays: Boolean,
    capMediaHeight: Boolean = false,
    momentsSource: MomentsSource,
    listState: LazyListState,
    modifier: Modifier = Modifier,
) {
    var playingMomentId by remember { mutableStateOf<Uuid?>(null) }
    // Which moment (if any) has its "who reacted" roster open. Null = closed.
    // Opened by long-pressing a reaction toggle on a feed card.
    var reactionsMomentId by remember { mutableStateOf<Uuid?>(null) }
    // Session-scoped mute state: a Koin singleton so it survives navigating
    // away from the moments tab and back. Default muted on every fresh app
    // launch (Instagram-style); once the user unmutes, every subsequent
    // autoplay in this session follows.
    val videoSession = koinInject<MomentsVideoSession>()
    val isMuted by videoSession.isMuted.collectAsStateWithLifecycle()

    // Precompute the set of moments that have *any* video payload — we only
    // ever autoplay cards backed by a video. Recomputes when the feed list
    // changes (new posts, deletions); a single membership-test per scroll
    // frame is fine.
    val videoMomentIds = remember(moments) {
        moments.asSequence()
            .filter { m ->
                m.payloads.any { it.isVideo() }
            }
            .map { it.id.toString() }
            .toSet()
    }

    // Autoplay driver: the most-centred *video* moment in the viewport
    // becomes the playing one. snapshotFlow already dedups via structural
    // equality, so no extra distinctUntilChanged — emissions only happen
    // when the active key actually changes (see UI_CODE.md on the
    // double-equality-check trap).
    //
    // Disabled on desktop: on a pointer-driven window the feed shouldn't start
    // playing videos on its own as the user scrolls — a tap opens the moment full
    // screen, where it plays.
    //
    // Held while a navigation runs: the moment opening or closing over the feed plays the clip itself.
    val navSettled = LocalNavAnimatedVisibilityScope.current.landed
    val feedAutoplayEnabled = feedPlays && !isDesktopOrWeb() && navSettled
    LaunchedEffect(listState, videoMomentIds, feedAutoplayEnabled) {
        if (!feedAutoplayEnabled) {
            playingMomentId = null
            return@LaunchedEffect
        }
        snapshotFlow {
            val info = listState.layoutInfo
            if (info.visibleItemsInfo.isEmpty() || videoMomentIds.isEmpty()) return@snapshotFlow null
            val viewportCenter =
                (info.viewportStartOffset + info.viewportEndOffset) / 2
            info.visibleItemsInfo
                .filter { (it.key as? String) in videoMomentIds }
                .minByOrNull {
                    kotlin.math.abs((it.offset + it.size / 2) - viewportCenter)
                }
                ?.key as? String
        }.collect { activeKey ->
            playingMomentId = activeKey?.let {
                runCatching { Uuid.parse(it) }.getOrNull()
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        contentPadding = PaddingValues(
            top = 8.dp,
            bottom = if (capMediaHeight) MomentsLayoutSpec.FeedBottomPadding else 8.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        items(moments, key = { it.id.toString() }) { moment ->
            val plays = feedPlays && playingMomentId == moment.id
            MomentPostCard(
                moment = moment,
                selfOdinId = selfOdinId,
                isSelected = moment.id == selectedMomentId,
                onCardClick = { payloadKey -> onOpenMoment(moment.id.toString(), payloadKey) },
                onAddReaction = { emoji -> onAddReaction(moment.id, emoji) },
                capMediaHeight = capMediaHeight,
                onShowReactors = { reactionsMomentId = moment.id },
                onClickLabel = openLabel,
                // playingMomentId is visibility-driven (see snapshotFlow above), so a
                // single-video card autoplays once it is the most-centred video moment.
                isVideoPlaying = plays,
                // autoplayActive feeds the carousel branch: when the card is
                // the active one, the carousel auto-plays whichever video
                // page is currently visible (and pauses when the user swipes
                // to a non-video page or away from this card).
                autoplayActive = plays,
                isMuted = isMuted,
                onToggleMute = videoSession::toggleMuted,
                modifier = Modifier.animateItem(),
            )
        }
    }

    // "Who reacted" roster, raised by long-pressing a reaction toggle. Spins up
    // a throwaway per-moment detail VM so the server-loaded reactor list is
    // fetched and torn down with the sheet.
    val reactorsMomentId = reactionsMomentId
    if (reactorsMomentId != null) {
        MomentReactionsSheetHost(
            momentId = reactorsMomentId,
            momentsSource = momentsSource,
            onDismiss = { reactionsMomentId = null },
        )
    }
}

/**
 * Hosts the timeline's "who reacted" roster for a moment, opened by long-pressing
 * a reaction toggle: a per-moment
 * [MomentDetailViewModel] in a disposable [ViewModelStore], dispatched to
 * [MomentDetailUiAction.OpenReactionsSheet] on open so the reactor list is
 * fetched once and torn down with the sheet. Reuses the detail screen's
 * [ReactionsBottomSheet] so the two surfaces show an identical roster.
 */
@Composable
private fun MomentReactionsSheetHost(
    momentId: Uuid,
    momentsSource: MomentsSource,
    onDismiss: () -> Unit,
) {
    DisposableViewModelStoreOwner {
        val detailVm: MomentDetailViewModel = koinViewModel(
            key = "moment-reactions-sheet-$momentId",
        ) { parametersOf(momentId, null, momentsSource) }
        val uiState by detailVm.uiState.collectAsStateWithLifecycle()
        LaunchedEffect(momentId) {
            detailVm.onAction(MomentDetailUiAction.OpenReactionsSheet)
        }
        if (uiState.showReactionsSheet) {
            ReactionsBottomSheet(
                isLoading = uiState.isReactionsLoading,
                reactions = uiState.reactions,
                onDismiss = {
                    detailVm.onAction(MomentDetailUiAction.DismissReactionsSheet)
                    onDismiss()
                },
            )
        }
    }
}

/**
 * Scopes its [content] to a fresh [ViewModelStore] that is cleared when the
 * content leaves composition. Lets a [koinViewModel] hosted outside the
 * navigation back stack (here, the timeline's reactions sheet) be disposed when
 * it closes instead of living for the whole screen (the default
 * `LocalViewModelStoreOwner` is the screen/back-stack entry, which never
 * clears mid-screen).
 */
@Composable
private fun DisposableViewModelStoreOwner(
    content: @Composable () -> Unit,
) {
    val storeOwner = remember {
        object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
    }
    DisposableEffect(storeOwner) {
        onDispose { storeOwner.viewModelStore.clear() }
    }
    CompositionLocalProvider(LocalViewModelStoreOwner provides storeOwner) {
        content()
    }
}

/** A Timeline card and the full-screen moment it opens grow into each other across the navigation. */
internal fun momentCardKey(momentId: Uuid): String = "moment-card-$momentId"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MomentPostCard(
    moment: MomentFeedItem,
    selfOdinId: OdinId?,
    isSelected: Boolean,
    // Carries the payload key of whichever carousel page was visible at tap
    // time so the detail screen can open at the same page (and resume the
    // playing video where the feed left off). `null` for description-only
    // moments and falls through to "open at page 0" downstream.
    onCardClick: (payloadKey: String?) -> Unit,
    onAddReaction: (emoji: String) -> Unit,
    // Wide windows: keep a tall post within a screenful. Phones keep the natural height.
    capMediaHeight: Boolean,
    // Long-press on a reaction toggle opens the server-loaded "who reacted"
    // roster for this moment — same sheet the detail screen uses.
    onShowReactors: () -> Unit,
    onClickLabel: String,
    isVideoPlaying: Boolean = false,
    autoplayActive: Boolean = false,
    isMuted: Boolean = true,
    onToggleMute: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val selectionMotion = MaterialTheme.motionScheme
    val selectionRing by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
        animationSpec = selectionMotion.defaultEffectsSpec(),
    )
    val selectionTint by animateColorAsState(
        targetValue = if (isSelected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        animationSpec = selectionMotion.defaultEffectsSpec(),
    )
    val selectionInset by animateDpAsState(
        targetValue = if (isSelected) MomentsLayoutSpec.SelectionInset else 0.dp,
        animationSpec = selectionMotion.defaultSpatialSpec(),
    )
    // The expressive spring overshoots past zero on the way out.
    val cardInset = selectionInset.coerceAtLeast(0.dp)
    val avatarOdinId = moment.originalAuthor ?: moment.senderOdinId ?: selfOdinId
    val hasMedia = moment.payloads.isNotEmpty()
    val showOverlays = hasMedia || !capMediaHeight
    val overlayPadding = if (capMediaHeight) 12.dp else 8.dp
    // Narrowing the card, not letterboxing it, keeps the overlays on the photo.
    val maxCardWidth = if (capMediaHeight) {
        val single = moment.payloads.singleOrNull()
        val aspect = single?.let(::aspectRatioFor)
            ?.let { if (single.isVideo()) it.coerceAtMost(MaxFeedMediaAspect) else it }
        aspect?.let { feedMediaMaxHeight(WideMediaMaxScreenFraction) * it + CardHorizontalInset * 2 }
    } else {
        null
    }

    // Floating-emoji feedback for the reaction buttons. The same
    // controller backs the detail screen's reaction buttons, so adding a
    // heart in the feed and removing it on the detail screen produce
    // visually identical animations.
    val floatingController = rememberFloatingReactionController()
    val toggleWithFeedback: (String) -> Unit = { emoji ->
        floatingController.show(emoji, emoji in moment.ownReactions)
        onAddReaction(emoji)
    }

    // Tracks which carousel page the user is currently looking at so a
    // tap-to-detail opens on the same page. Defaults to the first payload
    // (correct for single-payload moments where the carousel isn't shown);
    // updated by MomentMediaGallery's onVisiblePayloadChanged callback when
    // the moment has multiple payloads.
    var visiblePayloadKey by remember(moment.id) {
        mutableStateOf(moment.payloads.firstOrNull()?.key)
    }

    Box(
        modifier = modifier
            .widthIn(max = maxCardWidth ?: Dp.Infinity)
            .fillMaxWidth()
            // No double or triple tap here: waiting for one delayed every open. React with the buttons below.
            .pointerInput(moment.id) { detectTapGestures(onTap = { onCardClick(visiblePayloadKey) }) }
            .padding(horizontal = CardHorizontalInset)
            .navSharedCover(momentCardKey(moment.id), onTop = false)
            .clip(if (capMediaHeight) MaterialTheme.shapes.extraLarge else MaterialTheme.shapes.large)
            .background(selectionTint)
            .border(MomentsLayoutSpec.SelectionRingWidth, selectionRing, MaterialTheme.shapes.extraLarge)
            // The selected card's media pulls in from the edge so the tint frames it.
            .padding(cardInset)
            .then(
                if (capMediaHeight) Modifier.clip(RoundedCornerShape(CardCornerRadius - cardInset)) else Modifier,
            )
            // Talkback / accessibility services need a click action because
            // the raw pointerInput above isn't visible to them.
            .semantics {
                if (isSelected) selected = true
                onClick(label = onClickLabel) {
                    onCardClick(visiblePayloadKey)
                    true
                }
            },
    ) {
        if (moment.payloads.isEmpty()) {
            // Description-only / corrupt-payload moment — still render a tile so
            // the user sees something tappable.
            if (capMediaHeight) {
                MomentTextTile(
                    moment = moment,
                    avatarOdinId = avatarOdinId,
                    isSelected = isSelected,
                )
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .padding(24.dp),
                ) {
                    Text(
                        text = moment.description.ifBlank { "—" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        } else {
            val onMediaTap: (PayloadDescriptor) -> Unit = { tapped -> onCardClick(tapped.key) }
            val singleVideoPayload = moment.payloads.singleOrNull()?.takeIf { it.isVideo() }
            if (singleVideoPayload != null) {
                // A tap opens the moment, as on a photo. Same landscape cap as the photo path so a wide video
                // doesn't render as a thin strip (see [MaxFeedMediaAspect]).
                val aspect = (aspectRatioFor(singleVideoPayload) ?: 1f)
                    .coerceAtMost(MaxFeedMediaAspect)
                MomentInlineVideoTile(
                    payload = singleVideoPayload,
                    fileId = moment.fileId,
                    driveId = moment.driveId,
                    peer = null,
                    keyHeader = moment.keyHeader,
                    isEncrypted = moment.isEncrypted,
                    previewThumbnail = moment.previewThumbnail,
                    isPlaying = isVideoPlaying,
                    onPlayTap = { onCardClick(singleVideoPayload.key) },
                    onDoubleTap = null,
                    isMuted = isMuted,
                    onToggleMute = onToggleMute,
                    sharedTransitionScope = null,
                    animatedVisibilityScope = null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(aspect),
                )
            } else {
                MomentMediaGallery(
                    payloads = moment.payloads,
                    fileId = moment.fileId,
                    driveId = moment.driveId,
                    peer = null,
                    previewThumbnail = moment.previewThumbnail,
                    keyHeader = moment.keyHeader,
                    isEncrypted = moment.isEncrypted,
                    messageId = moment.id,
                    downloadingFiles = emptySet(),
                    sharedTransitionScope = null,
                    animatedVisibilityScope = null,
                    // The inline pinch-zoom wrapper consumes taps over a photo, so the card never sees them: it opens the moment itself.
                    onMediaClick = onMediaTap,
                    isMuted = isMuted,
                    onToggleMute = onToggleMute,
                    autoplayActive = autoplayActive,
                    onVideoTap = onMediaTap,
                    onVisiblePayloadChanged = { visiblePayloadKey = it },
                )
            }
        }

        // Bottom-left: localized capture date pill, matching the reel detail's
        // bottom-left date. Sourced from the moment's userDate (which is set
        // from EXIF if any photo had it, else the post-time clock). The video duration chip
        // moved to bottom-right (see MomentInlineVideoTile) so this corner is
        // clear.
        if (showOverlays) {
            MomentDatePill(
                timestamp = Instant.fromEpochMilliseconds(moment.userDateMs),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(overlayPadding),
            )
        }

        // Top-left: author avatar — shown on every moment, including the user's
        // own. Prefer originalAuthor: it resolves to the post's author on both
        // inbound transfers and the user's own drive copy, where senderOdinId
        // comes back null after sync (the server strips it; only the optimistic
        // local copy stamps self). Fall back to senderOdinId, then to the active
        // user (a null author only happens on legacy posts, which are the user's
        // own), so the badge always renders with the correct face.
        if (showOverlays && avatarOdinId != null) {
            SenderAvatarBadge(
                odinId = avatarOdinId,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(overlayPadding),
            )
        }

        // Center-left: reaction toggles — heart + flame, the same interactive
        // column the detail screen renders (reusing [EmojiReactionButton] so the
        // two can't drift), minus the comment icon. Tapping toggles the
        // reaction with a floating-emoji confirmation; long-press opens the "who reacted" roster. Skipped
        // on description-only moments (nothing to overlay against), mirroring the
        // detail screen.
        if (moment.payloads.isNotEmpty()) {
            val heartCount = remember(moment.reactionPreview) {
                countReactionsByEmoji(moment.reactionPreview, HeartEmoji)
            }
            val flameCount = remember(moment.reactionPreview) {
                countReactionsByEmoji(moment.reactionPreview, FlameEmoji)
            }
            Column(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                EmojiReactionButton(
                    emoji = HeartEmoji,
                    count = heartCount,
                    isActive = HeartEmoji in moment.ownReactions,
                    onClick = { toggleWithFeedback(HeartEmoji) },
                    onLongPress = onShowReactors,
                )
                EmojiReactionButton(
                    emoji = FlameEmoji,
                    count = flameCount,
                    isActive = FlameEmoji in moment.ownReactions,
                    onClick = { toggleWithFeedback(FlameEmoji) },
                    onLongPress = onShowReactors,
                )
            }
        }

        // Floating-emoji overlay: pops + fades in when a reaction button
        // lands a reaction, then fades back out via [floatingEmojiHideJob].
        // Sits centered on the card. Drawn after all other overlays so it
        // lands on top of media + badges.
        FloatingReactionOverlay(
            display = floatingController.display,
            modifier = Modifier.align(Alignment.Center),
        )
    }
}

// A text moment has no photo to float the avatar and date over, so they sit in the tile's own flow.
@Composable
private fun MomentTextTile(
    moment: MomentFeedItem,
    avatarOdinId: OdinId?,
    isSelected: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val tileColor by animateColorAsState(
        targetValue = if (isSelected) Color.Transparent else colors.surfaceContainerHigh,
        animationSpec = MaterialTheme.motionScheme.defaultEffectsSpec(),
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(tileColor)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            text = moment.description.ifBlank { "—" },
            style = MaterialTheme.typography.titleLarge,
            color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
            maxLines = 8,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (avatarOdinId != null) SenderAvatarBadge(odinId = avatarOdinId)
            MomentDatePill(
                timestamp = Instant.fromEpochMilliseconds(moment.userDateMs),
                overMedia = false,
            )
        }
    }
}

@Composable
private fun EmptyMomentsState(
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!wide) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier.padding(horizontal = 32.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(96.dp),
                )
                Text(
                    text = stringResource(MR.string.moments_welcome),
                    style = MaterialTheme.typography.headlineSmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 24.dp),
                )
            }
        }
        return
    }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(horizontal = 32.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(144.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, MaterialShapes.Cookie9Sided.toShape()),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(64.dp),
                )
            }
            Text(
                text = stringResource(MR.string.moments_welcome),
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 32.dp),
            )
            Text(
                text = stringResource(MR.string.moments_empty_none),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatMomentsTopAppBar(
    title: String,
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TopAppBar(
        modifier = modifier,
        navigationIcon = {
            IconButton(onClick = onNavigateBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(MR.string.menu_back),
                )
            }
        },
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
    )
}

internal sealed interface InitialMoment {
    data object None : InitialMoment
    /** Not read yet, the read failed, or it came back empty: a later read decides. */
    data object Wait : InitialMoment
    data object Missing : InitialMoment
    data class Open(val id: Uuid) : InitialMoment
}

/** The topmost of [requested] in [momentIds], so the rest of a run shown on one line is below it. */
internal fun initialMoment(requested: List<Uuid>, momentIds: List<Uuid>, isLoading: Boolean, loadFailed: Boolean): InitialMoment =
    when {
        requested.isEmpty() -> InitialMoment.None
        isLoading || loadFailed || momentIds.isEmpty() -> InitialMoment.Wait
        else -> requested.toSet().let { asked -> momentIds.firstOrNull { it in asked } }?.let(InitialMoment::Open) ?: InitialMoment.Missing
    }

/** One chat's moments in the Timeline, from [ChatMomentsViewModel.source], scrolled to the first of [initialMomentIds] it has. */
@Composable
fun ChatMomentsScreen(
    viewModel: ChatMomentsViewModel,
    initialMomentIds: List<Uuid>,
    onNavigateBack: () -> Unit,
    onOpenMoment: (momentId: String, payloadKey: String?) -> Unit,
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val unavailable = stringResource(MR.string.moments_chat_moment_unavailable)
    val scope = rememberCoroutineScope()
    val feedViewModel: MomentsFeedViewModel = koinViewModel { parametersOf(viewModel.source) }
    val uiState by feedViewModel.uiState.collectAsStateWithLifecycle()
    val chat by viewModel.chat.collectAsStateWithLifecycle()
    val title = chat?.getDisplayName(stringResource(MR.string.you)) ?: stringResource(MR.string.moments_label)
    LaunchedEffect(viewModel.source) {
        viewModel.source.notices.collect { notice -> launch { snackbarHostState.showSnackbar(getString(notice)) } }
    }
    // Grows from the tapped moment's thumbnail in the chat.
    val hero = initialMomentIds.firstOrNull()?.let { Modifier.navSharedBounds(momentHeroKey(it)) } ?: Modifier
    Box(Modifier.fillMaxSize().then(hero)) {
        MomentsAdaptiveContent(
            uiState = uiState,
            onFeedPaneWidthChange = feedViewModel::setFeedPaneWidth,
            onOpenMoment = onOpenMoment,
            onAddReaction = feedViewModel::addReaction,
            momentsSource = viewModel.source,
            detailPane = { momentId -> MomentDetailPaneHost(momentId, viewModel.source) },
            header = { modifier -> ChatMomentsTopAppBar(title, onNavigateBack, modifier) },
            initialMomentIds = initialMomentIds,
            onInitialMomentMissing = { scope.launch { snackbarHostState.showSnackbar(unavailable) } },
            onMomentsShown = feedViewModel::markShown,
        )
        SnackbarHost(snackbarHostState, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
    }
}

internal const val HeartEmoji = "❤️"
internal const val FlameEmoji = "🔥"

private val CardCornerRadius = 28.dp

private val CardHorizontalInset = 16.dp
private const val WideMediaMaxScreenFraction = 0.85f

private const val FloatingEmojiHideDelayMs = 700L
// Sized to read like Instagram's double-tap heart even though our glyph is
// an emoji (which has internal padding inside the glyph box) — at 140sp the
// visible heart pixels are roughly the dominant element on the post.
private const val FloatingEmojiFontSize = 140

/**
 * Distinguishes "user just added a reaction" from "user just removed one"
 * so the [FloatingReactionOverlay] can play a different animation for each.
 * Same glyph in both cases — only the motion changes.
 */
internal sealed interface FloatingReactionAction {
    val emoji: String
    data class Add(override val emoji: String) : FloatingReactionAction
    data class Remove(override val emoji: String) : FloatingReactionAction
}

/**
 * One trigger of the reaction overlay. The [nonce] increments per call so
 * that even repeated identical actions (Add → Add of the same emoji) push a
 * fresh value into the state flow and retrigger the overlay's per-call
 * animation. Without it, `data class` equality would collapse repeats into
 * a single emission and the overlay would skip the second animation.
 */
internal data class FloatingReactionDisplay(
    val action: FloatingReactionAction,
    val nonce: Long,
)

/**
 * State holder + dispatcher for the reaction overlay. The feed card and the
 * detail screen both [show] reactions through one of these so the
 * confirmation animation is identical on both surfaces.
 *
 * Each call to [show] cancels any pending auto-hide, increments [nonce], and
 * publishes a fresh [FloatingReactionDisplay] — that way an Add immediately
 * followed by a Remove (or vice-versa) restarts the animation cleanly
 * instead of letting the in-flight Add animation continue and masking the
 * Remove.
 */
internal class FloatingReactionController(private val scope: CoroutineScope) {
    var display: FloatingReactionDisplay? by mutableStateOf(null)
        private set
    private var hideJob: Job? = null
    private var nonceCounter: Long = 0L

    fun show(emoji: String, isRemoving: Boolean) {
        hideJob?.cancel()
        val nonce = ++nonceCounter
        val action = if (isRemoving) {
            FloatingReactionAction.Remove(emoji)
        } else {
            FloatingReactionAction.Add(emoji)
        }
        display = FloatingReactionDisplay(action, nonce)
        hideJob = scope.launch {
            delay(FloatingEmojiHideDelayMs)
            // Guard against a newer call superseding us mid-delay — only
            // clear if we're still the latest trigger.
            if (display?.nonce == nonce) display = null
        }
    }
}

@Composable
internal fun rememberFloatingReactionController(): FloatingReactionController {
    val scope = rememberCoroutineScope()
    return remember(scope) { FloatingReactionController(scope) }
}

/**
 * Animated reaction confirmation. Two visually distinct flavors:
 *   - [FloatingReactionAction.Add]: snaps in at scale 0 and springs up with
 *     a low-damping overshoot, settling at 1.0 — reads as "celebratory pop."
 *   - [FloatingReactionAction.Remove]: snaps in at full size 1.0, then
 *     simultaneously shrinks toward [FloatingEmojiRemoveEndScale], drifts
 *     down by [FloatingEmojiRemoveDriftPx], and tilts by
 *     [FloatingEmojiRemoveRotationDeg] before fading out — reads as "the
 *     reaction is falling away."
 *
 * The motion is driven by explicit [Animatable]s rather than the shared
 * `animateFloatAsState` so the Remove path can `snapTo(1f)` at the start of
 * each trigger. That snap is what makes a rapid Add → Remove visibly switch
 * to the shrink-and-drift animation; without it, the scale state lingers
 * from the prior Add and the Remove silently animates from ~1 to ~0.4 with
 * almost no perceived change.
 *
 * The last non-null display is remembered so the glyph stays visible through
 * the exit transition (otherwise AnimatedVisibility unmounts the slot too
 * early and the fade-out is empty).
 */
@Composable
internal fun FloatingReactionOverlay(
    display: FloatingReactionDisplay?,
    modifier: Modifier = Modifier,
) {
    var lastDisplay by remember { mutableStateOf<FloatingReactionDisplay?>(null) }
    if (display != null && display != lastDisplay) {
        lastDisplay = display
    }
    val visible = display != null
    val current = lastDisplay
    val isRemoving = current?.action is FloatingReactionAction.Remove

    val scale = remember { Animatable(0f) }
    val translateY = remember { Animatable(0f) }
    val rotation = remember { Animatable(0f) }

    // Key on `lastDisplay` — which carries the nonce — so every show() call
    // retriggers the animation even when the action type and emoji are
    // identical. Each branch SNAPS its starting values before animating so
    // the new trigger doesn't inherit whatever state the previous one ended
    // on (critical for Add → Remove, where the previous Add had scale=1).
    LaunchedEffect(lastDisplay) {
        val target = lastDisplay ?: return@LaunchedEffect
        when (target.action) {
            is FloatingReactionAction.Remove -> {
                launch {
                    scale.snapTo(1f)
                    scale.animateTo(
                        targetValue = FloatingEmojiRemoveEndScale,
                        animationSpec = tween(
                            durationMillis = FloatingEmojiRemoveAnimMs,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
                launch {
                    translateY.snapTo(0f)
                    translateY.animateTo(
                        targetValue = FloatingEmojiRemoveDriftPx,
                        animationSpec = tween(
                            durationMillis = FloatingEmojiRemoveAnimMs,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
                launch {
                    rotation.snapTo(0f)
                    rotation.animateTo(
                        targetValue = FloatingEmojiRemoveRotationDeg,
                        animationSpec = tween(
                            durationMillis = FloatingEmojiRemoveAnimMs,
                            easing = FastOutSlowInEasing,
                        ),
                    )
                }
            }
            is FloatingReactionAction.Add -> {
                launch {
                    translateY.snapTo(0f)
                    rotation.snapTo(0f)
                    scale.snapTo(0f)
                    scale.animateTo(
                        targetValue = 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioLowBouncy,
                            stiffness = Spring.StiffnessMediumLow,
                        ),
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = visible,
        // The dramatic motion happens via the Animatables; AnimatedVisibility
        // just handles mount/unmount fades so the slot doesn't pop in/out
        // abruptly when nothing's been shown yet.
        enter = fadeIn(animationSpec = tween(60)),
        exit = fadeOut(animationSpec = tween(if (isRemoving) 220 else 180)),
        modifier = modifier,
    ) {
        val glyph = current?.action?.emoji
        if (glyph != null) {
            Text(
                text = glyph,
                fontSize = FloatingEmojiFontSize.sp,
                color = if (isRemoving) {
                    Color.White.copy(alpha = 0.8f)
                } else {
                    Color.Unspecified
                },
                modifier = Modifier.graphicsLayer {
                    scaleX = scale.value
                    scaleY = scale.value
                    translationY = translateY.value
                    rotationZ = rotation.value
                },
            )
        }
    }
}

// Remove animation tuning. End-scale is the size the glyph shrinks to as it
// "falls"; drift is the downward distance it travels; rotation gives a
// slight tilt so the motion doesn't look like a pure linear shrink. Drift
// scales with [FloatingEmojiFontSize] — a larger glyph needs to travel
// proportionally further before it reads as "leaving."
private const val FloatingEmojiRemoveEndScale = 0.4f
private const val FloatingEmojiRemoveDriftPx = 140f
private const val FloatingEmojiRemoveRotationDeg = 12f
private const val FloatingEmojiRemoveAnimMs = 460
