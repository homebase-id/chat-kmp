package id.homebase.api.client.profile

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable

@Serializable
@Immutable
// Defaults: an identity may publish only some fields, e.g. just {"name": ...}.
data class ProfileCard(
    val image: String = "", // expected format: https://{host}/pub/image
    val givenName: String? = null,
    val familyName: String? = null,
    val status: String? = null,
    val name: String = "",
    val bio: String = "",
    val bioSummary: String? = null,
    val links: List<Link> = emptyList(),
    val email: List<Email> = emptyList(),
    val sameAs: List<SameAs> = emptyList(),
)

fun ProfileCard.displayName(): String? = name.ifBlank { listOfNotNull(givenName, familyName).joinToString(" ").trim() }
    .takeIf { it.isNotBlank() }

@Serializable
data class Link(
    val type: String,
    val url: String?
)

@Serializable
@Immutable
data class Email(
    val type: String,
    val email: String?
)

@Serializable
@Immutable
data class SameAs(
    val type: String,
    val url: String?
)