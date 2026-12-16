package id.homebase.api.sync.database

import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.serialization.OdinSystemSerializer
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** On each platform's own SQLite (not the web, which has no test database yet), in the machine's time zone. */
class PhotoDaysWrapperTest {
    private val identity = Uuid.random()
    private val photos = Uuid.random()
    private val zone = TimeZone.currentSystemDefault()

    private fun runDbTest(body: suspend TestScope.(DatabaseManager) -> Unit) = runTest {
        val dbDispatcher = StandardTestDispatcher(testScheduler)
        val db = DatabaseManager({ SqlCapture(createInMemoryDatabase()) }, dispatcher = dbDispatcher, readDispatcher = dbDispatcher)
        try {
            body(db)
        } finally {
            db.close()
        }
    }

    @Test
    fun daysAreThePhonesLocalDaysAndOnlyActivePhotosOnTheDriveCount() = runDbTest { db ->
        // The first and last minute of local days, and both sides of this zone's clock changes, if it has them.
        val times = listOf(
            local(2024, 3, 9, 0, 0), local(2024, 3, 9, 23, 59),
            local(2024, 3, 31, 1, 30), local(2024, 3, 31, 3, 30),
            local(2024, 10, 27, 1, 30), local(2024, 10, 27, 3, 30), local(2024, 10, 27, 23, 59),
            local(1999, 12, 31, 23, 59), local(2000, 1, 1, 0, 0),
        )
        times.forEach { db.add(it) }
        db.add(local(2024, 3, 9, 12, 0), state = "deleted")
        db.add(local(2024, 3, 9, 12, 0), fileType = OTHER_TYPE)
        db.add(local(2024, 3, 9, 12, 0), drive = Uuid.random())

        val expected = times.groupingBy { it.localDay() }.eachCount().toList().sortedByDescending { it.first }.map { DayCount(it.first, it.second) }
        assertEquals(expected, db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(LIBRARY)))
    }

    @Test
    fun oneDayIsCountedOverItsLocalMidnights() = runDbTest { db ->
        val morning = local(2024, 10, 27, 0, 0)
        db.add(morning)
        db.add(local(2024, 10, 27, 23, 59))
        db.add(local(2024, 10, 26, 23, 59))
        db.add(local(2024, 10, 28, 0, 0))

        val day = assertNotNull(db.photoDays.dayOf(local(2024, 10, 27, 13, 0)))
        assertEquals(morning.localDay(), day)
        assertEquals(2, db.photoDays.photosOn(identity, photos, PhotoFilter.Shelf(LIBRARY), day), "local midnight to local midnight, however long the day")
        assertEquals(0, db.photoDays.photosOn(identity, photos, PhotoFilter.Shelf(LIBRARY), local(2024, 5, 1, 9, 0).localDay()))
    }

    @Test
    fun aWindowOfDaysHoldsExactlyThePhotosTheDayCountsPutOnThem() = runDbTest { db ->
        // The first and last minute of four local days in a row, so the UTC range's spare day has photos to leave out.
        val times = (8..11).flatMap { listOf(local(2024, 3, it, 0, 0), local(2024, 3, it, 23, 59)) }
        times.forEach { db.add(it) }
        val from = local(2024, 3, 9, 12, 0).localDay()

        val window = db.photoDays.headersOnDays(identity, photos, PhotoFilter.Shelf(LIBRARY), from, from + 1)

        assertEquals(listOf(from + 1, from + 1, from, from), window.map { it.day }, "newest first, and only the two days asked")
        val counted = db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(LIBRARY)).filter { it.day in from..from + 1 }
        assertEquals(counted.associate { it.day to it.photos }, window.groupingBy { it.day }.eachCount())
    }

    // Before 1970 SQLite guesses a zone's summer time from a stand-in year, so only the queries can be compared.
    @Test
    fun beforeEpochEveryQueryPutsAPhotoOnTheSameDay() = runDbTest { db ->
        val halfASecondBefore = -500L
        db.add(halfASecondBefore)

        val day = assertNotNull(db.photoDays.dayOf(halfASecondBefore))
        assertEquals(listOf(DayCount(day, 1)), db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(LIBRARY)))
        assertEquals(1, db.photoDays.photosOn(identity, photos, PhotoFilter.Shelf(LIBRARY), day))
        assertEquals(listOf(day), db.photoDays.headersOnDays(identity, photos, PhotoFilter.Shelf(LIBRARY), day, day).map { it.day })
    }

    @Test
    fun aPhotoDatedPastTheYear9999IsLeftOutRatherThanStoppingTheCount() = runDbTest { db ->
        val inMicroseconds = local(2024, 3, 9, 12, 0) * 1000
        db.add(local(2024, 3, 9, 12, 0))
        db.add(inMicroseconds)
        // .NET's DateTime.MaxValue, which a zone ahead of UTC turns into the year 10000.
        db.add(253_402_300_799_999)

        assertEquals(listOf(DayCount(local(2024, 3, 9, 12, 0).localDay(), 1)), db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(LIBRARY)))
        assertEquals(null, db.photoDays.dayOf(inMicroseconds))
        assertEquals(null, db.photoDays.dayOf(253_402_300_799_999))
    }

    @Test
    fun theLibraryAndTheBinEachHoldOnlyTheirOwnPhotos() = runDbTest { db ->
        val noon = local(2024, 3, 9, 12, 0)
        db.add(noon)
        db.add(noon + 60_000)
        db.add(noon + 120_000, archivalStatus = BIN)
        db.add(noon + 180_000, archivalStatus = ARCHIVED)
        val day = noon.localDay()

        assertEquals(listOf(DayCount(day, 2)), db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(LIBRARY)))
        assertEquals(listOf(DayCount(day, 1)), db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(BIN)))
        assertEquals(2, db.photoDays.photosOn(identity, photos, PhotoFilter.Shelf(LIBRARY), day))
        assertEquals(1, db.photoDays.photosOn(identity, photos, PhotoFilter.Shelf(BIN), day))
        assertEquals(2, db.photoDays.headersOnDays(identity, photos, PhotoFilter.Shelf(LIBRARY), day, day).size)
        assertEquals(1, db.photoDays.headersOnDays(identity, photos, PhotoFilter.Shelf(BIN), day, day).size)
    }

    @Test
    fun aShelfOfThreeStatusesHoldsThemAllAndReadsAsAShelfOfOneDoes() = runDbTest { db ->
        val noon = local(2024, 3, 9, 12, 0)
        db.add(noon)
        db.add(noon + 60_000, archivalStatus = BIN)
        db.add(noon + 120_000, archivalStatus = 12)
        db.add(noon + 180_000, archivalStatus = 22)
        val day = noon.localDay()
        val bin = PhotoFilter.Shelf(listOf(BIN, 12, 22))
        val capture = db.driver as SqlCapture

        assertEquals(listOf(DayCount(day, 3)), db.photoDays.dayCounts(identity, photos, bin))
        val binCounts = capture.lastPlan()
        assertEquals(3, db.photoDays.headersOnDays(identity, photos, bin, day, day).size)
        val binPage = capture.lastPlan()
        assertEquals(3, db.photoDays.photosOn(identity, photos, bin, day))
        val binDay = capture.lastPlan()
        assertEquals(3, db.photoDays.headersOnShelf(identity, photos, listOf(BIN, 12, 22)).size)
        val binAll = capture.lastPlan()
        db.photoDays.dayCounts(identity, photos, PhotoFilter.Shelf(LIBRARY))
        val libraryCounts = capture.lastPlan()
        db.photoDays.headersOnDays(identity, photos, PhotoFilter.Shelf(LIBRARY), day, day)
        val libraryPage = capture.lastPlan()

        for (plan in listOf(binCounts, binPage, binDay, binAll, libraryCounts, libraryPage)) {
            assertTrue("IdxPhotoShelf (identityId=? AND driveId=? AND archivalStatus=?" in plan, plan)
        }
    }

    @Test
    fun aGroupHoldsItsOwnPhotosOnItsStatusesByTheSameDaysOffTheGroupIndex() = runDbTest { db ->
        val folder = Uuid.random()
        val noon = local(2024, 3, 9, 12, 0)
        val lateEvening = local(2024, 3, 9, 23, 30)
        db.add(noon, archivalStatus = 10, group = folder)
        db.add(lateEvening, archivalStatus = 10, group = folder)
        db.add(noon + 60_000, archivalStatus = 12, group = folder)
        db.add(noon + 120_000, archivalStatus = 10, group = Uuid.random())
        db.add(noon + 180_000, archivalStatus = 10)
        db.add(noon, archivalStatus = 10, group = folder, fileType = OTHER_TYPE)
        val day = noon.localDay()
        val inFolder = PhotoFilter.Grouped(folder, listOf(10))
        val capture = db.driver as SqlCapture

        assertEquals(listOf(DayCount(day, 2)), db.photoDays.dayCounts(identity, photos, inFolder))
        val counts = capture.lastPlan()
        assertEquals(2, db.photoDays.photosOn(identity, photos, inFolder, day))
        val oneDay = capture.lastPlan()
        assertEquals(listOf(lateEvening, noon), db.photoDays.headersOnDays(identity, photos, inFolder, day, day).map {
            OdinSystemSerializer.deserialize<HomebaseFile>(it.jsonHeader).fileMetadata.appData.userDate
        })
        val page = capture.lastPlan()
        val groups = db.photoDays.groupCovers(identity, photos, listOf(10)).associate { it.tag to it.photos }
        val covers = capture.lastPlan()
        assertEquals(2, groups[folder])
        assertEquals(2, groups.size, "the other folder's too, and no photo outside a group")

        for (plan in listOf(counts, oneDay, page)) assertTrue("idx_chatmessage_convid_userDate (groupId=? AND fileType=?" in plan, plan)
        assertTrue("IdxPhotoShelf (identityId=? AND driveId=? AND archivalStatus=?" in covers, covers)
    }

    @Test
    fun aTaggedViewOfFourStatusesReadsAsOneOfTwoDoes() = runDbTest { db ->
        val favorite = Uuid.random()
        val noon = local(2024, 3, 9, 12, 0)
        db.add(noon, localTags = listOf(favorite))
        db.add(noon + 60_000, archivalStatus = 10, localTags = listOf(favorite))
        val day = noon.localDay()
        val capture = db.driver as SqlCapture
        suspend fun plans(statuses: List<Long>): List<String> {
            val tagged = PhotoFilter.Tagged(favorite, statuses)
            return listOf(
                db.photoDays.dayCounts(identity, photos, tagged).let { capture.lastPlan() },
                db.photoDays.photosOn(identity, photos, tagged, day).let { capture.lastPlan() },
                db.photoDays.headersOnDays(identity, photos, tagged, day, day).let { capture.lastPlan() },
                db.photoDays.taggedCovers(identity, photos, listOf(favorite), statuses).let { capture.lastPlan() },
            )
        }

        assertEquals(plans(listOf(LIBRARY, ARCHIVED)), plans(listOf(LIBRARY, 10, 20, ARCHIVED, 11, 21)))
        assertEquals(2, db.photoDays.photosOn(identity, photos, PhotoFilter.Tagged(favorite, listOf(LIBRARY, 10, 20, ARCHIVED, 11, 21)), day))
    }

    @Test
    fun aTaggedViewCountsOnlyItsTaggedPhotosOnItsShelvesByTheSameDays() = runDbTest { db ->
        val favorite = Uuid.random()
        val noon = local(2024, 3, 9, 12, 0)
        val lateEvening = local(2024, 3, 9, 23, 30)
        db.add(noon, localTags = listOf(favorite))
        db.add(lateEvening, archivalStatus = ARCHIVED, localTags = listOf(Uuid.random(), favorite))
        db.add(noon + 60_000, archivalStatus = BIN, localTags = listOf(favorite))
        db.add(noon + 120_000)
        db.add(noon + 180_000, localTags = listOf(Uuid.random()))
        db.add(noon, drive = Uuid.random(), localTags = listOf(favorite))
        val day = noon.localDay()
        val favorites = PhotoFilter.Tagged(favorite, listOf(LIBRARY, ARCHIVED))

        assertEquals(listOf(DayCount(day, 2)), db.photoDays.dayCounts(identity, photos, favorites))
        assertEquals(2, db.photoDays.photosOn(identity, photos, favorites, day))
        assertEquals(listOf(lateEvening, noon), db.photoDays.headersOnDays(identity, photos, favorites, day, day).map {
            OdinSystemSerializer.deserialize<HomebaseFile>(it.jsonHeader).fileMetadata.appData.userDate
        })
    }

    @Test
    fun eachTagsCoverCountsItsPhotosOnItsShelvesAndShowsTheNewest() = runDbTest { db ->
        val trip = Uuid.random()
        val favorite = Uuid.random()
        val untouched = Uuid.random()
        val noon = local(2024, 3, 9, 12, 0)
        db.add(noon, localTags = listOf(trip))
        val newestTrip = db.add(noon + 60_000, archivalStatus = ARCHIVED, localTags = listOf(trip, favorite))
        db.add(noon + 120_000, archivalStatus = BIN, localTags = listOf(trip))
        db.add(noon + 180_000, state = "deleted", localTags = listOf(trip))
        db.add(noon + 240_000, drive = Uuid.random(), localTags = listOf(trip))
        db.add(noon - 60_000, localTags = listOf(favorite))

        val covers = db.photoDays.taggedCovers(identity, photos, listOf(trip, favorite, untouched), listOf(LIBRARY, ARCHIVED))
            .associate { it.tag to (it.photos to OdinSystemSerializer.deserialize<HomebaseFile>(it.newestHeader).fileId) }

        assertEquals(mapOf(trip to (2 to newestTrip), favorite to (2 to newestTrip)), covers)
    }

    @Test
    fun headersAreFoundByFileIdOnAnyShelfAndTheBinListsOnlyItsOwn() = runDbTest { db ->
        val noon = local(2024, 3, 9, 12, 0)
        val kept = db.add(noon)
        val binned = db.add(noon, archivalStatus = BIN)
        db.add(noon, archivalStatus = BIN, drive = Uuid.random())
        val ids = listOf(kept, binned, Uuid.random()) + List(600) { Uuid.random() }

        val found = db.photoDays.headersOf(identity, photos, ids).map { OdinSystemSerializer.deserialize<HomebaseFile>(it).fileId }
        assertEquals(setOf(kept, binned), found.toSet(), "past one read's worth of ids, and only this drive's")
        val bin = db.photoDays.headersOnShelf(identity, photos, listOf(BIN)).map { OdinSystemSerializer.deserialize<HomebaseFile>(it).fileId }
        assertEquals(listOf(binned), bin)
    }

    @Test
    fun recentlyAddedHoldsTheLibrarysPhotosCreatedFromTheCutoffOnTheDaysTheyWereAddedNewestAddedFirst() = runDbTest { db ->
        val since = local(2024, 3, 9, 22, 0)
        val lateOnTheNinth = local(2024, 3, 9, 23, 30)
        val tenthMorning = local(2024, 3, 10, 8, 0)
        val tenthEvening = local(2024, 3, 10, 20, 0)
        val takenToday = db.add(local(2024, 3, 10, 7, 0), created = tenthMorning)
        val droppedOld = db.add(local(2019, 6, 1, 12, 0), created = tenthEvening)
        val ninth = db.add(local(2024, 3, 10, 6, 0), created = lateOnTheNinth)
        db.add(local(2024, 3, 9, 12, 0), created = since)
        db.add(local(2024, 3, 9, 12, 0), created = since - 1)
        db.add(local(2024, 3, 10, 9, 0), created = tenthMorning, archivalStatus = ARCHIVED)
        db.add(local(2024, 3, 10, 9, 0), created = tenthMorning, archivalStatus = BIN)
        db.add(local(2024, 3, 10, 9, 0), created = tenthMorning, state = "deleted")
        db.add(local(2024, 3, 10, 9, 0), created = tenthMorning, drive = Uuid.random())
        val tenth = tenthMorning.localDay()
        val added = PhotoFilter.AddedSince(since, LIBRARY)

        assertEquals(listOf(DayCount(tenth, 2), DayCount(tenth - 1, 2)), db.photoDays.dayCounts(identity, photos, added), "from the cutoff on, only the library's, by the day added")
        assertEquals(2, db.photoDays.photosOn(identity, photos, added, tenth))
        assertEquals(2, db.photoDays.photosOn(identity, photos, added, tenth - 1))
        val page = db.photoDays.headersOnDays(identity, photos, added, tenth - 1, tenth)
        assertEquals(listOf(tenth, tenth, tenth - 1, tenth - 1), page.map { it.day })
        assertEquals(listOf(droppedOld, takenToday, ninth), page.take(3).map { OdinSystemSerializer.deserialize<HomebaseFile>(it.jsonHeader).fileId }, "newest added first")
        assertEquals(listOf(DayCount(tenth, 1)), db.photoDays.dayCounts(identity, photos, PhotoFilter.AddedSince(tenthMorning + 1, LIBRARY)))
    }

    @Test
    fun recentlyAddedWalksTheCreatedIndexForCountsDaysAndPages() = runDbTest { db ->
        db.add(local(2024, 3, 9, 12, 0), created = 1)
        val added = PhotoFilter.AddedSince(0, LIBRARY)
        val capture = db.driver as SqlCapture

        db.photoDays.dayCounts(identity, photos, added)
        val counts = capture.lastPlan()
        db.photoDays.photosOn(identity, photos, added, 0)
        val oneDay = capture.lastPlan()
        db.photoDays.headersOnDays(identity, photos, added, 0, 1)
        val page = capture.lastPlan()

        val byCreated = "SEARCH DriveMainIndex USING INDEX Idx0DriveMainIndex (identityId=? AND driveId=? AND fileSystemType=? AND created>?"
        assertEquals("$byCreated) | USE TEMP B-TREE FOR GROUP BY", counts)
        assertTrue(oneDay.startsWith(byCreated), oneDay)
        assertTrue(page.startsWith(byCreated), page)
        assertTrue("TEMP B-TREE" !in page, "in created order straight off the index: $page")
    }

    private fun local(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        LocalDateTime(year, month, day, hour, minute).toInstant(zone).toEpochMilliseconds()

    private fun Long.localDay(): Int = Instant.fromEpochMilliseconds(this).toLocalDateTime(zone).date.toEpochDays().toInt()

    private suspend fun DatabaseManager.add(
        userDate: Long,
        created: Long = userDate,
        state: String = "active",
        fileType: Long = PHOTO_TYPE,
        drive: Uuid = photos,
        archivalStatus: Long = LIBRARY,
        localTags: List<Uuid> = emptyList(),
        group: Uuid? = null,
    ): Uuid {
        val processor = MainIndexMetaHelpers.HomebaseFileProcessor(this)
        val file = file(drive, userDate, created, state, fileType, archivalStatus, localTags, group)
        // As the sync writes a file: with its local tags.
        if (localTags.isEmpty()) {
            MainIndexMetaHelpers.upsertDriveMainIndex(this, processor.convertFileHeaderToDriveMainIndexRecord(identity, drive, file))
        } else {
            processor.baseUpsertEntryZapZap(identity, drive, file, cursor = null)
        }
        return file.fileId
    }

    private fun file(drive: Uuid, userDate: Long, created: Long, state: String, fileType: Long, archivalStatus: Long, localTags: List<Uuid>, group: Uuid?): HomebaseFile = OdinSystemSerializer.deserialize(
        """{
            "fileId": "${Uuid.random()}", "driveId": "$drive", "fileState": "$state", "fileSystemType": "standard",
            "serverFileIsEncrypted": false,
            "keyHeader": {"iv": [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0], "aesKey": {"bytes": [0,0,0,0,0,0,0,0,0,0,0,0,0,0,0,0]}},
            "fileMetadata": {
                "globalTransitId": "${Uuid.random()}", "created": $created, "updated": $created,
                "transitCreated": 0, "transitUpdated": 0, "isEncrypted": false,
                "senderOdinId": "test.sender", "originalAuthor": "test.sender",
                "appData": {"uniqueId": "${Uuid.random()}", "tags": null, "fileType": $fileType, "dataType": 0, "groupId": ${group?.let { "\"$it\"" }},
                    "userDate": $userDate, "content": null, "previewThumbnail": null, "archivalStatus": $archivalStatus},
                "localAppData": ${if (localTags.isEmpty()) "null" else localTags.joinToString(prefix = "{\"tags\": [", postfix = "]}") { "\"$it\"" }}, "referencedFile": null, "reactionPreview": null,
                "versionTag": "${Uuid.random()}", "payloads": [], "dataSource": null
            },
            "serverMetadata": {
                "accessControlList": {"requiredSecurityGroup": "owner", "circleIdList": null, "odinIdList": null},
                "doNotIndex": false, "allowDistribution": true, "fileSystemType": "standard", "fileByteCount": 100,
                "originalRecipientCount": 0, "transferHistory": null
            },
            "priority": 0, "fileByteCount": 100
        }""",
    )

    private companion object {
        const val PHOTO_TYPE = 7201L
        const val OTHER_TYPE = 7202L
        const val LIBRARY = 0L
        const val ARCHIVED = 1L
        const val BIN = 2L
    }
}
