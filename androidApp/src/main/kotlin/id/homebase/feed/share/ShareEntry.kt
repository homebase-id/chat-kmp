package id.homebase.feed.share

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import id.homebase.core.config.LabeledDrive
import id.homebase.core.config.feedLabeledDrive
import id.homebase.core.config.filesyncLabeledDrive
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.share.ShareDestination
import id.homebase.core.sync.OptionalDriveActivation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

private const val ALIAS_PACKAGE = "id.homebase.feed.share"

/** The row a share arrives through in the system share sheet; [Homebase] is [ShareReceiverActivity] itself and opens the picker. */
internal enum class ShareEntry(val alias: String?, val destination: ShareDestination?, val drive: LabeledDrive?) {
    Homebase(null, null, null),
    Chat("ShareAliasChat", ShareDestination.Chat, null),
    Filesync("ShareAliasFilesync", ShareDestination.Filesync, filesyncLabeledDrive),
    Vault("ShareAliasVault", ShareDestination.Vault, vaultLabeledDrive),
    Moments("ShareAliasMoments", ShareDestination.Moments, momentsLabeledDrive),
    Feed("ShareAliasFeed", ShareDestination.Feed, feedLabeledDrive);

    companion object {
        fun of(component: ComponentName?): ShareEntry =
            entries.firstOrNull { it.alias != null && component?.className?.endsWith(".${it.alias}") == true } ?: Homebase
    }
}

/** Keeps each app's share alias enabled exactly while its drive is activated. */
internal class ShareAliasSync(private val context: Context) {

    fun apply(activated: Set<ShareEntry>) {
        val pm = context.packageManager
        ShareEntry.entries.filter { it.alias != null }.forEach { entry ->
            val component = ComponentName(context, "$ALIAS_PACKAGE.${entry.alias}")
            val wanted = entry == ShareEntry.Chat || entry in activated
            val state = if (wanted) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED
            if (pm.getComponentEnabledSetting(component) != state) {
                pm.setComponentEnabledSetting(component, state, PackageManager.DONT_KILL_APP)
            }
        }
    }

    fun start(scope: CoroutineScope, activation: () -> OptionalDriveActivation) {
        val gated = ShareEntry.entries.filter { it.drive != null }
        scope.launch {
            val activation = activation()
            combine(gated.map { entry -> activation.isActivatedFlow(entry.drive!!) }) { flags ->
                gated.filterIndexed { i, _ -> flags[i] }.toSet()
            }.distinctUntilChanged().collect(::apply)
        }
    }
}
