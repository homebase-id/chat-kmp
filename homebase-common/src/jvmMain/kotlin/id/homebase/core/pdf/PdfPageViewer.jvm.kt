package id.homebase.core.pdf

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

@Composable
actual fun PdfPageViewer(
    filePath: String,
    onTap: (() -> Unit)?,
    onFailed: () -> Unit,
    modifier: Modifier,
    contentPadding: PaddingValues,
    backdrop: Color,
    onZoomedChanged: (Boolean) -> Unit,
) = RenderedPdfPageViewer(filePath, onTap, onFailed, modifier, contentPadding, backdrop)
