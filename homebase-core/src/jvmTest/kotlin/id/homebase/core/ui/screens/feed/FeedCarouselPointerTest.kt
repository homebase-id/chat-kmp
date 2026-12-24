package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.SuccessResult
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.ui.screens.feed.widget.FeedMinMediaAspect
import id.homebase.core.ui.screens.moments.widget.MomentMediaGallery
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect
import com.github.panpf.zoomimage.util.setMainThreadChecker
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import sun.misc.Unsafe

@OptIn(ExperimentalTestApi::class)
class FeedCarouselPointerTest {
    // Stripes, so a zoom shows in a capture.
    private val photo = Bitmap().apply {
        allocN32Pixels(80, 100)
        Canvas(this).run {
            clear(Color.WHITE)
            val black = Paint().apply { color = Color.BLACK }
            for (x in 0 until 80 step 8) drawRect(Rect.makeXYWH(x.toFloat(), 0f, 4f, 100f), black)
        }
    }

    @BeforeTest
    fun startDi() {
        // zoomimage checks for the AWT thread; this harness drives input from its own.
        setMainThreadChecker { true }
        startKoin {
            modules(
                module {
                    single { AvatarResolver(MutableStateFlow(emptyList())) }
                    single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
                    single<ImageLoader> {
                        ImageLoader.Builder(PlatformContext.INSTANCE).components {
                            add(
                                Interceptor { chain ->
                                    val key = (chain.request.data as? HomebaseImageData)?.payloadKey ?: "photo"
                                    SuccessResult(photo.asImage(), chain.request.newBuilder().data(key).build(), DataSource.MEMORY)
                                },
                            )
                        }.build()
                    }
                    single {
                        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
                        unsafe.allocateInstance(HomebaseImageLoader::class.java) as HomebaseImageLoader
                    }
                },
            )
        }
    }

    @AfterTest
    fun stopDi() {
        stopKoin()
        setMainThreadChecker(null)
    }

    private val payloads = List(3) {
        PayloadDescriptor(
            key = "pst_mdi$it",
            contentType = "image/jpeg",
            previewThumbnail = ThumbnailDescriptor(800, 1000, "image/png"),
        )
    }

    private var opens = 0
    private var likes = 0

    private fun ComposeUiTest.showFeed(
        items: List<PayloadDescriptor> = payloads,
        minAspect: Float? = FeedMinMediaAspect,
        fillers: Int = 10,
        width: Int = 400,
    ): LazyListState {
        lateinit var listState: LazyListState
        setContent {
            HomebaseTheme {
                listState = rememberLazyListState()
                Box(Modifier.size(width.dp, 700.dp)) {
                    LazyColumn(state = listState) {
                        item {
                            MomentMediaGallery(
                                payloads = items,
                                fileId = Uuid.random(),
                                driveId = Uuid.random(),
                                keyHeader = KeyHeader.empty(),
                                isEncrypted = false,
                                modifier = Modifier.testTag(Carousel),
                                onMediaClick = { opens++ },
                                onDoubleTap = { likes++ },
                                sharedTransitionScope = null,
                                animatedVisibilityScope = null,
                                messageId = Uuid.random(),
                                downloadingFiles = emptySet(),
                                minAspect = minAspect,
                                peer = null,
                            )
                        }
                        items(fillers) { Box(Modifier.fillMaxWidth().height(300.dp)) }
                    }
                }
            }
        }
        waitForIdle()
        return listState
    }

    @Test
    fun wheelOverCarouselScrollsTheFeed() = runDesktopComposeUiTest {
        assertWheelScrollsTheFeed(showFeed())
        onNodeWithTag(Carousel).performMouseInput { moveTo(center) }
        waitForIdle()
        onAllNodesWithContentDescription(Next).assertCountEquals(1)
        onAllNodesWithContentDescription(Previous).assertCountEquals(0)
    }

    // No minimum aspect, as in the Moments timeline: the photo is zoomable.
    @Test
    fun wheelOverAZoomablePhotoScrollsTheFeed() = runDesktopComposeUiTest {
        assertWheelScrollsTheFeed(showFeed(listOf(payloads.first()), minAspect = null))
    }

    @Test
    fun wheelOverAZoomablePhotoDoesNotZoomIt() = runDesktopComposeUiTest {
        // Nothing to scroll, so only a zoom could change what's drawn; both ways, as macOS reverses the wheel.
        showFeed(listOf(payloads.first()), minAspect = null, fillers = 0)
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        val before = onNodeWithTag(Carousel).captureToImage().toPixelMap()
        for (delta in listOf(-1f, 1f)) {
            onNodeWithTag(Carousel).performMouseInput {
                moveTo(center)
                repeat(3) { scroll(delta) }
            }
            mainClock.advanceTimeBy(1_000)
            waitForIdle()
            val after = onNodeWithTag(Carousel).captureToImage().toPixelMap()
            assertTrue(
                (0 until before.width).all { x -> (0 until before.height).all { y -> before[x, y] == after[x, y] } },
                "the wheel ($delta) zoomed the photo",
            )
        }
    }

    private fun ComposeUiTest.assertWheelScrollsTheFeed(listState: LazyListState) {
        onNodeWithTag(Carousel).performMouseInput {
            moveTo(center)
            repeat(5) { scroll(3f) }
        }
        waitForIdle()
        assertTrue(
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
            "the wheel over the carousel never reached the feed list",
        )
    }

    @Test
    fun doubleTapOnACarouselPhotoLikesWithoutOpening() = runDesktopComposeUiTest {
        showFeed()
        onNodeWithTag(Carousel).performTouchInput { doubleClick(center) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(1, likes)
        assertEquals(0, opens)
    }

    @Test
    fun hoverShowsPageArrowsOnlyWhereThereIsAPage() = runDesktopComposeUiTest {
        showFeed()
        onAllNodesWithContentDescription(Next).assertCountEquals(0)
        onNodeWithTag(Carousel).performMouseInput { moveTo(center) }
        waitForIdle()
        onAllNodesWithContentDescription(Previous).assertCountEquals(0)

        onNodeWithContentDescription(Next).performClick()
        waitForIdle()
        onAllNodesWithContentDescription(Previous).assertCountEquals(1)

        onNodeWithContentDescription(Next).performClick()
        waitForIdle()
        onAllNodesWithContentDescription(Next).assertCountEquals(0)
        onAllNodesWithContentDescription(Previous).assertCountEquals(1)

        onNodeWithContentDescription(Previous).performClick()
        waitForIdle()
        onAllNodesWithContentDescription(Next).assertCountEquals(1)
        onAllNodesWithContentDescription(Previous).assertCountEquals(1)
    }

    @Test
    fun theFeedFrameFollowsTheFirstItem() = runDesktopComposeUiTest {
        showFeed(
            listOf(1600 to 900, 900 to 1200).mapIndexed { i, (w, h) ->
                PayloadDescriptor(key = "pst_mdi$i", contentType = "image/jpeg", previewThumbnail = ThumbnailDescriptor(w, h, "image/png"))
            },
        )
        onNodeWithTag(Carousel).assertHeightIsEqualTo(225.dp)
    }

    // The height cap sets a 560dp square frame in a 1000dp card; the 4:5 photo must crop to fill it.
    @Test
    fun aCappedFrameNarrowsToTheFirstItemAndCropsThePage() = runDesktopComposeUiTest(width = 1200, height = 800) {
        showFeed(
            List(2) { PayloadDescriptor(key = "pst_mdi$it", contentType = "image/jpeg", previewThumbnail = ThumbnailDescriptor(1000, 1000, "image/png")) },
            width = 1000,
            fillers = 0,
        )
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        val card = onNodeWithTag(Carousel).captureToImage().toPixelMap()
        val dp = card.width / 1000f
        val whiteXs = (0 until card.width).filter { x -> card[x, card.height / 2].red > 0.9f }
        assertTrue(whiteXs.all { it in (210 * dp).toInt()..(790 * dp).toInt() }, "the photo is drawn outside a 560dp frame: $whiteXs")
        assertTrue(whiteXs.any { it < 276 * dp } && whiteXs.any { it > 724 * dp }, "the photo is letterboxed in the frame: $whiteXs")
    }

    private companion object {
        const val Carousel = "carousel"
        const val Previous = "Previous item"
        const val Next = "Next item"
    }
}
