package id.homebase.core.pdf

import android.content.Context
import android.graphics.RectF
import android.net.Uri
import android.util.SparseArray
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.Insets
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.FragmentContainerView
import androidx.pdf.ExperimentalPdfApi
import androidx.pdf.view.PdfView
import androidx.pdf.viewer.fragment.PdfViewerFragment
import androidx.pdf.viewer.fragment.R
import java.io.File
import kotlin.math.roundToInt

private class TapDetectingFrameLayout(
    ctx: Context,
    private val onSingleTap: (() -> Unit)?,
) : FrameLayout(ctx) {
    var pansSideways = false

    private val detector = onSingleTap?.let {
        GestureDetector(
            ctx,
            object : GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                    it()
                    return true
                }
            },
        )
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.pointerCount == 1) detector?.onTouchEvent(ev)
        return super.dispatchTouchEvent(ev)
    }

    // At its left or right edge the library gives a sideways drag to its parent, and Compose then cancels it.
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        super.requestDisallowInterceptTouchEvent(disallowIntercept || pansSideways)
    }
}

@Composable
actual fun PdfPageViewer(
    filePath: String,
    onTap: (() -> Unit)?,
    onFailed: () -> Unit,
    modifier: Modifier,
    contentPadding: PaddingValues,
    backdrop: Color,
    onZoomedChanged: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val currentOnZoomedChanged by rememberUpdatedState(onZoomedChanged)
    // A Dialog's context isn't the Activity, and the Activity's fragments can't live in the Dialog's window.
    if (context !is FragmentActivity) return RenderedPdfPageViewer(filePath, onTap, onFailed, modifier, contentPadding, backdrop)
    val uri = remember(filePath) { Uri.fromFile(File(filePath)) }
    val fragmentTag = remember(filePath) { "pdf_viewer_${filePath.hashCode()}_${filePath.length}" }

    val scrollInset = with(LocalDensity.current) {
        Insets.of(0, contentPadding.calculateTopPadding().roundToPx(), 0, contentPadding.calculateBottomPadding().roundToPx())
    }

    AndroidView(
        factory = { ctx ->
            TapDetectingFrameLayout(ctx, onTap).apply {
                val container = FragmentContainerView(ctx).apply {
                    id = View.generateViewId()
                }
                addView(
                    container,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                    ),
                )
            }
        },
        update = { frameLayout ->
            val fm = context.supportFragmentManager
            val container = frameLayout.getChildAt(0) as? FragmentContainerView ?: return@AndroidView
            val existing = fm.findFragmentByTag(fragmentTag) as? ReportingPdfViewerFragment
            // An Activity recreation (rotation, theme or locale change, split-screen resize)
            // builds a new container while the FragmentManager restores the old fragment against
            // the container it was added to — which is gone. Its view has nowhere to live, so the
            // page area renders blank and stays blank, because the fragment is still findable by
            // tag. Host a fresh one whenever the one we find isn't in the container we just built.
            val orphaned = existing != null && existing.view?.parent !== container
            if (existing == null || orphaned) {
                frameLayout.pansSideways = false
                val fragment = ReportingPdfViewerFragment().also {
                    it.onFailed = onFailed
                    it.onZoomedChanged = { zoomed ->
                        frameLayout.pansSideways = zoomed
                        currentOnZoomedChanged(zoomed)
                    }
                    it.scrollInset = scrollInset
                }
                fm.beginTransaction()
                    .apply { if (existing != null) remove(existing) }
                    .replace(container.id, fragment, fragmentTag)
                    .commitAllowingStateLoss()
                fm.executePendingTransactions()
                fragment.documentUri = uri
            } else {
                existing.scrollInset = scrollInset
                if (existing.documentUri != uri) {
                    existing.onFailed = onFailed
                    existing.documentUri = uri
                }
            }
        },
        onReset = { removePdfFragment(context, fragmentTag) },
        onRelease = { removePdfFragment(context, fragmentTag) },
        modifier = modifier.background(backdrop),
    )
}

class ReportingPdfViewerFragment : PdfViewerFragment() {
    var onFailed: (() -> Unit)? = null
    var onZoomedChanged: ((Boolean) -> Unit)? = null
    var scrollInset: Insets = Insets.NONE
        set(value) {
            field = value
            insetView?.applyScrollInset()
        }
    private var insetView: PdfView? = null

    @OptIn(ExperimentalPdfApi::class)
    override fun onPdfViewCreated(pdfView: PdfView) {
        super.onPdfViewCreated(pdfView)
        insetView = pdfView
        pdfView.clipToPadding = false
        pdfView.applyScrollInset()
        pdfView.addOnViewportChangedListener(ZoomPivotFix(pdfView))
        pdfView.addOnViewportChangedListener(ZoomReport(pdfView) { onZoomedChanged?.invoke(it) })
    }

    override fun onDestroyView() {
        super.onDestroyView()
        insetView = null
    }

    private fun PdfView.applyScrollInset() {
        setPadding(0, scrollInset.top, 0, scrollInset.bottom)
        // The library's Edit button sits at the fragment's bottom edge, not the PdfView's.
        view?.findViewById<View>(R.id.toolBoxView)?.translationY = -scrollInset.bottom.toFloat()
    }

    override fun onLoadDocumentError(error: Throwable) {
        super.onLoadDocumentError(error)
        onFailed?.invoke()
    }
}

// The library's zoom keeps the pinched or double-tapped spot in place as if it had no top padding.
private class ZoomPivotFix(private val pdfView: PdfView) : PdfView.OnViewportChangedListener {
    private var zoom = pdfView.zoom

    override fun onViewportChanged(firstVisiblePage: Int, visiblePagesCount: Int, pageLocations: SparseArray<RectF>, zoomLevel: Float) {
        val drift = pdfView.paddingTop * (zoomLevel / zoom - 1)
        zoom = zoomLevel
        // At the very top the library has already stopped short.
        if (pdfView.scrollY > 0) pdfView.scrollBy(0, -drift.roundToInt())
    }
}

// The library answers with how far it can pan, which canScrollHorizontally misreads as "no" at the left edge.
private val horizontalRange = View::class.java.getDeclaredMethod("computeHorizontalScrollRange").apply { isAccessible = true }

private class ZoomReport(private val pdfView: PdfView, private val onChanged: (Boolean) -> Unit) : PdfView.OnViewportChangedListener {
    private var zoomed = false
    private var zoom = pdfView.zoom
    private var refitting = false

    override fun onViewportChanged(firstVisiblePage: Int, visiblePagesCount: Int, pageLocations: SparseArray<RectF>, zoomLevel: Float) {
        // Before its first layout everything overflows.
        if (pdfView.width == 0) return
        val range = horizontalRange.invoke(pdfView) as Int
        // The library fits the pages it has read so far, so a wider one read later overflows without anyone zooming.
        if (range > 0 && !zoomed && zoomLevel == zoom) {
            if (!refitting) pdfView.post(::refit)
            refitting = true
            return
        }
        zoom = zoomLevel
        // A page too wide to fit even at the lowest zoom would never let go.
        val pansSideways = range > 0 && zoomLevel > pdfView.minZoom
        if (pansSideways == zoomed) return
        zoomed = pansSideways
        onChanged(zoomed)
    }

    private fun refit() {
        refitting = false
        // Pinched in the meantime.
        if (pdfView.zoom != zoom) return
        val shrink = pdfView.width.toFloat() / (pdfView.width + horizontalRange.invoke(pdfView) as Int)
        val top = pdfView.scrollY + pdfView.paddingTop
        pdfView.zoom = zoom * shrink
        pdfView.scrollTo(0, (top * shrink).roundToInt() - pdfView.paddingTop)
    }
}

private fun removePdfFragment(context: Context, fragmentTag: String) {
    val activity = context as? FragmentActivity ?: return
    val fm = activity.supportFragmentManager
    val fragment = fm.findFragmentByTag(fragmentTag) ?: return
    fm.beginTransaction().remove(fragment).commitAllowingStateLoss()
}
