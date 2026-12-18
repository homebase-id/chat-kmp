package id.homebase.core.ui.screens.moments

import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import id.homebase.chat.moments.momentHeroKey
import id.homebase.core.ui.navigation.LocalNavAnimatedVisibilityScope
import id.homebase.core.ui.navigation.SharedTransitionHost
import id.homebase.core.ui.navigation.navSharedBounds
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

@OptIn(ExperimentalTestApi::class)
class MomentHeroMorphTest {
    private val momentId = Uuid.random()

    /** The moment screen's bounds at the start, part way through, and at the end of opening it from the chat. */
    private fun opening(hero: Boolean): List<Rect> {
        val seen = mutableListOf<Rect>()
        runComposeUiTest {
            lateinit var nav: NavHostController
            setContent {
                nav = rememberNavController()
                MaterialTheme {
                    SharedTransitionHost(nav) {
                        NavHost(
                            navController = nav,
                            startDestination = "chat",
                            enterTransition = { fadeIn(tween(1000)) },
                            exitTransition = { fadeOut(tween(1000)) },
                        ) {
                            composable("chat") {
                                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                                    val shared = if (hero) Modifier.navSharedBounds(momentHeroKey(momentId)) else Modifier
                                    Box(Modifier.offset(200.dp, 400.dp).size(56.dp, 28.dp).then(shared))
                                }
                            }
                            composable("moment") {
                                CompositionLocalProvider(LocalNavAnimatedVisibilityScope provides this) {
                                    val shared = if (hero) Modifier.navSharedBounds(momentHeroKey(momentId)) else Modifier
                                    Box(Modifier.fillMaxSize().then(shared)) { Box(Modifier.fillMaxSize().testTag("moment")) }
                                }
                            }
                        }
                    }
                }
            }
            waitForIdle()
            mainClock.autoAdvance = false
            runOnIdle { nav.navigate("moment") }
            mainClock.advanceTimeByFrame()
            mainClock.advanceTimeByFrame()
            seen += onAllNodesWithTag("moment").fetchSemanticsNodes().single().boundsInRoot
            mainClock.advanceTimeBy(400)
            seen += onAllNodesWithTag("moment").fetchSemanticsNodes().single().boundsInRoot
            mainClock.autoAdvance = true
            waitForIdle()
            seen += onAllNodesWithTag("moment").fetchSemanticsNodes().single().boundsInRoot
        }
        return seen
    }

    @Test
    fun theMomentGrowsOutOfTheChatsThumbnail() {
        val (start, mid, end) = opening(hero = true)
        assertTrue(start.width < end.width / 2 && start.top > end.top, "starts near the thumbnail: $start vs $end")
        assertTrue(mid.width > start.width && mid.width < end.width, "grows: $start, $mid, $end")
    }

    @Test
    fun withoutTheHeroTheMomentIsFullSizeFromTheFirstFrame() {
        val (start, _, end) = opening(hero = false)
        assertTrue(start == end, "control: $start vs $end")
    }
}
