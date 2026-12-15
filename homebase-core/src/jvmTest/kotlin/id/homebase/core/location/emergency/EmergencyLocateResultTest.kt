package id.homebase.core.location.emergency

import id.homebase.api.common.OdinId
import id.homebase.api.sync.database.BufferedLocationPoint
import id.homebase.core.ui.screens.location.model.HOUR_MS
import id.homebase.core.ui.screens.location.model.LocationTrackCodec
import id.homebase.core.ui.screens.location.model.LocationTrackHour
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class EmergencyLocateResultTest {

    private val phone = Uuid.parse("5e0a1111-2222-3333-4444-555566667777")
    private val tablet = Uuid.parse("6f1b1111-2222-3333-4444-555566667777")
    private val hourStart = 1_765_360_800_000L

    private fun point(t: Long, bat: Int?) = BufferedLocationPoint(
        t = t, lat = 52.3, lon = 13.4, acc = 10.0, src = "gps", fg = true, bat = bat,
    )

    /** An hour as a looker gets it: encoded by the owner's uploader, decoded from the header. */
    private fun hour(device: Uuid, start: Long, vararg points: BufferedLocationPoint): LocationTrackHour =
        assertNotNull(LocationTrackCodec.decodeHeader(LocationTrackCodec.encodeHeader(device, start, points.toList()).first))

    private fun result(vararg hours: LocationTrackHour) = EmergencyLocateResult(
        peer = OdinId("sam.dotyou.cloud"),
        displayName = "Sam",
        windowMs = 6 * HOUR_MS,
        fetchedAtMs = hourStart + 3 * HOUR_MS,
        hours = hours.toList(),
    )

    @Test
    fun lastFixIsTheNewestPointAcrossHoursAndDevicesWithItsBattery() {
        val r = result(
            hour(phone, hourStart, point(hourStart, 80), point(hourStart + 50 * 60_000, 60)),
            hour(phone, hourStart + HOUR_MS, point(hourStart + HOUR_MS, 30), point(hourStart + HOUR_MS + 46 * 60_000, 4)),
            hour(tablet, hourStart, point(hourStart + 10 * 60_000, 99)),
        )
        val last = assertNotNull(r.lastFix)
        assertEquals(hourStart + HOUR_MS + 46 * 60_000, last.t)
        assertEquals(4, last.bat)
    }

    @Test
    fun lastFixBatteryIsUnknownWhenTheNewestHourDidNotRecordIt() {
        val r = result(
            hour(phone, hourStart, point(hourStart, 80), point(hourStart + 30 * 60_000, 60)),
            hour(phone, hourStart + HOUR_MS, point(hourStart + HOUR_MS, 30), point(hourStart + HOUR_MS + 46 * 60_000, null)),
        )
        val last = assertNotNull(r.lastFix)
        assertEquals(hourStart + HOUR_MS + 46 * 60_000, last.t)
        assertNull(last.bat)
    }

    @Test
    fun lastFixIsNullWithNoPoints() {
        assertNull(result().lastFix)
    }
}
