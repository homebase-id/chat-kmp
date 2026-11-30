package id.homebase.core.calling

import id.homebase.api.client.contacts.ContactInfoGateway
import id.homebase.api.client.contacts.ContactRepository
import id.homebase.api.common.OdinId
import id.homebase.api.share.CallerNameStore
import id.homebase.chat.services.calling.CallKitMirror
import id.homebase.chat.services.calling.CallPictureInPictureTeardown
import id.homebase.chat.services.calling.CallService
import id.homebase.chat.services.calling.CallKitActionsAdapter
import id.homebase.chat.services.calling.CallKitRingRouter
import id.homebase.chat.services.calling.CallKitRingSink
import id.homebase.chat.services.calling.CallRingCoordinator
import id.homebase.chat.services.calling.RING_TIMEOUT_MS
import id.homebase.chat.services.calling.buildCallerNameMap
import id.homebase.core.notifications.NotificationEntry
import id.homebase.core.notifications.CallPushRouter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.mp.KoinPlatformTools

private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * iOS glue. PushKit/CallKit live in Swift (iosApp/CallKitManager.swift), which reports an incoming
 * ring to CallKit synchronously and then feeds the same push into [CallPushRouter]; this side routes it
 * into the single CallService and mirrors outgoing/connected/ended state back to CallKit.
 */
fun startAppleCallCoordinator() {
    CallBridges.voipToken.attach { NotificationEntry.fromKoin().onVoipToken(it) }
    val koin = KoinPlatformTools.defaultContext().get()
    val service = koin.get<CallService>()
    if (!service.available) return

    CallPushRouter.handler = CallKitRingRouter(service, { CallBridges.callKit }, scope)
    val contacts = koin.get<ContactInfoGateway>()
    CallRingCoordinator(
        target = service,
        transitions = service.transitions,
        sink = CallKitRingSink { CallBridges.callKit },
        labelFor = { contacts.displayName(OdinId(it)) },
        scope = scope,
        // CallKit takes a new name at any point while it rings, and a cold PushKit wake resolves contacts slowly.
        labelTimeoutMs = RING_TIMEOUT_MS,
    ).start()
    CallBridges.callKitActions = CallKitActionsAdapter(service)

    scope.launch { CallKitMirror(service) { CallBridges.callKit }.run() }
    scope.launch { CallPictureInPictureTeardown(service.state) { CallBridges.pictureInPicture }.run() }

    // Keep the App Group caller-name map current so Swift's PushKit handler can resolve a name
    // before Kotlin processes the ring (critical on cold PushKit wake).
    scope.launch {
        koin.get<ContactRepository>().contacts.collect { CallerNameStore.write(buildCallerNameMap(it)) }
    }
}
