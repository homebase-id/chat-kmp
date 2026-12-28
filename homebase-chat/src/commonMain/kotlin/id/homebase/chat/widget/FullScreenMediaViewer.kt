package id.homebase.chat.widget

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.filled.BrokenImage
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.key
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.uprightAspect
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.conversationlist.UploadStatus
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.widget.video.platformVideoControlsStyle
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.media.MediaPager
import id.homebase.core.media.pagerArrowKeys
import id.homebase.core.media.MediaPendingOverlay
import id.homebase.core.media.MediaRail
import id.homebase.core.media.MediaRailItem
import id.homebase.core.media.MediaUnavailablePlaceholder
import id.homebase.core.media.subsample.FlightEnd
import id.homebase.core.media.subsample.SubSamplingImageSource
import id.homebase.core.media.subsample.ZoomableSubSamplingImage
import id.homebase.core.media.subsample.landed
import id.homebase.core.util.formatMomentDate
import id.homebase.core.util.formatTime
import id.homebase.core.util.formatTimestamp
import id.homebase.core.widget.isCopyChord
import id.homebase.core.settings.label
import id.homebase.core.ui.HideSystemBars
import id.homebase.core.ui.SystemBars
import id.homebase.core.ui.SystemBarsRegistry
import id.homebase.core.ui.ViewerPresence
import id.homebase.resources.MR
import id.homebase.resources.chat_image_unavailable
import id.homebase.resources.chat_message_image_attachment
import id.homebase.resources.chat_message_reply
import id.homebase.resources.chat_options
import id.homebase.resources.menu_back
import id.homebase.resources.share
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import kotlin.uuid.Uuid
import id.homebase.chat.services.collectContext
import id.homebase.core.image.mediaSharedKey
import kotlin.time.Instant

/**
 * Black and no system bars while the chrome is hidden, the theme surface and bars otherwise (see [HideSystemBars]).
 * [barsMayHide] is false for a neighbouring page or a closing viewer, which must not keep the bars hidden.
 * [onBarsRevealed]: the user pulled the system bars back out, so the chrome belongs with them.
 */
@Composable
internal fun viewerBackdrop(
    showUI: Boolean,
    barsMayHide: Boolean = true,
    systemBars: SystemBarsRegistry = SystemBars,
    onBarsRevealed: () -> Unit = {},
): Color {
    ViewerPresence.Hold()
    HideSystemBars(hidden = !showUI && barsMayHide, registry = systemBars, onRevealed = onBarsRevealed)
    return viewerBackdropColor(showUI)
}

/** The viewers' top bar: the surface, see-through over the media under it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun viewerTopBarColors() = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))

/** The viewer's backdrop alone, for what stands in its place. */
@Composable
fun viewerBackdropColor(showUI: Boolean): Color {
    // Immersive media sits on black in light and dark alike, like Google Photos and iOS Photos.
    val target = if (showUI) MaterialTheme.colorScheme.surface else Color.Black
    return animateColorAsState(target, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "viewerBackdrop").value
}

// An empty bar still paints its translucent surface, padding and home-indicator inset: a light strip.
internal fun hasBottomChrome(caption: String, payloadCount: Int, canShare: Boolean, hasActions: Boolean = false): Boolean =
    caption.isNotBlank() || payloadCount > 1 || canShare || hasActions

internal fun imageOnlyAction(contentType: String?, action: (() -> Unit)?): (() -> Unit)? =
    action.takeIf { contentType?.startsWith("image/") == true }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullScreenMediaViewer(
    modifier: Modifier = Modifier,
    data: FullScreenOverlay.ViewMessageData,
    isDownloading: (payloadKey: String) -> Boolean = { false },
    // Null hides the control rather than leaving it present-but-dead.
    onShare: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onSave: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    // For a host that saves a video its own way.
    onSaveVideo: ((FullScreenOverlay.VideoPlayerData) -> Unit)? = null,
    // Save a viewed sticker into the user's library. Default no-op for non-chat hosts
    // (Moments) that have no sticker library; the chat pane passes a real handler.
    onSaveSticker: (messageId: Uuid, payloadKey: String) -> Unit = { _, _ -> },
    onSaveToVault: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onCopyImage: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onDelete: ((messageId: Uuid) -> Unit)? = null,
    onReply: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    // Shown on a video's page only.
    onForward: (() -> Unit)? = null,
    // Sharing a video reads the drive's copy, which one being sent doesn't have yet.
    canShareVideo: (payloadKey: String) -> Boolean = { key -> !data.isEncrypted || data.payloads.any { it.key == key && it.iv != null } },
    uploadStatus: UploadStatus? = null,
    onDismiss: () -> Unit,
    onNavigateToMessage: (() -> Unit)? = null,
    extraActions: @Composable () -> Unit = {},
    menuItems: List<ViewerMenuItem> = emptyList(),
    actions: List<ViewerAction> = emptyList(),
    sharedTransitionScope: SharedTransitionScope?,
    animatedVisibilityScope: AnimatedVisibilityScope?,
    // A host paging several viewers shares one, so hidden chrome stays hidden across a swipe.
    showUIState: MutableState<Boolean> = remember { mutableStateOf(true) },
    // False for a neighbouring page a host composes off screen: it mustn't take the keyboard.
    isFocused: Boolean = true,
    // A change plays a Live photo's clip again.
    motionReplay: Int = 0,
    onZoomedChanged: ((Boolean) -> Unit)? = null,
    // On the media alone, under the bars.
    mediaModifier: Modifier = Modifier,
    // Held by a host whose flight this page isn't given (Photos' pager).
    barsHeld: Boolean = false,
    // Titled with the photo's day and time rather than a name (Photos).
    titledByDay: Boolean = false,
    // The tiles it opens from are cropped (chat's): the photo's own shape flies, so they uncrop into it.
    uncropsTile: Boolean = false,
    // Paged inside a host's own pager (Photos), whose flight would restart in a nested one.
    insidePager: Boolean = false,
    // False when the host draws [FullScreenMediaBars] itself, outside its pager.
    drawsBars: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    val localAttachmentStore = koinInject<LocalAttachmentContextStore>()
    var showUI by showUIState
    val closing = animatedVisibilityScope?.transition?.targetState == EnterExitState.PostExit
    val landed = animatedVisibilityScope.landed
    // A tap mid-flight would hide bars that haven't come in yet, and they'd never come. Judged at the press: a
    // photo reports its tap only once a double-tap is ruled out, which can be after the flight lands.
    val barsWait by rememberUpdatedState(barsHeld || !landed)
    var pressedWhileWaiting by remember { mutableStateOf(false) }
    val toggleUI = { if (!barsWait && !pressedWhileWaiting) showUI = !showUI }

    val initialPage = remember(data) {
        data.payloads.indexOfFirst { it.key == data.selectedPayloadKey }.coerceAtLeast(0)
    }
    val pagerState = rememberPagerState(initialPage = initialPage) { data.payloads.size }

    LaunchedEffect(data.messageId) {
        pagerState.scrollToPage(initialPage)
    }

    val currentPayloadKey = data.payloads.getOrNull(pagerState.currentPage)?.key ?: data.selectedPayloadKey
    val currentPayload = data.payloads.firstOrNull { it.key == currentPayloadKey }
    val copyAction = imageOnlyAction(currentPayload?.contentType, onCopyImage?.let { copy -> { copy(data.messageId, currentPayloadKey) } })
    val focusRequester = remember { FocusRequester() }
    // Again on each page: a click on the strip takes the focus, and leaves with the page it was on.
    LaunchedEffect(focusRequester, isFocused, pagerState.settledPage) { if (isFocused) focusRequester.requestFocus() }

    // Taken once: a send that fails drops the local file, and would start the video over.
    val videos = remember(data) {
        data.payloads.filter { it.isVideo() }.associate { it.key to data.videoPlayer(it, localAttachmentStore.get(data.messageId, it.key)) }
    }
    val onVideo = videos[currentPayloadKey] != null
    // Kept from one video to the next: a jump along the strip leaves the strip there.
    val videoUIState = remember(data) { mutableStateOf(platformVideoControlsStyle == null) }
    // A video's player hides the bars itself, once the swipe to it has settled.
    val playerHasBars = videos[data.payloads.getOrNull(pagerState.settledPage)?.key] != null
    val backdrop = viewerBackdrop(
        showUI = if (onVideo) videoUIState.value else showUI,
        barsMayHide = isFocused && !closing && !playerHasBars,
        onBarsRevealed = { if (onVideo) videoUIState.value = true else showUI = true },
    )
    val toPage: (Int) -> Unit = { scope.launch { pagerState.animateScrollToPage(it) } }

    Box(
        // Deliberate divergence from the chat bubble: the bubble renders stickers transparently,
        // but the viewer keeps a solid backdrop for all media (a maximised cut-out sits on a
        // predictable surface), going black while the chrome is hidden.
        modifier = modifier
            .fillMaxSize()
            .background(backdrop)
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    pressedWhileWaiting = barsWait
                }
            }
            .focusRequester(focusRequester)
            .pagerArrowKeys(pagerState)
            .onKeyEvent { event ->
                val copy = copyAction?.takeIf { event.isCopyChord() } ?: return@onKeyEvent false
                copy()
                true
            }
            // Not focusable(): on focus it scrolls a pager around the viewer to this page, cutting off a fling under way.
            .focusTarget()
    ) {
        MediaPager(
            pageCount = data.payloads.size,
            modifier = Modifier.fillMaxSize().then(mediaModifier),
            state = pagerState,
            nested = insidePager,
        ) { page ->
            val payload = data.payloads[page]
            val isSettled = page == pagerState.settledPage
            val video = videos[payload.key]
            if (video != null) {
                if (isSettled) FullScreenVideoPlayer(
                    data = video,
                    onDismiss = onDismiss,
                    onSave = onSaveVideo?.let { save -> { save(video) } } ?: onSave?.let { save -> { save(data.messageId, payload.key) } },
                    isDownloading = isDownloading(payload.key),
                    uploadStatus = uploadStatus.takeIf { video.uploadMessageId != null },
                    extraActions = {
                        extraActions()
                        if (onReply != null) ViewerReplyButton { onReply(data.messageId, payload.key) }
                    },
                    menuItems = menuItems,
                    // Asked with the viewer closed: on web the browser's video covers any dialog.
                    onDelete = onDelete?.let { delete -> { onDismiss(); delete(data.messageId) } },
                    onNavigateToMessage = onNavigateToMessage,
                    showUIState = videoUIState,
                    onShare = onShare?.takeIf { canShareVideo(payload.key) }?.let { share -> { share(data.messageId, payload.key) } },
                    onForward = onForward,
                    actions = actions,
                    rail = if (data.payloads.size > 1) { { MediaViewerRail(data, page, toPage) } } else null,
                    sharedTransitionScope = sharedTransitionScope,
                    animatedVisibilityScope = animatedVisibilityScope,
                    titledByDay = titledByDay,
                ) else VideoPageStill(video, preload = page == pagerState.settledPage + 1)
                return@MediaPager
            }
            val payloadIv = remember(payload.iv) {
                payload.iv?.bytes
            }

            val localContext by localAttachmentStore.collectContext(data.messageId, payload.key)
            val motion = rememberMotionState(data, data.motionClips[payload.key], isSettled && isFocused, motionReplay, landed)
            val resolved = resolveMediaPageSource(localContext, payload.iv != null, payloadIv, data.isEncrypted)
            val source = when (resolved) {
                is MediaPageSource.LocalFile -> remember(resolved.path) {
                    SubSamplingImageSource.LocalFile(filePath = resolved.path)
                }
                is MediaPageSource.Remote -> remember(data.driveId, data.fileId, payload.key, resolved.iv, resolved.standIn, data.peer) {
                    val imageData = HomebaseImageData.from(
                        driveId = data.driveId,
                        fileId = data.fileId,
                        descriptor = payload,
                        loadFullPayload = true,
                        isEncrypted = resolved.iv != null,
                        keyHeader = resolved.iv
                            ?.let { KeyHeader(iv = it, aesKey = data.keyHeader.aesKey) }
                            ?: KeyHeader.empty(),
                        peer = data.peer,
                    )
                    SubSamplingImageSource.Remote(imageData, standIn = resolved.standIn)
                }
                MediaPageSource.Pending, MediaPageSource.Unavailable -> null
            }

            when {
                // A local file and the server's copy are separate viewers: an upload finishing remounts it.
                source != null -> key(source is SubSamplingImageSource.LocalFile) { ZoomableSubSamplingImage(
                    source = source,
                    modifier = Modifier.stopsMotionOnTouch(motion),
                    contentDescription = stringResource(MR.string.chat_message_image_attachment),
                    onTap = toggleUI,
                    sharedTransitionScope = if (isSettled) sharedTransitionScope else null,
                    animatedVisibilityScope = if (isSettled) animatedVisibilityScope else null,
                    sharedContentStateKey = mediaSharedKey(data.fileId, payload.key),
                    heroContentAspect = payload.uprightAspect().takeIf { uncropsTile },
                    flightEnd = if (uncropsTile) FlightEnd.ofViewer(payload.uprightAspect()) else FlightEnd.Viewer,
                    onZoomedChanged = onZoomedChanged.takeIf { isSettled },
                    showsHdr = isSettled && isFocused && motion?.shown != true,
                    underPhoto = motion?.takeIf { it.mounted }?.let { m -> { placed -> MotionClipUnderPhoto(m, placed) } },
                    photoAlpha = { 1f - (motion?.alpha?.value ?: 0f) },
                ) }

                // Payload not uploaded yet (no iv): show a spinner like the
                // vault viewer, not a failure — and keep it tappable.
                resolved == MediaPageSource.Pending -> MediaPendingOverlay(onTap = toggleUI)

                // iv present but undecodable (corrupt): keep the page
                // tappable so the user can still toggle the chrome (and reach
                // the back button) instead of a blank, unresponsive page.
                else -> MediaUnavailablePlaceholder(
                    message = stringResource(MR.string.chat_image_unavailable),
                    icon = Icons.Default.BrokenImage,
                    onTap = toggleUI,
                    contentColor = if (showUI) MaterialTheme.colorScheme.onSurface else Color.White,
                )
            }
        }

        if (!onVideo && isDownloading(currentPayloadKey)) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        }

        if (drawsBars && !onVideo) FullScreenMediaBars(
            data = data,
            showUI = showUI,
            waiting = barsWait,
            page = pagerState.currentPage,
            onPage = toPage,
            onDismiss = onDismiss,
            onShare = onShare,
            onSave = onSave,
            onSaveSticker = onSaveSticker,
            onSaveToVault = onSaveToVault,
            onCopyImage = onCopyImage,
            onDelete = onDelete,
            onReply = onReply,
            onNavigateToMessage = onNavigateToMessage,
            extraActions = extraActions,
            menuItems = menuItems,
            actions = actions,
            titledByDay = titledByDay,
            animatedVisibilityScope = animatedVisibilityScope,
        )
    }
}

/** The viewer's top and bottom bars. A host paging whole viewers (Photos) draws them once, over its pager, so they stay put. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FullScreenMediaBars(
    data: FullScreenOverlay.ViewMessageData,
    showUI: Boolean,
    // The picture is flying in or out (see [ViewerBar]).
    waiting: Boolean,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    page: Int = 0,
    onPage: (Int) -> Unit = {},
    onShare: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onSave: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onSaveSticker: (messageId: Uuid, payloadKey: String) -> Unit = { _, _ -> },
    onSaveToVault: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onCopyImage: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onDelete: ((messageId: Uuid) -> Unit)? = null,
    onReply: ((messageId: Uuid, payloadKey: String) -> Unit)? = null,
    onNavigateToMessage: (() -> Unit)? = null,
    extraActions: @Composable () -> Unit = {},
    menuItems: List<ViewerMenuItem> = emptyList(),
    actions: List<ViewerAction> = emptyList(),
    titledByDay: Boolean = false,
    animatedVisibilityScope: AnimatedVisibilityScope? = null,
) {
    var showMenu by remember { mutableStateOf(false) }
    val currentPayloadKey = data.payloads.getOrNull(page)?.key ?: data.selectedPayloadKey
    val currentPayload = data.payloads.firstOrNull { it.key == currentPayloadKey }
    fun currentImageAction(action: ((messageId: Uuid, payloadKey: String) -> Unit)?): (() -> Unit)? =
        imageOnlyAction(currentPayload?.contentType, action?.let { act ->
            {
                showMenu = false
                act(data.messageId, currentPayloadKey)
            }
        })
    val copyAction = currentImageAction(onCopyImage)

    BoxWithConstraints(modifier.fillMaxSize()) {
        val maxCaptionHeight = (maxHeight * 0.15f).coerceAtLeast(60.dp)

        ViewerBar(visible = showUI, waiting = waiting, modifier = Modifier.align(Alignment.TopCenter)) {
            TopAppBar(
                title = { ViewerTitle(data.title, data.userDate, currentPayload?.badgedQuality()?.let { stringResource(it.label) }, titledByDay) },
                navigationIcon = {
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(MR.string.menu_back)
                        )
                    }

                },
                actions = {
                    extraActions()
                    if (onReply != null) ViewerReplyButton { onReply(data.messageId, currentPayloadKey) }
                    // Offer "Save sticker" only when the current payload is a real
                    // transparent sticker (descriptor ImageFile(isSticker = true)),
                    // never on an ordinary photo.
                    val currentIsSticker = currentPayload
                        ?.descriptorInfo()
                        ?.let { it is DescriptorContent.ImageFile && it.isSticker } == true
                    val vaultAction = currentImageAction(onSaveToVault)
                    val hasMenuItems = onSave != null || onDelete != null ||
                        onNavigateToMessage != null || currentIsSticker || vaultAction != null || copyAction != null || menuItems.isNotEmpty()
                    if (hasMenuItems) {
                        Box {
                            IconButton(onClick = {
                                showMenu = true
                            }) {
                                Icon(
                                    imageVector = Icons.Default.MoreVert,
                                    contentDescription = stringResource(MR.string.chat_options)
                                )
                            }
                            FullScreenMediaMenu(
                                showMenu = showMenu,
                                dismissMenu = { showMenu = false },
                                hostItems = menuItems,
                                onSave = onSave?.let { save ->
                                    {
                                        showMenu = false
                                        save(data.messageId, currentPayloadKey)
                                    }
                                },
                                onSaveToVault = vaultAction,
                                onCopyImage = copyAction,
                                onSaveSticker = if (currentIsSticker) {
                                    {
                                        showMenu = false
                                        onSaveSticker(data.messageId, currentPayloadKey)
                                    }
                                } else null,
                                onDelete = onDelete?.let { delete ->
                                    {
                                        showMenu = false
                                        delete(data.messageId)
                                    }
                                },
                                onNavigateToMessage = onNavigateToMessage?.let {
                                    {
                                        showMenu = false
                                        it()
                                    }
                                },
                            )
                        }
                    }
                },
                colors = viewerTopBarColors(),
            )
        }

        ViewerBar(
            visible = showUI && hasBottomChrome(data.content, data.payloads.size, onShare != null, actions.isNotEmpty()),
            waiting = waiting,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
            enter = fadeIn() + slideInVertically { it },
            exit = fadeOut() + slideOutVertically { it }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.8f))
                    .windowInsetsPadding(
                        WindowInsets.systemBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
                    )
            ) {
                if (hasBottomChrome(data.content, data.payloads.size, onShare != null)) Column(Modifier.padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = if (actions.isEmpty()) 16.dp else 4.dp)) {
                    if (data.content.isNotBlank()) {
                        ChatMarkdown(
                            content = data.content,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodyLarge,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = maxCaptionHeight)
                                .verticalScroll(rememberScrollState())
                        )
                    }
                    MediaViewerRail(data, page, onPage)
                    if (data.payloads.size > 1) {
                        Spacer(modifier = Modifier.height(16.dp))
                    }
                    if (onShare != null) {
                        Row(
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            IconButton(onClick = { onShare(data.messageId, currentPayloadKey) }) {
                                Icon(Icons.Default.Share, contentDescription = stringResource(MR.string.share))
                            }
                        }
                    }
                }
                if (actions.isNotEmpty()) ViewerActionBar(actions)
            }
        }
    }
}

/** On a video's page the strip is inside the pager, which would take a drag past the strip's end as a swipe. */
private object KeepsItsScroll : NestedScrollConnection {
    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource) = available
    override suspend fun onPostFling(consumed: Velocity, available: Velocity) = available
}

@Composable
private fun ViewerReplyButton(onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(imageVector = Icons.AutoMirrored.Filled.Reply, contentDescription = stringResource(MR.string.chat_message_reply))
    }
}

/** The message's photos and videos, to jump to. On web it's also the way on from a video: the browser's own takes the swipes. */
@Composable
private fun MediaViewerRail(data: FullScreenOverlay.ViewMessageData, page: Int, onPage: (Int) -> Unit) {
    val railItems = remember(data.payloads) {
        data.payloads.map { MediaRailItem(key = it.key) }
    }
    MediaRail(
        items = railItems,
        selectedIndex = page,
        onItemSelected = onPage,
        modifier = Modifier.fillMaxWidth().nestedScroll(KeepsItsScroll),
    ) { _, index, isSelected ->
        val payload = data.payloads[index]
        val railIv = remember(payload.iv) {
            payload.iv?.bytes
        }
        // An unencrypted file has no IV, and still has bytes to show.
        if (railIv != null || !data.isEncrypted) {
            val thumbImageData = remember(
                data.driveId,
                data.fileId,
                payload.key,
                payload.lastModified,
                railIv,
                data.peer,
            ) {
                HomebaseImageData.from(
                    driveId = data.driveId,
                    fileId = data.fileId,
                    descriptor = payload,
                    availableThumbSizes = emptyList(),
                    isEncrypted = railIv != null,
                    keyHeader = railIv
                        ?.let { KeyHeader(iv = it, aesKey = data.keyHeader.aesKey) }
                        ?: KeyHeader.empty(),
                    peer = data.peer,
                )
            }
            HomebaseImage(
                imageData = thumbImageData,
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(8.dp))
                    .border(
                        width = if (isSelected) 2.dp else 0.dp,
                        color = if (isSelected) MaterialTheme.colorScheme.primary else Color.Transparent,
                        shape = RoundedCornerShape(8.dp)
                    ),
                contentScale = ContentScale.Crop,
                contentDescription = stringResource(MR.string.chat_message_image_attachment),
            )
        }
    }
}

// A photo app's title is its day over its time; a sender's, their name over when they sent it.
@Composable
internal fun ViewerTitle(name: String, at: Instant?, detail: String? = null, titledByDay: Boolean = false) {
    Column {
        when {
            titledByDay && at != null -> {
                OneLine(formatMomentDate(at), MaterialTheme.typography.titleMedium, FontWeight.SemiBold)
                DateLine(formatTime(at), detail)
            }
            name.isNotBlank() -> {
                OneLine(name, MaterialTheme.typography.titleMedium, FontWeight.SemiBold)
                if (at != null || detail != null) DateLine(at?.let { formatTimestamp(it) }, detail)
            }
            // Without a name the date is the title, or the bar sits lopsided.
            else -> DateLine(at?.let { formatTimestamp(it) }, detail, MaterialTheme.typography.titleMedium, FontWeight.SemiBold)
        }
    }
}

// The date gives way before the quality does.
@Composable
private fun DateLine(date: String?, detail: String?, style: TextStyle = MaterialTheme.typography.labelMedium, weight: FontWeight? = null) {
    Row {
        if (date != null) {
            Text(date, Modifier.weight(1f, fill = false), style = style, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (detail != null) Text(if (date != null) " · $detail" else detail, style = style, fontWeight = weight, maxLines = 1)
    }
}

@Composable
private fun OneLine(text: String, style: TextStyle, weight: FontWeight? = null) =
    Text(text, style = style, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis)
