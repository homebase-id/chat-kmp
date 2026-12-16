package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertTrue

class PencilTintTest {
    private val accents = listOf(0xFF5E9E3AL, 0xFF3A9E5EL, 0xFF9E7A3AL, 0xFF3A7A9EL, 0xFF9E3A6AL, 0xFF7AB83AL)

    @Test
    fun midLuminanceAccentsKeepSevenToOneOnLightCards() {
        for (a in accents) {
            val tint = pencilTint(Color.White, Color(a))
            val ratio = contrastRatio(readableOn(tint), tint)
            assertTrue(ratio >= 7f, "accent ${a.toString(16)} gives $ratio")
        }
    }
}
