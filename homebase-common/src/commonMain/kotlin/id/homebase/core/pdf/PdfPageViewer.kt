package id.homebase.core.pdf

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import id.homebase.core.util.boundedFirstVisibleItemIndex
import id.homebase.core.util.isWeb
import id.homebase.resources.MR
import id.homebase.resources.vault_gallery_page_counter
import id.homebase.resources.vault_pdf_page_content_description
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.jetbrains.compose.resources.stringResource

/** False where [PdfPageViewer] can only say PDFs aren't supported: the web has no renderer yet. */
val pdfPageViewerAvailable: Boolean get() = !isWeb()

/**
 * Shows the PDF at [filePath] page by page, scrolling vertically; [onTap] fires on a tap that is not a scroll.
 * Rendering runs off the main thread. A missing, corrupt or password-protected file calls [onFailed] once and draws nothing.
 * The viewer fills its bounds. [contentPadding]'s top and bottom are room to scroll into: the first page starts and the last
 * one ends clear of them, and pages in between scroll through them. [backdrop] is painted around the pages; unspecified
 * leaves the platform's own.
 * [onZoomedChanged] says whether the pages are zoomed wider than the viewer, so that a sideways drag pans them: a pager around
 * the viewer must leave that drag alone. It fires when that changes, and never where the viewer has no zoom (desktop, and Android in a dialog).
 * Where [pdfPageViewerAvailable] is false (web) it draws a "not supported" message and never calls back.
 */
@Composable
expect fun PdfPageViewer(
    filePath: String,
    onTap: (() -> Unit)? = null,
    onFailed: () -> Unit = {},
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    backdrop: Color = Color.Unspecified,
    onZoomedChanged: (Boolean) -> Unit = {},
)

// Bitmap-based viewer used by Android, JVM, and Web actuals
private const val PAGE_CACHE_WINDOW = 5

@Composable
internal fun BitmapPdfPageViewer(
    renderer: PdfRenderer,
    onTap: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(),
    backdrop: Color = Color.Unspecified,
) {
    val listState = rememberLazyListState()
    val pageCount = renderer.pageCount
    val renderedPages = remember { mutableStateMapOf<Int, ImageBitmap>() }
    val renderMutex = remember { Mutex() }

    val currentPage by remember {
        derivedStateOf {
            val bounded = listState.boundedFirstVisibleItemIndex(pageCount)
            (bounded ?: 0) + 1
        }
    }

    LaunchedEffect(Unit) {
        snapshotFlow { listState.boundedFirstVisibleItemIndex(pageCount) }
            .collect { visibleIndex ->
                val center = visibleIndex ?: return@collect
                val keep = (center - PAGE_CACHE_WINDOW)..(center + PAGE_CACHE_WINDOW)
                val toEvict = renderedPages.keys.filter { it !in keep }
                toEvict.forEach { renderedPages.remove(it) }
            }
    }

    val tapModifier = if (onTap != null) {
        Modifier.pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
    } else {
        Modifier
    }

    Box(modifier = modifier.fillMaxSize().then(tapModifier)) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = contentPadding,
        ) {
            items(pageCount) { index ->
                BitmapPdfPage(
                    renderer = renderer,
                    renderMutex = renderMutex,
                    pageIndex = index,
                    pageCount = pageCount,
                    cachedBitmap = renderedPages[index],
                    onRendered = { renderedPages[index] = it },
                    backdrop = backdrop,
                    modifier = Modifier.fillParentMaxHeight(),
                )
            }
        }

        if (pageCount > 1) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(contentPadding)
                    .padding(bottom = 16.dp)
                    .background(
                        color = MaterialTheme.colorScheme.inverseSurface.copy(alpha = 0.8f),
                        shape = RoundedCornerShape(16.dp),
                    )
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            ) {
                Text(
                    text = stringResource(MR.string.vault_gallery_page_counter, currentPage, pageCount),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.inverseOnSurface,
                )
            }
        }
    }
}

@Composable
private fun BitmapPdfPage(
    renderer: PdfRenderer,
    renderMutex: Mutex,
    pageIndex: Int,
    pageCount: Int,
    cachedBitmap: ImageBitmap?,
    onRendered: (ImageBitmap) -> Unit,
    backdrop: Color,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .background(backdrop.takeOrElse { MaterialTheme.colorScheme.surfaceContainerLowest }),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        val pixelWidth = with(density) { maxWidth.roundToPx() }
        val pixelHeight = with(density) { maxHeight.roundToPx() }

        LaunchedEffect(pageIndex, pixelWidth, pixelHeight) {
            if (cachedBitmap == null && pixelWidth > 0 && pixelHeight > 0) {
                val bitmap = renderMutex.withLock {
                    withContext(Dispatchers.Default) {
                        renderer.renderPage(pageIndex, pixelWidth, pixelHeight)
                    }
                }
                onRendered(bitmap)
            }
        }

        val bitmap = cachedBitmap
        if (bitmap != null) {
            Image(
                bitmap = bitmap,
                contentDescription = stringResource(
                    MR.string.vault_pdf_page_content_description,
                    pageIndex + 1,
                    pageCount,
                ),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

/** Pages drawn as bitmaps by [PdfRenderer], which needs no host but the composition. */
@Composable
internal fun RenderedPdfPageViewer(
    filePath: String,
    onTap: (() -> Unit)?,
    onFailed: () -> Unit,
    modifier: Modifier,
    contentPadding: PaddingValues,
    backdrop: Color,
) {
    val currentOnFailed by rememberUpdatedState(onFailed)
    var renderer by remember { mutableStateOf<PdfRenderer?>(null) }

    LaunchedEffect(filePath) {
        renderer?.close()
        renderer = null
        val r = PdfRenderer()
        try {
            withContext(Dispatchers.Default) { r.open(filePath) }
            renderer = r
        } catch (e: CancellationException) {
            r.close()
            throw e
        } catch (_: Exception) {
            r.close()
            currentOnFailed()
        }
    }

    DisposableEffect(Unit) {
        onDispose { renderer?.close() }
    }

    val r = renderer
    if (r != null) {
        BitmapPdfPageViewer(r, onTap, modifier, contentPadding, backdrop)
    } else {
        Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(32.dp),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
