package id.homebase.feed.calls

import androidx.core.telecom.CallEndpointCompat
import id.homebase.chat.services.calling.AudioRoute

// Main thread only: core-telecom calls back on it, and TelecomCalls posts the call state's requests to it.
internal class TelecomAudio(
    private val send: (CallEndpointCompat) -> Unit,
    private val onReported: (AudioRoute) -> Unit,
) {
    var reported: AudioRoute? = null
        private set
    private var requested: AudioRoute? = null
    private var endpoints: List<CallEndpointCompat> = emptyList()

    // Telecom drops a request made before it has routed the call; its first report says it has.
    fun request(route: AudioRoute) {
        if (requested == null && route == reported) return
        requested = route
        if (reported != null) sendOrRefuse(route)
    }

    fun onEndpoints(current: CallEndpointCompat, available: List<CallEndpointCompat>) {
        endpoints = available
        report(audioRouteOf(current.type))
    }

    fun onRefused() {
        requested = null
        reported?.let(onReported)
    }

    private fun sendOrRefuse(route: AudioRoute) {
        val endpoint = endpoints.firstOrNull { audioRouteOf(it.type) == route }
        if (endpoint != null) send(endpoint) else onRefused()
    }

    // While a request is out, another route is Telecom passing through: shown, it would echo back as a request.
    private fun report(route: AudioRoute?) {
        if (route == null || route == reported) return
        val first = reported == null
        reported = route
        val wanted = requested
        if (wanted != null && wanted != route) {
            if (first) sendOrRefuse(wanted)
            return
        }
        requested = null
        onReported(route)
    }
}

private fun audioRouteOf(endpointType: Int): AudioRoute? = when (endpointType) {
    CallEndpointCompat.TYPE_EARPIECE -> AudioRoute.Earpiece
    CallEndpointCompat.TYPE_SPEAKER -> AudioRoute.Speaker
    CallEndpointCompat.TYPE_BLUETOOTH -> AudioRoute.Bluetooth
    CallEndpointCompat.TYPE_WIRED_HEADSET -> AudioRoute.Wired
    else -> null
}
