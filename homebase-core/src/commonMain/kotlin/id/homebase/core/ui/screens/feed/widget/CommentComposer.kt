package id.homebase.core.ui.screens.feed.widget

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.EmojiEmotions
import androidx.compose.material.icons.outlined.Mood
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import id.homebase.api.common.OdinId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.util.mentionsIdentity
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.toImageAttachmentInput
import id.homebase.chat.services.sticker.SavedSticker
import id.homebase.chat.services.sticker.StickerService
import id.homebase.chat.services.sticker.StickerStream
import id.homebase.chat.widget.StickerTray
import id.homebase.core.avatars.AvatarOptions
import id.homebase.core.avatars.IdentityAvatar
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.core.files.materializeForUpload
import id.homebase.core.ui.assets.HomebaseIcons
import id.homebase.core.ui.screens.feed.CommentDraft
import id.homebase.core.ui.assets.StickerFilled
import id.homebase.core.ui.assets.StickerOutlined
import id.homebase.core.util.KeyboardPanelState
import id.homebase.core.util.keyboardPanelSlot
import id.homebase.core.util.rememberKeyboardPanelState
import id.homebase.core.util.supportsHoverActions
import id.homebase.core.widget.EmojiSelection
import id.homebase.resources.MR
import id.homebase.resources.feed_comment_attach_image
import id.homebase.resources.feed_comment_attachment_label
import id.homebase.resources.feed_comment_emoji
import id.homebase.resources.feed_comment_hint
import id.homebase.resources.feed_comment_remove_attachment
import id.homebase.resources.feed_comment_replying_to
import id.homebase.resources.feed_comment_send
import id.homebase.resources.feed_comment_sticker
import id.homebase.resources.feed_reply_cancel
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.name
import kotlinx.coroutines.launch
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditor
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditorDefaults
import id.homebase.chat.widget.ComposerPopover
import id.homebase.chat.widget.PopoverAnchor
import id.homebase.chat.widget.popoverAnchor
import id.homebase.core.emoji.EmojiShortcodeEffect
import id.homebase.core.util.programmaticBackspace
import id.homebase.core.util.usesComposerPopovers
import id.homebase.core.util.usesPointerUx
import id.homebase.core.widget.EmojiAutocomplete
import id.homebase.core.widget.composerKeyHandler
import id.homebase.core.widget.rememberComposerAutocompleteController
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject

// The picked PlatformFile is resolved to an AttachmentInput at send time via the shared
// [toImageAttachmentInput], so this widget stays free of any feed service/ViewModel.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CommentComposer(
    onSend: (text: String, attachment: AttachmentInput?) -> Unit,
    modifier: Modifier = Modifier,
    replyingToName: String? = null,
    replyMention: OdinId? = null,
    onCancelReply: () -> Unit = {},
    bottomPanel: KeyboardPanelState = rememberKeyboardPanelState(),
    keyboardHandledByHost: Boolean = false,
    focusRequest: ComposerFocusRequest = remember { ComposerFocusRequest() },
    selfOdinId: OdinId? = null,
    selfName: String? = null,
    draft: CommentDraft = remember { CommentDraft() },
) {
    val fileOps: FileOperationsProvider = koinInject()
    val stickerStream: StickerStream = koinInject()
    val stickerService: StickerService = koinInject()
    val scope = rememberCoroutineScope()

    val field = draft.field
    val text = field.annotatedString.text
    val autocomplete = rememberComposerAutocompleteController()
    var isFieldFocused by remember { mutableStateOf(false) }
    val emojiPopover = usesComposerPopovers()
    var emojiPopoverOpen by remember { mutableStateOf(false) }
    EmojiShortcodeEffect(field)
    var pickedImage by draft::pickedImage
    var expressionTab by remember { mutableStateOf(ExpressionTab.Emoji) }
    // Send is async and text/pickedImage only clear once it finishes, so without this an impatient second tap
    // posts a duplicate — each postComment mints its own uniqueId.
    var sending by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val fieldFocusRequester = remember { FocusRequester() }
    // The frame wait covers the iOS first-responder race.
    suspend fun focusField() {
        withFrameNanos {}
        fieldFocusRequester.requestFocus()
        keyboard?.show()
    }

    LaunchedEffect(focusRequest.pending) {
        if (focusRequest.pending) {
            try {
                focusField()
            } finally {
                focusRequest.pending = false
            }
        }
    }

    // Taken back out when the reply target changes or is cancelled, so it never mentions the wrong person.
    var prefilledMention by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(replyMention) {
        prefilledMention?.let { field.removeLeading(it) }
        prefilledMention = null
        val mention = replyMention ?: return@LaunchedEffect
        if (field.prefillMention(mention)) prefilledMention = "@${mention.domainName} "
    }

    val stickers by stickerStream.stickers.collectAsStateWithLifecycle()
    val stickersLoaded by stickerStream.isLoaded.collectAsStateWithLifecycle()

    val imagePicker = rememberFilePickerLauncher(type = FileKitType.Image) { file ->
        if (file != null) pickedImage = file
    }

    // resolveForSend downloads + decrypts the sticker to a temp file, which is then re-staged as an image
    // upload — the exact path chat uses. A sticker-only comment (empty text) is valid.
    val sendSticker: (SavedSticker) -> Unit = { sticker ->
        if (!sending) {
            sending = true
            val body = text.trim()
            scope.launch {
                try {
                    val path = stickerService.resolveForSend(sticker) ?: return@launch
                    val attachment = platformFileFromPath(path)
                        .materializeForUpload(fileOps)
                        .toImageAttachmentInput(fileOps)
                    onSend(body, attachment)
                    field.clear()
                    prefilledMention = null
                } finally {
                    sending = false
                }
            }
        }
    }

    val hasContent = text.isNotBlank() || pickedImage != null
    val send: () -> Unit = {
        // `sending` is re-read live here: the `enabled` disable only lands on the next recomposition.
        if (!sending) {
            sending = true
            val body = text.trim()
            val image = pickedImage
            scope.launch {
                try {
                    val attachment = image?.let {
                        it.materializeForUpload(fileOps)
                            .toImageAttachmentInput(fileOps)
                    }
                    onSend(body, attachment)
                    field.clear()
                    prefilledMention = null
                    if (pickedImage == image) pickedImage = null
                } finally {
                    sending = false
                }
            }
        }
    }
    val motion = MaterialTheme.motionScheme
    val replyBanner = updateTransition(replyingToName, label = "reply-banner")

    // The phone's panel and the desktop popover show the same picker.
    val expressions: @Composable (Modifier, closePicker: () -> Unit) -> Unit = { pickerModifier, closePicker ->
        Column(modifier = pickerModifier) {
            ExpressionTabRow(selected = expressionTab, onSelect = { expressionTab = it })
            when (expressionTab) {
                ExpressionTab.Emoji -> EmojiSelection(
                    modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp),
                    messageInputMode = true,
                    searchFirst = emojiPopover,
                    onBackSpace = { if (!sending) field.programmaticBackspace() },
                    onEmojiSelected = { emoji -> if (!sending) field.insertAtSelection(emoji) },
                )
                // ponytail: long-press (remove) + import are chat-library affordances not relevant when
                // picking a sticker for a comment; both are hidden.
                ExpressionTab.Stickers -> StickerTray(
                    stickers = stickers,
                    isLoaded = stickersLoaded,
                    onStickerSelected = { sticker ->
                        closePicker()
                        sendSticker(sticker)
                    },
                    onStickerLongPress = {},
                    onImportClick = {},
                    showImportTile = false,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                )
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth()) {
        // A phone pattern; pointer devices keep only the field's emoji button.
        val quickEmojis = remember { !supportsHoverActions() }
        if (quickEmojis) Row(modifier = Modifier.fillMaxWidth()) {
            CommentQuickEmojis.forEach { emoji ->
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(enabled = !sending, role = Role.Button) { field.insertAtSelection(emoji) },
                ) {
                    Text(text = emoji, style = MaterialTheme.typography.titleLarge)
                }
            }
        }

        replyBanner.AnimatedVisibility(
            visible = { it != null },
            enter = expandVertically(motion.defaultSpatialSpec()) + fadeIn(motion.defaultEffectsSpec()),
            exit = shrinkVertically(motion.defaultSpatialSpec()) + fadeOut(motion.defaultEffectsSpec()),
        ) {
            // Exiting, the target is already null; keep the name that was showing.
            val name = replyBanner.targetState ?: replyBanner.currentState ?: return@AnimatedVisibility
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(MR.string.feed_comment_replying_to, name),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                // Hand focus back to nothing rather than leaving it on a row about to leave the composition.
                IconButton(
                    onClick = {
                        onCancelReply()
                        focusManager.clearFocus()
                        keyboard?.hide()
                    },
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(MR.string.feed_reply_cancel),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        pickedImage?.let { image ->
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(
                            MR.string.feed_comment_attachment_label,
                            image.name,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    IconButton(onClick = { pickedImage = null }) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(
                                MR.string.feed_comment_remove_attachment
                            ),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 8.dp, top = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Decorative, and holds its slot so the field doesn't shift when credentials land.
            Box(modifier = Modifier.size(32.dp).clearAndSetSemantics {}) {
                selfOdinId?.let { self ->
                    IdentityAvatar(odinId = self, displayName = selfName, options = AvatarOptions(size = 32.dp))
                }
            }
            Box(modifier = Modifier.weight(1f)) {
                RichTextEditor(
                    state = field,
                    // The send clears the field when it lands, so edits made meanwhile would be lost.
                    readOnly = sending,
                    placeholder = { Text(stringResource(MR.string.feed_comment_hint)) },
                    // Tapping into the field closes the expression panel; the keyboard reclaims the space.
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(fieldFocusRequester)
                        .onFocusChanged {
                            isFieldFocused = it.isFocused
                            if (it.isFocused) bottomPanel.closeForKeyboard()
                        }
                        .composerKeyHandler(
                            autocomplete = autocomplete,
                            enterSendsMessage = false,
                            shiftEnterSends = false,
                            onSend = { if (hasContent) send() },
                        ),
                    shape = MaterialTheme.shapes.extraLarge,
                    maxLines = 4,
                    textStyle = MaterialTheme.typography.bodyLarge,
                    colors = RichTextEditorDefaults.richTextEditorColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    trailingIcon = {
                        Row {
                            val anchor = remember { PopoverAnchor() }
                            // Opening the panel drops field focus and hides the keyboard so the panel takes its place.
                            IconButton(
                                onClick = {
                                    when {
                                        emojiPopover -> emojiPopoverOpen = !emojiPopoverOpen
                                        bottomPanel.isOpen -> bottomPanel.close()
                                        else -> {
                                            keyboard?.hide()
                                            focusManager.clearFocus()
                                            bottomPanel.open()
                                        }
                                    }
                                },
                                modifier = Modifier.popoverAnchor(anchor),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Mood,
                                    contentDescription = stringResource(MR.string.feed_comment_emoji),
                                )
                                ComposerPopover(
                                    expanded = emojiPopoverOpen,
                                    anchor = anchor,
                                    alignToEnd = true,
                                    width = CommentEmojiPopoverWidth,
                                    onDismissRequest = {
                                        emojiPopoverOpen = false
                                        fieldFocusRequester.requestFocus()
                                    },
                                ) {
                                    expressions(Modifier.fillMaxWidth().padding(top = 8.dp)) { emojiPopoverOpen = false }
                                }
                            }
                            IconButton(onClick = { imagePicker.launch() }) {
                                Icon(
                                    imageVector = Icons.Outlined.AddPhotoAlternate,
                                    contentDescription = stringResource(MR.string.feed_comment_attach_image),
                                )
                            }
                        }
                    },
                )
                EmojiAutocomplete(
                    state = field,
                    controller = autocomplete,
                    enabled = isFieldFocused && usesPointerUx(),
                )
            }
            AnimatedVisibility(
                visible = hasContent,
                enter = expandHorizontally(motion.fastSpatialSpec()) + scaleIn(motion.fastSpatialSpec()) +
                    fadeIn(motion.fastEffectsSpec()),
                exit = shrinkHorizontally(motion.fastSpatialSpec()) + scaleOut(motion.fastSpatialSpec()) +
                    fadeOut(motion.fastEffectsSpec()),
            ) {
                FilledIconButton(onClick = send, enabled = hasContent && !sending) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = stringResource(MR.string.feed_comment_send),
                    )
                }
            }
        }

        Box(modifier = Modifier.fillMaxWidth().keyboardPanelSlot(bottomPanel, keyboardHandledByHost)) {
            if (bottomPanel.isPanelComposed) expressions(Modifier.fillMaxSize()) { bottomPanel.close() }
        }
    }
}

// Consumed once handled: the detail screen's composer leaves and re-enters composition around the media
// viewer, and a request that replayed there would raise the keyboard unasked.
@Stable
class ComposerFocusRequest {
    internal var pending by mutableStateOf(false)

    fun request() {
        pending = true
    }
}

internal fun RichTextState.insertAtSelection(insert: String) {
    if (!selection.collapsed) removeSelectedText()
    addTextAfterSelection(insert)
}

/** False when the text already mentions [odinId]. */
internal fun RichTextState.prefillMention(odinId: OdinId): Boolean {
    val text = annotatedString.text
    if (mentionsIdentity(text, odinId.domainName)) return false
    replaceAll("@${odinId.domainName} $text")
    return true
}

internal fun RichTextState.removeLeading(prefix: String) {
    val text = annotatedString.text
    if (text.startsWith(prefix)) replaceAll(text.removePrefix(prefix))
}

private fun RichTextState.replaceAll(text: String) {
    setText(text)
    selection = TextRange(text.length)
}

private val CommentEmojiPopoverWidth = 360.dp

private val CommentQuickEmojis = listOf("❤️", "🙌", "🔥", "👏", "😢", "😍", "😮", "😂")

private enum class ExpressionTab { Emoji, Stickers }

@Composable
private fun ExpressionTabRow(
    selected: ExpressionTab,
    onSelect: (ExpressionTab) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.Center,
    ) {
        IconButton(onClick = { onSelect(ExpressionTab.Emoji) }) {
            Icon(
                imageVector = if (selected == ExpressionTab.Emoji) Icons.Filled.EmojiEmotions
                else Icons.Outlined.EmojiEmotions,
                contentDescription = stringResource(MR.string.feed_comment_emoji),
                tint = if (selected == ExpressionTab.Emoji) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onSelect(ExpressionTab.Stickers) }) {
            Icon(
                imageVector = if (selected == ExpressionTab.Stickers) HomebaseIcons.StickerFilled
                else HomebaseIcons.StickerOutlined,
                contentDescription = stringResource(MR.string.feed_comment_sticker),
                tint = if (selected == ExpressionTab.Stickers) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
