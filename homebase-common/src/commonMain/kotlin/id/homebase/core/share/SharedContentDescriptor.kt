package id.homebase.core.share

import id.homebase.api.util.safeFileName
import kotlinx.serialization.Serializable

/**
 * Describes content shared from an external app into Homebase Chat.
 * On iOS, the share extension writes this to the App Group container;
 * the main app reads it to complete sending.
 * On Android, it's used in-process as a data model.
 */
@Serializable
data class SharedContentDescriptor(
    val contentType: SharedContentType,
    val text: String? = null,
    val url: String? = null,
    val fileNames: List<String> = emptyList(),
    val mimeTypes: List<String> = emptyList(),
    /** Uncleaned, from the iOS extension. */
    val originalNames: List<String?> = emptyList(),
    val targetConversationId: String = "",
    val targetConversationIds: List<String> = emptyList(),
    val destination: ShareDestination = ShareDestination.Chat,
)

/** File [index]'s name to upload or save under, cleaned: it comes from another app. */
internal fun SharedContentDescriptor.originalName(index: Int): String? =
    originalNames.getOrNull(index)?.takeIf { it.isNotBlank() }?.let { safeFileName(it) }

/** Every conversation to send to, in picked order; reads iOS's single-id descriptors too. */
fun SharedContentDescriptor.allTargetConversationIds(): List<String> =
    targetConversationIds.ifEmpty { listOfNotNull(targetConversationId.takeIf { it.isNotBlank() }) }

/**
 * Body to send for a text/URL share — the iOS counterpart of Android's whole
 * `EXTRA_TEXT`, which already carries caption and link together.
 *
 * Two ways a link gets lost if [text] and [url] are treated as either/or (#1097):
 * a blank [text] shadows the [url] (iOS vends an empty `public.plain-text` next to
 * the real link for some hosts, e.g. Google Maps) and sends an empty message; a
 * non-blank [text] shadows it and sends the caption without the link. So blank is
 * treated as absent, and a caption is carried *alongside* its link rather than
 * instead of it — unless the caption already contains the link, which is the common
 * case and must not be duplicated.
 */
fun SharedContentDescriptor.resolveMessageBody(): String {
    val sharedText = text?.takeIf { it.isNotBlank() }
    val sharedUrl = url?.takeIf { it.isNotBlank() }
    return when {
        sharedText == null -> sharedUrl.orEmpty()
        sharedUrl == null -> sharedText
        sharedText.contains(sharedUrl) -> sharedText
        else -> "${sharedText.trimEnd()}\n$sharedUrl"
    }
}

/**
 * Whether this share carries anything worth sending.
 *
 * A share that resolves to nothing is a failed extraction, and sending it anyway
 * produces a blank bubble — silent data loss, since the sender believes they shared
 * something (#1097). The caller surfaces an error instead of sending.
 *
 * Files alone are sendable: an image share carries no body text by design.
 */
fun SharedContentDescriptor.hasSendableContent(): Boolean =
    fileNames.isNotEmpty() || resolveMessageBody().isNotBlank()

@Serializable
enum class SharedContentType {
    TEXT,
    URL,
    IMAGE,
    VIDEO,
    FILE,
    MIXED,
}

/** Which app a share lands in; files written by older apps carry none and mean [Chat]. */
@Serializable
enum class ShareDestination {
    Chat,
    Filesync,
    Vault,
    Feed,
    WebDrop,
    /** A moment in a chat; the person picks the chat in the app. */
    Moments,
}

// Add an app once ShareRouter opens its flow; until then its row would hand off to the generic picker.
val routedShareDestinations = setOf(ShareDestination.Filesync, ShareDestination.Vault, ShareDestination.Feed, ShareDestination.WebDrop, ShareDestination.Moments)
