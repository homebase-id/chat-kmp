package id.homebase.photobase.ui

import id.homebase.api.client.FailureKind
import id.homebase.api.sync.FirstSync
import kotlin.test.Test
import kotlin.test.assertEquals

class GalleryBodyTest {
    private fun body(firstSync: FirstSync, hasPhotos: Boolean = false, syncedSoFar: Int? = null) =
        galleryBody(hasPhotos, counted = true, PhotoGalleryUiState(librarySynced = true, syncedSoFar = syncedSoFar, firstSync = firstSync))

    @Test
    fun withNoPhotosItLoadsFailsOrIsEmptyAsTheFirstSyncSays() {
        assertEquals(GalleryBody.Loading, body(FirstSync.Running))
        assertEquals(GalleryBody.Syncing, body(FirstSync.Running, syncedSoFar = 3))
        assertEquals(GalleryBody.SyncFailed, body(FirstSync.Failed(FailureKind.Network)))
        assertEquals(GalleryBody.Empty, body(FirstSync.Ended))
        assertEquals(GalleryBody.Photos, body(FirstSync.Running, hasPhotos = true), "what's here already shows")
    }

    @Test
    fun aDriveThatNeverWaitsShowsAsBefore() {
        assertEquals(GalleryBody.Loading, galleryBody(hasPhotos = false, counted = false, PhotoGalleryUiState(librarySynced = true)))
        assertEquals(GalleryBody.CountFailed, galleryBody(hasPhotos = false, counted = false, PhotoGalleryUiState(librarySynced = true, countFailed = true)))
        assertEquals(GalleryBody.Loading, galleryBody(hasPhotos = false, counted = true, PhotoGalleryUiState()))
    }
}
