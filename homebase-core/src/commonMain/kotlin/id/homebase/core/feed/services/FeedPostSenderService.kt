package id.homebase.core.feed.services

import co.touchlab.kermit.Logger
import id.homebase.api.HomebaseProtocol
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.AccessControlList
import id.homebase.api.client.drives.files.DeleteFilesByGroupIdOutboxRequest
import id.homebase.api.client.drives.files.PayloadFile
import id.homebase.api.client.drives.files.SecurityGroupType
import id.homebase.api.client.drives.upload.SendContents
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.common.time.UnixTimeUtc
import id.homebase.api.crypto.Md5
import id.homebase.api.file.FileOperationsProvider
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.sync.database.OutboxSync
import id.homebase.api.util.codePointCount
import id.homebase.api.util.truncateToCodePoints
import id.homebase.api.client.link.LinkPreview
import id.homebase.chat.services.builder.AttachmentInput
import id.homebase.chat.services.builder.LinkPreviewPayloadBuilder
import id.homebase.chat.services.builder.MessageAttachmentBuilder
import id.homebase.chat.services.outbox.MutationOutcome
import id.homebase.chat.services.outbox.OptimisticWriter
import id.homebase.core.settings.SendQualityApp
import id.homebase.core.settings.UserPreferences
import id.homebase.upload.MediaUploadSpec
import id.homebase.upload.UploadOutcome
import id.homebase.upload.UploadService
import kotlin.uuid.Uuid
import kotlinx.coroutines.CoroutineScope

class FeedPostSenderService(
    private val outboxSync: OutboxSync,
    private val uploadService: UploadService,
    private val optimisticWriter: OptimisticWriter,
    private val fileOps: FileOperationsProvider,
    private val userPreferences: UserPreferences,
    private val scope: CoroutineScope,
) {

    companion object {
        private const val TAG = "FeedPostSenderService"
    }

    suspend fun createPost(
        channelId: Uuid,
        caption: String,
        attachments: List<AttachmentInput>,
        acl: AccessControlList,
        reactAccess: ReactAccess = ReactAccess.All,
        slug: String = uniqueSlug(caption),
        embeddedPost: EmbeddedPost? = null,
        linkPreview: LinkPreview? = null,
    ): CreatePostResult {
        val text = caption.trim()
        require(text.isNotEmpty() || attachments.isNotEmpty() || embeddedPost != null) { "a post needs text, media, or an embedded post" }

        val postUniqueId = Md5.toGuidId(slug)
        val group = acl.requiredSecurityGroup?.let { SecurityGroupType.fromString(it) } ?: SecurityGroupType.Owner
        val isPublic = group == SecurityGroupType.Anonymous || group == SecurityGroupType.Authenticated
        val isEncrypted = !isPublic
        val keyHeader = if (isEncrypted) KeyHeader.newRandom16() else KeyHeader.empty()
        val type = if (attachments.isEmpty()) PostType.Tweet else PostType.Media

        val mediaBundle = MessageAttachmentBuilder.build(
            attachments = attachments,
            fileOperationsProvider = fileOps,
            quality = userPreferences.sendQuality(SendQualityApp.Feed),
        ) { index, _ -> FeedProtocol.mediaPayloadKey(index) }
        // As on the web, a post with media carries no link preview.
        val linkBundle = linkPreview?.takeIf { attachments.isEmpty() }
            ?.let { LinkPreviewPayloadBuilder.build(it, fileOps, FeedProtocol.LinksPayloadKey) }
        val linkPayloads = linkBundle?.payloads.orEmpty()

        val cappedEmbed = embeddedPost?.let { ep ->
            ep.copy(
                payloads = ep.payloads?.take(FeedProtocol.MaxEmbeddedPayloads),
                abstract = ep.abstract?.let { abstract ->
                    val max = FeedProtocol.MaxEmbeddedAbstractCodePoints
                    if (abstract.codePointCount() <= max) abstract else abstract.truncateToCodePoints(max - 1) + "…"
                },
            )
        }

        val (descriptor, overflowText) = buildDescriptor(
            postUniqueId = postUniqueId,
            channelId = channelId,
            type = type,
            caption = text,
            slug = slug,
            reactAccess = reactAccess,
            primaryMedia = (mediaBundle.payloads + linkPayloads).firstOrNull()?.let { PrimaryMediaFile(it.key, type = it.contentType) },
            embeddedPost = cappedEmbed,
            isEncrypted = isEncrypted,
        )
        val overflowPayload = overflowText?.let {
            PayloadFile(
                key = FeedProtocol.FullTextPayloadKey,
                filePath = fileOps.writeBytesToTempFile(it.encodeToByteArray(), "pst_text_", ".txt"),
                contentType = "text/plain",
            )
        }
        val bundle = mediaBundle.copy(
            payloads = mediaBundle.payloads + linkPayloads + listOfNotNull(overflowPayload),
            previewThumbs = mediaBundle.previewThumbs + linkBundle?.previewThumbs.orEmpty(),
        )

        val metadata = UploadFileMetadata(
            allowDistribution = isPublic || group == SecurityGroupType.Connected,
            isEncrypted = isEncrypted,
            accessControlList = acl,
            appData = UploadAppFileMetaData(
                uniqueId = postUniqueId,
                tags = listOf(postUniqueId),
                fileType = FeedProtocol.PostFileType,
                dataType = type.toDataType(),
                userDate = UnixTimeUtc.now().milliseconds,
                content = descriptor,
                previewThumbnail = bundle.previewThumbs.minByOrNull { it.pixelWidth },
            ),
        )
        val transit = TransitOptions(
            recipients = emptyList(),
            sendContents = SendContents.All,
            useAppNotification = false,
        )

        val outcome = uploadService.upload(
            MediaUploadSpec(
                driveId = channelId,
                uniqueId = postUniqueId,
                keyHeader = keyHeader,
                bundle = bundle,
                metadata = metadata,
                transit = transit,
            ),
            scope = scope,
        )
        if (outcome !is UploadOutcome.Enqueued) error("Failed to enqueue post for upload (outbox: $outcome)")

        return CreatePostResult(uniqueId = postUniqueId, slug = slug)
    }

    // Past the header budget a quoted article drops its abstract; if that isn't enough the caption moves to the
    // pst_text payload instead (abstract kept when it then fits). The last try goes out even if it still doesn't fit.
    private fun buildDescriptor(
        postUniqueId: Uuid,
        channelId: Uuid,
        type: PostType,
        caption: String,
        slug: String,
        reactAccess: ReactAccess,
        primaryMedia: PrimaryMediaFile?,
        embeddedPost: EmbeddedPost? = null,
        isEncrypted: Boolean,
    ): Pair<String, String?> {
        fun fits(content: String) =
            if (isEncrypted) HomebaseProtocol.fitsHeaderContent(content)
            else content.encodeToByteArray().size <= HomebaseProtocol.MaxHeaderContentBytes
        fun serialize(cap: String, embed: EmbeddedPost?) = OdinSystemSerializer.serialize(
            PostContent(
                version = FeedProtocol.PostVersion,
                id = postUniqueId.toString(),
                channelId = channelId.toString(),
                type = type,
                caption = cap,
                slug = slug,
                reactAccess = reactAccess,
                primaryMediaFile = primaryMedia,
                embeddedPost = embed,
            ),
        )
        val full = serialize(caption, embeddedPost)
        if (fits(full)) return full to null
        val shed = embeddedPost?.takeIf { it.abstract != null }?.copy(abstract = null)
        if (shed != null) serialize(caption, shed).let { if (fits(it)) return it to null }
        val withoutCaption = serialize("", embeddedPost)
        if (fits(withoutCaption) || shed == null) return withoutCaption to caption.ifEmpty { null }
        return serialize("", shed) to caption.ifEmpty { null }
    }

    suspend fun deletePost(channelId: Uuid, postUniqueId: Uuid) {
        // recipients null = local + own-host removal.
        val outcome = optimisticWriter.deleteFile(channelId, postUniqueId, recipients = null)
        if (outcome != MutationOutcome.Queued) {
            Logger.w(tag = TAG) { "deletePost: post $postUniqueId → $outcome; skipping comment cleanup" }
            return
        }

        // The post's comments are keyed by groupId (= the post uniqueId).
        try {
            outboxSync.tryEnqueue(
                request = DeleteFilesByGroupIdOutboxRequest(
                    driveId = channelId,
                    groupIds = listOf(postUniqueId),
                ),
            )
        } catch (t: Throwable) {
            Logger.e(throwable = t, tag = TAG) {
                "deletePost: comment cleanup enqueue failed post=$postUniqueId (post already deleted)"
            }
        }
    }
}

internal fun uniqueSlug(caption: String): String {
    val base = caption.lowercase()
        .map { if (it.isLetterOrDigit()) it else '-' }
        .joinToString("")
        .replace(Regex("-+"), "-")
        .trim('-')
        .take(60)
    return "${base.ifBlank { "post" }}-${Uuid.random().toString().take(8)}"
}

data class CreatePostResult(val uniqueId: Uuid, val slug: String)
