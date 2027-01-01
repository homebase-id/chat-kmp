package id.homebase.core.ui.screens.feed

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.remember
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.click
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.onNodeWithText
import id.homebase.core.ui.screens.feed.widget.FeedDialog
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import androidx.compose.ui.input.key.Key
import kotlin.test.assertFalse
import com.russhwolf.settings.PreferencesSettings
import id.homebase.core.settings.UserPreferences
import java.util.prefs.Preferences
import id.homebase.core.feed.services.CanReact
import id.homebase.core.feed.services.PostCommentItem
import id.homebase.core.ui.screens.feed.widget.CommentThreadState
import id.homebase.core.ui.screens.feed.widget.ComposerFocusRequest
import id.homebase.core.ui.screens.feed.widget.FeedDialogSurface
import androidx.compose.ui.Alignment
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.eventbus.EventBus
import id.homebase.chat.services.LocalAttachmentContextStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.Base64Bytes
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import java.awt.Color
import java.awt.GradientPaint
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import kotlin.uuid.Uuid
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val PrefsNode = "/id/homebase/test-feed"
private const val FirstComment = "Save me a seat by the fire, and keep the kettle on until every last one of us is home."

@OptIn(ExperimentalTestApi::class)
class FeedWideLayoutScreenshotTest {
    private val outDir = File("../build/polish-shots").apply { mkdirs() }

    private fun ComposeUiTest.save(name: String) {
        val image = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val colors = HashSet<Int>()
        for (x in 0 until image.width step 5) for (y in 0 until image.height step 5) colors += image.getRGB(x, y)
        assertTrue(colors.size > 3, "$name rendered blank")
        ImageIO.write(image, "png", File(outDir, "$name.png"))
    }

    @BeforeTest
    fun startDi() {
        startKoin {
            modules(
                module {
                    single { AvatarResolver(MutableStateFlow(emptyList())) }
                    single { UserPreferences(PreferencesSettings(Preferences.userRoot().node(PrefsNode))) }
                    single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
                    // Avatars fall back to initials instead of reaching the demo identities over the network.
                    single<ImageLoader> {
                        ImageLoader.Builder(PlatformContext.INSTANCE)
                            .components { add(Interceptor { ErrorResult(null, it.request, IllegalStateException("offline")) }) }
                            .build()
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

    private val people = listOf(
        SuggestedPerson("samwise.gamgee.demo.rocks", isFollowed = false),
        SuggestedPerson("frodo.baggins.demo.rocks", isFollowed = true),
        SuggestedPerson("merry.brandybuck.demo.rocks", isFollowed = false),
        SuggestedPerson("pippin.took.demo.rocks", isFollowed = false),
    )
    private val names = mapOf(
        "samwise.gamgee.demo.rocks" to "Samwise Gamgee",
        "frodo.baggins.demo.rocks" to "Frodo Baggins",
        "pippin.took.demo.rocks" to "Peregrin Took",
    )

    private fun gradientPng(w: Int, h: Int): ByteArray {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = img.createGraphics()
        g.paint = GradientPaint(0f, 0f, Color(0x3E6B4A), w.toFloat(), h.toFloat(), Color(0xD9B26F))
        g.fillRect(0, 0, w, h)
        g.dispose()
        return ByteArrayOutputStream().also { ImageIO.write(img, "png", it) }.toByteArray()
    }

    private fun post(author: String, caption: String, withPhoto: Boolean, comments: Int, hearts: Int): FeedPostItem {
        val thumb = if (withPhoto) EmbeddedThumb(64, 40, "image/png", Base64Bytes(gradientPng(64, 40))) else null
        return FeedPostItem(
            id = Uuid.random(),
            fileId = Uuid.random(),
            globalTransitId = null,
            driveId = Uuid.random(),
            keyHeader = KeyHeader.empty(),
            payloads = if (withPhoto) listOf(PayloadDescriptor(key = "${FeedProtocol.MediaPayloadKeyPrefix}0", contentType = "image/png")) else emptyList(),
            caption = caption,
            type = PostType.Tweet,
            channelId = Uuid.random().toString(),
            slug = "post",
            reactAccess = ReactAccess.All,
            embeddedPost = null,
            userDateMs = 1_762_000_000_000,
            createdMs = 1_762_000_000_000,
            previewThumbnail = thumb,
            reactionPreview = ReactionSummary(
                reactions = if (hearts > 0) mapOf("h" to ReactionEntry("h", hearts, "\u2764\uFE0F")) else emptyMap(),
                totalCommentCount = comments,
            ),
            senderOdinId = null,
            originalAuthor = OdinId(author),
            versionTag = null,
            ownReactions = emptyList(),
            commentCount = comments,
            isEncrypted = false,
            acl = null,
        )
    }

    private val posts by lazy {
        listOf(
            post("samwise.gamgee.demo.rocks", "Potatoes are in. Boil 'em, mash 'em, stick 'em in a stew.", withPhoto = true, comments = 3, hearts = 5),
            post("frodo.baggins.demo.rocks", "Back from the long walk. The Shire looks smaller than I remember, and greener.", withPhoto = false, comments = 1, hearts = 2),
            post("pippin.took.demo.rocks", "Second breakfast at the Green Dragon, anyone?", withPhoto = true, comments = 0, hearts = 0),
        )
    }

    @OptIn(ExperimentalSharedTransitionApi::class)
    @Composable
    private fun PolishedFeed(wide: Boolean, people: List<SuggestedPerson>, channels: List<String>) {
        FeedColumns(
            wide = wide,
            modifier = if (wide) Modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh) else Modifier,
            suggestions = {
                FeedSuggestionsColumn(
                    people = people,
                    channelNames = channels,
                    displayNameFor = { names[it] ?: it },
                    onFollow = {},
                    onUnfollow = {},
                    onPersonClick = {},
                    onSeeAll = {},
                )
            },
        ) {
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
                        displayNames = names.mapKeys { OdinId(it.key) },
                        sharedTransitionScope = this@SharedTransitionLayout,
                        animatedVisibilityScope = this,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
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
            reactions = if (hearts > 0) mapOf("h" to ReactionEntry("h", hearts, "\u2764\uFE0F")) else emptyMap(),
        ),
        ownReactions = emptyList(),
    )

    private val thread by lazy {
        val first = comment("frodo.baggins.demo.rocks", FirstComment, 1, hearts = 2)
        listOf(
            first,
            comment("samwise.gamgee.demo.rocks", "Always, Mr. Frodo.", 2, replyTo = first.id),
            comment("pippin.took.demo.rocks", "And a second breakfast, if there's room.", 3, hearts = 1),
        )
    }

    @Composable
    private fun Thread(inDialog: Boolean = false, post: FeedPostItem = posts[1], openAtThread: Boolean = false) {
        PostDetailBody(
            needsSetUp = false,
            inDialog = inDialog,
            openAtThread = openAtThread,
            uiState = PostDetailUiState(
                post = post,
                comments = thread,
                selfOdinId = OdinId("frodo.baggins.demo.rocks"),
                // The composer needs the sticker and file services; this test is about the rows.
                canReact = CanReact.EmojiOnly,
                displayNames = names.mapKeys { OdinId(it.key) },
            ),
            channels = emptyMap(),
            listState = rememberLazyListState(),
            threadState = remember { CommentThreadState() },
            composerFocus = remember { ComposerFocusRequest() },
            draft = remember { CommentDraft() },
            actions = PostDetailActions(
                navigateToAuthor = {},
                togglePostReaction = {},
                showReactors = {},
                toggleCommentReaction = { _, _ -> },
                startReply = {},
                cancelReply = {},
                editComment = { _, _ -> },
                deleteComment = {},
                postComment = { _, _ -> },
                retryLoad = {},
            ),
            onBlockAuthor = {}, onMediaClick = { _, _, _ -> },
        )
    }

    private fun commentsShot(name: String, width: Int, wide: Boolean, dark: Boolean) = runDesktopComposeUiTest(width, 900) {
        setContent {
            HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                Box(Modifier.width(width.dp).height(900.dp)) {
                    if (wide) {
                        PolishedFeed(wide = true, people = people, channels = emptyList())
                        // The Dialog's own window isn't in the captured scene, so its scrim and surface are drawn here.
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f)), contentAlignment = Alignment.Center) {
                            FeedDialogSurface(title = "Frodo Baggins's post", onDismiss = {}) { Thread(inDialog = true) }
                        }
                    } else {
                        Surface { Thread() }
                    }
                }
            }
        }
        waitForIdle()
        // Hover the first comment: its overflow button only shows for a pointer. Post cards carry their own.
        val before = onAllNodesWithContentDescription("More actions").fetchSemanticsNodes().size
        val text = onAllNodesWithText(FirstComment, useUnmergedTree = true)[0]
        val textBounds = text.fetchSemanticsNode().boundsInRoot
        text.performMouseInput { moveTo(center) }
        waitForIdle()
        onAllNodesWithContentDescription("More actions").assertCountEquals(before + 1)
        assertEquals(textBounds, text.fetchSemanticsNode().boundsInRoot)
        onAllNodesWithContentDescription("More actions").fetchSemanticsNodes().forEach {
            assertFalse(it.boundsInRoot.overlaps(textBounds))
        }
        // A reply has no Reply line of its own and still gets the button.
        onAllNodesWithText("View 1 reply", substring = true)[0].performMouseInput { click(center) }
        waitForIdle()
        onAllNodesWithText("Always, Mr. Frodo.")[0].performMouseInput { moveTo(center) }
        waitForIdle()
        onAllNodesWithContentDescription("More actions").assertCountEquals(before + 1)
        if (wide) {
            // The 680dp dialog sits at 300; the post and thread share its 24dp line (avatar 32 + gap 12).
            assertEquals(368f, text.fetchSemanticsNode().boundsInWindow.left)
            val captions = onAllNodesWithText(posts[1].caption, substring = true).fetchSemanticsNodes()
            assertTrue(captions.any { it.boundsInWindow.left == 324f }, captions.map { it.boundsInWindow }.toString())
        }
        // The post itself heads the thread.
        onAllNodesWithText(posts[1].caption, substring = true).assertCountEquals(if (wide) 2 else 1)
        save(name)
    }

    @Test
    fun heartHoverPickerStaysShutAfterClickOrEscUntilThePointerReturns() = runDesktopComposeUiTest(411, 900) {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                Surface { Thread() }
            }
        }
        waitForIdle()
        mainClock.autoAdvance = false
        val heart = onAllNodesWithContentDescription("Like")[0]
        val picker = hasText("\uD83D\uDE06")
        fun settle(ms: Long) {
            mainClock.advanceTimeBy(ms)
            waitForIdle()
        }

        heart.performMouseInput { moveTo(center) }
        settle(600)
        onAllNodes(picker).assertCountEquals(1)

        heart.performMouseInput { click(center) }
        settle(1_000)
        onAllNodes(picker).assertCountEquals(0)

        onAllNodesWithText(FirstComment)[0].performMouseInput { moveTo(center) }
        settle(300)
        heart.performMouseInput { moveTo(center) }
        settle(600)
        onAllNodes(picker).assertCountEquals(1)

        heart.performKeyInput { pressKey(Key.Escape) }
        settle(1_000)
        onAllNodes(picker).assertCountEquals(0)
    }

    private fun ComposeUiTest.firstComment(): SemanticsNodeInteraction {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                Surface { Thread() }
            }
        }
        waitForIdle()
        return onAllNodesWithText(FirstComment, useUnmergedTree = true)[0]
    }

    // Short enough that the menu has no room below the comment and opens above the click instead.
    private fun rightClickMenu(windowHeight: Int, check: (menu: Rect, click: Offset) -> Boolean) =
        runDesktopComposeUiTest(900, windowHeight) {
            val text = firstComment()
            val bounds = text.fetchSemanticsNode().boundsInWindow
            val at = Offset(bounds.width * 0.6f, bounds.height / 2)
            text.performMouseInput { rightClick(at) }
            waitForIdle()
            val click = bounds.topLeft + at
            assertTrue(click.y < windowHeight, "click $click is off the window")
            val first = onNodeWithText("Edit").fetchSemanticsNode().boundsInWindow
            val menu = Rect(first.topLeft, onNodeWithText("Delete").fetchSemanticsNode().boundsInWindow.bottomRight)
            assertTrue(abs(menu.left - click.x) < 24 && check(menu, click), "menu $menu, click $click")
        }

    @Test
    fun commentMenuOpensBelowTheRightClick() = rightClickMenu(900) { menu, click -> menu.top - click.y in 0f..24f }

    @Test
    fun commentMenuOpensAboveTheRightClickNearTheBottom() =
        rightClickMenu(300) { menu, click -> click.y - menu.bottom in 0f..24f }

    @Test
    fun commentMenuHangsFromTheOverflowButton() = runDesktopComposeUiTest(900, 900) {
        val text = firstComment()
        val row = text.fetchSemanticsNode().boundsInWindow
        text.performMouseInput { moveTo(center) }
        waitForIdle()
        val more = onAllNodesWithContentDescription("More actions")
        val index = more.fetchSemanticsNodes().indexOfFirst { it.boundsInWindow.top < row.bottom && it.boundsInWindow.bottom > row.top }
        assertTrue(index >= 0, "no More actions button on the first comment's row")
        val buttonBounds = more[index].fetchSemanticsNode().boundsInWindow
        more[index].performMouseInput { click(center) }
        waitForIdle()
        val item = onNodeWithText("Edit").fetchSemanticsNode().boundsInWindow
        assertTrue(
            item.top - buttonBounds.bottom in 0f..24f && item.right > buttonBounds.left,
            "menu item $item, button $buttonBounds",
        )
    }

    @Test
    fun feedDialogIsCentredWithItsHeaderOnM3Spacing() = runDesktopComposeUiTest(1280, 800) {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                FeedDialog(title = "Frodo Baggins's post", onDismiss = {}) { Text(FirstComment) }
            }
        }
        waitForIdle()
        val title = onNodeWithText("Frodo Baggins's post").fetchSemanticsNode().boundsInWindow
        val close = onNodeWithContentDescription("Close").fetchSemanticsNode().boundsInWindow
        // 680dp wide in a 1280dp window: 300dp either side.
        assertEquals(324f, title.left)
        // 12dp padding plus the 48dp touch target around the 40dp button.
        assertEquals(1280f - 300f - 16f, close.right)
        // The close button is centred in the header, which the 1dp divider follows.
        val headerTop = close.center.y - 32f
        assertEquals(64f + 1f, onNodeWithText(FirstComment).fetchSemanticsNode().boundsInWindow.top - headerTop)
    }

    // A photo post's card fills a 600dp dialog, so its thread starts below the fold.
    private fun tallPostDialog(openAtThread: Boolean, check: ComposeUiTest.() -> Unit) = runDesktopComposeUiTest(1280, 600) {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                Surface { Thread(inDialog = true, post = posts[0], openAtThread = openAtThread) }
            }
        }
        waitForIdle()
        check()
    }

    @Test
    fun theCommentButtonOpensTheDialogAtTheThread() = tallPostDialog(openAtThread = true) {
        val placed = onAllNodesWithText(FirstComment, useUnmergedTree = true).fetchSemanticsNodes()
            .map { it.boundsInWindow }.filterNot { it.isEmpty }
        assertTrue(placed.any { it.top >= 0f && it.bottom <= 600f }, "first comment at $placed")
    }

    @Test
    fun thePostBodyOpensTheDialogAtTheTop() = tallPostDialog(openAtThread = false) {
        onAllNodesWithText(posts[0].caption, substring = true).assertCountEquals(1)
        // Lazy rows past the fold may be composed but not placed.
        onAllNodesWithText(FirstComment, useUnmergedTree = true).fetchSemanticsNodes().forEach {
            assertTrue(it.boundsInWindow.top >= 600f || it.boundsInWindow.isEmpty, "first comment above the fold at ${it.boundsInWindow}")
        }
    }

    @Test fun commentsDialogLight() = commentsShot("comments-dialog-1280-light", 1280, wide = true, dark = false)
    @Test fun commentsDialogDark() = commentsShot("comments-dialog-1280-dark", 1280, wide = true, dark = true)
    @Test fun commentsPostPageLight() = commentsShot("comments-post-411-light", 411, wide = false, dark = false)
    @Test fun commentsPostPageDark() = commentsShot("comments-post-411-dark", 411, wide = false, dark = true)

    private fun polishShot(name: String, width: Int, height: Int, wide: Boolean, dark: Boolean, empty: Boolean = false) =
        runDesktopComposeUiTest(width, height) {
            setContent {
                HomebaseTheme(darkTheme = dark, followsSystemTheme = false) {
                    Box(Modifier.width(width.dp).height(height.dp)) {
                        PolishedFeed(
                            wide = wide,
                            people = if (empty) emptyList() else people,
                            channels = if (empty) emptyList() else listOf("Hiking", "Public posts", "The Shire"),
                        )
                    }
                }
            }
            waitForIdle()
            onAllNodesWithTag(FEED_SUGGESTIONS_TAG).assertCountEquals(if (wide) 1 else 0)
            save(name)
        }

    @Test fun polishWideLight() = polishShot("feed-wide-light", 1400, 900, wide = true, dark = false)
    @Test fun polishWideDark() = polishShot("feed-wide-dark", 1400, 900, wide = true, dark = true)
    @Test fun polishWideEmptyLight() = polishShot("feed-wide-empty-light", 1000, 700, wide = true, dark = false, empty = true)
    @Test fun polishPhoneLight() = polishShot("feed-phone-light", 412, 900, wide = false, dark = false)
    @Test fun polishPhoneDark() = polishShot("feed-phone-dark", 412, 900, wide = false, dark = true)
    @Test fun polishNarrowLight() = polishShot("feed-narrow-700-light", 700, 900, wide = false, dark = false)

    @Composable
    private fun Harness(wide: Boolean, listState: androidx.compose.foundation.lazy.LazyListState) {
        FeedColumns(
            wide = wide,
            suggestions = { Text("suggestions", Modifier.testTag("suggestionsBody")) },
        ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().testTag("list")) {
                items((0 until 60).toList()) { Text("post $it", Modifier.height(80.dp)) }
            }
        }
    }

    @Test
    fun wideShowsTimelineAtWebWidthBesideSuggestions() = runDesktopComposeUiTest(1400, 900) {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                Box(Modifier.width(1400.dp).height(900.dp)) {
                    Harness(wide = true, listState = rememberLazyListState())
                }
            }
        }
        val centre = onNodeWithTag(FEED_CENTRE_TAG).fetchSemanticsNode().boundsInRoot
        val side = onNodeWithTag(FEED_SUGGESTIONS_TAG).fetchSemanticsNode().boundsInRoot
        val density = 1f
        assertEquals(FeedContentMaxWidth.value * density, centre.width, 1f)
        assertEquals(FeedSuggestionsWidth.value * density, side.width, 1f)
        assertTrue(side.left >= centre.right, "suggestions sit right of the timeline")
    }

    @Test
    fun narrowKeepsSingleColumn() = runDesktopComposeUiTest(700, 900) {
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                Box(Modifier.width(700.dp).height(900.dp)) {
                    Harness(wide = false, listState = rememberLazyListState())
                }
            }
        }
        onAllNodesWithTag(FEED_SUGGESTIONS_TAG).assertCountEquals(0)
        onAllNodesWithTag("list").assertCountEquals(1)
    }

    @Test
    fun resizingAcrossTheGateKeepsScrollPosition() = runDesktopComposeUiTest(1400, 900) {
        var wide by mutableStateOf(true)
        lateinit var state: androidx.compose.foundation.lazy.LazyListState
        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                state = rememberLazyListState()
                Box(Modifier.width(1400.dp).height(900.dp)) { Harness(wide = wide, listState = state) }
            }
        }
        runOnIdle { kotlinx.coroutines.runBlocking { state.scrollToItem(25, 10) } }
        waitForIdle()
        wide = false
        waitForIdle()
        assertEquals(25, state.firstVisibleItemIndex)
        assertEquals(10, state.firstVisibleItemScrollOffset)
        wide = true
        waitForIdle()
        assertEquals(25, state.firstVisibleItemIndex)
        assertEquals(10, state.firstVisibleItemScrollOffset)
        onAllNodesWithTag(FEED_SUGGESTIONS_TAG).assertCountEquals(1)
    }

    @Test
    fun unfollowingASuggestionFlipsItsToggleBack() {
        val followedHere = id.homebase.core.ui.screens.feed.following.FollowingUiState(
            connections = listOf("sam.demo.rocks"),
            following = listOf("sam.demo.rocks"),
            followsKnown = true,
            followedHere = setOf("sam.demo.rocks"),
        )
        assertEquals(listOf(SuggestedPerson("sam.demo.rocks", isFollowed = true)), followedHere.suggestedPeople())
        val unfollowed = followedHere.copy(following = emptyList())
        assertEquals(listOf(SuggestedPerson("sam.demo.rocks", isFollowed = false)), unfollowed.suggestedPeople())
    }

    // Before Feed's Set up the follow list can't be read: an empty one would make every connection "not followed".
    @Test
    fun noConnectionIsSuggestedUntilWhoYouFollowIsKnown() {
        val unknown = id.homebase.core.ui.screens.feed.following.FollowingUiState(connections = listOf("sam.demo.rocks"))
        assertEquals(emptyList(), unknown.suggestedPeople())
        assertEquals(
            listOf(SuggestedPerson("sam.demo.rocks", isFollowed = false)),
            unknown.copy(followsKnown = true).suggestedPeople(),
        )
    }
}
