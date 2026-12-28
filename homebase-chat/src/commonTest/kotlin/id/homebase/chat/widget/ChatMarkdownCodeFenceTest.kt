package id.homebase.chat.widget

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class ChatMarkdownCodeFenceTest {

    private fun ComposeUiTest.assertShows(content: String, vararg blocks: String) {
        setContent { ChatMarkdown(content = content) }
        blocks.forEach { onNodeWithText(it).assertIsDisplayed() }
    }

    @Test
    fun closedBlockShowsEveryLine() = runComposeUiTest {
        assertShows("```\none\ntwo\nthree\n```", "one\ntwo\nthree")
    }

    @Test
    fun unclosedBlockShowsEveryLine() = runComposeUiTest {
        assertShows("```\none\ntwo\nthree", "one\ntwo\nthree")
    }

    @Test
    fun backticksAfterTheLastLineAreCodeAndDoNotCloseTheBlock() = runComposeUiTest {
        assertShows("```\none\ntwo\nthree```", "one\ntwo\nthree```")
    }

    @Test
    fun textAfterAClosedBlockIsNormalText() = runComposeUiTest {
        assertShows("```\none\ntwo\n```\nafter", "one\ntwo", "after")
    }

    @Test
    fun unclosedBlockWithALanguageShowsEveryLine() = runComposeUiTest {
        assertShows("```kotlin\none\ntwo\nthree", "one\ntwo\nthree")
    }

    @Test
    fun unclosedTildeBlockShowsEveryLine() = runComposeUiTest {
        assertShows("~~~\none\ntwo\n```", "one\ntwo\n```")
    }

    @Test
    fun unclosedBlockInAQuoteShowsEveryLine() = runComposeUiTest {
        assertShows("> ```\n> one\n> two", "one\ntwo")
    }

    @Test
    fun blockWithoutCodeShowsItsSource() {
        for (content in listOf("```", "```kotlin", "```\n```", "~~~")) {
            runComposeUiTest { assertShows(content, content) }
        }
    }
}
