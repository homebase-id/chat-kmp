package id.homebase.core.ui.screens.card

import id.homebase.core.config.FAMILY_CIRCLE_ID
import id.homebase.core.config.FRIENDS_CIRCLE_ID
import id.homebase.core.config.WORK_CIRCLE_ID
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.ui.screens.profile.PROFILE_TYPE_FIELDS
import id.homebase.core.ui.screens.profile.computeAttributeEdit
import id.homebase.core.ui.screens.profile.ProfileField
import id.homebase.core.ui.screens.profile.visiblePhoto
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.uuid.Uuid
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Every design (including links) x public/circle x with/without overrides, built by the real buildCardPayload from real
 * attributes, plus the design specs. Regenerate with CARD_GOLDEN_UPDATE=1 and copy to odin-js.
 */
class CardDesignMatrixGoldenTest {

    private val pretty = Json { prettyPrint = true }
    private val friendsCircle = "33333333333343338333333333333333"

    private val overrides = CardOverrides(
        palette = CardPalette(ground = "#112233", ink = "#F0F0F0", muted = "#99AABB", accent = "#ABCDEF", surface = "#223344", surfaceInk = "#FFFFFF"),
        type = CardTypeface(display = "caveat", text = "newsreader", label = "space-mono", displayCase = "upper"),
        portraits = listOf(CardPortrait("photo", "rounded", ring = 2.0, shadow = "soft", tilt = 5.0, tape = true, mono = true, size = "large")),
        blocks = listOf(CardBlock("posts", "row"), CardBlock("links", "button"), CardBlock("moments", "boxed")),
        socials = "handles",
        buttons = CardButtons(fill = "glass", corners = "pill", shadow = "hard"),
    )

    private val designs = CardDesign.all

    private fun record(type: String, tier: ProfileVisibility, data: Map<String, JsonPrimitive>, circles: List<String> = emptyList()) = ProfileAttribute(
        id = Uuid.random(),
        type = type,
        versionTag = Uuid.random(),
        visibility = tier,
        data = JsonObject(data),
        acl = AccessControlList(requiredSecurityGroup = tier.wireValue, circleIdList = circles),
        priority = 0,
    )

    private fun fields(tier: ProfileVisibility, vararg values: Pair<ProfileField, String>): List<ProfileAttribute> {
        val byField = mapOf(*values)
        return PROFILE_TYPE_FIELDS.mapNotNull { (type, fs) ->
            val data = fs.mapNotNull { (field, key) -> byField[field]?.let { key to JsonPrimitive(it) } }.toMap()
            if (data.isEmpty()) null else record(type, tier, data)
        }
    }

    private fun link(text: String, target: String, tier: ProfileVisibility, circles: List<String> = emptyList()) = record(
        ProfileAttributeTypes.LINK, tier,
        mapOf(ProfileAttributeTypes.KEY_LINK_TEXT to JsonPrimitive(text), ProfileAttributeTypes.KEY_LINK_TARGET to JsonPrimitive(target)),
        circles,
    )

    private fun photo(key: String, tier: ProfileVisibility, circles: List<String> = emptyList()) =
        record(ProfileAttributeTypes.PHOTO, tier, mapOf(ProfileAttributeTypes.KEY_PROFILE_IMAGE to JsonPrimitive(key)), circles)

    internal val attributes: List<ProfileAttribute> =
        fields(ProfileVisibility.ANONYMOUS, ProfileField.GIVEN_NAME to "Frodo", ProfileField.SURNAME to "Baggins", ProfileField.TWITTER to "frodo") +
            link("Public site", "https://public.example.com/a", ProfileVisibility.ANONYMOUS) +
            link("Friends only", "https://friends.example.com/b", ProfileVisibility.CONNECTED, listOf(friendsCircle)) +
            photo("public-key", ProfileVisibility.ANONYMOUS) +
            photo("friends-key", ProfileVisibility.CONNECTED, listOf(friendsCircle))

    private fun payload(audience: CardAudience, design: String, overrides: CardOverrides): JsonElement {
        val key = attributes.visiblePhoto(audience.viewer())?.data?.get(ProfileAttributeTypes.KEY_PROFILE_IMAGE)
        return OdinSystemSerializer.json.parseToJsonElement(
            buildCardPayload(
                odinId = "frodo.dotyou.cloud",
                attributes = attributes,
                design = design,
                photoSrc = key?.let { "data:image/jpeg;base64,${(it as JsonPrimitive).content}" },
                headerSrc = null,
                tagLine = "Ring bearer",
                audience = audience,
                overrides = overrides,
            ).toJson(),
        )
    }

    private fun golden(name: String, actual: JsonElement) {
        val text = pretty.encodeToString(JsonElement.serializer(), actual) + "\n"
        if (System.getenv("CARD_GOLDEN_UPDATE") == "1") {
            File("src/jvmTest/resources/card-contract/$name").writeText(text)
            return
        }
        val checkedIn = assertNotNull(
            javaClass.classLoader.getResource("card-contract/$name"),
            "missing fixture $name; run with CARD_GOLDEN_UPDATE=1",
        ).readText()
        assertEquals(checkedIn, text, "fixture $name is stale; run with CARD_GOLDEN_UPDATE=1 and copy it to odin-js")
    }

    @Test
    fun everyDesignAudienceAndOverridesCombination() {
        val audiences = listOf("public" to CardAudience.Public, "circle" to CardAudience.Circle(friendsCircle, "Friends"))
        for (design in designs) for ((audienceName, audience) in audiences) for ((variant, o) in listOf("overrides" to overrides, "plain" to CardOverrides.EMPTY)) {
            golden("matrix-$design-$audienceName-$variant.json", payload(audience, design, o))
        }
    }

    @Test
    fun circlePayloadCarriesTheCirclePhotoAndPublicKeepsTheAnonymousOne() {
        val circle = payload(CardAudience.Circle(friendsCircle, "Friends"), "board", CardOverrides.EMPTY) as JsonObject
        val public = payload(CardAudience.Public, "board", CardOverrides.EMPTY) as JsonObject
        fun src(p: JsonObject) = ((p["data"] as JsonObject)["photo"] as JsonObject)["src"]
        assertEquals(JsonPrimitive("data:image/jpeg;base64,friends-key"), src(circle))
        assertEquals(JsonPrimitive("data:image/jpeg;base64,public-key"), src(public))
    }

    @Test
    fun designSpecs() {
        val json = buildJsonObject {
            put("ids", buildJsonArray { designs.forEach { add(JsonPrimitive(it)) } })
            put("specs", buildJsonObject {
                for (design in designs) {
                    val spec = CardDesignSpecs.of(design)
                    put(design, if (spec == null) JsonPrimitive("none") else buildJsonObject {
                        put("options", buildJsonArray { spec.options.map { it.name }.sorted().forEach { add(JsonPrimitive(it)) } })
                        put("portraitSlots", spec.portraitSlots)
                        put("schemes", buildJsonArray { spec.schemes.forEach { add(JsonPrimitive(it.id)) } })
                    })
                }
            })
            put("fonts", buildJsonArray { CardDesignSpecs.FONTS.forEach { add(JsonPrimitive(it)) } })
            put("portraitShapes", buildJsonArray { CardDesignSpecs.PORTRAIT_SHAPES.forEach { add(JsonPrimitive(it)) } })
            put("portraitSizes", buildJsonArray { CardDesignSpecs.PORTRAIT_SIZES.forEach { add(JsonPrimitive(it)) } })
            put("socialsStyles", buildJsonArray { CardDesignSpecs.SOCIALS_STYLES.forEach { add(JsonPrimitive(it)) } })
            put("blockKinds", buildJsonArray { CardDesignSpecs.BLOCK_KINDS.forEach { add(JsonPrimitive(it)) } })
            put("presentations", buildJsonArray { CardDesignSpecs.PRESENTATIONS.forEach { add(JsonPrimitive(it)) } })
            put("buttonFills", buildJsonArray { CardDesignSpecs.BUTTON_FILLS.forEach { add(JsonPrimitive(it)) } })
            put("buttonCorners", buildJsonArray { CardDesignSpecs.BUTTON_CORNERS.forEach { add(JsonPrimitive(it)) } })
            put("buttonShadows", buildJsonArray { CardDesignSpecs.BUTTON_SHADOWS.forEach { add(JsonPrimitive(it)) } })
            put("audienceTemplates", buildJsonObject {
                fun template(audience: CardAudience) = cardTemplateFor(audience)!!.let {
                    buildJsonObject {
                        put("design", it.design)
                        put("overrides", it.overrides.toJson())
                    }
                }
                put("public", template(CardAudience.Public))
                put("circles", buildJsonObject {
                    listOf(FAMILY_CIRCLE_ID, FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID).forEach { put(it, template(CardAudience.Circle(it, ""))) }
                })
            })
            put("schemeGrounds", buildJsonObject {
                for (design in designs) CardDesignSpecs.of(design)?.let { s -> put(design, buildJsonArray { s.schemes.forEach { add(JsonPrimitive(it.ground)) } }) }
            })
            put("schemeAccents", buildJsonObject {
                for (design in designs) CardDesignSpecs.of(design)?.let { s ->
                    put(design, buildJsonObject { s.schemes.forEach { sc -> put(sc.id, buildJsonArray { sc.accents.forEach { add(JsonPrimitive(it)) } }) } })
                }
            })
        }
        golden("design-specs.json", json)
    }

    @Test
    fun backgrounds() {
        val samples = CardBackgrounds.DIRECTIONS.mapIndexed { i, direction ->
            val (from, to) = GRADIENTS[i]
            CardOverrides(background = CardBackgrounds.GRADIENT, backdrop = CardBackdrop(from = from, to = to, direction = direction))
        } + CardBackgrounds.DIMS.mapIndexed { i, dim ->
            CardOverrides(background = CardBackgrounds.PHOTO, backdrop = CardBackdrop(source = CardBackgrounds.SOURCES[i % 2], dim = dim))
        } + listOf(0.6, 1.0).map { CardOverrides(background = "dots", backdrop = CardBackdrop(strength = it)) } +
            CardBackgrounds.DIMS.map { CardOverrides(background = CardBackgrounds.WALLPAPER, backdrop = CardBackdrop(dim = it, id = CARD_WALLPAPERS.first().id)) } +
            CardOverrides(background = CardBackgrounds.NONE)
        val json = buildJsonObject {
            put("variants", buildJsonObject {
                for (design in designs) put(design, buildJsonArray { CardBackgrounds.variantsFor(design).forEach { add(JsonPrimitive(it)) } })
            })
            put("samples", buildJsonArray { samples.forEach { add(it.prunedFor(CardDesign.LINKS).toJson()) } })
            put("wallpapers", buildJsonArray {
                CARD_WALLPAPERS.forEach { w ->
                    add(buildJsonObject {
                        put("id", JsonPrimitive(w.id))
                        put("tone", JsonPrimitive(w.tone))
                        put("average", JsonPrimitive(w.average))
                        put("extreme", JsonPrimitive(w.extreme))
                        put("dims", buildJsonArray { w.readableDims.forEach { add(JsonPrimitive(it)) } })
                    })
                }
            })
        }
        golden("backgrounds.json", json)
    }

    @Test
    fun headers() {
        val samples = listOf("hero", "banner").flatMap { layout ->
            listOf(CardHeaders.NONE, CardHeaders.PHOTO, CardHeaders.COVER).map { source -> CardOverrides().with(CardOption.HEADER_LAYOUT, layout).with(CardOption.HEADER_SOURCE, source) }
        }
        val json = buildJsonObject {
            put("layouts", buildJsonObject {
                for (design in designs) {
                    val offered = CardDesignSpecs.of(design)?.options.orEmpty().contains(CardOption.HEADER_LAYOUT)
                    put(design, buildJsonArray { (if (offered) CardHeaders.LAYOUTS else listOf(CardHeaders.CLASSIC)).forEach { add(JsonPrimitive(it)) } })
                }
            })
            put("samples", buildJsonArray { samples.forEach { add(it.prunedFor(CardDesign.LINKS).toJson()) } })
        }
        golden("headers.json", json)
    }
}
