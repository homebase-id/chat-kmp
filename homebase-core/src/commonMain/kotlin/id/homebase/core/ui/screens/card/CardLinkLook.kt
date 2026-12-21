package id.homebase.core.ui.screens.card

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Chat
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Newspaper
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Phone
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.Place
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.Work
import androidx.compose.ui.graphics.vector.ImageVector
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.util.strictString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import id.homebase.resources.MR
import org.jetbrains.compose.resources.StringResource
import id.homebase.resources.profile_card_link_icon_globe
import id.homebase.resources.profile_card_link_icon_link
import id.homebase.resources.profile_card_link_icon_mail
import id.homebase.resources.profile_card_link_icon_phone
import id.homebase.resources.profile_card_link_icon_chat
import id.homebase.resources.profile_card_link_icon_calendar
import id.homebase.resources.profile_card_link_icon_clock
import id.homebase.resources.profile_card_link_icon_map_pin
import id.homebase.resources.profile_card_link_icon_home
import id.homebase.resources.profile_card_link_icon_person
import id.homebase.resources.profile_card_link_icon_briefcase
import id.homebase.resources.profile_card_link_icon_shop
import id.homebase.resources.profile_card_link_icon_wallet
import id.homebase.resources.profile_card_link_icon_gift
import id.homebase.resources.profile_card_link_icon_heart
import id.homebase.resources.profile_card_link_icon_star
import id.homebase.resources.profile_card_link_icon_music
import id.homebase.resources.profile_card_link_icon_podcast
import id.homebase.resources.profile_card_link_icon_video
import id.homebase.resources.profile_card_link_icon_camera
import id.homebase.resources.profile_card_link_icon_image
import id.homebase.resources.profile_card_link_icon_book
import id.homebase.resources.profile_card_link_icon_newspaper
import id.homebase.resources.profile_card_link_icon_document
import id.homebase.resources.profile_card_link_icon_download
import id.homebase.resources.profile_card_link_icon_code
import id.homebase.resources.profile_card_link_icon_game
import id.homebase.resources.profile_card_link_icon_coffee
import id.homebase.resources.profile_card_link_icon_bookmark

/** How a link is drawn on a card, from the link attribute's `link_style`, `link_icon` and `link_thumb`; mirrors odin-js `cards/parts/linkMark.ts`. */
object CardLinkLook {
    const val AUTO = "auto"
    const val THUMB = "thumb"
    const val ICON = "icon"
    const val NONE = "none"
    val STYLES = listOf(AUTO, THUMB, ICON, NONE)

    class LinkIcon(val name: String, val vector: ImageVector, val label: StringResource)

    /** The web's LINK_ICONS, in its order; the app draws each with the closest Material icon. */
    val ICONS: List<LinkIcon> = listOf(
        LinkIcon("globe", Icons.Outlined.Public, MR.string.profile_card_link_icon_globe),
        LinkIcon("link", Icons.Outlined.Link, MR.string.profile_card_link_icon_link),
        LinkIcon("mail", Icons.Outlined.Mail, MR.string.profile_card_link_icon_mail),
        LinkIcon("phone", Icons.Outlined.Phone, MR.string.profile_card_link_icon_phone),
        LinkIcon("chat", Icons.AutoMirrored.Outlined.Chat, MR.string.profile_card_link_icon_chat),
        LinkIcon("calendar", Icons.Outlined.CalendarMonth, MR.string.profile_card_link_icon_calendar),
        LinkIcon("clock", Icons.Outlined.Schedule, MR.string.profile_card_link_icon_clock),
        LinkIcon("map-pin", Icons.Outlined.Place, MR.string.profile_card_link_icon_map_pin),
        LinkIcon("home", Icons.Outlined.Home, MR.string.profile_card_link_icon_home),
        LinkIcon("person", Icons.Outlined.Person, MR.string.profile_card_link_icon_person),
        LinkIcon("briefcase", Icons.Outlined.Work, MR.string.profile_card_link_icon_briefcase),
        LinkIcon("shop", Icons.Outlined.Storefront, MR.string.profile_card_link_icon_shop),
        LinkIcon("wallet", Icons.Outlined.AccountBalanceWallet, MR.string.profile_card_link_icon_wallet),
        LinkIcon("gift", Icons.Outlined.CardGiftcard, MR.string.profile_card_link_icon_gift),
        LinkIcon("heart", Icons.Outlined.FavoriteBorder, MR.string.profile_card_link_icon_heart),
        LinkIcon("star", Icons.Outlined.StarOutline, MR.string.profile_card_link_icon_star),
        LinkIcon("music", Icons.Outlined.MusicNote, MR.string.profile_card_link_icon_music),
        LinkIcon("podcast", Icons.Outlined.Podcasts, MR.string.profile_card_link_icon_podcast),
        LinkIcon("video", Icons.Outlined.Videocam, MR.string.profile_card_link_icon_video),
        LinkIcon("camera", Icons.Outlined.PhotoCamera, MR.string.profile_card_link_icon_camera),
        LinkIcon("image", Icons.Outlined.Image, MR.string.profile_card_link_icon_image),
        LinkIcon("book", Icons.AutoMirrored.Outlined.MenuBook, MR.string.profile_card_link_icon_book),
        LinkIcon("newspaper", Icons.Outlined.Newspaper, MR.string.profile_card_link_icon_newspaper),
        LinkIcon("document", Icons.Outlined.Description, MR.string.profile_card_link_icon_document),
        LinkIcon("download", Icons.Outlined.Download, MR.string.profile_card_link_icon_download),
        LinkIcon("code", Icons.Outlined.Code, MR.string.profile_card_link_icon_code),
        LinkIcon("game", Icons.Outlined.SportsEsports, MR.string.profile_card_link_icon_game),
        LinkIcon("coffee", Icons.Outlined.LocalCafe, MR.string.profile_card_link_icon_coffee),
        LinkIcon("bookmark", Icons.Outlined.BookmarkBorder, MR.string.profile_card_link_icon_bookmark),
    )

    private val iconNames = ICONS.map { it.name }.toSet()

    fun styleOf(link: ProfileAttribute): String = link.string(ProfileAttributeTypes.KEY_LINK_STYLE)?.takeIf { it in STYLES } ?: AUTO

    fun iconOf(link: ProfileAttribute): String? = link.string(ProfileAttributeTypes.KEY_LINK_ICON)?.takeIf { it in iconNames }

    fun thumbOf(data: JsonObject): CardOwnPhoto? = (data[ProfileAttributeTypes.KEY_LINK_THUMB] as? JsonObject)?.let { o ->
        o.strictString("fileId")?.let { id -> o.strictString("key")?.let { CardOwnPhoto(id, it) } }
    }

    /** [data] pointing at [thumb], or at no thumbnail when null; every other key stays. */
    fun withThumb(data: JsonObject, thumb: CardOwnPhoto?): JsonObject {
        val rest = data - ProfileAttributeTypes.KEY_LINK_THUMB
        return if (thumb == null) JsonObject(rest) else JsonObject(rest + (ProfileAttributeTypes.KEY_LINK_THUMB to thumbJson(thumb)))
    }

    private fun thumbJson(thumb: CardOwnPhoto) = buildJsonObject {
        put("fileId", thumb.fileId)
        put("key", thumb.key)
    }
}
