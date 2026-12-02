package id.homebase.photobase.ui

import androidx.compose.animation.AnimatedVisibility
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
    private val photos = List(3) { galleryItem() }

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

    private fun ComposeUiTest.showViewer(
        direction: LayoutDirection = LayoutDirection.Ltr,
        loaded: Map<Int, List<PhotoGalleryItem>> = mapOf(day to photos),
        layout: GalleryLayout = GalleryLayout(LibraryDays(intArrayOf(day), intArrayOf(loaded.getValue(day).size)), newestFirst = true),
        asking: State<Boolean> = mutableStateOf(false),
        onInfo: ((PhotoGalleryItem) -> Unit)? = null,
    ): () -> Int? {
        val opened = mutableStateOf(loaded.getValue(layout.locate(0).first)[0].fileId)
        val unread = mutableStateOf<Pair<Int, Int>?>(null)
        setContent {
            KoinIsolatedContext(koin) {
                CompositionLocalProvider(LocalLayoutDirection provides direction) {
                    SharedTransitionLayout {
                        AnimatedVisibility(visible = true) {
                            Box(Modifier.size(400.dp, 800.dp)) {
                                GalleryViewer(
                                    openedFileId = opened.value,
                                    layout = layout,
                                    loaded = loaded,
                                    onAction = { if (it is PhotoGalleryUiAction.Open) opened.value = it.item.fileId },
                                    onMoveToBin = null,
                                    photoActions = null,
                                    onAddToAlbum = {},
                                    onInfo = onInfo,
                                    infoEdge = remember { AdaptiveSheetEdge() },
                                    infoShown = { false },
                                    motionReplay = 0,
                                    onReplay = {},
                                    onUnreadPage = { unread.value = it },
                                    sharedTransitionScope = this@SharedTransitionLayout,
                                    animatedVisibilityScope = this@AnimatedVisibility,
                                )
                                if (asking.value) ConfirmDialog(text = "Move to bin?", confirmLabel = "Move", onConfirm = {}, onDismiss = {})
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        return { unread.value?.let { layout.photoOf(it.first, it.second) } ?: layout.photoOf(opened.value, loaded) }
    }

    private fun ComposeUiTest.press(key: Key) {
        onRoot().performKeyInput { pressKey(key) }
        waitForIdle()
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
}
