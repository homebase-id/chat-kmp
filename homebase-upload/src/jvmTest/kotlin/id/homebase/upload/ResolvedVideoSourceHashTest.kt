package id.homebase.upload

import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.crypto.PhotoUniqueId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.api.video.SegmentedVideo
import id.homebase.api.video.VideoCompressor
import id.homebase.api.video.VideoPayloadProcessor
import id.homebase.api.video.VideoProber
import id.homebase.api.video.VideoProgressListener
import id.homebase.api.video.VideoQuality
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

/** An iOS library video's source hash is taken from the copy the encryption step resolves (UPLOADS.md 3.8). */
class ResolvedVideoSourceHashTest {
    private val files = JvmFileOperationsProvider()
    private val picked = ByteArray(10_000) { (it % 241).toByte() }
    private val libraryPath = "ph://library-video"

    private val library = object : FileOperationsProvider by files {
        override fun isPhotoLibraryAsset(path: String) = path == libraryPath
        override suspend fun resolveToFilePath(path: String) =
            if (path == libraryPath) files.writeBytesToTempFile(picked, "resolved_", ".mov") else path
    }

    private val compressor = object : VideoCompressor {
        override suspend fun compress(
            inputPath: String,
            onProgress: VideoProgressListener?,
            trimStartMs: Long?,
            trimEndMs: Long?,
            quality: VideoQuality,
            keepMetadata: Boolean,
            sourceVideoBitrateBps: Int?,
        ): String = files.writeBytesToTempFile(ByteArray(4096) { 3 }, "compressed_", ".mp4")

        override suspend fun segmentAndEncrypt(inputPath: String, keyHeader: KeyHeader?, onProgress: VideoProgressListener?): SegmentedVideo? =
            error("a 4 KB video is never segmented")
    }

    private val prober = object : VideoProber {
        override suspend fun getDurationMs(inputPath: String) = 5_000L
        override suspend fun getFfmpegVersion(): String? = null
        override fun canRead(contentType: String) = true
    }

    private val service = PayloadBundleEncryptionService(library, VideoPayloadProcessor(library, compressor, prober), EventBus())

    private fun bundle(hashWhenResolved: Boolean, known: Map<String, Uuid> = emptyMap()) = PayloadBundle(
        payloads = listOf(PayloadFile(key = "chat_web0", filePath = libraryPath, contentType = "video/quicktime", sourceHashWhenResolved = hashWhenResolved)),
        thumbnails = emptyList(),
        previewThumbs = emptyList(),
        sourceHashes = known,
    )

    @Test
    fun aVideoMarkedForItIsHashedFromItsResolvedCopy() = runTest {
        val photo = PhotoUniqueId.fromContentDigests(listOf(ByteArray(32) { 5 }))
        val sent = service.encryptBundle(Uuid.random(), bundle(true, mapOf("chat_web1" to photo)), KeyHeader.newRandom16().aesKey, this)
        val expected = PhotoUniqueId.fromContentDigests(listOf(Blake3Hasher().apply { update(picked) }.digest()))
        assertEquals(mapOf("chat_web1" to photo, "chat_web0" to expected), sent.sourceHashes)
        service.discard(sent)
    }

    @Test
    fun aVideoNotMarkedGetsNone() = runTest {
        val sent = service.encryptBundle(Uuid.random(), bundle(false), KeyHeader.newRandom16().aesKey, this)
        assertTrue(sent.sourceHashes.isEmpty())
        service.discard(sent)
    }

    private fun spec(content: String?, hashes: Map<String, Uuid>, write: ((String, Map<String, Uuid>) -> String)?): MediaUploadSpec {
        val metadata = UploadFileMetadata(allowDistribution = false, isEncrypted = true, appData = UploadAppFileMetaData(content = content))
        return MediaUploadSpec(
            driveId = Uuid.random(),
            uniqueId = Uuid.random(),
            keyHeader = KeyHeader.newRandom16(),
            bundle = bundle(true, hashes),
            metadata = metadata,
            optimisticMetadata = metadata,
            withSourceHashes = write,
        )
    }

    @Test
    fun hashesFoundAtEncryptionAreWrittenIntoTheSentAndOptimisticContent() {
        val found = Uuid.random()
        val written = spec("{}", emptyMap()) { content, hashes -> "$content+${hashes.getValue("chat_web0")}" }
            .withSourceHashesOf(bundle(true, mapOf("chat_web0" to found)))
        assertEquals("{}+$found", written.metadata.appData.content)
        assertEquals("{}+$found", written.optimisticMetadata?.appData?.content)
    }

    @Test
    fun theContentIsLeftAloneWhenNothingNewWasFoundOrItWouldOverfillTheHeader() {
        val known = mapOf("chat_web0" to Uuid.random())
        val nothingNew = spec("{}", known) { _, _ -> error("not called") }
        assertSame(nothingNew, nothingNew.withSourceHashesOf(bundle(true, known)))
        val tooBig = spec("{}", emptyMap()) { _, _ -> "x".repeat(HomebaseProtocol.MaxHeaderContentBytes) }.withSourceHashesOf(bundle(true, known))
        assertEquals("{}", tooBig.metadata.appData.content)
    }
}
