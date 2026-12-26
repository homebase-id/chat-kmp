package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.asImage
import coil3.decode.DataSource
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import coil3.request.SuccessResult
import com.russhwolf.settings.PreferencesSettings
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.sync.FirstSync
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.sticker.StickerService
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.screens.feed.widget.CommentThreadState
import id.homebase.core.ui.screens.feed.widget.ComposerFocusRequest
import id.homebase.core.ui.screens.feed.widget.FeedDialogSurface
import id.homebase.core.ui.theme.HomebaseTheme
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.prefs.Preferences
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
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
import sun.misc.Unsafe

private const val PrefsNode = "/id/homebase/test-feed-split"
private const val Caption = "Potatoes are in. Boil 'em, mash 'em, stick 'em in a stew."
private const val FirstComment = "Save me a seat by the fire, and keep the kettle on until every last one of us is home."
private const val ExpandedDp = 840

// The post dialog on a wide screen: the media beside the text and thread, with the composer pinned under the thread.
@OptIn(ExperimentalTestApi::class)
class FeedPostDialogSplitScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }
    private val scenes = HashMap<String, Bitmap>()
    private val names = mapOf("samwise.gamgee.demo.rocks" to "Samwise Gamgee", "frodo.baggins.demo.rocks" to "Frodo Baggins")

    private fun scene(width: Int, height: Int, hue: Float): Bitmap {
        val awt = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = awt.createGraphics()
        g.paint = GradientPaint(0f, 0f, Color.getHSBColor(hue, 0.6f, 0.9f), width.toFloat(), height.toFloat(), Color.getHSBColor(hue + 0.15f, 0.8f, 0.35f))
        g.fillRect(0, 0, width, height)
        g.dispose()
        val png = ByteArrayOutputStream().also { ImageIO.write(awt, "png", it) }.toByteArray()
        return Bitmap.makeFromImage(SkiaImage.makeFromEncoded(png))
    }

    private fun post(sizes: List<Pair<Int, Int>>, pdfs: Int = 0): FeedPostItem {
        val fileId = Uuid.random()
        val payloads = sizes.mapIndexed { i, (w, h) ->
            val key = "${FeedProtocol.MediaPayloadKeyPrefix}$i"
            scenes["$fileId/$key"] = scene(w, h, i * 0.3f)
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
            caption = Caption,
            type = PostType.Tweet,
            channelId = Uuid.random().toString(),
            slug = "post",
            reactAccess = ReactAccess.All,
            embeddedPost = null,
            userDateMs = 1_762_000_000_000,
            createdMs = 1_762_000_000_000,
            previewThumbnail = null,
            reactionPreview = ReactionSummary(reactions = mapOf("h" to ReactionEntry("h", 5, "❤️")), totalCommentCount = 3),
            senderOdinId = null,
            originalAuthor = OdinId("samwise.gamgee.demo.rocks"),
            versionTag = null,
            ownReactions = emptyList(),
            commentCount = 3,
            isEncrypted = false,
            acl = null,
        )
    }

    private fun comment(author: String, body: String, minutesAgo: Int, hearts: Int = 0, replyTo: Uuid? = null) = PostCommentItem(
        id = Uuid.random(),
        postId = Uuid.random(),
        senderOdinId = OdinId(author),
        originalAuthor = OdinId(author),
        body = body,
        mediaPayloadKey = null,
        replyToId = replyTo,
        userDateMs = 1_762_000_000_000 + minutesAgo * 60_000L,
        createdMs = 1_762_000_000_000 + minutesAgo * 60_000L,
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        globalTransitId = null,
        keyHeader = KeyHeader.empty(),
        isEncrypted = false,
        payloads = emptyList(),
        previewThumbnail = null,
        versionTag = null,
        reactionPreview = ReactionSummary(
            reactions = if (hearts > 0) mapOf("h" to ReactionEntry("h", hearts, "❤️")) else emptyMap(),
        ),
        ownReactions = emptyList(),
    )

    private val thread by lazy {
        val first = comment("frodo.baggins.demo.rocks", FirstComment, 1, hearts = 2)
        listOf(
            first,
            comment("samwise.gamgee.demo.rocks", "Always, Mr. Frodo.", 2, replyTo = first.id),
            comment("frodo.baggins.demo.rocks", "And a second breakfast, if there's room.", 3, hearts = 1),
        )
    }

    // Only held by the composer; sending and the sticker tab are never reached here.
    private inline fun <reified T : Any> unwired(): T {
        val unsafe = Unsafe::class.java.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as Unsafe
        return unsafe.allocateInstance(T::class.java) as T
    }

    @BeforeTest
    fun startDi() {
        startKoin {
            modules(
                module {
                    single { AvatarResolver(MutableStateFlow(emptyList())) }
                    single { UserPreferences(PreferencesSettings(Preferences.userRoot().node(PrefsNode))) }
                    single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
                    single<FileOperationsProvider> {
                        java.lang.reflect.Proxy.newProxyInstance(
                            FileOperationsProvider::class.java.classLoader,
                            arrayOf(FileOperationsProvider::class.java),
                        ) { _, _, _ -> throw UnsupportedOperationException("no drive in this test") } as FileOperationsProvider
                    }
                    single { StickerStream(unwired(), unwired(), EventBus(), CoroutineScope(SupervisorJob()), MutableStateFlow(FirstSync.Ended)) }
                    single { unwired<StickerService>() }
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
    fun stopDi() {
        stopKoin()
        Preferences.userRoot().node(PrefsNode).removeNode()
    }

    private fun ComposeUiTest.bounds(text: String): Rect {
        val nodes = onAllNodesWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty(), "\"$text\" is not on screen")
        return nodes.first().boundsInWindow
    }

    private fun shot(name: String, post: FeedPostItem, width: Int, height: Int, dark: Boolean, expectSplit: Boolean) = runDesktopComposeUiTest(width, height) {
        val sideBySide = width >= ExpandedDp && post.splitsFromThread()
        assertTrue(sideBySide == expectSplit, "$name: expected split=$expectSplit")
        setContent {
            HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                Box(Modifier.width(width.dp).height(height.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh)) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)), contentAlignment = Alignment.Center) {
                        FeedDialogSurface(
                            title = "Samwise Gamgee's post",
                            onDismiss = {},
                            maxWidth = if (sideBySide) SplitDialogMaxWidth else 680.dp,
                        ) {
                            PostDetailBody(
                                needsSetUp = false,
                                inDialog = true,
                                sideBySide = sideBySide,
                                uiState = PostDetailUiState(
                                    post = post,
                                    comments = thread,
                                    selfOdinId = OdinId("frodo.baggins.demo.rocks"),
                                    displayNames = names.mapKeys { OdinId(it.key) },
                                ),
                                channels = emptyMap(),
                                listState = rememberLazyListState(),
                                threadState = remember { CommentThreadState() },
                                composerFocus = remember { ComposerFocusRequest() },
                                draft = remember { CommentDraft() },
                                actions = PostDetailActions({}, {}, {}, { _, _ -> }, {}, {}, { _, _ -> }, {}, { _, _ -> }, {}),
                                onMediaClick = { _, _, _ -> },
                            )
                        }
                    }
                }
            }
        }
        repeat(4) {
            Thread.sleep(120)
            mainClock.advanceTimeBy(500)
            waitForIdle()
        }

        val caption = bounds(Caption)
        val comment = bounds(FirstComment)
        val composer = bounds("Write a comment")
        if (expectSplit) {
            assertTrue(caption.left >= width * 0.5f, "$name: caption $caption is not in the end pane")
            assertTrue(caption.left <= comment.left + 24f && caption.right >= comment.left, "$name: caption $caption and thread $comment are not one column")
            assertTrue(caption.bottom <= comment.top, "$name: thread $comment is not under the caption $caption")
            assertTrue(composer.left >= width * 0.5f, "$name: composer $composer is not in the comments pane")
            assertTrue(composer.top > comment.bottom, "$name: composer $composer is not under the thread $comment")
            assertTrue(composer.bottom > height * 0.8f, "$name: composer $composer is not pinned to the pane's bottom")
        } else {
            assertTrue(comment.top >= caption.bottom, "$name: single column puts the thread $comment under the post $caption")
            assertTrue(comment.left < caption.right, "$name: thread $comment is not in the post's column")
        }

        val image = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val colors = HashSet<Int>()
        for (x in 0 until image.width step 5) for (y in 0 until image.height step 5) colors += image.getRGB(x, y)
        assertTrue(colors.size > 8, "$name rendered blank")
        ImageIO.write(image, "png", File(outDir, "$name.png"))
    }

    private fun kind(label: String, post: FeedPostItem, expectSplitWhenWide: Boolean) {
        for (dark in listOf(true, false)) {
            val theme = if (dark) "dark" else "light"
            shot("sbs-$label-1280x800-$theme", post, 1280, 800, dark, expectSplitWhenWide)
            shot("sbs-$label-900x700-$theme", post, 900, 700, dark, expectSplitWhenWide)
            shot("sbs-$label-600x800-$theme", post, 600, 800, dark, expectSplit = false)
        }
    }

    @Test fun photosAndComments() = kind("photos", post(listOf(1600 to 900, 900 to 1200)), expectSplitWhenWide = true)
    @Test fun twoPdfsAndComments() = kind("pdfs", post(emptyList(), pdfs = 2), expectSplitWhenWide = true)
    @Test fun textOnlyStaysOneColumn() = kind("text", post(emptyList()), expectSplitWhenWide = false)
}
