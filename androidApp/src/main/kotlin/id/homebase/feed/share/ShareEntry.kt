package id.homebase.feed.share

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import id.homebase.chat.moments.MomentShareEvent
import id.homebase.chat.moments.MomentShareViewModel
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
    Moment("ShareAliasMoment", ShareDestination.Moments),
    Filesync("ShareAliasFilesync", ShareDestination.Filesync),
    Vault("ShareAliasVault", ShareDestination.Vault),
    Feed("ShareAliasFeed", ShareDestination.Feed),
    WebDrop("ShareAliasWebDrop", ShareDestination.WebDrop);

    /** Why this row can't take files of these types, for the picker to open instead. */
    fun refusal(mimeTypes: List<String>): MomentShareEvent? =
        if (this == Moment) MomentShareViewModel.refusal(mimeTypes) else null

    companion object {
        fun of(component: ComponentName?): ShareEntry =
            entries.firstOrNull { it.alias != null && component?.className?.endsWith(".${it.alias}") == true } ?: Homebase
    }
}

/** Keeps an app's share row enabled exactly while the app is on and has a share flow. */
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

    // Same rule as the iOS extension's rows (ShareConversationCacheWriter).
    suspend fun follow(activation: OptionalDriveActivation, filesync: FilesyncPreferences, feed: FeedPreferences) {
        combine(
            activation.isActivatedFlow(vaultLabeledDrive),
            filesync.iconVisible,
            feed.iconVisible,
            activation.isActivatedFlow(webDropLabeledDrive),
        ) { vault, filesyncOn, feedOn, webDrop ->
            activatedShareDestinations(vault, filesyncOn, feedOn, webDrop).toSet()
        }.distinctUntilChanged().collect(::apply)
    }
}
