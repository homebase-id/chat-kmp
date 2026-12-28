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

// A reader isn't shown the ACL; the server encrypts every card but the public one, and older ones carry a label.
private fun ProfileAttribute.isCircleCard(): Boolean =
    !acl.circleIdList.isNullOrEmpty() || isEncrypted || !string(ProfileAttributeTypes.KEY_LABEL).isNullOrEmpty()

private fun ProfileAttribute.toPickedCard(): PickedCard {
    val label = string(ProfileAttributeTypes.KEY_LABEL)?.ifEmpty { null }
    return PickedCard(
        isCircle = isCircleCard(),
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

/** [isAnother] when [card] is known not to be the one that was sent. */
internal data class SentCardPick(val card: PickedCard?, val isAnother: Boolean)

internal fun pickSentCard(attributes: List<ProfileAttribute>, sent: SentCard): SentCardPick {
    if (sent.cardId != null) {
        val exact = pickCard(attributes.filter { it.id == sent.cardId })
        // Not read from the card: a circle without a card of its own is sent the public one.
        if (exact != null) return SentCardPick(exact.copy(isCircle = sent.circleId != null), isAnother = false)
    } else if (sent.circleId == null) {
        return SentCardPick(pickCard(attributes.filterNot { it.isCircleCard() }), isAnother = false)
    }
    val picked = pickCard(attributes)
    return SentCardPick(picked, isAnother = sent.cardId != null || picked?.isCircle == false)
}
