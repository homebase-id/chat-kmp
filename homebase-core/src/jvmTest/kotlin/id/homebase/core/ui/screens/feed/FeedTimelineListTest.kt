package id.homebase.core.ui.screens.feed

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.intercept.Interceptor
import coil3.request.ErrorResult
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.contacts.AvatarResolver
import id.homebase.api.client.drives.files.ReactionEntry
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.chat.services.LocalAttachmentContextStore
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.ReactAccess
import id.homebase.resources.MR
import id.homebase.resources.feed_post_show_reactors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import org.koin.compose.KoinIsolatedContext
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class FeedTimelineListTest {

    private val scope = CoroutineScope(SupervisorJob())
    private val showReactors = runBlocking { getString(MR.string.feed_post_show_reactors) }

    private val koin = koinApplication {
        modules(
            module {
                single { AvatarResolver(MutableStateFlow(emptyList())) }
                single { LocalAttachmentContextStore(EventBus(), scope) }
                single {
                    ImageLoader.Builder(PlatformContext.INSTANCE)
                        .components {
                            add(Interceptor { chain -> ErrorResult(null, chain.request, UnsupportedOperationException()) })
                        }
                        .build()
                }
            },
        )
    }

    @AfterTest
    fun tearDown() {
        koin.close()
        scope.cancel()
    }

    private val article = FeedPostItem(
        id = Uuid.random(),
        fileId = Uuid.random(),
        globalTransitId = null,
        driveId = Uuid.random(),
        keyHeader = KeyHeader.empty(),
        payloads = emptyList(),
        caption = "The title",
        type = PostType.Article,
        channelId = Uuid.random().toString(),
        slug = "post",
        reactAccess = ReactAccess.All,
        embeddedPost = null,
        userDateMs = 0,
        createdMs = 0,
        previewThumbnail = null,
        reactionPreview = ReactionSummary(reactions = mapOf("h" to ReactionEntry("h", 1, """{"emoji":"❤️"}"""))),
        senderOdinId = null,
        originalAuthor = OdinId("sam.example"),
        versionTag = null,
        ownReactions = emptyList(),
        commentCount = 0,
        isEncrypted = false,
        acl = null,
        articleSummary = "The abstract",
    )

    @Test
    fun articleReactionSummary_opensTheReactorsNotTheArticle() {
        val reactorsShown = mutableListOf<FeedPostItem>()
        val opened = mutableListOf<Uuid>()
        runDesktopComposeUiTest(width = 600, height = 1000) {
            showTimeline(onPostClick = { opened += it }, onShowReactors = { reactorsShown += it }) { listOf(article) }
            onNode(
                SemanticsMatcher("click label is '$showReactors'") {
                    it.config.getOrNull(SemanticsActions.OnClick)?.label == showReactors
                },
            ).performClick()
            waitForIdle()
        }
        assertEquals(listOf(article.id), reactorsShown.map { it.id })
        assertEquals(emptyList(), opened)
    }

    @Test
    fun aNewPostShowsWhenTheFeedIsAtItsTop() = runDesktopComposeUiTest(width = 600, height = 600) {
        val older = (1..20).map { article.copy(id = Uuid.random(), caption = "Post $it") }
        var posts by mutableStateOf(older)
        showTimeline { posts }
        runOnIdle { posts = listOf(article.copy(id = Uuid.random(), caption = "Just posted")) + older }
        waitForIdle()
        onNodeWithText("Just posted").assertIsDisplayed()
    }

    private fun ComposeUiTest.showTimeline(
        onPostClick: (Uuid) -> Unit = {},
        onShowReactors: (FeedPostItem) -> Unit = {},
        posts: () -> List<FeedPostItem>,
    ) {
        setContent {
            KoinIsolatedContext(koin) {
                MaterialTheme {
                    SharedTransitionLayout {
                        AnimatedVisibility(visible = true) {
                            FeedTimelineList(
                                onOpenQuoted = {},
                                uiState = FeedTimelineUiState(posts = posts(), endReached = true),
                                wide = false,
                                listState = rememberLazyListState(),
                                onRefresh = {},
                                onLoadMore = {},
                                onPostClick = onPostClick,
                                onOpenComments = { _, _ -> },
                                onOpenMedia = { _, _, _ -> },
                                onShowReactors = onShowReactors,
                                onToggleReaction = { _, _ -> },
                                onRepost = {},
                                onAuthorClick = {},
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
}
