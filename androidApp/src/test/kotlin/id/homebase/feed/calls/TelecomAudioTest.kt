package id.homebase.feed.calls

import android.app.Application
import android.os.ParcelUuid
import androidx.core.telecom.CallEndpointCompat
import id.homebase.chat.services.calling.AudioRoute
import java.util.UUID
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class TelecomAudioTest {
    private val sent = mutableListOf<CallEndpointCompat>()
    private val reports = mutableListOf<AudioRoute>()
    private val audio = TelecomAudio(send = { sent += it }) { reports += it }

    private fun endpoint(type: Int) = CallEndpointCompat("e$type", type, ParcelUuid(UUID.randomUUID()))
    private val earpiece = endpoint(CallEndpointCompat.TYPE_EARPIECE)
    private val speaker = endpoint(CallEndpointCompat.TYPE_SPEAKER)
    private val bluetooth = endpoint(CallEndpointCompat.TYPE_BLUETOOTH)
    private val wired = endpoint(CallEndpointCompat.TYPE_WIRED_HEADSET)
    private val all = listOf(earpiece, speaker, bluetooth, wired)

    @Test
    fun `each endpoint type is reported as its route, and an unknown type is not reported`() {
        audio.onEndpoints(endpoint(CallEndpointCompat.TYPE_STREAMING), all)
        audio.onEndpoints(earpiece, all)
        audio.onEndpoints(speaker, all)
        audio.onEndpoints(bluetooth, all)
        audio.onEndpoints(wired, all)

        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Speaker, AudioRoute.Bluetooth, AudioRoute.Wired), reports)
    }

    @Test
    fun `a new endpoint list with the same current endpoint reports nothing`() {
        audio.onEndpoints(earpiece, listOf(earpiece, speaker))
        audio.onEndpoints(earpiece, all)

        assertEquals(listOf(AudioRoute.Earpiece), reports)
    }

    @Test
    fun `a route goes out as the endpoint Telecom offers for it`() {
        audio.onEndpoints(earpiece, all)
        audio.request(AudioRoute.Bluetooth)

        assertEquals(listOf(bluetooth), sent)
    }

    @Test
    fun `a route asked for before Telecom has the call goes out once Telecom first reports, and that first route is not shown`() {
        audio.request(AudioRoute.Speaker)
        assertEquals(emptyList(), sent)

        audio.onEndpoints(earpiece, all)
        assertEquals(listOf(speaker), sent)
        assertEquals(emptyList(), reports)

        audio.onEndpoints(speaker, all)
        assertEquals(listOf(AudioRoute.Speaker), reports)
    }

    @Test
    fun `a route already reported is not asked for, and the last of quick taps wins`() {
        audio.onEndpoints(earpiece, all)
        audio.request(AudioRoute.Earpiece)
        audio.request(AudioRoute.Speaker)
        audio.request(AudioRoute.Earpiece)

        assertEquals(listOf(speaker, earpiece), sent)
    }

    @Test
    fun `a route Telecom passes through on the way to the one asked for is not shown, so it cannot echo back as a request`() {
        audio.onEndpoints(speaker, all)
        audio.request(AudioRoute.Earpiece)
        audio.request(AudioRoute.Speaker)
        audio.onEndpoints(earpiece, all)
        audio.onEndpoints(speaker, all)

        assertEquals(listOf(earpiece, speaker), sent)
        assertEquals(listOf(AudioRoute.Speaker, AudioRoute.Speaker), reports)

        audio.request(AudioRoute.Speaker)
        assertEquals(listOf(earpiece, speaker), sent)
    }

    @Test
    fun `a request Telecom ignored can be asked for again`() {
        audio.onEndpoints(earpiece, all)
        audio.request(AudioRoute.Bluetooth)
        audio.request(AudioRoute.Bluetooth)

        assertEquals(listOf(bluetooth, bluetooth), sent)
    }

    @Test
    fun `a refused request reports the route Telecom kept`() {
        audio.onEndpoints(earpiece, all)
        audio.request(AudioRoute.Speaker)
        audio.onRefused()

        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Earpiece), reports)
    }

    @Test
    fun `a route Telecom offers no endpoint for reports the route it has`() {
        audio.onEndpoints(earpiece, listOf(earpiece, speaker))
        audio.request(AudioRoute.Bluetooth)

        assertEquals(emptyList(), sent)
        assertEquals(listOf(AudioRoute.Earpiece, AudioRoute.Earpiece), reports)
    }

    @Test
    fun `a route asked for early that Telecom then offers no endpoint for shows the route Telecom chose`() {
        audio.request(AudioRoute.Bluetooth)
        audio.onEndpoints(earpiece, listOf(earpiece, speaker))

        assertEquals(emptyList(), sent)
        assertEquals(listOf(AudioRoute.Earpiece), reports)
    }
}
