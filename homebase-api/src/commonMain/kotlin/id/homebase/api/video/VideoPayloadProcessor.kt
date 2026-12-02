package id.homebase.api.video

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.DescriptorContentV1
import id.homebase.api.client.drives.files.HLS_PLAYLIST_CONTENT_TYPE
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.PayloadHash
import id.homebase.api.client.drives.files.PayloadHashAlgorithm
import id.homebase.api.client.drives.files.ThumbnailFile
import id.homebase.api.client.drives.files.WholePercentProgressGate
import id.homebase.api.client.drives.upload.EmbeddedThumb
import id.homebase.api.crypto.encryptWithPayloadHash
import id.homebase.api.crypto.hashedBy
import id.homebase.api.crypto.newHasher
import id.homebase.api.crypto.plainPayloadHash
import id.homebase.api.file.AppCacheDirs
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.scratchDir
import id.homebase.api.file.withResolvedFile
import id.homebase.api.image.createThumbnails
import id.homebase.api.platform.beginBackgroundExecutionAssertion
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.util.isBlobUrl
import id.homebase.api.video.hls.Mp4Movie
import id.homebase.api.video.hls.Mp4Remux
import kotlinx.coroutines.CancellationException
import io.ktor.utils.io.core.toByteArray
import okio.Path.Companion.toPath
import kotlin.time.Duration
import kotlin.time.measureTimedValue
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid


/** A compressed video this size or more is sent as HLS segments, smaller as one MP4. */
internal const val HLS_MIN_BYTES = 5L * 1024 * 1024

class VideoPayloadProcessor(
    private val fileOperationsProvider: FileOperationsProvider,
    private val compressor: VideoCompressor = VideoCompressionService,
    private val probe: VideoProber = VideoCompressionService,
) {
    /** A null [keyHeader] is an unencrypted upload: every file comes out in the clear, in outbox staging. */
    suspend fun process(
        payload: PayloadFile,
        keyHeader: KeyHeader?,
        onProgress: ((VideoPayloadProgressPhase) -> Unit)?,
        descriptorContentPayloadKey: String,
        trimStartMs: Long? = null,
        trimEndMs: Long? = null,
        videoQuality: VideoQuality = VideoQuality.STANDARD,
        inputBlobUrl: String? = null,
        playlistPayloadKey: String,
    ): VideoProcessResult {
        // Without it iOS suspends ffmpeg mid-encode as soon as the user leaves the app.
        val assertion =
            beginBackgroundExecutionAssertion("video-bundle", continuedProcessingTitle = "Preparing video")
        val reportingProgress: (VideoPayloadProgressPhase) -> Unit = { phase ->
            assertion.reportProgress(videoOverallFraction(phase.phase, phase.progress))
            onProgress?.invoke(phase)
        }
        return try {
            // A resolved copy is reaped when we're done, so it can't linger at full video size.
            fileOperationsProvider.withResolvedFile(payload.filePath, resolve = !compressor.readsInPlace(payload.filePath)) { resolvedPath ->
                processResolved(
                    payload =
                        if (resolvedPath != payload.filePath) payload.copy(filePath = resolvedPath)
                        else payload,
                    keyHeader = keyHeader,
                    onProgress = reportingProgress,
                    descriptorContentPayloadKey = descriptorContentPayloadKey,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    videoQuality = videoQuality,
                    inputBlobUrl = inputBlobUrl,
                    playlistPayloadKey = playlistPayloadKey,
                )
            }
        } finally {
            assertion.end()
        }
    }

    private suspend fun processResolved(
        payload: PayloadFile,
        keyHeader: KeyHeader?,
        onProgress: ((VideoPayloadProgressPhase) -> Unit)?,
        descriptorContentPayloadKey: String,
        trimStartMs: Long?,
        trimEndMs: Long?,
        videoQuality: VideoQuality,
        // Web only: a blob: URL for the original, read by ffmpeg/decoder in JS (poster + compress)
        // so the bytes never enter Kotlin. Read-only here; revoked by writeFileFromUrl.
        inputBlobUrl: String?,
        playlistPayloadKey: String,
    ): VideoProcessResult {
        // The okio path stays the source of truth for size, the compress-skip fallback, and the
        // non-HLS encrypt of an uncompressed clip; inputBlobUrl only short-circuits the INPUT reads.
        // Only a real blob: handle replaces the path: a content:// or PHAsset id there would skip the resolve.
        val ffmpegInputPath = inputBlobUrl?.takeIf { it.isBlobUrl() } ?: payload.filePath
        val inputSize = fileOperationsProvider.getFileSize(payload.filePath)
        Logger.i(tag = "VideoProcessing") {
            "VideoProcessing start: input=${inputSize}B quality=$videoQuality trim=$trimStartMs..$trimEndMs"
        }

        /* ---------- PHASE 1: THUMBNAILS ---------- */


        onProgress?.invoke(
            VideoPayloadProgressPhase(
                payload.key,
                VideoProcessingPhase.THUMBNAIL,
                0f
            )
        )

        var tinyThumb: EmbeddedThumb? = null
        var thumbnails: List<ThumbnailFile> = emptyList()

        // Poster frame via the thumbnail seam — returns JPEG bytes directly (tiered
        // native-first decode per platform), so no temp-file round-trip to read+delete.
        val (posterBytes, posterElapsed) =
            measureTimedValue { if (payload.photoClip) null else VideoThumbnailService.extractPosterFrame(ffmpegInputPath, fullSize = true) }
        Logger.i(tag = "VideoProcessing") {
            "poster done in ${posterElapsed.inWholeMilliseconds}ms (bytes=${posterBytes?.size})"
        }
        if (posterBytes != null) {
            val (_, generatedTinyThumb, generatedThumbnails) =
                createThumbnails(posterBytes, payload.key)

            tinyThumb = generatedTinyThumb
            thumbnails = generatedThumbnails.map { thumb ->
                thumb.copy(
                    thumbnailBytes = keyHeader?.encryptDataAes(thumb.thumbnailBytes) ?: thumb.thumbnailBytes,
                )
            }
        }

        /* ---------- PHASE 2: COMPRESS, OR REMUX A VIDEO THAT ALREADY MEETS THE SETTING ---------- */

        onProgress?.invoke(
            VideoPayloadProgressPhase(
                payload.key,
                VideoProcessingPhase.COMPRESSING,
                0f
            )
        )

        Logger.i(tag = "VideoProcessing") { "compress start" }
        // Collapse the per-tick ffmpeg progress to one event per whole percent (fractions are
        // 0f..1f, so key on it*100). Primed at 0 so the first tick doesn't duplicate the
        // phase-start 0f emitted above. Without this every raw tick became a suspending
        // PhaseProgress emit — the same EventBus flood the upload path had. See
        // WholePercentProgressGate.
        val compressGate = WholePercentProgressGate().also { it.admit(0f) }
        val compressProgress: VideoProgressListener = {
            if (compressGate.admit(it * 100f) != null) {
                onProgress?.invoke(VideoPayloadProgressPhase(payload.key, VideoProcessingPhase.COMPRESSING, it))
            }
        }
        val sourceMoov = moovOrNull(ffmpegInputPath)
        val sourceBitrate = sourceMoov?.let { Mp4Movie.sourceBitrateBps(it, inputSize) }
        // A remux reads the samples through Kotlin, so not from a web blob: handle, whose bytes stay in JS.
        val mayGoAsIs = payload.stripMetadata && trimStartMs == null && trimEndMs == null && ffmpegInputPath == payload.filePath
        val (compressedPath, compressElapsed) =
            measureTimedValue {
                (if (mayGoAsIs && sourceMoov != null) remuxIfAlreadyMet(payload.filePath, sourceMoov, sourceBitrate, videoQuality, compressProgress) else null) ?: compressor.compress(
                    inputPath = ffmpegInputPath,
                    trimStartMs = trimStartMs,
                    trimEndMs = trimEndMs,
                    quality = videoQuality,
                    keepMetadata = !payload.stripMetadata,
                    onProgress = compressProgress,
                    // A trim's own bitrate isn't the whole video's: a busy minute of a still recording needs more.
                    sourceVideoBitrateBps = sourceBitrate.takeIf { trimStartMs == null || trimEndMs == null },
                )
            }

        // Everything below consumes the compressed scratch — segmentation, encryption,
        // and the plaintext metadata probe — so reap it on EVERY exit, including a
        // segmentation/encryption failure that throws before the success-path read.
        // Otherwise a repeatedly-failing send (the exact case users retry into) piles up
        // full-size compressed_*.mp4 files in the cache until the next startup sweep.
        // Skipped when compressVideo fell back to the input path (compressedPath IS
        // payload.filePath, owned by the caller).
        return try {
            finishProcessing(
                payload = payload,
                keyHeader = keyHeader,
                onProgress = onProgress,
                descriptorContentPayloadKey = descriptorContentPayloadKey,
                playlistPayloadKey = playlistPayloadKey,
                compressedPath = compressedPath,
                compressElapsed = compressElapsed,
                inputSize = inputSize,
                videoQuality = videoQuality,
                trimStartMs = trimStartMs,
                trimEndMs = trimEndMs,
                tinyThumb = tinyThumb,
                thumbnails = thumbnails,
            )
        } finally {
            if (compressedPath != payload.filePath) {
                fileOperationsProvider.deleteTempFile(compressedPath)
            }
        }
    }

    // The same reader on every platform, a web blob: handle included (it reads ranges of the blob).
    private suspend fun moovOrNull(path: String): ByteArray? = try {
        readMoov(fileOperationsProvider, path)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Logger.w(tag = "VideoProcessing", throwable = e) { "moov of $path unreadable" }
        null
    }

    /** A remuxed copy of [path] when it already meets [quality] (THUMBNAILS.md, "Video"), else null: transcode it. */
    @OptIn(ExperimentalUuidApi::class)
    private suspend fun remuxIfAlreadyMet(path: String, moov: ByteArray, bitrate: Int?, quality: VideoQuality, onProgress: VideoProgressListener): String? {
        var output: String? = null
        return try {
            val movie = Mp4Movie.parse(moov) ?: return null
            if (!meetsWithoutTranscode(movie, bitrate, quality)) return null
            output = "${fileOperationsProvider.scratchDir(AppCacheDirs.MEDIA_WORK)}/remuxed_${Uuid.random()}.mp4"
            Mp4Remux.remux(fileOperationsProvider, path, movie, output, onProgress)
            Logger.i(tag = "VideoProcessing") { "already meets $quality: remuxed, not transcoded" }
            output
        } catch (e: CancellationException) {
            output?.let(fileOperationsProvider::deleteTempFile)
            throw e
        } catch (e: Exception) {
            Logger.w(tag = "VideoProcessing", throwable = e) { "remux failed; transcoding instead" }
            output?.let(fileOperationsProvider::deleteTempFile)
            null
        }
    }

    private suspend fun finishProcessing(
        payload: PayloadFile,
        keyHeader: KeyHeader?,
        onProgress: ((VideoPayloadProgressPhase) -> Unit)?,
        descriptorContentPayloadKey: String,
        playlistPayloadKey: String,
        compressedPath: String,
        compressElapsed: Duration,
        inputSize: Long,
        videoQuality: VideoQuality,
        trimStartMs: Long?,
        trimEndMs: Long?,
        tinyThumb: EmbeddedThumb?,
        thumbnails: List<ThumbnailFile>,
    ): VideoProcessResult {

        /* ---------- PHASE 3: SIZE CHECK → HLS DECISION ---------- */

        val compressedSize = fileOperationsProvider.getFileSize(compressedPath)
        val useHls = !payload.photoClip && compressedSize >= HLS_MIN_BYTES

        Logger.i(tag = "VideoProcessing") {
            "compression finished in $compressElapsed: input=${inputSize}B → compressed=${compressedSize}B " +
                "quality=$videoQuality trim=$trimStartMs..$trimEndMs skipped=${compressedPath == payload.filePath}"
        }
        Logger.i(tag = "VideoProcessing") {
            "HLS decision: compressed=${compressedSize}B threshold=${HLS_MIN_BYTES}B → " +
                if (useHls) "SEGMENT (hls)" else "direct mp4"
        }

        /* ---------- PHASE 4: SEGMENT (HLS ONLY) ---------- */

        val (playlistPath, videoPath, segmentedHash) =
            if (useHls) {
                // Same whole-percent throttle as compression (see compressGate). No priming —
                // there is no separate SEGMENTING phase-start emit, so the first tick should land.
                val segmentGate = WholePercentProgressGate()
                val (segmented, segmentElapsed) =
                    measureTimedValue {
                        val onSegmentProgress: VideoProgressListener = { pct ->
                            if (segmentGate.admit(pct * 100f) != null) {
                                onProgress?.invoke(
                                    VideoPayloadProgressPhase(payload.key, VideoProcessingPhase.SEGMENTING, pct)
                                )
                            }
                        }
                        compressor.segmentAndEncrypt(compressedPath, keyHeader, onSegmentProgress) ?: run {
                            Logger.e(tag = "VideoProcessing") {
                                "segmentAndEncrypt returned null (HLS path) — " +
                                    "compressed=${compressedSize}B quality=$videoQuality " +
                                    "path=$compressedPath"
                            }
                            error("segmentAndEncryptVideo failed")
                        }
                    }

                Logger.i(tag = "VideoProcessing") {
                    "segmentation finished in $segmentElapsed: playlist=${segmented.playlistPath} " +
                        "segments=${fileOperationsProvider.getFileSize(segmented.segmentsPath)}B"
                }

                // Promote the finished hls_<uuid>/ dir out of cacheDir scratch into the
                // durable outbox staging dir (#842): the segment file rides an outbox row
                // (possibly for days) and cacheDir scratch is swept on every startup.
                // FFmpeg keeps writing into cacheDir (failure partials stay owned by
                // FfmpegOutputCleanup / the startup sweep); this promote at the
                // segmentation-success boundary IS the durability boundary. Key material
                // (enc.key/keyinfo.txt) is already deleted by segmentAndEncrypt. The
                // playlist references segments by bare filename, so moving the dir
                // wholesale keeps it valid; cleanupHlsScratch keys off the hls_ dir-name
                // prefix, which the promote preserves.
                val scratchHlsDir = segmented.segmentsPath.toPath().parent
                    ?: error("HLS segments path has no parent: ${segmented.segmentsPath}")
                // Every FFmpegUtils actual writes into its own hls_<uuid>/ dir; promoting
                // anything else wholesale (e.g. a shared scratch root) would drag sibling
                // files along — fail loudly instead.
                check(scratchHlsDir.name.startsWith(AppCacheDirs.HLS_DIR_PREFIX)) {
                    "expected an hls_<uuid> segment dir, got $scratchHlsDir"
                }
                val stagedHlsDir =
                    fileOperationsProvider.promoteToOutboxStaging(scratchHlsDir.toString()).toPath()

                val stagedSegments = (stagedHlsDir / segmented.segmentsPath.toPath().name).toString()
                Triple(
                    (stagedHlsDir / segmented.playlistPath.toPath().name).toString(),
                    stagedSegments,
                    // ffmpeg's segmenter takes no hash; an unencrypted file is hashed here, as uploaded.
                    segmented.hash ?: if (keyHeader == null) hashPlain(stagedSegments) else null,
                )
            } else {
                Triple(null, compressedPath, null)
            }
        val isSegmented = playlistPath != null

        /* ---------- PHASE 4.5: ENCRYPT NON-HLS VIDEO ---------- */

        val (finalVideoPath, videoHash) =
            if (!isSegmented) {
                if (keyHeader != null) {
                    onProgress?.invoke(VideoPayloadProgressPhase(payload.key, VideoProcessingPhase.ENCRYPTING, 0f))
                    encryptVideoFile(inputPath = videoPath, keyHeader = keyHeader)
                } else {
                    stagePlain(videoPath)
                }
            } else {
                videoPath to segmentedHash
            }


        /* ---------- PHASE 5: METADATA ---------- */

        val durationMs = probe.getDurationMs(compressedPath)
        // Probe the compressed (pre-encryption) output for real codec info so the
        // descriptor carries truthful metadata for the inline debug overlay. The
        // encrypted/segmented final file can't be probed, so this runs on the
        // plaintext compressedPath before it's reaped below. Routed through the
        // VideoProber seam (not FFmpegUtils directly) to honour @LowLevelFfmpegApi.
        val outProbe = probe.probeVideo(compressedPath)
        val videoBitrateBps =
            if (durationMs > 0L) compressedSize * 8L * 1000L / durationMs else 0L
        val codec = outProbe?.codec ?: detectVideoCodec(finalVideoPath)

        // (The compressed_*.mp4 scratch is reaped by the caller's finally — its bytes
        // have already been re-encoded into the HLS segment or encrypted payload, and
        // its metadata has been read above.)

        val playlistContent =
            if (isSegmented && playlistPath != null) {
                fileOperationsProvider.readFileBytes(playlistPath).decodeToString()
            } else {
                null
            }

        val metadata =
            VideoMetadata(
                mimeType =
                    if (isSegmented) HLS_PLAYLIST_CONTENT_TYPE else "video/mp4",
                isSegmented = isSegmented,
                fileSize = fileOperationsProvider.getFileSize(finalVideoPath),
                duration = durationMs.toFloat(),
                codec = codec,
                hlsPlaylist = playlistContent,
                key = payload.key, // point directly to the payload
                widthPx = outProbe?.widthPx ?: 0,
                heightPx = outProbe?.heightPx ?: 0,
                bitDepth = outProbe?.bitDepth ?: 0,
                // Our own output, SDR unless its tags say otherwise; one Mp4Movie can't read (rotated, not AAC) counts as SDR.
                isHdr = moovOrNull(compressedPath)?.let { runCatching { Mp4Movie.parse(it) }.getOrNull() }?.taggedHdr ?: false,
                videoBitrateBps = videoBitrateBps,
            )

        /* ---------- PHASE 6: PAYLOADS ---------- */

        fun videoPayload(descriptorContent: String) = PayloadFile(
            key = payload.key,
            filePath = finalVideoPath,
            contentType = if (isSegmented) "video/mp2t" else "video/mp4",
            descriptorContent = descriptorContent,
            isPreEncrypted = keyHeader != null,
            previewThumbnail = tinyThumb,
            iv = keyHeader?.iv,
            hash = videoHash,
        )

        // Referenced by the outbox row, so staged durably, not in the upload-temp that every startup sweeps.
        // The video's IV, like its thumbnails, so a player reads it with the key header it already holds.
        suspend fun sidePayload(key: String, text: String, contentType: String, suffix: String) = PayloadFile(
            key = key,
            filePath = fileOperationsProvider.writeBytesToOutboxTempFile(keyHeader?.encryptDataAes(text.toByteArray()) ?: text.toByteArray(), "payload", suffix),
            contentType = contentType,
            isPreEncrypted = keyHeader != null,
            iv = keyHeader?.iv
        )

        val current = payload.descriptorContent?.let(DescriptorContentV1::parseOrNull)
        val payloads = if (current != null) {
            val untouched = compressedPath == payload.filePath && !isSegmented
            val descriptor = current.withVideo(metadata, untouched, playlistContent?.let { playlistPayloadKey })
            listOfNotNull(
                videoPayload(descriptor.encode()),
                playlistContent?.let { sidePayload(playlistPayloadKey, it, HLS_PLAYLIST_CONTENT_TYPE, ".m3u8") },
            )
        } else {
            val metadataJson = OdinSystemSerializer.serialize(metadata)
            if (metadataJson.length < HomebaseProtocol.MaxPayloadDescriptorBytes) {
                listOf(videoPayload(metadataJson))
            } else {
                listOf(
                    videoPayload(
                        OdinSystemSerializer.serialize(
                            metadata.copy(
                                isDescriptorContentComplete = false,
                                hlsPlaylist = null,  // too large — full playlist goes in separate payload
                                key = descriptorContentPayloadKey  // tells player where to fetch full metadata
                            )
                        )
                    ),
                    sidePayload(descriptorContentPayloadKey, metadataJson, "application/json", ".metadata"),
                )
            }
        }

        /* ---------- RESULT ---------- */

        Logger.i(tag = "VideoProcessing") {
            "video payload ready: segmented=$isSegmented duration=${durationMs}ms"
        }

        onProgress?.invoke(
            VideoPayloadProgressPhase(
                payload.key,
                VideoProcessingPhase.COMPLETE,
                0f
            )
        )

        return VideoProcessResult(
            payloads = payloads,
            thumbnails = thumbnails,
            videoMetadata = metadata
        )
    }

    // A copy, as the compressed scratch is reaped on the way out; hashed in the same pass.
    private suspend fun stagePlain(path: String): Pair<String, PayloadHash> {
        val staged = fileOperationsProvider.createOutboxStagingPath("video-public-", ".mp4")
        val hasher = PayloadHashAlgorithm.Blake3.newHasher()
        try {
            fileOperationsProvider.writeStream(staged, fileOperationsProvider.readFileAsFlow(path).hashedBy(hasher))
        } catch (e: Throwable) {
            runCatching { fileOperationsProvider.deleteTempFile(staged) }
            throw e
        }
        return staged to plainPayloadHash(PayloadHashAlgorithm.Blake3, hasher.digest())
    }

    private suspend fun hashPlain(path: String): PayloadHash {
        val hasher = PayloadHashAlgorithm.Blake3.newHasher()
        fileOperationsProvider.readFileAsFlow(path).collect { hasher.update(it) }
        return plainPayloadHash(PayloadHashAlgorithm.Blake3, hasher.digest())
    }

    /** The encrypted file and its payload hash, taken in the same pass. */
    internal suspend fun encryptVideoFile(
        inputPath: String,
        keyHeader: KeyHeader
    ): Pair<String, PayloadHash> {
        // Encrypted output goes straight into the durable outbox staging dir (#842) —
        // writing it to cacheDir root left it untracked, so the startup sweep / OS
        // cache reclaim deleted it out from under a pending outbox row (ENOENT retries).
        val outputPath =
            fileOperationsProvider.createOutboxStagingPath("video-encrypted-", ".bin")
        return outputPath to fileOperationsProvider.encryptWithPayloadHash(inputPath, outputPath, keyHeader, PayloadHashAlgorithm.Blake3)
    }

    private suspend fun detectVideoCodec(filePath: String): String {
        // TODO: ffprobe later

        return "h264"
    }
}


