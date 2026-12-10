package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import id.homebase.resources.card_wallpaper_aurora
import id.homebase.resources.card_wallpaper_borealis
import id.homebase.resources.card_wallpaper_bridge
import id.homebase.resources.card_wallpaper_clouds
import id.homebase.resources.card_wallpaper_concrete
import id.homebase.resources.card_wallpaper_dunes
import id.homebase.resources.card_wallpaper_dusk
import id.homebase.resources.card_wallpaper_ember
import id.homebase.resources.card_wallpaper_fern
import id.homebase.resources.card_wallpaper_grass
import id.homebase.resources.card_wallpaper_lagoon
import id.homebase.resources.card_wallpaper_noir
import id.homebase.resources.card_wallpaper_palms
import id.homebase.resources.card_wallpaper_paper
import id.homebase.resources.card_wallpaper_pastel
import id.homebase.resources.card_wallpaper_pool
import id.homebase.resources.card_wallpaper_ridge
import id.homebase.resources.card_wallpaper_sage
import id.homebase.resources.card_wallpaper_sand
import id.homebase.resources.card_wallpaper_skatepark
import id.homebase.resources.card_wallpaper_sky
import id.homebase.resources.card_wallpaper_summit
import id.homebase.resources.card_wallpaper_sunset
import id.homebase.resources.card_wallpaper_waves
import id.homebase.resources.profile_card_wallpaper_aurora
import id.homebase.resources.profile_card_wallpaper_borealis
import id.homebase.resources.profile_card_wallpaper_bridge
import id.homebase.resources.profile_card_wallpaper_clouds
import id.homebase.resources.profile_card_wallpaper_concrete
import id.homebase.resources.profile_card_wallpaper_dunes
import id.homebase.resources.profile_card_wallpaper_dusk
import id.homebase.resources.profile_card_wallpaper_ember
import id.homebase.resources.profile_card_wallpaper_fern
import id.homebase.resources.profile_card_wallpaper_grass
import id.homebase.resources.profile_card_wallpaper_lagoon
import id.homebase.resources.profile_card_wallpaper_noir
import id.homebase.resources.profile_card_wallpaper_palms
import id.homebase.resources.profile_card_wallpaper_paper
import id.homebase.resources.profile_card_wallpaper_pastel
import id.homebase.resources.profile_card_wallpaper_pool
import id.homebase.resources.profile_card_wallpaper_ridge
import id.homebase.resources.profile_card_wallpaper_sage
import id.homebase.resources.profile_card_wallpaper_sand
import id.homebase.resources.profile_card_wallpaper_skatepark
import id.homebase.resources.profile_card_wallpaper_sky
import id.homebase.resources.profile_card_wallpaper_summit
import id.homebase.resources.profile_card_wallpaper_sunset
import id.homebase.resources.profile_card_wallpaper_waves
import id.homebase.resources.MR
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.StringResource

/** Mirrors odin-js `cards/wallpapers.ts`: the full images live on the identity host, the app bundles thumbnails. */
internal data class CardWallpaper(
    val id: String,
    val tone: String,
    val average: String,
    val extreme: String,
    val thumbnail: DrawableResource,
    val label: StringResource,
) {
    val veil: Color get() = if (tone == DARK) Color.Black else Color.White
    val ink: Color get() = if (tone == DARK) Color.White else Color(0xFF141414)

    fun veiled(dim: String, colour: String): Color = mix(Color(hexToArgb(colour)), veil, PHOTO_DIM.getValue(dim))

    /** Mirrors odin-js `readableDims`: the dims under which ink and muted keep 4.5:1 on the worst block. */
    val readableDims: List<String> by lazy {
        CardBackgrounds.DIMS.filter { dim ->
            val under = veiled(dim, extreme)
            listOf(ink, ink.copy(alpha = 0.8f)).all { contrast(it.compositeOver(under), under) >= READABLE }
        }
    }

    /** A dim too light to read is drawn as the next one that does, as the web does. */
    fun shownDim(dim: String?): String {
        val at = CardBackgrounds.DIMS.indexOf(dim ?: CardBackgrounds.DEFAULT_DIM)
        return readableDims.firstOrNull { CardBackgrounds.DIMS.indexOf(it) >= at } ?: CardBackgrounds.DIMS.last()
    }

    companion object {
        const val DARK = "dark"
        const val LIGHT = "light"
    }
}

// Channel-wise in sRGB, as CSS draws a translucent veil; Compose's lerp mixes in Oklab.
private fun mix(a: Color, b: Color, t: Float) = Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t, a.blue + (b.blue - a.blue) * t)

internal val CARD_WALLPAPERS: List<CardWallpaper> = listOf(
    CardWallpaper("pool", CardWallpaper.DARK, "#709DA1", "#96B8B7", MR.drawable.card_wallpaper_pool, MR.string.profile_card_wallpaper_pool),
    CardWallpaper("ridge", CardWallpaper.DARK, "#96734F", "#AEB0BF", MR.drawable.card_wallpaper_ridge, MR.string.profile_card_wallpaper_ridge),
    CardWallpaper("summit", CardWallpaper.DARK, "#787C85", "#AEB1BB", MR.drawable.card_wallpaper_summit, MR.string.profile_card_wallpaper_summit),
    CardWallpaper("concrete", CardWallpaper.DARK, "#97969A", "#B0B0B5", MR.drawable.card_wallpaper_concrete, MR.string.profile_card_wallpaper_concrete),
    CardWallpaper("skatepark", CardWallpaper.DARK, "#6D6156", "#B2B3AC", MR.drawable.card_wallpaper_skatepark, MR.string.profile_card_wallpaper_skatepark),
    CardWallpaper("bridge", CardWallpaper.DARK, "#07435D", "#568494", MR.drawable.card_wallpaper_bridge, MR.string.profile_card_wallpaper_bridge),
    CardWallpaper("palms", CardWallpaper.DARK, "#697A5B", "#B2B4A3", MR.drawable.card_wallpaper_palms, MR.string.profile_card_wallpaper_palms),
    CardWallpaper("fern", CardWallpaper.DARK, "#3A5653", "#B5B197", MR.drawable.card_wallpaper_fern, MR.string.profile_card_wallpaper_fern),
    CardWallpaper("sunset", CardWallpaper.DARK, "#6C5870", "#C7AB86", MR.drawable.card_wallpaper_sunset, MR.string.profile_card_wallpaper_sunset),
    CardWallpaper("waves", CardWallpaper.DARK, "#3C5560", "#B6ADB8", MR.drawable.card_wallpaper_waves, MR.string.profile_card_wallpaper_waves),
    CardWallpaper("sky", CardWallpaper.DARK, "#884677", "#CEA7AA", MR.drawable.card_wallpaper_sky, MR.string.profile_card_wallpaper_sky),
    CardWallpaper("clouds", CardWallpaper.DARK, "#5D6D86", "#B2B0AD", MR.drawable.card_wallpaper_clouds, MR.string.profile_card_wallpaper_clouds),
    CardWallpaper("aurora", CardWallpaper.DARK, "#414F4B", "#8FBDA1", MR.drawable.card_wallpaper_aurora, MR.string.profile_card_wallpaper_aurora),
    CardWallpaper("borealis", CardWallpaper.DARK, "#5F708D", "#A3BA84", MR.drawable.card_wallpaper_borealis, MR.string.profile_card_wallpaper_borealis),
    CardWallpaper("dunes", CardWallpaper.DARK, "#684A28", "#9E7A4F", MR.drawable.card_wallpaper_dunes, MR.string.profile_card_wallpaper_dunes),
    CardWallpaper("sand", CardWallpaper.DARK, "#6C5C57", "#BDACA1", MR.drawable.card_wallpaper_sand, MR.string.profile_card_wallpaper_sand),
    CardWallpaper("grass", CardWallpaper.DARK, "#5D8C4F", "#A5B68B", MR.drawable.card_wallpaper_grass, MR.string.profile_card_wallpaper_grass),
    CardWallpaper("paper", CardWallpaper.LIGHT, "#E2E1DD", "#D4D3CF", MR.drawable.card_wallpaper_paper, MR.string.profile_card_wallpaper_paper),
    CardWallpaper("pastel", CardWallpaper.LIGHT, "#E3D9E1", "#EDCBC7", MR.drawable.card_wallpaper_pastel, MR.string.profile_card_wallpaper_pastel),
    CardWallpaper("sage", CardWallpaper.LIGHT, "#DCE4D3", "#CADBD1", MR.drawable.card_wallpaper_sage, MR.string.profile_card_wallpaper_sage),
    CardWallpaper("ember", CardWallpaper.DARK, "#53226C", "#AB4B5B", MR.drawable.card_wallpaper_ember, MR.string.profile_card_wallpaper_ember),
    CardWallpaper("lagoon", CardWallpaper.DARK, "#083E4E", "#0A6672", MR.drawable.card_wallpaper_lagoon, MR.string.profile_card_wallpaper_lagoon),
    CardWallpaper("dusk", CardWallpaper.DARK, "#382155", "#883F69", MR.drawable.card_wallpaper_dusk, MR.string.profile_card_wallpaper_dusk),
    CardWallpaper("noir", CardWallpaper.DARK, "#141618", "#27282F", MR.drawable.card_wallpaper_noir, MR.string.profile_card_wallpaper_noir),
)

internal fun wallpaperOf(id: String?): CardWallpaper? = CARD_WALLPAPERS.firstOrNull { it.id == id }
