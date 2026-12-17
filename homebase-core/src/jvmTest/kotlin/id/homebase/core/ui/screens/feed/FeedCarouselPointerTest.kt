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
import androidx.compose.ui.test.click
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
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import sun.misc.Unsafe

@OptIn(ExperimentalTestApi::class)
class FeedCarouselPointerTest {
    private val photo = Bitmap().apply { allocN32Pixels(80, 100) }

    @BeforeTest
    fun startDi() {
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
    fun stopDi() = stopKoin()

    private val payloads = List(3) {
        PayloadDescriptor(
            key = "pst_mdi$it",
            contentType = "image/jpeg",
            previewThumbnail = ThumbnailDescriptor(800, 1000, "image/png"),
        )
    }

    private var opens = 0
    private var likes = 0

    private fun ComposeUiTest.showFeed(items: List<PayloadDescriptor> = payloads, minAspect: Float? = FeedMinMediaAspect): LazyListState {
        lateinit var listState: LazyListState
        setContent {
            HomebaseTheme {
                listState = rememberLazyListState()
                Box(Modifier.size(400.dp, 700.dp)) {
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
                        items(10) { Box(Modifier.fillMaxWidth().height(300.dp)) }
                    }
                }
            }
        }
        waitForIdle()
        return listState
    }

    @Test
    fun wheelOverCarouselScrollsTheFeed() = runDesktopComposeUiTest {
        val listState = showFeed()
        onNodeWithTag(Carousel).performMouseInput {
            moveTo(center)
            repeat(5) { scroll(3f) }
        }
        waitForIdle()
        assertTrue(
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0,
            "the wheel over the carousel never reached the feed list",
        )
        onNodeWithTag(Carousel).performMouseInput { moveTo(center) }
        waitForIdle()
        onAllNodesWithContentDescription(Next).assertCountEquals(1)
        onAllNodesWithContentDescription(Previous).assertCountEquals(0)
    }

    @Test
    fun wheelOverAZoomablePhotoScrollsWithoutZooming() = runDesktopComposeUiTest {
        // No minimum aspect, as in the Moments timeline: the photos are zoomable.
        val listState = showFeed(listOf(payloads.first()), minAspect = null)
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        onNodeWithTag(Carousel).performMouseInput {
            moveTo(center)
            repeat(3) { scroll(-1f) }
        }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(0, listState.firstVisibleItemIndex)
        assertEquals(0, listState.firstVisibleItemScrollOffset)
        // A zoomed photo pans on a tap instead of opening.
        onNodeWithTag(Carousel).performTouchInput { click(center) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
        assertEquals(1, opens, "the wheel zoomed the photo")

        onNodeWithTag(Carousel).performMouseInput {
            moveTo(center)
            repeat(5) { scroll(3f) }
        }
        waitForIdle()
        assertTrue(listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0, "the wheel never reached the list")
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

    private companion object {
        const val Carousel = "carousel"
        const val Previous = "Previous item"
        const val Next = "Next item"
    }
}
