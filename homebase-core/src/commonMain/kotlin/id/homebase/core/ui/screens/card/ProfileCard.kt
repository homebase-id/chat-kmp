package id.homebase.core.ui.screens.card

import id.homebase.core.config.FAMILY_CIRCLE_ID
import id.homebase.core.config.FRIENDS_CIRCLE_ID
import id.homebase.core.config.WORK_CIRCLE_ID
import id.homebase.api.client.drives.AclViewer
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.client.profile.isPhotoScopedTo
import id.homebase.api.util.compareStringUuId
import id.homebase.core.ui.screens.profile.visiblePhoto
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val PUBLIC_CARD_PRIORITY = 1000


private val FIXED_CIRCLE_PRIORITIES = listOf(FAMILY_CIRCLE_ID to 10, FRIENDS_CIRCLE_ID to 20, WORK_CIRCLE_ID to 30)
private const val OTHER_CIRCLE_PRIORITY = 40

private fun CardCircle.fixedPriority(): Int? =
    FIXED_CIRCLE_PRIORITIES.firstOrNull { compareStringUuId(it.first, id) }?.second

/** Family, Friends and Work keep fixed slots by circle id, so a rename can't move them; any other circle follows in name order. */
internal fun fixedCirclePriorities(circles: List<CardCircle>): Map<String, Int> {
    val others = circles.filter { it.fixedPriority() == null }
        .sortedWith(compareBy({ it.name.lowercase() }, { it.id.lowercase() }))
    return buildMap {
        circles.forEach { c -> c.fixedPriority()?.let { put(c.id, it) } }
        others.forEachIndexed { i, c -> put(c.id, OTHER_CIRCLE_PRIORITY + i) }
    }
}

private const val KEY_DESIGN = "design"
private const val KEY_OVERRIDES = "overrides"

internal fun ProfileAttribute.cardDesign(): String? = string(KEY_DESIGN)

internal fun ProfileAttribute.cardOverrides(): CardOverrides =
    (data[KEY_OVERRIDES] as? JsonObject)?.let(CardOverrides::fromJson) ?: CardOverrides.EMPTY

sealed interface CardAudience {
    data object Public : CardAudience
    data class Circle(val id: String, val label: String) : CardAudience
}

/** A card a person sent in a chat, opened from its message: [circleId] null is the public card, [cardId] null a card its message doesn't name. */
data class SentCard(val circleId: String?, val cardId: Uuid? = null)

// The server may spell a circle id differently from the circle list it came from.
internal fun CardAudience.isSameAs(other: CardAudience): Boolean =
    this == other || (this is CardAudience.Circle && other is CardAudience.Circle && compareStringUuId(id, other.id))

internal fun CardAudience.viewer(): AclViewer = when (this) {
    CardAudience.Public -> AclViewer(ProfileVisibility.ANONYMOUS)
    is CardAudience.Circle -> AclViewer(ProfileVisibility.CONNECTED, setOf(id))
}

internal val CardAudience.photoVisibility: ProfileVisibility
    get() = if (this is CardAudience.Circle) ProfileVisibility.CONNECTED else ProfileVisibility.ANONYMOUS

internal fun List<ProfileAttribute>.photoFor(card: CardAudience): ProfileAttribute? = visiblePhoto(card.viewer())

// Picked in the same order as photoFor, so with several Public photos the one the card shows is the one it owns.
internal fun List<ProfileAttribute>.ownPhotoFor(card: CardAudience): ProfileAttribute? = filter {
    when (card) {
        CardAudience.Public -> it.visibility == ProfileVisibility.ANONYMOUS
        is CardAudience.Circle -> it.visibility == ProfileVisibility.CONNECTED && it.isPhotoScopedTo(card.id)
    }
}.visiblePhoto(AclViewer(ProfileVisibility.OWNER))

/** [design] stays a raw string so a design this build doesn't know survives a read-modify-write; [extra] keeps unknown `data` keys for the same reason. */
data class ProfileCard(
    val id: Uuid,
    val versionTag: Uuid,
    val audience: CardAudience,
    val design: String,
    val overrides: CardOverrides = CardOverrides.EMPTY,
    val priority: Int = PUBLIC_CARD_PRIORITY,
    val extra: JsonObject = JsonObject(emptyMap()),
) {
    val isDefault: Boolean get() = id == Uuid.NIL

    /** A null [overrides] keeps this card's; either way a design change drops what the new design doesn't expose. */
    fun withDesign(design: String, overrides: CardOverrides? = null): ProfileCard {
        val kept = overrides ?: this.overrides
        return copy(design = design, overrides = if (this.design != design) kept.switchedTo(design) else kept)
    }

    fun toData(): JsonObject = JsonObject(
        buildMap {
            putAll(extra)
            put(KEY_DESIGN, JsonPrimitive(design))
            if (!overrides.isEmpty()) put(KEY_OVERRIDES, overrides.toJson())
        },
    )

    companion object {
        fun from(attribute: ProfileAttribute): ProfileCard? {
            if (attribute.type != ProfileAttributeTypes.PROFILE_CARD) return null
            val design = attribute.cardDesign() ?: return null
            val circles = attribute.acl.circleIdList.orEmpty()
            val audience = if (attribute.visibility == ProfileVisibility.CONNECTED && circles.size == 1) {
                CardAudience.Circle(circles.single(), "")
            } else if (attribute.visibility == ProfileVisibility.ANONYMOUS) {
                CardAudience.Public
            } else {
                return null
            }
            // A label older builds stored is private to the owner; dropping it here strips it on the next save.
            val known = setOf(KEY_DESIGN, KEY_OVERRIDES, ProfileAttributeTypes.KEY_LABEL)
            return ProfileCard(
                id = attribute.id,
                versionTag = attribute.versionTag,
                audience = audience,
                design = design,
                overrides = attribute.cardOverrides(),
                priority = attribute.priority,
                extra = JsonObject(attribute.data.filterKeys { it !in known }),
            )
        }
    }
}

fun List<ProfileAttribute>.profileCards(): List<ProfileCard> = mapNotNull(ProfileCard::from)

fun List<ProfileCard>.publicCard(): ProfileCard? = firstOrNull { it.audience is CardAudience.Public }
