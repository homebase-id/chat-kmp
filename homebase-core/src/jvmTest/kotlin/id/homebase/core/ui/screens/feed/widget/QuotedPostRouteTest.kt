package id.homebase.core.ui.screens.feed.widget

import id.homebase.api.common.OdinId
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.ui.navigation.Route
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class QuotedPostRouteTest {

    private val author = OdinId("frodo.example")
    private val gtid = Uuid.random()
    private val channel = Uuid.random()
    private val embed = EmbeddedPost(
        authorOdinId = author.domainName,
        channelId = channel.toString(),
        fileId = Uuid.random().toString(),
        globalTransitId = gtid.toString(),
    )

    @Test
    fun aQuotedPostOpensByItsGlobalTransitIdOnTheAuthorsChannel() {
        assertEquals(
            Route.PostDetail(gtid.toString(), author.domainName, channel.toString(), "https://frodo.example/posts/x"),
            embed.detailRoute(author, "https://frodo.example/posts/x"),
        )
    }

    @Test
    fun anEmbedThatCantNameThePostHasNoRoute() {
        assertNull(embed.copy(globalTransitId = null).detailRoute(author, null))
        assertNull(embed.copy(channelId = "not-a-uuid").detailRoute(author, null))
        assertNull(embed.detailRoute(null, null))
    }
}
