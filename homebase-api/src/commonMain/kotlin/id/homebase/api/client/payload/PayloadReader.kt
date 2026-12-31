package id.homebase.api.client.payload

import androidx.compose.runtime.Immutable
import co.touchlab.kermit.Logger
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.BytesResponse
import id.homebase.api.client.drives.files.DriveFileProvider
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.client.drives.files.ResendPayloadByteSource
import id.homebase.api.client.drives.files.decryptPayload
import id.homebase.api.client.peer.PeerFileByGlobalTransitProvider
import id.homebase.api.youauth.UnknownApp
import id.homebase.api.common.OdinId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.hls.HlsSegments
import id.homebase.api.video.isHlsVideo
import id.homebase.api.video.videoMetadataFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlin.uuid.Uuid

/** A followed identity's file, by its author and global transit id: the two travel together or not at all; [app] null reads on this app's own sign-in. */
@Immutable
data class PeerFileRef(val odinId: OdinId, val globalTransitId: Uuid, val app: String?)

/** Where a payload is read from: our own drive by file id, or a followed identity's drive by global transit id. */
sealed interface PayloadLocation {
    val driveId: Uuid

    data class Own(override val driveId: Uuid, val fileId: Uuid) : PayloadLocation

    /** [driveId] is the author's drive, which has no file of ours to name. */
    data class Peer(val ref: PeerFileRef, override val driveId: Uuid) : PayloadLocation

    companion object {
        fun of(driveId: Uuid, fileId: Uuid, peer: PeerFileRef?): PayloadLocation =
            if (peer != null) Peer(peer, driveId) else Own(driveId, fileId)
    }
}

/** Every payload read, from our own drive or a followed identity's; the temporal drive API is the one read around it. */
class PayloadReader(
    private val own: DriveFileProvider,
    private val peer: PeerFileByGlobalTransitProvider,
    private val fileOps: FileOperationsProvider,
    // A mini-app's own drive is read on that app's sign-in and keys, as its uploads are sent.
    private val appFiles: suspend (drive: Uuid) -> DriveFileProvider? = { null },
    private val appPeerFiles: suspend (app: String) -> PeerFileByGlobalTransitProvider = { throw UnknownApp(it) },
) {
    private suspend fun ownFor(drive: Uuid): DriveFileProvider = appFiles(drive) ?: own

    private suspend fun peerFor(at: PayloadLocation.Peer): PeerFileByGlobalTransitProvider = at.ref.app?.let { appPeerFiles(it) } ?: peer

    /** The payload, decrypted; null when it isn't there. [version] is [PayloadDescriptor.version]. */
    suspend fun bytes(
        at: PayloadLocation,
        key: String,
        keyHeader: KeyHeader,
        onProgress: ((Float) -> Unit)? = null,
        version: Long? = null,
    ): BytesResponse? = when (at) {
        is PayloadLocation.Own -> ownFor(at.driveId).getPayloadBytesDecrypted(at.driveId, at.fileId, key, keyHeader, onProgress, version)
        is PayloadLocation.Peer ->
            peerFor(at).getPayloadOverPeerByGlobalTransitId(at.ref.odinId, at.driveId, at.ref.globalTransitId, key, keyHeader, onProgress, version)
    }

    suspend fun thumb(
        at: PayloadLocation,
        key: String,
        keyHeader: KeyHeader,
        width: Int,
        height: Int,
        lastModified: Long? = null,
    ): BytesResponse? = when (at) {
        is PayloadLocation.Own -> ownFor(at.driveId).getThumbBytesDecrypted(at.driveId, at.fileId, key, keyHeader, width, height, lastModified)
        is PayloadLocation.Peer -> peerFor(at).getThumbOverPeerByGlobalTransitId(at.ref.odinId, at.driveId, at.ref.globalTransitId, key, width, height, keyHeader, lastModified)
    }

    /** A video segment as stored, still encrypted, for a player that decrypts it itself; null when it isn't there. */
    suspend fun encryptedChunk(at: PayloadLocation, key: String, chunkStart: Long, chunkLength: Long): ByteArray? =
        chunk(at, key, chunkStart, chunkLength)?.bytes

    /** A video segment by its playlist byte range, decrypted on its own as it was encrypted; null when it isn't there. */
    suspend fun segment(
        at: PayloadLocation,
        key: String,
        keyHeader: KeyHeader,
        chunkStart: Long,
        chunkLength: Long,
    ): ByteArray? {
        val stored = chunk(at, key, chunkStart, chunkLength) ?: return null
        return keyHeader.decryptPayload(stored.headers, stored.bytes)
    }

    private suspend fun chunk(at: PayloadLocation, key: String, chunkStart: Long, chunkLength: Long) = when (at) {
        is PayloadLocation.Own -> ownFor(at.driveId).getPayloadChunk(at.driveId, at.fileId, key, chunkStart, chunkLength)
        is PayloadLocation.Peer ->
            peerFor(at).getPayloadChunkOverPeerByGlobalTransitId(at.ref.odinId, at.driveId, at.ref.globalTransitId, key, chunkStart, chunkLength)
    }

    /** The whole payload, decrypted, to [consume] as it streams in, at any size; false when it isn't there. [cache] as for [toFile]. */
    suspend fun stream(
        at: PayloadLocation,
        key: String,
        keyHeader: KeyHeader,
        cache: Boolean,
        onProgress: ((Float) -> Unit)? = null,
        version: Long? = null,
        segments: HlsSegments? = null,
        consume: suspend (Flow<ByteArray>) -> Unit,
    ): Boolean = when (at) {
        is PayloadLocation.Own -> ownFor(at.driveId).streamPayloadDecrypted(at.driveId, at.fileId, key, keyHeader, onProgress, cache, version, segments, consume)
        is PayloadLocation.Peer -> peerFor(at).streamPayloadDecrypted(at.ref.odinId, at.driveId, at.ref.globalTransitId, key, keyHeader, onProgress, version, segments, consume)
    }

    /**
     * The whole payload, decrypted, streamed into [outputPath] at any size; false when it isn't there. [cache] keeps our
     * own drive's copy for the next read (a player's replay); it applies to our own drive only.
     */
    suspend fun toFile(
        at: PayloadLocation,
        key: String,
        keyHeader: KeyHeader,
        outputPath: String,
        cache: Boolean,
        onProgress: ((Float) -> Unit)? = null,
        version: Long? = null,
    ): Boolean = when (at) {
        is PayloadLocation.Own -> ownFor(at.driveId).streamPayloadDecryptedToPath(at.driveId, at.fileId, key, keyHeader, outputPath, fileOps, onProgress, cache, version)
        is PayloadLocation.Peer -> {
            var wroteAnything = false
            val found = peerFor(at).streamPayloadDecrypted(at.ref.odinId, at.driveId, at.ref.globalTransitId, key, keyHeader, onProgress, version) { bytes ->
                fileOps.writeDownload(outputPath, bytes.onEach { if (it.isNotEmpty()) wroteAnything = true })
            }
            if (!found || !wroteAnything) {
                Logger.w(tag = "PayloadIO") { "peer stream produced no bytes for ${at.ref.odinId}/${at.ref.globalTransitId}/$key" }
            }
            found && wroteAnything
        }
    }

    /**
     * A received HLS video, downloaded and remuxed into an MP4 at [outputPath] (a file, or a `content://` entry the reader's
     * file operations can write). Without a [playlist] to give each segment's byte range and IV, the payload decrypts as
     * one stream and the remux skips the junk at each segment's start. False, logged, when the payload isn't there or isn't H.264/AAC in MPEG-TS; a file at
     * [outputPath] is then deleted, a `content://` entry is the caller's to discard. A failed download, decrypt or write throws.
     */
    suspend fun downloadHlsAsMp4(
        at: PayloadLocation,
        payloadKey: String,
        keyHeader: KeyHeader,
        outputPath: String,
        cache: Boolean,
        version: Long? = null,
        playlist: String? = null,
    ): Boolean {
        val label = "payload $payloadKey at $at"
        suspend fun save(segments: HlsSegments?): Boolean {
            var remuxed = false
            val found = stream(at, payloadKey, keyHeader, cache, version = version, segments = segments) { ts ->
                remuxed = VideoCompressionService.remuxTsToMp4(fileOps, ts, outputPath, label)
            }
            if (!found) Logger.e(tag = "HlsSave") { "download/decrypt failed: $label" }
            return found && remuxed
        }
        val segments = playlist?.let(::HlsSegments)?.takeIf { it.streamable }
            ?: run {
                Logger.w(tag = "HlsSave") { "no usable playlist, decrypting as one stream: $label" }
                return save(null)
            }
        return try {
            save(segments)
        } catch (e: HlsSegments.Mismatch) {
            Logger.w(tag = "HlsSave", throwable = e) { "the playlist doesn't match the payload, decrypting as one stream: $label" }
            save(null)
        }
    }

    /**
     * This payload decrypted to [outputPath] as a file people can open: an HLS video remuxed into an MP4
     * ([downloadHlsAsMp4]), anything else as it is. False when it isn't there or can't be remuxed. [cache] as for
     * [toFile].
     */
    suspend fun writePlayable(
        at: PayloadLocation,
        payload: PayloadDescriptor,
        keyHeader: KeyHeader,
        outputPath: String,
        cache: Boolean,
    ): Boolean {
        // An unkept save takes whatever copy is kept, so it works offline.
        val version = payload.version.takeIf { cache }
        return if (payload.isHlsVideo) {
            downloadHlsAsMp4(at, payload.key, keyHeader, outputPath, cache, version, playlist(at, payload, keyHeader))
        } else {
            toFile(at, payload.key, keyHeader, outputPath, cache, version = version)
        }
    }

    // Read as playback reads it: the current format's playlist payload, or an older descriptor's own.
    private suspend fun playlist(at: PayloadLocation, payload: PayloadDescriptor, keyHeader: KeyHeader): String? {
        val descriptor = payload.descriptorContent ?: return null
        return try {
            videoMetadataFrom(descriptor, payload.key, payload.contentType) { key -> bytes(at, key, keyHeader)?.bytes?.decodeToString() }?.hlsPlaylist
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Saving doesn't need it: without one, the payload decrypts as one stream.
            Logger.w(tag = "HlsSave", throwable = e) { "the playlist of payload ${payload.key} at $at can't be read" }
            null
        }
    }

    suspend fun storedToFile(at: PayloadLocation.Own, key: String, outputPath: String, version: Long?, onProgress: ((Float) -> Unit)? = null): Boolean =
        ownFor(at.driveId).streamPayloadStoredToPath(at.driveId, at.fileId, key, outputPath, fileOps, version, onProgress)

    /** Our own payloads and thumbs as stored, still encrypted, for a resend to re-attach. */
    fun resendSource(): ResendPayloadByteSource = object : ResendPayloadByteSource {
        override suspend fun storedPayloadBytes(driveId: Uuid, fileId: Uuid, key: String): ByteArray? =
            ownFor(driveId).getPayloadBytesEncrypted(driveId, fileId, key)

        override suspend fun storedThumbBytes(
            driveId: Uuid, fileId: Uuid, payloadKey: String, width: Int, height: Int, lastModified: Long?,
        ): ByteArray? = ownFor(driveId).getThumbBytesEncrypted(driveId, fileId, payloadKey, width, height, lastModified)
    }

    /**
     * For a caller holding no key header: the server returns the payload's, encrypted to this session. Give [version]
     * ([PayloadDescriptor.version]) for a payload that is overwritten: a browser keeps the answer for a year.
     */
    suspend fun bytesWithServerKey(at: PayloadLocation.Own, key: String, version: Long? = null): ByteArray? =
        ownFor(at.driveId).getPayloadBytesDecryptedViaResponseHeader(at.driveId, at.fileId, key, version)

    // The preloader reads only our own drive: a peer's payload is fetched when it plays.
    suspend fun prefetch(at: PayloadLocation, key: String, onProgress: ((Float) -> Unit)? = null) {
        if (at is PayloadLocation.Own) ownFor(at.driveId).prefetchPayload(at.driveId, at.fileId, key, onProgress)
    }

    suspend fun prefetchChunk(at: PayloadLocation, key: String, chunkStart: Long, chunkLength: Long, onProgress: ((Float) -> Unit)? = null) {
        if (at is PayloadLocation.Own) ownFor(at.driveId).prefetchPayloadChunk(at.driveId, at.fileId, key, chunkStart, chunkLength, onProgress)
    }
}
