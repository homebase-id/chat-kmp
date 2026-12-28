package id.homebase.core.ui.screens.vault

import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.files.PayloadDescriptor
import id.homebase.api.common.SecureByteArray
import id.homebase.core.ui.screens.vault.model.VaultEntry
import kotlin.uuid.Uuid

internal fun vaultEntry(
    driveId: Uuid = Uuid.random(),
    fileId: Uuid = Uuid.random(),
    fileName: String = "photo.jpg",
    label: String? = null,
    isEncrypted: Boolean = true,
    contentType: String = "image/jpeg",
    payloadDescriptors: List<PayloadDescriptor> = emptyList(),
) = VaultEntry(
    fileId = fileId,
    uniqueId = fileId,
    driveId = driveId,
    fileName = fileName,
    label = label,
    contentType = contentType,
    sizeBytes = 1024L,
    createdAt = 1_700_000_000_000L,
    previewThumbnail = null,
    keyHeader = KeyHeader(iv = ByteArray(16), aesKey = SecureByteArray(ByteArray(16) { 7 })),
    isEncrypted = isEncrypted,
    versionTag = null,
    payloadDescriptors = payloadDescriptors,
)
