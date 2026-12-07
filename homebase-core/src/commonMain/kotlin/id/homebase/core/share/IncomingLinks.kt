package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.api.client.eventbus.BackendEvent
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.youauth.PermissionCallback
import id.homebase.core.notifications.AppNavigator
import id.homebase.core.notifications.NotificationNavigationEvent.OpenConversation.Source
import io.ktor.http.Url

sealed interface IncomingLink {
    data class Conversation(val id: String) : IncomingLink
    data class ShareSend(val ids: List<String>) : IncomingLink
    data class ShareTo(val destination: ShareDestination?) : IncomingLink
    data object MomentCompose : IncomingLink
    data object WebDropCompose : IncomingLink
    data class Permission(val url: String) : IncomingLink
    data object DataUpgrade : IncomingLink
}

/** The only place app links are parsed; every platform entry point hands its URL here. */
class IncomingLinks(
    private val navigator: AppNavigator,
    private val shareRouter: ShareRouter,
    private val eventBus: EventBus,
) {
    /** False when the URL is not one of ours, so the caller can route it elsewhere. */
    fun handle(url: String, source: Source = Source.ShareIntent): Boolean {
        val link = parse(url) ?: return false
        Logger.i(tag = TAG) { "Incoming link: ${link::class.simpleName}" }
        when (link) {
            is IncomingLink.Conversation -> navigator.navigateToConversation(link.id, source)
            is IncomingLink.ShareSend -> shareRouter.route(ShareDestination.Chat, link.ids)
            is IncomingLink.ShareTo -> shareRouter.route(link.destination)
            IncomingLink.MomentCompose -> navigator.navigateToMomentCompose()
            IncomingLink.WebDropCompose -> navigator.navigateToWebDropCompose()
            is IncomingLink.Permission -> eventBus.tryEmit(PermissionCallback.parse(link.url).event)
            IncomingLink.DataUpgrade -> eventBus.tryEmit(BackendEvent.DataUpgradeReturned)
        }
        return true
    }

    companion object {
        private const val TAG = "IncomingLinks"

        fun parse(url: String): IncomingLink? {
            val parsed = try {
                Url(url)
            } catch (e: Exception) {
                return null
            }
            return when (parsed.protocol.name) {
                "homebase-share", "homebase-share-dev" -> when (parsed.host) {
                    "send" -> parsed.parameters["conversationIds"]
                        ?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
                        ?.takeIf { it.isNotEmpty() }
                        ?.let(IncomingLink::ShareSend)
                    "moment" -> IncomingLink.ShareTo(ShareDestination.Moments)
                    "picker" -> IncomingLink.ShareTo(null)
                    else -> ShareDestination.entries.firstOrNull { it.name.equals(parsed.host, ignoreCase = true) }
                        ?.let { IncomingLink.ShareTo(it) }
                }
                "homebase-fchat" -> when (parsed.host) {
                    "conversation" -> parsed.segments.firstOrNull()?.takeIf { it.isNotBlank() }
                        ?.let(IncomingLink::Conversation)
                    "share-to" -> parsed.segments.firstOrNull()
                        ?.let { name -> ShareDestination.entries.firstOrNull { it.name.equals(name, ignoreCase = true) } }
                        ?.let(IncomingLink::ShareTo)
                    "moment-compose" -> IncomingLink.MomentCompose
                    "web-drop-compose" -> IncomingLink.WebDropCompose
                    "permission-callback" -> IncomingLink.Permission(url)
                    "data-upgrade-callback" -> IncomingLink.DataUpgrade
                    else -> null
                }
                // The web app's return URL is a path on its own origin: a browser drops a redirect to a custom scheme.
                "http", "https" -> IncomingLink.Permission(url).takeIf { parsed.segments.lastOrNull() == "permission-callback" }
                else -> null
            }
        }
    }
}
