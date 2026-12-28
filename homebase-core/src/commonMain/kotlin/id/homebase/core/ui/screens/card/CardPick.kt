package id.homebase.core.ui.screens.card

import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import kotlin.uuid.Uuid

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

/** [isCircle] is what the card was sent as; [isAnother] when [card] is known not to be the one that was sent. */
internal data class SentCardPick(val card: PickedCard?, val isCircle: Boolean, val isAnother: Boolean)

internal fun pickSentCard(attributes: List<ProfileAttribute>, sent: SentCard): SentCardPick {
    val asCircle = sent.circleId != null
    if (sent.cardId != null && sent.cardId != Uuid.NIL) {
        pickCard(attributes.filter { it.id == sent.cardId })?.let { return SentCardPick(it, asCircle, isAnother = false) }
    } else if (sent.cardId != null || !asCircle) {
        // Never stored, so it was the public card's look, also for a circle that borrows it.
        return SentCardPick(pickCard(attributes.filterNot { it.isCircleCard() }), asCircle, isAnother = false)
    }
    // An older message doesn't say which card it was, so nothing is claimed about it.
    val picked = pickCard(attributes)
    return SentCardPick(picked, isCircle = picked?.isCircle ?: asCircle, isAnother = sent.cardId != null)
}
