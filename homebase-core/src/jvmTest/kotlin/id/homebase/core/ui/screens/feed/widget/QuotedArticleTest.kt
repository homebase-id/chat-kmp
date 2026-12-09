package id.homebase.core.ui.screens.feed.widget

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.feed.services.PostType
import id.homebase.core.feed.services.PrimaryMediaFile
import id.homebase.core.ui.theme.HomebaseTheme
import id.homebase.resources.MR
import id.homebase.resources.feed_article_label
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class QuotedArticleTest {

    @Test
    fun aQuotedArticleShowsItsSummaryUnderTheTitle() = runDesktopComposeUiTest(411, 820) {
        val embedded = OdinSystemSerializer.deserialize<EmbeddedPost>(
            """
                {
                  "type": "Article",
                  "caption": "How the online Journal MCP works",
                  "abstract": "A tour of the server that lets an assistant read and write your notes."
                }
            """.trimIndent(),
        )

        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                QuotedPost(embedded = embedded, authorName = null)
            }
        }

        onNodeWithText("How the online Journal MCP works").assertExists()
        onNodeWithText("A tour of the server that lets an assistant read and write your notes.").assertExists()
        onNodeWithText(runBlocking { getString(MR.string.feed_article_label) }).assertExists()
    }

    @Test
    fun aQuotedArticleWithNoTitleStillShowsItsSummary() = runDesktopComposeUiTest(411, 820) {
        val embedded = EmbeddedPost(type = PostType.Article, abstract = "Only an abstract here.")

        setContent {
            HomebaseTheme(darkTheme = false, followsSystemTheme = false) {
                QuotedPost(embedded = embedded, authorName = null)
            }
        }

        onNodeWithText("Only an abstract here.").assertExists()
    }

    @Test
    fun aQuotedArticleWithNoCoverShowsNoneOfItsInlineImages() {
        val embedded = EmbeddedPost(
            type = PostType.Article,
            payloads = listOf(image("pst_mdi_00"), image("pst_mdi_01"), image("pst_mdi_02")),
        )

        assertEquals(emptyList(), embedded.quotedMedia())
    }

    @Test
    fun aQuotedArticleShowsOnlyItsCover() {
        val embedded = EmbeddedPost(
            type = PostType.Article,
            payloads = listOf(image("pst_mdi_00"), image("pst_mdi_01"), image("pst_mdi_02")),
            primaryMediaFile = PrimaryMediaFile(fileKey = "pst_mdi_02", type = "image"),
        )

        assertEquals(listOf("pst_mdi_02"), embedded.quotedMedia().map { it.key })
    }

    @Test
    fun aQuotedArticlesCoverNeedNotCarryTheMediaPrefix() {
        val embedded = EmbeddedPost(
            type = PostType.Article,
            payloads = listOf(image("pst_mdi_00"), image("hdr")),
            primaryMediaFile = PrimaryMediaFile(fileKey = "hdr", type = "image"),
        )

        assertEquals(listOf("hdr"), embedded.quotedMedia().map { it.key })
    }

    private fun image(key: String) = PayloadDescriptor(key = key, contentType = "image/webp")
}
