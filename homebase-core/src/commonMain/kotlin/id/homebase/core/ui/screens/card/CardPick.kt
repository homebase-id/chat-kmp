package id.homebase.core.ui.screens.card

import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes

data class PickedCard(
    val isCircle: Boolean,
    val design: String?,
    val label: String?,
    val overrides: CardOverrides,
    val priority: Int,
)

private fun ProfileAttribute.toPickedCard(): PickedCard {
    val label = string(ProfileAttributeTypes.KEY_LABEL)?.ifEmpty { null }
    return PickedCard(
        // A reader isn't shown the ACL; the server encrypts every card but the public one, and older ones carry a label.
        isCircle = !acl.circleIdList.isNullOrEmpty() || label != null || isEncrypted,
        design = cardDesign(),
        label = label,
        overrides = cardOverrides(),
        priority = priority,
    )
}

/** odin-js `pickCard.ts`: of the cards the viewer can read, a circle card beats the public card, then the lowest priority wins. */
fun pickCard(attributes: List<ProfileAttribute>): PickedCard? =
    attributes.filter { it.type == ProfileAttributeTypes.PROFILE_CARD }
        .map { it.toPickedCard() }
        .reduceOrNull { best, card ->
            when {
                card.isCircle != best.isCircle -> if (card.isCircle) card else best
                card.priority < best.priority -> card
                else -> best
            }
        }

/** [card] is what to show for the sent one, null when the person has none stored; [isAnother] when it is known not to be the card that was sent. */
internal data class SentCardPick(val card: PickedCard?, val isAnother: Boolean)

internal fun pickSentCard(attributes: List<ProfileAttribute>, sent: SentCard): SentCardPick {
    val picked = pickCard(attributes)
    if (sent.cardId != null) {
        val exact = pickCard(attributes.filter { it.id == sent.cardId })
        return SentCardPick(exact ?: picked, isAnother = exact == null)
    }
    if (sent.circleId == null) return SentCardPick(pickCard(attributes.filterNot { it.toPickedCard().isCircle }), isAnother = false)
    return SentCardPick(picked, isAnother = picked?.isCircle == false)
}
