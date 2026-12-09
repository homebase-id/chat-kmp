package id.homebase.core.ui.screens.feed

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import co.touchlab.kermit.Logger
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.chat.widget.ExtendPermissionDialog
import id.homebase.core.util.getUriHandler
import id.homebase.resources.MR
import id.homebase.resources.feed_error_retry
import id.homebase.resources.feed_error_title
import id.homebase.resources.feed_loading
import io.ktor.http.URLProtocol
import io.ktor.http.Url
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource

@Composable
fun FeedScreen(
    viewModel: FeedViewModel,
    onNavigateToChat: () -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val permissionsChecked by viewModel.feedExtendPermissionViewModel.permissionsChecked.collectAsStateWithLifecycle()
    val permissionsGranted by viewModel.feedExtendPermissionViewModel.permissionsGranted.collectAsStateWithLifecycle()
    val isSystemDark = isSystemInDarkTheme()

    LaunchedEffect(isSystemDark) {
        viewModel.updateSystemDarkMode(isSystemDark)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.feedExtendPermissionViewModel.recheckPermissions()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var reloadKey by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        viewModel.reloadEvent.collect { reloadKey++ }
    }

    LaunchedEffect(Unit) {
        viewModel.feedExtendPermissionViewModel.navigateAwayRequest.collect {
            onNavigateToChat()
        }
    }

    ExtendPermissionDialog(
        viewModel = viewModel.feedExtendPermissionViewModel,
        onCancel = onNavigateToChat,
    )

    FeedContent(
        uiState = uiState,
        permissionsChecked = permissionsChecked,
        permissionsGranted = permissionsGranted,
        onAction = viewModel::onAction,
        reloadKey = reloadKey,
    )
}

@Composable
private fun FeedContent(
    uiState: FeedUiState,
    permissionsChecked: Boolean,
    permissionsGranted: Boolean,
    onAction: (FeedUiAction) -> Unit,
    reloadKey: Int = 0,
) {
    when {
        uiState.error != null -> {
            FeedErrorView(
                errorMessage = uiState.error,
                onRetry = { onAction(FeedUiAction.RetryClicked) },
            )
        }

        uiState.credentialsReady && permissionsChecked && permissionsGranted -> {
            FeedWebView(
                url = uiState.feedUrl,
                injectionScript = uiState.injectionScript,
                isLoading = uiState.isLoading,
                onAction = onAction,
                reloadKey = reloadKey,
            )
        }

        else -> {
            FeedLoadingOverlay()
        }
    }
}

@Composable
internal fun FeedWebView(
    url: String,
    injectionScript: String?,
    isLoading: Boolean,
    onAction: (FeedUiAction) -> Unit,
    reloadKey: Int = 0,
    minDisplayMs: Long = 700,
    identityHosts: Set<String> = emptySet(),
    reusable: Boolean = false,
) {
    val uriHandler = getUriHandler()
    val feedHost = remember(url) { extractHost(url) }
    var lastInjectedScript by remember { mutableStateOf<String?>(null) }
    var isReady by remember { mutableStateOf(false) }
    val interceptor = remember(feedHost) {
        feedRequestInterceptor(
            allowedHost = feedHost,
            identityHosts = identityHosts,
            isFeedReady = { isReady },
            openExternally = { externalUrl: String -> uriHandler.openUrl(externalUrl) },
        )
    }
    // The first script only: a later one (theme change) goes through the inject-and-reload below.
    val startScript = remember(url) {
        injectionScript?.takeIf { feedStartScriptSupported() }?.let { feedStartScript(url, it) }
    }
    val webView = rememberFeedWebView(url, interceptor, startScript, reusable)
    // With a start script the first load is the signed-in one, so there is no reload to wait for.
    var reloadIssued by remember { mutableStateOf(startScript != null) }
    val handoffPending = startScript != null && lastInjectedScript == null
    var minDisplayElapsed by remember { mutableStateOf(false) }

    LaunchedEffect(reloadKey) {
        if (reloadKey > 0) {
            webView.controller.loadUrl(url)
        }
    }

    LaunchedEffect(Unit) {
        delay(minDisplayMs)
        minDisplayElapsed = true
    }

    LaunchedEffect(Unit) {
        delay(8_000)
        if (!isReady) {
            Logger.w(tag = "FeedWebView") { "Readiness never confirmed for $url; showing the page after 8 s" }
            isReady = true
        }
    }

    // Without a start script: after the first load, inject into localStorage, then reload from the callback
    // (evaluateJavaScript is async) so the reload sees it. With one: only a later, changed script lands here.
    LaunchedEffect(webView.state.isLoading, injectionScript, handoffPending) {
        if (!webView.state.isLoading && injectionScript != null && injectionScript != lastInjectedScript && !handoffPending) {
            lastInjectedScript = injectionScript
            if (startScript != null) {
                // Else the registered start script writes the old values back on every later load.
                feedStartScript(url, injectionScript)?.let(webView::replaceStartScript)
                webView.controller.loadUrl(url)
                return@LaunchedEffect
            }
            webView.controller.evaluateJavaScript("$injectionScript\nwindow.$PRE_AUTH_MARKER = true;") {
                // Navigate explicitly rather than reload(): the SPA may have
                // client-side-redirected to /owner/login before our injection ran,
                // and reload() would reload the login page instead of /apps/feed.
                webView.controller.loadUrl(url)
                reloadIssued = true
            }
        }
    }

    // Without a start script the first load is unauthenticated, and isLoading can miss the reload entirely
    // (desktop polls it), so ready means the reloaded document, the one without the marker, has finished loading.
    LaunchedEffect(reloadIssued) {
        if (!reloadIssued) return@LaunchedEffect
        val onFeedOrigin = startScript?.let { "${it.originCheck} && " }.orEmpty()
        while (!isReady) {
            // A number, not a boolean: a boolean reads "1" on iOS but "true" elsewhere.
            webView.controller.evaluateJavaScript(
                "$onFeedOrigin!window.$PRE_AUTH_MARKER && !window.$NAV_PENDING && document.readyState === 'complete' ? 1 : 0"
            ) { if (isJsOne(it)) isReady = true }
            delay(100)
        }
    }

    LaunchedEffect(webView.state.isLoading) {
        if (webView.state.isLoading) {
            ArticleOpenTrace.step("navigation start")
            onAction(FeedUiAction.PageStarted)
        } else {
            if (webView.state.lastLoadedUrl != null) ArticleOpenTrace.step("page finished")
            // With the start script, the first finished load was already signed in: that is the handoff.
            // Android finishes a failed load too; that one is left to the error reporting below.
            if (handoffPending && webView.state.lastLoadedUrl != null && webView.state.mainFrameErrors.isEmpty()) {
                lastInjectedScript = startScript?.injectionScript
            }
            if (lastInjectedScript != null) onAction(FeedUiAction.PageFinished)
        }
    }

    LaunchedEffect(isReady) {
        if (!isReady || !ArticleOpenTrace.active) return@LaunchedEffect
        ArticleOpenTrace.step("overlay gone")
        repeat(200) {
            if (!ArticleOpenTrace.active) return@LaunchedEffect
            webView.controller.evaluateJavaScript("document.querySelector('article h1') ? 1 : 0") {
                if (isJsOne(it)) ArticleOpenTrace.end("content visible")
            }
            delay(50)
        }
        ArticleOpenTrace.end("content not seen")
    }

    LaunchedEffect(webView.state.lastLoadedUrl) {
        val lastUrl = webView.state.lastLoadedUrl ?: return@LaunchedEffect
//        Logger.i(tag = "FeedWebView") {
//            "nav: $lastUrl (loading=${webView.state.isLoading}, injected=${lastInjectedScript != null})"
//        }
        if (lastUrl != url && extractHost(lastUrl) != feedHost) {
            webView.controller.stopLoading()
            webView.controller.navigateBack()
            uriHandler.openUrl(lastUrl)
        }
    }

    // Surface main-frame load errors during the initial auth handoff. Once the
    // feed is up (lastInjectedScript != null), let the WebView display its own
    // error UI for transient failures rather than yanking the user out.
    LaunchedEffect(Unit) {
        snapshotFlow { webView.state.mainFrameErrors.toList() }
            .collect { errors ->
                if (lastInjectedScript != null) return@collect
                val mainFrameError = errors.firstOrNull() ?: return@collect
                onAction(FeedUiAction.PageError(mainFrameError.description))
            }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            PlatformFeedWebView(
                webView = webView,
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (!isReady || !minDisplayElapsed) {
            FeedLoadingOverlay()
        }
    }
}

@Composable
internal fun FeedErrorView(
    errorMessage: String,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = stringResource(MR.string.feed_error_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = errorMessage,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onRetry) {
            Icon(
                Icons.Default.Refresh,
                contentDescription = null,
            )
            Spacer(Modifier.width(8.dp))
            Text(stringResource(MR.string.feed_error_retry))
        }
    }
}

@Composable
private fun FeedLoadingOverlay() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surface),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LoadingIndicator()
        Spacer(Modifier.height(16.dp))
        Text(
            text = stringResource(MR.string.feed_loading),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private const val PRE_AUTH_MARKER = "homebasePreAuth"

/** Set while a reused page moves to its new route, until that route has painted. */
internal const val NAV_PENDING = "homebaseNavPending"

/** Null unless [url] is https: the credentials go to that one origin and nowhere else. */
internal fun feedStartScript(url: String, injectionScript: String): FeedStartScript? {
    val parsed = runCatching { Url(url) }.getOrNull()?.takeIf { it.protocol == URLProtocol.HTTPS } ?: return null
    // ASCII hosts only: an IDN's location.origin is punycode, and the origin goes into a JS string literal.
    if (!parsed.host.lowercase().all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' }) return null
    val port = if (parsed.port == URLProtocol.HTTPS.defaultPort) "" else ":${parsed.port}"
    return FeedStartScript(origin = "https://${parsed.host.lowercase()}$port", injectionScript = injectionScript)
}

private fun feedRequestInterceptor(
    allowedHost: String?,
    identityHosts: Set<String>,
    isFeedReady: () -> Boolean,
    openExternally: (String) -> Unit,
): (FeedWebRequest) -> FeedWebRequestDecision = { request ->
    when {
        !request.isForMainFrame -> FeedWebRequestDecision.Allow
        // Desktop reports every frame's load as the main frame's; these only ever load a frame (the live blocks).
        request.url.startsWith("about:") || request.url.startsWith("blob:") || request.url.startsWith("data:") ->
            FeedWebRequestDecision.Allow
        else -> {
            val host = extractHost(request.url)
            val isSameHost = host == allowedHost
            val path = extractPath(request.url)
            val isFeedPath = path == "/apps/feed" || path?.startsWith("/apps/feed/") == true

            when {
                isSameHost && isFeedPath -> FeedWebRequestDecision.Allow
                // Until the auth handoff completes, silently reject — the SPA may try to
                // redirect to /owner/login before our injection lands. Our own identity's other
                // pages and the page's identities are in-app links: nothing to open.
                !isFeedReady() || isSameHost || host in identityHosts -> FeedWebRequestDecision.Reject
                else -> {
                    openExternally(request.url)
                    FeedWebRequestDecision.Reject
                }
            }
        }
    }
}

private fun extractPath(url: String): String? {
    val protocolEnd = url.indexOf("//")
    if (protocolEnd < 0) return null
    val pathStart = url.indexOf('/', startIndex = protocolEnd + 2)
    if (pathStart < 0) return "/"
    val pathEnd = url.indexOfAny(charArrayOf('?', '#'), startIndex = pathStart)
    return if (pathEnd >= 0) url.substring(pathStart, pathEnd) else url.substring(pathStart)
}

private fun extractHost(url: String): String? {
    val protocolEnd = url.indexOf("//")
    if (protocolEnd < 0) return null
    val hostStart = protocolEnd + 2
    val hostEnd = url.indexOfAny(charArrayOf('/', ':', '?', '#'), startIndex = hostStart)
    return if (hostEnd >= 0) url.substring(hostStart, hostEnd).lowercase()
    else url.substring(hostStart).lowercase()
}
