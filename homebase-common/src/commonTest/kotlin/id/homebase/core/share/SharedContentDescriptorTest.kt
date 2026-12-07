package id.homebase.core.share

import id.homebase.api.util.safeFileName
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SharedContentDescriptorTest {

    private fun descriptor(
        text: String?,
        url: String?,
        fileNames: List<String> = emptyList(),
    ) = SharedContentDescriptor(
        contentType = if (url != null) SharedContentType.URL else SharedContentType.TEXT,
        text = text,
        url = url,
        fileNames = fileNames,
        mimeTypes = fileNames.map { "image/jpeg" },
        targetConversationId = "c0ffee",
    )

    /**
     * The #1097 regression: iOS vends an empty `public.plain-text` next to the real
     * Google Maps link, so `text` is blank-but-not-null. A `text ?: url` fallback
     * returns that blank and sends an empty message while the link sits unused.
     */
    @Test
    fun blank_text_falls_through_to_url() {
        val mapsLink = "https://maps.app.goo.gl/abc123"
        assertEquals(mapsLink, descriptor(text = "", url = mapsLink).resolveMessageBody())
        assertEquals(mapsLink, descriptor(text = "   ", url = mapsLink).resolveMessageBody())
        assertEquals(mapsLink, descriptor(text = "\n", url = mapsLink).resolveMessageBody())
    }

    @Test
    fun absent_text_falls_through_to_url() {
        val link = "https://example.com"
        assertEquals(link, descriptor(text = null, url = link).resolveMessageBody())
    }

    /**
     * A caption must ride *with* its link, not replace it — Android sends the whole
     * EXTRA_TEXT (caption + link), and dropping the link here is the same data loss
     * as #1097 wearing a different hat.
     */
    @Test
    fun caption_and_url_are_sent_together() {
        assertEquals(
            "Taj Mahal\nhttps://maps.app.goo.gl/abc123",
            descriptor(text = "Taj Mahal", url = "https://maps.app.goo.gl/abc123").resolveMessageBody(),
        )
    }

    /** The common case: the host puts the link in the text too. Don't send it twice. */
    @Test
    fun url_already_present_in_text_is_not_duplicated() {
        val link = "https://maps.app.goo.gl/abc123"
        assertEquals("Taj Mahal $link", descriptor(text = "Taj Mahal $link", url = link).resolveMessageBody())
        assertEquals(link, descriptor(text = link, url = link).resolveMessageBody())
    }

    @Test
    fun plain_text_share_is_unaffected() {
        assertEquals("hello", descriptor(text = "hello", url = null).resolveMessageBody())
    }

    /** Nothing usable resolves to blank, which the caller turns into an error instead of a send. */
    @Test
    fun nothing_usable_resolves_blank() {
        assertEquals("", descriptor(text = null, url = null).resolveMessageBody())
        assertEquals("", descriptor(text = "  ", url = "  ").resolveMessageBody())
    }

    // --- never-send-empty guard -------------------------------------------------
    // The policy behind processPendingSharedContent's refusal branch. Sending a share
    // that resolved to nothing produces a blank bubble, which is silent data loss: the
    // sender believes they shared something. Refusing turns any future extraction miss
    // into a visible failure instead.

    /** The #1097 shape that reached users: nothing survived extraction. Must not send. */
    @Test
    fun share_with_nothing_usable_is_not_sendable() {
        assertFalse(descriptor(text = null, url = null).hasSendableContent())
        assertFalse(descriptor(text = "", url = null).hasSendableContent())
        assertFalse(descriptor(text = "   ", url = "  ").hasSendableContent())
    }

    /** A blank text next to a real link is sendable — the link is the content (#1097). */
    @Test
    fun blank_text_with_a_url_is_still_sendable() {
        assertTrue(descriptor(text = "", url = "https://maps.app.goo.gl/abc123").hasSendableContent())
    }

    /** Files carry no body text by design, so an image share must not be refused. */
    @Test
    fun file_only_share_is_sendable_without_any_text() {
        assertTrue(descriptor(text = null, url = null, fileNames = listOf("share_1.jpg")).hasSendableContent())
        assertTrue(descriptor(text = "  ", url = null, fileNames = listOf("share_1.jpg")).hasSendableContent())
    }

    @Test
    fun ordinary_text_share_is_sendable() {
        assertTrue(descriptor(text = "hello", url = null).hasSendableContent())
    }

    @Test
    fun old_single_target_descriptor_still_parses() {
        val old = """{"contentType":"IMAGE","fileNames":["a.jpg"],"mimeTypes":["image/jpeg"],"targetConversationId":"c0ffee"}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<SharedContentDescriptor>(old)
        assertEquals(listOf("c0ffee"), parsed.allTargetConversationIds())
    }

    @Test
    fun multi_target_descriptor_round_trips_in_order() {
        val json = Json { ignoreUnknownKeys = true }
        val original = descriptor(text = null, url = null, fileNames = listOf("v.mp4"))
            .copy(targetConversationId = "b", targetConversationIds = listOf("b", "a", "c"))
        val parsed = json.decodeFromString<SharedContentDescriptor>(
            json.encodeToString(SharedContentDescriptor.serializer(), original),
        )
        assertEquals(listOf("b", "a", "c"), parsed.allTargetConversationIds())
    }

    @Test
    fun old_descriptor_without_a_destination_defaults_to_chat() {
        val old = """{"contentType":"IMAGE","fileNames":["a.jpg"],"mimeTypes":["image/jpeg"],"targetConversationId":"c0ffee"}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<SharedContentDescriptor>(old)
        assertEquals(ShareDestination.Chat, parsed.destination)
    }

    @Test
    fun destination_round_trips() {
        val json = Json { ignoreUnknownKeys = true }
        ShareDestination.entries.forEach { destination ->
            val original = descriptor(text = "x", url = null).copy(destination = destination)
            val parsed = json.decodeFromString<SharedContentDescriptor>(
                json.encodeToString(SharedContentDescriptor.serializer(), original),
            )
            assertEquals(destination, parsed.destination)
        }
    }

    @Test
    fun swift_extension_descriptor_with_destination_parses() {
        val fromSwift = """{"contentType":"FILE","fileNames":["a.pdf"],"mimeTypes":["application/pdf"],"targetConversationId":"__moment__","targetConversationIds":[],"destination":"Filesync"}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<SharedContentDescriptor>(fromSwift)
        assertEquals(ShareDestination.Filesync, parsed.destination)
    }

    @Test
    fun cache_written_before_destinations_decodes_with_none_activated() {
        val old = """{"conversations":[],"updatedAt":1,"userDomain":"a.b","momentsActivated":true}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<ShareConversationCacheData>(old)
        assertEquals(emptyList(), parsed.activatedDestinations)
    }

    @Test
    fun cache_round_trips_activated_destinations() {
        val json = Json { ignoreUnknownKeys = true }
        val original = ShareConversationCacheData(
            conversations = emptyList(),
            updatedAt = 1,
            userDomain = "a.b",
            activatedDestinations = listOf(ShareDestination.Vault, ShareDestination.WebDrop),
        )
        val parsed = json.decodeFromString<ShareConversationCacheData>(json.encodeToString(original))
        assertEquals(listOf(ShareDestination.Vault, ShareDestination.WebDrop), parsed.activatedDestinations)
    }

    @Test
    fun only_activated_apps_with_a_share_flow_are_offered() {
        assertEquals(emptyList(), activatedShareDestinations(vault = false, filesync = false, feed = false, webDrop = false))
        assertEquals(
            listOf(ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed, ShareDestination.WebDrop),
            activatedShareDestinations(vault = true, filesync = true, feed = true, webDrop = true),
        )
        assertEquals(
            listOf(ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed),
            activatedShareDestinations(vault = true, filesync = true, feed = true, webDrop = false),
        )
        assertEquals(
            listOf(ShareDestination.Vault),
            activatedShareDestinations(vault = true, filesync = false, feed = false, webDrop = false),
        )
    }

    @Test
    fun swift_descriptor_names_each_file_by_its_cleaned_original_name() {
        val fromSwift = """{"contentType":"FILE","fileNames":["share_1_0.pdf","share_1_1.jpg","share_1_2.dat"],"mimeTypes":["application/pdf","image/jpeg","application/octet-stream"],"originalNames":["Q3: plan.pdf","../../IMG_1234.jpg",null],"targetConversationId":"c","targetConversationIds":["c"],"destination":"Chat"}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<SharedContentDescriptor>(fromSwift)
        assertEquals(safeFileName("Q3: plan.pdf"), parsed.originalName(0))
        assertEquals("IMG_1234.jpg", parsed.originalName(1))
        assertNull(parsed.originalName(2))
    }

    @Test
    fun descriptor_written_before_original_names_has_none() {
        val old = """{"contentType":"IMAGE","fileNames":["share_1_0.jpg"],"mimeTypes":["image/jpeg"],"targetConversationId":"c0ffee"}"""
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<SharedContentDescriptor>(old)
        assertNull(parsed.originalName(0))
    }
}
