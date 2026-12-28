package id.homebase.core.ui.screens.card

import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.AclViewer
import id.homebase.api.client.drives.isVisibleTo
import id.homebase.api.client.profile.ProfileAttribute
import id.homebase.api.client.profile.ProfileAttributeTypes
import id.homebase.api.client.profile.ProfileVisibility
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.util.compareStringUuId
import id.homebase.api.image.ImageFormat
import id.homebase.api.image.ImageUtils
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.HomebaseImageLoader
import id.homebase.core.image.ImageSize
import id.homebase.core.ui.screens.profile.ProfileField
import id.homebase.core.ui.screens.profile.profileNameValue
import id.homebase.core.ui.screens.profile.visibleAttribute
import id.homebase.core.ui.screens.profile.visibleBio
import id.homebase.core.ui.screens.profile.visibleLinks
import id.homebase.core.ui.screens.profile.visibleValues
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "CardData"

internal const val CARD_IMAGE_MAX_EDGE = 1080
private const val CARD_IMAGE_JPEG_QUALITY = 85

internal class CardSocialField(val attributeType: String, val field: ProfileField, val hosts: Set<String>)

internal val cardSocialFields = mapOf(
    ProfileAttributeTypes.KEY_TWITTER to CardSocialField(ProfileAttributeTypes.TWITTER, ProfileField.TWITTER, setOf("twitter.com", "x.com")),
    ProfileAttributeTypes.KEY_FACEBOOK to CardSocialField(ProfileAttributeTypes.FACEBOOK, ProfileField.FACEBOOK, setOf("facebook.com", "fb.com")),
    ProfileAttributeTypes.KEY_INSTAGRAM to CardSocialField(ProfileAttributeTypes.INSTAGRAM, ProfileField.INSTAGRAM, setOf("instagram.com")),
    ProfileAttributeTypes.KEY_TIKTOK to CardSocialField(ProfileAttributeTypes.TIKTOK, ProfileField.TIKTOK, setOf("tiktok.com")),
    ProfileAttributeTypes.KEY_LINKEDIN to CardSocialField(ProfileAttributeTypes.LINKEDIN, ProfileField.LINKEDIN, setOf("linkedin.com")),
    ProfileAttributeTypes.KEY_YOUTUBE to CardSocialField(ProfileAttributeTypes.YOUTUBE, ProfileField.YOUTUBE, setOf("youtube.com")),
    ProfileAttributeTypes.KEY_SNAPCHAT to CardSocialField(ProfileAttributeTypes.SNAPCHAT, ProfileField.SNAPCHAT, setOf("snapchat.com")),
    ProfileAttributeTypes.KEY_GITHUB to CardSocialField(ProfileAttributeTypes.GITHUB, ProfileField.GITHUB, setOf("github.com")),
)

fun buildCardPayload(
    odinId: String,
    attributes: List<ProfileAttribute>,
    design: String,
    photoSrc: String?,
    headerSrc: String?,
    tagLine: String?,
    ownSrc: String? = null,
    linkThumbSrcs: Map<String, String> = emptyMap(),
    posts: List<CardPost> = emptyList(),
    audience: CardAudience = CardAudience.Public,
    overrides: CardOverrides = CardOverrides.EMPTY,
    visitorPreview: Boolean = false,
): CardPayload {
    val viewer = audience.viewer()
    val fields = overrides.fields
    val onCard = attributes.filterNot { fields.hides(it, audience) }
    val values = onCard.visibleValues(viewer)
    val socialIds = cardSocialFields.mapValues { (_, social) -> onCard.firstOrNull { it.type == social.attributeType }?.id?.toString() }
    fun text(field: ProfileField) = values[field]?.trim()?.ifEmpty { null }
    val statusRecord = onCard.visibleAttribute(ProfileAttributeTypes.STATUS, viewer, listOf(ProfileAttributeTypes.KEY_STATUS))
    val status = statusRecord?.string(ProfileAttributeTypes.KEY_STATUS)?.trim()?.ifEmpty { null }
    // A status scoped narrower than Public is more specific than the homepage tagLine.
    val ownStatus = status.takeIf { statusRecord?.acl?.isVisibleTo(AclViewer(ProfileVisibility.ANONYMOUS)) == false }
    return CardPayload(
        design = design,
        audience = audience.toPayload(),
        overrides = overrides.takeUnless { it.isEmpty() },
        visitorPreview = visitorPreview.takeIf { it },
        data = CardData(
            odinId = odinId,
            firstName = text(ProfileField.GIVEN_NAME),
            surName = text(ProfileField.SURNAME),
            displayName = profileNameValue(values)?.trim(),
            headline = ownStatus ?: tagLine?.trim()?.ifEmpty { null } ?: status,
            // The public site's card shows the summary, never the full bio.
            bio = onCard.visibleBio(viewer)?.trim()?.ifEmpty { null },
            photo = photoSrc?.ifBlank { null }?.let(::CardImage),
            header = headerSrc?.ifBlank { null }?.let(::CardImage),
            own = ownSrc?.ifBlank { null }?.let(::CardImage),
            links = cardLinks(onCard.visibleLinks(viewer).inCardOrder(fields) { it.id.toString() }, fields?.featured, linkThumbSrcs),
            socials = cardSocialFields.mapNotNull { (type, social) ->
                text(social.field)?.let { socialUsername(type, it) }?.let { CardSocial(type = type, username = it) }
            }.inCardOrder(fields) { socialIds[it.type].orEmpty() },
        ),
    ).withPosts(posts)
}

internal fun CardPayload.hidesPosts(): Boolean = CARD_SECTION_POSTS in overrides?.fields.hiddenSectionKinds()

internal fun CardPayload.withPosts(posts: List<CardPost>): CardPayload =
    if (hidesPosts()) this else copy(data = data.copy(posts = posts))

/** [block]'s result, null when it failed; the failure is logged. */
internal suspend fun <T> attempt(tag: String, what: String, onFailure: (Exception) -> Unit = {}, block: suspend () -> T): T? = try {
    block()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(tag = tag, throwable = e) { "$what failed" }
    onFailure(e)
    null
}

private fun cardLinks(links: List<ProfileAttribute>, featured: String?, thumbSrcs: Map<String, String>): List<CardLink> =
    links
        .mapNotNull { link ->
            val target = link.string(ProfileAttributeTypes.KEY_LINK_TARGET)?.trim()?.takeIf(::isWebUrl)
                ?: return@mapNotNull null
            Triple(link, link.string(ProfileAttributeTypes.KEY_LINK_TEXT)?.trim()?.ifEmpty { null } ?: target, target)
        }
        .mapIndexed { index, (link, text, target) ->
            val style = CardLinkLook.styleOf(link)
            CardLink(
                id = "${index + 1}",
                text = text,
                target = target,
                style = style.takeUnless { it == CardLinkLook.AUTO },
                icon = CardLinkLook.iconOf(link).takeIf { style == CardLinkLook.ICON },
                thumb = CardLinkLook.thumbOf(link.data)?.let { thumbSrcs[it.fileId] }?.takeIf { style == CardLinkLook.THUMB }?.let(::CardImage),
                featured = true.takeIf { compareStringUuId(featured, link.id.toString()) },
            )
        }

internal fun List<ProfileAttribute>.linkThumbs(): List<CardOwnPhoto> =
    filter { it.type == ProfileAttributeTypes.LINK && CardLinkLook.styleOf(it) == CardLinkLook.THUMB }
        .mapNotNull { CardLinkLook.thumbOf(it.data) }

internal fun isWebUrl(url: String): Boolean {
    val scheme = url.substringBefore("://", missingDelimiterValue = "").lowercase()
    val host = url.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
    return (scheme == "http" || scheme == "https") && host.isNotEmpty() &&
        url.none { it.isWhitespace() || it.isISOControl() }
}

/** What the page appends to `https://<type>.com/`, from a handle, `@handle` or profile URL; null if unusable. */
internal fun socialUsername(type: String, raw: String): String? {
    val value = raw.trim()
    val handle = if ("://" in value || '/' in value) {
        val afterScheme = value.substringAfter("://")
        val host = afterScheme.substringBefore('/').lowercase()
            .removePrefix("www.").removePrefix("m.").removePrefix("mobile.")
        if (host !in cardSocialFields[type]?.hosts.orEmpty()) return null
        val segments = afterScheme.substringAfter('/', missingDelimiterValue = "")
            .substringBefore('?').substringBefore('#')
            .split('/').filter { it.isNotEmpty() }
        when (type) {
            ProfileAttributeTypes.KEY_LINKEDIN -> segments.takeIf { it.firstOrNull() == "in" }?.getOrNull(1)
            ProfileAttributeTypes.KEY_SNAPCHAT -> segments.takeIf { it.firstOrNull() == "add" }?.getOrNull(1)
            ProfileAttributeTypes.KEY_YOUTUBE -> segments.joinToString("/")
            else -> segments.firstOrNull()
        }
    } else {
        value
    }
    // The page appends a YouTube handle as is, and youtube.com/@name is the handle's URL.
    val bare = if (type == ProfileAttributeTypes.KEY_YOUTUBE) handle else handle?.removePrefix("@")
    return bare?.takeIf { it.removePrefix("@").isNotEmpty() && it.none(Char::isWhitespace) }
}

/**
 * Long edge ≤ [maxEdge] JPEG, or PNG when the image has transparency, as a `data:` URL; SVG
 * passes through unchanged, since it can't be re-encoded and `<img>` draws it at any size.
 * Null (logged) if the bytes don't decode.
 */
@OptIn(ExperimentalEncodingApi::class)
suspend fun cardImageSrc(bytes: ByteArray, maxEdge: Int = CARD_IMAGE_MAX_EDGE): String? = withContext(Dispatchers.Default) {
    if (isSvg(bytes)) return@withContext "data:image/svg+xml;base64," + Base64.encode(bytes)
    try {
        val transparent = contentTypeFromBytes(bytes) in ALPHA_CONTENT_TYPES && ImageUtils.hasNonOpaquePixels(bytes)
        val format = if (transparent) ImageFormat.PNG else ImageFormat.JPEG
        val resized = ImageUtils.resizePreserveAspect(
            srcBytes = bytes,
            maxWidth = maxEdge,
            maxHeight = maxEdge,
            outputFormat = format,
            quality = CARD_IMAGE_JPEG_QUALITY,
        )
        "data:${format.contentType};base64," + Base64.encode(resized.bytes)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = TAG, throwable = e) { "card image encode failed for ${bytes.size}B" }
        null
    }
}

private const val SVG_SNIFF_BYTES = 1024
private val ALPHA_CONTENT_TYPES = setOf("image/png", "image/webp", "image/gif")

// An SVG may open with a BOM, an XML declaration, a comment or a doctype before its root element.
internal fun isSvg(bytes: ByteArray): Boolean {
    val head = bytes.copyOf(minOf(bytes.size, SVG_SNIFF_BYTES)).decodeToString().trimStart('﻿', ' ', '\t', '\r', '\n')
    return head.startsWith("<svg") || (head.startsWith("<?xml") || head.startsWith("<!")) && "<svg" in head
}

suspend fun loadCardImageSrc(
    image: HomebaseImageData,
    imageLoader: HomebaseImageLoader,
    maxEdge: Int = CARD_IMAGE_MAX_EDGE,
): String? = loadCardImageSrc(
    image,
    maxEdge,
    thumb = { imageLoader.loadThumbnail(image, ImageSize(maxEdge, maxEdge))?.bytes },
    payload = { imageLoader.loadFullPayload(image)?.bytes },
)

// The full payload is the fallback for images with no usable thumbnail, such as SVG; a video's payload is never an image.
internal suspend fun loadCardImageSrc(
    image: HomebaseImageData,
    maxEdge: Int,
    thumb: suspend () -> ByteArray?,
    payload: suspend () -> ByteArray?,
): String? =
    fetchCardImage(image, "thumb", thumb)?.let { cardImageSrc(it, maxEdge) }
        ?: if (image.effectiveContentType?.startsWith("video/", ignoreCase = true) == true) {
            null
        } else {
            fetchCardImage(image, "payload", payload)?.let { cardImageSrc(it, maxEdge) }
        }

private suspend fun fetchCardImage(
    image: HomebaseImageData,
    kind: String,
    load: suspend () -> ByteArray?,
): ByteArray? = try {
    load()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Logger.w(tag = TAG, throwable = e) { "card image $kind fetch failed for ${image.fileId}/${image.payloadKey}" }
    null
}
