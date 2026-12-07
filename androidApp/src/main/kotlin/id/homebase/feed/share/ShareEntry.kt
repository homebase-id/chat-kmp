package id.homebase.feed.share

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.config.webDropLabeledDrive
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.filesync.FilesyncPreferences
import id.homebase.core.share.ShareDestination
import id.homebase.core.share.activatedShareDestinations
import id.homebase.core.sync.OptionalDriveActivation
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

private const val ALIAS_PACKAGE = "id.homebase.feed.share"

/** The row a share arrives through in the system share sheet; [Homebase] is [ShareReceiverActivity] itself and opens the picker. */
internal enum class ShareEntry(val alias: String?, val destination: ShareDestination?) {
    Homebase(null, null),
    Chat("ShareAliasChat", ShareDestination.Chat),
    Filesync("ShareAliasFilesync", ShareDestination.Filesync),
    Vault("ShareAliasVault", ShareDestination.Vault),
    Moments("ShareAliasMoments", ShareDestination.Moments),
    Feed("ShareAliasFeed", ShareDestination.Feed),
    WebDrop("ShareAliasWebDrop", ShareDestination.WebDrop);

    // A mixed share has the wildcard type, which Android matches to every row, so Moments takes it only when its files are all media.
    fun destinationFor(content: SharedContent): ShareDestination? =
        destination.takeUnless { this == Moments && !content.filesAreAllMedia }

    companion object {
        fun of(component: ComponentName?): ShareEntry =
            entries.firstOrNull { it.alias != null && component?.className?.endsWith(".${it.alias}") == true } ?: Homebase
    }
}

/** Keeps an app's share row enabled exactly while the app is on and has a share flow; Chat's row is always on. */
internal class ShareAliasSync(private val context: Context) {

    fun apply(destinations: Set<ShareDestination>) {
        val pm = context.packageManager
        ShareEntry.entries.filter { it.alias != null }.forEach { entry ->
            val component = ComponentName(context, "$ALIAS_PACKAGE.${entry.alias}")
            val wanted = entry == ShareEntry.Chat || entry.destination in destinations
            val state = if (wanted) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (pm.getComponentEnabledSetting(component) != state) {
                pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
    }

    // Same rule as the iOS extension's rows (ShareConversationCacheWriter), plus Moments.
    suspend fun follow(activation: OptionalDriveActivation, filesync: FilesyncPreferences, feed: FeedPreferences) {
        combine(
            activation.isActivatedFlow(momentsLabeledDrive),
            activation.isActivatedFlow(vaultLabeledDrive),
            filesync.iconVisible,
            feed.iconVisible,
            activation.isActivatedFlow(webDropLabeledDrive),
        ) { moments, vault, filesyncOn, feedOn, webDrop ->
            activatedShareDestinations(vault, filesyncOn, feedOn, webDrop).toSet() +
                listOfNotNull(ShareDestination.Moments.takeIf { moments })
        }.distinctUntilChanged().collect(::apply)
    }
}
