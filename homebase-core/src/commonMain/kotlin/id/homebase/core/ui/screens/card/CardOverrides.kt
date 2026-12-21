package id.homebase.core.ui.screens.card

import id.homebase.api.util.strictBoolean
import id.homebase.api.util.strictDouble
import id.homebase.api.util.strictString
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** Mirrors `CardOverrides` in odin-js `cards/overrides.ts`; property order matches the shared golden fixtures. */
@Serializable
data class CardOverrides(
    val palette: CardPalette? = null,
    val type: CardTypeface? = null,
    val portraits: List<CardPortrait>? = null,
    val blocks: List<CardBlock>? = null,
    val socials: String? = null,
    val fields: CardFields? = null,
    val background: String? = null,
    val backdrop: CardBackdrop? = null,
    val buttons: CardButtons? = null,
    val header: CardHeader? = null,
    val ownPhoto: CardOwnPhoto? = null,
    /** Stored top-level keys this app doesn't know, written back unchanged; unknown keys inside a known object (palette, buttons...) are not kept. */
    @Transient val extra: JsonObject = JsonObject(emptyMap()),
) {
    fun isEmpty(): Boolean = this == EMPTY

    fun toJson(): JsonObject {
        val known = cardJson.encodeToJsonElement(serializer(), this) as JsonObject
        val withFields = if (fields == null) known else JsonObject(known + ("fields" to JsonObject(known.getValue("fields").jsonObject + fields.extra)))
        return JsonObject(withFields + extra)
    }

    companion object {
        val EMPTY = CardOverrides()

        // Mirrors the web's applyOverrides: an undecodable value drops only itself, never its siblings.
        fun fromJson(json: JsonObject): CardOverrides =
            CardOverrides(
                extra = json.unknownKeys(serializer().descriptor),
                palette = json.field("palette") { o ->
                    CardPalette(
                        ground = o.colour("ground"), ink = o.colour("ink"), muted = o.colour("muted"),
                        accent = o.colour("accent"), surface = o.colour("surface"), surfaceInk = o.colour("surfaceInk"),
                    )
                },
                type = json.field("type") { o ->
                    CardTypeface(
                        display = o.strictString("display"), text = o.strictString("text"),
                        label = o.strictString("label"), displayCase = o.strictString("displayCase"),
                    )
                },
                portraits = (json["portraits"] as? JsonArray)?.mapNotNull { el ->
                    (el as? JsonObject)?.let { o ->
                        CardPortrait(
                            source = o.strictString("source"), shape = o.strictString("shape"), ring = o.strictDouble("ring"),
                            shadow = o.strictString("shadow"), tilt = o.strictDouble("tilt"), tape = o.strictBoolean("tape"), mono = o.strictBoolean("mono"),
                            size = o.strictString("size")?.takeIf { it in CardDesignSpecs.PORTRAIT_SIZES },
                        )
                    }
                },
                blocks = (json["blocks"] as? JsonArray)?.mapNotNull { el ->
                    val o = el as? JsonObject
                    // A kind the card no longer draws, such as the retired chat block, is dropped.
                    o?.strictString("kind")?.takeIf { it in CardDesignSpecs.BLOCK_KINDS }?.let { CardBlock(it, o.strictString("presentation")) }
                },
                socials = json.strictString("socials"),
                fields = json.field("fields") { o ->
                    CardFields(
                        order = o.texts("order"), hidden = o.texts("hidden"), hiddenSections = o.texts("hiddenSections"),
                        featured = o.strictString("featured"),
                        extra = o.unknownKeys(CardFields.serializer().descriptor),
                    )
                },
                background = CardBackgrounds.known(json.strictString("background")),
                backdrop = json.field("backdrop") { o ->
                    CardBackdrop(
                        strength = (o["strength"] as? JsonPrimitive)?.let(CardBackgrounds::strengthOf),
                        colour = o.colour("colour"),
                        from = o.colour("from"), to = o.colour("to"),
                        direction = o.strictString("direction")?.takeIf { it in CardBackgrounds.DIRECTIONS },
                        source = o.strictString("source")?.takeIf { it in CardBackgrounds.SOURCES },
                        dim = o.strictString("dim")?.takeIf { it in CardBackgrounds.DIMS },
                        id = o.strictString("id")?.takeIf { wallpaperOf(it) != null },
                        stops = (o["stops"] as? JsonArray)?.let { raw ->
                            raw.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(HEX_COLOUR::matches) }.takeIf { it.size == raw.size && it.size in 3..4 }
                        },
                        noise = o.strictBoolean("noise")?.takeIf { it },
                        animate = o.strictBoolean("animate")?.takeIf { it },
                    )
                }?.takeUnless { it == CardBackdrop() },
                buttons = json.field("buttons") { o ->
                    CardButtons(
                        fill = o.strictString("fill")?.takeIf { it in CardDesignSpecs.BUTTON_FILLS },
                        corners = o.strictString("corners")?.takeIf { it in CardDesignSpecs.BUTTON_CORNERS },
                        shadow = o.strictString("shadow")?.takeIf { it in CardDesignSpecs.BUTTON_SHADOWS },
                        colour = o.colour("colour"),
                        textColour = o.colour("textColour"),
                    )
                }?.orNull(),
                header = json.field("header") { o -> CardHeader.of(o.strictString("layout"), o.strictString("source")) },
                ownPhoto = json.field("ownPhoto") { o -> o.strictString("fileId")?.let { id -> o.strictString("key")?.let { CardOwnPhoto(id, it) } } },
            )

        // The web's colour(): anything but #RRGGBB is dropped, and the app's hexToArgb would throw on it.
        private fun JsonObject.colour(key: String): String? = strictString(key)?.takeIf { HEX_COLOUR.matches(it) }

        internal val HEX_COLOUR = Regex("^#[0-9a-fA-F]{6}$")

        private fun JsonObject.unknownKeys(known: SerialDescriptor) = JsonObject(filterKeys { it !in known.elementNames })

        private fun <T> JsonObject.field(key: String, read: (JsonObject) -> T): T? =
            (this[key] as? JsonObject)?.let(read)

        private fun JsonObject.texts(key: String): List<String>? =
            (this[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }

    }
}

/** A JSON number the web treats as a plain `number`; whole values stay integers on the wire so a read-save round trip is byte-stable. */
object CardNumberSerializer : KSerializer<Double> {
    override val descriptor = PrimitiveSerialDescriptor("CardNumber", PrimitiveKind.DOUBLE)
    override fun deserialize(decoder: Decoder): Double = decoder.decodeDouble()
    override fun serialize(encoder: Encoder, value: Double) {
        val whole = value.toLong()
        if (whole.toDouble() == value) encoder.encodeLong(whole) else encoder.encodeDouble(value)
    }
}

@Serializable
data class CardPalette(
    val ground: String? = null,
    val ink: String? = null,
    val muted: String? = null,
    val accent: String? = null,
    val surface: String? = null,
    val surfaceInk: String? = null,
)

@Serializable
data class CardTypeface(
    val display: String? = null,
    val text: String? = null,
    val label: String? = null,
    val displayCase: String? = null,
)

@Serializable
data class CardPortrait(
    val source: String? = null,
    val shape: String? = null,
    @Serializable(with = CardNumberSerializer::class) val ring: Double? = null,
    val shadow: String? = null,
    @Serializable(with = CardNumberSerializer::class) val tilt: Double? = null,
    val tape: Boolean? = null,
    val mono: Boolean? = null,
    val size: String? = null,
)

@Serializable
data class CardBlock(val kind: String, val presentation: String? = null)

/** How boxed, button and label blocks are drawn; a missing part keeps the block's own look. The colours win over any fill and backdrop. */
@Serializable
data class CardButtons(
    val fill: String? = null,
    val corners: String? = null,
    val shadow: String? = null,
    val colour: String? = null,
    val textColour: String? = null,
) {
    fun orNull(): CardButtons? = takeUnless { it == CardButtons() }
}

// Classic is no header at all, so an older reader draws the same card.
@Serializable
data class CardHeader(val layout: String, val source: String = CardHeaders.PHOTO) {
    companion object {
        fun of(layout: String?, source: String?): CardHeader? =
            layout?.takeIf { it in CardHeaders.LAYOUTS && it != CardHeaders.CLASSIC }
                ?.let { CardHeader(it, source?.takeIf { s -> s in CardHeaders.SOURCES } ?: CardHeaders.PHOTO) }
    }
}

object CardHeaders {
    const val CLASSIC = "classic"
    const val HERO = "hero"
    const val BANNER = "banner"
    const val PHOTO = "photo"
    const val COVER = "header"
    const val OWN = "own"
    const val NONE = "none"
    val LAYOUTS = listOf(CLASSIC, HERO, BANNER)
    val SOURCES = listOf(NONE, PHOTO, COVER, OWN)
}

/** An image file on the profile drive: a card's own photo, with the card's access rules, or a link's thumbnail, with the link's; see [CardPhotoStore]. */
@Serializable
data class CardOwnPhoto(val fileId: String, val key: String)

@Serializable
data class CardFields(
    val order: List<String>? = null,
    val hidden: List<String>? = null,
    val hiddenSections: List<String>? = null,
    /** The link attribute id drawn as the design's featured link; unset, the first link is. */
    val featured: String? = null,
    /** The web's `items` (header and text blocks) and any key a newer client adds; written back unchanged. */
    @Transient val extra: JsonObject = JsonObject(emptyMap()),
)

/** How a pattern, "gradient", "photo" or "wallpaper" [CardOverrides.background] is drawn; see odin-js `cards/overrides.ts` for the format. */
@Serializable
data class CardBackdrop(
    @Serializable(with = CardNumberSerializer::class) val strength: Double? = null,
    val colour: String? = null,
    val from: String? = null,
    val to: String? = null,
    val direction: String? = null,
    val source: String? = null,
    val dim: String? = null,
    val id: String? = null,
    val stops: List<String>? = null,
    val noise: Boolean? = null,
    val animate: Boolean? = null,
) {
    /** Only the fields [kind] reads, so the wire never carries another kind's leftovers. */
    fun forKind(kind: String): CardBackdrop? = when (kind) {
        CardBackgrounds.GRADIENT -> CardBackdrop(from = from, to = to, direction = direction, stops = stops, noise = noise.takeIf { it == true }, animate = animate.takeIf { it == true })
            .takeIf { from != null && to != null }
        CardBackgrounds.PHOTO -> CardBackdrop(source = source, dim = dim).takeUnless { it == CardBackdrop() }
        CardBackgrounds.WALLPAPER -> CardBackdrop(dim = dim, id = id).takeIf { id != null }
        CardBackgrounds.NONE -> null
        else -> CardBackdrop(strength = strength, colour = colour).takeUnless { it == CardBackdrop() }
    }
}
