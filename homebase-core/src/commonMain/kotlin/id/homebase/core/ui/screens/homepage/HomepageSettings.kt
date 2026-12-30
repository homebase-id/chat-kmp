package id.homebase.core.ui.screens.homepage

import id.homebase.core.image.HomebaseImageData
import id.homebase.core.ui.screens.card.argbToHex
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** The site's layouts and their ids in the Theme attribute (odin-js `HomePageTheme`). */
enum class HomepageLayout(val themeId: String) {
    Vertical("222"),
    Horizontal("333"),
    Cover("111"),
    Links("444"),
    Off("0");

    val hasPhoto: Boolean get() = this == Vertical || this == Horizontal || this == Links
    val hasTabs: Boolean get() = this == Vertical || this == Horizontal
    val hasHeadline: Boolean get() = this == Cover

    companion object {
        fun of(themeId: String?): HomepageLayout? = entries.firstOrNull { it.themeId == themeId }
    }
}

sealed interface HomepageImage {
    /** [image] is null when the file has no such payload. */
    data class Stored(val key: String, val image: HomebaseImageData?) : HomepageImage

    class Picked(val bytes: ByteArray) : HomepageImage
}

sealed interface HomepageFavicon {
    data class Emoji(val emoji: String) : HomepageFavicon
    data class Image(val image: HomepageImage) : HomepageFavicon
}

/** A colour set as the site stores it: each colour is "R G B". */
data class HomepageColours(val id: String, val name: String, val light: Map<String, String>, val dark: Map<String, String>) {
    val isCustom: Boolean get() = id == CUSTOM_COLOURS_ID

    fun hex(part: HomepageColour, inDark: Boolean): String =
        rgbToHex(of(inDark)[part.key]) ?: checkNotNull(rgbToHex(DefaultColours.of(inDark).getValue(part.key)))

    fun with(part: HomepageColour, inDark: Boolean, hex: String): HomepageColours =
        if (inDark) copy(dark = dark + (part.key to hexToRgb(hex))) else copy(light = light + (part.key to hexToRgb(hex)))

    fun asCustom(): HomepageColours = copy(id = CUSTOM_COLOURS_ID, name = "Custom")

    private fun of(inDark: Boolean) = if (inDark) dark else light
}

enum class HomepageColour(val key: String) {
    Page("page-background"),
    Card("background"),
    Text("foreground"),
    Button("button"),
    ButtonText("button-text"),
}

private const val CUSTOM_COLOURS_ID = "custom"

private fun colours(vararg values: String) = HomepageColour.entries.mapIndexed { i, colour -> colour.key to values[i] }.toMap()

// The console's own two sets (odin-js ColorThemeSelector).
val DefaultColours = HomepageColours(
    id = "default",
    name = "Default",
    light = colours("242 245 249", "251 252 255", "27 27 29", "44 88 195", "255 255 255"),
    dark = colours("27 28 31", "35 36 42", "226 225 229", "182 197 250", "30 36 56"),
)
val PinkColours = HomepageColours(
    id = "pink-madness",
    name = "Pink Madness",
    light = colours("246 248 250", "255 255 255", "11 11 11", "255 105 180", "255 255 255"),
    dark = colours("17 24 39", "0 0 0", "250 250 250", "255 105 180", "255 255 255"),
)

internal fun rgbToHex(rgb: String?): String? {
    val parts = rgb?.trim()?.split(Regex("[\\s,]+"))?.map { it.toIntOrNull()?.takeIf { value -> value in 0..255 } ?: return null } ?: return null
    if (parts.size != 3) return null
    return argbToHex(0xFF shl 24 or (parts[0] shl 16) or (parts[1] shl 8) or parts[2])
}

internal fun hexToRgb(hex: String): String = hex.removePrefix("#").chunked(2).joinToString(" ") { it.toInt(16).toString() }

/** What the Homepage app edits of the Theme attribute's `data`; everything else in it stays as it is. */
data class HomepageSettings(
    /** Null for a layout this app doesn't know: it stays until another is picked. */
    val layout: HomepageLayout? = null,
    val colours: HomepageColours? = null,
    val favicon: HomepageFavicon? = null,
    val photo: HomepageImage? = null,
    val showTabs: Boolean = true,
    val tabsOrder: List<String> = DefaultTabsOrder,
    val headline: String = "",
)

val DefaultTabsOrder = listOf("Posts", "Links", "About", "Connections")

private const val THEME_ID = "themeId"
private const val COLORS = "colors"
private const val FAVICON = "favicon"
private const val HEADER_IMAGE_KEY = "headerImageKey"
private const val TABS = "tabs"
private const val TABS_ORDER = "tabsOrder"
private const val TAG_LINE = "tagLine"

private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun JsonObject.colourMap(key: String): Map<String, String> =
    (this[key] as? JsonObject).orEmpty().mapNotNull { (name, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { name to it } }.toMap()

/** [image] finds a payload of the file by its key. */
internal fun homepageSettings(data: JsonObject, image: (key: String) -> HomebaseImageData?): HomepageSettings = HomepageSettings(
    // The site treats a missing layout as switched off.
    layout = data.text(THEME_ID)?.takeIf { it.isNotEmpty() }.let { if (it == null) HomepageLayout.Off else HomepageLayout.of(it) },
    colours = (data[COLORS] as? JsonObject)?.let {
        HomepageColours(it.text("id").orEmpty(), it.text("name").orEmpty(), it.colourMap("light"), it.colourMap("dark"))
    },
    favicon = (data[FAVICON] as? JsonObject)?.let { favicon ->
        favicon.text("emoji")?.let(HomepageFavicon::Emoji)
            ?: favicon.text("fileKey")?.let { HomepageFavicon.Image(HomepageImage.Stored(it, image(it))) }
    },
    photo = data.text(HEADER_IMAGE_KEY)?.takeIf { it.isNotBlank() }?.let { HomepageImage.Stored(it, image(it)) },
    // As the site: on unless it's there and isn't "true".
    showTabs = data.text(TABS).let { it == null || it == "true" },
    tabsOrder = (data[TABS_ORDER] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.takeIf { it.size == DefaultTabsOrder.size } ?: DefaultTabsOrder,
    headline = data.text(TAG_LINE).orEmpty(),
)

/** This `data` with only what differs between [from] and [to] written into it. */
internal fun JsonObject.withChanges(from: HomepageSettings, to: HomepageSettings): JsonObject {
    val data = toMutableMap()
    fun put(key: String, value: JsonElement?) = if (value == null) data.remove(key) else data.put(key, value)
    if (to.layout != from.layout) put(THEME_ID, to.layout?.let { JsonPrimitive(it.themeId) })
    if (to.colours != from.colours) put(COLORS, to.colours?.toJson(this[COLORS] as? JsonObject))
    if (to.favicon != from.favicon) put(
        FAVICON,
        when (val favicon = to.favicon) {
            null -> null
            is HomepageFavicon.Emoji -> JsonObject(mapOf("emoji" to JsonPrimitive(favicon.emoji)))
            is HomepageFavicon.Image -> JsonObject(mapOf("fileKey" to JsonPrimitive(favicon.image.key(FAVICON_PAYLOAD_KEY))))
        },
    )
    if (to.photo != from.photo) put(HEADER_IMAGE_KEY, to.photo?.let { JsonPrimitive(it.key(PHOTO_PAYLOAD_KEY)) })
    if (to.showTabs != from.showTabs) put(TABS, JsonPrimitive(to.showTabs.toString()))
    if (to.tabsOrder != from.tabsOrder) put(TABS_ORDER, JsonArray(to.tabsOrder.map(::JsonPrimitive)))
    if (to.headline != from.headline) put(TAG_LINE, JsonPrimitive(to.headline))
    return JsonObject(data)
}

private fun HomepageImage.key(picked: String): String = when (this) {
    is HomepageImage.Stored -> key
    is HomepageImage.Picked -> picked
}

private fun HomepageColours.toJson(stored: JsonObject?): JsonObject {
    fun Map<String, String>.json() = JsonObject(mapValues { JsonPrimitive(it.value) })
    return JsonObject(
        stored.orEmpty() + mapOf("name" to JsonPrimitive(name), "id" to JsonPrimitive(id), "light" to light.json(), "dark" to dark.json()),
    )
}
