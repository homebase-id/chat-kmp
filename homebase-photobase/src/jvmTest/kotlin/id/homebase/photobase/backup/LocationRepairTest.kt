package id.homebase.photobase.backup

import id.homebase.api.client.NetworkException
import id.homebase.api.client.ServerException
import id.homebase.api.client.UnauthorizedException
import id.homebase.api.client.drives.FileState
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.upload.UpdateFileByFileIdRequest
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.file.FileRanges
import id.homebase.api.media.MediaLocation
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.photobase.gallery.galleryTestFile
import id.homebase.photobase.gallery.newVersion
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid
import java.io.IOException

class LocationRepairTest {
    private val db: DatabaseManager = testDatabase()
    private val ledger = BackupLedger(db.deviceBackup) { 1_000 }
    private val source = FakeSource()
    private val headers = mutableMapOf<Uuid, HomebaseFile>()
    private val onPhone = mutableMapOf<String, MediaLocation?>()
    private val unopenable = mutableSetOf<String>()
    private val sent = mutableListOf<UpdateFileByFileIdRequest>()
    private var serverDown = false
    private var signedOut = false
    private val serverFails = mutableSetOf<Uuid>()
    private var exportBroken = false
    private var syncs = 0

    private val repair = LocationRepair(
        ledger = ledger,
        source = object : DeviceChangeSource by source {
            override suspend fun export(assetId: String, mediaType: BackupMediaType): ExportedAsset {
                if (exportBroken) throw SecurityException("MediaStore refused")
                return source.export(assetId, mediaType)
            }
        },
        fileOps = NoFileOps,
        header = { uniqueId ->
            if (serverDown) throw NetworkException(IOException("offline"))
            if (signedOut) throw UnauthorizedException()
            if (uniqueId in serverFails) throw ServerException(500, null, null)
            headers[uniqueId]
        },
        update = { sent += it },
        sync = { syncs++ },
        location = { path, _ ->
            if (path in unopenable) throw IOException("can't open")
            onPhone[path]
        },
    )

    private suspend fun repairAll(limitedAccess: Boolean = false) = repair.repair(limitedAccess)

    @AfterTest
    fun close() = db.close()

    /** A photo sent while its location was withheld, with [content] as its header holds it. */
    private suspend fun sentWithoutLocation(
        id: String,
        content: String = """{"v":2,"cameraMake":"Pixel"}""",
        done: Boolean = true,
        mediaType: BackupMediaType = BackupMediaType.Image,
    ): Uuid {
        val uniqueId = Uuid.random()
        ledger.apply(DeviceChanges(listOf(asset(id, mediaType = mediaType)), emptyList(), emptyMap(), currentIds = null), null)
        ledger.markHashed(id, "ff", uniqueId, 10)
        ledger.markLocationWithheld(uniqueId)
        if (done) ledger.markDone(id)
        headers[uniqueId] = galleryTestFile(1_000).let {
            it.copy(fileMetadata = it.fileMetadata.copy(appData = it.fileMetadata.appData.copy(uniqueId = uniqueId, content = content)))
        }.newVersion()
        return uniqueId
    }

    private suspend fun UpdateFileByFileIdRequest.content() =
        Json.parseToJsonElement(keyHeader!!.decrypt(Base64.decode(metadata.appData.content!!)).decodeToString()).jsonObject

    private suspend fun marked() = ledger.locationsWithheld(100).map { it.deviceAssetId }

    @Test
    fun aSentPhotoGetsItsLocationFromThePhoneInItsHeaderAlone() = runTest {
        val uniqueId = sentWithoutLocation("a")
        onPhone["a"] = MediaLocation(55.67, 12.56, 14.0)

        repairAll()

        val request = sent.single()
        assertEquals(headers.getValue(uniqueId).fileId, request.fileId)
        assertEquals(headers.getValue(uniqueId).fileMetadata.versionTag, request.metadata.versionTag)
        val content = request.content()
        assertEquals("55.67", content["latitude"]?.jsonPrimitive?.content)
        assertEquals("12.56", content["longitude"]?.jsonPrimitive?.content)
        assertEquals("14.0", content["altitude"]?.jsonPrimitive?.content)
        assertEquals("Pixel", content["cameraMake"]?.jsonPrimitive?.content)
        assertNull(content["placeByHand"])
        assertTrue(request.instructions.manifest.payloadDescriptors.isNullOrEmpty(), "nothing uploaded again")
        assertTrue(marked().isEmpty())
        assertEquals(1, syncs)
    }

    @Test
    fun aPhotoStillBeingSentWaitsForItsSend() = runTest {
        sentWithoutLocation("a", done = false)
        onPhone["a"] = MediaLocation(1.0, 2.0)

        repairAll()
        assertTrue(sent.isEmpty())

        ledger.markDone("a")
        repairAll()
        assertEquals(1, sent.size)
        assertTrue(marked().isEmpty())
    }

    @Test
    fun aPhotoWithNoLocationOrNoReadableMetadataOnThePhoneIsSettled() = runTest {
        sentWithoutLocation("nowhere")
        onPhone["nowhere"] = null

        repairAll()

        assertTrue(sent.isEmpty())
        assertTrue(marked().isEmpty())
        assertEquals(0, syncs)
    }

    @Test
    fun aPhotoGoneFromThePhoneStaysWithoutALocation() = runTest {
        sentWithoutLocation("gone")
        onPhone["gone"] = MediaLocation(1.0, 2.0)
        ledger.apply(DeviceChanges(emptyList(), deletedIds = listOf("gone"), emptyMap(), currentIds = null), null)

        repairAll()
        ledger.markDone("gone")
        repairAll()

        assertTrue(sent.isEmpty(), "the mark went with the photo")
    }

    @Test
    fun aPhotoThatFailedToSendLosesItsMark() = runTest {
        sentWithoutLocation("a", done = false)
        onPhone["a"] = MediaLocation(1.0, 2.0)
        ledger.markCrashedPreparing("a")

        repairAll()
        ledger.markDone("a")
        repairAll()

        assertTrue(sent.isEmpty())
    }

    @Test
    fun marksOfPhotosStillBeingSentDontTakeTheRunsReads() = runTest {
        repeat(150) {
            sentWithoutLocation("sending$it", done = false)
            onPhone["sending$it"] = MediaLocation(1.0, 2.0)
        }
        val uniqueId = sentWithoutLocation("done")
        onPhone["done"] = MediaLocation(1.0, 2.0)

        repairAll()

        assertEquals(headers.getValue(uniqueId).fileId, sent.single().fileId)
    }

    @Test
    fun aLocationAlreadyThereOrSetByHandStays() = runTest {
        sentWithoutLocation("sentAfterTheGrant", content = """{"v":2,"latitude":3.0,"longitude":4.0}""")
        sentWithoutLocation("movedByHand", content = """{"v":2,"placeByHand":true}""")
        onPhone["sentAfterTheGrant"] = MediaLocation(1.0, 2.0)
        onPhone["movedByHand"] = MediaLocation(1.0, 2.0)

        repairAll()

        assertTrue(sent.isEmpty())
        assertTrue(marked().isEmpty())
    }

    @Test
    fun aFileDeletedFromTheDriveIsLeftAlone() = runTest {
        val uniqueId = sentWithoutLocation("a")
        headers[uniqueId] = headers.getValue(uniqueId).copy(fileState = FileState.Deleted)
        onPhone["a"] = MediaLocation(1.0, 2.0)

        repairAll()

        assertTrue(sent.isEmpty())
        assertTrue(marked().isEmpty())
    }

    @Test
    fun anOutageOrAPhotoOnlyInTheCloudKeepsItForALaterRun() = runTest {
        sentWithoutLocation("a")
        sentWithoutLocation("cloud")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        onPhone["cloud"] = MediaLocation(1.0, 2.0)
        source.onlyInCloud += "cloud"
        serverDown = true

        withContext(NoCloudDownloads) { repairAll() }
        assertEquals(setOf("a", "cloud"), marked().toSet())

        serverDown = false
        withContext(NoCloudDownloads) { repairAll() }
        assertEquals(listOf("cloud"), marked())

        repairAll()
        assertTrue(marked().isEmpty())
        assertEquals(2, sent.size)
    }

    @Test
    fun photosPutOffInOneRunGoLastInTheNext() = runTest {
        repeat(100) {
            headers.remove(sentWithoutLocation("noHeader$it"))
            onPhone["noHeader$it"] = MediaLocation(1.0, 2.0)
        }
        sentWithoutLocation("found")
        onPhone["found"] = MediaLocation(1.0, 2.0)

        repairAll()
        assertTrue(sent.isEmpty())

        repairAll()
        assertEquals(1, sent.size)
        assertEquals(100, marked().size)
    }

    @Test
    fun aHeaderThatCouldntBeFoundKeepsItsMark() = runTest {
        val uniqueId = sentWithoutLocation("a")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        val header = headers.remove(uniqueId)!!

        repairAll()
        assertEquals(listOf("a"), marked())

        headers[uniqueId] = header
        repairAll()
        assertEquals(1, sent.size)
    }

    @Test
    fun runsWhileSignedOutChargeNoPhotoATry() = runTest {
        sentWithoutLocation("a")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        signedOut = true

        repeat(6) { repairAll() }
        assertEquals(listOf("a"), marked())

        signedOut = false
        repairAll()
        assertEquals(1, sent.size)
    }

    @Test
    fun aFileTheServerKeepsFailingOnDoesntHoldUpTheRest() = runTest {
        serverFails += sentWithoutLocation("bad")
        sentWithoutLocation("good")
        onPhone["bad"] = MediaLocation(1.0, 2.0)
        onPhone["good"] = MediaLocation(1.0, 2.0)

        repeat(6) { repairAll() }

        assertEquals(1, sent.size)
        assertEquals(listOf("bad"), marked())
    }

    @Test
    fun photosThePhoneCantReadAreNotDropped() = runTest {
        sentWithoutLocation("a")
        sentWithoutLocation("b")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        onPhone["b"] = MediaLocation(1.0, 2.0)
        unopenable += listOf("a", "b")

        repeat(6) { repairAll() }
        assertEquals(setOf("a", "b"), marked().toSet())

        unopenable.clear()
        repairAll()
        assertEquals(2, sent.size)
    }

    @Test
    fun aMarkMissedFiveTimesIsDropped() = runTest {
        val uniqueId = sentWithoutLocation("a")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        val header = headers.remove(uniqueId)!!

        repeat(5) { repairAll() }
        headers[uniqueId] = header
        repairAll()

        assertTrue(sent.isEmpty())
        assertTrue(marked().isEmpty())
    }

    @Test
    fun aPhotoChangedAndSentAgainLeavesTheOldFileAlone() = runTest {
        val uniqueId = sentWithoutLocation("a")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        ledger.markHashed("a", "ee", Uuid.random(), 10)
        ledger.markDone("a")

        repairAll()
        ledger.markHashed("a", "ff", uniqueId, 10)
        ledger.markDone("a")
        repairAll()

        assertTrue(sent.isEmpty(), "the old file's mark was dropped")
    }

    @Test
    fun aRepairReadsAtMostAHundredPhotosAndLeavesTheRestForTheNext() = runTest {
        repeat(101) { sentWithoutLocation("p$it") }
        repeat(101) { onPhone["p$it"] = MediaLocation(1.0, 2.0) }

        repairAll()
        assertEquals(100, sent.size)
        assertEquals(1, ledger.locationsWithheld(1_000).size)
        assertEquals(1, syncs)

        repairAll()
        assertEquals(101, sent.size)
        assertTrue(ledger.locationsWithheld(1_000).isEmpty())
    }

    @Test
    fun underLimitedAccessAPhotoOutsideTheSelectionKeepsItsMarkWithoutCostingATry() = runTest {
        sentWithoutLocation("selected")
        sentWithoutLocation("selectedLater")
        sentWithoutLocation("unselected")
        listOf("selected", "selectedLater", "unselected").forEach { onPhone[it] = MediaLocation(1.0, 2.0) }
        source.unavailable += listOf("selectedLater", "unselected")

        repeat(6) { repairAll(limitedAccess = true) }
        assertEquals(1, sent.size)
        assertEquals(setOf("selectedLater", "unselected"), marked().toSet())

        source.unavailable -= "selectedLater"
        repairAll(limitedAccess = true)
        assertEquals(2, sent.size)
        assertEquals(listOf("unselected"), marked())

        repairAll(limitedAccess = false)
        assertEquals(2, sent.size)
        assertTrue(marked().isEmpty())
    }

    @Test
    fun underLimitedAccessAPhotoListedAsDeletedKeepsItsMark() = runTest {
        val uniqueId = sentWithoutLocation("unselected")
        onPhone["unselected"] = MediaLocation(1.0, 2.0)
        ledger.apply(DeviceChanges(emptyList(), deletedIds = listOf("unselected"), emptyMap(), currentIds = null), null)

        repairAll(limitedAccess = true)
        ledger.markHashed("unselected", "ff", uniqueId, 10)
        ledger.markDone("unselected")
        repairAll(limitedAccess = true)

        assertEquals(1, sent.size)
    }

    @Test
    fun photosThePhoneWontExportAreNotDropped() = runTest {
        sentWithoutLocation("a")
        sentWithoutLocation("b")
        onPhone["a"] = MediaLocation(1.0, 2.0)
        onPhone["b"] = MediaLocation(1.0, 2.0)
        exportBroken = true

        repeat(6) { repairAll() }
        exportBroken = false
        repairAll()

        assertEquals(2, sent.size)
    }

    @Test
    fun aFileThatCantBeOpenedOrFailsAfterOpeningKeepsItsMark() = runTest {
        sentWithoutLocation("photo")
        sentWithoutLocation("lockedVideo", mediaType = BackupMediaType.Video)
        sentWithoutLocation("video", mediaType = BackupMediaType.Video)
        val unreadable = object : FileOperationsProvider by NoFileOps {
            override suspend fun readFileBytes(path: String): ByteArray = throw IOException("can't read $path")
            override suspend fun openRanges(path: String): FileRanges {
                if (path == "lockedVideo") throw IOException("locked")
                return object : FileRanges {
                    override suspend fun read(offset: Long, length: Int): ByteArray = throw IOException("read failed")
                    override suspend fun size() = 1_000L
                }
            }
        }
        val reading = LocationRepair(ledger, source, unreadable, header = { headers[it] }, update = { sent += it }, sync = {})

        reading.repair(limitedAccess = false)
        assertEquals(setOf("photo", "lockedVideo", "video"), marked().toSet())
        reading.repair(limitedAccess = false)

        assertTrue(sent.isEmpty())
        assertEquals(setOf("photo", "lockedVideo", "video"), marked().toSet())
    }

    @Test
    fun aCopyStillBackedUpGivesTheLocationWhenAnotherIsDeleted() = runTest {
        val uniqueId = sentWithoutLocation("deletedCopy")
        ledger.apply(DeviceChanges(listOf(asset("keptCopy")), emptyList(), emptyMap(), currentIds = null), null)
        ledger.markHashed("keptCopy", "ff", uniqueId, 10)
        ledger.markDone("keptCopy")
        ledger.apply(DeviceChanges(emptyList(), deletedIds = listOf("deletedCopy"), emptyMap(), currentIds = null), null)
        onPhone["keptCopy"] = MediaLocation(1.0, 2.0)

        repairAll()

        assertEquals(headers.getValue(uniqueId).fileId, sent.single().fileId)
    }

    @Test
    fun forgettingTheBackupForgetsTheMarks() = runTest {
        sentWithoutLocation("a")

        ledger.clear()

        assertTrue(marked().isEmpty())
    }

    @Test
    fun theRestoredLocationGoesInOnlyWhereThereIsNoneAndKeepsEveryOtherField() {
        val at = MediaLocation(1.0, 2.0)
        val cases: List<Pair<String?, Map<String, String?>?>> = listOf(
            """{"v":2,"later":"kept"}""" to mapOf("v" to "2", "later" to "kept", "latitude" to "1.0", "longitude" to "2.0", "altitude" to null),
            """{"cameraMake":"Pixel"}""" to mapOf("v" to "1", "cameraMake" to "Pixel", "latitude" to "1.0"),
            null to mapOf("v" to "1", "latitude" to "1.0"),
            """{"v":2,"latitude":null}""" to mapOf("latitude" to "1.0"),
            """{"v":2,"latitude":3.0}""" to mapOf("latitude" to "1.0", "longitude" to "2.0"),
            """{"latitude":0.0,"longitude":0.0}""" to null,
            """{"v":2,"placeByHand":true}""" to null,
            "not json" to null,
            "[1]" to null,
        )
        for ((stored, expected) in cases) {
            val restored = withRestoredLocation(stored, at)
            if (expected == null) {
                assertNull(restored, "$stored")
                continue
            }
            val content = Json.parseToJsonElement(restored!!).jsonObject
            for ((field, value) in expected) assertEquals(value, content[field]?.jsonPrimitive?.content, "$field of $stored")
        }
    }
}
