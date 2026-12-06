package id.homebase.core.ui.screens.moments

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.OdinId
import id.homebase.core.moments.services.MomentFeedItem
import kotlin.uuid.Uuid

internal fun testMoment(
    payloads: List<PayloadDescriptor> = emptyList(),
    description: String = "A note",
    atMs: Long = 1_790_000_000_000L,
) = MomentFeedItem(
    id = Uuid.random(),
    fileId = Uuid.random(),
    driveId = Uuid.random(),
    keyHeader = KeyHeader.empty(),
    isEncrypted = false,
    payloads = payloads,
    description = description,
    userDateMs = atMs,
    createdMs = atMs,
    previewThumbnail = null,
    reactionPreview = null,
    senderOdinId = null,
    originalAuthor = OdinId("frodo.baggins.demo.rocks"),
    source = null,
    recipients = emptyList(),
    commentsEnabled = true,
    versionTag = null,
    ownReactions = emptyList(),
)
