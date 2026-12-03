package id.homebase.core.util

import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import kotlin.test.Test
import kotlin.test.assertEquals

class AdaptiveLayoutTest {
    private fun twoPane(widthDp: Float, heightDp: Float) =
        WindowSizeClass.BREAKPOINTS_V1.computeWindowSizeClass(widthDp, heightDp).isTwoPane()

    @Test fun phoneLandscapeKeepsOnePane() = assertEquals(false, twoPane(852f, 393f))

    @Test fun phonePortraitKeepsOnePane() = assertEquals(false, twoPane(393f, 852f))

    @Test fun tabletGetsTwoPanes() = assertEquals(true, twoPane(1024f, 768f))

    @Test fun desktopGetsTwoPanes() = assertEquals(true, twoPane(1280f, 800f))
}
