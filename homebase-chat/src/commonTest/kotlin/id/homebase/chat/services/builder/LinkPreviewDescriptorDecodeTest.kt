package id.homebase.chat.services.builder

import id.homebase.api.client.link.imageBytes
import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkPreviewDescriptorDecodeTest {

    @Test
    fun aNullDescriptionDecodesAsEmpty() {
        val json = """[{"url":"https://example.com","hasImage":false,"description":null,"title":"Example Domain"}]"""

        val descriptor = OdinSystemSerializer.deserialize<List<LinkPreviewDescriptor>>(json).single()

        assertEquals("", descriptor.description)
        assertEquals("Example Domain", descriptor.title)
    }

    @Test
    fun aDescriptorWithoutTextDecodes() {
        val json = """[{"url":"https://example.com","hasImage":true,"imageWidth":1200,"imageHeight":630}]"""

        val descriptor = OdinSystemSerializer.deserialize<List<LinkPreviewDescriptor>>(json).single()

        assertEquals("", descriptor.title)
        assertEquals("", descriptor.description)
    }

    @Test
    fun aWebJsonPayloadGivesTheMatchingPreviewAndItsImage() {
        val json = """[{"url":"https://example.com","title":"Example Domain","description":"","imageUrl":null},""" +
            """{"url":"https://github.com/homebase-id","title":"Github","description":"21 repositories",""" +
            """"imageUrl":"data:image/png;base64,iVBORw0K","imageWidth":1200,"imageHeight":600}]"""

        val preview = linkPreviewInJsonPayload(json, "https://github.com/homebase-id")!!

        assertEquals("Github", preview.title)
        assertEquals("21 repositories", preview.description)
        assertContentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A), preview.imageBytes())
        assertNull(linkPreviewInJsonPayload(json, "https://example.com")!!.imageBytes())
    }

    @Test
    fun aWebPreviewWithoutATitleParses() {
        val preview = linkPreviewInJsonPayload("""[{"url":"https://example.com"}]""", "https://example.com")

        assertEquals("", preview?.title)
    }
}
