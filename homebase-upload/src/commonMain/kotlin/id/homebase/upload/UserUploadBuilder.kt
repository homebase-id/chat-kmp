package id.homebase.upload

import id.homebase.api.HomebaseProtocol
import id.homebase.api.file.contentTypeFromBytes
import id.homebase.api.file.isUntyped
import id.homebase.api.file.contentTypeOfFile
import id.homebase.api.file.videoContentTypeOfFile
import id.homebase.api.client.drives.files.DescriptorContent
import id.homebase.api.client.drives.files.DescriptorContentSeal
import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.crypto.sourceHashOrNull
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.withResolvedFile
import id.homebase.api.image.ImageSize
import id.homebase.api.image.MediaQuality
import id.homebase.api.util.codePointCount
import id.homebase.api.util.safeFileName
import id.homebase.api.util.truncateToCodePoints
import id.homebase.api.video.VideoCompressionService
import id.homebase.api.video.VideoQuality
import id.homebase.api.video.toVideoQuality
import co.touchlab.kermit.Logger
import kotlin.coroutines.cancellation.CancellationException
import id.homebase.api.coroutines.cpuDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.coroutineScope
import kotlin.uuid.Uuid


enum class MetadataPolicy { KEEP, STRIP }

/** What a photo library already knows a file is, whatever type it arrives with. */
enum class LibraryKind { IMAGE, VIDEO }

/** One file a user uploads, as the app has it (UPLOADS.md section 4). */
data class UploadSource(
    val path: String,
    /** The platform's type, else the name's extension; an image's own bytes override it. */
    val contentType: String,
    val pickedName: String? = null,
    /** The user's choice, never inferred. */
    val sticker: Boolean = false,
    val libraryKind: LibraryKind? = null,
    /** Video: nothing will transcode it, so what is sent is the user's own file. */
    val untouched: Boolean = false,
    /** Video: the motion of a Live or motion photo ([PayloadFile.photoClip]). */
    val photoClip: Boolean = false,
    val waveformPath: String? = null,
    val audioLengthSeconds: Int? = null,
    val trimStartMs: Long? = null,
    val trimEndMs: Long? = null,
    /** Web, video: the picked file's `blob:` URL, so ffmpeg reads it in JS. */
    val inputBlobUrl: String? = null,
    /** Files only: what the app keeps on the payload for itself, such as a note's preview (`x`). */
    val appContent: String? = null,
    /** Its source hash when known up front: the app's own id for the picture (UPLOADS.md section 3.8), or the one [UserUploadBuilder.sourceHashes] already read; the build doesn't read the file. */
    val sourceHash: Uuid? = null,
)

data class UploadOptions(
    val quality: MediaQuality = MediaQuality.STANDARD,
    val metadata: MetadataPolicy = MetadataPolicy.STRIP,
    val currentFormat: Boolean = DescriptorContentV1.WRITE,
    /** Until an original video can be sent untouched, an app may keep its own transcode tier. */
    val videoQuality: VideoQuality = quality.toVideoQuality(),
    /** A video goes untouched, with a [videoQuality] copy to play (UPLOADS.md section 3.6). Only Photos, at Original. */
    val originalVideo: Boolean = false,
    /** Each image's and video's [PayloadBundle.sourceHashes] (UPLOADS.md section 3.8). */
    val sourceHashes: Boolean = false,
)

/** Renders a PDF's first page, [width] px wide, for its thumbnails; the renderer lives above this module. */
typealias PdfPageRenderer = suspend (path: String, width: Int) -> ByteArray?

/**
 * The payloads, thumbnails and descriptor content of everything a user uploads, the same in every app
 * (UPLOADS.md). The transport applies the metadata strip it decides, encrypts, and seals.
 */
object UserUploadBuilder {

    private class Built(val payload: PayloadFile, val thumbs: ThumbnailResult?, val playableCopy: PayloadFile? = null)

    /** An app's own data on a payload: the first of [tries] that fits; null when none does, and the receiver shows a plain link or pin. */
    fun appDescriptor(vararg tries: String, currentFormat: Boolean = DescriptorContentV1.WRITE): String? =
        tries.asSequence()
            .map { if (currentFormat) DescriptorContentV1(kind = DescriptorContentV1.Kind.APP, appContent = it).encode() else it }
            .firstOrNull { DescriptorContentSeal.fits(it, sealed = currentFormat) }

    suspend fun build(
        sources: List<UploadSource>,
        options: UploadOptions,
        fileOps: FileOperationsProvider,
        pdfPageRenderer: PdfPageRenderer? = null,
        canReadVideo: (contentType: String) -> Boolean = VideoCompressionService::canRead,
        payloadKey: (index: Int) -> String,
    ): PayloadBundle = coroutineScope {
        val keys = sources.indices.map(payloadKey)
        val contentTypes = sources.map { contentTypeOf(it, options, fileOps) }
        val hashes = if (options.sourceHashes) startSourceHashes(sources, contentTypes, fileOps, canReadVideo) else sources.map { null }
        val built = sources.mapIndexed { index, source ->
            buildOne(source, contentTypes[index], index, keys[index], options, fileOps, pdfPageRenderer, canReadVideo)
        }
        PayloadBundle(
            payloads = built.flatMap { listOfNotNull(it.payload.copy(previewThumbnail = it.thumbs?.preview), it.playableCopy) },
            thumbnails = built.flatMap { it.thumbs?.thumbnails.orEmpty() },
            previewThumbs = built.mapNotNull { it.thumbs?.preview },
            sourceHashes = keys.zip(hashes).mapNotNull { (key, hash) -> hash?.await()?.let { key to it } }.toMap(),
        )
    }

    /** Each source's hash as [build] would give it with [UploadOptions.sourceHashes], or null; nothing is built. */
    suspend fun sourceHashes(
        sources: List<UploadSource>,
        options: UploadOptions,
        fileOps: FileOperationsProvider,
        canReadVideo: (contentType: String) -> Boolean = VideoCompressionService::canRead,
    ): List<Uuid?> = coroutineScope {
        val contentTypes = sources.map { contentTypeOf(it, options, fileOps) }
        startSourceHashes(sources, contentTypes, fileOps, canReadVideo).map { it?.await() }
    }

    private suspend fun CoroutineScope.startSourceHashes(
        sources: List<UploadSource>,
        contentTypes: List<String>,
        fileOps: FileOperationsProvider,
        canReadVideo: (contentType: String) -> Boolean,
    ): List<Deferred<Uuid?>?> {
        val cpu = cpuDispatcher()
        // A pick of many long videos would otherwise export and hash them all at once.
        val hashing = Semaphore(2)
        return sources.indices.map { i ->
            if (takesSourceHash(sources[i], contentTypes[i], fileOps, canReadVideo)) {
                sources[i].sourceHash?.let { CompletableDeferred(it) }
                    ?: async(cpu) { hashing.withPermit { sourceHash(sources[i].path, fileOps) } }
            } else null
        }
    }

    // The bytes decide an untyped file's type with the current format only; a library image's decode names its own.
    private suspend fun contentTypeOf(source: UploadSource, options: UploadOptions, fileOps: FileOperationsProvider): String = when {
        !options.currentFormat || !isUntyped(source.contentType) -> source.contentType
        source.libraryKind == null -> contentTypeOfFile(source.path, fileOps)
        source.libraryKind == LibraryKind.VIDEO -> videoContentTypeOfFile(source.path, fileOps)
        else -> source.contentType
    }

    private fun takesSourceHash(
        source: UploadSource,
        contentType: String,
        fileOps: FileOperationsProvider,
        canReadVideo: (contentType: String) -> Boolean,
    ): Boolean = when {
        source.sticker -> false
        contentType.startsWith("image/") || source.libraryKind == LibraryKind.IMAGE -> true
        contentType.startsWith("audio/") || source.appContent != null -> false
        // Hashing an iOS library video here would export it whole; the encryption step hashes the copy it exports anyway.
        fileOps.isPhotoLibraryAsset(source.path) -> false
        else -> source.libraryKind == LibraryKind.VIDEO || canReadVideo(contentType)
    }

    private suspend fun buildOne(
        source: UploadSource,
        contentType: String,
        index: Int,
        key: String,
        options: UploadOptions,
        fileOps: FileOperationsProvider,
        pdfPageRenderer: PdfPageRenderer?,
        canReadVideo: (contentType: String) -> Boolean,
    ): Built {
        val knownImage = source.sticker || source.libraryKind == LibraryKind.IMAGE
        require(source.appContent == null || !(source.contentType.startsWith("image/") || source.contentType.startsWith("audio/") || knownImage)) {
            "appContent is for files; an image or audio payload would drop it"
        }
        val name = source.pickedName?.takeIf { it.isNotBlank() }?.let { safeFileName(it) }
        val oldName = source.pickedName?.let { safeFileName(it) }
        fun descriptor(current: () -> DescriptorContentV1, old: () -> String?) =
            if (options.currentFormat) current().encode() else old()

        return when {
            // A sticker or a library photo is an image whatever type it arrives with.
            contentType.startsWith("image/") || knownImage -> image(source, contentType, key, name, options, fileOps)
            contentType.startsWith("audio/") -> Built(
                PayloadFile(
                    key = key,
                    filePath = source.path,
                    contentType = contentType,
                    descriptorContent = descriptor(
                        { DescriptorContentV1(kind = DescriptorContentV1.Kind.AUDIO, name = name, lengthSeconds = source.audioLengthSeconds) },
                        // Nothing to record for an unnamed, unmeasured file: Vault keeps names in its own content.
                        { if (source.pickedName == null && source.audioLengthSeconds == null) null else DescriptorContent.descriptorContentFromAudioFile(safeFileName(source.pickedName ?: source.path), source.audioLengthSeconds ?: 0) },
                    ),
                ),
                source.waveformPath?.let { UploadImages.generate(it, key, fileOps) },
            )
            else -> {
                // A library video always opens; a picked one the platform can't open is sent as a file (UPLOADS.md 3.1).
                val kind = when {
                    source.appContent != null -> DescriptorContentV1.Kind.APP
                    source.libraryKind == LibraryKind.VIDEO -> DescriptorContentV1.Kind.VIDEO
                    canReadVideo(contentType) -> DescriptorContentV1.Kind.VIDEO
                    else -> DescriptorContentV1.Kind.FILE
                }
                val isVideo = kind == DescriptorContentV1.Kind.VIDEO
                // The user's file goes untouched with a copy to play, transcoded in the encryption step as any video.
                val copyKey = HomebaseProtocol.playableCopyPayloadKey(index).takeIf { isVideo && options.originalVideo && !source.untouched }
                val original = 1.takeIf { isVideo && (source.untouched || copyKey != null) }
                // Sent as it is, with nothing to strip its metadata: only a transcode does that.
                if (original != null) {
                    require(options.currentFormat && options.metadata == MetadataPolicy.KEEP) { "an untouched original video is for an app that keeps metadata, in the current format" }
                }
                val payload = PayloadFile(
                    key = key,
                    filePath = source.path,
                    contentType = contentType,
                    descriptorContent = descriptor(
                        {
                            DescriptorContentV1(kind = kind, name = name, original = original, video = copyKey?.let { DescriptorContentV1.Video(playableCopyKey = it) })
                                .withFittingAppContent(source.appContent)
                        },
                        { source.appContent ?: oldName },
                    ),
                    trimStartMs = source.trimStartMs,
                    trimEndMs = source.trimEndMs,
                    inputBlobUrl = source.inputBlobUrl,
                    videoQuality = options.videoQuality,
                    // A photo's clip has no metadata of its own to keep: its still carries the location and time.
                    stripMetadata = options.metadata == MetadataPolicy.STRIP || (source.photoClip && original == null),
                    skipVideoProcessing = original != null || kind == DescriptorContentV1.Kind.FILE,
                    photoClip = source.photoClip,
                    sourceHashWhenResolved = options.sourceHashes && isVideo && original == null && source.sourceHash == null && fileOps.isPhotoLibraryAsset(source.path),
                )
                Built(
                    payload,
                    pdfPageRenderer?.takeIf { contentType == "application/pdf" }?.let { UploadImages.fromPdf(source.path, key, it) },
                    copyKey?.let {
                        payload.copy(
                            key = it,
                            descriptorContent = DescriptorContentV1(kind = kind).encode(),
                            skipVideoProcessing = false,
                            stripMetadata = payload.stripMetadata || source.photoClip,
                        )
                    },
                )
            }
        }
    }

    private suspend fun image(
        source: UploadSource,
        declaredType: String,
        key: String,
        name: String?,
        options: UploadOptions,
        fileOps: FileOperationsProvider,
    ): Built {
        val thumbs = UploadImages.generate(source.path, key, fileOps, options.quality, forceSticker = source.sticker)
        val finalPath = UploadImages.finalImagePath(thumbs, fileOps, keepMetadataFrom = source.path.takeIf { options.metadata == MetadataPolicy.KEEP })
        // A library image skipped the read up front: the decode names its type, and only a failed decode needs the header.
        val untypedLibraryImage = source.libraryKind == LibraryKind.IMAGE && isUntyped(declaredType)
        val bytesType = if (!options.currentFormat) null else thumbs.sourceFormat ?: if (untypedLibraryImage) contentTypeOfFile(source.path, fileOps) else null
        val sniffedType = bytesType?.takeIf { it.startsWith("image/") }
        val sentFinalImage = thumbs.finalImage?.takeIf { finalPath != null }
        val contentType = sentFinalImage?.format?.contentType ?: sniffedType ?: declaredType

        // Quality is recorded only for an HD or Original photo that really is one, and never for a
        // sticker: its bytes are bounded at 512 px whatever the setting.
        val finalSize = sentFinalImage?.let { ImageSize(it.width, it.height) } ?: thumbs.displayedSize
        val recordedQuality = options.quality.takeIf {
            it == MediaQuality.ORIGINAL || (it == MediaQuality.HD && thumbs.finalImage != null)
        }
        val descriptorContent = when {
            options.currentFormat -> DescriptorContentV1(
                kind = if (source.sticker) DescriptorContentV1.Kind.STICKER else DescriptorContentV1.Kind.IMAGE,
                name = name.takeIf { !source.sticker },
                original = if (finalPath == null) 1 else 0,
                pixelWidth = finalSize?.pixelWidth,
                pixelHeight = finalSize?.pixelHeight,
                quality = when {
                    source.sticker -> null
                    recordedQuality != null -> DescriptorContentV1.Quality.of(recordedQuality)
                    sentFinalImage != null -> DescriptorContentV1.Quality.SD
                    else -> null
                },
            ).encode()
            source.sticker -> DescriptorContent.descriptorContentFromImage(
                isSticker = true,
                // Read directly: a sticker that can't be read fails its build, as it always has.
                format = sentFinalImage?.format?.contentType ?: thumbs.sourceFormat ?: contentTypeFromBytes(fileOps.readFileHeaderBytes(source.path)),
            )
            recordedQuality != null || finalSize != null -> DescriptorContent.descriptorContentFromImage(
                isSticker = false,
                quality = recordedQuality,
                pixelWidth = finalSize?.pixelWidth,
                pixelHeight = finalSize?.pixelHeight,
            )
            else -> ""
        }

        return Built(
            PayloadFile(
                key = key,
                filePath = finalPath ?: source.path,
                contentType = contentType,
                descriptorContent = descriptorContent,
                stripMetadata = options.metadata == MetadataPolicy.STRIP,
            ),
            thumbs,
        )
    }

    // A Photos asset is hashed from the file it resolves to, not from PhotoKit's whole-asset read.
    private suspend fun sourceHash(path: String, fileOps: FileOperationsProvider): Uuid? =
        try {
            fileOps.withResolvedFile(path, resolve = fileOps.isPhotoLibraryAsset(path)) { fileOps.sourceHashOrNull(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "UserUploadBuilder", throwable = e) { "no source hash for a picked file" }
            null
        }

    // A file's app content is plain text (a note's preview), so it is cut a character at a time until it fits once sealed.
    private fun DescriptorContentV1.withFittingAppContent(text: String?): DescriptorContentV1 {
        var fitting = text ?: return this
        while (fitting.isNotEmpty() && !DescriptorContentSeal.fits(copy(appContent = fitting).encode(), sealed = true)) {
            fitting = fitting.truncateToCodePoints(fitting.codePointCount() - 1)
        }
        return copy(appContent = fitting)
    }
}
