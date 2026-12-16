package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.ApiCredentials
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.youauth.AppClients
import id.homebase.api.youauth.AppSession
import id.homebase.core.config.FEED_APP
import id.homebase.core.feed.services.FeedPostItem
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.authorOdinId
import id.homebase.core.localization.TranslationUtil
import id.homebase.core.session.IdentityScoped
import id.homebase.core.settings.ThemeState
import id.homebase.core.settings.UserPreferences
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.feed_web_needs_set_up
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.koin.compose.currentKoinScope
import org.koin.compose.koinInject
import org.koin.compose.viewmodel.koinViewModel
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * The feed web app's full-page article reader, served from the signed-in identity's host so the WebView's
 * auth applies; a post on another identity is addressed through [authorDomain] (the web app reads it over
 * peer). Null for every post type except [PostType.Article], which stay native.
 */
internal fun articleWebUrl(
    ownDomain: String,
    authorDomain: String?,
    type: PostType,
    channelId: String,
    slug: String,
    postId: String,
): String? {
    if (type != PostType.Article || channelId.isBlank()) return null
    val identity = authorDomain ?: ownDomain
    val post = slug.ifBlank { postId }
    return "https://$ownDomain/apps/feed/read/" +
        "${identity.encodeURLPathPart()}/${channelId.encodeURLPathPart()}/${post.encodeURLPathPart()}"
}

/** Tap-to-content timings of one article open, in the log under ArticleOpen; quiet when no open is under way. */
internal object ArticleOpenTrace {
    @Volatile
    private var tap: TimeSource.Monotonic.ValueTimeMark? = null

    val active: Boolean get() = tap != null

    fun tap() {
        tap = TimeSource.Monotonic.markNow()
        Logger.i(tag = "ArticleOpen") { "tap" }
    }

    fun step(name: String) {
        val since = tap ?: return
        Logger.i(tag = "ArticleOpen") { "$name +${since.elapsedNow().inWholeMilliseconds} ms" }
    }

    fun end(name: String) {
        step(name)
        tap = null
    }
}

internal fun resolveIsDark(theme: ThemeState, isSystemDark: Boolean): Boolean = when (theme) {
    ThemeState.Dark -> true
    ThemeState.Light -> false
    ThemeState.System -> isSystemDark
}

internal data class ArticleWebUiState(
    val url: String? = null,
    val injectionScript: String? = null,
    val error: String? = null,
    val isLoading: Boolean = false,
)

/** The article's page, null when the post has none, and the script that signs it in as Feed, in [isDark]'s theme. */
internal fun articlePage(ownDomain: String, feedSignIn: ApiCredentials?, post: FeedPostItem, isDark: Boolean) =
    ArticleWebUiState(
        url = articleWebUrl(
            ownDomain = ownDomain,
            authorDomain = post.authorOdinId?.domainName,
            type = post.type,
            channelId = post.channelId,
            slug = post.slug,
            postId = post.id.toString(),
        ),
        injectionScript = feedSignIn?.let { buildFeedInjectionScript(it, isDark) },
    )

// Signed in as Feed itself, never as this app. The browser opens the page on its own sign-in.
class ArticleWebViewModel(
    private val feed: AppSession,
    private val credentialsManager: CredentialsManager,
    private val inBrowser: Boolean = !FeedWebViewAvailable,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ArticleWebUiState())
    internal val uiState: StateFlow<ArticleWebUiState> = _uiState.asStateFlow()
    private var shown: Pair<FeedPostItem, Boolean>? = null

    init {
        // A new Feed token must reach the open page; the browser's tab has its own sign-in.
        if (!inBrowser) viewModelScope.launch { feed.signIn.drop(1).collect { shown?.let { (post, isDark) -> load(post, isDark) } } }
    }

    internal fun onPageStarted() = _uiState.update { it.copy(isLoading = true) }

    internal fun onPageFinished() = _uiState.update { it.copy(isLoading = false) }

    internal fun onPageError(message: String) =
        _uiState.update { it.copy(isLoading = false, error = message) }

    internal fun load(post: FeedPostItem, isDark: Boolean) {
        shown = post to isDark
        ArticleOpenTrace.step("load start")
        viewModelScope.launch {
            try {
                val feedSignIn = if (inBrowser) null else feed.readyCredentials() ?: run {
                    _uiState.update { it.copy(error = TranslationUtil.getString(MR.string.feed_web_needs_set_up)) }
                    return@launch
                }
                val ownDomain = credentialsManager.requireActiveCredentials().domain.domainName
                _uiState.value = articlePage(ownDomain, feedSignIn, post, isDark)
                ArticleOpenTrace.step("url and credentials ready")
            } catch (e: Exception) {
                Logger.e(e, tag = "ArticleWebViewModel") { "Failed to prepare the article page" }
                val message = e.message?.takeIf { it.isNotBlank() } ?: "Failed to load the article."
                _uiState.update { it.copy(error = message) }
            }
        }
    }
}

/** The app's theme as the article page takes it: the user's choice, else the system's. */
@Composable
private fun articleIsDark(): Boolean {
    val prefs by koinInject<UserPreferences>().preferenceState.collectAsStateWithLifecycle()
    return resolveIsDark(prefs.theme, isSystemInDarkTheme())
}

/**
 * Readies the page of the article on screen in a hidden view, once the list has rested on it, so that opening
 * it only shows a page that is already there. Does nothing where views aren't kept.
 */
@Composable
internal fun WarmArticlePage(posts: List<FeedPostItem>, listState: LazyListState) {
    KeepArticlePagesForSession()
    val apps = koinInject<AppClients>()
    val feed = remember(apps) { apps.of(FEED_APP.slug).session }
    val isDark = articleIsDark()
    val currentPosts by rememberUpdatedState(posts)
    LaunchedEffect(listState, isDark) {
        snapshotFlow {
            if (listState.isScrollInProgress) return@snapshotFlow null
            val layout = listState.layoutInfo
            layout.visibleItemsInfo
                .filter { currentPosts.getOrNull(it.index)?.type == PostType.Article }
                .maxByOrNull { minOf(it.offset + it.size, layout.viewportEndOffset) - maxOf(it.offset, layout.viewportStartOffset) }
                ?.let { currentPosts[it.index].id }
        }.collectLatest { id ->
            val post = currentPosts.firstOrNull { it.id == id } ?: return@collectLatest
            delay(ArticleWarmDelay)
            val credentials = feed.readyCredentials() ?: return@collectLatest
            val page = articlePage(credentials.domain.domainName, credentials, post, isDark)
            val url = page.url ?: return@collectLatest
            val script = page.injectionScript ?: return@collectLatest
            if (feedStartScriptSupported()) feedStartScript(url, script)?.let { warmFeedWebView(url, it) }
        }
    }
}

/** Lives in the identity's session, which drops the kept page when it closes: it is signed in as that identity. */
class KeptArticlePage : IdentityScoped

/** Wherever a page can be kept, so the session's end always drops it. */
@Composable
private fun KeepArticlePagesForSession() {
    // getOrNull: while logging out this can recompose with the session's scope already gone.
    val scope = currentKoinScope()
    remember(scope) { scope.getOrNull<KeptArticlePage>() }
}

// Long enough that a card scrolled past isn't fetched; short enough to be ready before a tap.
private val ArticleWarmDelay = 600.milliseconds

/** Embedded WebView where the platform has one; otherwise the article opens in the browser and [onClosed] fires. */
@Composable
internal fun ArticleWebContent(
    post: FeedPostItem,
    onClosed: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: ArticleWebViewModel = koinViewModel(),
) {
    KeepArticlePagesForSession()
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val uriHandler = getUriHandler()
    val isDark = articleIsDark()
    LaunchedEffect(Unit) { ArticleOpenTrace.step("article composed") }
    LaunchedEffect(post.id, isDark) { viewModel.load(post, isDark) }

    val url = state.url
    if (!FeedWebViewAvailable) {
        LaunchedEffect(url) {
            if (url != null) {
                uriHandler.openUrl(url)
                onClosed()
            }
        }
        Box(modifier.fillMaxSize())
        return
    }

    val error = state.error
    Box(modifier.fillMaxSize()) {
        when {
            error != null -> FeedErrorView(
                errorMessage = error,
                onRetry = { viewModel.load(post, isDark) },
            )
            url != null -> FeedWebView(
                url = url,
                injectionScript = state.injectionScript,
                isLoading = state.isLoading,
                minDisplayMs = 0,
                identityHosts = setOfNotNull(post.authorOdinId?.domainName?.lowercase()),
                reusable = true,
                onAction = { action ->
                    when (action) {
                        FeedUiAction.PageStarted -> viewModel.onPageStarted()
                        FeedUiAction.PageFinished -> viewModel.onPageFinished()
                        is FeedUiAction.PageError -> viewModel.onPageError(action.message)
                        FeedUiAction.RetryClicked -> Unit
                    }
                },
            )
        }
    }
}
