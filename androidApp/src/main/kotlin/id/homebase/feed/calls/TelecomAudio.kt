package id.homebase.feed.calls

import android.os.Build
import android.telecom.CallAudioState
import android.telecom.CallEndpoint
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import id.homebase.chat.services.calling.AudioRoute

internal sealed interface TelecomRouteRequest {
    data class Endpoint(val endpoint: CallEndpoint) : TelecomRouteRequest
    data class Legacy(val route: Int) : TelecomRouteRequest
}

/**
 * The route Telecom reports for one self-managed call, and how to ask it for another: the call endpoint API from
 * API 34, setAudioRoute below it. [onReported] hears each route Telecom actually moves the call to.
 */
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

    /** Null when Telecom already has the call on [route]. */
    fun request(route: AudioRoute): TelecomRouteRequest? {
        if (route == reported) return null
        if (usesEndpoints) {
            endpoints.firstOrNull { audioRouteOfEndpoint(it.endpointType) == route }
                ?.let { return TelecomRouteRequest.Endpoint(it) }
        }
        return TelecomRouteRequest.Legacy(route.callAudioStateRoute())
    }

    /** Telecom refused a request: the call stays where Telecom last reported it. */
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
