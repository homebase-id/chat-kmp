@file:OptIn(ExperimentalForeignApi::class)

package id.homebase.core.pdf

import id.homebase.api.file.nsFileUrl
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.viewinterop.UIKitView
import kotlinx.cinterop.ExperimentalForeignApi
import platform.PDFKit.PDFDocument
import platform.PDFKit.PDFView
import platform.UIKit.UIColor
import platform.UIKit.UIEdgeInsetsMake
import platform.UIKit.UIScrollView
import platform.UIKit.UIScrollViewContentInsetAdjustmentBehavior
import platform.UIKit.UITapGestureRecognizer
import platform.UIKit.UIView
import platform.darwin.NSObject
import platform.objc.sel_registerName

private class TapHandler(private val onTap: () -> Unit) : NSObject() {
    @Suppress("unused")
    @kotlinx.cinterop.ObjCAction
    fun handleTap() {
        onTap()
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
) {
    val document = remember(filePath) {
        runCatching { PDFDocument(nsFileUrl(filePath)) }.getOrNull()?.takeIf { !it.isLocked() && it.pageCount() > 0uL }
    }
    if (document == null) {
        val currentOnFailed by rememberUpdatedState(onFailed)
        LaunchedEffect(filePath) { currentOnFailed() }
        return
    }
    val tapHandler = remember {
        if (onTap != null) TapHandler(onTap) else null
    }

    UIKitView<UIView>(
        factory = {
            PDFView().apply {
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
        update = { view ->
            val pdfView = view as PDFView
            if (pdfView.document() != document) {
                pdfView.setDocument(document)
            }
            if (backdrop.isSpecified) {
                pdfView.backgroundColor = UIColor(red = backdrop.red.toDouble(), green = backdrop.green.toDouble(), blue = backdrop.blue.toDouble(), alpha = 1.0)
            }
            pdfView.setScrollInset(
                top = contentPadding.calculateTopPadding().value.toDouble(),
                bottom = contentPadding.calculateBottomPadding().value.toDouble(),
            )
        },
        modifier = modifier,
    )
}
