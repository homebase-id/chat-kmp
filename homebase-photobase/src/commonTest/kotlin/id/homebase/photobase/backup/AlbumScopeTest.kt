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

    private val download = DeviceAlbum("download", "Download", 5)
    private val pictures = DeviceAlbum("pictures", "Pictures", 9)
    private val empty = DeviceAlbum("empty", "Empty", 0)

    @Test
    fun byDefaultOnlyTheCameraRollIsBackedUpAndEveryOtherFolderIsLeftOutWithItsCount() {
        val leftOut = albumsLeftOut(emptySet(), listOf(download, pictures, empty), cameraCoversAllAlbums = false)
        assertEquals(listOf(download, pictures), leftOut)
        assertEquals(14, leftOut.sumOf { it.itemCount })
    }

    @Test
    fun aChosenFolderIsNoLongerLeftOutAndAllAlbumsLeavesNothingOut() {
        assertEquals(listOf(pictures), albumsLeftOut(setOf(AlbumScope.CAMERA, "download"), listOf(download, pictures), cameraCoversAllAlbums = false))
        assertEquals(emptyList(), albumsLeftOut(setOf(AlbumScope.ALL), listOf(download, pictures), cameraCoversAllAlbums = false))
    }

    @Test
    fun whereTheCameraRollHoldsEveryAlbumNothingIsCountedAsLeftOut() {
        assertEquals(emptyList(), albumsLeftOut(emptySet(), listOf(download), cameraCoversAllAlbums = true))
        assertEquals(emptyList(), albumsLeftOut(setOf("pictures"), listOf(download), cameraCoversAllAlbums = true))
    }

    // Narrowing the choice marks photos deleted on the device; adding must only ever widen it.
    @Test
    fun addingAFolderKeepsTheCameraRollAndTheRestOfTheChoice() {
        assertEquals(setOf(AlbumScope.CAMERA, "download"), addBackupAlbum(emptySet(), "download"))
        assertEquals(setOf(AlbumScope.CAMERA, "download", "pictures"), addBackupAlbum(setOf(AlbumScope.CAMERA, "download"), "pictures"))
        assertEquals(setOf("download", "pictures"), addBackupAlbum(setOf("download"), "pictures"))
        assertEquals(setOf(AlbumScope.CAMERA, "download"), addBackupAlbum(setOf(AlbumScope.CAMERA, "download"), "download"))
    }
}
