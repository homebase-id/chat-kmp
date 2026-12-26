package id.homebase.photobase.ui

import id.homebase.api.client.FailureKind
import id.homebase.api.client.NetworkException
import id.homebase.api.image.MediaQuality
import id.homebase.api.sync.FirstSync
import id.homebase.core.photobase.PhotobaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.Base64Bytes
import id.homebase.api.sync.DriveState
import id.homebase.chat.conversationlist.FullScreenOverlay
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoGalleryItem
import id.homebase.photobase.gallery.PhotoGallerySource
import id.homebase.photobase.gallery.PhotoMover
import id.homebase.photobase.gallery.PhotoMoveResult
import id.homebase.photobase.gallery.PhotoMoveServer
import id.homebase.photobase.gallery.PhotoGallery
import id.homebase.photobase.gallery.PhotoAlbumSource
import id.homebase.photobase.RecordGoneException
import id.homebase.photobase.gallery.PhotoAlbum
import id.homebase.photobase.gallery.PhotoShelf
import id.homebase.photobase.gallery.StatusMove
import id.homebase.photobase.gallery.galleryTestFile
import id.homebase.photobase.gallery.addedAt
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.FileVersionTag
import id.homebase.api.client.drives.files.PerFileResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.time.Clock
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import id.homebase.core.util.AlbumSaveResult
import androidx.lifecycle.ViewModelStore
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope

class PhotoGalleryViewModelTest {
    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private fun item(capturedAtMs: Long, contentType: String = "image/jpeg") = PhotoGalleryItem(
        fileId = Uuid.random(),
        driveId = Uuid.random(),
        capturedAtMs = capturedAtMs,
        keyHeader = KeyHeader.newRandom16(),
        payload = PayloadDescriptor(key = "photo_main", contentType = contentType, descriptorContent = DescriptorContentV1(kind = DescriptorContentV1.Kind.IMAGE, name = "IMG.jpg", original = 1).encode()),
    )

    /** A library of [days] (newest first) with [perDay] photos each, read the way the store reads it. */
    private inner class Library(days: IntRange, perDay: Int) {
        val photos = days.reversed().associateWith { day -> List(perDay) { item(day * DAY_MS + (perDay - it)) } }.toMutableMap()
        val asked = mutableListOf<IntRange>()
        var failure: Exception? = null
        var failOn: IntRange? = null
        var gate: CompletableDeferred<Unit>? = null
        val counts = MutableStateFlow<LibraryDays?>(null)
        val touched = MutableSharedFlow<Map<Int, List<HomebaseFile>>?>(extraBufferCapacity = 8)

        fun publish() {
            val days = photos.keys.sortedDescending()
            counts.value = LibraryDays(days.toIntArray(), days.map { photos.getValue(it).size }.toIntArray())
        }

        val source = PhotoGallerySource { from, to ->
            asked += from..to
            failure?.let { throw it }
            if (failOn == from..to) throw IllegalStateException("database busy")
            val snapshot = photos.toMap()
            gate?.await()
            snapshot.filterKeys { it in from..to }.filterValues { it.isNotEmpty() }
        }
    }

    private fun TestScope.viewModel(
        library: Library,
        driveState: MutableStateFlow<DriveState?> = MutableStateFlow(DriveState.Completed()),
        mover: PhotoMover = noMover(),
        gallery: PhotoGallery = PhotoGallery.Library,
    ): Pair<PhotoGalleryViewModel, Job> {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        library.publish()
        val viewModel = PhotoGalleryViewModel(
            library.source,
            mover,
            gallery = gallery,
            driveState = driveState,
            libraryDays = library.counts.filterNotNull(),
            touchedDays = library.touched,
            reading = StandardTestDispatcher(testScheduler),
        )
        return viewModel to shown(viewModel)
    }

    // What PhotoGalleryScreen collects while it's shown.
    private fun TestScope.shown(viewModel: PhotoGalleryViewModel): Job = launch {
        launch { viewModel.library.collect { } }
        viewModel.albumName.collect { }
    }.also { advanceUntilIdle() }

    @Test
    fun theFirstSyncsEndIsHeardOnceTheDaysAreCountedAgainAndAFailureIsTriedAgain() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val firstSync = MutableStateFlow<FirstSync>(FirstSync.Running)
        val counting = CompletableDeferred<Unit>()
        var again = 0
        val viewModel = PhotoGalleryViewModel(
            Library(1..1, perDay = 0).source, noMover(), firstSync = firstSync, syncAgain = { again++ }, recount = { counting.await() },
        )
        advanceUntilIdle()
        assertEquals(FirstSync.Running, viewModel.uiState.value.firstSync)

        firstSync.value = FirstSync.Failed(FailureKind.Network)
        advanceUntilIdle()
        assertEquals(firstSync.value, viewModel.uiState.value.firstSync)
        viewModel.onAction(PhotoGalleryUiAction.SyncAgain)
        assertEquals(1, again)

        firstSync.value = FirstSync.Running
        advanceUntilIdle()
        firstSync.value = FirstSync.Ended
        advanceUntilIdle()
        assertEquals(FirstSync.Running, viewModel.uiState.value.firstSync, "the photos it brought aren't counted yet")
        counting.complete(Unit)
        advanceUntilIdle()
        assertEquals(FirstSync.Ended, viewModel.uiState.value.firstSync)
    }

    @Test
    fun theDaysOnScreenAndAMarginAroundThemAreRead() = runTest {
        val library = Library(1..100, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        assertEquals(listOf(92..100), library.asked, "the top is read as soon as the days are counted, where the gallery opens")
        library.asked.clear()

        // 80 photos either side is 8 more days each way.
        viewModel.onAction(PhotoGalleryUiAction.Showing(60, 58))
        advanceUntilIdle()

        assertEquals(listOf(50..68), library.asked)
        assertEquals((50..68).toSet() + (92..100), viewModel.uiState.value.loaded.keys)
        assertEquals(library.photos.getValue(60), viewModel.uiState.value.loaded.getValue(60))
        screen.cancel()
    }

    @Test
    fun scrollingOnReadsOnlyTheDaysNotHeldYet() = runTest {
        val library = Library(1..100, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        viewModel.onAction(PhotoGalleryUiAction.Showing(60, 58))
        advanceUntilIdle()

        viewModel.onAction(PhotoGalleryUiAction.Showing(57, 55))
        advanceUntilIdle()

        assertEquals(listOf(92..100, 50..68, 47..49), library.asked)
        screen.cancel()
    }

    @Test
    fun aWindowWithHeldDaysInTheMiddleReadsTheRunsEitherSideOnly() = runTest {
        val library = Library(1..100, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        viewModel.onAction(PhotoGalleryUiAction.Showing(50, 50))
        advanceUntilIdle()

        viewModel.onAction(PhotoGalleryUiAction.Showing(70, 30))
        advanceUntilIdle()

        assertEquals(listOf(59..78, 22..41), library.asked.takeLast(2), "days 42..58 are held and aren't read again")
        screen.cancel()
    }

    @Test
    fun aPhotoReplacedOnAHeldDayIsReadAgainThoughItsCountStayed() = runTest {
        val library = Library(1..10, perDay = 3)
        val (viewModel, screen) = viewModel(library)
        library.asked.clear()

        val replacement = item(9 * DAY_MS + 99)
        library.photos[9] = listOf(replacement) + library.photos.getValue(9).drop(1)
        library.touched.emit(mapOf(9 to emptyList(), 42 to emptyList()))
        advanceUntilIdle()

        assertEquals(listOf(9..9), library.asked, "only the held day touched")
        assertEquals(replacement, viewModel.uiState.value.loaded.getValue(9).first())
        screen.cancel()
    }

    @Test
    fun aCountThatChangesWhileItsDayIsBeingReadReadsItAgain() = runTest {
        val library = Library(1..10, perDay = 3)
        val gate = CompletableDeferred<Unit>()
        library.gate = gate
        val (viewModel, screen) = viewModel(library)

        // The top read is waiting on the database when a photo lands on day 10.
        library.photos[10] = listOf(item(10 * DAY_MS + 99)) + library.photos.getValue(10)
        library.publish()
        library.touched.emit(mapOf(10 to emptyList()))
        advanceUntilIdle()
        library.gate = null
        gate.complete(Unit)
        advanceUntilIdle()

        assertEquals(4, viewModel.uiState.value.loaded.getValue(10).size, "the read that began before the change isn't the last word")
        screen.cancel()
    }

    @Test
    fun aDayWithMoreThanAThousandPhotosIsKeptWhileItsShown() = runTest {
        val library = Library(1..1, perDay = 1_200)
        val (viewModel, screen) = viewModel(library)

        assertEquals(1_200, viewModel.uiState.value.loaded.getValue(1).size)
        screen.cancel()
    }

    @Test
    fun aFailedRunDoesntStopTheNextOne() = runTest {
        val library = Library(1..100, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        viewModel.onAction(PhotoGalleryUiAction.Showing(50, 50))
        advanceUntilIdle()
        library.failOn = 59..78

        viewModel.onAction(PhotoGalleryUiAction.Showing(70, 30))
        advanceUntilIdle()

        assertTrue(22 in viewModel.uiState.value.loaded, "the older run is read though the newer one failed")
        assertFalse(70 in viewModel.uiState.value.loaded)
        screen.cancel()
    }

    @Test
    fun aPhotoThatMovedDayIsHeldOnlyOnTheDayItWasReadOn() = runTest {
        val library = Library(1..10, perDay = 2)
        val (viewModel, screen) = viewModel(library)
        val moved = library.photos.getValue(5).first()

        // Its day changed (a new time zone, an edited date); day 5's count is topped up by another.
        library.photos[5] = listOf(item(5 * DAY_MS + 7)) + library.photos.getValue(5).drop(1)
        library.photos[6] = library.photos.getValue(6) + moved
        library.touched.emit(mapOf(6 to emptyList()))
        advanceUntilIdle()

        val holding = viewModel.uiState.value.loaded.filterValues { items -> items.any { it.fileId == moved.fileId } }.keys
        assertEquals(setOf(6), holding, "held twice, it would be two pages with one key in the viewer")
        screen.cancel()
    }

    @Test
    fun aFailedCountSaysSoAndRetryCountsAgain() = runTest {
        var recounts = 0
        val failed = MutableStateFlow(true)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = PhotoGalleryViewModel({ _, _ -> emptyMap() }, noMover(), countFailed = failed, recount = { recounts++ }, reading = StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.countFailed)

        viewModel.onAction(PhotoGalleryUiAction.Retry)
        advanceUntilIdle()
        assertEquals(1, recounts)
    }

    @Test
    fun aBigDayTakesInArrivingPhotosWithoutBeingReadAgain() = runTest {
        val library = Library(1..1, perDay = 200)
        val (viewModel, screen) = viewModel(library)
        library.asked.clear()

        val arrived = id.homebase.photobase.gallery.galleryTestFile(DAY_MS + 500)
        library.touched.emit(mapOf(1 to listOf(arrived)))
        advanceUntilIdle()

        assertEquals(emptyList(), library.asked, "a backup adds to today every few seconds")
        val day = viewModel.uiState.value.loaded.getValue(1)
        assertEquals(201, day.size)
        assertEquals(arrived.fileId, day.first().fileId, "in its place, newest first")
        screen.cancel()
    }

    @Test
    fun recentlyAddedPutsAnArrivingPhotoFirstByWhenItWasAddedHoweverOldItIs() = runTest {
        val library = Library(1..1, perDay = 200)
        val (viewModel, screen) = viewModel(library, gallery = PhotoGallery.RecentlyAdded)
        val now = Clock.System.now().toEpochMilliseconds()
        val dropped = galleryTestFile(0).addedAt(now)

        library.touched.emit(mapOf(1 to listOf(dropped)))
        advanceUntilIdle()

        assertEquals(dropped.fileId, viewModel.uiState.value.loaded.getValue(1).first().fileId, "taken long ago, added just now")
        screen.cancel()
    }

    @Test
    fun aFileThatArrivesTwiceIsHeldOnceAsItsLastVersion() = runTest {
        val library = Library(1..1, perDay = 200)
        val (viewModel, screen) = viewModel(library)
        val first = id.homebase.photobase.gallery.galleryTestFile(DAY_MS + 500)
        val second = id.homebase.photobase.gallery.galleryTestFile(DAY_MS + 600, fileId = first.fileId)

        library.touched.emit(mapOf(1 to listOf(first, second)))
        advanceUntilIdle()

        val held = viewModel.uiState.value.loaded.getValue(1).filter { it.fileId == first.fileId }
        assertEquals(listOf(DAY_MS + 600), held.map { it.capturedAtMs }, "two pages with one key would crash the viewer")
        screen.cancel()
    }

    @Test
    fun aFullCountReadsSmallHeldDaysAgainButNotABigOneThatStillHoldsItsCount() = runTest {
        val library = Library(1..2, perDay = 160)
        library.photos[1] = library.photos.getValue(1).take(3)
        val (viewModel, screen) = viewModel(library)
        library.asked.clear()

        library.touched.emit(null)
        advanceUntilIdle()

        assertEquals(listOf(1..1), library.asked, "every reconnect would parse the big day in full again")
        screen.cancel()
    }

    @Test
    fun aFailedReadIsTriedAgainOnRefreshNotOnATimer() = runTest {
        val library = Library(1..10, perDay = 3)
        library.failure = IllegalStateException("database busy")
        val (viewModel, screen) = viewModel(library)
        val asked = library.asked.size

        library.failure = null
        advanceTimeBy(60_000)
        runCurrent()
        assertEquals(asked, library.asked.size, "nothing polls")

        viewModel.onAction(PhotoGalleryUiAction.Refresh)
        advanceUntilIdle()
        assertTrue(10 in viewModel.uiState.value.loaded)
        screen.cancel()
    }

    @Test
    fun theOpenPhotosDayIsNeverLetGo() = runTest {
        val library = Library(1..400, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        val open = library.photos.getValue(400).first()
        viewModel.onAction(PhotoGalleryUiAction.Open(open))
        for (start in 20..380 step 20) {
            viewModel.onAction(PhotoGalleryUiAction.Showing(400 - start, 400 - start - 2))
            advanceUntilIdle()
        }

        assertTrue(400 in viewModel.uiState.value.loaded, "letting it go would close the viewer on the photo it shows")
        screen.cancel()
    }

    @Test
    fun oldestFirstReadsTheOldestDaysTheScreenShows() = runTest {
        val library = Library(1..100, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        viewModel.onAction(PhotoGalleryUiAction.ToggleSort)
        // Oldest first, the screen's first and last days come the other way round.
        viewModel.onAction(PhotoGalleryUiAction.Showing(1, 1))
        advanceUntilIdle()

        assertEquals(listOf(92..100, 1..9), library.asked)
        screen.cancel()
    }

    @Test
    fun itHoldsAThousandPhotosAndLetsTheFarthestDaysGo() = runTest {
        val library = Library(1..400, perDay = 10)
        val (viewModel, screen) = viewModel(library)
        for (start in 0..380 step 20) {
            viewModel.onAction(PhotoGalleryUiAction.Showing(400 - start, 400 - start - 2))
            advanceUntilIdle()
        }

        val held = viewModel.uiState.value.loaded
        assertTrue(held.values.sumOf { it.size } <= 1_000)
        assertTrue(400 - 381 in held, "where the screen is now stays")
        assertFalse(400 in held, "the first days read, farthest away, went")
        screen.cancel()
    }

    @Test
    fun aDayWhoseCountChangesIsReadAgainAndKeepsItsPhotosUntilThen() = runTest {
        val library = Library(1..10, perDay = 3)
        val (viewModel, screen) = viewModel(library)
        viewModel.onAction(PhotoGalleryUiAction.Showing(10, 8))
        advanceUntilIdle()
        library.asked.clear()

        val arrived = item(9 * DAY_MS + 50)
        library.photos[9] = listOf(arrived) + library.photos.getValue(9)
        library.failure = IllegalStateException("database busy")
        // As the index does: a recount publishes the counts and touches the day.
        library.publish()
        library.touched.emit(mapOf(9 to emptyList()))
        runCurrent()
        assertEquals(3, viewModel.uiState.value.loaded.getValue(9).size, "an open photo on that day mustn't vanish while it's read")

        // The next change reads it again; nothing polls.
        library.failure = null
        library.touched.emit(mapOf(9 to emptyList()))
        advanceUntilIdle()
        assertEquals(listOf(9..9, 9..9), library.asked, "only the day that changed, again after the failure")
        assertEquals(arrived, viewModel.uiState.value.loaded.getValue(9).first())
        screen.cancel()
    }

    @Test
    fun aDayThatEmptiedGoes() = runTest {
        val library = Library(1..10, perDay = 3)
        val (viewModel, screen) = viewModel(library)
        viewModel.onAction(PhotoGalleryUiAction.Showing(10, 8))
        advanceUntilIdle()

        library.photos.remove(10)
        library.publish()
        advanceUntilIdle()

        assertFalse(10 in viewModel.uiState.value.loaded)
        screen.cancel()
    }

    @Test
    fun aFailedReadLeavesThePlaceholdersAndTheNextScrollAsksAgain() = runTest {
        val library = Library(1..10, perDay = 3)
        library.failure = IllegalStateException("database closed")
        val (viewModel, screen) = viewModel(library)
        assertEquals(emptyMap(), viewModel.uiState.value.loaded)

        library.failure = null
        viewModel.onAction(PhotoGalleryUiAction.Showing(10, 9))
        advanceUntilIdle()
        assertTrue(10 in viewModel.uiState.value.loaded)
        screen.cancel()
    }

    @Test
    fun itSaysItsSyncingWithTheCountAndOnlyAfterASyncedRoundIsAnEmptyGridEmpty() = runTest {
        val drive = MutableStateFlow<DriveState?>(null)
        val (viewModel, screen) = viewModel(Library(IntRange.EMPTY, perDay = 0), drive)
        assertFalse(viewModel.uiState.value.librarySynced, "Not mounted yet: an empty grid must not read as nothing backed up yet")

        drive.value = DriveState.Synchronizing(1_200)
        advanceUntilIdle()
        assertEquals(1_200, viewModel.uiState.value.syncedSoFar)

        drive.value = DriveState.Completed(1_200)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isSyncing)
        assertTrue(viewModel.uiState.value.librarySynced)
        screen.cancel()
    }

    @Test
    fun theLibrarysDaysAreCountedFromOpeningAndStopFiveSecondsAfterTheScreenLeaves() = runTest {
        var collections = 0
        val days = flow { collections++; emit(LibraryDays(intArrayOf(20), intArrayOf(3))); awaitCancellation() }
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = PhotoGalleryViewModel({ _, _ -> emptyMap() }, noMover(), libraryDays = days, reading = StandardTestDispatcher(testScheduler))
        runCurrent()
        assertEquals(1, collections, "counting starts when the gallery opens, not a frame later")
        assertEquals(3, viewModel.library.value?.photos)

        val watching = launch { viewModel.library.collect { } }
        runCurrent()
        watching.cancel()
        advanceTimeBy(4_000)
        val shown = launch { viewModel.library.collect { } }
        runCurrent()
        assertEquals(1, collections, "back within 5 s: still counted")

        shown.cancel()
        advanceTimeBy(5_001)
        launch { viewModel.library.collect { } }.also { runCurrent() }.cancel()
        assertEquals(2, collections, "a gallery left under another screen stopped; coming back counts again")
    }

    @Test
    fun onlyRefreshAsksTheDriveToSync() = runTest {
        var syncs = 0
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = PhotoGalleryViewModel({ _, _ -> emptyMap() }, noMover(), refresh = { syncs++ }, reading = StandardTestDispatcher(testScheduler))
        advanceUntilIdle()
        assertEquals(0, syncs)

        viewModel.onAction(PhotoGalleryUiAction.Refresh)
        assertEquals(1, syncs)
    }

    @Test
    fun openingAPhotoUsesTheMediaViewerKeyedByFileId() = runTest {
        val photo = item(1)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val viewModel = PhotoGalleryViewModel({ _, _ -> emptyMap() }, noMover(), reading = StandardTestDispatcher(testScheduler))

        viewModel.onAction(PhotoGalleryUiAction.Open(photo))
        assertEquals(photo.fileId, viewModel.uiState.value.openedFileId)

        val viewer = assertIs<FullScreenOverlay.ViewMessageData>(photo.toViewer())
        assertEquals(photo.fileId, viewer.messageId)
        assertEquals(photo.fileId, viewer.fileId)
        assertEquals(photo.payload.key, viewer.selectedPayloadKey)
        assertEquals("", viewer.title, "a photo is titled by its day and time, not its file name")
        assertEquals(photo.capturedAtMs, viewer.userDate.toEpochMilliseconds())

        viewModel.onAction(PhotoGalleryUiAction.CloseViewer)
        assertNull(viewModel.uiState.value.openedFileId)
    }

    @Test
    fun anUntouchedOriginalVideoPlaysItsCopy() {
        val video = item(1, contentType = "video/quicktime")
        val withCopy = video.copy(playableCopy = video.payload.copy(key = "vcp_0000", contentType = "video/mp4"))

        assertEquals("vcp_0000", assertIs<FullScreenOverlay.VideoPlayerData>(withCopy.toViewer()).payloadKey)
    }

    @Test
    fun aVideoOpensInTheVideoPlayer() {
        val video = item(1, contentType = "video/mp4")

        assertEquals(video.payload.key, assertIs<FullScreenOverlay.VideoPlayerData>(video.toViewer()).payloadKey)
    }

    @Test
    fun aVideoDecryptsWithItsPayloadIvNotTheFiles() {
        val payloadIv = KeyHeader.newRandom16().iv
        val video = item(1, contentType = "video/mp4").let { it.copy(payload = it.payload.copy(iv = Base64Bytes(payloadIv))) }

        val keyHeader = assertIs<FullScreenOverlay.VideoPlayerData>(video.toViewer()).keyHeader

        assertContentEquals(payloadIv, keyHeader.iv)
        assertSame(video.keyHeader.aesKey, keyHeader.aesKey)
    }

    /** Answers every write with [failure] thrown, or as done; [status] is where each photo it moved is now. */
    private class Server : PhotoMoveServer {
        val moved = mutableListOf<Pair<ArchivalStatus, List<Uuid>>>()
        val status = mutableMapOf<Uuid, ArchivalStatus>()
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun setArchivalStatus(status: ArchivalStatus, files: List<FileVersionTag>): List<PerFileResult> {
            failure?.let { throw it }
            gate?.await()
            moved += status to files.map { it.fileId }
            files.forEach { this.status[it.fileId] = status }
            return files.map { PerFileResult(it.fileId) }
        }

        override suspend fun softDelete(files: List<FileVersionTag>) = files.map { PerFileResult(it.fileId) }

        val hearts = mutableMapOf<Uuid, Boolean>()
        val tagged = mutableMapOf<Pair<Uuid, Uuid>, Boolean>()

        override suspend fun setLocalTag(tag: Uuid, on: Boolean, fileIds: List<Uuid>): List<PerFileResult> {
            failure?.let { throw it }
            fileIds.forEach { if (tag == PhotobaseProtocol.FavoriteTag) hearts[it] = on else tagged[tag to it] = on }
            return fileIds.map { PerFileResult(it) }
        }

        override suspend fun header(fileId: Uuid): HomebaseFile? = null
    }

    private class Albums : PhotoAlbumSource {
        override val albums = MutableStateFlow<List<PhotoAlbum>?>(emptyList())
        val made = mutableListOf<Uuid>()
        val renamed = mutableListOf<Pair<Uuid, String>>()
        val deleted = mutableListOf<Uuid>()
        var failure: Exception? = null
        var gone = false

        override suspend fun create(name: String): Uuid {
            failure?.let { throw it }
            return Uuid.random().also { made += it; albums.value = albums.value.orEmpty() + PhotoAlbum(it, name) }
        }

        override suspend fun rename(id: Uuid, name: String) {
            if (gone) throw RecordGoneException(id)
            renamed += id to name
        }

        override suspend fun delete(id: Uuid) {
            deleted += id
        }

        override fun forget() = Unit
    }

    private fun noMover(server: Server = Server()) = PhotoMover(server, filesOf = { emptyList() }, binned = { emptyList() }, sync = {})

    private fun TestScope.moverViewModel(
        library: Library,
        server: Server,
        shelf: PhotoShelf = PhotoShelf.Library,
        gallery: PhotoGallery = PhotoGallery.OnShelf(shelf),
        albums: PhotoAlbumSource? = null,
        unmoved: ArchivalStatus = shelf.status,
    ): Pair<PhotoGalleryViewModel, Job> {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        library.publish()
        val mover = PhotoMover(
            server = server,
            // The device holds every photo it's asked for, synced at once.
            filesOf = { ids -> ids.map { id -> galleryTestFile(0, fileId = id).onShelf(server.status[id] ?: unmoved) } },
            binned = { emptyList() },
            sync = {},
        )
        val viewModel = PhotoGalleryViewModel(
            library.source,
            mover,
            gallery = gallery,
            libraryDays = library.counts.filterNotNull(),
            touchedDays = library.touched,
            reading = StandardTestDispatcher(testScheduler),
            albumSource = albums,
        )
        return viewModel to shown(viewModel)
    }

    @Test
    fun aPhotoIsPickedAndLetGoAndADayAllAtOnce() = runTest {
        val library = Library(1..3, perDay = 4)
        val (viewModel, screen) = viewModel(library)
        val photo = library.photos.getValue(3).first()

        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo.fileId))
        assertEquals(setOf(photo.fileId), viewModel.uiState.value.selected)
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo.fileId))
        assertFalse(viewModel.uiState.value.selecting)

        val day = library.photos.getValue(3).mapTo(HashSet()) { it.fileId }
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo.fileId))
        viewModel.onAction(PhotoGalleryUiAction.ToggleDay(3))
        assertEquals(day, viewModel.uiState.value.selected, "a day partly picked is picked whole")
        viewModel.onAction(PhotoGalleryUiAction.ToggleDay(3))
        assertEquals(emptySet(), viewModel.uiState.value.selected, "and a day picked whole is let go")
        screen.cancel()
    }

    private fun TestScope.sharingViewModel(export: suspend (PhotoGalleryItem, ShareChoice) -> String?): PhotoGalleryViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return PhotoGalleryViewModel({ _, _ -> emptyMap() }, noMover(), reading = StandardTestDispatcher(testScheduler), exportForShare = export)
    }

    @Test
    fun shareAsksFirstThenHandsTheChosenFileToTheShareMenuOnce() = runTest {
        val photo = item(1)
        val release = CompletableDeferred<Unit>()
        val exported = mutableListOf<Pair<Uuid, ShareChoice>>()
        val viewModel = sharingViewModel { item, choice -> exported += item.fileId to choice; release.await(); "/tmp/share.webp" }
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        viewModel.onAction(PhotoGalleryUiAction.Share(photo))
        assertEquals(photo, viewModel.uiState.value.shareOffer, "the sheet asks before anything is fetched")
        assertEquals(emptyList(), exported)
        viewModel.onAction(PhotoGalleryUiAction.DismissShare)
        assertNull(viewModel.uiState.value.shareOffer)

        val choice = ShareChoice(MediaQuality.STANDARD, location = false)
        viewModel.onAction(PhotoGalleryUiAction.Share(photo))
        viewModel.onAction(PhotoGalleryUiAction.ShareAs(choice))
        viewModel.onAction(PhotoGalleryUiAction.Share(item(2)))
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.shareOffer, "a share under way holds a second one back")
        assertEquals(photo.fileId, viewModel.uiState.value.sharing, "busy until the file is ready")
        assertEquals(listOf(photo.fileId to choice), exported)

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf<PhotoGalleryEvent>(PhotoGalleryEvent.ShareReady("/tmp/share.webp")), events)
        assertNull(viewModel.uiState.value.sharing)
        listening.cancel()
    }

    @Test
    fun aShareThatFailsSaysWhyAndLetsGo() = runTest {
        val causes = listOf<suspend (PhotoGalleryItem, ShareChoice) -> String?>(
            { _, _ -> null },
            { _, _ -> throw NetworkException(kotlinx.io.IOException("offline")) },
            { _, _ -> throw IllegalStateException("disk full") },
        )
        val expected = listOf(
            PhotoGalleryEvent.ShareMissing,
            PhotoGalleryEvent.ShareFailed(FailureKind.Network, "Network failure: offline"),
            PhotoGalleryEvent.ShareFailed(FailureKind.Other, "disk full"),
        )
        causes.zip(expected).forEach { (export, failure) ->
            val viewModel = sharingViewModel(export)
            val events = mutableListOf<PhotoGalleryEvent>()
            val listening = launch { viewModel.events.collect { events += it } }
            viewModel.onAction(PhotoGalleryUiAction.Share(item(1)))
            viewModel.onAction(PhotoGalleryUiAction.ShareAs(DefaultShareChoice))
            advanceUntilIdle()
            assertEquals(listOf(failure), events)
            assertNull(viewModel.uiState.value.sharing, "the button comes back")
            listening.cancel()
        }
    }

    private fun TestScope.savingViewModel(
        discarded: MutableList<AlbumSaveResult.Refused> = mutableListOf(),
        appScope: CoroutineScope? = null,
        outlived: (PhotoGalleryEvent.SaveOutcome) -> Boolean = { false },
        save: suspend (PhotoGalleryItem) -> AlbumSaveResult,
    ): PhotoGalleryViewModel {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        return PhotoGalleryViewModel(
            { _, _ -> emptyMap() }, noMover(), reading = StandardTestDispatcher(testScheduler), moveScope = appScope,
            saveToDevice = save, outlived = outlived, discardRefused = { discarded += it },
        )
    }

    @Test
    fun aSaveOutlivesTheScreenAndTheAppSaysHowItEnded() = runTest {
        val refused = AlbumSaveResult.Refused("/tmp/IMG.jpg", "IMG.jpg", "no Photos access")
        val results = ArrayDeque(listOf<AlbumSaveResult>(AlbumSaveResult.Saved("Pictures"), refused))
        val toApp = mutableListOf<PhotoGalleryEvent.SaveOutcome>()
        val discarded = mutableListOf<AlbumSaveResult.Refused>()
        results.indices.forEach { _ ->
            val release = CompletableDeferred<Unit>()
            val store = ViewModelStore()
            val viewModel = savingViewModel(discarded, appScope = this, outlived = { toApp += it; true }) { release.await(); results.removeFirst() }
                .also { store.put("gallery", it) }

            viewModel.onAction(PhotoGalleryUiAction.Save(item(1)))
            advanceUntilIdle()
            store.clear()
            release.complete(Unit)
            advanceUntilIdle()
        }

        assertEquals(listOf(PhotoGalleryEvent.Saved("Pictures"), PhotoGalleryEvent.SaveRefused(refused)), toApp)
        assertEquals(emptyList(), discarded, "the app offers the refused file")
    }

    @Test
    fun aRefusalNothingCanTakeIsDeleted() = runTest {
        val refused = AlbumSaveResult.Refused("/tmp/IMG.jpg", "IMG.jpg", "no Photos access")
        val discarded = mutableListOf<AlbumSaveResult.Refused>()
        val store = ViewModelStore()
        val viewModel = savingViewModel(discarded, appScope = this, outlived = { false }) { refused }.also { store.put("gallery", it) }

        viewModel.onAction(PhotoGalleryUiAction.Save(item(1)))
        advanceUntilIdle()
        store.clear()

        assertEquals(listOf(refused), discarded)
    }

    @Test
    fun aRefusalWaitingForTheScreenGoesToTheAppWhenTheScreenCloses() = runTest {
        val refused = AlbumSaveResult.Refused("/tmp/IMG.jpg", "IMG.jpg", "no storage access")
        val toApp = mutableListOf<PhotoGalleryEvent.SaveOutcome>()
        val store = ViewModelStore()
        val viewModel = savingViewModel(outlived = { toApp += it; true }) { refused }.also { store.put("gallery", it) }

        viewModel.onAction(PhotoGalleryUiAction.Save(item(1)))
        advanceUntilIdle()
        assertEquals(emptyList(), toApp, "kept for the screen while the view model lives")

        store.clear()
        assertEquals(listOf<PhotoGalleryEvent.SaveOutcome>(PhotoGalleryEvent.SaveRefused(refused)), toApp)
    }

    @Test
    fun saveIsBusyUntilTheOriginalIsOnTheDeviceAndRunsOnce() = runTest {
        val photo = item(1)
        val release = CompletableDeferred<Unit>()
        val saved = mutableListOf<Uuid>()
        val viewModel = savingViewModel { item -> saved += item.fileId; release.await(); AlbumSaveResult.Saved("Pictures") }
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        viewModel.onAction(PhotoGalleryUiAction.Save(photo))
        viewModel.onAction(PhotoGalleryUiAction.Save(item(2)))
        advanceUntilIdle()
        assertEquals(photo.fileId, viewModel.uiState.value.saving)
        assertEquals(listOf(photo.fileId), saved, "a save under way holds a second one back")

        release.complete(Unit)
        advanceUntilIdle()
        assertEquals(listOf<PhotoGalleryEvent>(PhotoGalleryEvent.Saved("Pictures")), events)
        assertNull(viewModel.uiState.value.saving)
        listening.cancel()
    }

    @Test
    fun aSaveThatDoesNotLandSaysWhyAndLetsGo() = runTest {
        val refused = AlbumSaveResult.Refused("/tmp/IMG.jpg", "IMG.jpg", "no storage access")
        val segmented = DescriptorContentV1(kind = DescriptorContentV1.Kind.VIDEO, name = "clip.mov", original = 1, video = DescriptorContentV1.Video(durationMs = 1_000, segmented = 1))
        val hls = item(1).let { it.copy(payload = it.payload.copy(contentType = "video/mp2t", descriptorContent = segmented.encode())) }
        val cases = listOf<Triple<PhotoGalleryItem, suspend (PhotoGalleryItem) -> AlbumSaveResult, PhotoGalleryEvent?>>(
            Triple(item(1), { AlbumSaveResult.Cancelled }, null),
            Triple(item(1), { refused }, PhotoGalleryEvent.SaveRefused(refused)),
            Triple(item(1), { AlbumSaveResult.WriteFailed }, PhotoGalleryEvent.SaveMissing),
            Triple(hls, { AlbumSaveResult.WriteFailed }, PhotoGalleryEvent.SaveNotConverted),
            Triple(item(1), { throw NetworkException(kotlinx.io.IOException("offline")) }, PhotoGalleryEvent.SaveFailed(FailureKind.Network, "Network failure: offline")),
            Triple(item(1), { throw IllegalStateException("disk full") }, PhotoGalleryEvent.SaveFailed(FailureKind.Other, "disk full")),
            // Writing it on the device, not the connection.
            Triple(item(1), { throw kotlinx.io.IOException("No space left on device") }, PhotoGalleryEvent.SaveFailed(FailureKind.Other, "No space left on device")),
        )
        cases.forEach { (photo, save, outcome) ->
            val viewModel = savingViewModel(save = save)
            val events = mutableListOf<PhotoGalleryEvent>()
            val listening = launch { viewModel.events.collect { events += it } }
            viewModel.onAction(PhotoGalleryUiAction.Save(photo))
            advanceUntilIdle()
            assertEquals(listOfNotNull(outcome), events)
            assertNull(viewModel.uiState.value.saving, "the button comes back")
            listening.cancel()
        }
    }

    @Test
    fun movingToTheBinLetsTheSelectionGoAndOffersUndo() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val picked = library.photos.getValue(3).take(2).mapTo(HashSet()) { it.fileId }
        picked.forEach { viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(it)) }

        viewModel.onAction(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Bin))
        assertFalse(viewModel.uiState.value.selecting, "at once, not when the server answers")
        advanceUntilIdle()

        assertEquals(listOf(ArchivalStatus.Removed to picked), server.moved.map { it.first to it.second.toSet() })
        val done = assertIs<PhotoGalleryEvent.Moved>(events.single())
        assertEquals(PhotoMoveResult(done = 2, written = picked), done.result.copy(moved = emptyMap()))
        assertEquals(PhotoGalleryUiAction.PutBack(picked.associateWith { StatusMove(ArchivalStatus.None, ArchivalStatus.Removed) }), done.undo)
        assertFalse(viewModel.uiState.value.busy)

        viewModel.onAction(done.undo!!)
        advanceUntilIdle()
        assertEquals(ArchivalStatus.None, server.moved.last().first)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun aMoveThatDoesntGetThroughGivesTheSelectionBack() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server().apply { failure = IllegalStateException("offline") }
        val (viewModel, screen) = moverViewModel(library, server)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo))

        viewModel.onAction(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Bin))
        advanceUntilIdle()

        assertEquals(setOf(photo), viewModel.uiState.value.selected)
        assertEquals(PhotoGalleryEvent.MoveFailed(MoveAction.MoveToBin), events.single())
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun theOpenPhotoMovesToTheBin() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val open = library.photos.getValue(3).first()

        viewModel.onAction(PhotoGalleryUiAction.MovePhotoToBin(open.fileId))
        advanceUntilIdle()

        assertEquals(listOf(ArchivalStatus.Removed to listOf(open.fileId)), server.moved)
        screen.cancel()
    }

    @Test
    fun aBigDayTakesInOnlyThePhotosOfItsOwnShelf() = runTest {
        val library = Library(1..1, perDay = 200)
        val (viewModel, screen) = moverViewModel(library, Server(), shelf = PhotoShelf.Bin)
        val binned = galleryTestFile(DAY_MS + 500).onShelf(ArchivalStatus.Removed)
        val restored = galleryTestFile(DAY_MS + 600)

        library.touched.emit(mapOf(1 to listOf(binned, restored)))
        advanceUntilIdle()

        val held = viewModel.uiState.value.loaded.getValue(1).map { it.fileId }
        assertTrue(binned.fileId in held)
        assertFalse(restored.fileId in held, "a photo back on the library leaves the bin")
        screen.cancel()
    }

    @Test
    fun anUndoTappedWhileAnotherActionRunsWaitsForItInsteadOfBeingDropped() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val first = library.photos.getValue(3)[0].fileId
        val second = library.photos.getValue(3)[1].fileId
        viewModel.onAction(PhotoGalleryUiAction.MovePhotoToBin(first))
        advanceUntilIdle()

        server.gate = CompletableDeferred()
        viewModel.onAction(PhotoGalleryUiAction.MovePhotoToBin(second))
        runCurrent()
        assertTrue(viewModel.uiState.value.busy)
        viewModel.onAction(PhotoGalleryUiAction.PutBack(mapOf(first to StatusMove(ArchivalStatus.None, ArchivalStatus.Removed))))
        server.gate?.complete(Unit)
        advanceUntilIdle()

        assertEquals(listOf(ArchivalStatus.Removed, ArchivalStatus.Removed, ArchivalStatus.None), server.moved.map { it.first })
        assertEquals(listOf(first), server.moved.last().second)
        assertFalse(viewModel.uiState.value.busy)
        screen.cancel()
    }

    @Test
    fun archivingOffersUndoAndAnUndoOffersNone() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo))

        viewModel.onAction(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Archive))
        advanceUntilIdle()
        val archived = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.Archive, archived.action)
        assertEquals(ArchivalStatus.Archived, server.status[photo])

        viewModel.onAction(archived.undo!!)
        advanceUntilIdle()
        val undone = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.Unarchive, undone.action)
        assertNull(undone.undo)
        assertEquals(ArchivalStatus.None, server.status[photo])
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun aPhoneFoldersPhotoMovesToTheTimelineAndUndoPutsItBack() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val folder = PhotoGallery.PhoneFolder(Uuid.random())
        val (viewModel, screen) = moverViewModel(library, server, gallery = folder, unmoved = PhotoShelf.Library.inPhoneFolder)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo))

        viewModel.onAction(PhotoGalleryUiAction.ToTimeline())
        advanceUntilIdle()
        val moved = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.ToTimeline, moved.action)
        assertEquals(ArchivalStatus.None, server.status[photo])
        assertTrue(viewModel.uiState.value.selected.isEmpty())

        viewModel.onAction(moved.undo!!)
        advanceUntilIdle()
        val undone = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.BackToPhoneFolder, undone.action)
        assertNull(undone.undo)
        assertEquals(PhotoShelf.Library.inPhoneFolder, server.status[photo])
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun restoringFromTheBinOffersUndoBackToTheBin() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server, shelf = PhotoShelf.Bin)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo))

        viewModel.onAction(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Library))
        advanceUntilIdle()
        val restored = assertIs<PhotoGalleryEvent.Moved>(events.single())
        assertEquals(MoveAction.Restore, restored.action)
        assertEquals(PhotoGalleryUiAction.PutBack(mapOf(photo to StatusMove(ArchivalStatus.Removed, ArchivalStatus.None))), restored.undo)
        assertEquals(ArchivalStatus.None, server.status[photo])
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun undoingAMoveToTheBinFromTheArchivePutsThePhotoBackInTheArchive() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server, shelf = PhotoShelf.Archive)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId

        viewModel.onAction(PhotoGalleryUiAction.MovePhotoToBin(photo))
        advanceUntilIdle()
        assertEquals(ArchivalStatus.Removed, server.status[photo])
        viewModel.onAction(assertIs<PhotoGalleryEvent.Moved>(events.single()).undo!!)
        advanceUntilIdle()

        assertEquals(ArchivalStatus.Archived, server.status[photo])
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun heartingTheSelectionShowsTheHeartsAtOnceAndUndoTakesThemAway() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val picked = library.photos.getValue(3).take(2).mapTo(HashSet()) { it.fileId }
        picked.forEach { viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(it)) }
        assertFalse(viewModel.uiState.value.picked().favorites)

        viewModel.onAction(PhotoGalleryUiAction.SetFavorite(true))
        advanceUntilIdle()

        assertEquals(picked.associateWith { true }, server.hearts)
        val hearted = viewModel.uiState.value.loaded.getValue(3).filter { it.favorite }.mapTo(HashSet()) { it.fileId }
        assertEquals(picked, hearted, "before the sync brings them back")
        val done = assertIs<PhotoGalleryEvent.Moved>(events.single())
        assertEquals(MoveAction.Favorite, done.action)
        assertEquals(PhotoGalleryUiAction.UndoTag(PhotobaseProtocol.FavoriteTag, picked, on = false), done.undo)

        viewModel.onAction(done.undo!!)
        advanceUntilIdle()
        assertEquals(picked.associateWith { false }, server.hearts)
        assertTrue(viewModel.uiState.value.loaded.getValue(3).none { it.favorite })
        assertNull(assertIs<PhotoGalleryEvent.Moved>(events.last()).undo)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun undoingAHeartOnAMixedSelectionLeavesThePhotosThatWereFavoritesBefore() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val (before, added) = library.photos.getValue(3).take(2).map { it.fileId }
        viewModel.onAction(PhotoGalleryUiAction.SetFavorite(true, fileId = before))
        advanceUntilIdle()
        events.clear()
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(before))
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(added))

        viewModel.onAction(PhotoGalleryUiAction.SetFavorite(true))
        advanceUntilIdle()

        assertEquals(PhotoGalleryUiAction.UndoTag(PhotobaseProtocol.FavoriteTag, setOf(added), on = false), assertIs<PhotoGalleryEvent.Moved>(events.single()).undo)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun theViewersHeartTakesOnlyItsPhotoAndLeavesTheSelection() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val (open, picked) = library.photos.getValue(3).take(2).map { it.fileId }
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(picked))

        viewModel.onAction(PhotoGalleryUiAction.SetFavorite(true, fileId = open))
        advanceUntilIdle()

        assertEquals(mapOf(open to true), server.hearts)
        assertEquals(setOf(picked), viewModel.uiState.value.selected)
        screen.cancel()
    }

    @Test
    fun selectionIsAllFavoritesOnlyWhenEveryPickedPhotoHeldIsOne() = runTest {
        val library = Library(1..3, perDay = 4)
        val (viewModel, screen) = moverViewModel(library, Server())
        val (a, b) = library.photos.getValue(3).take(2).map { it.fileId }
        viewModel.onAction(PhotoGalleryUiAction.SetFavorite(true, fileId = a))
        advanceUntilIdle()

        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(a))
        assertTrue(viewModel.uiState.value.picked().favorites)
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(b))
        assertFalse(viewModel.uiState.value.picked().favorites)
        screen.cancel()
    }

    @Test
    fun addingToAnAlbumShowsItsTagAtOnceAndUndoTakesOffOnlyWhatItAdded() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val (viewModel, screen) = moverViewModel(library, server)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val album = Uuid.random()
        val (before, added) = library.photos.getValue(3).take(2).map { it.fileId }
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(before))
        viewModel.onAction(PhotoGalleryUiAction.AddSelectedToAlbum(album))
        advanceUntilIdle()
        events.clear()
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(before))
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(added))

        viewModel.onAction(PhotoGalleryUiAction.AddSelectedToAlbum(album))
        advanceUntilIdle()

        assertEquals(mapOf((album to before) to true, (album to added) to true), server.tagged)
        assertEquals(setOf(before, added), viewModel.uiState.value.loaded.getValue(3).filter { album in it.tags }.mapTo(HashSet()) { it.fileId })
        assertEquals(emptySet(), viewModel.uiState.value.selected)
        val done = assertIs<PhotoGalleryEvent.Moved>(events.single())
        assertEquals(MoveAction.AddToAlbum, done.action)
        assertEquals(PhotoGalleryUiAction.UndoTag(album, setOf(added), on = false), done.undo)
        viewModel.onAction(done.undo!!)
        advanceUntilIdle()
        assertEquals(false, server.tagged[album to added])
        assertEquals(true, server.tagged[album to before])
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun aNewAlbumIsMadeThenTheSelectionGoesInUnderItsId() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val albums = Albums()
        val (viewModel, screen) = moverViewModel(library, server, albums = albums)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val picked = library.photos.getValue(3).take(2).mapTo(HashSet()) { it.fileId }
        picked.forEach { viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(it)) }

        viewModel.onAction(PhotoGalleryUiAction.AddSelectedToNewAlbum("Summer"))
        advanceUntilIdle()

        val made = albums.made.single()
        assertEquals("Summer", albums.albums.value?.single()?.name)
        assertEquals(picked.associate { (made to it) to true }, server.tagged)
        assertEquals(PhotoGalleryUiAction.UndoTag(made, picked, on = false), assertIs<PhotoGalleryEvent.Moved>(events.single()).undo)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun theViewersPhotoGoesInAloneAndTheSelectionStays() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val albums = Albums()
        val (viewModel, screen) = moverViewModel(library, server, albums = albums)
        val (selected, viewed, viewedToo) = library.photos.getValue(3).take(3).map { it.fileId }
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(selected))
        val album = Uuid.random()

        viewModel.onAction(PhotoGalleryUiAction.AddSelectedToAlbum(album, fileId = viewed))
        viewModel.onAction(PhotoGalleryUiAction.AddSelectedToNewAlbum("Summer", fileId = viewedToo))
        advanceUntilIdle()

        assertEquals(mapOf((album to viewed) to true, (albums.made.single() to viewedToo) to true), server.tagged)
        assertEquals(setOf(selected), viewModel.uiState.value.selected)
        screen.cancel()
    }

    @Test
    fun anAlbumThatCantBeMadeGivesTheSelectionBack() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val albums = Albums().apply { failure = IllegalStateException("offline") }
        val (viewModel, screen) = moverViewModel(library, server, albums = albums)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo))

        viewModel.onAction(PhotoGalleryUiAction.AddSelectedToNewAlbum("Summer"))
        advanceUntilIdle()

        assertEquals(PhotoGalleryEvent.MoveFailed(MoveAction.AddToAlbum), events.single())
        assertEquals(setOf(photo), viewModel.uiState.value.selected)
        assertEquals(emptyMap(), server.tagged)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun anAlbumTakesOutItsSelectionAndRenamesAndDeletesItself() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val album = PhotoGallery.Album(Uuid.random())
        val albums = Albums().apply { this.albums.value = listOf(PhotoAlbum(album.id, "Trip")) }
        val (viewModel, screen) = moverViewModel(library, server, gallery = album, albums = albums)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }
        val photo = library.photos.getValue(3).first().fileId
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(photo))

        viewModel.onAction(PhotoGalleryUiAction.RemoveSelectedFromAlbum)
        viewModel.onAction(PhotoGalleryUiAction.RenameAlbum("Winter"))
        viewModel.onAction(PhotoGalleryUiAction.DeleteAlbum)
        advanceUntilIdle()

        assertEquals(mapOf((album.id to photo) to false), server.tagged)
        assertEquals(listOf(album.id to "Winter"), albums.renamed)
        assertEquals(listOf(album.id), albums.deleted)
        assertEquals(MoveAction.RemoveFromAlbum, assertIs<PhotoGalleryEvent.Moved>(events.first()).action)
        assertEquals(PhotoGalleryEvent.AlbumDeleted, events.last(), "the rename says nothing; its name shows")
        assertEquals(2, events.size)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun renamingAnAlbumDeletedElsewhereLeavesIt() = runTest {
        val library = Library(1..3, perDay = 4)
        val album = PhotoGallery.Album(Uuid.random())
        val albums = Albums().apply { gone = true; this.albums.value = listOf(PhotoAlbum(album.id, "Trip")) }
        val (viewModel, screen) = moverViewModel(library, Server(), gallery = album, albums = albums)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        viewModel.onAction(PhotoGalleryUiAction.RenameAlbum("Winter"))
        advanceUntilIdle()

        assertEquals(listOf<PhotoGalleryEvent>(PhotoGalleryEvent.AlbumDeleted), events)
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun aHiddenAlbumGalleryKeepsNoAlbumListReadAndLeavesOneDeletedMeanwhileOnceShown() = runTest {
        val library = Library(1..3, perDay = 4)
        val album = PhotoGallery.Album(Uuid.random())
        val albums = Albums().apply { this.albums.value = listOf(PhotoAlbum(album.id, "Trip")) }
        val (viewModel, screen) = moverViewModel(library, Server(), gallery = album, albums = albums)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        screen.cancel()
        advanceTimeBy(5_001)
        advanceUntilIdle()
        // The real list is shared while subscribed: each subscriber keeps it reading on every sync round.
        assertEquals(0, albums.albums.subscriptionCount.value, "a hidden gallery keeps the album list read")

        albums.albums.value = emptyList()
        advanceUntilIdle()
        assertEquals(emptyList(), events, "nothing is read while hidden")
        val shown = launch { viewModel.albumName.collect { } }
        advanceUntilIdle()
        assertEquals(listOf<PhotoGalleryEvent>(PhotoGalleryEvent.AlbumDeleted), events, "left once shown")
        shown.cancel()
        listening.cancel()
    }

    @Test
    fun anAlbumDeletedElsewhereIsLeftOnceTheAlbumsAreReadWithoutIt() = runTest {
        val library = Library(1..3, perDay = 4)
        val album = PhotoGallery.Album(Uuid.random())
        val albums = Albums().apply { this.albums.value = null }
        val (viewModel, screen) = moverViewModel(library, Server(), gallery = album, albums = albums)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        albums.albums.value = listOf(PhotoAlbum(album.id, "Trip"))
        advanceUntilIdle()
        assertEquals(emptyList(), events, "not while unread, nor while it's there")
        assertEquals("Trip", viewModel.albumName.first { it != null })

        viewModel.onAction(PhotoGalleryUiAction.DeleteAlbum)
        albums.albums.value = emptyList()
        advanceUntilIdle()
        assertEquals(listOf<PhotoGalleryEvent>(PhotoGalleryEvent.AlbumDeleted), events, "its own delete and the read without it leave once")
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun anAlbumsCopyFromAnAppIsAddedToTheLibraryAndUndoTakesItOutAgain() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val album = PhotoGallery.Album(Uuid.random())
        val (copy, other) = library.photos.getValue(3).take(2).map { it.fileId }
        server.status[copy] = PhotoShelf.Library.fromApp
        server.status[other] = PhotoShelf.Library.fromApp
        val (viewModel, screen) = moverViewModel(library, server, gallery = album)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        viewModel.onAction(PhotoGalleryUiAction.ToTimeline(copy))
        advanceUntilIdle()
        val added = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.AddToLibrary, added.action)
        assertEquals(ArchivalStatus.None, server.status[copy])

        viewModel.onAction(added.undo!!)
        advanceUntilIdle()
        val undone = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.OutOfLibrary, undone.action)
        assertNull(undone.undo)
        assertEquals(PhotoShelf.Library.fromApp, server.status[copy])

        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(other))
        viewModel.onAction(PhotoGalleryUiAction.ToTimeline())
        advanceUntilIdle()
        assertEquals(ArchivalStatus.None, server.status[other])
        assertTrue(viewModel.uiState.value.selected.isEmpty())
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun anAlbumArchivesAndBinsEachPhotoFromItsOwnShelfAndUndoPutsItBack() = runTest {
        val library = Library(1..3, perDay = 4)
        val server = Server()
        val album = PhotoGallery.Album(Uuid.random())
        val (copy, archived) = library.photos.getValue(3).take(2).map { it.fileId }
        server.status[copy] = PhotoShelf.Library.fromApp
        server.status[archived] = ArchivalStatus.Archived
        val (viewModel, screen) = moverViewModel(library, server, gallery = album)
        val events = mutableListOf<PhotoGalleryEvent>()
        val listening = launch { viewModel.events.collect { events += it } }

        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(copy))
        viewModel.onAction(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Archive))
        advanceUntilIdle()
        val archiving = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.Archive, archiving.action)
        assertEquals(PhotoShelf.Archive.fromApp, server.status[copy])
        viewModel.onAction(archiving.undo!!)
        advanceUntilIdle()
        assertEquals(MoveAction.Unarchive, assertIs<PhotoGalleryEvent.Moved>(events.removeLast()).action)
        assertEquals(PhotoShelf.Library.fromApp, server.status[copy])

        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(copy))
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(archived))
        viewModel.onAction(PhotoGalleryUiAction.MoveSelected(PhotoShelf.Bin))
        advanceUntilIdle()
        val binned = assertIs<PhotoGalleryEvent.Moved>(events.removeLast())
        assertEquals(MoveAction.MoveToBin, binned.action)
        assertEquals(listOf(PhotoShelf.Bin.fromApp, ArchivalStatus.Removed), listOf(server.status[copy], server.status[archived]))
        viewModel.onAction(binned.undo!!)
        advanceUntilIdle()
        assertEquals(MoveAction.Restore, assertIs<PhotoGalleryEvent.Moved>(events.removeLast()).action)
        assertEquals(listOf(PhotoShelf.Library.fromApp, ArchivalStatus.Archived), listOf(server.status[copy], server.status[archived]))

        viewModel.onAction(PhotoGalleryUiAction.MovePhotoToBin(copy))
        advanceUntilIdle()
        assertEquals(PhotoShelf.Bin.fromApp, server.status[copy], "from the viewer too")
        listening.cancel()
        screen.cancel()
    }

    @Test
    fun theSelectionIsAddableToTheLibraryOnlyWhenEveryPickIsACopyOnlyItsAlbumsShow() = runTest {
        val library = Library(1..3, perDay = 4)
        val photos = library.photos.getValue(3)
        val copy = photos[0].copy(archival = PhotoShelf.Library.fromApp)
        val archivedCopy = photos[1].copy(archival = PhotoShelf.Archive.fromApp)
        library.photos[3] = listOf(copy, archivedCopy) + photos.drop(2)
        val (viewModel, screen) = moverViewModel(library, Server(), gallery = PhotoGallery.Album(Uuid.random()))

        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(copy.fileId))
        assertTrue(viewModel.uiState.value.picked().addableToLibrary)
        viewModel.onAction(PhotoGalleryUiAction.ToggleSelected(archivedCopy.fileId))
        assertFalse(viewModel.uiState.value.picked().addableToLibrary, "an archived copy shows in the Archive")
        screen.cancel()
    }

    @Test
    fun daysAlreadyCountedWhenTheViewModelIsMadeDontFindItHalfBuilt() = runTest {
        // Delivered at once, as the day index does when it holds the days already, on another thread.
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val days = flowOf(LibraryDays(intArrayOf(3), intArrayOf(1)))

        val viewModel = PhotoGalleryViewModel({ _, _ -> emptyMap() }, noMover(), libraryDays = days, reading = Dispatchers.Unconfined)

        assertEquals(listOf(3), viewModel.library.value?.days?.toList())
    }

    private companion object {
        const val DAY_MS = 86_400_000L
    }
}

private fun HomebaseFile.onShelf(status: ArchivalStatus) = copy(
    fileMetadata = fileMetadata.copy(appData = fileMetadata.appData.copy(archivalStatus = status), versionTag = Uuid.random()),
)
