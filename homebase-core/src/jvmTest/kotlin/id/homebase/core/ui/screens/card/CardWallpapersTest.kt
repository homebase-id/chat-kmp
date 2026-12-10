package id.homebase.core.ui.screens.card

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CardWallpapersTest {
    @Test
    fun everyWallpaperReadsAtLeastStrongAndADimItCannotReadShowsTheNextOne() {
        for (w in CARD_WALLPAPERS) {
            assertTrue(CardBackgrounds.DIMS.last() in w.readableDims, w.id)
            assertEquals(w.readableDims.first(), w.shownDim(CardBackgrounds.DIMS.first()), w.id)
        }
        val pool = wallpaperOf("pool")!!
        assertEquals(listOf("medium", "strong"), pool.readableDims)
        assertEquals("medium", pool.shownDim("light"))
        assertEquals("medium", pool.shownDim(null))
    }

    @Test
    fun idsAreUniqueAndEachHasABundledThumbnail() {
        assertEquals(CARD_WALLPAPERS.size, CARD_WALLPAPERS.map { it.id }.toSet().size)
        for (w in CARD_WALLPAPERS) {
            val thumb = File("../homebase-common/src/commonMain/composeResources/drawable/card_wallpaper_${w.id}.webp")
            assertTrue(thumb.length() in 1..8_000, "${w.id}: ${thumb.length()} bytes")
        }
    }
}
