package id.homebase.upload

import id.homebase.api.crypto.Blake3Hasher
import id.homebase.api.crypto.PhotoUniqueId
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.JvmFileOperationsProvider
import id.homebase.api.image.MediaQuality
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class UserUploadBuilderSourceHashTest {
    private val fileOps = JvmFileOperationsProvider()
    private val photo = javaClass.getResourceAsStream("/android_ultrahdr.jpg")!!.readBytes()

    private fun photosId(bytes: ByteArray) = PhotoUniqueId.fromContentDigests(listOf(Blake3Hasher().apply { update(bytes) }.digest()))

    private suspend fun temp(bytes: ByteArray, suffix: String) = fileOps.writeBytesToTempFile(bytes, "source_hash_", suffix)

    private suspend fun build(sources: List<UploadSource>, options: UploadOptions) =
        UserUploadBuilder.build(sources, options, fileOps, canReadVideo = { it.startsWith("video/") }) { "chat_web$it" }

    @Test
    fun aPhotosHashIsItsPhotosIdTakenFromThePickedBytesAtEveryQuality() = runTest {
        val path = temp(photo, ".jpg")
        for (quality in MediaQuality.entries) {
            for (metadata in MetadataPolicy.entries) {
                val bundle = build(listOf(UploadSource(path, "image/jpeg")), UploadOptions(quality, metadata, sourceHashes = true))
                assertEquals(mapOf("chat_web0" to photosId(photo)), bundle.sourceHashes, "$quality $metadata")
            }
        }
        val standard = build(listOf(UploadSource(path, "image/jpeg")), UploadOptions(MediaQuality.STANDARD, MetadataPolicy.STRIP, sourceHashes = true))
        assertNotEquals(path, standard.payloads.single().filePath, "the hash isn't of the re-encode sent")
    }

    @Test
    fun aVideoIsHashedButAStickerAudioOrFileIsNot() = runTest {
        val video = ByteArray(200_000) { (it % 253).toByte() }
        val bundle = build(
            listOf(
                UploadSource(temp(video, ".mp4"), "video/mp4"),
                UploadSource(temp(photo, ".jpg"), "image/jpeg", sticker = true),
                UploadSource(temp(ByteArray(64) { 1 }, ".m4a"), "audio/mp4"),
                UploadSource(temp(ByteArray(64) { 2 }, ".zip"), "application/zip"),
            ),
            UploadOptions(metadata = MetadataPolicy.STRIP, sourceHashes = true),
        )
        assertEquals(mapOf("chat_web0" to photosId(video)), bundle.sourceHashes)
    }

    @Test
    fun anIosLibraryVideoIsLeftToTheEncryptionStepButALibraryPhotoIsHashed() = runTest {
        val video = temp(ByteArray(200_000) { (it % 251).toByte() }, ".mov")
        val image = temp(photo, ".jpg")
        val library = object : FileOperationsProvider by fileOps {
            override fun isPhotoLibraryAsset(path: String) = path == video || path == image
        }
        val bundle = UserUploadBuilder.build(
            listOf(UploadSource(video, "video/quicktime", libraryKind = LibraryKind.VIDEO), UploadSource(image, "image/jpeg")),
            UploadOptions(metadata = MetadataPolicy.STRIP, sourceHashes = true),
            library,
            canReadVideo = { true },
        ) { "chat_web$it" }
        assertEquals(mapOf("chat_web1" to photosId(photo)), bundle.sourceHashes)
        assertTrue(bundle.payloads.single { it.key == "chat_web0" }.sourceHashWhenResolved)
        assertFalse(bundle.payloads.single { it.key == "chat_web1" }.sourceHashWhenResolved)
    }

    @Test
    fun onlyAnAppThatAsksHasALibraryVideoHashedWhenResolved() = runTest {
        val video = temp(ByteArray(200_000) { (it % 251).toByte() }, ".mov")
        val library = object : FileOperationsProvider by fileOps {
            override fun isPhotoLibraryAsset(path: String) = path == video
        }
        val bundle = UserUploadBuilder.build(
            listOf(UploadSource(video, "video/quicktime", libraryKind = LibraryKind.VIDEO)),
            UploadOptions(metadata = MetadataPolicy.STRIP),
            library,
            canReadVideo = { true },
        ) { "chat_web$it" }
        assertFalse(bundle.payloads.single().sourceHashWhenResolved)
    }

    @Test
    fun readingAheadGivesTheHashesABuildWouldWithoutBuilding() = runTest {
        val video = ByteArray(200_000) { (it % 247).toByte() }
        val sources = listOf(
            UploadSource(temp(photo, ".jpg"), "image/jpeg"),
            UploadSource(temp(ByteArray(64) { 2 }, ".zip"), "application/zip"),
            UploadSource(temp(video, ".mp4"), "video/mp4"),
        )
        val ahead = UserUploadBuilder.sourceHashes(sources, UploadOptions(metadata = MetadataPolicy.STRIP), fileOps, canReadVideo = { it.startsWith("video/") })
        assertEquals(listOf(photosId(photo), null, photosId(video)), ahead)
        assertEquals(mapOf("chat_web0" to ahead[0], "chat_web2" to ahead[2]), build(sources, UploadOptions(metadata = MetadataPolicy.STRIP, sourceHashes = true)).sourceHashes)
    }

    @Test
    fun aHashReadAheadIsUsedAsGiven() = runTest {
        val given = PhotoUniqueId.fromContentDigests(listOf(ByteArray(32) { 7 }))
        val bundle = build(listOf(UploadSource(temp(photo, ".jpg"), "image/jpeg", sourceHash = given)), UploadOptions(metadata = MetadataPolicy.STRIP, sourceHashes = true))
        assertEquals(mapOf("chat_web0" to given), bundle.sourceHashes)
    }

    @Test
    fun aGivenSourceHashIsUsedInsteadOfTheFilesButOnlyWhereOneWouldBeTaken() = runTest {
        val (photoId, videoId, stickerId) = List(3) { kotlin.uuid.Uuid.random() }
        val bundle = build(
            listOf(
                UploadSource(temp(photo, ".jpg"), "image/jpeg", sourceHash = photoId),
                UploadSource(temp(ByteArray(200_000) { (it % 247).toByte() }, ".mp4"), "video/mp4", sourceHash = videoId),
                UploadSource(temp(photo, ".jpg"), "image/jpeg", sticker = true, sourceHash = stickerId),
            ),
            UploadOptions(MediaQuality.HD, MetadataPolicy.STRIP, sourceHashes = true),
        )
        assertEquals(mapOf("chat_web0" to photoId, "chat_web1" to videoId), bundle.sourceHashes)
    }

    @Test
    fun anAppThatDoesntAskGetsNone() = runTest {
        val bundle = build(listOf(UploadSource(temp(photo, ".jpg"), "image/jpeg")), UploadOptions(metadata = MetadataPolicy.STRIP))
        assertTrue(bundle.sourceHashes.isEmpty())
    }
}
