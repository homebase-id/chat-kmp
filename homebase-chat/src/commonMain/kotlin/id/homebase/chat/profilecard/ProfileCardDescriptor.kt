package id.homebase.chat.profilecard

import kotlinx.serialization.Serializable

// The card is the envelope's sender's and its picture is the payload, so nothing else rides here.
@Serializable
data class ProfileCardDescriptor(val schemaVersion: Int = 1) {
    fun isValid(): Boolean = schemaVersion >= 1

    companion object {
        const val LABEL = "Card"
    }
}

/** The one place a person's live card is opened from; an in-app viewer would replace it here. */
fun profileCardUrl(odinId: String): String = "https://$odinId/card"
