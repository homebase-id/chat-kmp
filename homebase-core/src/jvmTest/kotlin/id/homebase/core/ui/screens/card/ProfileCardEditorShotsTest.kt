package id.homebase.core.ui.screens.card

import id.homebase.core.config.FAMILY_CIRCLE_ID
import id.homebase.core.config.FRIENDS_CIRCLE_ID
import id.homebase.core.config.WORK_CIRCLE_ID
import org.jetbrains.compose.resources.stringResource
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.core.ui.screens.contactbook.CreateCircleError
import id.homebase.core.ui.screens.contactbook.CreateCircleSheet
import id.homebase.core.ui.screens.contactbook.CreateCircleUiState
import id.homebase.core.ui.theme.HomebaseTheme
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import javax.imageio.ImageIO
import androidx.compose.ui.test.assertCountEquals
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.core.image.HomebaseImageData

/**
 * Renders the card editor's chrome in every state, light and dark, to PNGs for design review.
 * The live card is a WebView that can't render here, so a flat stand-in in the design's base colour takes its place.
 * Set CARD_SHOTS_DIR to write the images; without it the states are only composed.
 */
@OptIn(ExperimentalTestApi::class)
class ProfileCardEditorShotsTest {

    private val outDir: File? = System.getenv("CARD_SHOTS_DIR")?.let(::File)?.also { it.mkdirs() }
    private val realPreviewDir: File? = System.getenv("CARD_REAL_PREVIEW_DIR")?.let(::File)

    private data class Shot(
        val name: String,
        val state: ProfileCardUiState,
        val mode: EditorMode = EditorMode.Design,
        val photo: CardPhotoUi = CardPhotoUi(photo = null, own = false, canChange = true, busy = false),
        val preview: Preview = Preview.Ready,
        val fontScale: Float = 1f,
        val rtl: Boolean = false,
        val widthDp: Int = PHONE_W,
        val heightDp: Int = PHONE_H,
        val completesToggle: Boolean = false,
        val failsToggle: Boolean = false,
        val showCard: Boolean = true,
        val newCircle: Boolean = false,
        val act: ComposeUiTest.() -> Unit = {},
    )

    private enum class Preview { Ready, Loading, LoadFailed, CardFailed, Real }

    private fun card(audience: CardAudience, design: String = CardDesign.BOARD) =
        ProfileCard(id = Uuid.random(), versionTag = Uuid.random(), audience = audience, design = design)

    private val public = card(CardAudience.Public)
    private val friends = CardAudience.Circle("c1", "Friends")
    private val longCircle = CardAudience.Circle("c2", "Climbing partners from the Tuesday bouldering gym night")
    // A shown link makes Links a second block, so the Order tool has something to reorder.
    private val base = ProfileCardUiState(
        isCardReady = true,
        cards = listOf(public),
        attributes = listOf(attribute(ProfileAttributeTypes.LINK, ProfileAttributeTypes.KEY_LINK_TARGET, "https://shire.example", ProfileVisibility.ANONYMOUS)),
    )
    private val edited = base.copy(
        previewOverrides = CardOverrides(palette = CardPalette(accent = "#F26B5B"), socials = "bar", type = CardTypeface(display = "newsreader")),
    )

    private val boardForest = CardDesignSpecs.of(CardDesign.BOARD)!!.schemes.first { it.id == "forest" }
    private val schemed = base.copy(
        previewDesign = CardDesign.BOARD,
        previewOverrides = CardOverrides().with(CardOption.COLOURS, boardForest.ground).with(CardOption.ACCENT, boardForest.accents.first()),
    )
    private val collageSchemed = base.copy(
        previewDesign = CardDesign.COLLAGE,
        previewOverrides = CardOverrides().with(CardOption.COLOURS, CardDesignSpecs.of(CardDesign.COLLAGE)!!.schemes.first { it.id == "mist" }.ground),
    )
    private val dossierSchemed = base.copy(
        previewDesign = CardDesign.DOSSIER,
        previewOverrides = CardOverrides().with(CardOption.COLOURS, "#F4F1EA"),
    )

    private val ownColours = base.copy(
        previewDesign = CardDesign.BOARD,
        previewOverrides = CardOverrides(palette = CardPalette(ground = "#F5E6C8", ink = "#B8A07A", surface = "#3A2E1F", surfaceInk = "#F5E6C8")),
    )

    private val pickingColours: ComposeUiTest.() -> Unit = {
        tool("Ready-made styles")(this)
        onNodeWithText("Custom").performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeBy(SETTLE_MS)
    }

    private fun tool(description: String): ComposeUiTest.() -> Unit = {
        // The semantic click reaches a tool scrolled out of view and leaves no hover highlight behind.
        onNodeWithContentDescription(description).performSemanticsAction(SemanticsActions.OnClick)
        mainClock.advanceTimeBy(SETTLE_MS)
    }

    private val shots = listOf(
        Shot("01-design-public", base),
        Shot("02-design-unsaved", base.copy(previewDesign = CardDesign.POSTER)),
        Shot("03-design-saving", base.copy(previewDesign = CardDesign.COLLAGE, isSavingDesign = true)),
        Shot("03b-customise-saving", edited.copy(isSavingDesign = true)),
        Shot("04-customise-accent", edited),
        Shot("04b-customise-unedited", base),
        Shot("05-customise-heading-font", edited, act = tool("Heading font")),
        Shot("06-customise-portrait", edited, act = tool("Photo size")),
        Shot("07-customise-socials", edited, act = tool("Social links style")),
        Shot("08-customise-order", edited, act = tool("Section order")),
        Shot("09-customise-poster", base.copy(previewDesign = CardDesign.POSTER)),
        Shot("10-customise-empty", base.copy(previewDesign = "zine")),
        Shot("11-circle-card", base.copy(cards = listOf(public, card(friends)), selectedAudience = friends)),
        Shot("12-circle-long-name", base.copy(cards = listOf(public, card(longCircle)), selectedAudience = longCircle)),
        Shot("13-preview-loading", base.copy(isCardReady = false), preview = Preview.Loading),
        Shot("14-preview-load-failed", base.copy(loadFailed = true), preview = Preview.LoadFailed),
        Shot("15-preview-card-failed", base.copy(cardFailed = true), preview = Preview.CardFailed),
        Shot("16-font-scale-design", base.copy(previewDesign = CardDesign.POSTER), fontScale = 1.6f),
        Shot("17-font-scale-customise", edited, fontScale = 1.6f),
        Shot("17b-font-scale-fonts", edited, fontScale = 1.6f, act = tool("Heading font")),
        Shot("17c-font-scale-order", edited, fontScale = 1.6f, act = tool("Section order")),
        Shot("18-rtl-customise", edited, rtl = true, act = tool("Photo size")),
        Shot("18b-rtl-design", base, rtl = true),
        Shot("19-wide-design", base, widthDp = 900, heightDp = 820),
        Shot("19b-wide-customise", edited, widthDp = 900, heightDp = 820, act = tool("Section order")),
        Shot("19c-wide-socials", edited, widthDp = 900, heightDp = 820, act = tool("Social links style")),
        Shot("19d-wide-background", edited, widthDp = 900, heightDp = 820, act = tool("Background pattern")),
        Shot("20-small-phone-customise", edited, widthDp = 360, heightDp = 640, act = tool("Section order")),
        Shot("21-small-phone-design", base.copy(previewDesign = CardDesign.DOSSIER), widthDp = 360, heightDp = 640),
        Shot("22-small-phone-fonts", edited, widthDp = 360, heightDp = 640, act = tool("Body font")),
        Shot("30-redmi-design", base.copy(previewDesign = CardDesign.DOSSIER), widthDp = REDMI_W, heightDp = REDMI_H),
        Shot("32-redmi-design-unsaved", base.copy(previewDesign = CardDesign.COLLAGE), widthDp = REDMI_W, heightDp = REDMI_H),
        Shot("33-redmi-colours", schemed, widthDp = REDMI_W, heightDp = REDMI_H),
        Shot("35-redmi-accent", schemed, widthDp = REDMI_W, heightDp = REDMI_H, act = tool("Accent colour")),
        Shot("36-redmi-heading-font", schemed, widthDp = REDMI_W, heightDp = REDMI_H, act = tool("Heading font")),
        Shot("37-redmi-portrait", schemed, widthDp = REDMI_W, heightDp = REDMI_H, act = tool("Photo size")),
        Shot("38-redmi-socials", schemed, widthDp = REDMI_W, heightDp = REDMI_H, act = tool("Social links style")),
        Shot("39-redmi-order", schemed, widthDp = REDMI_W, heightDp = REDMI_H, act = tool("Section order")),
        Shot("40-redmi-collage-colours", collageSchemed, widthDp = REDMI_W, heightDp = REDMI_H),
        Shot("41-redmi-dossier-colours", dossierSchemed, widthDp = REDMI_W, heightDp = REDMI_H),
        Shot("42-redmi-poster-colours", base.copy(previewDesign = CardDesign.POSTER), widthDp = REDMI_W, heightDp = REDMI_H),
        Shot("43-desktop-own-colours", ownColours, widthDp = 1280, heightDp = 820, act = pickingColours),
        Shot("44-tablet-own-colours", ownColours, widthDp = 820, heightDp = 1180, act = pickingColours),
        Shot("45-desktop-own-colours-closed", ownColours, widthDp = 1280, heightDp = 820, act = tool("Ready-made styles")),
        Shot("46-redmi-own-colours", ownColours, widthDp = REDMI_W, heightDp = REDMI_H, act = pickingColours),
    )

    private class ViewerShot(
        val name: String,
        val state: ProfileCardUiState,
        val act: ComposeUiTest.() -> Unit = {},
        val popup: Boolean = false,
        val fontScale: Float = 1f,
        val rtl: Boolean = false,
        val widthDp: Int = PHONE_W,
        val heightDp: Int = PHONE_H,
    )

    private val work = CardAudience.Circle("c1", "Work")
    private val emergency = CardAudience.Circle("c3", "Emergency Location Access")
    private val withCircle = base.copy(cards = listOf(public, card(work, CardDesign.COLLAGE)), selectedAudience = work)

    private val viewerShots = listOf(
        ViewerShot("v01-public", base.copy(cards = listOf(public, card(work)))),
        ViewerShot("v02-circle", withCircle),
        ViewerShot("v04-exporting", withCircle.copy(isExporting = true)),
        ViewerShot("v13-long-circle", base.copy(cards = listOf(public, card(emergency)), selectedAudience = emergency)),
        ViewerShot("v14-long-circle-tiny", base.copy(cards = listOf(public, card(longCircle)), selectedAudience = longCircle)),
    )

    private val family = CardAudience.Circle("f", "Family")
    private fun virtual(audience: CardAudience) = card(audience).copy(id = Uuid.NIL)
    private val fixedSet = listOf(public, virtual(family), card(friends, CardDesign.COLLAGE), virtual(work))
    private val fixedFriends = base.copy(cards = fixedSet, selectedAudience = friends)
    private val fixedReadOnly = fixedFriends.copy(circleCardsSupported = false)
    private fun click(description: String): ComposeUiTest.() -> Unit = { onNodeWithContentDescription(description).performClick() }
    private fun clickText(text: String): ComposeUiTest.() -> Unit = { onNodeWithText(text).performClick() }
    private val fixedPublic = base.copy(cards = fixedSet, hasLocalPublicDesign = true)

    private val fixedViewerShots = listOf(
        ViewerShot("k6-v05-read-only", fixedReadOnly),
        ViewerShot("k6-v05b-read-only-why", fixedReadOnly, act = clickText("Why can't I edit?")),
        ViewerShot("k6-v06-single-card", base.copy(cards = listOf(public))),
        ViewerShot("k6-v08-virtual-circle", fixedFriends.copy(selectedAudience = family)),
        ViewerShot("k6-v09-reset-from-toolbar", fixedFriends, act = click("Reset to default design")),
        ViewerShot("k6-v10-public-saved", fixedPublic),
        ViewerShot("k6-v11-font-scale", fixedFriends, fontScale = 1.6f),
        ViewerShot("k6-v12-rtl-read-only", fixedReadOnly, rtl = true),
        ViewerShot("k6-v13-long-circle-small", base.copy(cards = fixedSet + card(longCircle), selectedAudience = longCircle), widthDp = 360, heightDp = 640),
        ViewerShot("k6-v15-public-virtual", base.copy(cards = listOf(virtual(CardAudience.Public)) + fixedSet.drop(1))),
    )

    private val fixedEditorShots = listOf(
        Shot("k6-e01-circle-design", fixedFriends),
        Shot("k6-e02-read-only-design", fixedReadOnly.copy(previewDesign = CardDesign.POSTER)),
        Shot("k6-e03-read-only-customise", fixedReadOnly),
        Shot("k6-e04-read-only-font-scale", fixedReadOnly, fontScale = 1.6f),
        Shot("k6-e05-read-only-small", fixedReadOnly, widthDp = 360, heightDp = 640),
        Shot("k6-e06-font-scale-design", fixedFriends, fontScale = 1.6f),
        Shot("k6-e07-small-design", fixedFriends, widthDp = 360, heightDp = 640),
        Shot("k6-e08-customise", edited.copy(cards = fixedSet, selectedAudience = friends)),
        Shot("k6-e09-customise-heading", edited.copy(cards = fixedSet, selectedAudience = friends), act = tool("Heading font")),
        Shot("k6-e10-customise-empty", base.copy(previewDesign = "zine")),
        Shot("k6-e11-long-circle", base.copy(cards = fixedSet + card(longCircle), selectedAudience = longCircle)),
        Shot("k6-e12-public-unsaved", base.copy(cards = listOf(virtual(CardAudience.Public)) + fixedSet.drop(1), previewDesign = CardDesign.POSTER)),
        Shot("k6-e13-loading", fixedFriends.copy(isCardReady = false), preview = Preview.Loading),
        Shot("k6-e14-load-failed", fixedFriends.copy(loadFailed = true), preview = Preview.LoadFailed),
        Shot("k6-e15-small-font-scale", fixedFriends, fontScale = 1.3f, widthDp = 360, heightDp = 640),
        Shot("k6-e16-small-font-scale-customise", edited.copy(cards = fixedSet, selectedAudience = friends), fontScale = 1.3f, widthDp = 360, heightDp = 640),
        Shot("k6-e17-customise-order", edited.copy(cards = fixedSet, selectedAudience = friends, previewDesign = CardDesign.BOARD), act = tool("Section order")),
        Shot("k6-e18-small-customise", edited.copy(cards = fixedSet, selectedAudience = friends), widthDp = 360, heightDp = 640),
        Shot("k6-e19-rtl-read-only", fixedReadOnly, rtl = true),
        Shot("k6-e20-rtl-customise", edited.copy(cards = fixedSet, selectedAudience = friends, previewDesign = CardDesign.BOARD), rtl = true, act = tool("Section order")),
        Shot("k6-e21-font-scale-order", edited.copy(cards = fixedSet, selectedAudience = friends, previewDesign = CardDesign.BOARD), fontScale = 1.6f, act = tool("Section order")),
        Shot("k6-e22-virtual-family", fixedFriends.copy(selectedAudience = family)),
    )

    private fun attribute(type: String, key: String, value: String, visibility: ProfileVisibility, circles: List<String>? = null) = ProfileAttribute(
        id = Uuid.random(),
        type = type,
        versionTag = Uuid.random(),
        visibility = visibility,
        data = JsonObject(mapOf(key to JsonPrimitive(value))),
        acl = AccessControlList(requiredSecurityGroup = visibility.wireValue, circleIdList = circles),
    )

    private val contentCircles = listOf(
        CardCircle(FAMILY_CIRCLE_ID, "Family"),
        CardCircle(FRIENDS_CIRCLE_ID, "Friends"),
        CardCircle(WORK_CIRCLE_ID, "Work"),
    )
    private val contentAttributes = listOf(
        attribute(ProfileAttributeTypes.NAME, ProfileAttributeTypes.KEY_GIVEN_NAME, "Samwise Gamgee", ProfileVisibility.ANONYMOUS),
        attribute(ProfileAttributeTypes.BIO_SUMMARY, ProfileAttributeTypes.KEY_SHORT_BIO, "Gardener, cook, second breakfast enthusiast", ProfileVisibility.ANONYMOUS),
        attribute(ProfileAttributeTypes.PHONE, ProfileAttributeTypes.KEY_PHONE, "+14155550123", ProfileVisibility.CONNECTED, listOf(FRIENDS_CIRCLE_ID)),
        attribute(ProfileAttributeTypes.LINK, ProfileAttributeTypes.KEY_LINK_TARGET, "https://shire.example/rosie", ProfileVisibility.CONNECTED, listOf(FRIENDS_CIRCLE_ID, WORK_CIRCLE_ID)),
        attribute(ProfileAttributeTypes.INSTAGRAM, ProfileAttributeTypes.KEY_INSTAGRAM, "samwise", ProfileVisibility.OWNER),
    )
    private val friendsCard = CardAudience.Circle(FRIENDS_CIRCLE_ID, "Friends")
    private val contentBase = base.copy(
        attributes = contentAttributes,
        circles = contentCircles,
        cards = listOf(public, card(friendsCard)),
    )
    private val familyCard = CardAudience.Circle(FAMILY_CIRCLE_ID, "Family")
    private val workCard = CardAudience.Circle(WORK_CIRCLE_ID, "Work")
    private val fullAttributes = listOf(
        attribute(ProfileAttributeTypes.EMAIL, ProfileAttributeTypes.KEY_EMAIL, "sam@shire.example", ProfileVisibility.ANONYMOUS),
        attribute(ProfileAttributeTypes.TWITTER, ProfileAttributeTypes.KEY_TWITTER, "samwise", ProfileVisibility.ANONYMOUS),
        attribute(ProfileAttributeTypes.LINKEDIN, ProfileAttributeTypes.KEY_LINKEDIN, "samwise-gamgee", ProfileVisibility.CONNECTED, listOf(WORK_CIRCLE_ID)),
        attribute(ProfileAttributeTypes.FACEBOOK, ProfileAttributeTypes.KEY_FACEBOOK, "sam.gamgee", ProfileVisibility.CONNECTED),
    )
    private val contentShots = listOf(
        Shot(
            "k14-editor-real-preview-work",
            contentBase.copy(cards = listOf(public, card(workCard, CardDesign.LINKS)), selectedAudience = workCard),
            widthDp = REDMI_W,
            heightDp = REDMI_H,
            preview = Preview.Real,
        ),
    )

    private val editorBase = contentBase.copy(
        attributes = contentAttributes + fullAttributes,
        cards = listOf(public, card(friendsCard), card(workCard)),
        selectedAudience = friendsCard,
    )
    private val editorWork = editorBase.copy(selectedAudience = workCard)
    private val editorPublic = editorBase.copy(selectedAudience = CardAudience.Public)
    private val editorEmpty = base.copy(attributes = emptyList(), circles = contentCircles, cards = listOf(public, card(friendsCard)), selectedAudience = friendsCard)
    private fun editor(name: String, state: ProfileCardUiState, w: Int = REDMI_W, h: Int = REDMI_H, fontScale: Float = 1f, rtl: Boolean = false, photo: CardPhotoUi = CardPhotoUi(null, false, true, false), showCard: Boolean = true, newCircle: Boolean = false, act: ComposeUiTest.() -> Unit = {}) =
        Shot(name, state, mode = EditorMode.Content, widthDp = w, heightDp = h, fontScale = fontScale, rtl = rtl, photo = photo, showCard = showCard, newCircle = newCircle, act = act)

    private fun templateCard(audience: CardAudience) = cardTemplateFor(audience)!!.let {
        ProfileCard(Uuid.NIL, Uuid.NIL, audience, it.design, it.overrides)
    }
    private val templateShots = listOf(
        "k15-editor-template-public" to CardAudience.Public,
        "k15-editor-template-family" to familyCard,
        "k15-editor-template-friends" to friendsCard,
        "k15-editor-template-work" to workCard,
    ).map { (name, audience) ->
        editor(name, editorBase.copy(cards = listOf(templateCard(audience)), selectedAudience = audience))
    }

    private val contentEditorShots = templateShots + listOf(
        editor("k12-editor-friends", editorBase),
        editor("k12-editor-public", editorPublic),
        editor("k12-editor-work", editorWork),
        editor("k12-editor-empty", editorEmpty),
        editor("k12-editor-small", editorBase, w = 360, h = 640),
        editor("k12-editor-font-scale", editorBase, fontScale = 1.6f),
        editor("k12-editor-rtl", editorBase, rtl = true),
        editor("k12-editor-wide", editorBase, w = 900, h = 820),
        editor("k12-editor-photo-own", editorBase, photo = CardPhotoUi(null, true, true, false)),
        editor("k12-editor-photo-circle-readonly", editorBase, photo = CardPhotoUi(null, false, false, false)),
        editor("k12-editor-photo-busy", editorBase, photo = CardPhotoUi(null, true, true, true)),
        editor("k12-editor-busy", editorBase.copy(isContentBusy = true)),
        editor("k16-profile-cards-off", editorPublic, showCard = false),
        editor("k16-profile-cards-off-friends", editorBase, showCard = false),
        editor("k16-profile-edit-item", editorBase, showCard = false, act = {
            onNodeWithTag("never_on_card_toggle").performSemanticsAction(SemanticsActions.OnClick)
            mainClock.advanceTimeBy(SETTLE_MS)
            onNode(SemanticsMatcher("edits the phone") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Edit Phone" }).performClick()
            mainClock.advanceTimeBy(SETTLE_MS)
        }),
        editor("k16-profile-add-more", editorBase, showCard = false, act = {
            onNodeWithContentDescription("Add new: More").performSemanticsAction(SemanticsActions.OnClick)
            mainClock.advanceTimeBy(SETTLE_MS)
        }),
    )

    private fun hiding(state: ProfileCardUiState, audience: CardAudience, vararg types: String) = state.copy(
        cards = state.cards.map { card ->
            if (!card.audience.isSameAs(audience)) card else card.copy(
                overrides = card.overrides.copy(fields = CardFields(hidden = state.attributes.filter { it.type in types }.map { it.id.toString() })),
            )
        },
    )
    private val k15Friends = hiding(editorBase, friendsCard, ProfileAttributeTypes.BIO_SUMMARY, ProfileAttributeTypes.TWITTER)
    private val k15Public = hiding(editorPublic, CardAudience.Public, ProfileAttributeTypes.TWITTER)
    private val k15AllHidden = hiding(editorBase, friendsCard, ProfileAttributeTypes.BIO_SUMMARY, ProfileAttributeTypes.TWITTER, ProfileAttributeTypes.LINK, ProfileAttributeTypes.EMAIL, ProfileAttributeTypes.FACEBOOK, ProfileAttributeTypes.NAME)
    private val k15Long = hiding(
        editorBase.copy(cards = editorBase.cards + card(longCircle), circles = editorBase.circles + CardCircle(longCircle.id, longCircle.label), selectedAudience = longCircle),
        longCircle, ProfileAttributeTypes.BIO_SUMMARY,
    )
    private val TALL = 1500
    private val k15Reorder = editorBase.copy(
        attributes = editorBase.attributes + listOf("recipes", "garden").map { attribute(ProfileAttributeTypes.LINK, ProfileAttributeTypes.KEY_LINK_TARGET, "https://bagend.example/$it", ProfileVisibility.CONNECTED, listOf(FRIENDS_CIRCLE_ID)) },
    )
    private val k15Shots = listOf(
        editor("k15-friends", k15Friends, h = TALL),
        editor("k15-friends-top", k15Friends),
        editor("k15-public", k15Public, h = TALL),
        editor("k15-work", hiding(editorWork, workCard, ProfileAttributeTypes.LINK), h = TALL),
        editor("k15-all-hidden", k15AllHidden, h = TALL),
        editor("k15-empty", editorEmpty, h = TALL),
        editor("k15-single-card", k15Public.copy(cards = listOf(public)), h = TALL),
        editor("k15-long-circle", k15Long, h = TALL),
        editor("k15-font-scale", k15Friends, fontScale = 1.6f, h = 2200),
        editor("k15-rtl", k15Friends, rtl = true, h = TALL),
        editor("k15-small", k15Friends, w = 360, h = TALL),
        editor("k15-busy", k15Friends.copy(isContentBusy = true), h = TALL),
        editor("k15-wide", k15Friends, w = 900, h = 1100),
        editor("k15-reorder", k15Reorder, w = 360, h = TALL),
        editor("k15-reorder-menu", k15Reorder, w = 360, act = {
            mainClock.autoAdvance = true
            onAllNodesWithTag("field_handle", useUnmergedTree = true)[2].performScrollTo()
            mainClock.autoAdvance = false
            onAllNodesWithTag("field_handle", useUnmergedTree = true)[1].performSemanticsAction(SemanticsActions.OnClick)
            mainClock.advanceTimeBy(SETTLE_MS)
        }),
        editor("k15-reorder-drag", k15Reorder, w = 360, act = {
            mainClock.autoAdvance = true
            onAllNodesWithTag("field_handle", useUnmergedTree = true)[2].performScrollTo()
            mainClock.autoAdvance = false
            onAllNodesWithTag("field_handle", useUnmergedTree = true)[1].performTouchInput {
                down(center)
                repeat(4) { moveBy(androidx.compose.ui.geometry.Offset(0f, 12f)) }
            }
            mainClock.advanceTimeBy(SETTLE_MS)
        }),
        editor("k15-public-not-on-card", k15Public, h = TALL),
        editor("k15-add-sheet", k15Friends, act = {
            onNodeWithTag("content_add").performSemanticsAction(SemanticsActions.OnClick)
            mainClock.advanceTimeBy(SETTLE_MS)
        }),
        editor("k15-loading", k15Friends.copy(cards = emptyList())),
        editor("k15-error", k15Friends.copy(cards = emptyList(), loadFailed = true)),
        editor("k15-empty-small", editorEmpty, w = 360, h = 640),
    )

    @Test
    fun k15FieldDisplayRendersEveryState() {
        for (dark in listOf(false, true)) {
            for (shot in k15Shots) render(shot, dark)
        }
    }

    private fun polishCustomise(name: String, state: ProfileCardUiState, act: ComposeUiTest.() -> Unit = {}) =
        Shot(name, state, widthDp = REDMI_W, heightDp = REDMI_H, act = act)

    // Each card wears its real template plus an accent, and the circles have emoji, as a filled account would.
    private fun filledCard(audience: CardAudience) = cardTemplateFor(audience)!!.let {
        val accent = CardDesignSpecs.accentsFor(it.design, it.overrides.palette?.ground).first()
        card(audience, it.design).copy(overrides = it.overrides.with(CardOption.ACCENT, accent))
    }
    private val polishBase = editorBase.copy(
        cards = listOf(filledCard(CardAudience.Public), filledCard(friendsCard), filledCard(workCard)),
        circles = listOf(
            CardCircle(FAMILY_CIRCLE_ID, "Family"),
            CardCircle(FRIENDS_CIRCLE_ID, "Friends", "\uD83E\uDDD7"),
            CardCircle(WORK_CIRCLE_ID, "Work", "\uD83D\uDCBC"),
        ),
    )
    private val polishWork = polishBase.copy(selectedAudience = workCard)

    private val polishShots = listOf(
        editor("p01-edit-profile-new-circle", polishBase, newCircle = true),
        editor("p02-edit-profile-preview", polishWork, act = {
            onAllNodesWithContentDescription("Preview").onFirst().performClick()
            mainClock.advanceTimeBy(SETTLE_MS)
        }),
        Shot(
            "p03-content-style",
            polishBase.copy(previewDesign = CardDesign.BOARD),
            widthDp = REDMI_W,
            heightDp = REDMI_H,
            act = tool("Content style"),
        ),
        polishCustomise("p24-styles-board", schemed),
        polishCustomise("p25-styles-poster", base.copy(previewDesign = CardDesign.POSTER)),
        polishCustomise("p26-styles-applied", base.copy(previewDesign = CardDesign.BOARD, previewOverrides = CardOverrides().withStyle(cardStylesFor(CardDesign.BOARD)[3], CardDesign.BOARD))),
        Shot("p27-styles-font-scale", base.copy(previewDesign = CardDesign.BOARD), widthDp = REDMI_W, heightDp = REDMI_H, fontScale = 1.6f),
        Shot("p28-styles-wide", schemed, widthDp = 900, heightDp = 820),
        Shot("p29-styles-small-order", base.copy(previewDesign = CardDesign.BOARD), widthDp = 360, heightDp = 640, act = tool("Section order")),
        Shot("p30-styles-wide-applied", base.copy(previewDesign = CardDesign.BOARD, previewOverrides = CardOverrides().withStyle(cardStylesFor(CardDesign.BOARD)[2], CardDesign.BOARD)), widthDp = 1200, heightDp = 820),
        polishCustomise("p09-accent-dark-scheme", schemed, tool("Accent colour")),
        polishCustomise("p10-accent-light-scheme", collageSchemed, tool("Accent colour")),
        polishCustomise("p11-accent-default-scheme", base, tool("Accent colour")),
        polishCustomise(
            "p12-accent-saved-off-palette",
            base.copy(previewDesign = CardDesign.BOARD, previewOverrides = CardOverrides().with(CardOption.COLOURS, boardForest.ground).with(CardOption.ACCENT, "#123456")),
            tool("Accent colour"),
        ),
        polishCustomise("p13-colours-row", schemed),
        polishCustomise("p31-styles-bare-default", base.copy(previewDesign = CardDesign.COLLAGE)),
        polishCustomise("p32-styles-friends-template-sage", base.copy(previewDesign = CardDesign.COLLAGE, previewOverrides = cardTemplateFor(friendsCard)!!.overrides)),
        polishCustomise("p34-styles-public-template-mint", base.copy(previewDesign = CardDesign.LINKS, previewOverrides = NEW_CARD_TEMPLATE.overrides)),
        polishCustomise(
            "p35-styles-default-keeps-fonts",
            base.copy(previewDesign = CardDesign.BOARD, previewOverrides = CardOverrides().with(CardOption.DISPLAY_FONT, "caveat").with(CardOption.PORTRAIT_SHAPE, "ellipse").prunedFor(CardDesign.BOARD)),
        ),
    ) + CardDesign.all.flatMap { design ->
        listOf(1f, 1.6f).map { scale ->
            Shot("p33-styles-$design-360-x$scale", base.copy(previewDesign = design), widthDp = 360, heightDp = 720, fontScale = scale)
        }
    } + listOf(
        polishCustomise("p14-colours-saved-off-design", base.copy(previewOverrides = CardOverrides().with(CardOption.COLOURS, "#1E5B45"))),
        polishCustomise("p36-background-row", base.copy(previewDesign = CardDesign.BOARD), tool("Background pattern")),
        polishCustomise(
            "p37-background-gradient",
            base.copy(previewDesign = CardDesign.LINKS, previewOverrides = CardOverrides().withBackdrop(CardBackgrounds.GRADIENT, CardBackdrop(from = "#FBD3C4", to = "#F6B6CF", direction = "down"))),
            tool("Background pattern"),
        ),
        polishCustomise(
            "p38-background-strength",
            base.copy(previewDesign = CardDesign.BOARD, previewOverrides = CardOverrides(background = "dots", backdrop = CardBackdrop(strength = 1.0))),
            tool("Background pattern"),
        ),
        polishCustomise(
            "p39-background-wallpaper",
            base.copy(previewDesign = CardDesign.LINKS, previewOverrides = CardOverrides().withBackdrop(CardBackgrounds.WALLPAPER, CardBackdrop(dim = "medium", id = "pool"))),
            tool("Background pattern"),
        ),
    )

    @Test
    fun polishedEditorSurfacesRender() {
        for (dark in listOf(false, true)) {
            for (shot in polishShots) render(shot, dark)
        }
    }


    private val photoTool = tool("Photo size")
    private val links = base.copy(previewDesign = CardDesign.LINKS)
    private fun photoShot(name: String, state: ProfileCardUiState, widthDp: Int = REDMI_W, fontScale: Float = 1f, rtl: Boolean = false) =
        Shot(name, state, widthDp = widthDp, heightDp = REDMI_H, fontScale = fontScale, rtl = rtl, act = photoTool)

    private val k18Shots = listOf(
        photoShot("k18-01-photo-board-default", base),
        photoShot(
            "k18-02-photo-board-large-rounded",
            base.copy(previewOverrides = CardOverrides().with(CardOption.PORTRAIT_SIZE, "large").with(CardOption.PORTRAIT_SHAPE, "rounded")),
        ),
        photoShot("k18-03-photo-collage-small", base.copy(previewDesign = CardDesign.COLLAGE, previewOverrides = CardOverrides().with(CardOption.PORTRAIT_SIZE, "small"))),
        photoShot("k18-04-photo-dossier", base.copy(previewDesign = CardDesign.DOSSIER)),
        photoShot("k18-05-photo-links", links),
        photoShot("k18-06-photo-font-scale", base, fontScale = 1.6f),
        photoShot("k18-07-photo-rtl", base, rtl = true),
        photoShot("k18-08-photo-narrow", base, widthDp = 360),
        photoShot("k18-09-photo-saving", base.copy(isSavingDesign = true)),
        photoShot("k18-10-photo-long-circle", base.copy(cards = listOf(public, card(longCircle)), selectedAudience = longCircle)),
        photoShot("k18-11-photo-wide", base, widthDp = 900),
        Shot("k18-12-links-palette", links, widthDp = REDMI_W, heightDp = REDMI_H),
        Shot(
            "k18-13-links-palette-old-cloud",
            links.copy(previewOverrides = CardOverrides().with(CardOption.COLOURS, "#F1F3F6")),
            widthDp = REDMI_W,
            heightDp = REDMI_H,
        ),
        Shot("k18-14-poster-no-photo", base.copy(previewDesign = CardDesign.POSTER), widthDp = REDMI_W, heightDp = REDMI_H),
    )

    @Test
    fun k18PhotoSizeRendersEveryState() {
        for (dark in listOf(false, true)) {
            for (shot in k18Shots) render(shot, dark)
        }
    }

    private val cover = HomebaseImageData(
        driveId = SystemDriveConstants.homePageConfigDrive.alias,
        fileId = Uuid.random(),
        payloadKey = "hdr",
        isEncrypted = false,
        lastModified = null,
        keyHeader = KeyHeader.empty(),
    )
    private fun header(layout: String, source: String = CardHeaders.PHOTO) =
        CardOverrides().with(CardOption.HEADER_LAYOUT, layout).with(CardOption.HEADER_SOURCE, source)
    private val withCover = base.copy(headerImage = cover)

    private val k20Shots = listOf(
        photoShot("k20-01-header-board-classic", withCover),
        photoShot("k20-02-header-board-hero", withCover.copy(previewOverrides = header("hero"))),
        photoShot("k20-03-header-board-banner-cover", withCover.copy(previewOverrides = header("banner", CardHeaders.COVER))),
        photoShot("k20-04-header-links-banner-no-cover", links.copy(previewOverrides = header("banner"))),
        photoShot("k20-05-header-circle-banner", withCover.copy(cards = listOf(public, card(friends)), selectedAudience = friends, previewOverrides = header("banner"))),
        photoShot("k20-06-header-font-scale", withCover.copy(previewOverrides = header("banner")), fontScale = 1.6f),
        photoShot("k20-07-header-rtl", withCover.copy(previewOverrides = header("hero")), rtl = true),
        photoShot("k20-08-header-narrow", withCover.copy(previewOverrides = header("banner")), widthDp = 360),
        photoShot("k20-09-header-wide", withCover.copy(previewOverrides = header("banner")), widthDp = 900),
        photoShot("k20-10-header-collage", withCover.copy(previewDesign = CardDesign.COLLAGE)),
    )

    @Test
    fun k20HeaderLayoutRendersEveryState() {
        for (dark in listOf(false, true)) {
            for (shot in k20Shots) render(shot, dark)
        }
    }

    @Test
    fun polishedCreateCircleSheetRendersEveryState() {
        val filled = CreateCircleUiState(open = true, name = "Climbing", emoji = "\uD83E\uDDD7", description = "Tuesday gym night")
        for (dark in listOf(false, true)) {
            for ((name, state) in listOf(
                "p05-create-circle-empty" to CreateCircleUiState(open = true),
                "p06-create-circle-filled" to filled,
                "p07-create-circle-creating" to filled.copy(isCreating = true),
                "p08-create-circle-error" to filled.copy(error = CreateCircleError.NeedsPermission),
            )) {
                renderPopup(name, dark, REDMI_W, REDMI_H, backdrop = { EditorShot(editor(name, polishBase, newCircle = true)) }) {
                    CreateCircleSheet(state, {}, {}, {}, {}, {}, {})
                }
            }
        }
    }

    @Test
    fun contentEditorRendersEveryState() {
        for (dark in listOf(false, true)) {
            for (shot in contentEditorShots) render(shot, dark)
        }
    }

    @Test
    fun theEditorPreviewRendersTheWorkCardsRealTemplate() {
        for (dark in listOf(false, true)) {
            for (shot in contentShots) render(shot, dark)
        }
    }



    @Composable
    private fun themed(dark: Boolean, fontScale: Float = 1f, rtl: Boolean = false, content: @Composable () -> Unit) {
        CompositionLocalProvider(
            LocalDensity provides Density(SCALE, fontScale),
            LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
        ) {
            HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                CardExpressiveTheme(content)
            }
        }
    }

    private fun renderViewer(shot: ViewerShot, dark: Boolean) = runDesktopComposeUiTest(
        width = (shot.widthDp * SCALE).toInt(),
        height = (shot.heightDp * SCALE).toInt(),
    ) {
        mainClock.autoAdvance = false
        setContent {
            themed(dark, shot.fontScale, shot.rtl) {
                var state by remember { mutableStateOf(shot.state) }
                Box(Modifier.fillMaxSize().background(Color(CardDesign.baseArgb(state.design)))) {
                    AudienceTitle(state, Modifier.align(Alignment.TopCenter))
                }
            }
        }
        mainClock.advanceTimeBy(SETTLE_MS)
        shot.act(this)
        mainClock.advanceTimeBy(SETTLE_MS)
        save(shot.name, dark)
    }

    private fun renderPopup(
        name: String,
        dark: Boolean,
        widthDp: Int = PHONE_W,
        heightDp: Int = PHONE_H,
        backdrop: @Composable () -> Unit = { Box(Modifier.fillMaxSize().background(Color(CardDesign.baseArgb(CardDesign.COLLAGE)))) },
        content: @Composable () -> Unit,
    ) = runDesktopComposeUiTest(
        width = (widthDp * SCALE).toInt(),
        height = (heightDp * SCALE).toInt(),
    ) {
        mainClock.autoAdvance = false
        setContent {
            themed(dark) {
                backdrop()
                content()
            }
        }
        mainClock.advanceTimeBy(SETTLE_MS)
        save(name, dark)
    }

    private fun ComposeUiTest.save(name: String, dark: Boolean) {
        val image = onAllNodes(isRoot()).onFirst().captureToImage()
        assertTrue(image.width > 0 && image.height > 0)
        outDir?.let { dir ->
            ImageIO.write(image.toAwtImage(), "png", File(dir, "$name-${if (dark) "dark" else "light"}.png"))
        }
    }

    @Test
    fun saveIsACheckInTheTopBar() {
        var saved = 0
        runDesktopComposeUiTest(width = (PHONE_W * SCALE).toInt(), height = (PHONE_H * SCALE).toInt()) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(SCALE, 1f)) {
                    HomebaseTheme(darkTheme = false, updatesSystemChrome = false) {
                        CardExpressiveTheme {
                            ProfileCardEditorContent(
                                uiState = edited.copy(previewDesign = CardDesign.POSTER),
                                onBack = {},
                                onSelect = {},
                                onOption = { _, _ -> },
                                onBlockOrder = {},
                                onSave = { saved++ },
                                snackbarHostState = remember { SnackbarHostState() },
                            ) { Box(Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
            waitForIdle()
            onAllNodesWithContentDescription("Save").assertCountEquals(1)
            onAllNodesWithText("Save").assertCountEquals(0)
            onNodeWithContentDescription("Save").performClick()
            assertEquals(1, saved)
        }
    }

    private fun editorPanel(state: ProfileCardUiState, mode: EditorMode, onStyle: (ResolvedCardStyle) -> Unit = {}, widthDp: Int = PHONE_W, heightDp: Int = PHONE_H, check: ComposeUiTest.() -> Unit) {
        runDesktopComposeUiTest(width = (widthDp * SCALE).toInt(), height = (heightDp * SCALE).toInt()) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(SCALE, 1f)) {
                    HomebaseTheme(darkTheme = false, updatesSystemChrome = false) {
                        CardExpressiveTheme {
                            ProfileCardEditorContent(
                                uiState = state,
                                mode = mode,
                                onBack = {},
                                onSelect = {},
                                onOption = { _, _ -> },
                                onBlockOrder = {},
                                onSave = {},
                                onStyle = onStyle,
                                snackbarHostState = remember { SnackbarHostState() },
                            ) { Box(Modifier.fillMaxSize()) }
                        }
                    }
                }
            }
            waitForIdle()
            check()
        }
    }

    @Test
    fun thePaletteToolListsOnlyTheStylesTheOpenDesignSupportsAndAppliesOneOnTap() {
        val applied = mutableListOf<ResolvedCardStyle>()
        editorPanel(base.copy(previewDesign = CardDesign.POSTER), EditorMode.Design, onStyle = { applied += it }) {
            onNodeWithContentDescription("Ready-made styles").performClick()
            waitForIdle()
            // The strip is lazy: a tile past the edge is only there once scrolled to.
            val stripId = onNode(hasScrollToNodeAction() and hasAnyDescendant(hasText("Espresso"))).fetchSemanticsNode().id
            val strip = onNode(SemanticsMatcher("the palette strip") { it.id == stripId })
            for (name in listOf("Espresso", "Midnight", "Wine", "Pine", "Cobalt", "Rust", "Slate", "Plum")) strip.performScrollToNode(hasText(name))
            // Poster's own sets, then only the other designs' sets that read on it.
            val styles = cardStylesFor(CardDesign.POSTER)
            val unreadable = CardDesign.all.filter { it != CardDesign.POSTER }.flatMap { CardDesignSpecs.of(it)!!.schemes }.filter { !it.readsOn(CardDesign.POSTER) }
            assertTrue(unreadable.isNotEmpty())
            assertTrue(styles.none { style -> unreadable.any { it.ground == style.ground && it.ink == style.ink } })
            assertEquals(1 + styles.size, strip.fetchSemanticsNode().config[SemanticsProperties.CollectionInfo].columnCount)
            strip.performScrollToNode(hasText("Wine"))
            onNodeWithText("Wine").performClick()
            assertEquals(listOf(cardStylesFor(CardDesign.POSTER).first { it.id == "wine" }), applied)
        }
    }

    @Test
    fun thePaletteToolLeadsWithOnePaletteTabAndNoDefaultChips() {
        editorPanel(base.copy(previewDesign = CardDesign.BOARD), EditorMode.Design) {
            onNodeWithContentDescription("Ready-made styles").performClick()
            waitForIdle()
            onAllNodesWithContentDescription("Choose a layout").assertCountEquals(1)
            onAllNodesWithContentDescription("Colours").assertCountEquals(0)
            onNodeWithText("Ocean").assertExists()
            onAllNodesWithText("Default").assertCountEquals(0)
        }
    }

    @Test
    fun thePaletteToolNoLongerOffersTheDesignNameButton() {
        editorPanel(base.copy(previewDesign = CardDesign.BOARD), EditorMode.Design) {
            onNodeWithContentDescription("Ready-made styles").performClick()
            waitForIdle()
            onAllNodesWithText("Board").assertCountEquals(0)
        }
    }

    @Test
    fun onAWideWindowYourColoursOpenInThePanelBesideTheCard() {
        editorPanel(ownColours, EditorMode.Design, widthDp = 1280, heightDp = 820) {
            onNodeWithContentDescription("Ready-made styles").performClick()
            onNodeWithText("Custom").performScrollTo().performClick()
            waitForIdle()
            onNodeWithText("Your colours").assertExists()
            onNodeWithText("Ocean").assertDoesNotExist()
            onNodeWithContentDescription("Close").performClick()
            waitForIdle()
            onNodeWithText("Your colours").assertDoesNotExist()
            onNodeWithText("Ocean").assertExists()
        }
    }

    @Test
    fun theAccentsCustomTileOpensThePickerOnTheAccent() {
        editorPanel(base.copy(previewDesign = CardDesign.BOARD), EditorMode.Design, widthDp = 1280, heightDp = 820) {
            onNodeWithContentDescription("Accent colour").performClick()
            onNodeWithContentDescription("Custom").performClick()
            waitForIdle()
            onNodeWithContentDescription("Saturation and brightness").assertExists()
            onNodeWithText("Button text").assertDoesNotExist()
        }
    }

    @Test
    fun editorRendersEveryState() {
        for (dark in listOf(false, true)) {
            for (shot in shots) render(shot, dark)
        }
    }

    private fun render(shot: Shot, dark: Boolean) = runDesktopComposeUiTest(
        width = (shot.widthDp * SCALE).toInt(),
        height = (shot.heightDp * SCALE).toInt(),
    ) {
        mainClock.autoAdvance = false
        setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(SCALE, shot.fontScale),
                LocalLayoutDirection provides if (shot.rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                HomebaseTheme(darkTheme = dark, updatesSystemChrome = false) {
                    CardExpressiveTheme { EditorShot(shot, dark) }
                }
            }
        }
        mainClock.advanceTimeBy(SETTLE_MS)
        shot.act(this)
        mainClock.advanceTimeBy(SETTLE_MS)
        save(shot.name, dark)
    }

    @Composable
    private fun EditorShot(shot: Shot, dark: Boolean = false) {
        var uiState by remember { mutableStateOf(shot.state) }
        ProfileCardEditorContent(
            uiState = uiState,
            mode = shot.mode,
            photo = shot.photo,
            showCard = shot.showCard,
            onNewCircle = {}.takeIf { shot.newCircle },
            onBack = {},
            onSelect = {},
            onOption = { _, _ -> },
            onBlockOrder = {},
            onSave = {},
            onDesign = {}.takeIf { shot.showCard },
            snackbarHostState = remember { SnackbarHostState() },
            // A toggle leaves the save in flight, so the busy state shows on the row that was changed.
            onContentAudience = { _, _ ->
                uiState = when {
                    shot.completesToggle -> uiState.copy(contentSaves = uiState.contentSaves + 1)
                    shot.failsToggle -> uiState.copy(contentFailures = uiState.contentFailures + 1)
                    else -> uiState.copy(isContentBusy = true)
                }
            },
        ) { layoutWidth ->
            when (shot.preview) {
                Preview.Ready -> StandInCard(shot.state.design, shot.state.overrides.palette, Modifier.fillMaxSize().laidOutAt(layoutWidth), shot.state.contentItems.filter { it.onCard }.takeIf { shot.mode == EditorMode.Content })
                Preview.Real -> RealCard(dark, shot.state, Modifier.fillMaxSize().laidOutAt(layoutWidth))
                else -> CardSurface(
                    uiState = shot.state,
                    host = null,
                    backdrop = { Color(CardDesign.baseArgb(shot.state.design)) },
                    onRetry = {},
                    paintWhileAttached = {},
                    modifier = Modifier.fillMaxSize(),
                    skeleton = true,
                )
            }
        }
    }

    // A web render of the same design from odin-js (card-shots), so the editor is judged against the real page, not a flat stand-in.
    @Composable
    private fun RealCard(dark: Boolean, state: ProfileCardUiState, modifier: Modifier) {
        val file = realPreviewDir?.resolve("links-390-${if (dark) "dark" else "light"}-circle-3.png")?.takeIf { it.exists() }
        val bitmap = remember(file) { file?.let { ImageIO.read(it).toComposeImageBitmap() } }
        if (bitmap == null) {
            StandInCard(state.design, state.overrides.palette, modifier)
        } else {
            Image(bitmap, contentDescription = null, modifier = modifier, contentScale = ContentScale.Crop, alignment = Alignment.TopCenter)
        }
    }

    // Real-size type laid out at the viewer's width, so the shot shows the preview's scale-down, not a reflow.
    @Composable
    private fun StandInCard(design: String, palette: CardPalette?, modifier: Modifier, fields: List<CardContentItem>? = null) {
        // In the content editor the stand-in draws what the editor says is on the card, in its order, so the two can be compared.
        val name = fields?.firstOrNull { it.type == ProfileAttributeTypes.NAME }?.text ?: "Samwise Gamgee"
        val headline = if (fields == null) "HOMEBASE / NEW IDENTITY OWNER" else fields.firstOrNull { it.type == ProfileAttributeTypes.BIO_SUMMARY }?.text.orEmpty()
        val link = "samwise.gamgee.demo.rocks/posts"
        val rows = fields?.filter { it.orderable }?.map { if (it.type == ProfileAttributeTypes.LINK) it.text else "${stringResource(typeLabel(it.type))}: ${it.text}" }
            ?: listOf("Chat with me", "Moments", "Instagram", "LinkedIn", "Website")
        fun hex(value: String) = Color(hexToArgb(value))
        val ink = palette?.ink?.let(::hex) ?: Color(CardDesign.inkArgb(design))
        val ground = palette?.ground?.let(::hex) ?: Color(CardDesign.baseArgb(design))
        val surface = palette?.surface?.let(::hex) ?: ink.copy(alpha = 0.12f)
        val surfaceInk = palette?.surfaceInk?.let(::hex) ?: ink
        val centred = design == CardDesign.BOARD || design == CardDesign.LINKS
        Column(
            modifier = modifier.background(ground).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            horizontalAlignment = if (centred) Alignment.CenterHorizontally else Alignment.Start,
        ) {
            Box(Modifier.size(96.dp).clip(CircleShape).background(ink.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                Text("SG", style = MaterialTheme.typography.headlineMedium, color = ink)
            }
            Text(name, style = MaterialTheme.typography.headlineMedium, color = ink)
            Text(headline, style = MaterialTheme.typography.labelLarge, color = ink.copy(alpha = 0.7f))
            Text(link, style = MaterialTheme.typography.bodyLarge, color = ink.copy(alpha = 0.7f))
            palette?.accent?.let {
                Box(Modifier.size(width = 160.dp, height = 8.dp).clip(CircleShape).background(hex(it)).border(1.dp, ink.copy(alpha = 0.45f), CircleShape))
            }
            rows.forEach { row ->
                Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).clip(RoundedCornerShape(16.dp)).background(surface), contentAlignment = Alignment.CenterStart) {
                    Text(row, style = MaterialTheme.typography.titleSmall, color = surfaceInk, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
        }
    }

    // The card pages' slot on desktop: the settings pane's detail column at a 1440x900 and 1024x768 window, and a narrow window.
    private val desktopSlots = listOf("w1440" to (736 to 744), "w1024" to (698 to 635), "w600" to (600 to 800))


    // CARD_EXPORT_DIR holds real exportPng() PNGs, one per design: tile-sized from a narrow page, or the 390x844 compact card.

    private companion object {
        const val SCALE = 2f
        const val PHONE_W = 412
        const val PHONE_H = 892
        const val REDMI_W = 393
        const val REDMI_H = 800
        const val SETTLE_MS = 1_500L
    }
}
