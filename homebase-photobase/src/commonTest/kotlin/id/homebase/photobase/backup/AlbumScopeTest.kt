package id.homebase.photobase.backup

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AlbumScopeTest {
    @Test
    fun nothingChosenIsTheCameraRollAsSavedSettingsMean() {
        assertEquals(AlbumScope(all = false, camera = true, albumIds = emptySet()), AlbumScope.of(emptySet()))
    }

    @Test
    fun theCameraRollAndOtherAlbumsAreChosenTogetherAndEachCanBeUnticked() {
        val withAlbum = toggleBackupAlbum(emptySet(), "scroll")
        assertEquals(setOf(AlbumScope.CAMERA, "scroll"), withAlbum)
        val scope = AlbumScope.of(withAlbum)
        assertTrue(scope.camera)
        assertFalse(scope.all)
        assertEquals(setOf("scroll"), scope.albumIds)
        assertEquals(setOf("scroll"), toggleBackupAlbum(withAlbum, AlbumScope.CAMERA))
    }

    @Test
    fun theChoiceIsNeverEmptyAndTheCameraRollAloneIsStoredAsBefore() {
        assertEquals(emptySet(), toggleBackupAlbum(setOf("scroll"), "scroll"))
        assertEquals(emptySet(), toggleBackupAlbum(emptySet(), AlbumScope.CAMERA))
        assertEquals(emptySet(), toggleBackupAlbum(setOf(AlbumScope.CAMERA, "scroll"), "scroll"))
    }

    @Test
    fun allAlbumsCoversEverythingAndUntickingItGivesTheEarlierChoiceBack() {
        val all = toggleBackupAlbum(setOf("scroll"), AlbumScope.ALL)
        assertTrue(AlbumScope.of(all).all)
        assertEquals(setOf("scroll"), toggleBackupAlbum(all, AlbumScope.ALL))
    }

    @Test
    fun allAlbumsCoverEverythingAndTheCameraRollDoesOnlyWhereItHoldsEveryAlbum() {
        assertTrue(AlbumScope.of(setOf(AlbumScope.ALL)).coversAll(cameraCoversAllAlbums = false))
        assertTrue(AlbumScope.of(emptySet()).coversAll(cameraCoversAllAlbums = true))
        assertFalse(AlbumScope.of(emptySet()).coversAll(cameraCoversAllAlbums = false))
        assertFalse(AlbumScope.of(setOf("scroll")).coversAll(cameraCoversAllAlbums = true))
    }

    @Test
    fun whereTheCameraRollHoldsEveryAlbumCameraAndAlbumsAreEitherOr() {
        val onlyScroll = toggleBackupAlbum(emptySet(), "scroll", cameraCoversAllAlbums = true)
        assertEquals(setOf("scroll"), onlyScroll)
        assertEquals(setOf("scroll", "trips"), toggleBackupAlbum(onlyScroll, "trips", cameraCoversAllAlbums = true))
        assertEquals(emptySet(), toggleBackupAlbum(setOf("scroll", "trips"), AlbumScope.CAMERA, cameraCoversAllAlbums = true))
        assertEquals(emptySet(), toggleBackupAlbum(onlyScroll, "scroll", cameraCoversAllAlbums = true))
        assertEquals(emptySet(), toggleBackupAlbum(emptySet(), AlbumScope.CAMERA, cameraCoversAllAlbums = true))
    }
}
