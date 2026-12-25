package id.homebase.photobase.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.chat.moments.MomentPicks
import id.homebase.chat.moments.MomentSourceGone
import id.homebase.chat.widget.ViewerAction
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.gallery.galleryItem
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.photobase.gallery.PhotoMover
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** Share as moment's files (UPLOADS.md section 3.8, "Shared from Photos"). */
@OptIn(ExperimentalTestApi::class)
class PhotoMomentFilesTest {
    private val photo = galleryItem().copy(uniqueId = Uuid.random())
    private val video = galleryItem().copy(uniqueId = Uuid.random(), payload = PayloadDescriptor(key = "video_main", contentType = "video/mp4"))

    private fun files(downloaded: MutableList<String>, deleted: MutableList<String>, missing: Set<Uuid> = emptySet(), running: AtomicInteger = AtomicInteger(), most: AtomicInteger = AtomicInteger()) =
        PhotoMomentFiles(
            download = { item ->
                most.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                delay(10)
                running.decrementAndGet()
                if (item.fileId in missing) null else File.createTempFile("moment_src_", ".bin").absolutePath.also { synchronized(downloaded) { downloaded += it } }
            },
            deleteFile = { deleted += it },
        )

    @Test
    fun eachItemIsItsOriginalWithItsPhotosIdAsItsSourceHashAFewAtATime() = runBlocking {
        val (downloaded, deleted) = mutableListOf<String>() to mutableListOf<String>()
        val most = AtomicInteger()
        val items = List(4) { photo.copy(fileId = Uuid.random()) } + video

        val picks = files(downloaded, deleted, most = most).picks(items)
        val attachments = picks.read()

        assertEquals(items.map { it.uniqueId }, attachments.map { it.sourceHash })
        assertEquals("video/mp4", attachments.last().contentType)
        assertEquals(downloaded.toSet(), attachments.mapTo(HashSet()) { it.filePath })
        assertTrue(deleted.isEmpty(), "the files go to the send")
        assertTrue(most.get() in 1..3, "at most three at once, was ${most.get()}")

        picks.afterAttempt(attachments)
        assertEquals(downloaded.toSet(), deleted.toSet(), "a later try downloads them again")
    }

    @Test
    fun aGoneOriginalSendsNothingAndLeavesNoFileBehind() = runBlocking {
        val (downloaded, deleted) = mutableListOf<String>() to mutableListOf<String>()

        assertFailsWith<MomentSourceGone> { files(downloaded, deleted, missing = setOf(video.fileId)).read(listOf(photo, video)) }

        assertEquals(downloaded.toSet(), deleted.toSet())
    }

    @Test
    fun theMomentFollowsTheGallerysOrderWhicheverWayItsSorted() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            val (older, newer) = 20_000 to 20_001
            val days = mapOf(older to List(2) { galleryItem() }, newer to List(2) { galleryItem() })
            var read: List<PhotoGalleryItem> = emptyList()
            val viewModel = PhotoGalleryViewModel(
                source = { _, _ -> days },
                mover = PhotoMover(NoServer, filesOf = { emptyList() }, binned = { emptyList() }, sync = {}),
                libraryDays = flowOf(LibraryDays(intArrayOf(newer, older), intArrayOf(2, 2))),
                reading = Dispatchers.Unconfined,
                momentPicks = { items -> MomentPicks(emptyList()) { read = items; emptyList() } },
            )
            viewModel.onAction(PhotoGalleryUiAction.Showing(newer, older))
            withTimeout(5_000) { viewModel.uiState.first { it.loaded.size == 2 } }
            val shown = days.getValue(newer) + days.getValue(older)
            shown.reversed().forEach { viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(it.fileId)) }

            viewModel.selectionForMoment()!!.read()
            assertEquals(shown, read, "newest first")
            viewModel.onAction(PhotoGalleryUiAction.ToggleSort)
            viewModel.selectionForMoment()!!.read()
            assertEquals(shown.reversed(), read, "oldest first")
            viewModel.itemForMoment(shown[1])!!.read()
            assertEquals(listOf(shown[1]), read, "the viewer's one photo")
        } finally {
            Dispatchers.resetMain()
        }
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

    @Test
    fun theViewerOffersAMomentButtonOnlyWhenAsked() = runComposeUiTest {
        val item = galleryItem()
        val asked = mutableListOf<PhotoGalleryItem>()
        var offered by mutableStateOf(false)
        var actions: List<ViewerAction> = emptyList()
        setContent {
            actions = photoActions(
                item, enabled = true, sharing = null, onShare = null,
                onShareAsMoment = { shared: PhotoGalleryItem -> asked += shared }.takeIf { offered },
                saving = null, onSave = null, onAddToAlbum = {}, onMoveToBin = null, onAddToLibrary = {},
            )
        }
        waitForIdle()
        assertTrue(actions.none { it.label == "Moment" })

        offered = true
        waitForIdle()
        actions.single { it.label == "Moment" }.onClick()
        assertEquals(listOf(item), asked)
    }
}
