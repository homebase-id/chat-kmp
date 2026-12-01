package id.homebase.core.ui.screens.feed.widget

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.feed.services.EmbeddedPost
import id.homebase.core.ui.theme.HomebaseTheme
import kotlin.test.Test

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
    }
}
