package id.homebase.core.ui.screens.location.model

import id.homebase.api.sync.database.BufferedLocationPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class LocationTrackContentTest {

    private val deviceId = Uuid.parse("5e0a1111-2222-3333-4444-555566667777")
    private val hourStart = 1_765_360_800_000L

    private fun point(
        offsetMs: Long,
        lat: Double = 52.31235,
        lon: Double = 13.42346,
        acc: Double? = 12.0,
        spd: Double? = 1.4,
        hdg: Double? = 271.0,
        src: String = "gps",
        fg: Boolean = true,
        steps: Int? = null,
        bat: Int? = null,
    ) = BufferedLocationPoint(
        t = hourStart + offsetMs, lat = lat, lon = lon, acc = acc,
        spd = spd, hdg = hdg, src = src, fg = fg, steps = steps, bat = bat,
    )

    @Test
    fun hourFileUidIsDeterministicAndDeviceScoped() {
        val a = locationHourFileUid(deviceId, hourStart)
        val b = locationHourFileUid(deviceId, hourStart)
        val otherHour = locationHourFileUid(deviceId, hourStart + HOUR_MS)
        val otherDevice = locationHourFileUid(Uuid.random(), hourStart)
        assertEquals(a, b)
        assertTrue(a != otherHour)
        assertTrue(a != otherDevice)
    }

    @Test
    fun deviceFileUidIsDeterministicAndDeviceScoped() {
        assertEquals(locationDeviceFileUid(deviceId), locationDeviceFileUid(deviceId))
        assertTrue(locationDeviceFileUid(deviceId) != locationDeviceFileUid(Uuid.random()))
        // Device profile uid never collides with the device's hour files.
        assertTrue(locationDeviceFileUid(deviceId) != locationHourFileUid(deviceId, hourStart))
    }

    @Test
    fun deviceProfileRoundTrip() {
        val profile = LocationDeviceProfile(
            deviceId = deviceId.toString(),
            name = "Pixel 9 Pro",
            platform = "android",
        )
        val decoded = assertNotNull(
            LocationDeviceProfile.decode(
                id.homebase.api.serialization.OdinSystemSerializer.serialize(profile)
            )
        )
        assertEquals(profile, decoded)
        assertEquals(null, LocationDeviceProfile.decode("not json"))
    }

    @Test
    fun hourBucketing() {
        assertEquals(hourStart, hourStartMs(hourStart))
        assertEquals(hourStart, hourStartMs(hourStart + HOUR_MS - 1))
        assertEquals(hourStart + HOUR_MS, hourStartMs(hourStart + HOUR_MS))
    }

    @Test
    fun headerRoundTripPreservesPointsWithinQuantization() {
        val points = listOf(
            point(0),
            point(22_000, lat = 52.31301, lon = 13.42410, acc = 8.0, spd = 1.3, hdg = 268.0),
            point(841_000, lat = 52.31999, lon = 13.43102, acc = 25.0, spd = null, hdg = null, src = "slc", fg = false),
        )
        val (json, stored) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        assertEquals(points.size, stored.size)

        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertEquals(deviceId, decoded.deviceId)
        assertEquals(hourStart, decoded.hourStartMs)
        assertEquals(points.size, decoded.fullCount)
        assertTrue(!decoded.hasOverflowPayload)
        assertEquals(points.size, decoded.points.size)

        for ((orig, round) in points.zip(decoded.points)) {
            assertEquals(orig.t / 1000, round.t / 1000)        // second resolution
            assertEquals(orig.lat, round.lat, 1e-5)            // 1e-5 deg quantization
            assertEquals(orig.lon, round.lon, 1e-5)
            assertEquals(orig.src, round.src)
            assertEquals(orig.fg, round.fg)
            if (orig.spd == null) assertEquals(null, round.spd)
            else assertEquals(orig.spd!!, round.spd!!, 0.05)   // 0.1 m/s quantization
        }
    }

    @Test
    fun headerThinsToFitBudgetAndKeepsEndpoints() {
        // 1200 points ≈ a 3s-cadence hour — far beyond the header budget.
        val points = (0 until 1200).map { i ->
            point(i * 3_000L, lat = 52.0 + i * 1e-4, lon = 13.0 + i * 1e-4)
        }
        val (json, stored) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)

        assertTrue(json.encodeToByteArray().size <= LOCATION_HEADER_PLAINTEXT_BUDGET)
        assertTrue(stored.size < points.size)
        assertTrue(stored.size > 50, "thinning should keep a useful trace, got ${stored.size}")
        assertEquals(points.first().t, stored.first().t)
        assertEquals(points.last().t, stored.last().t)

        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertTrue(decoded.hasOverflowPayload)
        assertEquals(points.size, decoded.fullCount)
        assertEquals(stored.size, decoded.points.size)
    }

    @Test
    fun payloadRoundTripIsLossless() {
        val points = listOf(
            BufferedLocationPoint(
                t = hourStart + 1234, lat = 52.312345678, lon = 13.423456789,
                acc = 12.5, alt = 38.2, altAcc = 4.0, spd = 1.44, hdg = 271.3,
                src = "fused", fg = true,
            ),
            BufferedLocationPoint(
                t = hourStart + 60_000, lat = -33.9, lon = 151.2,
                acc = null, src = "net", fg = false,
            ),
        )
        val json = LocationTrackCodec.encodePayload(deviceId, hourStart, points)
        val decoded = assertNotNull(LocationTrackCodec.decodePayload(json))
        assertEquals(points, decoded.points)
        assertEquals(deviceId, decoded.deviceId)
        assertEquals(hourStart, decoded.hourStartMs)
    }

    @Test
    fun thinUniformKeepsOrderAndEndpoints() {
        val points = (0 until 100).map { point(it * 1000L) }
        val thinned = LocationTrackCodec.thinUniform(points, 10)
        assertEquals(10, thinned.size)
        assertEquals(points.first(), thinned.first())
        assertEquals(points.last(), thinned.last())
        assertEquals(thinned, thinned.sortedBy { it.t })
    }

    @Test
    fun headerCarriesStepsAndFirstPointBattery() {
        val points = listOf(
            point(0, steps = null, bat = 88),       // first → battery source
            point(20_000, lat = 52.31301, steps = 23, bat = 70),
        )
        val (json, stored) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        assertEquals(2, stored.size)
        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertEquals(88, decoded.battery)               // first point's battery
        assertNull(decoded.points[0].steps)
        assertEquals(23, decoded.points[1].steps)
    }

    @Test
    fun payloadCarriesStepsLossless() {
        val points = listOf(
            point(0, steps = null),
            point(60_000, lat = 52.4, steps = 117),
        )
        val json = LocationTrackCodec.encodePayload(deviceId, hourStart, points)
        val decoded = assertNotNull(LocationTrackCodec.decodePayload(json))
        assertNull(decoded.points[0].steps)
        assertEquals(117, decoded.points[1].steps)
    }

    @Test
    fun decodesLegacyHeaderWithoutStepsOrBattery() {
        // A header written before steps/bat existed: 7-element points, no "bat".
        val legacy = """
            {"v":1,"deviceId":"$deviceId","hourStart":$hourStart,"count":1,"t0":${hourStart / 1000},
             "bbox":[5231235,1342346,5231235,1342346],
             "pts":[[0,5231235,1342346,12,14,271,1]]}
        """.trimIndent().replace("\n", "")
        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(legacy))
        assertNull(decoded.battery)
        assertNull(decoded.batteryLast)
        assertEquals(1, decoded.points.size)
        assertNull(decoded.points[0].bat)
        assertNull(decoded.points[0].steps)
        assertEquals("gps", decoded.points[0].src)
    }

    @Test
    fun headerCarriesLastPointBatteryOntoItsPoint() {
        val points = listOf(
            point(0, bat = 88),
            point(20_000, lat = 52.31301, bat = 70),
            point(40_000, lat = 52.31401, bat = 4),
        )
        val (json, _) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        assertTrue("\"batLast\":4" in json, json)

        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertEquals(88, decoded.battery)
        assertEquals(4, decoded.batteryLast)
        assertEquals(listOf(88, null, 4), decoded.points.map { it.bat })
    }

    @Test
    fun headerOmitsBatLastWhenTheLastPointHasNoBattery() {
        val points = listOf(point(0, bat = 88), point(20_000, lat = 52.31301, bat = null))
        val (json, _) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        assertTrue("batLast" !in json, json)

        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertNull(decoded.batteryLast)
        assertEquals(listOf(88, null), decoded.points.map { it.bat })
    }

    @Test
    fun singlePointHourCarriesItsBattery() {
        val (json, _) = LocationTrackCodec.encodeHeader(deviceId, hourStart, listOf(point(0, bat = 31)))
        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertEquals(31, decoded.battery)
        assertEquals(31, decoded.batteryLast)
        assertEquals(31, decoded.points.single().bat)
    }

    @Test
    fun decodesOlderHeaderWithBatButNoBatLast() {
        // Written before batLast: the last point's battery stays unknown, never borrowed from the first.
        val older = """
            {"v":1,"deviceId":"$deviceId","hourStart":$hourStart,"count":2,"t0":$hourStart,"bat":88,
             "bbox":[5231235,1342346,5231301,1342346],
             "pts":[[0,5231235,1342346,12,14,271,1,null],[20,5231301,1342346,12,14,271,1,23]]}
        """.trimIndent().replace("\n", "")
        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(older))
        assertEquals(88, decoded.battery)
        assertNull(decoded.batteryLast)
        assertEquals(listOf(88, null), decoded.points.map { it.bat })
    }

    @Test
    fun thinnedHeaderKeepsBothEndpointBatteries() {
        val points = (0 until 1200).map { i ->
            point(i * 3_000L, lat = 52.0 + i * 1e-4, lon = 13.0 + i * 1e-4, bat = 90 - i / 20)
        }
        val (json, stored) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        assertTrue(stored.size < points.size)
        assertTrue(json.encodeToByteArray().size <= LOCATION_HEADER_PLAINTEXT_BUDGET)

        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertEquals(points.first().bat, decoded.points.first().bat)
        assertEquals(points.last().bat, decoded.points.last().bat)
    }

    @Test
    fun payloadUpgradeKeepsTheHeaderBatteries() {
        val points = listOf(point(0), point(20_000, lat = 52.31301), point(40_000, lat = 52.31401))
        val payload = assertNotNull(
            LocationTrackCodec.decodePayload(LocationTrackCodec.encodePayload(deviceId, hourStart, points))
        )
        val upgraded = payload.withBattery(first = 88, last = 4)
        assertEquals(88, upgraded.battery)
        assertEquals(4, upgraded.batteryLast)
        assertEquals(listOf(88, null, 4), upgraded.points.map { it.bat })
    }

    private fun thinnedHour(points: List<BufferedLocationPoint>): LocationTrackHour {
        val (json, stored) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        assertTrue(stored.size < points.size)
        return assertNotNull(LocationTrackCodec.decodeHeader(json))
    }

    private fun payloadHour(points: List<BufferedLocationPoint>) = assertNotNull(
        LocationTrackCodec.decodePayload(LocationTrackCodec.encodePayload(deviceId, hourStart, points))
    )

    private val busyHour = (0 until 1200).map { i ->
        point(i * 3_000L + 450, lat = 52.0 + i * 1e-4, lon = 13.0 + i * 1e-4, bat = 90 - i / 20)
    }

    @Test
    fun payloadUpgradeCarriesTheHeaderBatteriesToTheSameEndPoints() {
        val upgraded = payloadHour(busyHour).withBatteryOf(thinnedHour(busyHour))
        assertEquals(busyHour.first().bat, upgraded.points.first().bat)
        assertEquals(busyHour.last().bat, assertNotNull(upgraded.lastPoint).bat)
        assertNull(upgraded.points[1].bat)
    }

    @Test
    fun payloadUpgradeDropsBatLastWhenThePayloadEndsLater() {
        // The owner's uploader rewrote the hour between the header and payload fetches.
        val later = busyHour + point(1200 * 3_000L + 450, lat = 52.2, bat = 3)
        val upgraded = payloadHour(later.map { it.copy(bat = null) }).withBatteryOf(thinnedHour(busyHour))
        assertEquals(busyHour.first().bat, upgraded.points.first().bat)
        assertNull(assertNotNull(upgraded.lastPoint).bat)
    }

    @Test
    fun lastPointIsTheOneCarryingBatLastWhenTheLastTwoShareASecond() {
        val points = listOf(point(0, bat = 50), point(61_100, bat = 13), point(61_950, lat = 52.4, bat = 12))
        val (json, _) = LocationTrackCodec.encodeHeader(deviceId, hourStart, points)
        val decoded = assertNotNull(LocationTrackCodec.decodeHeader(json))
        assertEquals(decoded.points[1].t, decoded.points[2].t)
        assertEquals(12, assertNotNull(decoded.lastPoint).bat)
    }

    @Test
    fun payloadUpgradeDropsBatLastWhenAPointWasAppendedWithinTheSameSecond() {
        val appended = busyHour + point(busyHour.last().t - hourStart + 500, lat = 52.2)
        val upgraded = payloadHour(appended.map { it.copy(bat = null) }).withBatteryOf(thinnedHour(busyHour))
        assertNull(assertNotNull(upgraded.lastPoint).bat)
    }

    @Test
    fun payloadUpgradeDropsBatLastWhenTheSameCountEndsOnAnotherPoint() {
        // Same count as the header's hour, but the last fix is a different one.
        val rewritten = busyHour.dropLast(1) + point(busyHour.last().t - hourStart + 1_500, lat = 52.2)
        val upgraded = payloadHour(rewritten.map { it.copy(bat = null) }).withBatteryOf(thinnedHour(busyHour))
        assertEquals(busyHour.size, upgraded.points.size)
        assertNull(assertNotNull(upgraded.lastPoint).bat)
    }
}
