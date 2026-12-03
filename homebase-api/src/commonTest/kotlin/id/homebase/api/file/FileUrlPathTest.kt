package id.homebase.api.file

import kotlin.test.Test
import kotlin.test.assertEquals

class FileUrlPathTest {
    @Test
    fun aPlainPathIsItself() {
        assertEquals("/var/mobile/a b.mov", plainFilePath("/var/mobile/a b.mov"))
        assertEquals("6F0B8D5C-1A2B-4C3D-8E9F-0123456789AB/L0/001", plainFilePath("6F0B8D5C-1A2B-4C3D-8E9F-0123456789AB/L0/001"))
    }

    @Test
    fun anEncodedUrlIsDecoded() {
        assertEquals("/var/mobile/a b.mov", plainFilePath("file:///var/mobile/a%20b.mov"))
        assertEquals("/var/mobile/café #1?.mov", plainFilePath("file:///var/mobile/caf%C3%A9%20%231%3F.mov"))
    }

    @Test
    fun anUnencodedUrlIsTakenAsWritten() {
        assertEquals("/var/mobile/a b #1?.mov", plainFilePath("file:///var/mobile/a b #1?.mov"))
        assertEquals("/var/mobile/100%.mov", plainFilePath("file:///var/mobile/100%.mov"))
    }

    @Test
    fun escapesThatArentUtf8AreTakenAsWritten() =
        assertEquals("/var/mobile/caf%E9.mov", plainFilePath("file:///var/mobile/caf%E9.mov"))

    @Test
    fun theHostIsNotPartOfThePath() {
        assertEquals("/var/mobile/a.mov", plainFilePath("file://localhost/var/mobile/a.mov"))
        assertEquals("/var/mobile/a.mov", plainFilePath("file://somehost/var/mobile/a.mov"))
        assertEquals("/var/mobile/a b.mov", plainFilePath("file:/var/mobile/a%20b.mov"))
    }
}
