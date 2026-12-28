package id.homebase.core.notifications

import kotlin.concurrent.Volatile

/**
 * Bridge used by platform notification backends (Nucleus on JVM, the service worker on the web) to deliver
 * click events back into [NotificationService] without requiring direct DI.
 *
 * [NotificationService] sets [handler] during init; platform displayers invoke
 * [onClick] on notification activation.
 */
object NotificationClickRouter {
    @Volatile
    var handler: ((PayloadData) -> Unit)? = null

    fun onClick(data: PayloadData) {
        handler?.invoke(data)
    }
}
