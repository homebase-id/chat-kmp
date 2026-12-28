package id.homebase.chat.profilecard

import androidx.compose.runtime.staticCompositionLocalOf
import id.homebase.core.image.HomebaseImageData
import kotlinx.serialization.Serializable

// circleId null is the public card. A reader isn't told a card's circle, so only cardId (its attribute's id) finds it; NIL for a card
// never stored, null on older messages.
@Serializable
data class ProfileCardDescriptor(val schemaVersion: Int = 1, val circleId: String? = null, val cardId: String? = null) {
    fun isValid(): Boolean = schemaVersion >= 1

    companion object {
        const val LABEL = "Card"
    }
}

/** A person's live card on the web, for a link shared outside the app and the viewer's way out. */
fun profileCardUrl(odinId: String): String = "https://$odinId/card"

/** Opens the card a person sent in the app, growing out of its [HomebaseImageData] picture; null outside the app's navigation, where the card opens in the browser. */
val LocalOpenProfileCard = staticCompositionLocalOf<((odinId: String, sent: ProfileCardDescriptor, picture: HomebaseImageData?) -> Unit)?> { null }

/** The nav shared-element key of a sent card's picture, in its bubble and in the viewer. */
fun profileCardPictureKey(picture: HomebaseImageData): String = "profile-card-picture-${picture.fileId}"
