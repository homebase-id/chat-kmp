package id.homebase.chat.services.builder

import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
