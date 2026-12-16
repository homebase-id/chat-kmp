package id.homebase.api.file

import kotlin.test.Test
import kotlin.test.assertEquals

class ContentTypesTest {

    // Issue #905: a gallery pick whose filename lacks a usable extension must still
    // resolve to its real image type when the platform MIME type is available,
    // instead of falling through to application/octet-stream (which renders as a file).
    @Test
    fun platformMimeTypeWinsOverExtensionlessFilename() {
        assertEquals(
            "image/jpeg",
            resolveContentType(fileName = "IMG_1234", platformMimeType = "image/jpeg"),
        )
    }

    @Test
    fun fallsBackToExtensionWhenPlatformMimeIsMissing() {
        assertEquals("image/png", resolveContentType(fileName = "photo.png", platformMimeType = null))
    }

    @Test
    fun genericOctetStreamPlatformMimeIsIgnoredInFavourOfExtension() {
        assertEquals(
            "image/png",
            resolveContentType(fileName = "photo.png", platformMimeType = "application/octet-stream"),
        )
    }

    // Receivers name the copy by the type, and iOS decodes by the name.
    @Test
    fun voiceNoteExtensionsTypeAsTheirOwnFormat() {
        assertEquals("audio/mp4", detectContentTypeFromExtensionOrHint("recording-1.m4a"))
        assertEquals("m4a", extensionForContentType("audio/mp4"))
        assertEquals("audio/wav", detectContentTypeFromExtensionOrHint("recording-1.wav"))
        assertEquals("wav", extensionForContentType("audio/wav"))
    }

    private fun isoFile(brand: String) = byteArrayOf(0, 0, 0, 24) + "ftyp$brand".encodeToByteArray() + ByteArray(12)

    @Test
    fun aVideoTheLibraryGaveNoTypeIsTypedByItsContainersBrand() {
        assertEquals("video/quicktime", videoContentTypeFromBytes(isoFile("qt  ")))
        assertEquals("video/mp4", videoContentTypeFromBytes(isoFile("isom")))
        assertEquals("video/mp4", videoContentTypeFromBytes(isoFile("mp42")))
        assertEquals("application/octet-stream", videoContentTypeFromBytes(isoFile("heic")), "a HEIF image isn't a video")
        assertEquals("video/3gpp", videoContentTypeFromBytes(isoFile("3gp4")))
        val miaf = byteArrayOf(0, 0, 0, 24) + "ftypmiaf".encodeToByteArray() + byteArrayOf(0, 0, 0, 0) + "heicmif1".encodeToByteArray() + ByteArray(8)
        assertEquals("application/octet-stream", videoContentTypeFromBytes(miaf), "an image brand among the compatible ones")
        val oldQuickTime = byteArrayOf(0, 0, 0, 8) + "wide".encodeToByteArray() + byteArrayOf(0, 0, 0, 16) + "mdat".encodeToByteArray() + ByteArray(8)
        assertEquals("video/quicktime", videoContentTypeFromBytes(oldQuickTime), "a QuickTime file with no ftyp")
        assertEquals("application/octet-stream", videoContentTypeFromBytes("not a video at all".encodeToByteArray()))
        assertEquals("application/octet-stream", videoContentTypeFromBytes(ByteArray(4)))
        val hugeBox = byteArrayOf(0, 0, 0, 8) + "wide".encodeToByteArray() + byteArrayOf(0x7F, -1, -1, -1) + "free".encodeToByteArray() + ByteArray(8)
        assertEquals("application/octet-stream", videoContentTypeFromBytes(hugeBox), "a box size that would overflow the offset")
    }

    @Test
    fun anAudioFileIsTypedByItsContainer() {
        assertEquals("audio/mp4", audioContentTypeFromBytes(isoFile("M4A ")))
        assertEquals("audio/mp4", audioContentTypeFromBytes(isoFile("isom")))
        val wav = "RIFF".encodeToByteArray() + ByteArray(4) + "WAVEfmt ".encodeToByteArray()
        assertEquals("audio/wav", audioContentTypeFromBytes(wav))
        assertEquals("application/octet-stream", audioContentTypeFromBytes("ID3".encodeToByteArray() + ByteArray(16)))
        assertEquals("application/octet-stream", audioContentTypeFromBytes(ByteArray(4)))
    }

    @Test
    fun returnsOctetStreamWhenNothingIsResolvable() {
        assertEquals(
            "application/octet-stream",
            resolveContentType(fileName = "IMG_1234", platformMimeType = null),
        )
    }
}
