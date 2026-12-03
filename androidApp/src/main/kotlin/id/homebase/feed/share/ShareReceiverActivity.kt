package id.homebase.feed.share

import id.homebase.core.settings.sendQuality
import id.homebase.core.settings.SendQualityApp
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import id.homebase.api.util.safeFileName
import id.homebase.resources.MR
import id.homebase.resources.cd_send_to
import id.homebase.resources.contact_share_prompt_add
import id.homebase.resources.contact_share_prompt_body
import id.homebase.resources.contact_share_prompt_skip
import id.homebase.resources.contact_share_prompt_title
import org.jetbrains.compose.resources.stringResource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import co.touchlab.kermit.Logger
import com.mohamedrejeb.richeditor.model.RichTextState
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.auth.OwnerSessionRepository
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.safeDeleteRecursively
import id.homebase.api.file.withResolvedFile
import id.homebase.api.youauth.YouAuthFlowManager
import id.homebase.api.youauth.YouAuthState
import id.homebase.chat.contactcard.ContactCardDescriptor
import id.homebase.chat.contactcard.VCardContact
import id.homebase.chat.conversationlist.AttachmentPendingFile
import id.homebase.chat.services.ChatMessageSenderService
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.share.ShareContentProcessor
import id.homebase.core.share.SharedContentDescriptor
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.SharedContentType
import id.homebase.chat.services.content.MessageContent
import id.homebase.chat.services.convo.ConversationStream
import id.homebase.chat.services.convo.contact.ContactService
import id.homebase.chat.widget.MediaAttachmentEditor
import id.homebase.chat.widget.MessageTextFieldForAttachment
import id.homebase.core.auth.AuthConnectionCoordinator
import id.homebase.core.clipboard.platformFileFromPath
import id.homebase.imageeditor.ui.CropEditorUiEvent
import id.homebase.imageeditor.ui.CropEditorViewModel
import id.homebase.imageeditor.ui.CropResultBus
import id.homebase.imageeditor.ui.CropScreen
import id.homebase.imageeditor.ui.DrawEditorUiEvent
import id.homebase.imageeditor.ui.DrawEditorViewModel
import id.homebase.imageeditor.ui.DrawResultBus
import id.homebase.imageeditor.ui.DrawScreen
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.config.filesyncLabeledDrive
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.sync.OptionalDriveActivation
import id.homebase.core.moments.services.MomentCreateFlowState
import id.homebase.core.session.IdentitySessionScope
import id.homebase.core.config.webDropLabeledDrive
import id.homebase.core.ui.screens.webdrop.WebDropShareFlowState
import id.homebase.core.ui.screens.webdrop.model.PickedDropFile
import id.homebase.core.settings.ThemeState
import id.homebase.core.settings.UserPreferences
import id.homebase.core.contactbook.ContactOverrideStore
import id.homebase.core.ui.screens.contactbook.ContactCardImport
import id.homebase.core.ui.screens.contactbook.ContactDraft
import id.homebase.core.ui.screens.contactbook.ContactSaveResult
import id.homebase.core.ui.screens.contactbook.components.ContactEditSheet
import id.homebase.core.ui.screens.contactbook.saveNewContact
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.api.file.contentType
import id.homebase.feed.MainActivity
import id.homebase.feed.R
import io.github.vinceglb.filekit.PlatformFile
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.name
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import java.io.File
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

private const val COLD_TAG = "ShareCold"

/**
 * Activity that handles incoming share intents from other apps.
 * Shows a conversation picker, then sends the shared content to the selected conversation.
 * Runs in the same process as the main app, so it has full access to Koin DI and the database.
 */
@OptIn(ExperimentalUuidApi::class)
class ShareReceiverActivity : ComponentActivity(), KoinComponent {

    private val youAuthFlowManager: YouAuthFlowManager by inject()
    private val conversationStream: ConversationStream by inject()
    private val contactService: ContactService by inject()
    private val ownerSessionRepository: OwnerSessionRepository by inject()
    private val credentialsManager: CredentialsManager by inject()
    private val chatMessageSenderService: ChatMessageSenderService by inject()
    private val fileOperationsProvider: FileOperationsProvider by inject()
    private val userPreferences: UserPreferences by inject()
    private val shareContentProcessor: ShareContentProcessor by inject()
    private val authConnectionCoordinator: AuthConnectionCoordinator by inject()
    private val identitySession: IdentitySessionScope by inject()
    private val optionalDriveActivation: OptionalDriveActivation by inject()
    private val webDropShareFlowState: WebDropShareFlowState by inject()
    private val cropResultBus: CropResultBus by inject()
    private val drawResultBus: DrawResultBus by inject()

    private val contactRepository: ContactRepository by inject()
    private val contactOverrideStore: ContactOverrideStore by inject()

    private var isSending by mutableStateOf(false)
    private var isProcessing by mutableStateOf(false)
    private var screenState by mutableStateOf<ShareScreenState>(ShareScreenState.Picking)
    private var editorAttachments by mutableStateOf<List<AttachmentPendingFile>>(emptyList())
    private var activeImageEdit by mutableStateOf<ActiveImageEdit?>(null)

    /** Non-null when the incoming share parsed as a renderable vCard; drives the card send path. */
    private var sharedContact by mutableStateOf<VCardContact?>(null)
    private var sharedContactDescriptor: ContactCardDescriptor? = null
    private var showContactEditor by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Logger.d(tag = COLD_TAG) { "onCreate: action=${intent.action} type=${intent.type} hasData=${intent.data != null}" }

        // Wait for auth state to finish initializing (handles process-kill restart race)
        lifecycleScope.launch {
            val authState = youAuthFlowManager.authState
                .dropWhile { it is YouAuthState.Initializing }
                .first()
            Logger.d(tag = COLD_TAG) { "onCreate: authState=${authState::class.simpleName}" }
            if (authState !is YouAuthState.Authenticated) {
                Toast.makeText(
                    this@ShareReceiverActivity,
                    getString(R.string.share_auth_required),
                    Toast.LENGTH_LONG
                ).show()
                finish()
                return@launch
            }
            initShareFlow()
        }
    }

    private fun initShareFlow() {
        Logger.d(tag = COLD_TAG) { "initShareFlow: enter, ownerSession=${if (ownerSessionRepository.user.value == null) "null" else "loaded"}" }

        // Force-resolve AuthConnectionCoordinator so its init { authState.collect } block
        // fires. On a cold-start share (process force-killed, then a generic share) nothing
        // else touches this Koin singleton, so OwnerSessionRepository.load() never runs and
        // the picker renders an empty list (ConversationEnricher short-circuits on null
        // ownerSession). `by inject()` is lazy — reading the property here triggers
        // resolution and the same loadProfile / drive bootstrap chain that AppViewModel
        // gets in MainActivity.
        @Suppress("UNUSED_EXPRESSION")
        authConnectionCoordinator
        Logger.d(tag = COLD_TAG) { "initShareFlow: resolved AuthConnectionCoordinator" }

        // Kick the streams ourselves too — defense-in-depth no-op (start() is idempotent),
        // so the picker still loads if Koin wiring around the coordinator changes.
        conversationStream.start()
        contactService.start()
        Logger.d(tag = COLD_TAG) { "initShareFlow: kicked streams (conversationStream + contactService)" }

        // Extract shared content
        val tempDir = File(AppCacheDirs.scratchPath(cacheDir.absolutePath, AppCacheDirs.SHARE_INBOUND))
        val rawContent = SharedContentExtractor.extract(intent, contentResolver, tempDir)
        Logger.d(tag = COLD_TAG) {
            if (rawContent == null) "initShareFlow: extract() returned null"
            else "initShareFlow: extract() files=${rawContent.files.size} hasText=${rawContent.hasText} textLen=${rawContent.text?.length ?: 0}"
        }
        if (rawContent != null && rawContent.failedFileCount > 0) {
            Toast.makeText(this, getString(R.string.share_file_unavailable), Toast.LENGTH_LONG).show()
        }
        if (rawContent == null || rawContent.isEmpty) {
            if (rawContent == null || rawContent.failedFileCount == 0) {
                Toast.makeText(this, getString(R.string.share_nothing_to_share), Toast.LENGTH_SHORT).show()
            }
            finish()
            return
        }

        // A shared contact becomes a contact-card message, not an opaque .vcf attachment. A
        // vCard that won't parse — or that parses to nothing renderable — leaves the descriptor
        // null and falls through to the ordinary file/text paths, so the share is never dropped.
        val contact = ContactShareDetector.detect(intent.type, rawContent)
        val descriptor = contact?.let { ContactCardImport.toDescriptor(it) }
        if (contact != null && descriptor != null) {
            sharedContact = contact
            sharedContactDescriptor = descriptor
        }
        Logger.d(tag = COLD_TAG) { "initShareFlow: contactShare=${sharedContactDescriptor != null}" }
        // The contact card carries everything the vCard held, so the picker previews the name
        // instead of the raw file and must not offer the media editor / "New Moment" path.
        val sharedContent = sharedContact
            ?.let { SharedContent(text = it.displayName) }
            ?: rawContent

        // Check for direct share target (user tapped a conversation shortcut in the share sheet).
        // Try multiple detection mechanisms since Android behavior varies by version:
        // 1. intent.data URI — defensive fallback for any send intent that carries the
        //    homebase-fchat://conversation/{id} URI directly.
        // 2. EXTRA_SHORTCUT_ID (set by ChooserActivity on API 29+) — the primary Direct
        //    Share mechanism; the conversation shortcut no longer launches this activity
        //    itself (it opens MainActivity), so Direct Share relies on this.
        val directShareConvoId = extractDirectShareConversationId()
        Logger.d(tag = COLD_TAG) { "initShareFlow: directShareConvoId=$directShareConvoId" }
        if (directShareConvoId != null) {
            try {
                val conversationId = Uuid.parse(directShareConvoId)
                if (sharedContact != null) {
                    // Falls through to setContent so the "add to your contacts?" prompt can render.
                    sendContactCard(setOf(conversationId))
                } else if (sharedContent.hasFiles) {
                    // Show overlay while converting files, then transition to editor
                    isProcessing = true
                    lifecycleScope.launch {
                        val attachments = withContext(Dispatchers.IO) {
                            convertToAttachmentFiles(sharedContent.files)
                        }
                        val title = resolveConversationTitle(setOf(conversationId))
                        editorAttachments = attachments
                        isProcessing = false
                        screenState = ShareScreenState.Previewing(
                            selectedConversationIds = setOf(conversationId),
                            attachments = attachments,
                            conversationTitle = title,
                        )
                    }
                } else {
                    handOffText(setOf(conversationId), sharedContent)
                    return
                }
            } catch (_: Exception) {
                // Invalid UUID — fall through to picker
            }
        }

        val entry = ShareEntry.of(intent.component)
        val entryDestination = entry.destination
        if (entryDestination != null && entryDestination != ShareDestination.Chat && sharedContact == null) {
            Logger.d(tag = COLD_TAG) { "initShareFlow: entry=$entry skips the picker" }
            when (entryDestination) {
                ShareDestination.Moments -> startNewMoment(sharedContent)
                else -> startApp(entryDestination, sharedContent)
            }
            return
        }

        Logger.d(tag = COLD_TAG) { "initShareFlow: reached setContent (picker path)" }
        setContent {
            val prefState by userPreferences.preferenceState.collectAsStateWithLifecycle()
            val momentsActivatedFlow = remember { optionalDriveActivation.isActivatedFlow(momentsLabeledDrive) }
            val momentsActivated by momentsActivatedFlow
                .collectAsStateWithLifecycle(optionalDriveActivation.isActivated(momentsLabeledDrive))
            val webDropActivatedFlow = remember { optionalDriveActivation.isActivatedFlow(webDropLabeledDrive) }
            val webDropActivated by webDropActivatedFlow
                .collectAsStateWithLifecycle(optionalDriveActivation.isActivated(webDropLabeledDrive))
            val filesyncActivated by rememberActivated(filesyncLabeledDrive)
            val vaultActivated by rememberActivated(vaultLabeledDrive)
            val feedActivated by rememberActivated(feedLabeledDrive)
            val chatOnly = entry == ShareEntry.Chat
            val isDarkTheme = if (prefState.theme == ThemeState.System) isSystemInDarkTheme()
            else prefState.theme == ThemeState.Dark

            // Hoisted unconditionally to satisfy Compose composition rules for ActivityResult launchers
            val fileLauncher = rememberFilePickerLauncher { file ->
                file?.let {
                    editorAttachments = editorAttachments + AttachmentPendingFile.File(
                        Uuid.random(), it
                    )
                }
            }
            val galleryLauncher = rememberFilePickerLauncher(
                type = FileKitType.ImageAndVideo
            ) { file ->
                file?.let {
                    val ct = it.contentType()
                    val pending = if (ct.startsWith("video/")) {
                        AttachmentPendingFile.FileVideo(Uuid.random(), it)
                    } else {
                        AttachmentPendingFile.FileImage(Uuid.random(), it, sourceContentType = ct)
                    }
                    editorAttachments = editorAttachments + pending
                }
            }

            HomebaseTheme(
                darkTheme = isDarkTheme,
                followsSystemTheme = prefState.theme == ThemeState.System,
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                when (val state = screenState) {
                    is ShareScreenState.Picking -> {
                        SharePickerScreen(
                            conversationStream = conversationStream,
                            contactService = contactService,
                            ownerSessionRepository = ownerSessionRepository,
                            credentialsManager = credentialsManager,
                            sharedContent = sharedContent,
                            hasFiles = sharedContent.hasFiles,
                            isSending = isSending,
                            // Moments need media — only offer "New Moment" when the
                            // share carries files and the feature is activated.
                            showNewMomentOption = !chatOnly && sharedContent.hasFiles &&
                                momentsActivated,
                            // Same rule for WebDrop: a drop IS its files.
                            showNewWebDropOption = !chatOnly && sharedContent.hasFiles &&
                                webDropActivated,
                            appTargets = buildList {
                                if (!chatOnly && sharedContact == null) {
                                    if (sharedContent.hasFiles && filesyncActivated) add(ShareDestination.Filesync)
                                    if (sharedContent.hasFiles && vaultActivated) add(ShareDestination.Vault)
                                    if (feedActivated) add(ShareDestination.Feed)
                                }
                            },
                            onTargetSelected = { target ->
                                when (target) {
                                    is ShareTarget.Conversations ->
                                        onConversationsPicked(target.ids, sharedContent)
                                    ShareTarget.NewMoment ->
                                        startNewMoment(sharedContent)
                                    ShareTarget.NewWebDrop ->
                                        startNewWebDrop(sharedContent)
                                    is ShareTarget.App ->
                                        startApp(target.destination, sharedContent)
                                }
                            },
                            onCancel = { finish() },
                        )
                    }

                    is ShareScreenState.Previewing -> {
                        val textFieldState = remember { RichTextState() }
                        var currentPage by remember { mutableStateOf(0) }
                        var captionEmojiPickerOpen by remember { mutableStateOf(false) }

                        if (editorAttachments.isEmpty()) {
                            // User removed all files — go back to picker
                            screenState = ShareScreenState.Picking
                        } else {
                            MediaAttachmentEditor(
                                attachments = editorAttachments,
                                currentPage = currentPage,
                                onPageChanged = { currentPage = it },
                                onSaveFile = null,            // not needed in share flow
                                onAddFile = { fileLauncher.launch() },
                                onAddImage = { galleryLauncher.launch() },
                                onCameraClick = null,         // not available in share flow
                                sendQuality = prefState.sendQuality(SendQualityApp.Chat),
                                onSetSendQuality = { userPreferences.setSendQuality(SendQualityApp.Chat, it) },
                                onRemoveFile = { attachmentId ->
                                    val updated = editorAttachments.filter { it.attachmentId != attachmentId }
                                    editorAttachments = updated
                                    if (currentPage >= updated.size) {
                                        currentPage = maxOf(0, updated.lastIndex)
                                    }
                                },
                                onDismiss = {
                                    editorAttachments = emptyList()
                                    screenState = ShareScreenState.Picking
                                },
                                onCropImage = { attachmentId -> startImageEdit(attachmentId, draw = false) },
                                onDrawImage = { attachmentId -> startImageEdit(attachmentId, draw = true) },
                                pagerTopEndSlot = {
                                    Row(
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(16.dp)
                                            .fillMaxWidth(0.6f)
                                            .clip(RoundedCornerShape(16.dp))
                                            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                            .padding(horizontal = 16.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.ArrowForward,
                                            contentDescription = stringResource(MR.string.cd_send_to, state.conversationTitle),
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = state.conversationTitle,
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                        )
                                    }
                                },
                                collapseSecondaryChrome = captionEmojiPickerOpen,
                                bottomBar = {
                                    MessageTextFieldForAttachment(
                                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                                        state = textFieldState,
                                        onSendMessage = {
                                            sendEditedFiles(
                                                conversationIds = state.selectedConversationIds,
                                                caption = textFieldState.toMarkdown().trimEnd(),
                                                files = editorAttachments,
                                            )
                                        },
                                        onEmojiPickerVisibilityChanged = { captionEmojiPickerOpen = it },
                                    )
                                },
                            )
                        }
                    }

                    is ShareScreenState.ContactSent -> {
                        val contact = sharedContact
                        if (!isProcessing && contact != null) {
                            if (showContactEditor) {
                                ContactEditSheet(
                                    editing = null,
                                    seed = remember(contact) { ContactCardImport.toDraft(contact) },
                                    seedAdditionalPhones = remember(contact) {
                                        sharedContactDescriptor?.let { ContactCardImport.extraPhones(it) }.orEmpty()
                                    },
                                    seedAdditionalEmails = remember(contact) {
                                        sharedContactDescriptor?.let { ContactCardImport.extraEmails(it) }.orEmpty()
                                    },
                                    onSave = { draft, addPhones, addEmails, photo ->
                                        showContactEditor = false
                                        saveSharedContact(
                                            draft,
                                            addPhones,
                                            addEmails,
                                            photo,
                                            state.conversationIds,
                                        )
                                    },
                                    onDismiss = {
                                        showContactEditor = false
                                        finishToConversation(state.conversationIds)
                                    },
                                )
                            } else {
                                AddToContactsPrompt(
                                    displayName = contact.displayName,
                                    onAdd = { showContactEditor = true },
                                    onSkip = { finishToConversation(state.conversationIds) },
                                )
                            }
                        }
                    }

                }

                // Crop/draw editor, mounted over the preview. These screens normally
                // live behind AppNavHost routes; this activity has no NavHost, so we
                // drive their ViewModels directly with the request id and the
                // same result bus the in-app flow uses.
                activeImageEdit?.let { edit ->
                    BackHandler { dismissImageEdit(edit) }
                    when (edit) {
                        is ActiveImageEdit.Crop -> {
                            val vm = remember(edit.requestId) {
                                CropEditorViewModel(edit.requestId, lockedAspect = null, cropResultBus)
                            }
                            CropScreen(
                                viewModel = vm,
                                onEvent = { event ->
                                    when (event) {
                                        is CropEditorUiEvent.CropConfirmed ->
                                            applyImageEdit(edit, event.result.bytes)
                                        CropEditorUiEvent.Cancelled -> dismissImageEdit(edit)
                                    }
                                },
                            )
                        }
                        is ActiveImageEdit.Draw -> {
                            val vm = remember(edit.requestId) {
                                DrawEditorViewModel(edit.requestId, drawResultBus)
                            }
                            DrawScreen(
                                viewModel = vm,
                                onEvent = { event ->
                                    when (event) {
                                        is DrawEditorUiEvent.DrawConfirmed ->
                                            applyImageEdit(edit, event.result.bytes)
                                        DrawEditorUiEvent.Cancelled -> dismissImageEdit(edit)
                                    }
                                },
                            )
                        }
                    }
                }

                // Semi-transparent overlay while processing (file conversion or sending)
                if (isProcessing) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.scrim.copy(alpha = 0.5f))
                            .clickable(onClick = {}),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.inversePrimary,
                        )
                    }
                }
                } // Box
            }
        }
    }

    /**
     * Terminal dispatch for the [ShareTarget.Conversations] branch. Files go
     * through the in-activity preview/caption editor; text-only sends directly.
     */
    private fun onConversationsPicked(conversationIds: Set<Uuid>, content: SharedContent) {
        Logger.d(tag = COLD_TAG) {
            "onConversationsPicked: count=${conversationIds.size} hasFiles=${content.hasFiles}"
        }
        if (sharedContact != null) {
            sendContactCard(conversationIds)
        } else if (content.hasFiles) {
            // Show overlay while converting files
            isProcessing = true
            lifecycleScope.launch {
                val attachments = withContext(Dispatchers.IO) {
                    convertToAttachmentFiles(content.files)
                }
                val title = resolveConversationTitle(conversationIds)
                editorAttachments = attachments
                isProcessing = false
                screenState = ShareScreenState.Previewing(
                    selectedConversationIds = conversationIds,
                    attachments = attachments,
                    conversationTitle = title,
                )
            }
        } else {
            handOffText(conversationIds, content)
        }
    }

    /**
     * Terminal dispatch for the [ShareTarget.NewMoment] branch. Reuses the same
     * `convertToAttachmentFiles` step the chat path uses, seeds the moments
     * composer draft ([MomentCreateFlowState] is identity-scoped, so it is resolved
     * through [IdentitySessionScope] rather than injected as a field), then hands off to
     * `Route.MomentCompose` in the main app. The moments composer is the editor
     * here — trim/crop/description/audience all live there — so there's no
     * in-activity preview step on this path.
     */
    private fun startNewMoment(content: SharedContent) {
        if (!content.hasFiles) {
            finish()
            return
        }
        // The share can outlive the session that started it (logout, or a cold share that
        // races auth), and the draft dies with the scope — so resolve it before the IO step.
        // Resolved off scopeOrNull rather than the getOrNull<T>() extension: that one is inline
        // reified in homebase-common (JVM target 21) and androidApp builds at 11.
        val momentCreateFlowState = identitySession.scopeOrNull?.get<MomentCreateFlowState>()
        if (momentCreateFlowState == null) {
            Toast.makeText(this, getString(R.string.share_auth_required), Toast.LENGTH_LONG).show()
            finish()
            return
        }
        isProcessing = true
        lifecycleScope.launch {
            val attachments = withContext(Dispatchers.IO) {
                convertToAttachmentFiles(content.files)
            }
            momentCreateFlowState.setDraft(
                MomentCreateFlowState.Draft(
                    attachments = attachments,
                    description = content.text ?: "",
                )
            )
            Logger.d(tag = COLD_TAG) { "startNewMoment: seeded draft with ${attachments.size} attachments" }
            // The moments composer owns the temp files now; don't reap share-inbound.
            startActivity(openMomentComposeIntent())
            finish()
        }
    }

    /**
     * Terminal dispatch for the [ShareTarget.NewWebDrop] branch. The shared
     * files are already materialized to real paths, which is exactly what
     * [PickedDropFile] wants - seed [WebDropShareFlowState] (a process-wide
     * Koin singleton the WebDrop view model consumes on init) and hand off to
     * `Route.WebDrop`; the compose sheet opens there with the files picked, and
     * TTL / recipient / terms / theme all live in that sheet.
     */
    private fun startNewWebDrop(content: SharedContent) {
        if (!content.hasFiles) {
            finish()
            return
        }
        webDropShareFlowState.setDraft(
            content.files.map { shared ->
                PickedDropFile(
                    path = shared.path,
                    name = shared.displayName,
                    contentType = shared.mimeType,
                    size = java.io.File(shared.path).length(),
                )
            }
        )
        Logger.d(tag = COLD_TAG) { "startNewWebDrop: seeded draft with ${content.files.size} files" }
        // The WebDrop composer owns the temp files now; don't reap share-inbound.
        startActivity(openWebDropComposeIntent())
        finish()
    }

    /**
     * Terminal dispatch for [ShareTarget.App]. Stages the content where [ShareRouter] reads it,
     * then re-opens [MainActivity] on `homebase-fchat://share-to/<app>`, which routes through it.
     */
    private fun startApp(destination: ShareDestination, content: SharedContent) {
        if (isSending) return
        isSending = true
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    shareContentProcessor.sweepOrphanedShares()
                    shareContentProcessor.writeContent(stageForApp(destination, content))
                }
                startActivity(openShareToIntent(destination))
                finish()
            } catch (e: Exception) {
                Logger.e(tag = "ShareReceiver") { "Failed to hand off share to $destination: ${e.message}" }
                isSending = false
                Toast.makeText(
                    this@ShareReceiverActivity,
                    getString(R.string.share_send_failed, e.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
                // An alias share has no picker behind it to retry from.
                if (ShareEntry.of(intent.component) != ShareEntry.Homebase) finish()
            }
        }
    }

    private fun stageForApp(destination: ShareDestination, content: SharedContent): SharedContentDescriptor {
        val shareId = Uuid.random()
        val names = try {
            content.files.mapIndexed { index, file ->
                val name = "$shareId/$index/${safeFileName(file.displayName)}"
                val target = java.io.File(shareContentProcessor.resolveFilePath(name))
                target.parentFile?.mkdirs()
                java.io.File(file.path).copyTo(target, overwrite = true)
                name
            }
        } catch (e: Exception) {
            shareContentProcessor.discardShare(shareId.toString())
            throw e
        }
        val mimes = content.files.map { it.mimeType }
        return SharedContentDescriptor(
            contentType = if (mimes.isEmpty()) SharedContentType.TEXT else contentTypeOf(mimes),
            text = content.text,
            fileNames = names,
            mimeTypes = mimes,
            destination = destination,
        )
    }

    private fun handOffText(conversationIds: Set<Uuid>, content: SharedContent) {
        if (isSending) return
        isSending = true
        val targets = conversationIds.map { it.toString() }
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    shareContentProcessor.sweepOrphanedShares()
                    shareContentProcessor.writeContent(
                        SharedContentDescriptor(
                            contentType = SharedContentType.TEXT,
                            text = content.text,
                            targetConversationId = targets.first(),
                            targetConversationIds = targets,
                        )
                    )
                }
                startActivity(openConversationIntent(conversationIds.first()))
                finish()
            } catch (e: Exception) {
                Logger.e(tag = "ShareReceiver") { "Failed to hand off text share: ${e.message}" }
                isSending = false
                Toast.makeText(
                    this@ShareReceiverActivity,
                    getString(R.string.share_send_failed, e.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
            }
        }
    }

    /**
     * Sends the parsed vCard as a contact-card message to each picked conversation, then parks on
     * [ShareScreenState.ContactSent] so the user can decide whether to also save it to the app's
     * address book. Navigation to the conversation happens once that prompt is answered.
     */
    private fun sendContactCard(conversationIds: Set<Uuid>) {
        val descriptor = sharedContactDescriptor ?: return
        if (isSending) return
        isSending = true
        isProcessing = true
        screenState = ShareScreenState.ContactSent(conversationIds)

        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    for (conversationId in conversationIds) {
                        chatMessageSenderService.sendNewTypedMessage(
                            messageUniqueId = Uuid.random(),
                            conversationId = conversationId,
                            content = MessageContent.ContactCard(descriptor),
                            previousMessageUniqueId = null,
                        )
                    }
                }
                Toast.makeText(this@ShareReceiverActivity, getString(R.string.share_sent), Toast.LENGTH_SHORT).show()
                isProcessing = false
            } catch (e: Exception) {
                Logger.e(tag = "ShareReceiver") { "Failed to send contact card: ${e.message}" }
                isSending = false
                isProcessing = false
                Toast.makeText(
                    this@ShareReceiverActivity,
                    getString(R.string.share_send_failed, e.message ?: ""),
                    Toast.LENGTH_LONG,
                ).show()
                finish()
            } finally {
                cleanupTempFiles()
            }
        }
    }

    private fun saveSharedContact(
        draft: ContactDraft,
        additionalPhones: List<String>,
        additionalEmails: List<String>,
        photo: PlatformFile?,
        conversationIds: Set<Uuid>,
    ) {
        isProcessing = true
        lifecycleScope.launch {
            // Not saveContactDraft: the organization and the extra phones/emails the sheet collects
            // live only in the override blob, and writing the contact alone drops them silently.
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    saveNewContact(
                        contactOverrideStore,
                        contactRepository,
                        draft,
                        additionalPhones,
                        additionalEmails,
                        photo,
                    )
                }
            }
            val saved = result.getOrNull() as? ContactSaveResult.Success
            if (saved == null) {
                Logger.e(tag = "ShareReceiver") { "Failed to save shared contact: ${result.exceptionOrNull()?.message}" }
                Toast.makeText(
                    this@ShareReceiverActivity,
                    getString(R.string.share_contact_save_failed),
                    Toast.LENGTH_LONG,
                ).show()
            } else if (saved.additionsFailed) {
                Toast.makeText(
                    this@ShareReceiverActivity,
                    getString(R.string.share_contact_save_partial),
                    Toast.LENGTH_LONG,
                ).show()
            }
            finishToConversation(conversationIds)
        }
    }

    private fun finishToConversation(conversationIds: Set<Uuid>) {
        conversationIds.firstOrNull()?.let { startActivity(openConversationIntent(it)) }
        finish()
    }

    private fun cleanupTempFiles() {
        safeDeleteRecursively(
            AppCacheDirs.scratchRoot(cacheDir.absolutePath),
            AppCacheDirs.SHARE_INBOUND,
        )
    }

    /**
     * Builds the Intent that re-opens [MainActivity] on the just-shared-to conversation.
     *
     * The [ShareShortcutPublisher.EXTRA_FROM_SHARE_SHORTCUT] extra is what makes
     * MainActivity.handleIntent() classify this deep link as
     * `OpenConversation.Source.ShareIntent` instead of `Source.NotificationTap`. The
     * ShareIntent source routes through AppNavHost's `selectConversationOnChatList`, which
     * actually opens the conversation; the NotificationTap source resolves via a
     * PendingNotificationTap that needs a messageId a share never has, so without the extra
     * the deep link dead-ends and the conversation never opens. Centralized here so all
     * three send paths (text-only single, text-only multi, edited files) stay in sync.
     */
    internal fun openConversationIntent(conversationId: Uuid): Intent =
        Intent(this, MainActivity::class.java).apply {
            data = "homebase-fchat://conversation/$conversationId".toUri()
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(ShareShortcutPublisher.EXTRA_FROM_SHARE_SHORTCUT, true)
        }

    /**
     * Re-opens [MainActivity] on the moments composer. The draft has already
     * been seeded into [MomentCreateFlowState]; MainActivity.handleIntent reads
     * this `homebase-fchat://moment-compose` deep link and emits the
     * OpenMomentCompose navigation event that AppNavHost routes to
     * `Route.MomentCompose`.
     */
    internal fun openMomentComposeIntent(): Intent =
        Intent(this, MainActivity::class.java).apply {
            data = "homebase-fchat://moment-compose".toUri()
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

    /**
     * Re-opens [MainActivity] on the WebDrop screen. The draft has already been
     * seeded into [WebDropShareFlowState]; MainActivity.handleIntent reads this
     * `homebase-fchat://web-drop-compose` deep link and emits the
     * OpenWebDropCompose navigation event that AppNavHost routes to
     * `Route.WebDrop`.
     */
    internal fun openWebDropComposeIntent(): Intent =
        Intent(this, MainActivity::class.java).apply {
            data = "homebase-fchat://web-drop-compose".toUri()
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

    internal fun openShareToIntent(destination: ShareDestination): Intent =
        Intent(this, MainActivity::class.java).apply {
            data = "homebase-fchat://share-to/${destination.name.lowercase()}".toUri()
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

    @Composable
    private fun rememberActivated(drive: LabeledDrive): State<Boolean> {
        val flow = remember(drive) { optionalDriveActivation.isActivatedFlow(drive) }
        return flow.collectAsStateWithLifecycle(optionalDriveActivation.isActivated(drive))
    }

    private fun contentTypeOf(mimes: List<String>): SharedContentType = when {
        mimes.all { it.startsWith("image/") } -> SharedContentType.IMAGE
        mimes.all { it.startsWith("video/") } -> SharedContentType.VIDEO
        mimes.none { it.startsWith("image/") || it.startsWith("video/") } -> SharedContentType.FILE
        else -> SharedContentType.MIXED
    }

    private fun extractDirectShareConversationId(): String? {
        // Method 1: Check intent data URI (homebase-fchat://conversation/{uuid})
        intent.data?.let { uri ->
            if (uri.scheme == "homebase-fchat" && uri.host == "conversation") {
                uri.lastPathSegment?.let { return it }
            }
        }

        // Method 2: EXTRA_SHORTCUT_ID set by Android's ChooserActivity (API 29+)
        // Format: "share_{uuid}" as defined in ShareShortcutPublisher
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)?.let { shortcutId ->
                return shortcutId.removePrefix("share_")
            }
        }

        return null
    }

    private fun convertToAttachmentFiles(files: List<SharedFile>): List<AttachmentPendingFile> {
        return files.map { sharedFile ->
            val platformFile = PlatformFile(java.io.File(sharedFile.path))
            when {
                sharedFile.mimeType.startsWith("image/") ->
                    AttachmentPendingFile.FileImage(
                        Uuid.random(), platformFile, sourceContentType = sharedFile.mimeType,
                    )
                sharedFile.mimeType.startsWith("video/") ->
                    // Editor renders the poster via Coil's VideoFrameDecoder when bytes
                    // are null; the upload pipeline extracts its own thumbnails from the
                    // file path inside VideoPayloadProcessor. So we don't need to do any
                    // synchronous extraction here — that was the slowest part of opening
                    // the share preview for big videos.
                    AttachmentPendingFile.FileVideo(Uuid.random(), platformFile, thumbnailBytes = null)
                else ->
                    AttachmentPendingFile.File(Uuid.random(), platformFile)
            }
        }
    }

    /**
     * Opens the crop (draw = false) or draw editor over the share preview for the
     * given image attachment: reads the current bytes, seeds the result bus, and
     * flips [activeImageEdit] so the editor screen mounts. Non-image attachments are
     * ignored — the edit tools only apply to images.
     */
    private fun startImageEdit(attachmentId: Uuid, draw: Boolean) {
        val attachment = editorAttachments.firstOrNull { it.attachmentId == attachmentId }
                as? AttachmentPendingFile.FileImage ?: return
        lifecycleScope.launch {
            try {
                val bytes = fileOperationsProvider.readFileBytes(attachment.file.toString())
                val requestId = Uuid.random()
                if (draw) {
                    drawResultBus.postSource(requestId, bytes)
                    activeImageEdit = ActiveImageEdit.Draw(requestId, attachmentId)
                } else {
                    cropResultBus.postSource(requestId, bytes)
                    activeImageEdit = ActiveImageEdit.Crop(requestId, attachmentId)
                }
            } catch (e: Exception) {
                Logger.e(tag = "ShareReceiver") { "Failed to open image editor: ${e.message}" }
            }
        }
    }

    /** Persists the edited bytes back onto the attachment and closes the editor. */
    private fun applyImageEdit(edit: ActiveImageEdit, bytes: ByteArray) {
        lifecycleScope.launch {
            try {
                val tempPath =
                    fileOperationsProvider.writeBytesToTempFile(bytes, "shared_edited_image", ".jpg")
                val newFile = AttachmentPendingFile.FileImage(
                    id = edit.attachmentId,
                    file = platformFileFromPath(tempPath),
                )
                editorAttachments = editorAttachments.map {
                    if (it.attachmentId == edit.attachmentId) newFile else it
                }
            } catch (e: Exception) {
                Logger.e(tag = "ShareReceiver") { "Failed to apply image edit: ${e.message}" }
            } finally {
                dismissImageEdit(edit)
            }
        }
    }

    private fun dismissImageEdit(edit: ActiveImageEdit) {
        when (edit) {
            is ActiveImageEdit.Crop -> cropResultBus.cancel(edit.requestId)
            is ActiveImageEdit.Draw -> drawResultBus.cancel(edit.requestId)
        }
        activeImageEdit = null
    }

    private fun resolveConversationTitle(conversationIds: Set<Uuid>): String {
        val conversations = conversationStream.conversations.value.items
        val names = conversationIds.take(2).mapNotNull { id ->
            conversations.find { it.id == id }?.name
        }
        val remaining = conversationIds.size - names.size.coerceAtMost(2)

        return when {
            names.isEmpty() -> getString(R.string.share_preview_title_single)
            remaining > 0 -> resources.getQuantityString(R.plurals.share_preview_title_others, remaining, names.joinToString(", "), remaining)
            else -> names.joinToString(", ")
        }
    }

    private suspend fun stageSharedFiles(
        conversationIds: Set<Uuid>,
        caption: String,
        attachments: List<AttachmentInput>,
    ): SharedContentDescriptor {
        val shareId = Uuid.random()
        val names = try {
            attachments.mapIndexed { index, attachment ->
                val originalName = safeFileName(attachment.displayName ?: attachment.filePath)
                val name = "$shareId/$index/$originalName"
                val target = java.io.File(shareContentProcessor.resolveFilePath(name))
                target.parentFile?.mkdirs()
                fileOperationsProvider.withResolvedFile(attachment.filePath) { source ->
                    java.io.File(source).copyTo(target, overwrite = true)
                }
                name
            }
        } catch (e: Exception) {
            shareContentProcessor.discardShare(shareId.toString())
            throw e
        }
        val mimes = attachments.map { it.contentType }
        val type = contentTypeOf(mimes)
        val targets = conversationIds.map { it.toString() }
        return SharedContentDescriptor(
            contentType = type,
            text = caption.ifBlank { null },
            fileNames = names,
            mimeTypes = mimes,
            targetConversationId = targets.first(),
            targetConversationIds = targets,
        )
    }

    private fun sendEditedFiles(
        conversationIds: Set<Uuid>,
        caption: String,
        files: List<AttachmentPendingFile>,
    ) {
        Logger.d(tag = COLD_TAG) {
            "sendEditedFiles: convoCount=${conversationIds.size} fileCount=${files.size} captionLen=${caption.length}"
        }
        isProcessing = true

        lifecycleScope.launch {
            try {
                // Build payload on IO (thumbnail generation is the slow part)
                val attachments = withContext(Dispatchers.IO) {
                    files.map { attachment ->
                        when (attachment) {
                            is AttachmentPendingFile.FileImage -> AttachmentInput(
                                filePath = attachment.file.toString(),
                                contentType = attachment.file.contentType()
                                    .takeUnless { it == "application/octet-stream" } ?: "image/jpeg",
                                displayName = attachment.file.name,
                            )
                            is AttachmentPendingFile.FileVideo -> AttachmentInput(
                                filePath = attachment.file.toString(),
                                contentType = attachment.file.contentType()
                                    .takeUnless { it == "application/octet-stream" } ?: "video/mp4",
                                displayName = attachment.file.name,
                            )
                            is AttachmentPendingFile.File -> AttachmentInput(
                                filePath = attachment.file.toString(),
                                contentType = attachment.file.contentType(),
                                displayName = attachment.file.name,
                            )
                            is AttachmentPendingFile.Gallery -> AttachmentInput(
                                filePath = attachment.image.file.toString(),
                                contentType = "image/jpeg",
                                displayName = attachment.image.fileName,
                            )
                            is AttachmentPendingFile.Audio -> AttachmentInput(
                                filePath = attachment.audioFile.toString(),
                                contentType = "audio/m4a",
                                displayName = attachment.audioFile.name,
                                waveformFile = attachment.waveformFile?.toString(),
                                audioLengthSeconds = attachment.lengthSeconds,
                            )
                        }
                    }
                }

                withContext(Dispatchers.IO) {
                    shareContentProcessor.sweepOrphanedShares()
                    shareContentProcessor.writeContent(stageSharedFiles(conversationIds, caption, attachments))
                    cleanupTempFiles()
                }

                val firstId = conversationIds.first()
                Logger.d(tag = COLD_TAG) { "sendEditedFiles: handing off to MainActivity for convo=$firstId then finish()" }
                startActivity(openConversationIntent(firstId))

                finish()
            } catch (e: Exception) {
                Logger.e(tag = "ShareReceiver") { "Failed to prepare send: ${e.message}" }
                isProcessing = false
                Toast.makeText(
                    this@ShareReceiverActivity,
                    "Failed to send: ${e.message}",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    @Composable
    private fun AddToContactsPrompt(
        displayName: String,
        onAdd: () -> Unit,
        onSkip: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onSkip,
            title = { Text(stringResource(MR.string.contact_share_prompt_title)) },
            text = { Text(stringResource(MR.string.contact_share_prompt_body, displayName)) },
            confirmButton = {
                TextButton(onClick = onAdd) {
                    Text(stringResource(MR.string.contact_share_prompt_add))
                }
            },
            dismissButton = {
                TextButton(onClick = onSkip) {
                    Text(stringResource(MR.string.contact_share_prompt_skip))
                }
            },
        )
    }

    private sealed class ActiveImageEdit {
        abstract val requestId: Uuid
        abstract val attachmentId: Uuid

        data class Crop(override val requestId: Uuid, override val attachmentId: Uuid) : ActiveImageEdit()
        data class Draw(override val requestId: Uuid, override val attachmentId: Uuid) : ActiveImageEdit()
    }

    private sealed class ShareScreenState {
        data object Picking : ShareScreenState()
        data class Previewing(
            val selectedConversationIds: Set<Uuid>,
            val attachments: List<AttachmentPendingFile>,
            val conversationTitle: String,
        ) : ShareScreenState()

        /** Contact card sent; asking whether to also save it to the address book. */
        data class ContactSent(val conversationIds: Set<Uuid>) : ShareScreenState()
    }
}

/** A SEND routed to the task whose root is the finished ShareReceiverActivity lands in MainActivity.onNewIntent; hand it back to the picker. */
internal fun forwardShareToReceiver(intent: Intent, context: android.content.Context): Intent? {
    if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return null
    return Intent(intent).setComponent(android.content.ComponentName(context, ShareReceiverActivity::class.java))
}
