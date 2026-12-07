package id.homebase.api.file

import io.github.vinceglb.filekit.PlatformFile
import kotlin.test.Test
import kotlin.test.assertEquals

class IosGalleryPathTest {
    // IOSGalleryManager hands a pick over as PlatformFile(localIdentifier); senders read it back with toString().
    @Test
    fun aGalleryPickStillNamesItsAsset() {
        val id = "6F0B8D5C-1A2B-4C3D-8E9F-0123456789AB/L0/001"
        assertEquals(id, photoLibraryAssetId(PlatformFile(id).toString()))
    }
}
