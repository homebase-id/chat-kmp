package id.homebase.photobase.gallery

import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ArchivalStatus
import id.homebase.api.client.drives.files.LocalAppMetadata
import id.homebase.api.sync.database.PhotoFilter
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class PhotoGalleryTest {
    private fun photo(status: ArchivalStatus, vararg tags: Uuid): HomebaseFile =
        galleryTestFile(0).at(status).let { it.copy(fileMetadata = it.fileMetadata.copy(localAppData = LocalAppMetadata(tags = tags.toList()))) }

    @Test
    fun favoritesHoldsHeartedPhotosOfTheLibraryAndTheArchiveButNotTheBin() {
        val heart = PhotobaseProtocol.FavoriteTag
        assertTrue(PhotoGallery.Favorites.holds(photo(ArchivalStatus.None, heart)))
        assertTrue(PhotoGallery.Favorites.holds(photo(ArchivalStatus.Archived, Uuid.random(), heart)))
        assertFalse(PhotoGallery.Favorites.holds(photo(ArchivalStatus.Removed, heart)), "a binned favourite drops out")
        assertFalse(PhotoGallery.Favorites.holds(photo(ArchivalStatus.None, Uuid.random())))
        assertFalse(PhotoGallery.Favorites.holds(photo(ArchivalStatus.None, heart).copy(fileState = FileState.Deleted)))
    }

    @Test
    fun recentlyAddedHoldsTheLibrarysPhotosCreatedInThePastDayWhenEverTheyWereTaken() {
        val now = Clock.System.now().toEpochMilliseconds()
        fun added(atMs: Long, status: ArchivalStatus = ArchivalStatus.None) =
            galleryTestFile(capturedAtMs = 0).at(status).addedAt(atMs)
        val recently = PhotoGallery.RecentlyAdded

        assertTrue(recently.holds(added(now)), "an old photo just added")
        assertTrue(recently.holds(added(now - 23.hours.inWholeMilliseconds)))
        assertFalse(recently.holds(added(now - 25.hours.inWholeMilliseconds)))
        assertFalse(recently.holds(added(now, ArchivalStatus.Archived)))
        assertFalse(recently.holds(added(now, ArchivalStatus.Removed)))
        assertFalse(recently.holds(added(now).copy(fileState = FileState.Deleted)))
        assertEquals(PhotoShelf.Library, recently.shelf, "its moves start from the library")
        assertEquals(PhotoTime.Added, recently.placedBy, "on the days photos were added, newest added first")
        assertEquals(PhotoTime.Taken, PhotoGallery.Favorites.placedBy)
        val old = added(now).let { it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(userDate = 5))) }
        assertEquals(now, PhotoTime.Added.of(old))
        assertEquals(5, PhotoTime.Taken.of(old))
    }

    @Test
    fun recentlyAddedsCutoffIsADayBeforeTheStartOfTheMinuteAndItsFilterUsesIt() {
        val minuteStart = 1_699_999_980_000L
        val now = minuteStart + 59_999
        val since = recentlyAddedSince(now)
        assertEquals(minuteStart - 1.days.inWholeMilliseconds, since)
        assertEquals(since, recentlyAddedSince(now - 59_999), "the same all minute")
        val filter = assertIs<PhotoFilter.AddedSince>(PhotoGallery.RecentlyAdded.filter)
        assertEquals(0, filter.archivalStatus)
        assertTrue(recentlyAddedSince() - filter.sinceMs in 0..60_000, "the cutoff of now, give or take a minute ticking over")
    }

    @Test
    fun fromAppsHoldsEveryCopyAt20AlbumOrNoneAndTheTimelineHoldsNone() {
        val alone = photo(PhotoShelf.Library.fromApp)
        val inAnAlbum = photo(PhotoShelf.Library.fromApp, Uuid.random())

        assertTrue(PhotoGallery.FromApps.holds(alone))
        assertTrue(PhotoGallery.FromApps.holds(inAnAlbum))
        assertFalse(PhotoGallery.FromApps.holds(photo(PhotoShelf.Archive.fromApp)), "the Archive shows it")
        assertFalse(PhotoGallery.FromApps.holds(photo(ArchivalStatus.None)))
        assertFalse(PhotoGallery.Library.holds(alone))
        assertEquals(PhotoFilter.Shelf(listOf(20L)), PhotoGallery.FromApps.filter)
        assertTrue(PhotoGallery.FromApps in PhotoGallery.away)
    }

    @Test
    fun aShelfHoldsOnlyItsOwnStatusWhateverTheTags() {
        assertTrue(PhotoGallery.Archive.holds(photo(ArchivalStatus.Archived, PhotobaseProtocol.FavoriteTag)))
        assertFalse(PhotoGallery.Library.holds(photo(ArchivalStatus.Archived)))
    }

    @Test
    fun everyGalleryTheLibraryOpensIsFoundByItsKey() {
        for (gallery in PhotoGallery.away) assertEquals(gallery, PhotoGallery.ofKey(gallery.key))
        assertEquals(null, PhotoGallery.ofKey(PhotoGallery.Library.key), "the library is the Photos tab, not a route of its own")
        val album = PhotoGallery.Album(Uuid.random())
        assertEquals(album, PhotoGallery.ofKey(album.key))
        assertEquals(null, PhotoGallery.ofKey("album-not-an-id"))
        val folder = PhotoGallery.PhoneFolder(Uuid.random())
        assertEquals(folder, PhotoGallery.ofKey(folder.key))
    }

    @Test
    fun anAlbumHoldsThePhotosCarryingItsIdOfTheLibraryAndTheArchive() {
        val album = PhotoGallery.Album(Uuid.random())
        assertTrue(album.holds(photo(ArchivalStatus.Archived, album.id)))
        assertFalse(album.holds(photo(ArchivalStatus.Removed, album.id)))
        assertFalse(album.holds(photo(ArchivalStatus.None, PhotobaseProtocol.FavoriteTag)))
    }

    private fun HomebaseFile.inGroup(group: Uuid) = copy(fileMetadata = fileMetadata.copy(appData = fileMetadata.appData.copy(groupId = group)))

    @Test
    fun aPhoneFoldersPhotoIsInItsFolderNotOnTheTimelineAndKeepsItsHeartsAndAlbums() {
        val folder = PhotoGallery.PhoneFolder(Uuid.random())
        val album = PhotoGallery.Album(Uuid.random())
        val inFolder = photo(ArchivalStatus(10), album.id, PhotobaseProtocol.FavoriteTag).inGroup(folder.id)

        assertTrue(folder.holds(inFolder))
        assertFalse(PhotoGallery.Library.holds(inFolder), "not on the timeline")
        assertFalse(PhotoGallery.RecentlyAdded.holds(inFolder.addedAt(Clock.System.now().toEpochMilliseconds())))
        assertTrue(album.holds(inFolder))
        assertTrue(PhotoGallery.Favorites.holds(inFolder))
        assertFalse(folder.holds(photo(ArchivalStatus(10)).inGroup(Uuid.random())), "another folder's")
        assertFalse(folder.holds(photo(ArchivalStatus(10), folder.id)), "a tag is no folder")
        assertFalse(folder.holds(photo(ArchivalStatus.None).inGroup(folder.id)), "moved to the timeline")
        assertFalse(folder.holds(photo(ArchivalStatus(11)).inGroup(folder.id)), "archived")
    }

    @Test
    fun theArchiveAndTheBinHoldAPhoneFoldersPhotosAndAnAppsCopiesToo() {
        assertTrue(PhotoGallery.Archive.holds(photo(ArchivalStatus(11))))
        assertTrue(PhotoGallery.Bin.holds(photo(ArchivalStatus(12))))
        assertTrue(PhotoGallery.Archive.holds(photo(ArchivalStatus(21))))
        assertTrue(PhotoGallery.Bin.holds(photo(ArchivalStatus(22))))
        assertFalse(PhotoGallery.Bin.holds(photo(ArchivalStatus(11))))
        assertEquals(PhotoFilter.Shelf(listOf(2L, 12L, 22L)), PhotoGallery.Bin.filter)
        assertEquals(PhotoFilter.Shelf(listOf(0L)), PhotoGallery.Library.filter)
    }

    @Test
    fun anAppsCopyIsInItsAlbumsNotOnTheTimeline() {
        val album = PhotoGallery.Album(Uuid.random())
        val copy = photo(ArchivalStatus(20), album.id, PhotobaseProtocol.FavoriteTag)

        assertTrue(album.holds(copy))
        assertTrue(album.holds(photo(ArchivalStatus(21), album.id)), "archived")
        assertFalse(album.holds(photo(ArchivalStatus(22), album.id)), "binned")
        assertTrue(PhotoGallery.Favorites.holds(copy))
        assertFalse(PhotoGallery.Library.holds(copy), "not on the timeline")
        assertFalse(PhotoGallery.RecentlyAdded.holds(copy.addedAt(Clock.System.now().toEpochMilliseconds())))
        assertEquals(PhotoFilter.Tagged(album.id, listOf(0L, 10L, 20L, 1L, 11L, 21L)), album.filter)
    }
}
