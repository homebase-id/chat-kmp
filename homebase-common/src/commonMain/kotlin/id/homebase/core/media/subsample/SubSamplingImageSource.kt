package id.homebase.core.media.subsample

import androidx.compose.runtime.Immutable
import id.homebase.api.common.OdinId
import id.homebase.core.image.HomebaseImageData
import id.homebase.core.image.mediaSharedKey

sealed interface SubSamplingImageSource {

    // Keeps the stability flag constant: Kotlin/Wasm would set it lazily, and a flag that flips mid-session shifts slot reads.
    @Immutable
    class Remote(
        val imageData: HomebaseImageData,
        /** The sender's own file, shown when the sent copy can't be loaded yet: not uploaded, not in the cache. */
        val standIn: String? = null,
    ) : SubSamplingImageSource

    class LocalFile(
        val filePath: String,
    ) : SubSamplingImageSource

    /** An identity's avatar, keyed on the identity so no caller handles its URL. The user's own can be their private "Only me" picture. */
    class Avatar(
        val odinId: OdinId,
        /** Width over height, from the tile that opened it once it had loaded. */
        val aspect: Float? = null,
    ) : SubSamplingImageSource
}

/**
 * Shared-element key for a source, or null when the source has no stable identity to pair on.
 * The [SubSamplingImageSource.Remote] form must stay byte-identical to the key
 * `HomebaseImage` registers, or a drive-backed image and its full-screen viewer won't match.
 */
fun SubSamplingImageSource.sharedElementKey(): String? = when (this) {
    is SubSamplingImageSource.Remote -> mediaSharedKey(imageData.fileId, imageData.payloadKey)
    is SubSamplingImageSource.Avatar -> avatarSharedElementKey(odinId)
    is SubSamplingImageSource.LocalFile -> null
}

fun avatarSharedElementKey(odinId: OdinId): String = "avatar-${odinId.domainName}"
