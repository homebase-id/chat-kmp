package id.homebase.core.ui.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class NavTransitionTouchTest {

    // As on a phone: Back on a chat's settings, then the second tap lands on the chat's own Back as it slides in.
    @Test
    fun a_tap_during_the_slide_reaches_neither_screen() = runComposeUiTest {
        lateinit var nav: NavHostController
        setContent {
            nav = rememberNavController()
            SharedTransitionHost(nav) {
                NavHost(
                    navController = nav,
                    startDestination = Route.ChatList,
                    popEnterTransition = { fadeIn(tween(1000)) },
                    popExitTransition = { fadeOut(tween(1000)) },
                ) {
                    composable<Route.ChatList> {
                        var chatOpen by remember { mutableStateOf(true) }
                        Box(Modifier.fillMaxSize()) {
                            if (chatOpen) Button(onClick = { chatOpen = false }) { Text("chat back") } else Text("chats")
                        }
                    }
                    composable<Route.Settings> { Box(Modifier.fillMaxSize()) { Text("settings") } }
                }
            }
        }
        runOnIdle { nav.navigate(Route.Settings) }
        waitForIdle()

        mainClock.autoAdvance = false
        runOnIdle { nav.popBackStack() }
        mainClock.advanceTimeBy(300)
        onNodeWithText("chat back").performClick()
        mainClock.autoAdvance = true
        waitForIdle()
        onNodeWithText("chat back").assertExists()

        onNodeWithText("chat back").performClick()
        waitForIdle()
        onNodeWithText("chats").assertExists()
    }
}
