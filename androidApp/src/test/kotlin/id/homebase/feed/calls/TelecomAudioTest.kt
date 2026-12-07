package id.homebase.feed.calls

import android.app.Application
import android.os.ParcelUuid
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import id.homebase.chat.services.calling.AudioRoute
import java.util.UUID
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TelecomAudioTest {
    private val reports = mutableListOf<AudioRoute>()
    private val audio = TelecomAudio { reports += it }
    private val audio30 = TelecomAudio(sdk = 30) { reports += it }

    private fun audioState(route: Int) = CallAudioState(false, route, CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER)
    private fun endpoint(type: Int) = CallEndpoint("e$type", type, ParcelUuid(UUID.randomUUID()))

    @Test
    fun `below API 34 the call audio state is the route Telecom reports, and a route goes out through setAudioRoute`() {
        audio30.onAvailableEndpoints(listOf(endpoint(CallEndpoint.TYPE_EARPIECE)))
        audio30.onAudioState(audioState(CallAudioState.ROUTE_EARPIECE))
        audio30.onAudioState(audioState(CallAudioState.ROUTE_EARPIECE))
        audio30.onAudioState(audioState(CallAudioState.ROUTE_SPEAKER))

        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Speaker), reports)
        assertNull(audio30.request(AudioRoute.Speaker), "Telecom already has the call there")
        assertEquals(TelecomRouteRequest.Legacy(CallAudioState.ROUTE_EARPIECE), audio30.request(AudioRoute.Earpiece))
    }

    @Test
    fun `from API 34 the call endpoint is the route Telecom reports, and a route goes out as one of its endpoints`() {
        val earpiece = endpoint(CallEndpoint.TYPE_EARPIECE)
        audio.onAvailableEndpoints(listOf(earpiece, endpoint(CallEndpoint.TYPE_SPEAKER)))
        audio.onAudioState(audioState(CallAudioState.ROUTE_EARPIECE))
        audio.onEndpoint(endpoint(CallEndpoint.TYPE_SPEAKER))

        assertEquals(listOf(AudioRoute.Speaker), reports)
        assertEquals(TelecomRouteRequest.Endpoint(earpiece), audio.request(AudioRoute.Earpiece))
        assertEquals(
            TelecomRouteRequest.Legacy(CallAudioState.ROUTE_BLUETOOTH),
            audio.request(AudioRoute.Bluetooth),
            "a route Telecom has offered no endpoint for still goes out",
        )
    }

    @Test
    fun `a refused request reports the route Telecom kept`() {
        audio.onEndpoint(endpoint(CallEndpoint.TYPE_EARPIECE))
        audio.onRefused()

        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Earpiece), reports)
    }
}
