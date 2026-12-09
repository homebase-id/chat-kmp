package id.homebase.core.ui.screens.feed

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.theme.HomebaseTheme
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.ImageIO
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
import org.jetbrains.skia.Image as SkiaImage
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

// Mixed portrait/landscape carousels in the real feed card, for the owner to eyeball the frame and letterbox.
@OptIn(ExperimentalTestApi::class, ExperimentalSharedTransitionApi::class)
class FeedCarouselScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }
    private val scenes = HashMap<String, Bitmap>()

    private fun scene(width: Int, height: Int, hue: Float): Bitmap {
        val awt = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = awt.createGraphics()
        g.paint = GradientPaint(
            0f, 0f, Color.getHSBColor(hue, 0.6f, 0.9f),
            width.toFloat(), height.toFloat(), Color.getHSBColor(hue + 0.15f, 0.8f, 0.35f),
        )
        g.fillRect(0, 0, width, height)
        g.dispose()
        val png = ByteArrayOutputStream().also { ImageIO.write(awt, "png", it) }.toByteArray()
        return Bitmap.makeFromImage(SkiaImage.makeFromEncoded(png))
    }

    private fun post(caption: String, sizes: List<Pair<Int, Int>>, pdfs: Int = 0): FeedPostItem {
        val fileId = Uuid.random()
        val payloads = sizes.mapIndexed { i, (w, h) ->
            val key = "${FeedProtocol.MediaPayloadKeyPrefix}$i"
            scenes["$fileId/$key"] = scene(w, h, i * 0.3f + caption.length % 7 * 0.05f)
            PayloadDescriptor(key = key, contentType = "image/jpeg", previewThumbnail = ThumbnailDescriptor(w, h, "image/png"))
        } + List(pdfs) { i ->
            PayloadDescriptor(key = "${FeedProtocol.MediaPayloadKeyPrefix}${sizes.size + i}", contentType = "application/pdf", bytesWritten = 9_200_000L)
        }
        return FeedPostItem(
            id = Uuid.random(),
            fileId = fileId,
            globalTransitId = null,
            driveId = Uuid.random(),
            keyHeader = KeyHeader.empty(),
            payloads = payloads,
            caption = caption,
            type = PostType.Tweet,
            channelId = Uuid.random().toString(),
            slug = "post",
            reactAccess = ReactAccess.All,
            embeddedPost = null,
            userDateMs = 1_762_000_000_000,
            createdMs = 1_762_000_000_000,
            previewThumbnail = null,
            reactionPreview = ReactionSummary(reactions = emptyMap(), totalCommentCount = 0),
            senderOdinId = null,
            originalAuthor = OdinId("samwise.gamgee.demo.rocks"),
            versionTag = null,
            ownReactions = emptyList(),
            commentCount = 0,
            isEncrypted = false,
            acl = null,
        )
    }

    private val posts by lazy {
        listOf(
            post("Night walk: landscape first, then a portrait.", listOf(1600 to 900, 900 to 1200)),
            post("Portrait first, then two landscapes.", listOf(900 to 1200, 1600 to 900, 1600 to 1000)),
        )
    }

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
                                    val data = chain.request.data as? HomebaseImageData
                                    val bitmap = data?.let { scenes["${it.fileId}/${it.payloadKey}"] }
                                        ?: return@Interceptor ErrorResult(null, chain.request, IllegalStateException("offline"))
                                    SuccessResult(bitmap.asImage(), chain.request, DataSource.MEMORY)
                                },
                            )
                        }.build()
                    }
                },
            )
        }
    }

    @AfterTest
    fun stopDi() = stopKoin()

    private fun ComposeUiTest.showFeed(width: Int, height: Int, dark: Boolean, posts: List<FeedPostItem> = this@FeedCarouselScreenshotTest.posts) {
        val wide = width >= 1000
        setContent {
            HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                Box(Modifier.width(width.dp).height(height.dp)) {
                    FeedColumns(wide = wide, suggestions = {}) {
                        SharedTransitionLayout {
                            AnimatedVisibility(visible = true) {
                                FeedTimelineList(
                                    onOpenQuoted = {},
                                    uiState = FeedTimelineUiState(posts = posts, endReached = true),
                                    wide = wide,
                                    listState = rememberLazyListState(),
                                    onRefresh = {},
                                    onLoadMore = {},
                                    onPostClick = {},
                                    onOpenComments = { _, _ -> },
                                    onOpenMedia = { _, _, _ -> },
                                    onShowReactors = {},
                                    onToggleReaction = { _, _ -> },
                                    onRepost = {},
                                    onAuthorClick = {},
                                    onDeletePost = {},
                                    onReportPost = {},
                                    onBlockAuthor = {},
                                    selfOdinId = null,
                                    channels = emptyMap(),
                                    channelNameFor = { "Public posts" },
                                    isPublicChannel = { true },
                                    displayNames = emptyMap(),
                                    sharedTransitionScope = this@SharedTransitionLayout,
                                    animatedVisibilityScope = this,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    private fun shot(name: String, width: Int, height: Int, dark: Boolean, posts: List<FeedPostItem> = this.posts, check: ComposeUiTest.() -> Unit = {}) = runDesktopComposeUiTest(width, height) {
        showFeed(width, height, dark, posts)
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
        check()
    }

    private fun ComposeUiTest.docRow(index: Int) =
        onNodeWithText("${FeedProtocol.MediaPayloadKeyPrefix}$index", useUnmergedTree = false)

    private fun ComposeUiTest.assertRowHugsItsContent(index: Int, width: Int) {
        val bounds = docRow(index).assertIsDisplayed().getUnclippedBoundsInRoot()
        val tall = bounds.bottom - bounds.top
        assertTrue(tall.value < width / 2f, "document row $index is $tall tall in a $width wide card: an empty media box")
    }

    private fun ComposeUiTest.assertDownloadArrows(count: Int) =
        assertEquals(count, onAllNodesWithTag("downloadButton").fetchSemanticsNodes().size, "every document row keeps its download arrow")

    @Test fun onePdf() = shot("feed-pdf-1-411-light", 411, 900, dark = false, posts = listOf(post("One PDF.", emptyList(), pdfs = 1))) {
        assertRowHugsItsContent(0, 411)
        assertDownloadArrows(1)
    }

    @Test fun twoPdfs() = shot("feed-pdf-2-411-light", 411, 900, dark = false, posts = listOf(post("Two PDFs.", emptyList(), pdfs = 2))) {
        assertRowHugsItsContent(0, 411)
        assertRowHugsItsContent(1, 411)
        assertDownloadArrows(2)
    }

    @Test fun twoPhotosAndAPdf() = shot("feed-pdf-photos-411-light", 411, 1400, dark = false, posts = listOf(post("Photos then a PDF.", listOf(1600 to 900, 900 to 1200), pdfs = 1))) {
        assertRowHugsItsContent(2, 411)
    }

    @Test fun phoneLight() = shot("feed-carousel-411-light", 411, 1400, dark = false)
    @Test fun phoneDark() = shot("feed-carousel-411-dark", 411, 1400, dark = true)
    @Test fun desktopLight() = shot("feed-carousel-1280-light", 1280, 1600, dark = false)
    @Test fun desktopDark() = shot("feed-carousel-1280-dark", 1280, 1600, dark = true)
}
