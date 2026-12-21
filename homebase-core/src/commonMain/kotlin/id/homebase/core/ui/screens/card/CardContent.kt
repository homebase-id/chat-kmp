@file:OptIn(ExperimentalUuidApi::class)

package id.homebase.core.ui.screens.card

import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.util.compareStringUuId
import id.homebase.core.ui.screens.contactbook.components.formatPhoneForDisplay
import id.homebase.core.ui.screens.contactbook.components.normalizedPhone
import id.homebase.core.ui.screens.profile.LoadedProfileAttributes
import id.homebase.core.ui.screens.profile.ProfileAudience
import id.homebase.core.ui.screens.profile.ProfileField
import id.homebase.core.ui.screens.profile.audience
import id.homebase.core.ui.screens.profile.isOnCard
import id.homebase.core.ui.screens.profile.profileNameValue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid
import kotlinx.serialization.json.JsonObject
import id.homebase.core.ui.screens.profile.PROFILE_TYPE_FIELDS
import id.homebase.core.ui.screens.profile.SOCIAL_ATTRIBUTE_TYPES
import id.homebase.core.ui.screens.profile.formatBirthday
import id.homebase.core.ui.screens.profile.profileAddressValue

internal data class CardContentItem(
    val id: Uuid,
    val type: String,
    val text: String,
    val audience: ProfileAudience,
    val shown: Boolean,
    val locked: Boolean,
    val required: Boolean = false,
    val hidden: Boolean = false,
    val data: Map<String, String> = emptyMap(),
    // Older records of the same type with other data; the editor shows them so the user can remove them.
    val conflicts: List<ProfileAttribute> = emptyList(),
    val thumbId: String? = null,
) {
    val hasThumb: Boolean get() = thumbId != null
    val renderable: Boolean get() = type in CARD_RENDERED_TYPES
    val orderable: Boolean get() = isOrderableType(type)
    val onCard: Boolean get() = shown && renderable && !hidden
}

internal fun normalizedLinkTarget(raw: String): String = raw.trim().let { if (it.isEmpty() || "://" in it) it else "https://$it" }

/** The item as the sheet's fields show it once they have tidied its stored phone number and link target. */
internal fun CardContentItem.asEdited(region: String?): CardContentItem = when (type) {
    ProfileAttributeTypes.PHONE -> copy(data = data + (ProfileAttributeTypes.KEY_PHONE to normalizedPhone(data[ProfileAttributeTypes.KEY_PHONE].orEmpty(), region)))
    ProfileAttributeTypes.LINK -> copy(data = data + (ProfileAttributeTypes.KEY_LINK_TARGET to normalizedLinkTarget(data[ProfileAttributeTypes.KEY_LINK_TARGET].orEmpty())))
    else -> this
}

/** Whether saving [updates] and [audience] would change this item, by the same trimming the write applies. */
internal fun CardContentItem.differsFrom(updates: Map<String, String>, audience: ProfileAudience): Boolean =
    audience != this.audience || updates.any { (key, value) -> value.trim() != data[key].orEmpty().trim() }

/** The Public card can't render without a name, so nothing hides it there. */
internal fun CardFields?.hides(attribute: ProfileAttribute, card: CardAudience): Boolean =
    attribute.id.toString() in hiddenIds() && !(card == CardAudience.Public && attribute.type == ProfileAttributeTypes.NAME)

private fun CardFields?.hiddenIds(): Set<String> = this?.hidden.orEmpty().toSet()

/** Stable: listed ids first in their listed order, anything not listed after them in its own order. */
internal fun <T> List<T>.inCardOrder(fields: CardFields?, id: (T) -> String): List<T> {
    val rank = fields?.order.orEmpty().withIndex().associate { (index, key) -> key to index }
    return if (rank.isEmpty()) this else sortedBy { rank[id(it)] ?: Int.MAX_VALUE }
}

internal fun CardFields?.withHidden(id: String, hidden: Boolean, known: Set<String>): CardFields? {
    val next = (hiddenIds().let { if (hidden) it + id else it - id }).filter { it in known }
    return (this ?: CardFields()).copy(hidden = next.takeIf { it.isNotEmpty() }).orNull()
}

internal const val CARD_SECTION_POSTS = "posts"

internal fun CardFields?.hiddenSectionKinds(): Set<String> = this?.hiddenSections.orEmpty().toSet()

internal fun CardFields?.withSectionHidden(kind: String, hidden: Boolean): CardFields? {
    val next = hiddenSectionKinds().let { if (hidden) it + kind else it - kind }
    return (this ?: CardFields()).copy(hiddenSections = next.toList().takeIf { it.isNotEmpty() }).orNull()
}

// [ids] is one group's new order; the other groups keep their places after it.
internal fun CardFields?.withOrder(ids: List<String>, known: Set<String>): CardFields? {
    val moved = ids.filter { it in known }.distinct()
    val next = moved + this?.order.orEmpty().filter { it in known && it !in moved }
    return (this ?: CardFields()).copy(order = next.takeIf { it.size > 1 }).orNull()
}

// A new circle's card starts with only the photo and name on the front; the rest starts on the back.
internal fun CardFields?.startingBlank(items: List<CardContentItem>): CardFields? {
    val off = items.filter { it.onCard && it.type != ProfileAttributeTypes.NAME }.map { it.id.toString() }
    return (this ?: CardFields()).copy(hidden = (hiddenIds() + off).toList().takeIf { it.isNotEmpty() }, extra = JsonObject(emptyMap()), featured = null).orNull()
}

internal fun CardFields?.withFeatured(id: String, featured: Boolean): CardFields? {
    val next = if (featured) id else this?.featured?.takeUnless { compareStringUuId(it, id) }
    return (this ?: CardFields()).copy(featured = next).orNull()
}

private fun CardFields.orNull(): CardFields? = takeUnless { order == null && hidden == null && hiddenSections == null && featured == null && extra.isEmpty() }

internal fun isOrderableType(type: String): Boolean = type == ProfileAttributeTypes.LINK || type in CARD_SOCIAL_TYPES

// The socials the page links; the web's unlinkable ones and the Homebase id never reach the card.
internal val CARD_SOCIAL_TYPES = cardSocialFields.values.map { it.attributeType }

// The page draws these and nothing else; the card orders only links and socials, as one block each.
internal val CARD_RENDERED_TYPES = setOf(
    ProfileAttributeTypes.NAME,
    ProfileAttributeTypes.STATUS,
    ProfileAttributeTypes.BIO_SUMMARY,
    ProfileAttributeTypes.LINK,
) + CARD_SOCIAL_TYPES

// Each add makes a new record, so the profile can hold several; the card shows the most specific status.
internal val REPEATABLE_TYPES = setOf(ProfileAttributeTypes.LINK, ProfileAttributeTypes.PHONE, ProfileAttributeTypes.EMAIL, ProfileAttributeTypes.STATUS)

// Only a status scoped to exactly this card counts: one shared wider (Public, all connections, other circles) leaves room for the card's own.
internal fun List<CardContentItem>.addableTypesPresent(card: CardAudience): Set<String> =
    filterNot { it.type == ProfileAttributeTypes.STATUS && it.audience != card.newItemAudience() }.map { it.type }.toSet()

private val LEADING_TYPES = listOf(
    ProfileAttributeTypes.NAME,
    ProfileAttributeTypes.NICKNAME,
    ProfileAttributeTypes.STATUS,
    ProfileAttributeTypes.BIO_SUMMARY,
    ProfileAttributeTypes.PHONE,
    ProfileAttributeTypes.EMAIL,
    ProfileAttributeTypes.BIRTHDAY,
    ProfileAttributeTypes.ADDRESS,
)

internal fun CardAudience.shows(audience: ProfileAudience): Boolean = when (this) {
    CardAudience.Public -> audience == ProfileAudience.Public
    is CardAudience.Circle -> audience.isOnCard(id)
}

internal fun CardAudience.newItemAudience(): ProfileAudience = when (this) {
    CardAudience.Public -> ProfileAudience.Public
    is CardAudience.Circle -> ProfileAudience.Circles(setOf(id))
}

// Hiding from one card never takes an item off the others: off the Public card it stays with every circle.
internal fun ProfileAudience.shownOn(
    card: CardAudience,
    on: Boolean,
    previous: ProfileAudience?,
    circles: List<CardCircle> = emptyList(),
): ProfileAudience? = when (card) {
    CardAudience.Public -> when {
        on -> ProfileAudience.Public.takeIf { this != ProfileAudience.Public }
        this != ProfileAudience.Public -> null
        else -> previous?.takeIf { it != ProfileAudience.Public && it.isSavable }
            ?: circles.takeIf { it.isNotEmpty() }?.let { ProfileAudience.Circles(it.map { c -> c.id }.toSet()) }
            ?: ProfileAudience.OnlyMe
    }
    is CardAudience.Circle -> when (this) {
        ProfileAudience.Public -> if (on) null else circles.map { it.id }.toSet().minus(card.id)
            .let { rest -> if (rest.isEmpty()) ProfileAudience.OnlyMe else ProfileAudience.Circles(rest) }
        ProfileAudience.OnlyMe -> if (on) ProfileAudience.Circles(setOf(card.id)) else null
        is ProfileAudience.Circles -> {
            val next = if (on) ids + card.id else ids - card.id
            when {
                next == ids -> null
                next.isEmpty() && otherIds.isEmpty() -> ProfileAudience.OnlyMe
                else -> copy(ids = next)
            }
        }
    }
}

internal fun cardContentItems(
    attributes: List<ProfileAttribute>,
    circles: List<CardCircle>,
    card: CardAudience,
    fields: CardFields? = null,
): List<CardContentItem> {
    val loaded = LoadedProfileAttributes.from(attributes)
    fun item(attribute: ProfileAttribute, text: String?): CardContentItem? {
        if (text.isNullOrBlank()) return null
        val audience = attribute.audience(circles)
        return CardContentItem(
            data = dataOf(attribute),
            thumbId = CardLinkLook.thumbOf(attribute.data)?.fileId,
            conflicts = if (attribute.type in REPEATABLE_TYPES) emptyList() else loaded.conflicts[attribute.type].orEmpty(),
            id = attribute.id,
            type = attribute.type,
            text = text,
            audience = audience,
            shown = card.shows(audience),
            locked = card is CardAudience.Circle && audience == ProfileAudience.Public,
            required = card == CardAudience.Public && attribute.type == ProfileAttributeTypes.NAME && card.shows(audience),
            hidden = fields.hides(attribute, card),
        )
    }
    fun recordsOf(type: String) =
        if (type in REPEATABLE_TYPES) attributes.filter { it.type == type }.sortedBy { it.priority } else listOfNotNull(loaded.byType[type])
    return (
        LEADING_TYPES.flatMap(::recordsOf).mapNotNull { item(it, contentText(it)) } +
            loaded.links.mapNotNull { link ->
                item(link, link.string(ProfileAttributeTypes.KEY_LINK_TEXT)?.ifBlank { null } ?: link.string(ProfileAttributeTypes.KEY_LINK_TARGET))
            } +
            SOCIAL_ATTRIBUTE_TYPES.mapNotNull { type -> loaded.byType[type]?.let { item(it, contentText(it)) } }
        ).inCardOrder(fields) { it.id.toString() }
}

private val LINK_KEYS = listOf(
    ProfileAttributeTypes.KEY_LINK_TEXT,
    ProfileAttributeTypes.KEY_LINK_TARGET,
    ProfileAttributeTypes.KEY_LINK_STYLE,
    ProfileAttributeTypes.KEY_LINK_ICON,
)

private fun dataOf(attribute: ProfileAttribute): Map<String, String> =
    (PROFILE_TYPE_FIELDS[attribute.type]?.map { it.second } ?: LINK_KEYS).associateWith { attribute.string(it).orEmpty() }

private fun valuesOf(attribute: ProfileAttribute): Map<ProfileField, String> =
    PROFILE_TYPE_FIELDS[attribute.type].orEmpty().associate { (field, key) -> field to attribute.string(key).orEmpty() }

private fun contentText(attribute: ProfileAttribute): String? {
    val values = valuesOf(attribute)
    return when (attribute.type) {
        ProfileAttributeTypes.NAME -> profileNameValue(values)
        ProfileAttributeTypes.PHONE -> values[ProfileField.PHONE]?.ifBlank { null }?.let(::formatPhoneForDisplay)
        ProfileAttributeTypes.ADDRESS -> profileAddressValue(values)
        ProfileAttributeTypes.BIRTHDAY -> values[ProfileField.BIRTHDAY]?.ifBlank { null }?.let { formatBirthday(it) ?: it }
        else -> PROFILE_TYPE_FIELDS[attribute.type]?.firstOrNull()?.first?.let { values[it] }
    }
}
