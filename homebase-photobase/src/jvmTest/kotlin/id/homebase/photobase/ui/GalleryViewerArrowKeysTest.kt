package id.homebase.photobase.ui

import id.homebase.core.ui.ScreenViewers
import id.homebase.core.ui.LocalScreenViewers
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.Dispatchers
import id.homebase.core.ui.viewerOverScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import id.homebase.core.HomebaseConstants
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventInput
import kotlin.test.assertTrue
import kotlin.test.assertNotNull
import kotlin.test.assertFalse
import id.homebase.photobase.info.PhotoInfoSource
import id.homebase.photobase.info.PhotoInfoPanel
import id.homebase.photobase.info.PhotoInfoComments
import id.homebase.photobase.info.PhotoEdit
import id.homebase.common.util.formatBytes
import id.homebase.api.image.ImageMetadata
import id.homebase.api.client.location.LocationPreview
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.ViewModelStore
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.click
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.runtime.Composable
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.cache.DriveFileProviderCached
import id.homebase.api.client.drives.files.DriveFileHttpProvider
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.client.payload.PayloadReader
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.OkioFileOperationsProvider
import id.homebase.api.video.VideoPreloadService
import id.homebase.api.video.VideoPreloader
import id.homebase.api.video.videoAccess
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.widget.AdaptiveSheetEdge
import id.homebase.core.widget.ConfirmDialog
import id.homebase.photobase.gallery.GalleryLayout
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoMover
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.photobase.gallery.galleryItem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpStatusCode
import kotlin.io.path.createTempDirectory
import kotlin.uuid.Uuid
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okio.FileSystem
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import org.koin.dsl.onClose

@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class GalleryViewerArrowKeysTest {
    private val day = 20_000
    // Sizes apart, so Info shows which photo it's about.
    private val photos = List(3) { galleryItem().copy(payload = PayloadDescriptor(key = "photo_main", contentType = "image/jpeg", bytesWritten = (it + 1) * 1_000_000L)) }

    private val scope = CoroutineScope(SupervisorJob())
    private val cacheDir = createTempDirectory("gallery-viewer-test")
    private val koin = koinApplication {
        modules(module {
            single { ImageLoader.Builder(PlatformContext.INSTANCE).build() }
            single { LocalAttachmentContextStore(EventBus(), scope) }
            single { HttpClient(MockEngine { respondError(HttpStatusCode.NotFound) }) } onClose { it?.close() }
            single { CredentialsManager() }
            single<FileOperationsProvider> { OkioFileOperationsProvider(FileSystem.SYSTEM, cacheDir.toString()) }
            single { DriveFileProviderCached(get(), get(), get()) }
            single { DriveFileProvider(get(), get(), get()) }
            single { PayloadReader(get(), PeerFileByGlobalTransitProvider(get(), get(), DriveFileHttpProvider(get(), get()), get()), get()) }
            single {
                val reader = get<PayloadReader>()
                VideoPreloader({ reader.videoAccess(it.location) }, get())
            }
            single { VideoPreloadService(get()) }
        })
    }

    @AfterTest
    fun tearDown() {
        koin.close()
        scope.cancel()
        cacheDir.toFile().deleteRecursively()
    }

    @Test
    fun theViewerCountsOnItsScreenWhileItIsDrawnAndNotAfterItLeaves() = runComposeUiTest {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val viewModel = PhotoGalleryViewModel(
            source = { _, _ -> mapOf(day to photos) },
            mover = PhotoMover(NoServer, filesOf = { emptyList() }, binned = { emptyList() }, sync = {}),
            libraryDays = kotlinx.coroutines.flow.flowOf(LibraryDays(intArrayOf(day), intArrayOf(photos.size))),
        )
        val viewModels = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        val backs = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
        val viewers = ScreenViewers()
        val onScreen = mutableStateOf(true)
        setContent {
            KoinIsolatedContext(koin) {
                CompositionLocalProvider(
                    LocalViewModelStoreOwner provides viewModels,
                    LocalNavigationEventDispatcherOwner provides backs,
                    LocalScreenViewers provides viewers,
                ) {
                    if (onScreen.value) {
                        PhotoGalleryScreen(viewModel, onOpenSettings = null, backupIndicator = {}, haptics = object : id.homebase.core.haptics.Haptics { override fun perform(event: id.homebase.core.haptics.HapticEvent) {} })
                    }
                }
            }
        }
        waitUntil(timeoutMillis = 5_000) { viewModel.uiState.value.loaded.isNotEmpty() }
        waitForIdle()
        assertEquals(0, viewers.count, "the grid alone holds no viewer")

        viewModel.onAction(PhotoGalleryUiAction.Open(photos[0]))
        waitUntil(timeoutMillis = 5_000) { viewers.count > 0 }
        viewModel.onAction(PhotoGalleryUiAction.CloseViewer)
        waitUntil(timeoutMillis = 5_000) { viewers.count == 0 }

        viewModel.onAction(PhotoGalleryUiAction.Open(photos[0]))
        waitUntil(timeoutMillis = 5_000) { viewers.count > 0 }
        onScreen.value = false
        waitForIdle()
        assertEquals(0, viewers.count, "leaving with the viewer open gives the bar back")
        Dispatchers.resetMain()
    }

    private fun ComposeUiTest.showViewer(
        direction: LayoutDirection = LayoutDirection.Ltr,
        loaded: Map<Int, List<PhotoGalleryItem>> = mapOf(day to photos),
        layout: GalleryLayout = GalleryLayout(LibraryDays(intArrayOf(day), intArrayOf(loaded.getValue(day).size)), newestFirst = true),
        asking: State<Boolean> = mutableStateOf(false),
        onInfo: ((PhotoGalleryItem) -> Unit)? = null,
        wide: Boolean = false,
        docked: Docked? = null,
        open: State<Boolean> = mutableStateOf(true),
    ): () -> Int? {
        val opened = mutableStateOf(loaded.getValue(layout.locate(0).first)[0].fileId)
        val unread = mutableStateOf<Pair<Int, Int>?>(null)
        val wideWindow = wide || docked != null
        val viewModels = object : ViewModelStoreOwner {
            override val viewModelStore = ViewModelStore()
        }
        val backs = object : NavigationEventDispatcherOwner {
            override val navigationEventDispatcher = NavigationEventDispatcher()
        }
        val escape = EscapeIsBack().also { backs.navigationEventDispatcher.addInput(it) }
        setContent {
            KoinIsolatedContext(koin) {
                CompositionLocalProvider(
                    LocalLayoutDirection provides direction,
                    LocalViewModelStoreOwner provides viewModels,
                    LocalNavigationEventDispatcherOwner provides backs,
                ) {
                    SharedTransitionLayout(Modifier.onKeyEvent { escape.onKeyEvent(it) }) {
                        // As the screen does: the grid and the viewer are one AnimatedContent.
                        AnimatedContent(open.value, transitionSpec = { viewerOverScreen(opening = targetState) }) { shown ->
                            if (shown) {
                                Box(if (wideWindow) Modifier.size(1000.dp, 700.dp) else Modifier.size(400.dp, 800.dp)) {
                                    GalleryViewer(
                                        openedFileId = opened.value,
                                        layout = layout,
                                        loaded = loaded,
                                        onAction = {
                                            when (it) {
                                                is PhotoGalleryUiAction.Open -> opened.value = it.item.fileId
                                                PhotoGalleryUiAction.CloseViewer -> docked?.viewerClosed = true
                                                else -> Unit
                                            }
                                        },
                                        onMoveToBin = null,
                                        photoActions = null,
                                        onAddToAlbum = {},
                                        onInfo = docked?.let { d -> { item: PhotoGalleryItem -> d.info.value = item } } ?: onInfo,
                                        infoEdge = remember { AdaptiveSheetEdge() },
                                        infoShown = { docked?.info?.value != null },
                                        wide = wideWindow,
                                        infoPanel = docked?.let { d -> { item -> d.Panel(item) } },
                                        onCloseInfo = { docked?.info?.value = null },
                                        motionReplay = 0,
                                        onReplay = {},
                                        onUnreadPage = { unread.value = it },
                                        sharedTransitionScope = this@SharedTransitionLayout,
                                        animatedVisibilityScope = this@AnimatedContent,
                                    )
                                    if (asking.value) ConfirmDialog(text = "Move to bin?", confirmLabel = "Move", onConfirm = {}, onDismiss = {})
                                }
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        return { unread.value?.let { layout.photoOf(it.first, it.second) } ?: layout.photoOf(opened.value, loaded) }
    }

    /** What a desktop window does with an Esc nothing took. */
    private class EscapeIsBack : NavigationEventInput() {
        fun onKeyEvent(event: KeyEvent): Boolean {
            if (event.type != KeyEventType.KeyDown || event.key != Key.Escape) return false
            dispatchOnBackCompleted()
            return true
        }
    }

    /** Info as the screen docks it on a wide window, with a comment field. */
    class Docked {
        val info = mutableStateOf<PhotoGalleryItem?>(null)
        var viewerClosed = false

        @Composable
        fun Panel(item: PhotoGalleryItem) {
            val draft = remember { PhotoCommentDraft() }
            PhotoInfoPanel(
                item = item,
                source = NoInfo,
                albums = emptyList(),
                backedUp = false,
                editable = false,
                onClose = { info.value = null },
                comments = PhotoInfoComments(thread = { TextButton(onClick = {}) { Text("React") } }, field = { expand -> PhotoCommentField(item.fileId, draft, {}, expand) }),
            )
        }
    }

    private object NoInfo : PhotoInfoSource {
        override val mapsOnline = false
        override suspend fun camera(item: PhotoGalleryItem): ImageMetadata? = null
        override suspend fun preview(latitude: Double, longitude: Double): LocationPreview = error("offline")
        override suspend fun address(latitude: Double, longitude: Double): String? = null
        override suspend fun tile(zoom: Int, x: Int, y: Int): ByteArray? = null
        override suspend fun save(item: PhotoGalleryItem, edit: PhotoEdit) = Unit
    }

    private fun ComposeUiTest.infoShows(photo: Int) =
        onNodeWithText(formatBytes(photos[photo].payload.bytesWritten!!), substring = true).assertExists()

    private fun ComposeUiTest.showArrows() {
        onNodeWithTag(VIEWER_PHOTOS_TAG).performMouseInput { moveTo(center) }
        waitForIdle()
    }

    /** With the clock held, steps until a bar shows; how long that took. */
    private fun ComposeUiTest.untilBarsShow(): Long {
        val start = mainClock.currentTime
        while (onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isEmpty()) {
            assertTrue(mainClock.currentTime - start < 2_000, "the bars never came in")
            mainClock.advanceTimeByFrame()
        }
        return mainClock.currentTime - start
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun theBarsStayOutOfTheFlight() = runComposeUiTest {
        val open = mutableStateOf(false)
        showViewer(open = open)
        mainClock.autoAdvance = false
        open.value = true
        // From the open's first frame: the bars mustn't show and then fly with the photo.
        val took = untilBarsShow()
        assertTrue(took >= FLIGHT_MS, "bars after $took ms, before the flight landed")
        mainClock.autoAdvance = true
        waitForIdle()
        // One per composed page: the open photo and its neighbour.
        assertTrue(onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty())
        mainClock.autoAdvance = false
        open.value = false
        // Gone as the close starts, not fading out as the photo flies back to its tile.
        repeat(2) { mainClock.advanceTimeByFrame() }
        onAllNodesWithContentDescription("Back").assertCountEquals(0)
    }

    @Test
    fun aVideoPlayerWaitsForTheFlightToLand() = runComposeUiTest {
        val videos = List(3) { galleryItem().copy(payload = PayloadDescriptor(key = "video_main", contentType = "video/mp4", bytesWritten = 1_000_000L)) }
        val open = mutableStateOf(false)
        showViewer(open = open, loaded = mapOf(day to videos))
        mainClock.autoAdvance = false
        open.value = true
        val start = mainClock.currentTime
        // A native video view can't follow the flight: neither the player nor its bars until it lands.
        while (mainClock.currentTime - start < FLIGHT_MS - 50) {
            mainClock.advanceTimeByFrame()
            onNodeWithTag("fullScreenVideo").assertDoesNotExist()
            onAllNodesWithContentDescription("Back").assertCountEquals(0)
        }
    }

    @Test
    fun barsStillComingInLeaveAtOnceOnClose() = runComposeUiTest {
        val open = mutableStateOf(false)
        showViewer(open = open)
        mainClock.autoAdvance = false
        open.value = true
        // Through the flight to the frames where the bars have only begun to come in.
        untilBarsShow()
        repeat(3) { mainClock.advanceTimeByFrame() }
        open.value = false
        repeat(2) { mainClock.advanceTimeByFrame() }
        onAllNodesWithContentDescription("Back").assertCountEquals(0)
    }

    @Test
    fun aTapDuringTheFlightDoesNotHideBarsThatHaveNotComeIn() = runComposeUiTest {
        val open = mutableStateOf(false)
        showViewer(open = open)
        mainClock.autoAdvance = false
        open.value = true
        repeat(5) { mainClock.advanceTimeByFrame() }
        onRoot().performTouchInput { click(center) }
        untilBarsShow()
        // Past a photo's double-tap wait, after which it would report that tap.
        mainClock.advanceTimeBy(1_000)
        assertTrue(onAllNodesWithContentDescription("Back").fetchSemanticsNodes().isNotEmpty(), "a tap pressed mid-flight hid the bars")
    }

    @Test
    fun aCloseTurnedBackIntoAnOpenKeepsTheBarsOutUntilItLands() = runComposeUiTest {
        val open = mutableStateOf(false)
        showViewer(open = open)
        mainClock.autoAdvance = false
        open.value = true
        untilBarsShow()
        open.value = false
        repeat(5) { mainClock.advanceTimeByFrame() }
        open.value = true
        repeat(3) {
            mainClock.advanceTimeByFrame()
            onAllNodesWithContentDescription("Back").assertCountEquals(0)
        }
        untilBarsShow()
    }

    @Test
    fun arrowsTurnToTheNextAndPreviousPhoto() = runComposeUiTest {
        val shown = showViewer()
        press(Key.DirectionRight)
        assertEquals(1, shown())
        press(Key.DirectionRight)
        assertEquals(2, shown())
        press(Key.DirectionLeft)
        assertEquals(1, shown())
    }

    @Test
    fun arrowsFollowRtlDirection() = runComposeUiTest {
        val shown = showViewer(LayoutDirection.Rtl)
        press(Key.DirectionLeft)
        assertEquals(1, shown())
        press(Key.DirectionRight)
        assertEquals(0, shown())
    }

    @Test
    fun arrowsTurnAcrossDaysNotReadYet() = runComposeUiTest {
        val days = intArrayOf(40, 30, 20, 10)
        val shown = showViewer(
            loaded = mapOf(40 to photos.take(1)),
            layout = GalleryLayout(LibraryDays(days, IntArray(days.size) { 1 }), newestFirst = true),
        )
        repeat(3) { press(Key.DirectionRight) }
        assertEquals(3, shown())
    }

    @Test
    fun aSwipeUpOpensInfoForThePhotoShownNow() = runComposeUiTest {
        var info: PhotoGalleryItem? = null
        showViewer(onInfo = { info = it })
        press(Key.DirectionRight)
        onRoot().performTouchInput { swipeUp() }
        waitForIdle()
        assertEquals(photos[1].fileId, info?.fileId)
    }

    @Test
    fun aSwipeUpThatDriftsSidewaysOpensInfoAndKeepsThePhoto() = runComposeUiTest {
        var info: PhotoGalleryItem? = null
        val shown = showViewer(onInfo = { info = it })
        onRoot().performTouchInput {
            swipe(center, center + Offset(viewConfiguration.touchSlop * 1.5f, -200.dp.toPx()), durationMillis = 300)
        }
        waitForIdle()
        assertEquals(0, shown())
        assertEquals(photos[0].fileId, info?.fileId)
    }

    @Test
    fun aSidewaysSwipeThatDriftsUpTurnsThePageAndLeavesInfo() = runComposeUiTest {
        var info: PhotoGalleryItem? = null
        val shown = showViewer(onInfo = { info = it })
        onRoot().performTouchInput {
            swipe(center, center + Offset(-width * 0.6f, -60.dp.toPx()), durationMillis = 200)
        }
        waitForIdle()
        assertEquals(1, shown())
        assertNull(info)
    }

    private fun video() = galleryItem().copy(payload = PayloadDescriptor(key = "photo_main", contentType = "video/mp4"))

    @Test
    fun arrowsTurnFromAVideoItOpensOn() = runComposeUiTest {
        val shown = showViewer(loaded = mapOf(day to listOf(video()) + photos.take(2)))
        press(Key.DirectionRight)
        assertEquals(1, shown())
    }

    @Test
    fun arrowsTurnOnceAPhotoIsNoLongerNearby() = runComposeUiTest {
        val items = listOf(photos[0], video(), video(), photos[1])
        val shown = showViewer(loaded = mapOf(day to items))
        repeat(3) { press(Key.DirectionRight) }
        assertEquals(3, shown())
    }

    @Test
    fun arrowsTurnFromAVideoAcrossDaysNotReadYet() = runComposeUiTest {
        val days = intArrayOf(40, 30, 20, 10)
        val shown = showViewer(
            loaded = mapOf(40 to listOf(video())),
            layout = GalleryLayout(LibraryDays(days, IntArray(days.size) { 1 }), newestFirst = true),
        )
        repeat(3) { press(Key.DirectionRight) }
        assertEquals(3, shown())
    }

    @Test
    fun aDialogOverTheViewerKeepsTheKeysUntilItCloses() = runComposeUiTest {
        val asking = mutableStateOf(false)
        val shown = showViewer(loaded = mapOf(day to listOf(video()) + photos.take(2)), asking = asking)
        asking.value = true
        waitForIdle()
        onNode(isDialog()).performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals(0, shown())
        onNode(isDialog()).assertExists()

        asking.value = false
        waitForIdle()
        press(Key.DirectionRight)
        assertEquals(1, shown())
    }
    // A date edit moves the open photo to another day: the viewer stays on it, wherever the gallery gets it from.
    private fun ComposeUiTest.moveOpenPhoto(steps: List<Pair<GalleryLayout, Map<Int, List<PhotoGalleryItem>>>>): Pair<Uuid, () -> Uuid?> {
        val first = steps.first()
        val layout = mutableStateOf(first.first)
        val loaded = mutableStateOf(first.second)
        val opened = mutableStateOf<Uuid?>(photos[1].fileId)
        setContent {
            KoinIsolatedContext(koin) {
                SharedTransitionLayout {
                    AnimatedVisibility(visible = true) {
                        Box(Modifier.size(400.dp, 800.dp)) {
                            GalleryViewer(
                                openedFileId = opened.value,
                                layout = layout.value,
                                loaded = loaded.value,
                                onAction = {
                                    when (it) {
                                        is PhotoGalleryUiAction.Open -> opened.value = it.item.fileId
                                        is PhotoGalleryUiAction.CloseViewer -> opened.value = null
                                        else -> Unit
                                    }
                                },
                                onMoveToBin = null,
                                photoActions = null,
                                onAddToAlbum = {},
                                onInfo = null,
                                infoEdge = remember { AdaptiveSheetEdge() },
                                infoShown = { false },
                                wide = false,
                                infoPanel = null,
                                onCloseInfo = {},
                                motionReplay = 0,
                                onReplay = {},
                                onUnreadPage = {},
                                sharedTransitionScope = this@SharedTransitionLayout,
                                animatedVisibilityScope = this@AnimatedVisibility,
                            )
                        }
                    }
                }
            }
        }
        waitForIdle()
        for ((nextLayout, nextLoaded) in steps.drop(1)) {
            layout.value = nextLayout
            loaded.value = nextLoaded
            waitForIdle()
        }
        return photos[1].fileId to { opened.value }
    }

    private fun days(vararg days: Pair<Int, List<PhotoGalleryItem>>) =
        GalleryLayout(LibraryDays(days.map { it.first }.toIntArray(), days.map { it.second.size }.toIntArray()), newestFirst = true) to days.toMap()

    @Test
    fun aPhotoMovedToAnotherShownDayStaysOpen() = runComposeUiTest {
        val (moved, open) = moveOpenPhoto(listOf(
            days(30 to photos.take(2), 10 to photos.drop(2)),
            days(30 to photos.take(1), 10 to listOf(photos[2], photos[1])),
        ))
        assertEquals(moved, open())
    }

    @Test
    fun theIKeyDocksInfoBesideThePhotoWhichShrinksToMakeRoom() = runComposeUiTest {
        val docked = Docked()
        showViewer(docked = docked)
        onNodeWithTag(VIEWER_PHOTOS_TAG).assertWidthIsEqualTo(1000.dp)

        press(Key.I)
        assertEquals(photos[0].fileId, docked.info.value?.fileId)
        infoShows(0)
        onNodeWithTag(VIEWER_PHOTOS_TAG).assertWidthIsEqualTo(640.dp)

        press(Key.I)
        assertNull(docked.info.value)
        onNodeWithTag(VIEWER_PHOTOS_TAG).assertWidthIsEqualTo(1000.dp)
    }

    @Test
    fun arrowKeysTurnWithInfoDockedAndInfoFollows() = runComposeUiTest {
        val docked = Docked()
        val shown = showViewer(docked = docked)
        press(Key.I)
        press(Key.DirectionRight)
        assertEquals(1, shown())
        infoShows(1)
        press(Key.DirectionRight)
        assertEquals(2, shown())
        infoShows(2)
        press(Key.DirectionLeft)
        assertEquals(1, shown())
        infoShows(1)
        assertNotNull(docked.info.value)
    }

    @Test
    fun theSideArrowsTurnWithInfoDockedAndTheKeysStillDo() = runComposeUiTest {
        val docked = Docked()
        val shown = showViewer(docked = docked)
        press(Key.I)
        showArrows()
        onNodeWithContentDescription("Previous item").assertDoesNotExist()
        onNodeWithContentDescription("Next item").performClick()
        waitForIdle()
        assertEquals(1, shown())
        infoShows(1)

        showArrows()
        onNodeWithContentDescription("Next item").performClick()
        waitForIdle()
        assertEquals(2, shown())
        onNodeWithContentDescription("Next item").assertDoesNotExist()
        onNodeWithContentDescription("Previous item").performClick()
        waitForIdle()
        assertEquals(1, shown())

        press(Key.DirectionLeft)
        assertEquals(0, shown())
        infoShows(0)
        assertNotNull(docked.info.value)
    }

    @Test
    fun theSideArrowsFadeAfterTheMouseRests() = runComposeUiTest {
        showViewer(wide = true)
        onNodeWithContentDescription("Next item").assertDoesNotExist()
        mainClock.autoAdvance = false
        showArrows()
        mainClock.advanceTimeBy(500)
        onNodeWithContentDescription("Next item").assertExists()
        mainClock.advanceTimeBy(3_000)
        onNodeWithContentDescription("Next item").assertDoesNotExist()
    }

    @Test
    fun keysTypedInTheCommentFieldStayInIt() = runComposeUiTest {
        val docked = Docked()
        val shown = showViewer(docked = docked)
        press(Key.I)
        val field = onNode(hasSetTextAction())
        field.performClick()
        field.performTextInput("hi")
        field.performKeyInput {
            pressKey(Key.DirectionLeft)
            pressKey(Key.DirectionRight)
            pressKey(Key.I)
        }
        waitForIdle()
        assertEquals(0, shown())
        assertNotNull(docked.info.value)

        onNodeWithTag(VIEWER_PHOTOS_TAG).performMouseInput { click(center) }
        waitForIdle()
        press(Key.DirectionRight)
        assertEquals(1, shown())
    }

    @Test
    fun escClosesDockedInfoBeforeTheViewer() = runComposeUiTest {
        val docked = Docked()
        showViewer(docked = docked)
        press(Key.I)
        press(Key.Escape)
        assertNull(docked.info.value)
        assertFalse(docked.viewerClosed)
        press(Key.Escape)
        assertTrue(docked.viewerClosed)
    }

    @Test
    fun aNarrowWindowHasNoSideArrowsAndKeepsTheSwipeUp() = runComposeUiTest {
        var info: PhotoGalleryItem? = null
        showViewer(onInfo = { info = it })
        showArrows()
        onNodeWithContentDescription("Next item").assertDoesNotExist()
        onRoot().performTouchInput { swipeUp() }
        waitForIdle()
        assertEquals(photos[0].fileId, info?.fileId)
    }

    @Test
    fun aButtonClickedInThePanelLeavesTheKeysWithThePhoto() = runComposeUiTest {
        val docked = Docked()
        val shown = showViewer(docked = docked)
        press(Key.I)
        onNodeWithText("React").performMouseInput { click(center) }
        waitForIdle()
        press(Key.DirectionRight)
        assertEquals(1, shown())
        press(Key.I)
        assertNull(docked.info.value)
    }

    @Test
    fun dockedInfoStaysOnThePhotoBeforeWhileADayIsRead() = runComposeUiTest {
        val docked = Docked()
        val days = intArrayOf(40, 30)
        val shown = showViewer(
            loaded = mapOf(40 to photos.take(1)),
            layout = GalleryLayout(LibraryDays(days, IntArray(days.size) { 1 }), newestFirst = true),
            docked = docked,
        )
        press(Key.I)
        press(Key.DirectionRight)
        assertEquals(1, shown())
        infoShows(0)
        onNodeWithTag(VIEWER_PHOTOS_TAG).assertWidthIsEqualTo(640.dp)
    }

    @Test
    fun aSwipeUpDocksInfoOnAWideWindow() = runComposeUiTest {
        val docked = Docked()
        showViewer(docked = docked)
        onNodeWithTag(VIEWER_PHOTOS_TAG).performTouchInput { swipeUp() }
        waitForIdle()
        assertEquals(photos[0].fileId, docked.info.value?.fileId)
        infoShows(0)
    }

    @Test
    fun theIKeyWorksAgainAfterInfoClosesFromItsCommentField() = runComposeUiTest {
        val docked = Docked()
        showViewer(docked = docked)
        press(Key.I)
        onNode(hasSetTextAction()).performClick()
        waitForIdle()
        press(Key.Escape)
        assertNull(docked.info.value)
        press(Key.I)
        assertNotNull(docked.info.value)
    }

    @Test
    fun clickingAnArrowKeepsItShownUnderTheRestingMouse() = runComposeUiTest {
        showViewer(wide = true)
        mainClock.autoAdvance = false
        showArrows()
        mainClock.advanceTimeBy(500)
        onNodeWithContentDescription("Next item").performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(1_500)
        onNodeWithContentDescription("Next item").performMouseInput { click(center) }
        mainClock.advanceTimeBy(1_500)
        onNodeWithContentDescription("Next item").assertExists()
    }
}

private const val FLIGHT_MS = HomebaseConstants.Animation.CHAT_IMAGE_FULL_SCREEN_TRANSITION_DURATION
