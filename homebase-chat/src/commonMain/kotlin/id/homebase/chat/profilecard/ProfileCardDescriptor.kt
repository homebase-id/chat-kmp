package id.homebase.chat.profilecard

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.Serializable

// circleId names the circle whose card was sent; null is the public card. cardId is the stored card itself (its profile attribute's id):
// a reader isn't told a card's circle, so only the id finds it. Null on older messages and for a card that was never stored.
@Serializable
data class ProfileCardDescriptor(val schemaVersion: Int = 1, val circleId: String? = null, val cardId: String? = null) {
    fun isValid(): Boolean = schemaVersion >= 1

    companion object {
        const val LABEL = "Card"
    }
}

/** A person's live card on the web, for a link shared outside the app and the viewer's way out. */
fun profileCardUrl(odinId: String): String = "https://$odinId/card"

/** Opens the card a person sent in the app; null outside the app's navigation, where the card opens in the browser. */
val LocalOpenProfileCard = staticCompositionLocalOf<((odinId: String, sent: ProfileCardDescriptor) -> Unit)?> { null }
