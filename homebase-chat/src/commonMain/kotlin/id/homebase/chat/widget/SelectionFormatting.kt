package id.homebase.chat.widget

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.contextmenu.builder.item
import androidx.compose.foundation.text.contextmenu.modifier.appendTextContextMenuComponents
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.core.util.usesPointerUx
import id.homebase.core.widget.ComposerKeyAction
import id.homebase.resources.MR
import id.homebase.resources.chat_markdown_bold
import id.homebase.resources.chat_markdown_inline_code
import id.homebase.resources.chat_markdown_italic
import id.homebase.resources.chat_markdown_link
import id.homebase.resources.chat_markdown_strikethrough
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource

private enum class SelectionFormat(val icon: ImageVector, val label: StringResource, val shortcut: ComposerKeyAction?) {
    Bold(Icons.Outlined.FormatBold, MR.string.chat_markdown_bold, ComposerKeyAction.Bold),
    Italic(Icons.Outlined.FormatItalic, MR.string.chat_markdown_italic, ComposerKeyAction.Italic),
    Strike(Icons.Outlined.FormatStrikethrough, MR.string.chat_markdown_strikethrough, ComposerKeyAction.Strike),
    Link(Icons.Outlined.AddLink, MR.string.chat_markdown_link, null),
    Code(Icons.Outlined.Code, MR.string.chat_markdown_inline_code, ComposerKeyAction.InlineCode),
}

private fun RichTextState.apply(format: SelectionFormat, onLink: () -> Unit) {
    format.shortcut?.let(::applyFormatShortcut) ?: onLink()
}

private fun RichTextState.has(format: SelectionFormat): Boolean = when (format) {
    SelectionFormat.Bold -> currentSpanStyle.fontWeight == FontWeight.Bold
    SelectionFormat.Italic -> currentSpanStyle.fontStyle == FontStyle.Italic
    SelectionFormat.Strike -> currentSpanStyle.textDecoration?.contains(TextDecoration.LineThrough) == true
    SelectionFormat.Link -> isLink
    SelectionFormat.Code -> isCodeSpan
}

/** Formatting for selected text in the system's text menu, on touch; [SelectionFormatBar] is the pointer's. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Modifier.selectionFormattingMenu(state: RichTextState, onLink: () -> Unit): Modifier {
    if (usesPointerUx()) return this
    val labels = SelectionFormat.entries.associateWith { stringResource(it.label) }
    return appendTextContextMenuComponents {
        if (state.selection.collapsed) return@appendTextContextMenuComponents
        SelectionFormat.entries.forEach { format ->
            item(key = format, label = labels.getValue(format)) {
                state.apply(format, onLink)
                close()
            }
        }
    }
}

/** A bar above the selected text with a pointer; place it in the field's decoration box, at the text's origin. */
@Composable
fun SelectionFormatBar(state: RichTextState, layout: TextLayoutResult?, focused: Boolean, onLink: () -> Unit) {
    val selection = state.selection
    if (!focused || selection.collapsed || layout == null || !usesPointerUx()) return
    val length = layout.layoutInput.text.length
    val bounds = layout.getPathForRange(selection.min.coerceAtMost(length), selection.max.coerceAtMost(length)).getBounds()
    val gap = with(LocalDensity.current) { 8.dp.roundToPx() }
    val position = remember(bounds, gap) { AboveSelection(bounds, gap) }
    Popup(popupPositionProvider = position) {
        Surface(
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            shadowElevation = 3.dp,
        ) {
            Row(modifier = Modifier.padding(horizontal = 4.dp)) {
                SelectionFormat.entries.forEach { format ->
                    RichTextStyleButton(
                        onClick = { state.apply(format, onLink) },
                        icon = format.icon,
                        isSelected = state.has(format),
                        contentDescription = stringResource(format.label),
                    )
                }
            }
        }
    }
}

private class AboveSelection(private val selection: Rect, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val x = anchorBounds.left + selection.center.x.toInt() - popupContentSize.width / 2
        val above = anchorBounds.top + selection.top.toInt() - gap - popupContentSize.height
        val y = if (above >= 0) above else anchorBounds.top + selection.bottom.toInt() + gap
        return IntOffset(x.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)), y)
    }
}
