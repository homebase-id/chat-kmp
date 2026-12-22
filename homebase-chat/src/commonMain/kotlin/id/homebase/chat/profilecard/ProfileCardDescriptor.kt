package id.homebase.chat.profilecard

import androidx.compose.runtime.staticCompositionLocalOf
import kotlinx.serialization.Serializable

// circleId names the sender's circle card for their own app to open; null is the public card, as on older messages.
@Serializable
data class ProfileCardDescriptor(val schemaVersion: Int = 1, val circleId: String? = null) {
    fun isValid(): Boolean = schemaVersion >= 1

    companion object {
        const val LABEL = "Card"
    }
}

/** A person's live card on the web, for a link shared outside the app and the viewer's way out. */
fun profileCardUrl(odinId: String): String = "https://$odinId/card"

/** Opens a person's card in the app; null outside the app's navigation, where the card opens in the browser. */
val LocalOpenProfileCard = staticCompositionLocalOf<((odinId: String, circleId: String?) -> Unit)?> { null }
