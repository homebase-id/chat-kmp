@file:OptIn(ExperimentalTestApi::class)

package id.homebase.core.ui.screens.contactbook.components

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.core.ui.screens.contactbook.ReviewCircleGroups
import id.homebase.core.ui.screens.contactbook.detail.AccessChange
import id.homebase.core.ui.screens.contactbook.detail.AccessEditState
import id.homebase.core.ui.screens.contactbook.detail.AccessFailure
import id.homebase.core.ui.screens.contactbook.detail.ContactCircleUi
import id.homebase.core.ui.screens.contactbook.detail.on
import kotlin.test.Test
import kotlin.test.assertEquals

class ChangeAccessContentTest {

    private fun circle(id: String, name: String, disabled: Boolean = false) =
        ContactCircleUi(id = id, name = name, pending = false, disabled = disabled)

    private val groups = ReviewCircleGroups(
        yours = listOf(circle("aa", "Friends"), circle("bb", "Family"), circle("cc", "Old", disabled = true)),
        appDefaults = listOf(circle("dd", "Moments")),
    )

    private val sent = mutableListOf<AccessChange>()

    private fun ComposeUiTest.open(initial: AccessEditState, unlisted: List<String> = emptyList()) {
        var state by mutableStateOf(initial)
        setContent {
            MaterialTheme {
                ChangeAccessContent(
                    displayName = "Sam",
                    odinId = "sam.homebase.id",
                    avatar = null,
                    groups = groups,
                    unlistedCircles = unlisted,
                    connectedAtMs = null,
                    introducedBy = null,
                    state = state,
                    onAction = { action ->
                        val (next, change) = state.on(action)
                        next?.let { state = it }
                        change?.let { sent += it }
                    },
                    onNewCircle = {},
                    onCancel = {},
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            }
        }
    }

    private fun ComposeUiTest.switch(name: String) = onNode(isToggleable() and hasText(name))

    @Test
    fun itOpensOnTheTwoChoicesAndTheListShowsWhatTheyHave() = runComposeUiTest {
        open(AccessEditState(held = setOf("aa", "cc")))
        onNodeWithText("Just chat").assertExists()
        onAllNodesWithText("Current").assertCountEquals(1)
        onNodeWithText("Choose access").performClick()

        switch("Friends").assertIsOn()
        switch("Family").assertIsOff()
        switch("Moments").assertIsOff()
        switch("Old").assertIsOn().assertIsEnabled()
        onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test
    fun switchingOffACircleAsksNamingItThenSendsOnlyThat() = runComposeUiTest {
        open(AccessEditState(held = setOf("aa", "bb"), showingCircles = true))
        switch("Friends").performScrollTo().performClick()
        onNodeWithText("Save").performScrollTo().performClick()

        onNode(hasText("Friends", substring = true) and hasText("taken out", substring = true)).assertExists()
        assertEquals(emptyList(), sent)
        onNode(hasText("Remove") and hasAnyAncestor(isDialog())).performClick()
        assertEquals(listOf(AccessChange(remove = setOf("aa"))), sent)
    }

    @Test
    fun aCircleTheSheetDoesntListIsNamedInsteadOfClaimingOnlyThePublicProfile() = runComposeUiTest {
        open(AccessEditState(), unlisted = listOf("Vault", ""))
        onNodeWithText("Vault, Unnamed circle", substring = true).assertExists()
        onAllNodesWithText("public profile only", substring = true).assertCountEquals(0)
        onNodeWithText("Choose access").performClick()
        onNodeWithText("Vault, Unnamed circle", substring = true).assertExists()
        onAllNodesWithText("public profile only", substring = true).assertCountEquals(0)
    }

    @Test
    fun aFailureNamesTheCirclesAndTheReason() = runComposeUiTest {
        open(AccessEditState(held = setOf("aa"), failure = AccessFailure(listOf("Friends"), "Server says no.")))
        onNodeWithText("Couldn't change: Friends. Server says no.").assertExists()
    }
}
