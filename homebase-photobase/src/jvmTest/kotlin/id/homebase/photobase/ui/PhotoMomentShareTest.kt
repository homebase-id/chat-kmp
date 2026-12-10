package id.homebase.photobase.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.runComposeUiTest
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.chat.conversationlist.RecipientGroupModel
import id.homebase.chat.conversationlist.RecipientModel
import id.homebase.chat.conversationlist.RecipientType
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.core.contacts.ContactUiModel
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.gallery.PhotoMover
import id.homebase.photobase.gallery.galleryItem
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** Share as moment from the selection (UPLOADS.md section 3.8, "Shared from Photos"). */
@OptIn(ExperimentalTestApi::class)
class PhotoMomentShareTest {
    private val day = 20_000
    private val photo = galleryItem().copy(uniqueId = Uuid.random())
    private val video = galleryItem().copy(uniqueId = Uuid.random(), payload = PayloadDescriptor(key = "video_main", contentType = "video/mp4"))
    private val anna = RecipientModel.Contact(ContactUiModel(Uuid.random(), OdinId("anna.test"), "Anna", "A"))

    private class Sent(val recipient: RecipientModel, val description: String, val attachments: List<AttachmentInput>)

    private fun share(enabled: Boolean = true, missing: Set<Uuid> = emptySet(), sent: MutableList<Sent>, downloaded: MutableList<String>, deleted: MutableList<String>) =
        PhotoMomentShare(
            enabled = MutableStateFlow(enabled),
            recipients = { listOf(RecipientGroupModel(RecipientType.Contacts, listOf(anna))) },
            download = { item ->
                if (item.fileId in missing) null else File.createTempFile("moment_src_", ".bin").absolutePath.also { downloaded += it }
            },
            send = { recipient, description, attachments -> sent += Sent(recipient, description, attachments) },
            deleteFile = { deleted += it },
        )

    @Test
    fun theSelectionGoesAsOneShareEachItemWithItsPhotosIdAsItsSourceHash() = runBlocking {
        val (sent, downloaded, deleted) = Triple(mutableListOf<Sent>(), mutableListOf<String>(), mutableListOf<String>())

        assertTrue(share(sent = sent, downloaded = downloaded, deleted = deleted).share(anna, "Kyoto", listOf(photo, video)))

        val one = sent.single()
        assertEquals(anna, one.recipient)
        assertEquals("Kyoto", one.description)
        assertEquals(listOf(photo.uniqueId, video.uniqueId), one.attachments.map { it.sourceHash })
        assertEquals(listOf("image/jpeg", "video/mp4"), one.attachments.map { it.contentType })
        assertEquals(downloaded, one.attachments.map { it.filePath })
        assertEquals(downloaded, deleted, "the originals read from the drive go once sent")
    }

    @Test
    fun anItemWhoseOriginalIsGoneSendsNothing() = runBlocking {
        val (sent, downloaded, deleted) = Triple(mutableListOf<Sent>(), mutableListOf<String>(), mutableListOf<String>())

        assertFalse(share(missing = setOf(video.fileId), sent = sent, downloaded = downloaded, deleted = deleted).share(anna, "", listOf(photo, video)))

        assertTrue(sent.isEmpty())
        assertEquals(downloaded, deleted)
    }

    private fun viewModel(share: PhotoMomentShare) = PhotoGalleryViewModel(
        source = { _, _ -> mapOf(day to listOf(photo, video)) },
        mover = PhotoMover(NoServer, filesOf = { emptyList() }, binned = { emptyList() }, sync = {}),
        libraryDays = flowOf(LibraryDays(intArrayOf(day), intArrayOf(2))),
        reading = Dispatchers.Unconfined,
        momentShare = share,
    )

    private fun PhotoGalleryViewModel.pickBoth() = runBlocking {
        onAction(PhotoGalleryUiAction.Showing(day, day))
        withTimeout(5_000) { uiState.first { it.loaded[day]?.size == 2 } }
        onAction(PhotoGalleryUiAction.ToggleSelected(photo.fileId))
        onAction(PhotoGalleryUiAction.ToggleSelected(video.fileId))
    }

    @Test
    fun withTheFlagOffTheActionDoesNothing() {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val sent = mutableListOf<Sent>()
        val viewModel = viewModel(share(enabled = false, sent = sent, downloaded = mutableListOf(), deleted = mutableListOf()))
        viewModel.pickBoth()

        viewModel.onAction(PhotoGalleryUiAction.ShareAsMoment)

        assertFalse(viewModel.canShareAsMoment.value)
        assertNull(viewModel.uiState.value.momentShare)
    }

    @Test
    fun aChatThenADescriptionSharesThePickedPhotosAndClearsTheSelection() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        val sent = mutableListOf<Sent>()
        val viewModel = viewModel(share(sent = sent, downloaded = mutableListOf(), deleted = mutableListOf()))
        viewModel.pickBoth()

        viewModel.onAction(PhotoGalleryUiAction.ShareAsMoment)
        assertEquals(listOf(photo, video), viewModel.uiState.value.momentShare?.items)
        viewModel.onAction(PhotoGalleryUiAction.ChooseMomentChat(anna))
        viewModel.onAction(PhotoGalleryUiAction.ShareMoment("Kyoto"))

        withTimeout(5_000) { viewModel.events.first { it is PhotoGalleryEvent.MomentShared } }
        assertEquals(listOf(photo.uniqueId, video.uniqueId), sent.single().attachments.map { it.sourceHash })
        assertNull(viewModel.uiState.value.momentShare)
        assertTrue(viewModel.uiState.value.selected.isEmpty())
    }

    @Test
    fun theToolbarOffersShareAsMomentInItsMenuOnlyWhenAsked() = runComposeUiTest {
        val asked = mutableListOf<Unit>()
        var offered by mutableStateOf(false)
        setContent {
            SelectionToolbar(
                PhotoGallery.Library, enabled = true, picked = PickedPhotos(held = true), onAction = {}, onConfirm = {}, onAddToAlbum = {},
                onShareAsMoment = { asked += Unit }.takeIf { offered },
            )
        }
        onNodeWithContentDescription("More options").assertDoesNotExist()

        offered = true
        onNodeWithContentDescription("More options").performClick()
        onNodeWithText("Share as moment").performClick()
        assertEquals(1, asked.size)
    }

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()
}
