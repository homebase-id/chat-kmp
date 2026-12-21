package id.homebase.chat.profilecard

import kotlinx.serialization.Serializable

// circleId names the sender's circle card for their own app to open; null is the public card, as on older messages.
@Serializable
data class ProfileCardDescriptor(val schemaVersion: Int = 1, val circleId: String? = null) {
    fun isValid(): Boolean = schemaVersion >= 1

    companion object {
        const val LABEL = "Card"
    }
}

/** The one place a person's live card is opened from; an in-app viewer would replace it here. */
fun profileCardUrl(odinId: String): String = "https://$odinId/card"
