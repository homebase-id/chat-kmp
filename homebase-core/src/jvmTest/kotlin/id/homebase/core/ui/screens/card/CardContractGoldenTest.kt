package id.homebase.core.ui.screens.card

import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.client.profile.ProfileWriteOptions
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.core.ui.screens.profile.computeAttributeEdit
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.uuid.Uuid
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Writes the JSON chat-kmp puts on the wire for the profile-card contract and pins it against the
 * copies checked in beside the odin-core and odin-js tests. Regenerate with CARD_GOLDEN_UPDATE=1.
 */
class CardContractGoldenTest {

    private val pretty = Json { prettyPrint = true }

    private val publicId = Uuid.parse("11111111-1111-4111-8111-111111111111")
    private val publicTag = Uuid.parse("22222222-2222-4222-8222-222222222222")
    private val friendsCircle = "33333333333343338333333333333333"
    private val familyCircle = "44444444444443338444444444444444"

    private val overrides = CardOverrides(
        palette = CardPalette(
            ground = "#112233", ink = "#F0F0F0", muted = "#99AABB", accent = "#ABCDEF", surface = "#223344", surfaceInk = "#FFFFFF",
        ),
        type = CardTypeface(display = "caveat", text = "newsreader", label = "space-mono", displayCase = "upper"),
        portraits = listOf(CardPortrait("photo", "square", ring = 2.0, shadow = "soft", tilt = 5.0, tape = true, mono = true)),
        blocks = listOf(CardBlock("posts", "row"), CardBlock("links", "button")),
        socials = "handles",
        buttons = CardButtons(fill = "glass", corners = "pill", shadow = "hard"),
    )

    private suspend fun captured(block: suspend (CardWireHarness) -> Unit): JsonElement {
        val wire = CardWireHarness()
        block(wire)
        return wire.putBodies.single()
    }

    private suspend fun store(wire: CardWireHarness) = ProfileRepositoryCardStore(wire.profileRepository())

    private fun golden(name: String, actual: JsonElement) {
        val text = pretty.encodeToString(JsonElement.serializer(), actual) + "\n"
        if (System.getenv("CARD_GOLDEN_UPDATE") == "1") {
            File("src/jvmTest/resources/card-contract/$name").writeText(text)
        }
        val checkedIn = assertNotNull(
            javaClass.classLoader.getResource("card-contract/$name"),
            "missing fixture $name; run with CARD_GOLDEN_UPDATE=1",
        ).readText()
        assertEquals(checkedIn, text, "fixture $name is stale; run with CARD_GOLDEN_UPDATE=1 and copy it to odin-core and odin-js")
    }

    private val publicCard = ProfileCard(
        id = publicId,
        versionTag = publicTag,
        audience = CardAudience.Public,
        design = "board",
        overrides = overrides,
        priority = PUBLIC_CARD_PRIORITY,
        extra = buildJsonObject { put("futureKey", "kept") },
    )

    private fun circleCard(id: String, label: String, design: String, priority: Int) = ProfileCard(
        id = Uuid.random(),
        versionTag = Uuid.random(),
        audience = CardAudience.Circle(id, label),
        design = design,
        overrides = if (priority == 0) overrides else CardOverrides.EMPTY,
        priority = priority,
    )

    @Test
    fun savePublicCardCreate() = runTest {
        golden("save-public-card.json", captured { it.cardRepository().savePublic("board", overrides) })
    }

    private fun savesBackground(name: String, background: String, backdrop: CardBackdrop) = runTest {
        golden(name, captured { it.cardRepository().savePublic(CardDesign.LINKS, CardOverrides(background = background, backdrop = backdrop)) })
    }

    @Test
    fun savePublicCardGradient() = savesBackground(
        "save-public-card-gradient.json", CardBackgrounds.GRADIENT,
        CardBackdrop(from = "#FF8A65", to = "#C2185B", direction = "diagonal", noise = true, animate = true),
    )

    @Test
    fun savePublicCardMesh() = savesBackground(
        "save-public-card-mesh.json", CardBackgrounds.GRADIENT,
        CardBackdrop(from = "#C8B6FF", to = "#FFD6A5", direction = "diagonal", stops = listOf("#C8B6FF", "#FFC8DD", "#FFD6A5"), noise = true),
    )

    @Test
    fun savePublicCardPatternStrength() = savesBackground("save-public-card-pattern-strength.json", "dots", CardBackdrop(strength = 0.45))

    @Test
    fun savePublicCardPatternColour() = savesBackground("save-public-card-pattern-colour.json", "dots", CardBackdrop(strength = 0.45, colour = "#3D5AFE"))

    @Test
    fun savePublicCardEdit() = runTest {
        golden("save-public-card-edit.json", captured {
            store(it).save(publicCard.toData(), ProfileVisibility.ANONYMOUS, publicId, publicTag, ProfileWriteOptions(publicCard.priority))
        })
    }

    @Test
    fun saveCircleCard() = runTest {
        val card = circleCard(friendsCircle, "Friends", "dossier", 0)
        golden("save-circle-card.json", captured {
            store(it).save(card.toData(), ProfileVisibility.CONNECTED, null, null, ProfileWriteOptions(card.priority))
        })
    }

    @Test
    fun saveCircleCardWithFieldChoices() = runTest {
        val fields = CardFields(
            order = listOf(FIELD_LINK_B, FIELD_LINK_A, FIELD_INSTAGRAM, FIELD_TWITTER),
            hidden = listOf(FIELD_BIO, FIELD_STATUS),
        )
        val card = circleCard(friendsCircle, "Friends", "dossier", 0).copy(overrides = CardOverrides(socials = "bar", fields = fields))
        golden("save-circle-card-fields.json", captured {
            store(it).save(card.toData(), ProfileVisibility.CONNECTED, null, null, ProfileWriteOptions(card.priority))
        })
    }

    @Test
    fun savePublicCardFeatured() = runTest {
        golden("save-public-card-featured.json", captured {
            it.cardRepository().savePublic(CardDesign.LINKS, CardOverrides(fields = CardFields(featured = FIELD_LINK_B)))
        })
    }

    @Test
    fun linkAttributeWithItsLook() {
        val link = ProfileAttribute(
            id = Uuid.random(),
            type = ProfileAttributeTypes.LINK,
            versionTag = Uuid.random(),
            visibility = ProfileVisibility.ANONYMOUS,
            data = buildJsonObject {
                put(ProfileAttributeTypes.KEY_LINK_TEXT, "Red Book")
                put(ProfileAttributeTypes.KEY_LINK_TARGET, "https://bree.example/red-book")
            },
        )
        val updates = mapOf(
            ProfileAttributeTypes.KEY_LINK_TEXT to "Red Book",
            ProfileAttributeTypes.KEY_LINK_TARGET to "https://bree.example/red-book",
            ProfileAttributeTypes.KEY_LINK_STYLE to CardLinkLook.THUMB,
            ProfileAttributeTypes.KEY_LINK_ICON to "book",
        )
        val edit = assertNotNull(computeAttributeEdit(link, link.type, updates, ProfileAudience.Public, ProfileAudience.Public))
        golden("link-attribute.json", CardLinkLook.withThumb(edit.data, CardOwnPhoto("3f2a1b4c-5d6e-4f70-8a9b-0c1d2e3f4a5b", LINK_THUMB_KEY)))
    }

    @Test
    fun renderPayloadLinkVisuals() {
        val payload = CardPayload(
            design = CardDesign.LINKS,
            data = CardData(
                odinId = "frodo.dotyou.cloud",
                links = listOf(
                    CardLink("1", "Shire Weekly", "https://shire.example/weekly", style = CardLinkLook.THUMB, thumb = CardImage("data:image/png;base64,iVBORw0KGgo=")),
                    CardLink("2", "Code", "https://github.com/frodo"),
                    CardLink("3", "Red Book", "https://bree.example/red-book", style = CardLinkLook.ICON, icon = "book", featured = true),
                    CardLink("4", "Plain", "https://plain.example", style = CardLinkLook.NONE),
                ),
            ),
        )
        golden("render-payload-link-visuals.json", OdinSystemSerializer.json.parseToJsonElement(payload.toJson()))
    }

    @Test
    fun storedSetIsWhatTheCardPickerReads() {
        val circles = listOf(
            circleCard(familyCircle, "Family", "collage", 5),
            circleCard(friendsCircle, "Friends", "dossier", 2),
        )
        val stored = buildJsonArray {
            for ((card, visibility) in listOf(publicCard to ProfileVisibility.ANONYMOUS) + circles.map { it to ProfileVisibility.CONNECTED }) {
                val circleId = (card.audience as? CardAudience.Circle)?.id
                add(buildJsonObject {
                    put("visibility", visibility.wireValue)
                    put("circleIds", JsonArray(listOfNotNull(circleId).map(::JsonPrimitive)))
                    put("priority", card.priority)
                    put("data", card.toData())
                })
            }
        }
        golden("stored-card-set.json", stored)

        val roundTripped = listOf(publicCard to ProfileVisibility.ANONYMOUS)
            .plus(circles.map { it to ProfileVisibility.CONNECTED })
            .map { (card, visibility) ->
                val circleId = (card.audience as? CardAudience.Circle)?.id
                ProfileAttribute(
                    id = card.id,
                    type = ProfileAttributeTypes.PROFILE_CARD,
                    versionTag = card.versionTag,
                    visibility = visibility,
                    data = card.toData(),
                    acl = AccessControlList(requiredSecurityGroup = visibility.wireValue, circleIdList = listOfNotNull(circleId)),
                    priority = card.priority,
                )
            }.profileCards()
        assertEquals(3, roundTripped.size)
        assertEquals(overrides, roundTripped.first { it.audience is CardAudience.Public }.overrides)
    }

    @Test
    fun renderPayload() {
        val payload = CardPayload(
            design = "board",
            data = CardData(
                odinId = "frodo.dotyou.cloud",
                firstName = "Frodo",
                surName = "Baggins",
                displayName = "Frodo Baggins",
                headline = "Ring bearer",
                bio = "Short bio",
                photo = CardImage("data:image/png;base64,iVBORw0KGgo="),
                links = listOf(CardLink("1", "Site", "https://example.com")),
                socials = listOf(CardSocial("twitter", "frodo")),
            ),
        )
        golden("render-payload.json", OdinSystemSerializer.json.parseToJsonElement(payload.toJson()))
    }

    private fun builtPayload(audience: CardAudience, design: String, overrides: CardOverrides) =
        OdinSystemSerializer.json.parseToJsonElement(
            buildCardPayload(
                odinId = "frodo.dotyou.cloud",
                attributes = emptyList(),
                design = design,
                photoSrc = "data:image/png;base64,iVBORw0KGgo=",
                headerSrc = null,
                tagLine = "Ring bearer",
                audience = audience,
                overrides = overrides,
            ).toJson(),
        )

    @Test
    fun renderPayloadPublicFromTheRealBuilder() {
        golden("render-payload-public.json", builtPayload(CardAudience.Public, "board", overrides))
    }

    @Test
    fun renderPayloadCircleFromTheRealBuilder() {
        golden("render-payload-circle.json", builtPayload(CardAudience.Circle(friendsCircle, "Friends"), "dossier", overrides))
    }
}

private const val FIELD_BIO = "bbbbbbbb-0000-4000-8000-000000000001"
private const val FIELD_STATUS = "bbbbbbbb-0000-4000-8000-000000000002"
private const val FIELD_LINK_A = "bbbbbbbb-0000-4000-8000-000000000003"
private const val FIELD_LINK_B = "bbbbbbbb-0000-4000-8000-000000000004"
private const val FIELD_TWITTER = "bbbbbbbb-0000-4000-8000-000000000005"
private const val FIELD_INSTAGRAM = "bbbbbbbb-0000-4000-8000-000000000006"
