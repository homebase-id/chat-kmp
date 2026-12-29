package id.homebase.core.ui.screens.card

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Message
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.client.FailureKind
import id.homebase.api.common.OdinId
import id.homebase.chat.profilecard.CARD_ASPECT
import id.homebase.chat.profilecard.profileCardPictureKey
import id.homebase.chat.profilecard.profileCardUrl
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.clipboard.rememberCopyToClipboard
import id.homebase.core.contacts.LocalPeopleNames
import id.homebase.core.contacts.ProvidePeopleNames
import id.homebase.core.image.HomebaseImage
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.decodeBitmap
import id.homebase.core.image.uprightAspect
import id.homebase.core.ui.SystemBarIcons
import id.homebase.core.ui.navigation.navSharedElement
import id.homebase.core.util.getUriHandler
import id.homebase.core.widget.ProvideOpenOverlays
import id.homebase.core.widget.ReportOverlay
import id.homebase.core.widget.WithTooltip
import id.homebase.resources.MR
import id.homebase.resources.action_retry
import id.homebase.resources.contactbook_detail_message
import id.homebase.resources.contactbook_error_message
import id.homebase.resources.menu_back
import id.homebase.resources.profile_card_share
import id.homebase.resources.profile_card_viewer_another
import id.homebase.resources.profile_card_viewer_failed
import id.homebase.resources.profile_card_viewer_failed_reason
import id.homebase.resources.profile_card_viewer_loading
import id.homebase.resources.profile_card_viewer_more
import id.homebase.resources.profile_card_viewer_offline
import id.homebase.resources.profile_card_viewer_open_browser
import id.homebase.resources.profile_card_viewer_page_failed
import id.homebase.resources.profile_card_viewer_qr_title
import id.homebase.resources.profile_card_viewer_server_down
import id.homebase.resources.profile_card_viewer_unsupported
import kotlin.math.roundToInt
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource

private val PICTURE_MAX_WIDTH = WIDE_SHEET_MAX_WIDTH
private val PERSON_AVATAR_SIZE = 32.dp
private val TOOLBAR_MARGIN = (TOOLBAR_BAND_HEIGHT - FloatingToolbarDefaults.ContainerSize) / 2

/** Someone else's card as the whole screen; [picture] is the one it was opened from, shown until the card itself is painted. */
@Composable
fun CardViewerScreen(
    viewModel: CardViewerViewModel,
    picture: HomebaseImageData?,
    onBack: () -> Unit,
    onOpenConversation: (Uuid) -> Unit,
) {
    ProvidePeopleNames {
        ProvideOpenOverlays {
            CardExpressiveTheme { CardViewer(viewModel, picture, onBack, onOpenConversation) }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CardViewer(viewModel: CardViewerViewModel, picture: HomebaseImageData?, onBack: () -> Unit, onOpenConversation: (Uuid) -> Unit) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val snackbarHostState = remember { SnackbarHostState() }
    val copyToClipboard = rememberCopyToClipboard(snackbarHostState)
    val chatFailed = stringResource(MR.string.contactbook_error_message)
    val openConversation by rememberUpdatedState(onOpenConversation)
    LaunchedEffect(viewModel) {
        viewModel.openUrl.collect { uriHandler.openUrl(it) }
    }
    LaunchedEffect(viewModel, chatFailed) {
        viewModel.events.collect { event ->
            when (event) {
                is CardViewerEvent.OpenConversation -> openConversation(event.conversationId)
                CardViewerEvent.ChatFailed -> launch { snackbarHostState.showSnackbar(chatFailed) }
            }
        }
    }
    // Resumed is the end of the opening transition: a page made any earlier drops its frames.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) {
        lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
        viewModel.start(hasStandIn = picture != null)
    }
    val host by viewModel.host.collectAsStateWithLifecycle()

    val motion = MaterialTheme.motionScheme
    val failure = uiState.failure
    val preview = remember(picture) { picture?.previewThumbnail?.decodeBitmap() }
    val pictureGround = remember(preview) { preview?.toPixelMap(width = 1, height = 1)?.get(0, 0)?.takeIf { it.alpha == 1f }?.toArgb() }
    val groundArgb = (uiState.groundArgb ?: pictureGround).takeIf { failure == null }
    val ground by animateColorAsState(groundArgb?.let(::Color) ?: MaterialTheme.colorScheme.surfaceContainer, motion.defaultEffectsSpec())
    SystemBarIcons(dark = groundArgb?.let { readableOn(Color(it)) == Color.Black })

    var noteHeight by remember { mutableStateOf(0.dp) }
    val barsHeight = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding() + TOP_BAND_HEIGHT
    val top = barsHeight + noteHeight
    val bottom = TOOLBAR_BAND_HEIGHT + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LaunchedEffect(host, top, bottom) { if (!cardBands) host?.reserveEdges(top, bottom) }

    val name = LocalPeopleNames.current[viewModel.owner]
    val link = remember(viewModel) { profileCardUrl(viewModel.odinId) }
    var sharing by remember { mutableStateOf(false) }
    var showQr by remember { mutableStateOf(false) }

    // The chat is still there under it while it opens and closes.
    Box(Modifier.fillMaxSize().blocksTouch().drawBehind { drawRect(ground) }) {
        if (failure != null) {
            CardViewerFailureMessage(
                message = failure.message(viewModel.odinId),
                canRetry = failure.canRetry,
                onRetry = viewModel::retry,
                onOpenInBrowser = viewModel::openInBrowser,
                modifier = Modifier.align(Alignment.Center),
            )
        } else {
            host?.let { YieldingCardHostView(it, Modifier.fillMaxSize().then(if (cardBands) Modifier.padding(top = top, bottom = bottom) else Modifier), visible = uiState.shown) }
            StandIn(picture, preview, ground = { ground }, covers = !uiState.shown, isAnotherCard = uiState.isAnotherCard, top = barsHeight)
        }

        AnimatedVisibility(host != null, enter = fadeIn(motion.fastEffectsSpec()), exit = ExitTransition.None) {
            TopChrome(
                owner = viewModel.owner,
                name = name,
                showsNote = uiState.isAnotherCard && failure == null,
                isShown = uiState.shown,
                scrolledAway = !uiState.atTop,
                onNoteHeight = { noteHeight = it },
                onBack = onBack,
            )
        }

        AnimatedVisibility(
            visible = host != null && failure == null,
            enter = fadeIn(motion.fastEffectsSpec()),
            exit = fadeOut(motion.fastEffectsSpec()),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        ) {
            BottomChrome(
                uiState = uiState,
                snackbarHostState = snackbarHostState,
                onMessage = viewModel::message,
                onShare = { sharing = true },
                onOpenInBrowser = viewModel::openInBrowser,
                onMore = { host?.scrollOn() },
            )
        }
    }

    if (sharing) {
        PeerCardShareSheet(
            link = link,
            name = name,
            isCircleCard = uiState.isCircleCard,
            onCopyLink = { copyToClipboard(link) },
            onShowQr = { showQr = true },
            onDismiss = { sharing = false },
        )
    }
    if (showQr) CardQrSheet(link = link, onDismiss = { showQr = false }, title = stringResource(MR.string.profile_card_viewer_qr_title, name))
}

private fun Modifier.blocksTouch(): Modifier = pointerInput(Unit) {}

/** The card's picture over its page, which is blank until the card is painted. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BoxScope.StandIn(picture: HomebaseImageData?, preview: ImageBitmap?, ground: () -> Color, covers: Boolean, isAnotherCard: Boolean, top: Dp) {
    val coverAlpha by animateFloatAsState(if (covers) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec())
    Box(
        Modifier.fillMaxSize().then(if (covers) Modifier.blocksTouch() else Modifier).graphicsLayer { alpha = coverAlpha }.drawBehind {
            drawRect(ground())
            preview?.let { drawEdgesOf(it, minOf(size.width, PICTURE_MAX_WIDTH.toPx())) }
        },
    )
    // Gone once another card is in its place, so closing doesn't bring back the one that was sent.
    val standsIn by remember(isAnotherCard) { derivedStateOf { !isAnotherCard || coverAlpha > 0f } }
    if (picture != null && standsIn) {
        HomebaseImage(
            imageData = picture,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = top)
                .wrapContentHeight(Alignment.Top, unbounded = true)
                .widthIn(max = PICTURE_MAX_WIDTH)
                .fillMaxWidth()
                .navSharedElement(profileCardPictureKey(picture))
                .aspectRatio(remember(picture) { picture.uprightAspect() ?: CARD_ASPECT })
                .graphicsLayer { alpha = coverAlpha },
            contentScale = ContentScale.Crop,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TopChrome(owner: OdinId, name: String, showsNote: Boolean, isShown: Boolean, scrolledAway: Boolean, onNoteHeight: (Dp) -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(TOP_BAND_HEIGHT).padding(horizontal = 8.dp)) {
            val back = stringResource(MR.string.menu_back)
            AboveCard(Modifier) {
                WithTooltip(back, below = true) {
                    ChromeIconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back, modifier = Modifier.size(20.dp))
                    }
                }
            }
            AboveCard(Modifier.weight(1f, fill = false)) { Person(owner, name) }
        }
        if (showsNote) {
            val density = LocalDensity.current
            // Keeps its height when it goes, or the page would jump under the finger that scrolled it.
            Box(Modifier.onSizeChanged { if (it.height > 0) onNoteHeight(with(density) { it.height.toDp() }) }) {
                val noteAlpha = animateFloatAsState(if (isShown && !scrolledAway) 1f else 0f, MaterialTheme.motionScheme.fastEffectsSpec())
                val fadedOut by remember { derivedStateOf { noteAlpha.value == 0f } }
                if (!scrolledAway || !fadedOut) {
                    AboveCard(Modifier) { Box(Modifier.graphicsLayer { alpha = noteAlpha.value }) { AnotherCardNote() } }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun BottomChrome(
    uiState: CardViewerUiState,
    snackbarHostState: SnackbarHostState,
    onMessage: () -> Unit,
    onShare: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onMore: () -> Unit,
) {
    Box(Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))) {
        AboveCard(Modifier.align(Alignment.BottomCenter).padding(bottom = TOOLBAR_BAND_HEIGHT - TOOLBAR_MARGIN)) {
            SnackbarHost(snackbarHostState) { data ->
                if (cardBands) ReportOverlay()
                Snackbar(data, Modifier.padding(8.dp))
            }
        }
        CentredBesideEnd(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(TOOLBAR_BAND_HEIGHT),
            end = {
                Box(contentAlignment = Alignment.Center, modifier = Modifier.width(60.dp).padding(end = 12.dp)) {
                    val loading = stringResource(MR.string.profile_card_viewer_loading)
                    if (!uiState.shown) {
                        AboveCard(Modifier) { LoadingIndicator(Modifier.size(40.dp).semantics { contentDescription = loading }) }
                    } else if (uiState.atTop && uiState.hasMoreBelow) {
                        AboveCard(Modifier) { MoreBelowButton(onMore) }
                    }
                }
            },
        ) {
            AboveCard(Modifier) { ViewerToolbar(uiState.canMessage, uiState.isOpeningChat, onMessage, onShare, onOpenInBrowser) }
        }
    }
}

/** [content] in the middle of the row, or as near to it as [end] leaves room for. */
@Composable
private fun CentredBesideEnd(modifier: Modifier, end: @Composable () -> Unit, content: @Composable () -> Unit) {
    Layout(listOf(content, end), modifier) { (contents, ends), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val atEnd = ends.single().measure(loose)
        val room = constraints.maxWidth - atEnd.width
        val centred = contents.single().measure(loose.copy(maxWidth = room))
        layout(constraints.maxWidth, constraints.maxHeight) {
            centred.placeRelative(minOf((constraints.maxWidth - centred.width) / 2, room - centred.width), (constraints.maxHeight - centred.height) / 2)
            atEnd.placeRelative(room, (constraints.maxHeight - atEnd.height) / 2)
        }
    }
}

@Composable
private fun Person(owner: OdinId, name: String) {
    Surface(shape = CircleShape, color = chromePillColor(), contentColor = MaterialTheme.colorScheme.onSurface, shadowElevation = 2.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(start = 4.dp, end = 16.dp, top = 4.dp, bottom = 4.dp).semantics(mergeDescendants = true) { heading() },
        ) {
            IdentityAvatar(owner, AvatarOptions(size = PERSON_AVATAR_SIZE), displayName = name.takeIf { it != owner.domainName })
            Column {
                Text(name, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (name != owner.domainName) {
                    Text(
                        owner.domainName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewerToolbar(canMessage: Boolean, isOpeningChat: Boolean, onMessage: () -> Unit, onShare: () -> Unit, onOpenInBrowser: () -> Unit) {
    CardToolbar {
        if (canMessage) {
            Button(onClick = onMessage, enabled = !isOpeningChat, contentPadding = ButtonDefaults.ButtonWithIconContentPadding, modifier = Modifier.weight(1f, fill = false).padding(horizontal = 4.dp)) {
                Icon(Icons.AutoMirrored.Outlined.Message, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                Text(stringResource(MR.string.contactbook_detail_message), Modifier.padding(start = ButtonDefaults.IconSpacing), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        ToolbarAction(Icons.Outlined.Share, stringResource(MR.string.profile_card_share), onClick = onShare)
        ToolbarAction(Icons.AutoMirrored.Outlined.OpenInNew, stringResource(MR.string.profile_card_viewer_open_browser), onClick = onOpenInBrowser)
    }
}

@Composable
private fun MoreBelowButton(onClick: () -> Unit) {
    val label = stringResource(MR.string.profile_card_viewer_more)
    WithTooltip(label) {
        ChromeIconButton(onClick = onClick) { Icon(Icons.Filled.KeyboardArrowDown, contentDescription = label) }
    }
}

@Composable
private fun AnotherCardNote() {
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
        shadowElevation = 2.dp,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).widthIn(max = PICTURE_MAX_WIDTH),
    ) {
        Text(
            text = stringResource(MR.string.profile_card_viewer_another),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

/** Carries the top and bottom rows of [preview] on to the screen's edges, behind a picture [width] wide at the top centre. */
private fun DrawScope.drawEdgesOf(preview: ImageBitmap, width: Float) {
    val left = ((size.width - width) / 2).roundToInt()
    val half = (size.height / 2).roundToInt()
    val row = IntSize(preview.width, 1)
    drawImage(preview, IntOffset.Zero, row, IntOffset(left, 0), IntSize(width.roundToInt(), half))
    drawImage(preview, IntOffset(0, preview.height - 1), row, IntOffset(left, half), IntSize(width.roundToInt(), half + 1))
}

private val CardViewerFailure.canRetry: Boolean
    get() = when (this) {
        is CardViewerFailure.Fetch -> kind.clearsUpByItself
        is CardViewerFailure.Page -> !unsupported
    }

@Composable
private fun CardViewerFailure.message(odinId: String): String = when (this) {
    is CardViewerFailure.Page ->
        if (unsupported) stringResource(MR.string.profile_card_viewer_unsupported, odinId)
        else stringResource(MR.string.profile_card_viewer_page_failed, odinId)
    is CardViewerFailure.Fetch -> when {
        kind == FailureKind.Network -> stringResource(MR.string.profile_card_viewer_offline)
        kind == FailureKind.Server -> stringResource(MR.string.profile_card_viewer_server_down, odinId)
        reason != null -> stringResource(MR.string.profile_card_viewer_failed_reason, odinId, reason)
        else -> stringResource(MR.string.profile_card_viewer_failed, odinId)
    }
}

@Composable
private fun CardViewerFailureMessage(message: String, canRetry: Boolean, onRetry: () -> Unit, onOpenInBrowser: () -> Unit, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.widthIn(max = 420.dp).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(message, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (canRetry) {
            Button(onClick = onRetry) { Text(stringResource(MR.string.action_retry)) }
        }
        OutlinedButton(onClick = onOpenInBrowser) {
            Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null)
            Text(stringResource(MR.string.profile_card_viewer_open_browser), Modifier.padding(start = 8.dp))
        }
    }
}
