package id.homebase.feed.calls

import android.os.Build
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import id.homebase.chat.services.calling.AudioRoute

internal class TelecomAudio(
    private val sdk: Int = Build.VERSION.SDK_INT,
    private val onReported: (AudioRoute) -> Unit,
) {
    var reported: AudioRoute? = null
        private set
    private var endpoints: List<CallEndpoint> = emptyList()

    @get:ChecksSdkIntAtLeast(api = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private val usesEndpoints get() = sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE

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
        reported?.let(onReported)
    }

    private fun report(route: AudioRoute?) {
        if (route == null || route == reported) return
        reported = route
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
