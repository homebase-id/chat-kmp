package id.homebase.chat.services.builder

import id.homebase.api.client.drives.files.PayloadDescriptor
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

    @Test
    fun aStoredDescriptorShowsItsEntitiesDecoded() {
        val json = """[{"url":"https://github.com","hasImage":false,"title":"R&amp;D","description":"A post&#39;s &quot;reaction&quot;"}]"""

        val descriptor = PayloadDescriptor(key = "link", descriptorContent = json).linkPreviews()!!.single()

        assertEquals("R&D", descriptor.title)
        assertEquals("A post's \"reaction\"", descriptor.description)
    }

    @Test
    fun aWebJsonPayloadShowsItsEntitiesDecoded() {
        val json = """[{"url":"https://github.com","title":"Tom&#x27;s","description":"Didn&#39;t &amp; won&apos;t"}]"""

        val preview = linkPreviewInJsonPayload(json, "https://github.com")!!

        assertEquals("Tom's", preview.title)
        assertEquals("Didn't & won't", preview.description)
    }
}
