package id.homebase.core.ui.screens.moments

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import com.russhwolf.settings.PreferencesSettings
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.video.VideoPrefetchDriveAccess
import id.homebase.api.video.VideoPreloadService
import id.homebase.api.video.VideoPreloader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.serialization.Base64Bytes
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.api.client.eventbus.EventBus
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.moments.MomentsViewMode
import id.homebase.core.moments.services.MomentFeedItem
import id.homebase.core.moments.services.MomentsVideoSession
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.ViewerHost
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.unwired
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.random.Random
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Instant
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Image as SkiaImage
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class, ExperimentalMaterial3Api::class)
class MomentsWideScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }

    private enum class Fixture(val width: Int, val height: Int, val type: String?, val pages: Int = 1) {
        Portrait(800, 1000, "image/jpeg"),
        Text(0, 0, null),
        Tall(720, 1280, "image/jpeg"),
        Video(800, 1000, "video/mp4"),
        Landscape(1280, 720, "image/jpeg"),
        Album(1000, 1000, "image/jpeg", pages = 3),
    }

    private val scenes = HashMap<String, Bitmap>()

    private fun scene(key: String, width: Int, height: Int, seed: Int): Bitmap = scenes.getOrPut(key) {
        val awt = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = awt.createGraphics()
        val hue = seed * 0.17f % 1f
        g.paint = GradientPaint(
            0f, 0f, java.awt.Color.getHSBColor(hue, 0.55f, 0.95f),
            0f, height.toFloat(), java.awt.Color.getHSBColor(hue + 0.12f, 0.8f, 0.45f),
        )
        g.fillRect(0, 0, width, height)
        g.color = java.awt.Color(255, 240, 200)
        g.fillOval(width * 3 / 5, height / 6, width / 5, width / 5)
        val rng = Random(seed)
        for (layer in 0..2) {
            g.color = java.awt.Color.getHSBColor(hue + 0.5f, 0.45f, 0.42f - layer * 0.12f)
            val base = height * (5 + layer) / 8
            val xs = (0..8).map { width * it / 8 } + listOf(width, 0)
            val ys = (0..8).map { base - rng.nextInt(height / 6) } + listOf(height, height)
            g.fillPolygon(xs.toIntArray(), ys.toIntArray(), xs.size)
        }
        g.dispose()
        val png = ByteArrayOutputStream().also { ImageIO.write(awt, "png", it) }.toByteArray()
        Bitmap.makeFromImage(SkiaImage.makeFromEncoded(png))
    }

    private fun payload(fixture: Fixture, index: Int, page: Int) = PayloadDescriptor(
        key = "m${index}p$page",
        contentType = fixture.type,
        iv = Base64Bytes(ByteArray(16)),
        previewThumbnail = ThumbnailDescriptor(fixture.width, fixture.height, "image/png"),
    ).also { scene(it.key, fixture.width, fixture.height, index + page) }

    private fun moment(index: Int): MomentFeedItem {
        val fixture = Fixture.entries[(index - 1) % Fixture.entries.size]
        val atMs = 1_790_000_000_000L - index * 20 * 3_600_000L
        return testMoment(
            payloads = if (fixture.type == null) emptyList() else List(fixture.pages) { payload(fixture, index, it) },
            description = "Moment $index on the ridge at first light",
            atMs = atMs,
        )
    }

    private val moments = (1..14).map(::moment)
    private val video = moments.first { it.payloads.singleOrNull()?.contentType == "video/mp4" }
    private val talkFirst = moments.sortedBy { it.payloads.isNotEmpty() }
    private val tallFirst = moments.sortedByDescending {
        it.payloads.singleOrNull()?.previewThumbnail?.pixelHeight == Fixture.Tall.height
    }

    private fun fixtureImages() = Interceptor { chain ->
        val key = (chain.request.data as? HomebaseImageData)?.payloadKey
        val bitmap = key?.let(scenes::get) ?: return@Interceptor ErrorResult(null, chain.request, IllegalStateException("no scene"))
        // A non-HomebaseImageData request keeps the zoom image off the tile generator.
        SuccessResult(
            image = bitmap.asImage(),
            request = chain.request.newBuilder().data(key).build(),
            dataSource = DataSource.MEMORY,
        )
    }

    @BeforeTest
    fun startDi() {
        startKoin { 
            modules(
                module {
                    single { MomentsVideoSession() }
                    single { UserPreferences(PreferencesSettings(Preferences.userRoot().node("momentsWideScreenshotTest"))) }
                    single<ImageLoader> {
                        ImageLoader.Builder(PlatformContext.INSTANCE).components { add(fixtureImages()) }.build()
                    }
                    single { AvatarResolver(MutableStateFlow(emptyList())) }
                    single { LocalAttachmentContextStore(EventBus(), CoroutineScope(Dispatchers.Unconfined)) }
                    single { unwiredImageLoader() }
                    single { VideoPreloader({ unreachable<VideoPrefetchDriveAccess>() }, unreachable<FileOperationsProvider>()) }
                    single { VideoPreloadService(get()) }
                    // A started tile mounts the player, which fails to its message without a drive.
                    single<FileOperationsProvider> { unreachable() }
                    single { unwired<PayloadReader>() }
                },
            )
         }
    }

    @AfterTest
    fun stopDi() = stopKoin()

    private fun ComposeUiTest.show(
        items: List<MomentFeedItem>,
        viewMode: MomentsViewMode,
        dark: Boolean,
        onDetail: (Uuid) -> Unit = {},
    ) = showLive(mutableStateOf(items), viewMode, dark, onDetail)

    private fun ComposeUiTest.showLive(
        source: MutableState<List<MomentFeedItem>>,
        viewMode: MomentsViewMode,
        dark: Boolean,
        onDetail: (Uuid) -> Unit = {},
        width: State<Dp>? = null,
        onFeedPaneWidthChange: (Dp) -> Unit = {},
    ) = showUi({ MomentsFeedUiState(moments = source.value) }, viewMode, dark, onDetail, width, onFeedPaneWidthChange)

    private fun ComposeUiTest.showUi(
        ui: () -> MomentsFeedUiState,
        viewMode: MomentsViewMode,
        dark: Boolean,
        onDetail: (Uuid) -> Unit = {},
        width: State<Dp>? = null,
        onFeedPaneWidthChange: (Dp) -> Unit = {},
        initialMomentIds: List<Uuid> = emptyList(),
    ) = setContent {
        val state = ui()
        val items = state.moments
        HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
            Surface(modifier = if (width != null) Modifier.width(width.value) else Modifier) {
                val mode = remember { mutableStateOf(viewMode) }
                MomentsAdaptiveContent(
                    uiState = state,
                    viewMode = mode.value,
                    onViewModeChange = { mode.value = it },
                    onAlbumZoomChange = {},
                    onCreateMoment = {},
                    onProfileClick = {},
                    onOpenMoment = { _, _ -> },
                    onAddReaction = { _, _ -> },
                    onDeleteFailedMoment = {},
                    onDismissUpload = {},
                    momentsSource = FakeMomentsSource(items),
                    onFeedPaneWidthChange = onFeedPaneWidthChange,
                    initialMomentIds = initialMomentIds,
                    detailPane = { id ->
                        onDetail(id)
                        Detail(items.first { it.id == id }, isActivePage = false, commentsDocked = true)
                    },
                )
            }
        }
    }

    @Test
    fun aChatOpensTheWidePaneAtTheTappedMoment_loaded() = runDesktopComposeUiTest(1135, 800) {
        var shown: Uuid? = null
        showUi({ MomentsFeedUiState(moments = moments) }, MomentsViewMode.Timeline, dark = false, onDetail = { shown = it }, initialMomentIds = listOf(moments[5].id))
        waitForIdle()
        assertEquals(moments[5].id, shown)
    }

    @Test
    fun aChatOpensTheWidePaneAtTheTappedMoment_afterLoading() = runDesktopComposeUiTest(1135, 800) {
        var shown: Uuid? = null
        val state = mutableStateOf(MomentsFeedUiState(moments = emptyList(), isLoading = true))
        showUi({ state.value }, MomentsViewMode.Timeline, dark = false, onDetail = { shown = it }, initialMomentIds = listOf(moments[5].id))
        waitForIdle()
        state.value = MomentsFeedUiState(moments = moments, isLoading = false)
        waitForIdle()
        assertEquals(moments[5].id, shown, "shown ${moments.indexOfFirst { it.id == shown }}")
        val list = onAllNodes(hasScrollAction()).fetchSemanticsNodes().minBy { it.boundsInRoot.left }
        assertTrue(list.config[SemanticsProperties.VerticalScrollAxisRange].value() > 0f, "the list stayed at the top")
    }

    @Composable
    private fun Detail(moment: MomentFeedItem, isActivePage: Boolean, commentsDocked: Boolean, isShownPage: Boolean = true) {
        SharedTransitionLayout {
            AnimatedContent(targetState = Unit) { _ ->
                DetailContent(
                    uiState = MomentDetailUiState(moment = moment, isLoading = false),
                    onAction = {},
                    onNavigateBack = null,
                    snackbarHostState = remember { SnackbarHostState() },
                    sharedTransitionScope = this@SharedTransitionLayout,
                    animatedVisibilityScope = this@AnimatedContent,
                    isActivePage = isActivePage,
                    isShownPage = isShownPage,
                    page = rememberMomentPageState(openComments = false),
                    floatingController = rememberFloatingReactionController(),
                    drawsChrome = true,
                    commentsDocked = commentsDocked,
                )
            }
        }
    }

    // The preloader swallows these failures, so the video tile mounts without a drive.
    private inline fun <reified T : Any> unreachable(): T = java.lang.reflect.Proxy.newProxyInstance(
        T::class.java.classLoader,
        arrayOf(T::class.java),
    ) { _, _, _ -> throw UnsupportedOperationException("no drive in this test") } as T

    // Only held by the zoom image; the base image comes through the fixture Coil loader.
    private fun unwiredImageLoader(): HomebaseImageLoader = unwired()

    private fun ComposeUiTest.save(name: String) {
        // Coil resolves off the main clock.
        repeat(4) {
            Thread.sleep(120)
            mainClock.advanceTimeBy(500)
            waitForIdle()
        }
        val image = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val colors = HashSet<Int>()
        for (x in 0 until image.width step 5) for (y in 0 until image.height step 5) colors += image.getRGB(x, y)
        assertTrue(colors.size > 8, "$name rendered blank")
        ImageIO.write(image, "png", File(outDir, "$name.png"))
    }

    private fun shot(
        name: String,
        width: Int,
        height: Int,
        mode: MomentsViewMode,
        items: List<MomentFeedItem> = moments,
    ) {
        for (dark in listOf(false, true)) {
            runDesktopComposeUiTest(width, height) {
                show(items, mode, dark)
                save("$name-${if (dark) "dark" else "light"}")
            }
        }
    }

    @Test
    fun rendersEveryWidthInBothThemes() {
        shot("phone-timeline", 411, 800, MomentsViewMode.Timeline)
        shot("phone-album", 411, 800, MomentsViewMode.Album)
        shot("capped-timeline", 900, 800, MomentsViewMode.Timeline)
        shot("capped-tall", 900, 800, MomentsViewMode.Timeline, tallFirst)
        shot("capped-album", 900, 800, MomentsViewMode.Album)
        shot("pane-timeline-1135", 1135, 800, MomentsViewMode.Timeline)
        shot("pane-tall-1135", 1135, 800, MomentsViewMode.Timeline, tallFirst)
        shot("pane-text-1135", 1135, 800, MomentsViewMode.Timeline, talkFirst)
        shot("pane-album-1135", 1135, 800, MomentsViewMode.Album)
        shot("pane-timeline-1855", 1855, 1000, MomentsViewMode.Timeline)
        shot("pane-text-1855", 1855, 1000, MomentsViewMode.Timeline, talkFirst)
    }

    @Test
    fun anEmptyFeedKeepsItsEmptyStateFullWidth() {
        for (dark in listOf(false, true)) {
            runDesktopComposeUiTest(1135, 800) {
                var detailShown = false
                show(emptyList(), MomentsViewMode.Timeline, dark, onDetail = { detailShown = true })
                save("pane-empty-${if (dark) "dark" else "light"}")
                assertTrue(!detailShown)
            }
        }
    }

    @Test
    fun clickingACardMovesTheSelectionIntoThePane() = runDesktopComposeUiTest(1135, 800) {
        val shown = mutableListOf<Uuid>()
        show(moments, MomentsViewMode.Timeline, dark = false, onDetail = { if (shown.lastOrNull() != it) shown += it })
        waitForIdle()
        assertEquals(moments.first().id, shown.last())
        onAllNodes(hasClickAction() and hasAnyDescendant(hasText(moments[1].description)))
            .onFirst()
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(moments[1].id, shown.last())
        save("pane-selected-second-light")
    }

    @Test
    fun clickingASingleVideoCardSelectsItInThePane() = runDesktopComposeUiTest(1135, 800) {
        val items = listOf(moments.first { it.payloads.singleOrNull()?.contentType == "image/jpeg" }, video)
        val shown = mutableListOf<Uuid>()
        show(items, MomentsViewMode.Timeline, dark = false, onDetail = { if (shown.lastOrNull() != it) shown += it })
        waitForIdle()
        assertEquals(items.first().id, shown.last())
        val cards = SemanticsMatcher("feed card") { it.config.getOrNull(SemanticsActions.OnClick)?.label != null }
        onAllNodes(cards)[1].performTouchInput { click() }
        // A double-tap handler delays the single tap until the window closes.
        mainClock.advanceTimeBy(600)
        waitForIdle()
        assertEquals(video.id, shown.last())
    }

    private val playButton = hasContentDescription("Play video") and hasClickAction()

    private fun ComposeUiTest.showReel(moment: MomentFeedItem, autoplays: Boolean, isShownPage: Boolean = true) = setContent {
        HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
            Detail(moment, isActivePage = autoplays, commentsDocked = false, isShownPage = isShownPage)
        }
    }

    // The player has no drive here: waiting for its message lets it finish its setup before the test disposes it.
    private fun ComposeUiTest.awaitPlayerFailure() = waitUntil(timeoutMillis = 10_000) {
        onAllNodes(hasText("Unable to play", substring = true) or hasText("VLC", substring = true)).fetchSemanticsNodes().isNotEmpty()
    }

    @Test
    fun aNeighbourMomentIgnoresItsPlayButton() = runDesktopComposeUiTest(390, 844) {
        showReel(video, autoplays = false, isShownPage = false)
        onNode(playButton).performClick()
        waitForIdle()
        onAllNodes(playButton).assertCountEquals(1)
    }

    @Test
    fun aCarouselPageNotYetCurrentIgnoresItsPlayButton() = runDesktopComposeUiTest(390, 844) {
        showReel(video.copy(payloads = List(2) { payload(Fixture.Video, 20, it) }), autoplays = false)
        onRoot().performTouchInput {
            down(center)
            moveBy(Offset(-width * 0.3f, 0f))
        }
        waitForIdle()
        val nextPages = playButton and SemanticsMatcher("on the next page") { it.positionInRoot.x > 195f }
        onNode(nextPages).performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNode(nextPages).assertExists()
        onRoot().performTouchInput { cancel() }
    }

    @Test
    fun theDesktopPanesPlayButtonStartsItsVideo() = runDesktopComposeUiTest(390, 844) {
        showReel(video, autoplays = false)
        onNode(playButton).performClick()
        awaitPlayerFailure()
        onAllNodes(playButton).assertCountEquals(0)
    }

    private val photo = moments.first { it.payloads.singleOrNull()?.contentType == "image/jpeg" }
    private val photoOverlay = FullScreenOverlay.ViewMessageData(
        messageId = photo.id,
        title = "Frodo",
        userDate = Instant.fromEpochMilliseconds(photo.userDateMs),
        content = "",
        fileId = photo.fileId,
        driveId = photo.driveId,
        payloads = photo.payloads,
        keyHeader = photo.keyHeader,
        selectedPayloadKey = photo.payloads.single().key,
        isEncrypted = false,
    )

    private fun ComposeUiTest.showViewer(
        actions: MutableList<MomentDetailUiAction>,
        notice: String? = null,
        isSaving: Boolean = false,
    ) = setContent {
        HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
            val snackbar = remember { SnackbarHostState() }
            if (notice != null) LaunchedEffect(Unit) { snackbar.showSnackbar(notice) }
            SharedTransitionLayout {
                AnimatedContent(targetState = Unit) {
                    MomentViewer(
                        overlay = photoOverlay,
                        isSaving = isSaving,
                        snackbarHostState = snackbar,
                        onAction = { actions += it },
                        sharedTransitionScope = this@SharedTransitionLayout,
                        animatedVisibilityScope = this@AnimatedContent,
                    )
                }
            }
        }
    }

    @Test
    fun theViewersSaveSavesThePhotoAndNoDeleteIsOffered() = runDesktopComposeUiTest(390, 844) {
        val actions = mutableListOf<MomentDetailUiAction>()
        showViewer(actions)
        onNode(hasContentDescription("Conversation options")).performClick()
        onAllNodes(hasText("Delete")).assertCountEquals(0)
        onNode(hasText("Save")).performClick()
        assertEquals<List<MomentDetailUiAction>>(listOf(MomentDetailUiAction.SaveMedia(photo.payloads.single().key)), actions)
    }

    @Test
    fun whileASaveRunsTheViewerOffersNoSecondOne() = runDesktopComposeUiTest(390, 844) {
        showViewer(mutableListOf(), isSaving = true)
        // Save was the menu's one item.
        onAllNodes(hasContentDescription("Conversation options")).assertCountEquals(0)
    }

    @Test
    fun aSavesMessageIsDrawnOverTheViewer() = runDesktopComposeUiTest(390, 844) {
        showViewer(mutableListOf(), notice = "Saved to Pictures")
        waitForIdle()
        val text = onNode(hasText("Saved to Pictures")).fetchSemanticsNode().boundsInRoot
        val drawn = onRoot().captureToImage().toAwtImage()
        // In the light theme the viewer's surface is near white and the snackbar's container dark.
        val beside = java.awt.Color(drawn.getRGB((text.left - 4).toInt(), text.center.y.toInt()))
        assertTrue(beside.red < 128, "the snackbar's container, not the viewer's backdrop: $beside")
    }

    @Test
    fun whileTheViewerFadesOutTheMessageIsDrawnOnce() = runDesktopComposeUiTest(390, 844) {
        val open = mutableStateOf<FullScreenOverlay?>(photoOverlay)
        mainClock.autoAdvance = false
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                val snackbar = remember { SnackbarHostState() }
                LaunchedEffect(Unit) { snackbar.showSnackbar("Saved to Pictures", duration = SnackbarDuration.Indefinite) }
                ViewerHost(
                    open = open.value,
                    onClose = {},
                    viewer = { overlay, shared, animated -> MomentViewer(overlay, false, snackbar, {}, shared, animated) },
                ) { _, _ -> SnackbarHost(snackbar) }
            }
        }
        mainClock.advanceTimeBy(1_000)
        onAllNodes(hasText("Saved to Pictures")).assertCountEquals(1)
        open.value = null
        mainClock.advanceTimeBy(100)
        onAllNodes(hasText("Saved to Pictures")).assertCountEquals(1)
    }

    @Test
    fun theDefaultSelectionStaysWhenANewerMomentArrives() = runDesktopComposeUiTest(1135, 800) {
        val source = mutableStateOf(moments)
        val shown = mutableListOf<Uuid>()
        showLive(source, MomentsViewMode.Timeline, dark = false, onDetail = { shown += it })
        waitForIdle()
        assertEquals(moments.first().id, shown.last())
        source.value = listOf(moment(99)) + moments
        waitForIdle()
        assertEquals(moments.first().id, shown.last())
    }

    @Test
    fun theDividerResizesTheFeedPaneBetweenItsMinimums() = runDesktopComposeUiTest(1440, 800) {
        val stored = mutableListOf<Dp>()
        showLive(mutableStateOf(moments), MomentsViewMode.Timeline, dark = false, onFeedPaneWidthChange = { stored += it })
        waitForIdle()
        val divider = onNode(hasContentDescription("Resize the feed and moment panes"))
        fun dividerLeft() = divider.fetchSemanticsNode().boundsInRoot.left
        val range = MomentsLayoutSpec.feedPaneWidthRange(1440.dp)
        val start = dividerLeft()
        assertEquals(MomentsLayoutSpec.feedPaneWidth(1440.dp).value, start, 1f)

        divider.performTouchInput { swipeRight(startX = centerX, endX = centerX + 2000f) }
        waitForIdle()
        assertEquals(range.endInclusive.value, dividerLeft(), 1f)
        assertEquals(range.endInclusive, stored.single())
        save("pane-resized-widest-light")

        divider.performTouchInput { swipeLeft(startX = centerX, endX = centerX - 2000f) }
        waitForIdle()
        assertEquals(range.start.value, dividerLeft(), 1f)
        assertEquals(range.start, stored.last())
        save("pane-resized-narrowest-light")

        divider.requestFocus()
        divider.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals((range.start + MomentsLayoutSpec.FeedPaneResizeStep).value, dividerLeft(), 1f)
        assertEquals(range.start + MomentsLayoutSpec.FeedPaneResizeStep, stored.last())
    }

    @Test
    fun aNewerMomentShowsWhenTheFeedIsAtItsTop() = runDesktopComposeUiTest(390, 844) {
        val source = mutableStateOf(talkFirst.drop(1))
        showLive(source, MomentsViewMode.Timeline, dark = false)
        waitForIdle()
        source.value = talkFirst
        waitForIdle()
        onNode(hasText(talkFirst.first().description)).assertIsDisplayed()
    }

    @Test
    fun aMomentOpenedFromAChatStaysInViewWhenANewerOneArrives() = runDesktopComposeUiTest(390, 844) {
        val opened = talkFirst[1]
        val state = mutableStateOf(MomentsFeedUiState(moments = talkFirst.drop(1)))
        showUi({ state.value }, MomentsViewMode.Timeline, dark = false, initialMomentIds = listOf(opened.id))
        waitForIdle()
        state.value = MomentsFeedUiState(moments = talkFirst)
        waitForIdle()
        onNode(hasText(opened.description)).assertIsDisplayed()
        onNode(hasText(talkFirst.first().description)).assertIsNotDisplayed()
    }

    @Test
    fun crossingTheWideBreakpointKeepsTheScrolledFeed() = runDesktopComposeUiTest(1000, 800) {
        val width = mutableStateOf(411.dp)
        showLive(mutableStateOf(moments), MomentsViewMode.Timeline, dark = false, width = width)
        waitForIdle()
        onNode(hasScrollAction()).performScrollToIndex(6)
        waitForIdle()
        onAllNodes(hasText(moments[0].description)).assertCountEquals(0)
        width.value = 900.dp
        waitForIdle()
        onAllNodes(hasText(moments[0].description)).assertCountEquals(0)
        width.value = 411.dp
        waitForIdle()
        onAllNodes(hasText(moments[0].description)).assertCountEquals(0)
    }
}
