package id.homebase.api.client.profile

import id.homebase.api.client.drives.AclViewer
import id.homebase.api.client.drives.aclMostRestrictiveFirst
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.isVisibleTo

private val mostRestrictiveThenPriority: Comparator<ProfileAttribute> =
    compareBy(aclMostRestrictiveFirst, ProfileAttribute::acl).thenBy { it.priority }

/**
 * The [type] attribute a viewer sees, as odin-js picks it: among those whose ACL lets [viewer]
 * read them, the most restrictive first, then the lowest priority. A record with none of
 * [keys] set is skipped, so "connected where set, else public" holds for a cleared record too.
 */
fun List<ProfileAttribute>.visibleAttribute(
    type: String,
    viewer: AclViewer,
    keys: Collection<String>,
): ProfileAttribute? =
    filter { it.type == type && it.acl.isVisibleTo(viewer) }
        .sortedWith(mostRestrictiveThenPriority)
        .firstOrNull { attribute -> keys.any { !attribute.string(it).isNullOrBlank() } }

fun List<ProfileAttribute>.visiblePhoto(viewer: AclViewer): ProfileAttribute? =
    visibleAttribute(ProfileAttributeTypes.PHOTO, viewer, listOf(ProfileAttributeTypes.KEY_PROFILE_IMAGE))

/** The payload a [ProfileAttributeTypes.PHOTO] attribute's image is in. */
fun ProfileAttribute.photoPayload(): PayloadDescriptor? =
    string(ProfileAttributeTypes.KEY_PROFILE_IMAGE)?.let { key -> payloads?.firstOrNull { it.keyEquals(key) } }
