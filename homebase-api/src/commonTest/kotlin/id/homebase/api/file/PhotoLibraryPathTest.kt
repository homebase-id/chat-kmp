package id.homebase.api.file

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PhotoLibraryPathTest {
    private val id = "6F0B8D5C-1A2B-4C3D-8E9F-0123456789AB/L0/001"

    @Test
    fun aLocalIdentifierNamesItself() = assertEquals(id, photoLibraryAssetId(id))

    @Test
    fun aPhUriNamesWhatFollowsTheScheme() = assertEquals(id, photoLibraryAssetId("ph://$id"))

    @Test
    fun aFilePathWithAnL0FolderIsAFile() {
        assertNull(photoLibraryAssetId("/var/mobile/tmp/L0/001"))
        assertNull(photoLibraryAssetId("/var/mobile/tmp/$id"))
        assertNull(photoLibraryAssetId("library/A/L0/001"))
    }

    @Test
    fun otherSchemesAreNotTheLibrary() {
        assertNull(photoLibraryAssetId("content://media/external/video/media/12"))
        assertNull(photoLibraryAssetId("file:///var/mobile/$id"))
    }
}
