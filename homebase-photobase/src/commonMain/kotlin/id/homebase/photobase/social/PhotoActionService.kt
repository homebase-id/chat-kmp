package id.homebase.photobase.social

import co.touchlab.kermit.Logger
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.FileSystemType
import id.homebase.api.client.drives.HomebaseFile
import id.homebase.api.client.drives.files.ReactionSummary
import id.homebase.api.client.drives.files.reactions.DriveFileGroupReactionProvider
import id.homebase.api.client.drives.files.reactions.ReactionContent
import id.homebase.api.client.drives.files.reactions.ToggleReactionResultType
import id.homebase.api.client.eventbus.EventBus
import id.homebase.api.common.OdinId
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.DatabaseManager
import id.homebase.api.util.codePointCount
import id.homebase.chat.services.decodeReactionCode
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.photobase.PhotobaseProtocol
import kotlin.uuid.Uuid
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class PhotoReactions(
    val summary: ReactionSummary? = null,
    val own: ImmutableList<String> = persistentListOf(),
)

/**
 * Reactions on photos and their comments: the server's group reactions, sent to the photo's [audience]. A photo's are
 * held on its local row; a comment's, a Comment file only the server has, are read from there.
 */
class PhotoActionService(
    private val optimisticWriter: OptimisticWriter,
    private val credentialsManager: CredentialsManager,
    private val databaseManager: DatabaseManager,
    private val eventBus: EventBus,
    private val reactionProvider: DriveFileGroupReactionProvider,
    private val audience: PhotoAudience = PhotoAudience.OwnerOnly,
) {
    private val drive = PhotobaseProtocol.DriveAlias

    // Our own reactions on each comment, by comment id: no local row holds them.
    private val ownOnComments = MutableStateFlow<Map<Uuid, List<String>>>(emptyMap())
    private val commentToggle = Mutex()
    // Whose reactions ownOnComments holds: a sign-in as someone else starts it afresh.
    private var heldFor: OdinId? = null
    private val lock = SynchronizedObject()

    /** Toggles our [emoji] on a photo, by its unique id. */
    suspend fun toggleReaction(photoId: Uuid, emoji: String): ToggleReactionResultType {
        if (!isReactionEmoji(emoji)) return ToggleReactionResultType.None
        return optimisticWriter.toggleReaction(drive, photoId, reactionOf(emoji)) { audience.of(photoId) }.first
    }

    /** Toggles our [emoji] on a comment the server has. */
    suspend fun toggleReaction(comment: PhotoComment, emoji: String): ToggleReactionResultType {
        if (!isReactionEmoji(emoji)) return ToggleReactionResultType.None
        val fileId = checkNotNull(comment.fileId) { "comment ${comment.id} isn't on the server yet" }
        return commentToggle.withLock {
            // Read afresh: another device may have changed ours since they were shown.
            val own = readOwn(fileId)
            val reacted = emoji !in own
            val recipients = audience.of(comment.photoId)
            val send = if (reacted) reactionProvider::addReaction else reactionProvider::deleteReaction
            send(drive, fileId, reactionOf(emoji), recipients, FileSystemType.Comment)
            ownOnComments.update { it + (comment.id to if (reacted) own + emoji else own - emoji) }
            if (reacted) ToggleReactionResultType.Added else ToggleReactionResultType.Deleted
        }
    }

    /** The photo's reactions as held locally, again on every change to it. */
    fun reactionsOf(photoId: Uuid): Flow<PhotoReactions> =
        eventBus.rereadOn(drive, { it.fileMetadata.appData.uniqueId == photoId }) { read(photoId) }

    /** The comment's reactions: its counts as last read from the server, and ours as they change. */
    fun reactionsOf(comment: PhotoComment): Flow<PhotoReactions> =
        ownOnComments
            .onStart { seedOwn(comment) }
            .map { it[comment.id].orEmpty() }
            .distinctUntilChanged()
            .map { PhotoReactions(comment.reactions, it.toImmutableList()) }

    private suspend fun seedOwn(comment: PhotoComment) {
        val fileId = comment.fileId ?: return
        if (comment.id in ownOnComments.value) return
        val own = try {
            readOwn(fileId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logger.w(throwable = e, tag = TAG) { "own reactions on comment ${comment.id} not read: ${e.message}" }
            return
        }
        ownOnComments.update { if (comment.id in it) it else it + (comment.id to own) }
    }

    private suspend fun readOwn(fileId: Uuid): List<String> {
        val self = credentialsManager.getActiveCredentials()?.domain ?: return emptyList()
        synchronized(lock) {
            if (heldFor != self) {
                ownOnComments.value = emptyMap()
                heldFor = self
            }
        }
        return reactionProvider.listReactionsByIdentity(drive, fileId, self, FileSystemType.Comment).mapNotNull(::decodeReactionCode)
    }

    private fun reactionOf(emoji: String) = OdinSystemSerializer.serialize(ReactionContent(emoji = emoji))

    private suspend fun read(photoId: Uuid): PhotoReactions {
        val identityId = credentialsManager.getActiveCredentials()?.getIdentityId() ?: return PhotoReactions()
        val file = databaseManager.driveMainIndex.selectHomebaseFileByUnique(identityId, drive, photoId) ?: return PhotoReactions()
        return file.toPhotoReactions()
    }
}

private const val TAG = "PhotoActionService"

// A family or a flag is several code points; the feed allows as many.
private const val MAX_EMOJI_CODE_POINTS = 12

internal fun isReactionEmoji(emoji: String): Boolean = emoji.isNotBlank() && emoji.codePointCount() <= MAX_EMOJI_CODE_POINTS

internal fun HomebaseFile.toPhotoReactions() = PhotoReactions(
    fileMetadata.reactionPreview,
    // Stored as ReactionContent JSON; the list compares bare emoji.
    fileMetadata.localAppData?.localReactions.orEmpty().mapNotNull(::decodeReactionCode).toImmutableList(),
)
