@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.core.pdf

import id.homebase.api.file.nsFileUrl
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.UIKitView
import id.homebase.core.util.toUIColor
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.readValue
import platform.CoreGraphics.CGRectZero
import platform.PDFKit.PDFDocument
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.PDFKit.PDFView
import platform.PDFKit.PDFViewScaleChangedNotification
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.UIScrollView
import platform.UIKit.UIScrollViewContentInsetAdjustmentBehavior
import platform.UIKit.UITapGestureRecognizer
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.objc.sel_registerName

// The fitted scale comes back from a pinch a hair off.
private const val FIT_TOLERANCE = 1.01

private class TapHandler(private val onTap: () -> Unit) : NSObject() {
    @Suppress("unused")
    @kotlinx.cinterop.ObjCAction
    fun handleTap() {
        onTap()
    }
}

private class ZoomReportingPdfView(private val onZoomedChanged: (Boolean) -> Unit) : PDFView(CGRectZero.readValue()) {
    private var zoomed = false

    // A rotation changes what fits, and leaves a pinched scale alone.
    override fun layoutSubviews() {
        super.layoutSubviews()
        reportZoom()
    }

    fun reportZoom() {
        val wider = scaleFactor() > scaleFactorForSizeToFit() * FIT_TOLERANCE
        if (wider == zoomed) return
        zoomed = wider
        onZoomedChanged(wider)
    }
}

private fun PDFView.setScrollInset(top: Double, bottom: Double) {
    val scroll = subviews.firstNotNullOfOrNull { it as? UIScrollView } ?: return
    scroll.contentInsetAdjustmentBehavior = UIScrollViewContentInsetAdjustmentBehavior.UIScrollViewContentInsetAdjustmentNever
    scroll.contentInset = UIEdgeInsetsMake(top, 0.0, bottom, 0.0)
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
    val document = remember(filePath) {
        runCatching { PDFDocument(nsFileUrl(filePath)) }.getOrNull()?.takeIf { !it.isLocked() && it.pageCount() > 0uL }
    }
    if (document == null) {
        val currentOnFailed by rememberUpdatedState(onFailed)
        LaunchedEffect(filePath) { currentOnFailed() }
        return
    }
    val currentOnZoomedChanged by rememberUpdatedState(onZoomedChanged)
    val pdfView = remember { ZoomReportingPdfView { currentOnZoomedChanged(it) } }
    DisposableEffect(pdfView) {
        val center = NSNotificationCenter.defaultCenter
        val observer = center.addObserverForName(PDFViewScaleChangedNotification, pdfView, NSOperationQueue.mainQueue) { pdfView.reportZoom() }
        onDispose { center.removeObserver(observer) }
    }
    val tapHandler = remember {
        if (onTap != null) TapHandler(onTap) else null
    }

    UIKitView<UIView>(
        factory = {
            pdfView.apply {
                setAutoScales(true)
                setDocument(document)
                if (tapHandler != null) {
                    addGestureRecognizer(
                        UITapGestureRecognizer(
                            target = tapHandler,
                            action = sel_registerName("handleTap"),
                        ),
                    )
                }
            }
        },
        update = {
            if (pdfView.document() != document) {
                pdfView.setDocument(document)
            }
            if (backdrop.isSpecified) {
                pdfView.backgroundColor = backdrop.toArgb().toUIColor()
            }
            pdfView.setScrollInset(
                top = contentPadding.calculateTopPadding().value.toDouble(),
                bottom = contentPadding.calculateBottomPadding().value.toDouble(),
            )
        },
        modifier = modifier,
    )
}
