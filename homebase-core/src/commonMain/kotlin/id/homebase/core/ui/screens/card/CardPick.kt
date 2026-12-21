package id.homebase.core.ui.screens.card

import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

data class PickedCard(
    val isCircle: Boolean,
    val design: String?,
    val label: String?,
    val overrides: CardOverrides,
    val priority: Int,
)

private fun ProfileAttribute.toPickedCard(): PickedCard {
    val label = (data[ProfileAttributeTypes.KEY_LABEL] as? JsonPrimitive)?.takeIf { it.isString }?.content?.ifEmpty { null }
    return PickedCard(
        // A visitor isn't shown the ACL, so a label marks a circle card too.
        isCircle = !acl.circleIdList.isNullOrEmpty() || label != null,
        design = (data[KEY_DESIGN] as? JsonPrimitive)?.takeIf { it.isString }?.content,
        label = label,
        overrides = (data[KEY_OVERRIDES] as? JsonObject)?.let(CardOverrides::fromJson) ?: CardOverrides.EMPTY,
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
