package id.homebase.feed.calls

import android.os.Build
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import id.homebase.chat.services.calling.AudioRoute

// Main thread only: Telecom calls back on it, and HomebaseConnectionService posts the call state's requests to it.
internal class TelecomAudio(
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val send: (AudioRoute) -> Unit,
    private val onReported: (AudioRoute) -> Unit,
) {
    var reported: AudioRoute? = null
        private set
    private var requested: AudioRoute? = null
    private var endpoints: List<CallEndpoint> = emptyList()

    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private val usesEndpoints get() = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

    // Telecom drops a request made before it has taken the call; its first report says it has.
    fun request(route: AudioRoute) {
        if (requested == null && route == reported) return
        requested = route
        if (reported != null) send(route)
    }

    fun onAudioState(state: CallAudioState?) {
        if (!usesEndpoints) report(state?.route?.let(::audioRouteOf))
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun onEndpoint(endpoint: CallEndpoint) = report(audioRouteOfEndpoint(endpoint.endpointType))

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun onAvailableEndpoints(available: List<CallEndpoint>) {
        endpoints = available
    }

    fun endpointFor(route: AudioRoute): CallEndpoint? =
        if (usesEndpoints) endpoints.firstOrNull { audioRouteOfEndpoint(it.endpointType) == route } else null

    fun onRefused() {
        requested = null
        reported?.let(onReported)
    }

    private fun report(route: AudioRoute?) {
        if (route == null || route == reported) return
        val first = reported == null
        reported = route
        val wanted = requested
        if (first && wanted != null && wanted != route) {
            send(wanted)
            return
        }
        requested = null
        onReported(route)
    }
}

internal fun AudioRoute.callAudioStateRoute(): Int = when (this) {
    AudioRoute.Earpiece -> CallAudioState.ROUTE_EARPIECE
    AudioRoute.Speaker -> CallAudioState.ROUTE_SPEAKER
    AudioRoute.Bluetooth -> CallAudioState.ROUTE_BLUETOOTH
    AudioRoute.Wired -> CallAudioState.ROUTE_WIRED_HEADSET
}

private fun audioRouteOf(callAudioStateRoute: Int): AudioRoute? = AudioRoute.entries.firstOrNull { it.callAudioStateRoute() == callAudioStateRoute }

@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
private fun audioRouteOfEndpoint(type: Int): AudioRoute? = when (type) {
    CallEndpoint.TYPE_EARPIECE -> AudioRoute.Earpiece
    CallEndpoint.TYPE_SPEAKER -> AudioRoute.Speaker
    CallEndpoint.TYPE_BLUETOOTH -> AudioRoute.Bluetooth
    CallEndpoint.TYPE_WIRED_HEADSET -> AudioRoute.Wired
    else -> null
}
