@file:OptIn(ExperimentalUuidApi::class, ExperimentalTestApi::class)

package id.homebase.core.ui.screens.card

import id.homebase.core.config.FRIENDS_CIRCLE_ID
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.core.ui.screens.profile.ATTRIBUTE_SPECS
import id.homebase.core.ui.screens.profile.PROFILE_TYPE_FIELDS
import id.homebase.core.ui.screens.profile.SOCIAL_ATTRIBUTE_TYPES
import kotlin.test.Test
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

class CardAddGroupTest {

    private fun attribute(type: String, key: String, value: String) = ProfileAttribute(
        id = Uuid.random(),
        type = type,
        versionTag = Uuid.random(),
        visibility = ProfileVisibility.ANONYMOUS,
        data = JsonObject(mapOf(key to JsonPrimitive(value))),
        acl = AccessControlList(requiredSecurityGroup = ProfileVisibility.ANONYMOUS.wireValue),
    )

    // The add chips belong to the profile editor; a card's editor puts them behind one Add button.
    private fun ComposeUiTest.editor(vararg attributes: ProfileAttribute, card: CardAudience = CardAudience.Public, cards: Boolean = false) {
        val items = cardContentItems(attributes.toList(), emptyList(), card)
        setContent {
            MaterialTheme {
                CardContentEditor(
                    card = card,
                    items = items,
                    circles = emptyList(),
                    photo = CardPhotoUi(photo = null, own = false, canChange = true, busy = false),
                    enabled = true,
                    showCardsButton = cards,
                    onAudience = { _, _ -> },
                    onEdit = { _, _, _, _ -> },
                    onDelete = {},
                    onAdd = { _, _, _ -> },
                    onChangePhoto = {},
                    onRemovePhoto = {},
                )
            }
        }
    }

    private fun ComposeUiTest.chip(label: String) = onNodeWithContentDescription("Add new: $label")

    @Test
    fun socialStaysAvailableWhileANetworkIsUnused() = runComposeUiTest {
        editor(attribute(ProfileAttributeTypes.TWITTER, ProfileAttributeTypes.KEY_TWITTER, "frodo"))
        chip("Social").assertIsEnabled()
    }

    @Test
    fun socialIsLeftOutOnceEveryNetworkIsUsed() = runComposeUiTest {
        editor(*SOCIAL_ATTRIBUTE_TYPES.map { attribute(it, PROFILE_TYPE_FIELDS.getValue(it).single().second, "samgamgee") }.toTypedArray())
        chip("Social").assertDoesNotExist()
        chip("Link").assertIsEnabled()
    }

    @Test
    fun theWebConsolesOtherNetworksAreStillOfferedOnceTheFirstFiveAreUsed() = runComposeUiTest {
        editor(
            attribute(ProfileAttributeTypes.TWITTER, ProfileAttributeTypes.KEY_TWITTER, "samgamgee"),
            attribute(ProfileAttributeTypes.FACEBOOK, ProfileAttributeTypes.KEY_FACEBOOK, "sam.gamgee"),
            attribute(ProfileAttributeTypes.INSTAGRAM, ProfileAttributeTypes.KEY_INSTAGRAM, "@samgamgee"),
            attribute(ProfileAttributeTypes.TIKTOK, ProfileAttributeTypes.KEY_TIKTOK, "samgamgee"),
            attribute(ProfileAttributeTypes.LINKEDIN, ProfileAttributeTypes.KEY_LINKEDIN, "samgamgee"),
        )
        chip("Social").assertIsEnabled()
    }

    @Test
    fun everySocialTheEditorOffersHasALabelIconAndOneField() {
        SOCIAL_ATTRIBUTE_TYPES.forEach { type ->
            kotlin.test.assertTrue(ATTRIBUTE_SPECS.any { it.type == type }, type)
            kotlin.test.assertEquals(1, PROFILE_TYPE_FIELDS.getValue(type).size, type)
        }
        kotlin.test.assertTrue(CARD_SOCIAL_TYPES.all { it in SOCIAL_ATTRIBUTE_TYPES })
    }

    @Test
    fun anUnlinkableSocialIsListedInTheEditorButNeverDrawnOnTheCard() {
        val steam = cardContentItems(listOf(attribute(ProfileAttributeTypes.STEAM, ProfileAttributeTypes.KEY_STEAM, "samgamgee")), emptyList(), CardAudience.Public).single()
        kotlin.test.assertTrue(steam.shown)
        kotlin.test.assertFalse(steam.renderable)
    }

    @Test
    fun repeatableKindsStayAddableWhileATypeTheProfileHasIsLeftOut() = runComposeUiTest {
        editor(
            attribute(ProfileAttributeTypes.EMAIL, ProfileAttributeTypes.KEY_EMAIL, "frodo@shire.me"),
            attribute(ProfileAttributeTypes.PHONE, ProfileAttributeTypes.KEY_PHONE, "+14155550123"),
            attribute(ProfileAttributeTypes.BIO_SUMMARY, ProfileAttributeTypes.KEY_SHORT_BIO, "Hobbit"),
        )
        chip("Email").assertIsEnabled()
        chip("Phone").assertIsEnabled()
        chip("Link").assertIsEnabled()
        chip("Bio").assertDoesNotExist()
    }

    @Test
    fun anEmptyCardSaysSoInOneLineOfText() = runComposeUiTest {
        editor(card = CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends"), cards = true)
        onNodeWithText("Nothing else on this card yet. Add something below.").assertExists()
    }
}
