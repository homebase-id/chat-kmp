package id.homebase.core.ui.screens.feed

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import com.russhwolf.settings.PreferencesSettings
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ThumbnailDescriptor
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.chat.services.builder.LinkPreviewDescriptor
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.FeedProtocol
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.core.settings.UserPreferences
import id.homebase.core.ui.theme.HomebaseTheme
import java.util.prefs.Preferences
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import org.koin.core.context.startKoin
import org.koin.core.context.stopKoin
import org.koin.dsl.module

private const val PrefsNode = "/id/homebase/test-feed-wide-scroll"

@OptIn(ExperimentalTestApi::class)
class FeedWideScrollTest {
    @BeforeTest
    fun startDi() {
        startKoin {
            modules(
                module {
                    single { AvatarResolver(MutableStateFlow(emptyList())) }
                    single { UserPreferences(PreferencesSettings(Preferences.userRoot().node(PrefsNode))) }
                    single { LocalAttachmentContextStore(EventBus(), CoroutineScope(SupervisorJob())) }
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

    private fun post(
        caption: String,
        type: PostType = PostType.Tweet,
        payloads: List<PayloadDescriptor> = emptyList(),
    ) = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = null,
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        payloads = payloads,
        caption = caption,
        type = type,
        channelId = Uuid.random().toString(),
        slug = "post",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 1_762_000_000_000,
        createdMs = 1_762_000_000_000,
        previewThumbnail = null,
        reactionPreview = null,
        senderOdinId = null,
        originalAuthor = OdinId("samwise.gamgee.demo.rocks"),
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
    )

    private fun photo(i: Int, w: Int, h: Int) = PayloadDescriptor(
        key = "${FeedProtocol.MediaPayloadKeyPrefix}$i",
        contentType = "image/jpeg",
        previewThumbnail = ThumbnailDescriptor(w, h, "image/jpeg"),
    )

    private val link = PayloadDescriptor(
        key = FeedProtocol.LinksPayloadKey,
        descriptorContent = OdinSystemSerializer.serialize(
            listOf(LinkPreviewDescriptor(url = "https://example.com", hasImage = true, imageWidth = 1200, imageHeight = 630, description = "A page", title = "Linked page")),
        ),
        previewThumbnail = ThumbnailDescriptor(1200, 630, "image/png"),
    )

    // The posts the desktop audit saw the feed stop on: a link card, an article, a tall photo, a carousel.
    private val posts = listOf(
        post("https://example.com", payloads = listOf(link)),
        post("A long read", type = PostType.Article, payloads = listOf(photo(0, 1600, 900))),
        post("Introducing a thing", payloads = listOf(photo(0, 1080, 1920))),
        post("Three photos", payloads = List(3) { photo(it, 1080, 1350) }),
    ) + List(8) { post("Text post $it: back from the long walk, the Shire looks smaller than I remember.") }

    @OptIn(ExperimentalSharedTransitionApi::class)
    private fun ComposeUiTest.showWideFeed(): LazyListState {
        lateinit var listState: LazyListState
        setContent {
            HomebaseTheme(darkTheme = true, followsSystemTheme = false) {
                listState = rememberLazyListState()
                Box(Modifier.fillMaxSize()) {
                    FeedColumns(wide = true, suggestions = {}) {
                        SharedTransitionLayout {
                            AnimatedVisibility(visible = true) {
                                FeedTimelineList(
                                    uiState = FeedTimelineUiState(posts = posts, endReached = true),
                                    wide = true,
                                    listState = listState,
                                    onRefresh = {},
                                    onLoadMore = {},
                                    onPostClick = {},
                                    onOpenComments = { _, _ -> },
                                    onOpenMedia = { _, _, _ -> },
                                    onShowReactors = {},
                                    onToggleReaction = { _, _ -> },
                                    onRepost = {},
                                    onAuthorClick = {},
                                    onOpenQuoted = {},
                                    onDeletePost = {},
                                    onReportPost = {},
                                    onBlockAuthor = {},
                                    selfOdinId = null,
                                    channels = emptyMap(),
                                    channelNameFor = { null },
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
        waitForIdle()
        return listState
    }

    @Test
    fun theWheelScrollsTheWideFeedToItsEnd() = runDesktopComposeUiTest(width = 1309, height = 820) {
        val listState = showWideFeed()
        repeat(80) {
            if (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index == posts.lastIndex) return@repeat
            onNodeWithTag(FEED_CENTRE_TAG).performMouseInput {
                moveTo(center)
                repeat(3) { scroll(3f) }
            }
            mainClock.advanceTimeBy(300)
            waitForIdle()
        }
        assertEquals(
            posts.lastIndex,
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index,
            "the wheel stuck at item ${listState.firstVisibleItemIndex} + ${listState.firstVisibleItemScrollOffset}px",
        )
    }
}
