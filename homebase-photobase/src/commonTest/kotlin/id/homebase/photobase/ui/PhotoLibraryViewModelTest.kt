package id.homebase.photobase.ui

import id.homebase.api.sync.FirstSync
import id.homebase.photobase.gallery.LibraryDays
import id.homebase.photobase.gallery.PhotoAlbum
import id.homebase.photobase.gallery.PhotoAlbumSource
import id.homebase.photobase.gallery.PhotoGallery
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class PhotoLibraryViewModelTest {
    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun eachGalleryShowsItsPhotosOnceCountedInTheLibrarysOrder() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val favorites = MutableStateFlow<LibraryDays?>(null)
        val bin = MutableStateFlow<LibraryDays?>(LibraryDays(intArrayOf(3, 1), intArrayOf(2, 5)))
        val viewModel = PhotoLibraryViewModel(listOf(PhotoGallery.Favorites to favorites.filterNotNull(), PhotoGallery.Bin to bin.filterNotNull()))
        val shown = launch { viewModel.counts.collect { } }
        advanceUntilIdle()

        assertEquals(listOf(PhotoGallery.Favorites to null, PhotoGallery.Bin to 7), viewModel.counts.value.toList(), "not counted yet, then the bin's")
        favorites.value = LibraryDays(intArrayOf(2), intArrayOf(1))
        advanceUntilIdle()
        assertEquals(mapOf(PhotoGallery.Favorites to 1, PhotoGallery.Bin to 7), viewModel.counts.value)
        shown.cancel()
    }

    @Test
    fun aGalleryWithNoPhotosYetHasNoCountUntilTheFirstSyncHasEnded() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val firstSync = MutableStateFlow<FirstSync>(FirstSync.Running)
        val none = MutableStateFlow(LibraryDays(IntArray(0), IntArray(0)))
        val viewModel = PhotoLibraryViewModel(listOf(PhotoGallery.Favorites to none), firstSync = firstSync)
        val shown = launch { viewModel.counts.collect { } }
        advanceUntilIdle()
        assertEquals(mapOf<PhotoGallery, Int?>(PhotoGallery.Favorites to null), viewModel.counts.value)

        firstSync.value = FirstSync.Ended
        advanceUntilIdle()
        assertEquals(mapOf<PhotoGallery, Int?>(PhotoGallery.Favorites to 0), viewModel.counts.value)
        shown.cancel()
    }

    @Test
    fun recentlyAddedIsShownOnlyOnceItHasPhotos() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val recently = MutableStateFlow<LibraryDays?>(null)
        val viewModel = PhotoLibraryViewModel(listOf(PhotoGallery.Favorites to emptyFlow(), PhotoGallery.RecentlyAdded to recently.filterNotNull()))
        val shown = launch { viewModel.counts.collect { } }
        advanceUntilIdle()

        assertEquals(listOf(PhotoGallery.Favorites), viewModel.counts.value.keys.toList(), "not while it counts")
        recently.value = LibraryDays(IntArray(0), IntArray(0))
        advanceUntilIdle()
        assertEquals(listOf(PhotoGallery.Favorites), viewModel.counts.value.keys.toList(), "nor when it's empty")
        recently.value = LibraryDays(intArrayOf(5, 2), intArrayOf(3, 1))
        advanceUntilIdle()
        assertEquals(listOf(PhotoGallery.Favorites to null, PhotoGallery.RecentlyAdded to 4), viewModel.counts.value.toList())
        recently.value = LibraryDays(IntArray(0), IntArray(0))
        advanceUntilIdle()
        assertEquals(listOf(PhotoGallery.Favorites), viewModel.counts.value.keys.toList(), "gone again once its photos are a day old")
        shown.cancel()
    }

    @Test
    fun comingBackDoesntShowRecentlyAddedFromItsLastCountWhosePhotosMayHaveLeft() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val counting = MutableStateFlow(true)
        val recently = MutableStateFlow(LibraryDays(intArrayOf(1), intArrayOf(4)))
        val days = counting.flatMapLatest { if (it) recently else emptyFlow<LibraryDays>() }
        val viewModel = PhotoLibraryViewModel(listOf(PhotoGallery.RecentlyAdded to days))
        val first = launch { viewModel.counts.collect { } }
        advanceUntilIdle()
        assertEquals(mapOf<PhotoGallery, Int?>(PhotoGallery.RecentlyAdded to 4), viewModel.counts.value)
        first.cancel()
        advanceTimeBy(6_000)
        counting.value = false

        val again = launch { viewModel.counts.collect { } }
        advanceUntilIdle()

        assertEquals(emptyMap<PhotoGallery, Int?>(), viewModel.counts.value, "hidden until counted again")
        again.cancel()
    }

    @Test
    fun comingBackShowsTheCountsHeldWhileTheyAreCountedAgain() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val counting = MutableStateFlow(true)
        val bin = MutableStateFlow(LibraryDays(intArrayOf(1), intArrayOf(4)))
        // As the day index: a new look counts again before it answers.
        val days = counting.flatMapLatest { if (it) bin else emptyFlow<LibraryDays>() }
        val viewModel = PhotoLibraryViewModel(listOf(PhotoGallery.Bin to days))
        val first = launch { viewModel.counts.collect { } }
        advanceUntilIdle()
        first.cancel()
        advanceTimeBy(6_000)
        counting.value = false

        val again = launch { viewModel.counts.collect { } }
        advanceUntilIdle()

        assertEquals(mapOf<PhotoGallery, Int?>(PhotoGallery.Bin to 4), viewModel.counts.value, "not blanked while it counts again")
        again.cancel()
    }

    @Test
    fun theAlbumsShowAsReadAndOneThatCantBeMadeSaysSo() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        val trip = PhotoAlbum(Uuid.random(), "Trip", photos = 3)
        val source = object : PhotoAlbumSource {
            override val albums = MutableStateFlow<List<PhotoAlbum>?>(listOf(trip))
            override suspend fun create(name: String): Uuid = throw IllegalStateException("offline")
            override suspend fun rename(id: Uuid, name: String) = Unit
            override suspend fun delete(id: Uuid) = Unit
            override fun forget() = Unit
        }
        val viewModel = PhotoLibraryViewModel(emptyList(), source)
        val shown = launch { viewModel.albums.collect { } }
        val failures = mutableListOf<Unit>()
        val listening = launch { viewModel.createFailed.collect { failures += it } }

        viewModel.createAlbum("Summer")
        advanceUntilIdle()

        assertEquals(listOf(trip), viewModel.albums.value)
        assertEquals(1, failures.size)
        listening.cancel()
        shown.cancel()
    }
}
