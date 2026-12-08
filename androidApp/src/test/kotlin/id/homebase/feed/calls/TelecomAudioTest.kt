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
    private val sent = mutableListOf<AudioRoute>()
    private val reports = mutableListOf<AudioRoute>()
    private val audio = TelecomAudio(send = { sent += it }) { reports += it }
    private val audio30 = TelecomAudio(sdk = 30, send = { sent += it }) { reports += it }

    private fun audioState(route: Int) = CallAudioState(false, route, CallAudioState.ROUTE_EARPIECE or CallAudioState.ROUTE_SPEAKER)
    private fun endpoint(type: Int) = CallEndpoint("e$type", type, ParcelUuid(UUID.randomUUID()))

    @Test
    fun `below API 34 the call audio state is the route Telecom reports and no endpoint is used`() {
        audio30.onAvailableEndpoints(listOf(endpoint(CallEndpoint.TYPE_EARPIECE)))
        audio30.onAudioState(audioState(CallAudioState.ROUTE_EARPIECE))
        audio30.onAudioState(audioState(CallAudioState.ROUTE_EARPIECE))
        audio30.onAudioState(audioState(CallAudioState.ROUTE_SPEAKER))

        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Speaker), reports)
        assertNull(audio30.endpointFor(AudioRoute.Earpiece))
    }

    @Test
    fun `from API 34 the call endpoint is the route Telecom reports, and a route goes out as one of its endpoints`() {
        val earpiece = endpoint(CallEndpoint.TYPE_EARPIECE)
        audio.onAvailableEndpoints(listOf(earpiece, endpoint(CallEndpoint.TYPE_SPEAKER)))
        audio.onAudioState(audioState(CallAudioState.ROUTE_EARPIECE))
        audio.onEndpoint(endpoint(CallEndpoint.TYPE_SPEAKER))

        assertEquals(listOf(AudioRoute.Speaker), reports)
        assertEquals(earpiece, audio.endpointFor(AudioRoute.Earpiece))
        assertNull(audio.endpointFor(AudioRoute.Bluetooth), "a route Telecom offers no endpoint for goes out through setAudioRoute")
    }

    @Test
    fun `a route asked for before Telecom has the call goes out once Telecom first reports, and that first route is not shown`() {
        audio.request(AudioRoute.Speaker)
        assertEquals(emptyList(), sent)

        audio.onEndpoint(endpoint(CallEndpoint.TYPE_EARPIECE))
        assertEquals(listOf(AudioRoute.Speaker), sent)
        assertEquals(emptyList(), reports)

        audio.onEndpoint(endpoint(CallEndpoint.TYPE_SPEAKER))
        assertEquals(listOf(AudioRoute.Speaker), reports)
    }

    @Test
    fun `a route Telecom already has is not asked for, and the last of quick taps wins`() {
        audio.onEndpoint(endpoint(CallEndpoint.TYPE_EARPIECE))
        audio.request(AudioRoute.Earpiece)
        audio.request(AudioRoute.Speaker)
        audio.request(AudioRoute.Earpiece)

        assertEquals(listOf(AudioRoute.Speaker, AudioRoute.Earpiece), sent)
    }

    @Test
    fun `a request Telecom ignored can be asked for again`() {
        audio.onEndpoint(endpoint(CallEndpoint.TYPE_EARPIECE))
        audio.request(AudioRoute.Bluetooth)
        audio.request(AudioRoute.Bluetooth)

        assertEquals(listOf(AudioRoute.Bluetooth, AudioRoute.Bluetooth), sent)
    }

    @Test
    fun `a refused request reports the route Telecom kept`() {
        audio.onEndpoint(endpoint(CallEndpoint.TYPE_EARPIECE))
        audio.request(AudioRoute.Speaker)
        audio.onRefused()

        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Earpiece), reports)
    }
}
