package id.homebase.chat.widget

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.FormatIndentIncrease
import androidx.compose.material.icons.automirrored.outlined.FormatListBulleted
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EmojiEmotions
import androidx.compose.material.icons.filled.Keyboard
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.FormatBold
import androidx.compose.material.icons.outlined.FormatItalic
import androidx.compose.material.icons.outlined.FormatListNumbered
import androidx.compose.material.icons.outlined.FormatQuote
import androidx.compose.material.icons.outlined.FormatStrikethrough
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Title
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.runtime.Immutable
import id.homebase.chat.viewonce.ViewOnceIcon
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.ripple
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import id.homebase.resources.cd_view_once_toggle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import co.touchlab.kermit.Logger
import com.mohamedrejeb.richeditor.annotation.ExperimentalRichTextApi
import com.mohamedrejeb.richeditor.model.HeadingStyle
import com.mohamedrejeb.richeditor.model.RichTextState
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditor
import com.mohamedrejeb.richeditor.ui.material3.RichTextEditorDefaults
import id.homebase.api.client.link.LinkPreviewProvider
import id.homebase.chat.conversationlist.RecordingData
import id.homebase.chat.conversationlist.shouldSendComposerMessage
import id.homebase.core.contacts.ContactUiModel
import id.homebase.chat.services.renderer.PayloadRenderer
import id.homebase.chat.services.renderer.LinkPreviewRenderer
import id.homebase.core.audio.rememberRecordAudioPermissionState
import id.homebase.core.haptics.HapticEvent
import id.homebase.core.haptics.rememberHaptics
import id.homebase.core.clipboard.ClipboardImagePasteEffect
import id.homebase.core.clipboard.KeyboardImageReceiver
import id.homebase.core.clipboard.clipboardImageReceiverModifier
import id.homebase.core.clipboard.pasteContextMenuItem
import id.homebase.core.clipboard.pastedText
import id.homebase.core.clipboard.getImageFromClipboard
import id.homebase.core.clipboard.readClipboard
import id.homebase.core.clipboard.readClipboardText
import id.homebase.core.util.isWeb
import id.homebase.core.emoji.EmojiShortcodeEffect
import id.homebase.core.settings.rememberArrowUpEditsLastMessage
import id.homebase.core.settings.rememberEnterSendsMessage
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.core.util.usesComposerPopovers
import id.homebase.core.util.usesPointerUx
import id.homebase.core.util.isMobile
import id.homebase.core.util.keyboardAsState
import id.homebase.core.util.keyboardPanelSlot
import id.homebase.core.util.programmaticBackspace
import id.homebase.core.util.rememberKeyboardPanelState
import id.homebase.core.util.toMessageMarkdown
import id.homebase.core.util.applyBlockEdit
import id.homebase.core.util.codeBlockEdit
import id.homebase.core.util.nextInComposerCycle
import id.homebase.core.util.quoteEdit
import id.homebase.core.util.taskListEdit
import id.homebase.core.widget.ComposerKeyAction
import id.homebase.core.widget.composerKeyHandler
import id.homebase.core.widget.EmojiAutocomplete
import id.homebase.core.widget.EmojiSelection
import id.homebase.core.widget.rememberComposerAutocompleteController
import id.homebase.resources.MR
import id.homebase.resources.cancel
import id.homebase.resources.chat_message_attachment_options
import id.homebase.resources.chat_message_camera
import id.homebase.resources.chat_message_edit_message
import id.homebase.resources.chat_message_emoji
import id.homebase.resources.chat_message_emoji_options
import id.homebase.resources.chat_message_hide_keyboard
import id.homebase.resources.chat_message_microphone
import id.homebase.resources.chat_message_paste
import id.homebase.resources.chat_message_processing
import id.homebase.resources.chat_message_recording_a11y
import id.homebase.resources.chat_markdown_blockquote
import id.homebase.resources.chat_markdown_code_block
import id.homebase.resources.chat_markdown_heading
import id.homebase.resources.chat_markdown_inline_code
import id.homebase.resources.chat_markdown_link
import id.homebase.resources.chat_markdown_link_dialog_cancel
import id.homebase.resources.chat_markdown_link_dialog_edit_title
import id.homebase.resources.chat_markdown_link_dialog_remove
import id.homebase.resources.chat_markdown_link_dialog_save
import id.homebase.api.util.normalizeUrlScheme
import id.homebase.core.util.URL_REGEX
import id.homebase.core.util.LinkAtSelection
import id.homebase.core.util.addLinkReplacingSelection
import id.homebase.core.util.linkAtSelection
import id.homebase.core.util.removeLinkAtSelection
import id.homebase.core.util.updateLinkAtSelection
import id.homebase.core.util.pasteOverSelectionAsync
import id.homebase.core.util.pasteText
import id.homebase.core.util.pasteUrlOverSelection
import id.homebase.core.util.selectedPlainText
import id.homebase.resources.chat_markdown_link_dialog_insert
import id.homebase.resources.chat_markdown_link_dialog_text
import id.homebase.resources.chat_markdown_link_dialog_title
import id.homebase.resources.chat_markdown_link_dialog_url
import id.homebase.resources.chat_markdown_nested_list
import id.homebase.resources.chat_markdown_task_list
import id.homebase.resources.chat_new_message_placeholder
import id.homebase.resources.chat_send_message_button
import id.homebase.resources.next
import id.homebase.resources.collapse
import id.homebase.resources.expand
import id.homebase.resources.slide_to_cancel
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource
import org.koin.compose.koinInject
import kotlin.math.roundToInt

internal const val COMPOSER_EXPAND_TOGGLE_TAG = "composer_expand_toggle"
internal const val ATTACHMENT_CAPTION_FIELD_TAG = "attachment_caption_field"
internal const val ATTACHMENT_EMOJI_BUTTON_TAG = "attachment_emoji_button"
internal const val ATTACHMENT_EMOJI_PICKER_TAG = "attachment_emoji_picker"

private val EMOJI_PANEL_HEIGHT = 300.dp
private const val EMOJI_PANEL_MAX_HEIGHT_FRACTION = 0.45f

// Link previews are auto-detected from typed URLs, so on their own they don't signal intent to send.
private fun hasSendableContent(state: RichTextState, payloadRenderers: List<PayloadRenderer>) =
    state.annotatedString.isNotBlank() || payloadRenderers.any { it !is LinkPreviewRenderer }

// Not !hasSendableContent: a blank line still lets Up move the caret.
private fun isComposerEmpty(state: RichTextState, payloadRenderers: List<PayloadRenderer>) =
    state.annotatedString.isEmpty() && payloadRenderers.isEmpty()

private enum class StandaloneFabAction { Confirm, Send, Attach }

@Composable
fun MessageInputBar(
    modifier: Modifier = Modifier,
    textFieldState: RichTextState,
    recordingData: RecordingData?,
    focusRequester: FocusRequester,
    editExistingMode: Boolean,
    showingEmojiSheet: Boolean,
    isSendingMessage: Boolean = false,
    showActionButtons: Boolean = true,
    onSendStateChanged: ((isSendable: Boolean) -> Unit)? = null,
    onRecordingStateChanged: ((isRecording: Boolean) -> Unit)? = null,
    onEmojiClick: () -> Unit,
    onKeyboardClick: () -> Unit,
    onFocused: () -> Unit,
    onAddAttachmentClick: () -> Unit,
    onCameraClick: () -> Unit,
    onRecordingStarted: () -> Unit,
    onRecordingStopped: () -> Unit,
    onRecordingCancelled: () -> Unit,
    onRecordingHelp: () -> Unit,
    payloadRenderers: List<PayloadRenderer>,
    onPayloadRenderersChange: (List<PayloadRenderer>) -> Unit,
    onSendMessage: (String, List<PayloadRenderer>) -> Unit,
    /** Group members offered by the `@` typeahead. Empty in a 1:1, which leaves the trigger
     *  unregistered so no mention affordance appears there. */
    mentionTargets: List<ContactUiModel> = emptyList(),
    onPasteImage: ((ByteArray) -> Unit)? = null,
    onEditLast: (() -> Boolean)? = null,
    emojiPopoverContent: (@Composable () -> Unit)? = null,
    attachmentActions: ImmutableList<AttachmentAction>? = null,
    onCancelEdit: () -> Unit,
) {
    var showExpanded by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()

    EmojiShortcodeEffect(textFieldState)

    // URL-detector private state. Lives here (not in the parent) because it's an
    // implementation detail of how LinkPreviewRenderer gets produced from typed text:
    //  - cancelledUrls: URLs the user explicitly dismissed; don't auto-refetch.
    val linkPreviewProvider: LinkPreviewProvider = koinInject()
    var cancelledUrls by remember { mutableStateOf<Set<String>>(emptySet()) }
    var lastFetchedUrl by remember { mutableStateOf<String?>(null) }
    var loadingLinkUrl by remember { mutableStateOf<String?>(null) }
    val currentPayloadRenderers by rememberUpdatedState(payloadRenderers)
    val currentOnPayloadRenderersChange by rememberUpdatedState(onPayloadRenderersChange)
    val detectedUrl by remember(textFieldState) {
        derivedStateOf { URL_REGEX.find(textFieldState.annotatedString.text)?.value?.let(::normalizeUrlScheme) }
    }

    // Keyed on the URL, not the text: typing around the link must not cancel an in-flight fetch.
    LaunchedEffect(detectedUrl) {
        val url = detectedUrl
        val withoutLink = { currentPayloadRenderers.filterNot { it is LinkPreviewRenderer } }

        if (url == null) {
            if (currentPayloadRenderers.any { it is LinkPreviewRenderer }) {
                currentOnPayloadRenderersChange(withoutLink())
            }
            cancelledUrls = emptySet()
            lastFetchedUrl = null
            return@LaunchedEffect
        }

        val existingLink = currentPayloadRenderers.filterIsInstance<LinkPreviewRenderer>().firstOrNull()
        if (existingLink != null && existingLink.preview.url != url) {
            currentOnPayloadRenderersChange(withoutLink())
        }
        if (url in cancelledUrls || url == lastFetchedUrl) return@LaunchedEffect

        delay(250)
        loadingLinkUrl = url
        try {
            val preview = linkPreviewProvider.getLinkPreview(url)
            if (preview != null && url !in cancelledUrls) {
                lastFetchedUrl = url
                currentOnPayloadRenderersChange(withoutLink() + LinkPreviewRenderer(preview))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(e) { "Link preview fetch failed" }
        } finally {
            if (loadingLinkUrl == url) loadingLinkUrl = null
        }
    }

    /**
     * Cancel-X button on a staged attachment card. For link previews, also remembers the URL so
     * the URL-detector won't re-stage it on the next keystroke (preserves the original behaviour
     * of `cancelledUrls`).
     */
    fun cancelRenderer(id: String) {
        val att = payloadRenderers.firstOrNull { it.id == id } ?: return
        if (att is LinkPreviewRenderer) {
            cancelledUrls = cancelledUrls + att.preview.url
        }
        onPayloadRenderersChange(payloadRenderers.filterNot { it.id == id })
    }

    fun cancelLoadingLink() {
        val url = loadingLinkUrl ?: return
        cancelledUrls = cancelledUrls + url
        loadingLinkUrl = null
    }

    fun sendMessage() {
        // Gate on the NORMALIZED serialized body — the exact value that gets sent.
        // toMessageMarkdown() strips richeditor's `<br>` empty-paragraph artifacts, so a stray
        // blank line (which serializes to a non-blank `"\n<br>"`) no longer slips past the gate as
        // a blank/`<br>` message (#1104). shouldSendComposerMessage encodes the "link previews
        // alone don't send" policy (user-initiated kinds like location DO).
        val markdown = textFieldState.toMessageMarkdown()
        if (!isSendingMessage && shouldSendComposerMessage(markdown, payloadRenderers)) {
            haptics.perform(HapticEvent.Confirm)
            onSendMessage(markdown, payloadRenderers)
            // Don't clear here — the ViewModel clears after the send is queued,
            // so the text stays in the edit box if the send fails.
        }
    }

    val toggleExpanded = { showExpanded = !showExpanded }
    val onToggleExpand = if (usesPointerUx()) toggleExpanded else null

    Column(
        modifier = modifier,
    ) {
        if (showExpanded) {
            MessageTextFieldExpanded(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    .padding(bottom = 16.dp),
                focusRequester = focusRequester,
                state = textFieldState,
                mentionTargets = mentionTargets,
                payloadRenderers = payloadRenderers,
                onCancelAttachment = ::cancelRenderer,
                loadingLinkUrl = loadingLinkUrl,
                onCancelLoadingLink = ::cancelLoadingLink,
                editExistingMode = editExistingMode,
                onFocused = onFocused,
                onEmojiClick = onEmojiClick,
                onAddAttachmentClick = onAddAttachmentClick,
                onPasteImage = onPasteImage,
                onEditLast = onEditLast,
                sendMessage = {
                    showExpanded = false
                    sendMessage()
                },
                onToggleExpand = onToggleExpand,
                emojiPopoverContent = emojiPopoverContent,
                attachmentActions = attachmentActions,
                onCancelEdit = onCancelEdit
            )
        } else {
            MessageTextFieldCompact(
                modifier = Modifier.fillMaxWidth().then(
                    if (showActionButtons) Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                    else Modifier
                ),
                focusRequester = focusRequester,
                state = textFieldState,
                mentionTargets = mentionTargets,
                editExistingMode = editExistingMode,
                payloadRenderers = payloadRenderers,
                recordingData = recordingData,
                onCancelAttachment = ::cancelRenderer,
                loadingLinkUrl = loadingLinkUrl,
                onCancelLoadingLink = ::cancelLoadingLink,
                showingEmojiSheet = showingEmojiSheet,
                onFocused = onFocused,
                onEmojiClick = onEmojiClick,
                onKeyboardClick = onKeyboardClick,
                onAddAttachmentClick = onAddAttachmentClick,
                onCameraClick = onCameraClick,
                onRecordingStarted = onRecordingStarted,
                onRecordingStopped = onRecordingStopped,
                onRecordingCancelled = onRecordingCancelled,
                onRecordingHelp = onRecordingHelp,
                onPasteImage = onPasteImage,
                onEditLast = onEditLast,
                isSendingMessage = isSendingMessage,
                showActionButtons = showActionButtons,
                onSendStateChanged = onSendStateChanged,
                onRecordingStateChanged = onRecordingStateChanged,
                onSendMessage = { sendMessage() },
                onToggleExpand = onToggleExpand,
                emojiPopoverContent = emojiPopoverContent,
                attachmentActions = attachmentActions,
                onCancelEdit = onCancelEdit
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalRichTextApi::class)
@Composable
fun MessageTextFieldExpanded(
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester,
    state: RichTextState,
    mentionTargets: List<ContactUiModel>,
    editExistingMode: Boolean,
    payloadRenderers: List<PayloadRenderer>,
    onCancelAttachment: (id: String) -> Unit,
    loadingLinkUrl: String? = null,
    onCancelLoadingLink: () -> Unit = {},
    onEmojiClick: () -> Unit,
    onAddAttachmentClick: () -> Unit,
    onPasteImage: ((ByteArray) -> Unit)? = null,
    onEditLast: (() -> Boolean)? = null,
    onFocused: () -> Unit = {},
    sendMessage: () -> Unit,
    onToggleExpand: (() -> Unit)? = null,
    emojiPopoverContent: (@Composable () -> Unit)? = null,
    attachmentActions: ImmutableList<AttachmentAction>? = null,
    onCancelEdit: () -> Unit,
) {
    val enterSendsMessage = rememberEnterSendsMessage()
    val linkDialog = remember { LinkDialogState() }
    val clipboardText = rememberClipboardText()
    val arrowUpEditsLastMessage = rememberArrowUpEditsLastMessage()
    var isFieldFocused by remember { mutableStateOf(false) }
    val autocomplete = rememberComposerAutocompleteController()

    // Web only: a pasted image arrives as a clipboard event on Compose's active clip target,
    // which only resolves to this field's backing input while the field holds focus.
    ClipboardImagePasteEffect(enabled = onPasteImage != null && isFieldFocused) { bytes ->
        onPasteImage?.invoke(bytes)
    }

    Column(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RichTextEditorButtons(
                modifier = Modifier.weight(1f),
                state = state,
                enabled = true,
                linkDialog = linkDialog,
            )
            if (onToggleExpand != null) {
                ComposerExpandToggle(expanded = true, onToggle = onToggleExpand)
            }
        }
        if (editExistingMode) {
            MessageEditMessageInfo(
                focusRequester = focusRequester,
                showingEmojiSheet = false,
                showExtraButtons = false,
                onEmojiClick = onEmojiClick,
                onKeyboardClick = {}
            )
        }
        payloadRenderers.forEach { att ->
            PayloadRendererRow(
                attachment = att,
                onCancel = { onCancelAttachment(att.id) },
            )
        }
        if (loadingLinkUrl != null) {
            LoadingLinkPreviewRow(url = loadingLinkUrl, onCancel = onCancelLoadingLink)
        }
        val pasteModifier = if (onPasteImage != null) {
            clipboardImageReceiverModifier { bytes -> onPasteImage.invoke(bytes) }
        } else {
            Modifier
        }
        Box(modifier = Modifier.fillMaxWidth()) {
            KeyboardImageReceiver(onPasteImage) {
                RichTextEditor(
                    state = state,
                    modifier = Modifier.fillMaxWidth()
                        .then(pasteModifier)
                        .pasteMenuItem(state, onPasteImage)
                        .focusRequester(focusRequester)
                        .onFocusChanged { focusState ->
                            isFieldFocused = focusState.isFocused
                            if (focusState.isFocused) {
                                onFocused()
                            }
                        }
                        .composerKeyHandler(
                            onLink = { linkDialog.open(state) },
                            onFormat = state::applyFormatShortcut,
                            onPasteOverSelection = rememberPasteOverSelection(state),
                            clipboardText = clipboardText,
                            autocomplete = autocomplete,
                            enterSendsMessage = enterSendsMessage,
                            onSend = sendMessage,
                            onNewline = { state.addTextAfterSelection("\n") },
                            onPasteImage = onPasteImage,
                            arrowUpEditsLastMessage = arrowUpEditsLastMessage,
                            isComposerEmpty = { isComposerEmpty(state, payloadRenderers) },
                            onEditLast = onEditLast,
                        ),
                    placeholder = { Text(stringResource(MR.string.chat_new_message_placeholder)) },
                    shape = if (editExistingMode) RoundedCornerShape(
                        bottomStart = 12.dp,
                        bottomEnd = 12.dp
                    ) else RoundedCornerShape(12.dp),
                    minLines = 10,
                    maxLines = 10,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default
                    ),
                    colors = RichTextEditorDefaults.richTextEditorColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                )
            }
            EmojiAutocomplete(
                state = state,
                controller = autocomplete,
                enabled = isFieldFocused && usesPointerUx(),
            )
            MentionAutocomplete(
                state = state,
                controller = autocomplete,
                targets = mentionTargets,
                enabled = isFieldFocused,
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            EmojiToggleButton(
                showingEmojiSheet = false,
                contentDescription = stringResource(MR.string.chat_message_emoji),
                focusRequester = focusRequester,
                popoverContent = emojiPopoverContent,
                onEmojiClick = onEmojiClick,
                onKeyboardClick = {},
            )
            if (!editExistingMode) {
                AttachmentPopoverButton(
                    actions = attachmentActions,
                    alignToEnd = false,
                    onClick = onAddAttachmentClick,
                    onPopoverDismissed = { focusRequester.requestFocus() },
                ) {
                    Icon(
                        imageVector = Icons.Default.Add, contentDescription = stringResource(
                            MR.string.chat_message_attachment_options
                        )
                    )
                }
            }
            Spacer(modifier = Modifier.weight(1f))
            if (editExistingMode) {
                IconButton(
                    onClick = onCancelEdit,
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(MR.string.cancel),
                    )
                }
            }
            if (editExistingMode) {
                IconButton(
                    onClick = { sendMessage() },
                    enabled = hasSendableContent(state, payloadRenderers),
                    colors = IconButtonDefaults.iconButtonColors(
                        containerColor = HomebaseTheme.extendedColors.bubbleSentSurface,
                        contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface,
                    )
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = stringResource(MR.string.chat_send_message_button),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageTextFieldCompact(
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester,
    state: RichTextState,
    mentionTargets: List<ContactUiModel>,
    payloadRenderers: List<PayloadRenderer>,
    recordingData: RecordingData?,
    onCancelAttachment: (id: String) -> Unit,
    loadingLinkUrl: String? = null,
    onCancelLoadingLink: () -> Unit = {},
    editExistingMode: Boolean,
    showingEmojiSheet: Boolean,
    onEmojiClick: () -> Unit,
    onKeyboardClick: () -> Unit,
    onAddAttachmentClick: () -> Unit,
    onCameraClick: () -> Unit,
    onRecordingStarted: () -> Unit,
    onRecordingStopped: () -> Unit,
    onRecordingCancelled: () -> Unit,
    onRecordingHelp: () -> Unit,
    onPasteImage: ((ByteArray) -> Unit)? = null,
    onEditLast: (() -> Boolean)? = null,
    onFocused: () -> Unit = {},
    isSendingMessage: Boolean = false,
    showActionButtons: Boolean = true,
    onSendStateChanged: ((isSendable: Boolean) -> Unit)? = null,
    onRecordingStateChanged: ((isRecording: Boolean) -> Unit)? = null,
    onSendMessage: () -> Unit,
    onToggleExpand: (() -> Unit)? = null,
    emojiPopoverContent: (@Composable () -> Unit)? = null,
    attachmentActions: ImmutableList<AttachmentAction>? = null,
    onCancelEdit: () -> Unit,
) {
    val autocomplete = rememberComposerAutocompleteController()
    val pointerUx = usesPointerUx()
    val showSendButton = hasSendableContent(state, payloadRenderers)
    val showRecordingButton by remember(
        editExistingMode,
        showSendButton
    ) { derivedStateOf { !editExistingMode && !showSendButton } }
    var isMicrophonePressed by remember { mutableStateOf(false) }
    var isRecordingActive by remember { mutableStateOf(false) }
    var recordingByClick by remember { mutableStateOf(false) }
    var clickModeToggled by remember { mutableStateOf<TimeMark?>(null) }
    var recordingSeconds by remember { mutableStateOf(0) }
    var dragOffset by remember { mutableStateOf(0f) }
    val haptics = rememberHaptics()
    val enterSendsMessage = rememberEnterSendsMessage()
    val linkDialog = remember { LinkDialogState() }
    val clipboardText = rememberClipboardText()
    val arrowUpEditsLastMessage = rememberArrowUpEditsLastMessage()
    val density = LocalDensity.current
    val cancelThresholdPx = with(density) { 200.dp.toPx() }
    var isKeyboardFocused by remember { mutableStateOf(false) }

    // See the expanded field: the clip target only resolves while this field has focus.
    ClipboardImagePasteEffect(enabled = onPasteImage != null && isKeyboardFocused) { bytes ->
        onPasteImage?.invoke(bytes)
    }

    LaunchedEffect(showSendButton) {
        onSendStateChanged?.invoke(showSendButton)
    }
    LaunchedEffect(isRecordingActive) {
        onRecordingStateChanged?.invoke(isRecordingActive)
    }
    // Keyed on the whole value: a failure in the same frame as its start must still end the bar.
    LaunchedEffect(recordingData) {
        if (recordingData?.startFailed == true) isRecordingActive = false
    }

    val recordAudioPermissionState = rememberRecordAudioPermissionState(
        onPermissionGranted = {
            Logger.d("Record audio permission granted")
        }
    )

    val micButtonSize by animateDpAsState(
        targetValue = if (showActionButtons) {
            if (isMicrophonePressed) 72.dp else 56.dp
        } else {
            40.dp
        },
        animationSpec = MaterialTheme.motionScheme.fastSpatialSpec(),
        label = "micButtonSize"
    )
    val micButtonColor by animateColorAsState(
        targetValue = when {
            isMicrophonePressed -> MaterialTheme.colorScheme.error
            showActionButtons -> MaterialTheme.colorScheme.surfaceContainerHighest
            // Same hue at zero alpha, so the press fill doesn't pass through translucent black.
            else -> MaterialTheme.colorScheme.error.copy(alpha = 0f)
        },
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "micButtonColor"
    )
    val micIconTint by animateColorAsState(
        targetValue = if (isMicrophonePressed) MaterialTheme.colorScheme.onError
        else MaterialTheme.colorScheme.onSurfaceVariant,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "micIconTint"
    )

    // Counts up while recording is active.
    LaunchedEffect(isRecordingActive) {
        if (isRecordingActive) {
            recordingSeconds = 0
            while (true) {
                delay(1000)
                recordingSeconds++
            }
        }
    }

    val startRecording: (byClick: Boolean) -> Unit = start@{ byClick ->
        if (isRecordingActive) return@start
        if (!recordAudioPermissionState.hasPermission) {
            recordAudioPermissionState.requestPermission()
        } else {
            recordingByClick = byClick
            if (byClick) clickModeToggled = TimeSource.Monotonic.markNow()
            isRecordingActive = true
            onRecordingStarted()
            Logger.d("Recording started")
        }
    }
    // The bar's Send sits where the mic was: the second click of a double-click lands on the other one.
    val justToggled = { clickModeToggled?.let { it.elapsedNow() < 500.milliseconds } == true }
    val endClickRecording: (send: Boolean) -> Unit = end@{ send ->
        if (!isRecordingActive || justToggled()) return@end
        isRecordingActive = false
        clickModeToggled = TimeSource.Monotonic.markNow()
        if (send) onRecordingStopped() else onRecordingCancelled()
        focusRequester.requestFocus()
    }

    // No finger holds a click-started recording, so leaving the conversation must stop the mic.
    // Keyed on the start so a closing pane, which swaps its callbacks for no-ops, can't disarm it.
    DisposableEffect(isRecordingActive) {
        val startedHere = isRecordingActive
        val cancel = onRecordingCancelled
        onDispose { if (startedHere && isRecordingActive) cancel() }
    }

    // Starts recording after a 300 ms hold. Cancelled automatically if the finger
    // is released (isMicrophonePressed → false) before the delay elapses.
    LaunchedEffect(isMicrophonePressed) {
        if (isMicrophonePressed) {
            haptics.perform(HapticEvent.LongPress)
            delay(300)
            startRecording(false)
        }
    }

    Column(
        modifier = modifier
    ) {
        AnimatedVisibility(
            visible = !isRecordingActive,
            enter = signalFadeIn(),
            exit = signalFadeOut(),
        ) {
            Column {
                if (pointerUx) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RichTextEditorButtons(
                            modifier = Modifier.weight(1f),
                            state = state,
                            enabled = isKeyboardFocused,
                            linkDialog = linkDialog,
                        )
                        if (onToggleExpand != null) {
                            ComposerExpandToggle(expanded = false, onToggle = onToggleExpand)
                        }
                    }
                }
                payloadRenderers.forEach { att ->
                    PayloadRendererRow(
                        attachment = att,
                        onCancel = { onCancelAttachment(att.id) },
                    )
                }
                if (loadingLinkUrl != null) {
                    LoadingLinkPreviewRow(url = loadingLinkUrl, onCancel = onCancelLoadingLink)
                }
            }
        }
        if (isRecordingActive && showActionButtons) {
            Spacer(modifier = Modifier.height(16.dp))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom,
        ) {
            // Left area: text field (normal), with the recording bar drawn over it and the mic.
            Box(modifier = Modifier.weight(1f)) {
                Column {
                    if (editExistingMode && showActionButtons) {
                        MessageEditMessageInfo(
                            focusRequester = focusRequester,
                            showingEmojiSheet = showingEmojiSheet,
                            showExtraButtons = true,
                            onEmojiClick = onEmojiClick,
                            onKeyboardClick = onKeyboardClick,
                            emojiPopoverContent = emojiPopoverContent,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val pasteModifier = if (onPasteImage != null) {
                            clipboardImageReceiverModifier { bytes -> onPasteImage.invoke(bytes) }
                        } else {
                            Modifier
                        }
                        Box(modifier = Modifier.weight(1f)) {
                            KeyboardImageReceiver(onPasteImage) {
                                RichTextEditor(
                                    state = state,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .then(pasteModifier)
                                        .pasteMenuItem(state, onPasteImage)
                                        .focusRequester(focusRequester)
                                        .focusProperties { canFocus = !(recordingByClick && isRecordingActive) }
                                        .onFocusChanged { focusState ->
                                            isKeyboardFocused = focusState.isFocused
                                            if (focusState.isFocused) {
                                                onFocused()
                                            }
                                        }
                                        .composerKeyHandler(
                                            onLink = { linkDialog.open(state) },
                                            onFormat = state::applyFormatShortcut,
                                            onPasteOverSelection = rememberPasteOverSelection(state),
                                            clipboardText = clipboardText,
                                            autocomplete = autocomplete,
                                            enterSendsMessage = enterSendsMessage,
                                            onSend = onSendMessage,
                                            onNewline = { state.addTextAfterSelection("\n") },
                                            onPasteImage = onPasteImage,
                                            arrowUpEditsLastMessage = arrowUpEditsLastMessage,
                                            isComposerEmpty = { isComposerEmpty(state, payloadRenderers) },
                                            onEditLast = onEditLast,
                                        ),
                                    placeholder = { Text(stringResource(MR.string.chat_new_message_placeholder)) },
                                    leadingIcon = if (editExistingMode) null else {
                                        {
                                            EmojiToggleButton(
                                                showingEmojiSheet = showingEmojiSheet,
                                                contentDescription = stringResource(MR.string.chat_message_emoji_options),
                                                focusRequester = focusRequester,
                                                popoverContent = emojiPopoverContent,
                                                onEmojiClick = onEmojiClick,
                                                onKeyboardClick = onKeyboardClick,
                                            )
                                        }
                                    },
                                    trailingIcon = if (editExistingMode) null else {
                                        {
                                            Crossfade(
                                                targetState = state.annotatedString.isNotBlank(),
                                                animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
                                            ) { hasText ->
                                                if (hasText) {
                                                    AttachmentPopoverButton(
                                                        actions = attachmentActions,
                                                        alignToEnd = true,
                                                        onClick = onAddAttachmentClick,
                                                        onPopoverDismissed = { focusRequester.requestFocus() },
                                                        modifier = Modifier.testTag("inline_attach_button"),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.Add,
                                                            contentDescription = stringResource(MR.string.chat_message_attachment_options)
                                                        )
                                                    }
                                                } else if (isMobile()) {
                                                    IconButton(
                                                        onClick = onCameraClick,
                                                        modifier = Modifier.testTag("camera_button"),
                                                    ) {
                                                        Icon(
                                                            imageVector = Icons.Default.PhotoCamera,
                                                            contentDescription = stringResource(MR.string.chat_message_camera)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    shape = if (!showActionButtons)
                                        RoundedCornerShape(0.dp)
                                    else if (editExistingMode)
                                        RoundedCornerShape(bottomStart = 12.dp, bottomEnd = 12.dp)
                                    else if (showRecordingButton)
                                        RoundedCornerShape(bottomStart = 12.dp, topStart = 12.dp)
                                    else
                                        RoundedCornerShape(12.dp),
                                    colors = RichTextEditorDefaults.richTextEditorColors(
                                        containerColor = if (!showActionButtons)
                                            Color.Transparent
                                        else
                                            MaterialTheme.colorScheme.surfaceContainerHighest,
                                        focusedIndicatorColor = Color.Transparent,
                                        unfocusedIndicatorColor = Color.Transparent,
                                        disabledIndicatorColor = Color.Transparent,
                                    ),
                                    minLines = 1,
                                    maxLines = if (editExistingMode) 10 else 5,
                                    keyboardOptions = KeyboardOptions(
                                        capitalization = KeyboardCapitalization.Sentences,
                                        imeAction = ImeAction.Default
                                    )
                                )
                            }
                            EmojiAutocomplete(
                                state = state,
                                controller = autocomplete,
                                enabled = isKeyboardFocused && pointerUx,
                            )
                            MentionAutocomplete(
                                state = state,
                                controller = autocomplete,
                                targets = mentionTargets,
                                enabled = isKeyboardFocused,
                            )
                        }
                        if (showRecordingButton) {
                            // Mouse: a click starts recording. Touch: one pointerInput handles the whole
                            // gesture (hold to record, slide left to cancel, release to send); the overlay
                            // is a sibling, so it never cancels that pointer.
                            Box(
                                modifier = Modifier
                                    .size(micButtonSize)
                                    .testTag("mic_button")
                                    .clip(
                                        if (isMicrophonePressed || !showActionButtons) CircleShape
                                        else RoundedCornerShape(
                                            bottomEnd = 12.dp,
                                            topEnd = 12.dp
                                        )
                                    )
                                    .drawBehind { drawRect(micButtonColor) }
                                    .then(
                                        if (pointerUx) Modifier
                                            .focusProperties { canFocus = !isRecordingActive }
                                            .clickable(role = Role.Button) {
                                                if (!justToggled()) startRecording(true)
                                            }
                                        else Modifier
                                    )
                                    .pointerInput(pointerUx) {
                                        if (pointerUx) return@pointerInput
                                        awaitEachGesture {
                                            val down = awaitFirstDown()
                                            down.consume()
                                            isMicrophonePressed = true

                                            // Track pointer until released.
                                            while (true) {
                                                val event = awaitPointerEvent()
                                                val change =
                                                    event.changes.firstOrNull { it.id == down.id }
                                                        ?: break
                                                if (!change.pressed) {
                                                    change.consume()
                                                    break
                                                }
                                                // Update drag offset (finger moving left = negative X delta).
                                                if (isRecordingActive) {
                                                    dragOffset =
                                                        (change.position.x - down.position.x)
                                                            .coerceAtMost(0f)
                                                    if (dragOffset < -cancelThresholdPx) {
                                                        // Threshold crossed – cancel and drain until release.
                                                        isMicrophonePressed = false
                                                        isRecordingActive = false
                                                        dragOffset = 0f
                                                        Logger.d("Recording cancelled")
                                                        onRecordingCancelled()
                                                        while (true) {
                                                            val ev = awaitPointerEvent()
                                                            val ch =
                                                                ev.changes.firstOrNull { it.id == down.id }
                                                                    ?: break
                                                            ch.consume()
                                                            if (!ch.pressed) break
                                                        }
                                                        return@awaitEachGesture
                                                    }
                                                }
                                                change.consume()
                                            }

                                            // Finger released normally.
                                            val wasRecording = isRecordingActive
                                            isMicrophonePressed = false
                                            isRecordingActive = false
                                            dragOffset = 0f

                                            if (!wasRecording) {
                                                Logger.d("Recording help (quick tap)")
                                                onRecordingHelp()
                                            } else {
                                                Logger.d("Recording ended")
                                                onRecordingStopped()
                                            }
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Mic,
                                    contentDescription = stringResource(MR.string.chat_message_microphone),
                                    tint = micIconTint,
                                )
                            }
                        }
                    }
                }

                // Must be instant (no animation): matchParentSize() requires BoxScope,
                // and the overlay must appear immediately to block text field input
                // during the active pointer gesture.
                if (isRecordingActive) {
                    RecordingInProgress(
                        recordingSeconds,
                        { dragOffset },
                        cancelThresholdPx,
                        recordingData?.isProcessing ?: false,
                        clickControls = if (recordingByClick) endClickRecording else null,
                        enterSendsMessage = enterSendsMessage,
                    )
                }
            }

            if (showActionButtons) {
                Spacer(modifier = Modifier.width(8.dp))

                if (isRecordingActive) {
                    Spacer(modifier = Modifier.width(56.dp))
                } else {
                    val standaloneFab = when {
                        editExistingMode -> StandaloneFabAction.Confirm
                        showSendButton -> StandaloneFabAction.Send
                        else -> StandaloneFabAction.Attach
                    }
                    Column {
                        AnimatedVisibility(
                            visible = editExistingMode,
                            enter = signalFadeIn(),
                            exit = signalFadeOut(),
                        ) {
                            Column {
                                IconButton(
                                    onClick = onCancelEdit,
                                    colors = IconButtonDefaults.iconButtonColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        contentColor = MaterialTheme.colorScheme.onSurface,
                                    ),
                                    modifier = Modifier
                                        .padding(bottom = 4.dp)
                                        .testTag("cancel_fab")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = stringResource(MR.string.cancel),
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                            }
                        }
                        val fabClick = if (standaloneFab == StandaloneFabAction.Attach)
                            onAddAttachmentClick else onSendMessage
                        val fabEnabled = when (standaloneFab) {
                            StandaloneFabAction.Attach -> true
                            else -> !isSendingMessage
                        }
                        val fabTestTag = when (standaloneFab) {
                            StandaloneFabAction.Confirm -> "confirm_fab"
                            StandaloneFabAction.Send -> "send_fab"
                            StandaloneFabAction.Attach -> "attachment_fab"
                        }
                        val standaloneToggleIn = signalToggleIn()
                        val standaloneToggleOut = signalToggleOut()
                        IconButton(
                            onClick = fabClick,
                            enabled = fabEnabled,
                            colors = IconButtonDefaults.iconButtonColors(
                                containerColor = HomebaseTheme.extendedColors.bubbleSentSurface,
                                contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface,
                            ),
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .testTag(fabTestTag),
                        ) {
                            AnimatedContent(
                                targetState = standaloneFab,
                                transitionSpec = { standaloneToggleIn togetherWith standaloneToggleOut },
                                label = "standalone_fab_icon_toggle",
                            ) { action ->
                                Icon(
                                    imageVector = when (action) {
                                        StandaloneFabAction.Confirm -> Icons.Filled.Check
                                        StandaloneFabAction.Send -> Icons.AutoMirrored.Filled.Send
                                        StandaloneFabAction.Attach -> Icons.Default.Add
                                    },
                                    contentDescription = when (action) {
                                        StandaloneFabAction.Attach -> stringResource(MR.string.chat_message_attachment_options)
                                        else -> stringResource(MR.string.chat_send_message_button)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoxScope.RecordingInProgress(
    recordingSeconds: Int,
    dragOffset: () -> Float,
    cancelThresholdPx: Float,
    isProcessing: Boolean,
    // Null on touch, which slides to cancel instead.
    clickControls: ((send: Boolean) -> Unit)?,
    enterSendsMessage: Boolean,
) {
    val controlsFocus = remember { FocusRequester() }
    if (clickControls != null) {
        LaunchedEffect(Unit) { controlsFocus.requestFocus() }
    }
    val infiniteTransition = rememberInfiniteTransition(label = "recording")
    val dotAlpha = infiniteTransition.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
        label = "dot"
    )

    val minutes = recordingSeconds / 60
    val secs = recordingSeconds % 60
    val timeText = "${minutes.toString().padStart(2, '0')}:${
        secs.toString().padStart(2, '0')
    }"
    val recordingA11y = stringResource(MR.string.chat_message_recording_a11y, timeText)
    Row(
        modifier = Modifier
            .matchParentSize()
            .testTag("recording_bar")
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .then(
                if (clickControls == null) Modifier
                else Modifier
                    // Keeps clicks and typing away from the text field under the bar.
                    .pointerInput(Unit) {}
                    .semantics { contentDescription = recordingA11y }
                    .focusRequester(controlsFocus)
                    .focusable()
                    .onKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                        when (event.key) {
                            Key.Escape -> clickControls(false)
                            Key.Enter, Key.NumPadEnter ->
                                if (event.isCtrlPressed || event.isMetaPressed ||
                                    event.isShiftPressed != enterSendsMessage
                                ) clickControls(true) else return@onKeyEvent false
                            else -> return@onKeyEvent false
                        }
                        true
                    }
            )
            .padding(start = 16.dp, end = if (clickControls == null) 16.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            modifier = Modifier
                .size(24.dp)
                .graphicsLayer { alpha = dotAlpha.value },
            imageVector = Icons.Default.Mic,
            contentDescription = stringResource(MR.string.chat_message_microphone),
            tint = MaterialTheme.colorScheme.error,
        )
        Spacer(modifier = Modifier.width(8.dp))

        Text(
            text = timeText,
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(modifier = Modifier.weight(1f))
        if (isProcessing) {
            Text(
                text = stringResource(MR.string.chat_message_processing),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else if (clickControls != null) {
            IconButton(
                onClick = { clickControls(false) },
                modifier = Modifier.testTag("recording_cancel"),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(MR.string.cancel),
                )
            }
            BlueBackgroundIconButton(
                onClick = { clickControls(true) },
                imageVector = Icons.AutoMirrored.Filled.Send,
                contentDescription = stringResource(MR.string.chat_send_message_button),
                testTag = "recording_send",
            )
        } else {
            Text(
                text = stringResource(MR.string.slide_to_cancel),
                modifier = Modifier
                    .offset { IntOffset((dragOffset() / 2).roundToInt(), 0) }
                    .graphicsLayer {
                        alpha = (1f + dragOffset() / cancelThresholdPx).coerceIn(0f, 1f)
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
fun BlueBackgroundIconButton(
    onClick: () -> Unit,
    imageVector: ImageVector,
    contentDescription: String?,
    enabled: Boolean = true,
    testTag: String = "",
    modifier: Modifier = Modifier,
) {
    IconButton(
        onClick = onClick,
        enabled = enabled,
        colors = IconButtonDefaults.iconButtonColors(
            containerColor = HomebaseTheme.extendedColors.bubbleSentSurface,
            contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface,
        ),
        modifier = modifier
            .then(if (testTag.isNotEmpty()) Modifier.testTag(testTag) else Modifier)
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = contentDescription
        )
    }
}

@Composable
private fun MessageEditMessageInfo(
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester,
    showExtraButtons: Boolean = false,
    showingEmojiSheet: Boolean,
    onEmojiClick: () -> Unit,
    onKeyboardClick: () -> Unit,
    emojiPopoverContent: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 12.dp, topEnd = 12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .padding(horizontal = 16.dp)
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Default.Edit,
            contentDescription = null,
            Modifier.size(14.dp)
        )
        Text(
            text = stringResource(MR.string.chat_message_edit_message),
            modifier = Modifier.padding(8.dp).weight(1f),
            style = MaterialTheme.typography.labelSmall,
        )
        if (showExtraButtons) {
            EmojiToggleButton(
                showingEmojiSheet = showingEmojiSheet,
                contentDescription = stringResource(MR.string.chat_message_emoji_options),
                focusRequester = focusRequester,
                popoverContent = emojiPopoverContent,
                onEmojiClick = onEmojiClick,
                onKeyboardClick = onKeyboardClick,
            )
        }
    }
}

private val EMOJI_POPOVER_WIDTH = 360.dp

@Composable
private fun EmojiToggleButton(
    showingEmojiSheet: Boolean,
    contentDescription: String,
    focusRequester: FocusRequester,
    popoverContent: (@Composable () -> Unit)?,
    onEmojiClick: () -> Unit,
    onKeyboardClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (showingEmojiSheet || popoverContent == null) {
        IconButton(onClick = if (showingEmojiSheet) onKeyboardClick else onEmojiClick, modifier = modifier) {
            Crossfade(showingEmojiSheet, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) { sheet ->
                Icon(
                    imageVector = if (sheet) Icons.Default.Keyboard else Icons.Default.EmojiEmotions,
                    contentDescription = contentDescription,
                )
            }
        }
    } else {
        var popoverOpen by remember { mutableStateOf(false) }
        val anchor = remember { PopoverAnchor() }
        IconButton(
            onClick = {
                onEmojiClick()
                popoverOpen = !popoverOpen
            },
            modifier = modifier.popoverAnchor(anchor),
        ) {
            Icon(imageVector = Icons.Default.EmojiEmotions, contentDescription = contentDescription)
            ComposerPopover(
                expanded = popoverOpen,
                anchor = anchor,
                // Start-aligned so the card grows over the conversation, not the conversation list.
                alignToEnd = false,
                width = EMOJI_POPOVER_WIDTH,
                onDismissRequest = {
                    popoverOpen = false
                    focusRequester.requestFocus()
                },
                content = popoverContent,
            )
        }
    }
}

const val VIEW_ONCE_TOGGLE_TAG = "viewOnceToggle"
private val VIEW_ONCE_TOGGLE_TARGET = 48.dp

// Outlined circle off, filled squircle on: shape, fill and outline travel together on the motion scheme, as one control.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewOnceCaptionToggle(toggle: ViewOnceToggle) {
    val toggleSize = IconButtonDefaults.extraSmallContainerSize()
    val colors = MaterialTheme.colorScheme
    val motion = MaterialTheme.motionScheme
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(
        when {
            pressed -> 8.dp
            toggle.checked -> 12.dp
            else -> toggleSize.height / 2
        },
        motion.fastSpatialSpec(),
    )
    val container by animateColorAsState(if (toggle.checked) colors.primary else colors.primary.copy(alpha = 0f), motion.defaultEffectsSpec())
    val outline by animateColorAsState(if (toggle.checked) colors.primary.copy(alpha = 0f) else colors.outline, motion.defaultEffectsSpec())
    val glyph by animateColorAsState(if (toggle.checked) colors.onPrimary else colors.onSurfaceVariant, motion.defaultEffectsSpec())
    val shape = RoundedCornerShape(corner)
    Box(
        // minimumInteractiveComponentSize measured 32dp in the editor's trailing slot, so the target is sized explicitly.
        modifier = Modifier
            .size(VIEW_ONCE_TOGGLE_TARGET)
            .testTag(VIEW_ONCE_TOGGLE_TAG)
            .toggleable(
                value = toggle.checked,
                interactionSource = interaction,
                indication = ripple(bounded = false, radius = toggleSize.height / 2),
                role = Role.Switch,
                onValueChange = { toggle.onToggle() },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(toggleSize).background(container, shape).border(1.dp, outline, shape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = ViewOnceIcon,
                contentDescription = stringResource(MR.string.cd_view_once_toggle),
                tint = glyph,
                modifier = Modifier.size(IconButtonDefaults.extraSmallIconSize),
            )
        }
    }
}

@Immutable
class ViewOnceToggle(val checked: Boolean, val onToggle: () -> Unit)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalComposeUiApi::class)
@Composable
fun MessageTextFieldForAttachment(
    modifier: Modifier = Modifier,
    state: RichTextState,
    onSendMessage: () -> Unit,
    // Mirror the chat composer: the rich-text formatting toolbar is desktop/web-only.
    // On mobile (Android/iOS) the caption editor hides it. Injectable so both branches
    // are unit-testable without a device.
    showFormattingToolbar: Boolean = usesPointerUx(),
    emojiPopover: Boolean = usesComposerPopovers(),
    onEmojiPickerVisibilityChanged: (Boolean) -> Unit = {},
    onPasteImage: ((ByteArray) -> Unit)? = null,
    // Injectable so a test can paste without the OS clipboard, which headless CI lacks.
    clipboardImage: () -> ByteArray? = ::getImageFromClipboard,
    // Non-null puts the view-once toggle inside the caption field; null when the attachment can't be view once.
    viewOnceToggle: ViewOnceToggle? = null,
    // Chat-list capture has no chat yet: Next moves on to the recipient picker, so no emoji and no Send.
    nextInsteadOfSend: Boolean = false,
    // Non-null: the send is running and Send shows a spinner described by this; when it ends, Send can be pressed again.
    busyDescription: String? = null,
) {
    val enterSendsMessage = rememberEnterSendsMessage()
    val linkDialog = remember { LinkDialogState() }
    val clipboardText = rememberClipboardText()
    val busy = busyDescription != null
    var hasSent by remember(busy) { mutableStateOf(false) }
    val autocomplete = rememberComposerAutocompleteController()
    val isKeyboardVisible by keyboardAsState()
    val keyboardController = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val captionFocusRequester = remember { FocusRequester() }

    // The media pager is the only weighted child of MediaAttachmentEditor's Column, so it
    // absorbs every dp this panel takes; cap against the viewport (the StickerMessage idiom)
    // so a flat 300dp doesn't measure it to 0 on a landscape phone.
    val viewportHeightPx = LocalWindowInfo.current.containerSize.height
    val panelHeight = with(LocalDensity.current) {
        if (viewportHeightPx > 0)
            minOf(EMOJI_PANEL_HEIGHT, viewportHeightPx.toDp() * EMOJI_PANEL_MAX_HEIGHT_FRACTION)
        else EMOJI_PANEL_HEIGHT
    }
    // keyboardHandledByHost: MediaAttachmentEditor already wraps bottomBar() in a
    // WindowInsets.ime padding, so the keyboard-to-panel handoff snaps instead of
    // double-animating against that padding's own shrink.
    val emojiPanel = rememberKeyboardPanelState(fallbackHeight = panelHeight)

    // forKeyboard: the keyboard is about to rise and cover the same reserved height, so keep
    // reserving it instead of shrinking the panel out from under the rising keyboard.
    fun setEmojiPicker(visible: Boolean, forKeyboard: Boolean = false) {
        if (emojiPanel.isOpen == visible) return
        when {
            visible -> emojiPanel.open()
            forKeyboard -> emojiPanel.closeForKeyboard()
            else -> emojiPanel.close()
        }
        onEmojiPickerVisibilityChanged(visible)
    }

    // Only where a hardware keyboard is a given: on mobile this would raise the IME
    // over the very media the caption describes.
    LaunchedEffect(Unit) {
        if (usesPointerUx()) captionFocusRequester.requestFocus()
    }

    @Suppress("DEPRECATION") BackHandler(emojiPanel.isOpen) { setEmojiPicker(false) }

    EmojiShortcodeEffect(state)

    Column(modifier = modifier) {
        if (showFormattingToolbar) {
            RichTextEditorButtons(
                modifier = Modifier.fillMaxWidth().testTag("attachment_formatting_toolbar"),
                state = state,
                enabled = true,
                linkDialog = linkDialog,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(modifier = Modifier.weight(1f)) {
                RichTextEditor(
                    state = state,
                    modifier = Modifier.fillMaxWidth().testTag(ATTACHMENT_CAPTION_FIELD_TAG)
                        .pasteMenuItem(state, onPasteImage)
                        .focusRequester(captionFocusRequester)
                        // Tapping into the caption closes the panel; the keyboard reclaims the space.
                        .onFocusChanged { if (it.isFocused) setEmojiPicker(false, forKeyboard = true) }
                        .composerKeyHandler(
                            onLink = { linkDialog.open(state) },
                            onFormat = state::applyFormatShortcut,
                            onPasteOverSelection = rememberPasteOverSelection(state),
                            clipboardText = clipboardText,
                            autocomplete = autocomplete,
                            enterSendsMessage = enterSendsMessage,
                            onSend = {
                                if (!hasSent && !busy) {
                                    hasSent = !nextInsteadOfSend
                                    onSendMessage()
                                }
                            },
                            onNewline = { state.addTextAfterSelection("\n") },
                            onPasteImage = onPasteImage,
                            clipboardImage = clipboardImage,
                        ),
                    placeholder = {
                        Text(stringResource(MR.string.chat_new_message_placeholder))
                    },
                    trailingIcon = viewOnceToggle?.let { toggle -> { ViewOnceCaptionToggle(toggle) } },
                    leadingIcon = if (nextInsteadOfSend) null else {
                        {
                        EmojiToggleButton(
                            showingEmojiSheet = false,
                            contentDescription = stringResource(MR.string.chat_message_emoji_options),
                            focusRequester = captionFocusRequester,
                            popoverContent = if (emojiPopover) {
                                {
                                    EmojiSelection(
                                        modifier = Modifier.fillMaxSize().padding(top = 8.dp, start = 16.dp, end = 16.dp)
                                            .testTag(ATTACHMENT_EMOJI_PICKER_TAG),
                                        messageInputMode = true,
                                        searchFirst = true,
                                        onBackSpace = { state.programmaticBackspace() },
                                        onEmojiSelected = { state.addTextAfterSelection(it) },
                                    )
                                }
                            } else {
                                null
                            },
                            onEmojiClick = {
                                when {
                                    emojiPopover -> Unit
                                    emojiPanel.isOpen -> setEmojiPicker(false)
                                    else -> {
                                        keyboardController?.hide()
                                        focusManager.clearFocus()
                                        setEmojiPicker(true)
                                    }
                                }
                            },
                            onKeyboardClick = {},
                            modifier = Modifier.testTag(ATTACHMENT_EMOJI_BUTTON_TAG),
                        )
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = RichTextEditorDefaults.richTextEditorColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        disabledIndicatorColor = Color.Transparent,
                    ),
                    minLines = 1,
                    maxLines = 3,
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Default
                    )
                )
                EmojiAutocomplete(
                    state = state,
                    controller = autocomplete,
                    enabled = usesPointerUx(),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            val sendButtonColors = IconButtonDefaults.iconButtonColors(
                containerColor = HomebaseTheme.extendedColors.bubbleSentSurface,
                contentColor = HomebaseTheme.extendedColors.bubbleSentOnSurface,
            )
            Crossfade(isKeyboardVisible, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec()) { keyboardUp ->
                if (!keyboardUp) {
                    SendChordTooltip(
                        enabled = true,
                        enterSendsMessage = enterSendsMessage,
                    ) {
                        IconButton(
                            onClick = { hasSent = !nextInsteadOfSend; onSendMessage() },
                            enabled = !hasSent && !busy,
                            colors = sendButtonColors,
                        ) {
                            if (busyDescription != null) CircularProgressIndicator(
                                modifier = Modifier.size(24.dp).semantics { contentDescription = busyDescription },
                                strokeWidth = 2.dp,
                                color = LocalContentColor.current,
                            ) else Icon(
                                imageVector = if (nextInsteadOfSend) Icons.AutoMirrored.Filled.ArrowForward
                                else Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(
                                    if (nextInsteadOfSend) MR.string.next else MR.string.chat_send_message_button
                                ),
                            )
                        }
                    }
                } else {
                    IconButton(
                        onClick = { keyboardController?.hide() },
                        colors = sendButtonColors,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check, contentDescription = stringResource(
                                MR.string.chat_message_hide_keyboard
                            )
                        )
                    }
                }
            }
        }
        // Emoji only, no sticker/GIF tabs: a caption is text, and a sticker isn't.
        if (emojiPanel.isPanelComposed) {
            EmojiSelection(
                modifier = Modifier.fillMaxWidth()
                    .keyboardPanelSlot(emojiPanel, keyboardHandledByHost = true)
                    .testTag(ATTACHMENT_EMOJI_PICKER_TAG),
                messageInputMode = true,
                onBackSpace = { state.programmaticBackspace() },
                onEmojiSelected = { state.addTextAfterSelection(it) },
            )
        }
    }
}

@Composable
private fun ComposerExpandToggle(expanded: Boolean, onToggle: () -> Unit) {
    IconButton(
        onClick = onToggle,
        modifier = Modifier.testTag(COMPOSER_EXPAND_TOGGLE_TAG),
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = MaterialTheme.colorScheme.onBackground,
        ),
    ) {
        Icon(
            imageVector = if (expanded) Icons.Default.CloseFullscreen else Icons.Default.OpenInFull,
            contentDescription = if (expanded) stringResource(MR.string.collapse)
            else stringResource(MR.string.expand),
        )
    }
}

@Composable
private fun rememberPasteOverSelection(state: RichTextState): (() -> String?) -> Boolean {
    val scope = rememberCoroutineScope()
    return remember(state, scope) {
        { syncText ->
            when {
                state.selection.collapsed -> false
                isWeb() -> {
                    scope.launch { state.pasteOverSelectionAsync(::readClipboardText) }
                    true
                }
                else -> state.pasteUrlOverSelection(syncText())
            }
        }
    }
}

@Suppress("DEPRECATION")
@Composable
private fun rememberClipboardText(): () -> String? {
    val manager = LocalClipboardManager.current
    return remember(manager) { { manager.getText()?.text } }
}

@OptIn(ExperimentalRichTextApi::class)
@Composable
fun RichTextEditorButtons(
    modifier: Modifier = Modifier,
    state: RichTextState,
    enabled: Boolean,
    linkDialog: LinkDialogState = remember { LinkDialogState() },
) {
    // Localized a11y labels for the new authoring affordances. Resolved here
    // (outside the LazyRow item lambdas) so the Konsist no-literal-Text gate is
    // satisfied and the labels survive into TalkBack/VoiceOver.
    val headingLabel = stringResource(MR.string.chat_markdown_heading)
    val blockquoteLabel = stringResource(MR.string.chat_markdown_blockquote)
    val inlineCodeLabel = stringResource(MR.string.chat_markdown_inline_code)
    val codeBlockLabel = stringResource(MR.string.chat_markdown_code_block)
    val linkLabel = stringResource(MR.string.chat_markdown_link)
    val taskListLabel = stringResource(MR.string.chat_markdown_task_list)
    val nestedListLabel = stringResource(MR.string.chat_markdown_nested_list)

    val dividerColor = MaterialTheme.colorScheme.outlineVariant

    LazyRow(verticalAlignment = Alignment.CenterVertically, modifier = modifier) {
        item {
            RichTextStyleButton(
                onClick = {
                    state.toggleBold()
                },
                enabled = enabled,
                isSelected = state.currentSpanStyle.fontWeight == FontWeight.Bold,
                icon = Icons.Outlined.FormatBold
            )
        }

        item {
            RichTextStyleButton(
                onClick = {
                    state.toggleItalic()
                },
                enabled = enabled,
                isSelected = state.currentSpanStyle.fontStyle == FontStyle.Italic,
                icon = Icons.Outlined.FormatItalic
            )
        }

        // Underline intentionally dropped: it has no CommonMark representation,
        // so toMarkdown() would silently lose it and it would not round-trip to
        // other Homebase clients (which speak markdown on the wire) nor render in
        // the mikepenz CommonMark renderer.

        item {
            RichTextStyleButton(
                onClick = {
                    state.toggleStrike()
                },
                enabled = enabled,
                isSelected = state.currentSpanStyle.textDecoration?.contains(
                    TextDecoration.LineThrough
                ) == true,
                icon = Icons.Outlined.FormatStrikethrough,
            )
        }

        // Inline code (re-enabled). Styled by the renderer as a monospace chip.
        item {
            RichTextStyleButton(
                onClick = { state.toggleCodeSpan() },
                enabled = enabled,
                isSelected = state.isCodeSpan,
                icon = Icons.Outlined.Code,
                contentDescription = inlineCodeLabel,
            )
        }

        // Insert a link via dialog (text + URL).
        item {
            RichTextStyleButton(
                onClick = { linkDialog.open(state) },
                enabled = enabled,
                isSelected = state.isLink,
                icon = Icons.Outlined.AddLink,
                contentDescription = linkLabel,
            )
        }

        item {
            Box(
                Modifier.height(24.dp).width(1.dp).background(dividerColor)
            )
        }

        // richeditor rc14 keeps heading typography internal, so the composer H1-H3 cannot be mapped to MarkdownRenderer's bubbleHeading scale (1.5x/1.3x/1.15x).
        // Heading: cycle Normal -> H1 -> H2 -> H3 -> Normal (ATX prefix).
        item {
            RichTextStyleButton(
                onClick = {
                    state.setHeadingStyle(state.currentHeadingStyle.nextInComposerCycle())
                },
                enabled = enabled,
                isSelected = state.currentHeadingStyle != HeadingStyle.Normal,
                icon = Icons.Outlined.Title,
                contentDescription = headingLabel,
            )
        }

        item {
            RichTextStyleButton(
                onClick = { state.applyBlockEdit(state.quoteEdit()) },
                enabled = enabled,
                icon = Icons.Outlined.FormatQuote,
                contentDescription = blockquoteLabel,
            )
        }

        item {
            RichTextStyleButton(
                onClick = { state.applyBlockEdit(state.taskListEdit()) },
                enabled = enabled,
                icon = Icons.Outlined.Checklist,
                contentDescription = taskListLabel,
            )
        }

        item {
            RichTextStyleButton(
                onClick = { state.applyBlockEdit(state.codeBlockEdit()) },
                enabled = enabled,
                icon = Icons.Outlined.Terminal,
                contentDescription = codeBlockLabel,
            )
        }

        item {
            Box(
                Modifier.height(24.dp).width(1.dp).background(dividerColor)
            )
        }

        item {
            RichTextStyleButton(
                onClick = { state.toggleUnorderedList() },
                isSelected = state.isUnorderedList,
                enabled = enabled,
                icon = Icons.AutoMirrored.Outlined.FormatListBulleted,
            )
        }

        item {
            RichTextStyleButton(
                onClick = { state.toggleOrderedList() },
                isSelected = state.isOrderedList,
                enabled = enabled,
                icon = Icons.Outlined.FormatListNumbered,
            )
        }

        // Nested list: increase the indent level of the current list item. Only
        // meaningful while the cursor sits inside a list.
        item {
            RichTextStyleButton(
                onClick = { state.increaseListLevel() },
                enabled = enabled && state.isList,
                icon = Icons.AutoMirrored.Outlined.FormatIndentIncrease,
                contentDescription = nestedListLabel,
            )
        }
    }

    if (linkDialog.visible) {
        val existing = linkDialog.existing
        MarkdownLinkDialog(
            initialText = existing?.text ?: linkDialog.selectedText,
            initialUrl = existing?.url.orEmpty(),
            isEdit = existing != null,
            onDismiss = linkDialog::close,
            onConfirm = { text, url ->
                if (existing != null) {
                    if (url.isNotBlank()) state.updateLinkAtSelection(url)
                } else if (text.isNotBlank() && url.isNotBlank()) {
                    state.addLinkReplacingSelection(text = text, url = url)
                }
                linkDialog.close()
            },
            onRemove = {
                state.removeLinkAtSelection()
                linkDialog.close()
            },
        )
    }
}

class LinkDialogState {
    var visible by mutableStateOf(false)
        private set

    var existing: LinkAtSelection? = null
        private set
    var selectedText: String = ""
        private set

    fun open(state: RichTextState) {
        existing = state.linkAtSelection()
        selectedText = state.selectedPlainText()
        visible = true
    }

    fun close() {
        visible = false
    }
}

internal const val LINK_DIALOG_SAVE_TAG = "link_dialog_save"
internal const val LINK_DIALOG_REMOVE_TAG = "link_dialog_remove"

/**
 * Small dialog to insert a markdown link as `[text](url)`. The editor's
 * [RichTextState.addLink] handles the actual insertion; this only collects the
 * two fields. All labels come from string resources so the Konsist no-literal
 * gate is satisfied and the dialog is localizable.
 */
@Composable
private fun MarkdownLinkDialog(
    initialText: String,
    initialUrl: String,
    isEdit: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (text: String, url: String) -> Unit,
    onRemove: () -> Unit,
) {
    var text by remember { mutableStateOf(initialText) }
    var url by remember { mutableStateOf(initialUrl) }
    val removeLabel = stringResource(MR.string.chat_markdown_link_dialog_remove)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    if (isEdit) MR.string.chat_markdown_link_dialog_edit_title
                    else MR.string.chat_markdown_link_dialog_title
                )
            )
        },
        text = {
            Column {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(MR.string.chat_markdown_link_dialog_text)) },
                    singleLine = true,
                    readOnly = isEdit,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    label = { Text(stringResource(MR.string.chat_markdown_link_dialog_url)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(text, url) },
                modifier = Modifier.testTag(LINK_DIALOG_SAVE_TAG),
            ) {
                Text(
                    stringResource(
                        if (isEdit) MR.string.chat_markdown_link_dialog_save
                        else MR.string.chat_markdown_link_dialog_insert
                    )
                )
            }
        },
        dismissButton = {
            Row {
                if (isEdit) {
                    TextButton(
                        onClick = onRemove,
                        modifier = Modifier.testTag(LINK_DIALOG_REMOVE_TAG),
                    ) {
                        Text(removeLabel)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(MR.string.chat_markdown_link_dialog_cancel))
                }
            }
        },
    )
}

@Composable
private fun Modifier.pasteMenuItem(state: RichTextState, onPasteImage: ((ByteArray) -> Unit)?): Modifier {
    val scope = rememberCoroutineScope()
    val label = stringResource(MR.string.chat_message_paste)
    if (onPasteImage == null) return this
    return pasteContextMenuItem(label) {
        scope.launch {
            val clipboard = readClipboard()
            clipboard.image?.let(onPasteImage)
            pastedText(clipboard.image, clipboard.text)?.let(state::pasteText)
        }
    }
}

private fun RichTextState.toggleBold() = toggleSpanStyle(SpanStyle(fontWeight = FontWeight.Bold))

private fun RichTextState.toggleItalic() = toggleSpanStyle(SpanStyle(fontStyle = FontStyle.Italic))

private fun RichTextState.toggleStrike() = toggleSpanStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))

internal fun RichTextState.applyFormatShortcut(action: ComposerKeyAction): Boolean {
    when (action) {
        ComposerKeyAction.Bold -> toggleBold()
        ComposerKeyAction.Italic -> toggleItalic()
        ComposerKeyAction.InlineCode -> toggleCodeSpan()
        ComposerKeyAction.Strike -> toggleStrike()
        ComposerKeyAction.BulletList -> toggleUnorderedList()
        ComposerKeyAction.NumberedList -> toggleOrderedList()
        ComposerKeyAction.Redo -> return history.redo()
        else -> return false
    }
    return true
}
