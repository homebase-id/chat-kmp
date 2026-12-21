package id.homebase.chat.profilecard

import kotlinx.serialization.Serializable

/**
 * Wire format of a shared profile card. The card is the sender's (the envelope's `originalAuthor`) and its
 * picture rides as the message's image payload, so the descriptor carries nothing else.
 */
@Serializable
data class ProfileCardDescriptor(val schemaVersion: Int = 1) {
    fun isValid(): Boolean = schemaVersion >= 1

    companion object {
        const val LABEL = "Card"
    }
}

/** The one place a person's live card is opened from; an in-app viewer would replace it here. */
fun profileCardUrl(odinId: String): String = "https://$odinId/card"
