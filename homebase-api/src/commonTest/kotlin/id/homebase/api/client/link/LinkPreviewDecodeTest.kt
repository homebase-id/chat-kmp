package id.homebase.api.client.link

import id.homebase.api.serialization.OdinSystemSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LinkPreviewDecodeTest {

    @Test
    fun aPageWithNoDescriptionDecodes() {
        val json = """{"title":"Example Domain","description":null,"imageUrl":null,"imageWidth":null,"imageHeight":null,"url":"https://example.com","type":null}"""

        val preview = OdinSystemSerializer.deserialize<LinkPreview>(json)

        assertEquals("Example Domain", preview.title)
        assertEquals("", preview.description)
        assertNull(preview.imageUrl)
    }
}
