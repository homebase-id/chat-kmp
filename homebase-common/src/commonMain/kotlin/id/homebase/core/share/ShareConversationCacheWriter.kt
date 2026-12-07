package id.homebase.core.share

import co.touchlab.kermit.Logger
import id.homebase.core.config.momentsLabeledDrive
import id.homebase.core.config.vaultLabeledDrive
import id.homebase.core.config.webDropLabeledDrive
import id.homebase.core.feed.FeedPreferences
import id.homebase.core.filesync.FilesyncPreferences
import id.homebase.core.sync.OptionalDriveActivation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.serialization.json.Json

fun activatedShareDestinations(vault: Boolean, filesync: Boolean, feed: Boolean, webDrop: Boolean): List<ShareDestination> =
    listOfNotNull(
        ShareDestination.Filesync.takeIf { filesync },
        ShareDestination.Vault.takeIf { vault },
        ShareDestination.Feed.takeIf { feed },
        ShareDestination.WebDrop.takeIf { webDrop },
    ).filter { it in routedShareDestinations }

/**
 * Writes conversation metadata to the share cache whenever conversations change.
 * Called from ConversationStream after data loads or updates.
 */
class ShareConversationCacheWriter(
    private val cacheStorage: ShareCacheStorage,
    private val optionalDriveActivation: OptionalDriveActivation,
    private val filesyncPreferences: FilesyncPreferences,
    private val feedPreferences: FeedPreferences,
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** Changes when an app the share sheet offers is switched on or off, so the cache is rewritten then. */
    val activations: Flow<List<Boolean>> = combine(
        optionalDriveActivation.isActivatedFlow(momentsLabeledDrive),
        optionalDriveActivation.isActivatedFlow(vaultLabeledDrive),
        filesyncPreferences.iconVisible,
        feedPreferences.iconVisible,
        optionalDriveActivation.isActivatedFlow(webDropLabeledDrive),
    ) { it.toList() }.distinctUntilChanged()

    fun updateCache(
        conversations: List<ShareableConversation>,
        userDomain: String,
        momentsActivated: Boolean,
        ownerDisplayName: String? = null,
    ) {
        try {
            val data = ShareConversationCacheData(
                conversations = conversations.sortedByDescending { it.lastMessageTimestamp },
                updatedAt = kotlin.time.Clock.System.now().toEpochMilliseconds(),
                userDomain = userDomain,
                momentsActivated = momentsActivated,
                ownerDisplayName = ownerDisplayName,
                activatedDestinations = activatedShareDestinations(
                    vault = optionalDriveActivation.isActivated(vaultLabeledDrive),
                    filesync = filesyncPreferences.iconVisible.value,
                    feed = feedPreferences.iconVisible.value,
                    webDrop = optionalDriveActivation.isActivated(webDropLabeledDrive),
                ),
            )
            val encoded = json.encodeToString(data)
            cacheStorage.writeConversationCache(encoded)
        } catch (e: Exception) {
            Logger.e(tag = "ShareCacheWriter") { "Failed to update share cache: ${e.message}" }
        }
    }
}
