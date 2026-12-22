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
        // A visitor isn't shown the ACL, so a label marks a circle card too.
        isCircle = !acl.circleIdList.isNullOrEmpty() || label != null,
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
