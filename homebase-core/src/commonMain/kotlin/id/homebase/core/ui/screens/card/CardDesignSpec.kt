package id.homebase.core.ui.screens.card

import androidx.compose.ui.graphics.Color
import id.homebase.core.config.FAMILY_CIRCLE_ID
import id.homebase.core.config.FRIENDS_CIRCLE_ID
import id.homebase.core.config.WORK_CIRCLE_ID
import id.homebase.api.util.compareStringUuId

enum class CardOption {
    COLOURS,
    BACKGROUND,
    ACCENT,
    PORTRAIT_SHAPE,
    PORTRAIT_SIZE,
    HEADER_LAYOUT,
    HEADER_SOURCE,
    SOCIALS_STYLE,
    BLOCK_STYLE,
    BUTTON_FILL,
    BUTTON_CORNERS,
    BUTTON_SHADOW,
    // Entry order is the design panel's tab order.
    BLOCK_ORDER,
    DISPLAY_FONT,
    TEXT_FONT,
}

/** [defaults] is what the web preset draws with no override (odin-js cards/presets.ts), so an option row selects it until the owner picks something else. [portraitSlots] is how many portraits the layout's preset draws; the web replaces the preset's list, so a shape override must fill every slot. */
data class CardDesignSpec(
    val design: String,
    val options: Set<CardOption>,
    val portraitSlots: Int = 0,
    val schemes: List<CardColourScheme> = emptyList(),
    val presetOrder: List<String> = CardDesignSpecs.ORDERED_KINDS,
    val defaults: Map<CardOption, String> = emptyMap(),
    val accent: String = "",
    val presetAccents: List<String> = emptyList(),
) {
    /** Chat and moments always render; links only when the card has some. */
    fun reorderable(hasLinks: Boolean): List<String> = CardDesignSpecs.ORDERED_KINDS.filter { hasLinks || it != "links" }
}

/** Ground, ink and surfaces set together so the ink always reads; [accents] are the curated accents that suit this ground, the first being the fallback. [id] names it in the UI. */
data class CardColourScheme(
    val id: String,
    val ground: String,
    val ink: String,
    val muted: String,
    val surface: String,
    val surfaceInk: String,
    val accents: List<String>,
) {
    fun applyTo(palette: CardPalette?): CardPalette =
        (palette ?: CardPalette()).copy(ground = ground, ink = ink, muted = muted, surface = surface, surfaceInk = surfaceInk)
}

/** `#RRGGBB` as an opaque ARGB int. */
internal fun hexToArgb(hex: String): Int = (hex.removePrefix("#").toLong(16) or 0xFF000000).toInt()

internal fun argbToHex(argb: Int): String = "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0').uppercase()

object CardDesignSpecs {
    val FONTS = listOf("montserrat", "montserrat-alt", "newsreader", "caveat", "archivo-black", "space-mono")
    val PORTRAIT_SHAPES = listOf("circle", "square", "rounded", "ellipse")
    val PORTRAIT_SIZES = listOf("small", "medium", "large")
    const val DEFAULT_PORTRAIT_SIZE = "medium"
    val SOCIALS_STYLES = listOf("glyphs", "bar", "wordmark", "handles")
    val PRESENTATIONS = listOf("bare", "boxed", "row", "button", "label")
    val BUTTON_PRESENTATIONS = listOf("boxed", "button", "label")
    val BUTTON_FILLS = listOf("solid", "glass", "outline")
    val BUTTON_CORNERS = listOf("square", "slight", "rounded", "pill")
    val BUTTON_SHADOWS = listOf("none", "soft", "strong", "hard")

    /** [all] with [design]'s preset value for [option] moved first; the row shows the preset as its first choice. */
    fun presetFirst(design: String, option: CardOption, all: List<String>): List<String> {
        val preset = of(design)?.defaults?.get(option)?.takeIf { it in all } ?: return all
        return listOf(preset) + (all - preset)
    }
    val BLOCK_KINDS = listOf("links", "moments", "posts")
    val ORDERED_KINDS = BLOCK_KINDS - "posts"

    private val ALL_OPTIONS = CardOption.entries.toSet()
    private val BUTTON_OPTIONS = setOf(CardOption.BUTTON_FILL, CardOption.BUTTON_CORNERS, CardOption.BUTTON_SHADOW)
    // Mirrors odin-js HEADER_DESIGNS: only links and board draw a hero or a banner.
    private val OWN_HEADER_OPTIONS = ALL_OPTIONS - CardOption.HEADER_LAYOUT - CardOption.HEADER_SOURCE
    private val BANNER_OPTIONS = ALL_OPTIONS - CardOption.HEADER_LAYOUT - CardOption.BLOCK_STYLE - BUTTON_OPTIONS

    // Poster's ground tints a photo and its paper section is set in the ground colour, so it only takes dark grounds (posterTakes).
    private val specs = listOf(
        CardDesignSpec(
            CardDesign.POSTER,
            setOf(CardOption.COLOURS, CardOption.BACKGROUND, CardOption.DISPLAY_FONT, CardOption.TEXT_FONT, CardOption.SOCIALS_STYLE, CardOption.BLOCK_ORDER, CardOption.BLOCK_STYLE) + BUTTON_OPTIONS,
            presetOrder = listOf("moments", "links"),
            defaults = mapOf(CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "newsreader", CardOption.TEXT_FONT to "newsreader", CardOption.BLOCK_STYLE to "bare", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#F4F0EA",
            schemes = listOf(
                CardColourScheme("midnight", "#0F1626", "#EEF2FA", "#B4BCCB", "#4A505E", "#EEF2FA", listOf("#7FD4E8", "#8B7CF6", "#4FD1C5", "#F2B84B")),
                CardColourScheme("wine", "#2A0E14", "#F7E9EC", "#C9AEB4", "#5A3F45", "#F7E9EC", listOf("#F26B5B", "#F2B84B", "#E8A0B4", "#F5C6A5")),
                CardColourScheme("pine", "#0E1E16", "#E9F3EC", "#A9BFB1", "#3F4F46", "#E9F3EC", listOf("#6BCB77", "#4FD1C5", "#F2B84B", "#C5E86C")),
                CardColourScheme("cobalt", "#10215C", "#EEF1FF", "#B3BCE6", "#3F4C80", "#EEF1FF", listOf("#7FD4E8", "#F2B84B", "#9DB4FF", "#6BCB77")),
                CardColourScheme("rust", "#3A1708", "#FBEDE4", "#D6B5A3", "#67463A", "#FBEDE4", listOf("#F2B84B", "#F28C5B", "#F5C6A5", "#E8D26B")),
                CardColourScheme("slate", "#272B36", "#EEF0F5", "#B3B8C4", "#454A57", "#EEF0F5", listOf("#EEF0F5", "#B6C5FA", "#9FB0D2", "#B7A9D8")),
                CardColourScheme("plum", "#22192F", "#F1EDF7", "#BBB1CB", "#40354F", "#F1EDF7", listOf("#F1EDF7", "#C9B8EA", "#A9B6DE", "#9473CA")),
            ),
        ),
        CardDesignSpec(
            CardDesign.BOARD,
            ALL_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_LAYOUT to CardHeaders.CLASSIC, CardOption.HEADER_SOURCE to CardHeaders.PHOTO, CardOption.BACKGROUND to "circles", CardOption.DISPLAY_FONT to "montserrat-alt", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.BLOCK_STYLE to "boxed", CardOption.SOCIALS_STYLE to "bar"),
            accent = "#4FD1C5",
            schemes = listOf(
                CardColourScheme("forest", "#1E5B45", "#FFFFFF", "#BFD6CC", "#FFFFFF", "#173B2E", listOf("#F2B84B", "#9BE3B8", "#7FD4E8", "#F5C6A5")),
                CardColourScheme("plum", "#5B2A6E", "#FFFFFF", "#D9C3E2", "#FFFFFF", "#3A1A47", listOf("#F2B84B", "#E8A0D4", "#B4A5FF", "#7FD4E8")),
                CardColourScheme("terracotta", "#9A3B26", "#FFFFFF", "#F1CFC5", "#FFF6F1", "#5A1F12", listOf("#F2B84B", "#FFD6A5", "#7FD4E8", "#E8E8E8")),
                CardColourScheme("charcoal", "#23262B", "#F2F2F2", "#A9AFB8", "#F2F2F2", "#23262B", listOf("#F26B5B", "#4FD1C5", "#F2B84B", "#B4A5FF")),
                CardColourScheme("sky", "#DCEBFA", "#10273F", "#3F5A75", "#FFFFFF", "#10273F", listOf("#1F6FB5", "#B4553A", "#2E8B6A", "#6A4FC4")),
                CardColourScheme("butter", "#F7E7A6", "#3B2F05", "#6B5A1C", "#FFFFFF", "#3B2F05", listOf("#8A5A00", "#B4553A", "#2E6B4A", "#4F4FA8")),
                CardColourScheme("blush", "#F6D6D9", "#4A1820", "#7A3F48", "#FFFFFF", "#4A1820", listOf("#B02A47", "#7A3F8F", "#1F6F6A", "#8A4B00")),
                CardColourScheme("purple", "#553781", "#FFFFFF", "#D3C8E3", "#FFFFFF", "#36225A", listOf("#D7C9F0", "#DBE1FC", "#B6C5FA", "#B5C9BF")),
            ),
        ),
        CardDesignSpec(
            CardDesign.COLLAGE,
            OWN_HEADER_OPTIONS,
            portraitSlots = 2,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.BACKGROUND to "speckle", CardOption.DISPLAY_FONT to "caveat", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "square", CardOption.SOCIALS_STYLE to "wordmark", CardOption.BLOCK_STYLE to "boxed"),
            accent = "#B4553A",
            schemes = listOf(
                CardColourScheme("sage", "#DDE5D3", "#26331F", "#56664A", "#FFFFFF", "#26331F", listOf("#3F7A3A", "#B4553A", "#2E6F8F", "#8A5A00")),
                CardColourScheme("mist", "#DCE6F0", "#1E2C3B", "#4D5E70", "#FFFFFF", "#1E2C3B", listOf("#2E6FB5", "#5A4FB5", "#1F7A70", "#B4553A")),
                CardColourScheme("rose", "#F3DCDC", "#3E2224", "#7A5155", "#FFFFFF", "#3E2224", listOf("#B02A47", "#8A3F6A", "#1F6F6A", "#A5521F")),
                CardColourScheme("lilac", "#E6DFF0", "#2E2540", "#5E5272", "#FFFFFF", "#2E2540", listOf("#6A3FB5", "#B02A6A", "#2E6F8F", "#1F7A5A")),
                CardColourScheme("kraft", "#C9A882", "#2B1E10", "#4F3822", "#FFF8EE", "#2B1E10", listOf("#6B2A14", "#1F4A5A", "#3F4F1F", "#5A1F4A")),
                CardColourScheme("night", "#1F1C19", "#F0E8DC", "#B3A592", "#F0E8DC", "#1F1C19", listOf("#F2B84B", "#E8886B", "#9BC47A", "#7FD4E8")),
                CardColourScheme("mono", "#EDEDED", "#1A1A1A", "#555555", "#FFFFFF", "#1A1A1A", listOf("#1A1A1A", "#C23B2A", "#2E5FB5", "#1F7A4A")),
                CardColourScheme("blue", "#C8D5F3", "#0E1D45", "#3A4A70", "#F4F7FE", "#0E1D45", listOf("#1F45A8", "#34486E", "#52347D", "#00634A")),
                CardColourScheme("slate", "#3B4459", "#F0F3F9", "#BCC4D4", "#F0F3F9", "#2A3142", listOf("#B6C5FA", "#C9B8EA", "#A9BBDF", "#A9C8BF")),
                CardColourScheme("ink", "#191C24", "#ECEEF3", "#A8ADB9", "#2C303B", "#ECEEF3", listOf("#B6C5FA", "#9473CA", "#748EBD", "#7FB3A1")),
            ),
        ),
        CardDesignSpec(
            CardDesign.DOSSIER,
            OWN_HEADER_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("moments", "links"),
            defaults = mapOf(CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "archivo-black", CardOption.TEXT_FONT to "space-mono", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "square", CardOption.BLOCK_STYLE to "row", CardOption.SOCIALS_STYLE to "handles"),
            accent = "#7FD4E8",
            schemes = listOf(
                CardColourScheme("ink", "#0D1B2A", "#E3ECF5", "#8EA3B8", "#1B2E44", "#E3ECF5", listOf("#7FD4E8", "#F2B84B", "#4FD1C5", "#8B7CF6")),
                CardColourScheme("moss", "#0F1A14", "#E4EFE7", "#8FA697", "#1E2E24", "#E4EFE7", listOf("#6BCB77", "#C5E86C", "#F2B84B", "#4FD1C5")),
                CardColourScheme("oxblood", "#1C0F10", "#F2E6E4", "#A88E8B", "#33201F", "#F2E6E4", listOf("#F26B5B", "#F2B84B", "#E8A0A0", "#F5C6A5")),
                CardColourScheme("graphite", "#2A2D33", "#F1F2F4", "#A6ACB6", "#3A3E46", "#F1F2F4", listOf("#4FD1C5", "#F2B84B", "#F26B5B", "#8B7CF6")),
                CardColourScheme("paper", "#F4F1EA", "#1C1B19", "#6B675E", "#E2DDD2", "#1C1B19", listOf("#B4553A", "#1F5F8F", "#2E6F4A", "#6A3FB5")),
                CardColourScheme("blueprint", "#12355B", "#EAF2FB", "#9DB6D1", "#1E4A78", "#EAF2FB", listOf("#F2B84B", "#7FD4E8", "#9BE3B8", "#F5C6A5")),
                CardColourScheme("sand", "#E8DCC6", "#2A2216", "#6E604A", "#D6C7AB", "#2A2216", listOf("#8A3A14", "#1F5F7A", "#3F6F2E", "#7A2F5F")),
                CardColourScheme("plum", "#1E1729", "#EFEAF6", "#ADA3BE", "#33293F", "#EFEAF6", listOf("#C9B8EA", "#B6C5FA", "#9473CA", "#8FA6D2")),
                CardColourScheme("mist", "#EDEFF3", "#16181C", "#555A64", "#DCE0E8", "#16181C", listOf("#2C58C3", "#425985", "#603E90", "#007A59")),
            ),
        ),
        CardDesignSpec(
            CardDesign.LINKS,
            ALL_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_LAYOUT to CardHeaders.CLASSIC, CardOption.HEADER_SOURCE to CardHeaders.PHOTO, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "montserrat", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.SOCIALS_STYLE to "glyphs", CardOption.BLOCK_STYLE to "boxed"),
            accent = "#1A66D6",
            presetAccents = listOf("#2E6FB5", "#5A4FB5", "#1F7A70", "#C23B2A"),
            schemes = listOf(
                CardColourScheme("slate", "#1B1F24", "#F1F3F6", "#A3ACB8", "#2A3037", "#F1F3F6", listOf("#4FD1C5", "#7FD4E8", "#F2B84B", "#F26B5B")),
                CardColourScheme("mint", "#DDF0E6", "#12301F", "#4A6B58", "#FFFFFF", "#12301F", listOf("#1F7A4A", "#1F6F8F", "#8A5A00", "#B02A47")),
                CardColourScheme("peach", "#FBE3D6", "#43210F", "#7D5A45", "#FFFFFF", "#43210F", listOf("#B4452A", "#8A3F6A", "#1F6F6A", "#7A5200")),
                CardColourScheme("lavender", "#E7E3F7", "#2A2350", "#5F5A85", "#FFFFFF", "#2A2350", listOf("#5A3FB5", "#B02A6A", "#1F6F8F", "#2E7A4A")),
                CardColourScheme("navy", "#14213D", "#F0F4FA", "#A9B7CE", "#22345A", "#F0F4FA", listOf("#7FD4E8", "#F2B84B", "#9BB4FF", "#6BCB77")),
                CardColourScheme("lemon", "#F8F2C8", "#3B3405", "#6E6420", "#FFFFFF", "#3B3405", listOf("#7A5200", "#2E6B4A", "#4F4FA8", "#B02A47")),
                CardColourScheme("blue", "#DCE5F9", "#151D2C", "#475066", "#FFFFFF", "#151D2C", listOf("#2C58C3", "#3A4F78", "#5A3A88", "#006F52")),
                CardColourScheme("cobalt", "#24489E", "#FFFFFF", "#C6D1EC", "#F4F7FE", "#14275A", listOf("#D2DFFB", "#B6C5FA", "#D7C9F0", "#B5C9BF")),
                CardColourScheme("plum", "#3A2A58", "#F3EFF9", "#C3B8D6", "#F3EFF9", "#2E2147", listOf("#C9B8EA", "#B6C5FA", "#DBE1FC", "#A9C8BF")),
            ),
        ),
        CardDesignSpec(
            CardDesign.BENTO,
            BANNER_OPTIONS + BUTTON_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_SOURCE to CardHeaders.COVER, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "montserrat-alt", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#2F6B4F",
            schemes = listOf(
                CardColourScheme("amber", "#111317", "#ECEDEF", "#9EA2A8", "#2B2D31", "#ECEDEF", listOf("#E8B04B", "#7FD4C1", "#F26B5B", "#9BB4FF")),
                CardColourScheme("matcha", "#E3EADF", "#1D211C", "#6C716A", "#FFFFFF", "#1D211C", listOf("#1F5F8F", "#2F6B4F", "#7A2F5F", "#8A4B14")),
                CardColourScheme("custard", "#F3EBCF", "#1D211C", "#737264", "#FFFFFF", "#1D211C", listOf("#1F5F8F", "#8A4B14", "#2F6B4F", "#7A2F5F")),
                CardColourScheme("nori", "#15261E", "#ECEDEF", "#969D9B", "#2F3E37", "#ECEDEF", listOf("#E8B04B", "#7FD4C1", "#9BB4FF", "#F26B5B")),
                CardColourScheme("sesame", "#1E2126", "#ECEDEF", "#9A9B9F", "#37393E", "#ECEDEF", listOf("#E8B04B", "#F26B5B", "#7FD4C1", "#9BB4FF")),
            ),
        ),
        CardDesignSpec(
            CardDesign.COVER,
            BANNER_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_SOURCE to CardHeaders.COVER, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "archivo-black", CardOption.TEXT_FONT to "newsreader", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#B33A27",
            schemes = listOf(
                CardColourScheme("evening", "#0F1A2B", "#F3EFE6", "#A9B0BC", "#2A3441", "#F3EFE6", listOf("#F2C14E", "#7FD4C1", "#F26B5B", "#9BB4FF")),
                CardColourScheme("blossom", "#F4E1DC", "#1A1714", "#716864", "#FFFFFF", "#1A1714", listOf("#1F5F8F", "#8A4B14", "#7A2F5F", "#2F6B4F")),
                CardColourScheme("morning", "#DDE8F2", "#1A1714", "#686B6D", "#FFFFFF", "#1A1714", listOf("#1F5F8F", "#7A2F5F", "#2F6B4F", "#8A4B14")),
                CardColourScheme("claret", "#2A1214", "#F3EFE6", "#A39792", "#422D2D", "#F3EFE6", listOf("#E8B04B", "#F26B5B", "#9BB4FF", "#7FD4C1")),
                CardColourScheme("gloss", "#15171C", "#F3EFE6", "#9A9995", "#303134", "#F3EFE6", listOf("#E8B04B", "#9BB4FF", "#7FD4C1", "#F26B5B")),
            ),
        ),
        CardDesignSpec(
            CardDesign.PASS,
            BANNER_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_SOURCE to CardHeaders.COVER, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "montserrat", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "rounded", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#B4472A",
            schemes = listOf(
                CardColourScheme("redeye", "#18181C", "#F1F1F1", "#A3A3AD", "#323236", "#F1F1F1", listOf("#7FD4C1", "#E8B04B", "#F26B5B", "#8EC5FF")),
                CardColourScheme("lagoon", "#DDEFE7", "#12202E", "#637378", "#FFFFFF", "#12202E", listOf("#1F5F8F", "#7A2F5F", "#8A4B14", "#2F6B4F")),
                CardColourScheme("sunrise", "#F7E3D6", "#12202E", "#6E6E71", "#FFFFFF", "#12202E", listOf("#2F6B4F", "#1F5F8F", "#8A4B14", "#7A2F5F")),
                CardColourScheme("altitude", "#101C33", "#F1F1F1", "#979CA5", "#2B364A", "#F1F1F1", listOf("#E8B04B", "#9BB4FF", "#F26B5B", "#7FD4C1")),
                CardColourScheme("tarmac", "#142019", "#F1F1F1", "#999D9B", "#2F3933", "#F1F1F1", listOf("#7FD4C1", "#E8B04B", "#F26B5B", "#9BB4FF")),
            ),
        ),
        CardDesignSpec(
            CardDesign.TABS,
            BANNER_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_SOURCE to CardHeaders.COVER, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "montserrat-alt", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#C46A1E",
            schemes = listOf(
                CardColourScheme("archive", "#131C18", "#E8EFE9", "#A3B1A8", "#2D3531", "#E8EFE9", listOf("#9BD17A", "#F2B66D", "#7FC8E0", "#F28B82")),
                CardColourScheme("manila", "#EEE3CF", "#2B2118", "#796F61", "#FFFDF9", "#2B2118", listOf("#2F6B4F", "#1F5F8F", "#7A2F5F", "#8A4B14")),
                CardColourScheme("memo", "#E9E2F0", "#2B2118", "#776E6E", "#FFFDF9", "#2B2118", listOf("#2F6B4F", "#8A4B14", "#1F5F8F", "#7A2F5F")),
                CardColourScheme("cabinet", "#2B1419", "#E8EFE9", "#9C9796", "#422E32", "#E8EFE9", listOf("#7FD4C1", "#E8B04B", "#9BB4FF", "#F26B5B")),
                CardColourScheme("drawer", "#1F2023", "#E8EFE9", "#989C9A", "#37393B", "#E8EFE9", listOf("#7FD4C1", "#F26B5B", "#E8B04B", "#9BB4FF")),
            ),
        ),
        CardDesignSpec(
            CardDesign.SPINE,
            BANNER_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_SOURCE to CardHeaders.COVER, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "montserrat", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#2445C9",
            schemes = listOf(
                CardColourScheme("ember", "#1A1310", "#F5EBDD", "#B8AA98", "#342D29", "#F5EBDD", listOf("#E36A3D", "#E8B04B", "#7FC8E0", "#9BD17A")),
                CardColourScheme("cloth", "#E4E9EE", "#121212", "#66686A", "#FFFFFF", "#121212", listOf("#2F6B4F", "#8A4B14", "#7A2F5F", "#1F5F8F")),
                CardColourScheme("parchment", "#F6F1D2", "#121212", "#6D6B5F", "#FFFFFF", "#121212", listOf("#2F6B4F", "#7A2F5F", "#1F5F8F", "#8A4B14")),
                CardColourScheme("indigo", "#121E4A", "#F5EBDD", "#9A99A2", "#2D375C", "#F5EBDD", listOf("#7FD4C1", "#F26B5B", "#9BB4FF", "#E8B04B")),
                CardColourScheme("binding", "#10211A", "#F5EBDD", "#999A8F", "#2B3931", "#F5EBDD", listOf("#7FD4C1", "#9BB4FF", "#E8B04B", "#F26B5B")),
            ),
        ),
        CardDesignSpec(
            CardDesign.MONO,
            BANNER_OPTIONS,
            portraitSlots = 1,
            presetOrder = listOf("links", "moments"),
            defaults = mapOf(CardOption.HEADER_SOURCE to CardHeaders.COVER, CardOption.BACKGROUND to "none", CardOption.DISPLAY_FONT to "newsreader", CardOption.TEXT_FONT to "montserrat", CardOption.PORTRAIT_SIZE to DEFAULT_PORTRAIT_SIZE, CardOption.PORTRAIT_SHAPE to "circle", CardOption.SOCIALS_STYLE to "glyphs"),
            accent = "#846536",
            schemes = listOf(
                CardColourScheme("noir", "#0E0E0E", "#EDE6D8", "#A8A091", "#292826", "#EDE6D8", listOf("#C9A96E", "#9FB8D6", "#D9A3A3", "#A9C79A")),
                CardColourScheme("petal", "#F3E3E1", "#26221C", "#786F6B", "#FFFFFF", "#26221C", listOf("#2F6B4F", "#7A2F5F", "#8A4B14", "#1F5F8F")),
                CardColourScheme("wisteria", "#E6E2F2", "#26221C", "#736F72", "#FFFFFF", "#26221C", listOf("#8A4B14", "#1F5F8F", "#2F6B4F", "#7A2F5F")),
                CardColourScheme("velour", "#221A2A", "#EDE6D8", "#9C9492", "#3A323F", "#EDE6D8", listOf("#7FD4C1", "#9BB4FF", "#F26B5B", "#E8B04B")),
                CardColourScheme("pewter", "#262B33", "#EDE6D8", "#9D9B96", "#3E4147", "#EDE6D8", listOf("#F26B5B", "#E8B04B", "#7FD4C1", "#9BB4FF")),
            ),
        ),
    ).associateBy { it.design }

    fun of(design: String): CardDesignSpec? = specs[design]

    /** The value [option] shows as selected: the owner's override, else what [design]'s preset draws. */
    fun selectedValue(design: String, option: CardOption, override: String?): String? =
        override ?: of(design)?.defaults?.get(option)

    /** [design]'s own scheme on [ground], or null for the preset's colours or a ground the design doesn't offer. */
    private fun schemeFor(design: String, ground: String?): CardColourScheme? =
        of(design)?.schemes?.firstOrNull { it.ground.equals(ground, ignoreCase = true) }

    /** The accents on offer under [ground]; with no scheme picked, the preset's own accents, else the design's first scheme's. */
    fun accentsFor(design: String, ground: String?): List<String> =
        (schemeFor(design, ground) ?: schemeByGround(ground))?.accents ?: of(design)?.let { it.presetAccents.ifEmpty { it.schemes.firstOrNull()?.accents.orEmpty() } }.orEmpty()

    /** A scheme is found by its ground, which is unique across every design. */
    fun schemeByGround(ground: String?): CardColourScheme? =
        ground?.let { g -> specs.values.firstNotNullOfOrNull { spec -> spec.schemes.firstOrNull { it.ground.equals(g, ignoreCase = true) } } }
}

/** Keeps only what [design] exposes; an unknown design keeps nothing but [CardOverrides.fields], which are not part of a design. */
/** [prunedFor] after an edit of [before]: a ready-made gradient is swapped for a readable one only if the ink or accent changed. */
internal fun CardOverrides.prunedAfter(before: CardOverrides, design: String): CardOverrides {
    val ink = pickedColours(design).ink.equals(before.pickedColours(design).ink, ignoreCase = true)
    val accent = shownAccent(design).equals(before.shownAccent(design), ignoreCase = true)
    return prunedFor(design, swapFaintGradient = !ink || !accent)
}

fun CardOverrides.prunedFor(design: String, swapFaintGradient: Boolean = true): CardOverrides {
    val spec = CardDesignSpecs.of(design) ?: return CardOverrides(fields = fields)
    fun has(option: CardOption) = option in spec.options
    val shape = portraits?.firstOrNull()?.shape?.takeIf { has(CardOption.PORTRAIT_SHAPE) }
    val size = portraits?.firstOrNull()?.size?.takeIf { has(CardOption.PORTRAIT_SIZE) }
    // Another design's scheme travels only where it reads on this one, so its ink never lands on a ground it wasn't checked against.
    val colours = palette?.takeIf { has(CardOption.COLOURS) }?.let { p ->
        p.scheme()?.takeIf { it in spec.schemes || it.readsOn(design) }?.applyTo(null)
            ?: p.customColours()?.takeIf { design != CardDesign.POSTER || posterTakes(it.ground!!) }
                ?.takeUnless { it.agreesWith(CardDesign.presetColours(design), withMuted = false) }
    }
    val ink = Color(colours?.ink?.let { hexToArgb(it) } ?: CardDesign.inkArgb(design))
    val chosen = background?.takeIf { has(CardOption.BACKGROUND) && it in CardBackgrounds.variantsFor(design) }
    val accent = palette?.accent?.takeIf { has(CardOption.ACCENT) }
    val shownAccent = (accent ?: spec.accent.takeIf { it.isNotEmpty() })?.let { Color(hexToArgb(it)) }
    // The web keeps ink and accent as set over a gradient, so when they change a ready-made one is swapped for one they read on;
    // the owner's own pair, or a ready-made one they just picked, stays as set, with the editor's warning.
    val kept = chosen?.let { kind ->
        val set = backdrop?.forKind(kind)
        when (kind) {
            CardBackgrounds.GRADIENT -> (if (!swapFaintGradient || set?.isPresetGradient() == false) set else set?.readableWith(ink, shownAccent))?.let { kind to it }
            // Without a wallpaper this app ships, the web draws the preset, so the editor shows it too.
            CardBackgrounds.WALLPAPER -> set?.let { kind to it }
            else -> kind to set
        }
    }
    return CardOverrides(
        palette = (colours ?: CardPalette()).copy(accent = accent).takeUnless { it == CardPalette() },
        type = CardTypeface(
            display = type?.display?.takeIf { has(CardOption.DISPLAY_FONT) },
            text = type?.text?.takeIf { has(CardOption.TEXT_FONT) },
        ).takeIf { it.display != null || it.text != null },
        portraits = if (shape == null && size == null) null else
            List(maxOf(spec.portraitSlots, 1)) { slot -> if (slot == 0) CardPortrait(shape = shape, size = size) else CardPortrait() },
        blocks = blocks?.takeIf { has(CardOption.BLOCK_ORDER) }?.let { withBlockOrder(blockOrder()).blocks }
            ?.map { if (has(CardOption.BLOCK_STYLE)) it else it.copy(presentation = null) },
        socials = socials?.takeIf { has(CardOption.SOCIALS_STYLE) },
        fields = fields,
        background = kept?.first,
        backdrop = kept?.second,
        buttons = CardButtons(
            fill = buttons?.fill?.takeIf { has(CardOption.BUTTON_FILL) },
            corners = buttons?.corners?.takeIf { has(CardOption.BUTTON_CORNERS) },
            shadow = buttons?.shadow?.takeIf { has(CardOption.BUTTON_SHADOW) },
            colour = buttons?.colour?.takeIf { has(CardOption.COLOURS) },
            textColour = buttons?.textColour?.takeIf { has(CardOption.COLOURS) },
        ).orNull(),
        header = header?.takeIf { has(CardOption.HEADER_LAYOUT) || has(CardOption.HEADER_SOURCE) },
    )
}

/** What a fixed card renders until first saved, and what its reset returns to. */
internal data class CardTemplate(val design: String, val overrides: CardOverrides)

internal val NEW_CARD_TEMPLATE = CardTemplate(CardDesign.LINKS, CardOverrides(buttons = CardButtons(corners = "rounded", shadow = "none")))

private val FIXED_CIRCLES = listOf(FRIENDS_CIRCLE_ID, FAMILY_CIRCLE_ID, WORK_CIRCLE_ID)

internal fun cardTemplateFor(audience: CardAudience): CardTemplate? = when (audience) {
    CardAudience.Public -> NEW_CARD_TEMPLATE
    is CardAudience.Circle -> NEW_CARD_TEMPLATE.takeIf { FIXED_CIRCLES.any { compareStringUuId(it, audience.id) } }
}

/** A design switch: like [prunedFor], but an accent left on a preset ground must be one that preset offers. */
fun CardOverrides.switchedTo(design: String): CardOverrides {
    val pruned = prunedFor(design)
    val accent = pruned.palette?.accent ?: return pruned
    if (pruned.palette.ground != null || CardDesignSpecs.accentsFor(design, null).any { it.equals(accent, ignoreCase = true) }) return pruned
    return pruned.with(CardOption.ACCENT, null)
}
