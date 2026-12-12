package id.homebase.api.client.drives

import id.homebase.api.client.causes
import id.homebase.api.client.drives.files.DescriptorContentSeal
import kotlin.coroutines.cancellation.CancellationException
import co.touchlab.kermit.Logger
import id.homebase.api.client.drives.files.FileMetadata
import id.homebase.api.common.SecureByteArray
import id.homebase.api.common.toSecureByteArray
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.youauth.DriveKeys
import id.homebase.api.youauth.ZkKeyStore
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.shares.ShareRow
import id.homebase.api.serialization.UuidSerializer
import io.ktor.utils.io.charsets.Charsets
import io.ktor.utils.io.core.toByteArray
import kotlinx.serialization.Serializable
import kotlin.io.encoding.Base64
import kotlin.uuid.Uuid

/**
 * The file data as it is sent back from the server.  Private provider use only
 */
@Serializable
data class ServerFile(
    @Serializable(with = UuidSerializer::class)
    val fileId: Uuid,
    val driveId: Uuid,
    val fileState: FileState,
    val fileSystemType: FileSystemType,
    val sharedSecretEncryptedKeyHeader: EncryptedKeyHeader,
    val fileMetadata: FileMetadata,
    val serverMetadata: ServerMetadata,
    val priority: Int = 0,
    val fileByteCount: Long = 0,
    /** For a reader a file is shared with, the share they read it through. */
    val shares: List<ShareRow>? = null,
) {
    suspend fun asHomebaseFile(sharedSecret: SecureByteArray, externalFileKey: ExternalFileKey? = null, keys: DriveKeys = ZkKeyStore): HomebaseFile {
        val resolvedKeyHeader: KeyHeader
        var resolvedMetadata: FileMetadata
        var serverFileIsEncrypted: Boolean = false

        if (fileMetadata.isEncrypted) {

            serverFileIsEncrypted = true

            if (sharedSecretEncryptedKeyHeader == EncryptedKeyHeader.empty()) {
                throw FileDecryptionException.MissingEncryptedHeader()
            }

            resolvedKeyHeader = try {
                sharedSecretEncryptedKeyHeader.open(driveId, sharedSecret, externalFileKey?.let { key -> { locked -> key.open(fileId, fileMetadata.globalTransitId, shares.orEmpty(), locked) } }, keys)
            } catch (e: FileDecryptionException.Withheld) {
                throw e
            } catch (e: FileDecryptionException.WrongDriveKey) {
                throw e
            } catch (e: CancellationException) {
                // Only an outside key or a mini-app's keys suspend on the network; Chat's path keeps reporting as it did.
                if (externalFileKey != null || keys !== ZkKeyStore) throw e
                throw FileDecryptionException.KeyHeaderDecryptionFailed(e)
            } catch (e: Throwable) {
                throw FileDecryptionException.KeyHeaderDecryptionFailed(e)
            }

            // The transform request names no file system, so the server looks among standard files. It goes on this
            // app's own token with its own keys, so not for a file a mini-app's keys opened.
            if (sharedSecretEncryptedKeyHeader.type == EncryptionType.Sealed && fileSystemType == FileSystemType.Standard && keys === ZkKeyStore) {
                SealedKeyHeaders.opened(driveId, fileId, fileMetadata.versionTag, sharedSecretEncryptedKeyHeader, resolvedKeyHeader)
            }

            resolvedMetadata = fileMetadata

            // ---- server appData ----
            resolvedMetadata = resolvedMetadata.decryptAppData(resolvedKeyHeader)

            // ---- localAppData (optional) ----
            resolvedMetadata = resolvedMetadata.decryptLocalAppData(resolvedKeyHeader)

            resolvedMetadata = resolvedMetadata.openDescriptorContents(resolvedKeyHeader)
        } else {
            resolvedKeyHeader = KeyHeader.empty()
            resolvedMetadata = fileMetadata
        }

        return HomebaseFile(
            fileId = fileId,
            driveId = driveId,
            serverFileIsEncrypted = serverFileIsEncrypted,
            fileState = fileState,
            fileSystemType = fileSystemType,
            keyHeader = resolvedKeyHeader,
            fileMetadata = resolvedMetadata,
            serverMetadata = serverMetadata,
            priority = priority,
            fileByteCount = fileByteCount,
            shares = shares,
        )
    }
}

/**
 * Opens a key header as the server returns it: locked with the shared secret, or on a zero-knowledge drive with
 * its key, or sealed to the drive's write-only public key (a deposit, or the server's own write), or with a key from
 * outside: a comment's file's, or a shared file's, given the key [external] unlocks.
 */
suspend fun EncryptedKeyHeader.open(
    driveId: Uuid,
    sharedSecret: SecureByteArray,
    external: (suspend (lockedFileKey: ByteArray) -> SecureByteArray?)? = null,
    keys: DriveKeys = ZkKeyStore,
): KeyHeader =
    when (type) {
        EncryptionType.Aes -> decryptAesToKeyHeader(sharedSecret)
        EncryptionType.ZkDrive -> openWithDriveKey(driveId, keys)
        EncryptionType.Sealed -> openSealed(driveId, keys)
        EncryptionType.FileKey, EncryptionType.Share -> {
            val key = (external ?: throw FileDecryptionException.NoFileKey())(encryptedAesKey) ?: throw FileDecryptionException.Withheld()
            KeyHeader(iv, key.toByteArray().toSecureByteArray())
        }
    }

private suspend fun EncryptedKeyHeader.openWithDriveKey(driveId: Uuid, keys: DriveKeys): KeyHeader {
    val rawKey = zkDriveKey(driveId, keys)
    val driveKey = SecureByteArray(rawKey)
    // Only a well-formed header and key that still don't decrypt mean another key; a format this version can't
    // read, a damaged header or a damaged key fail as before.
    val wellFormed = encryptionVersion == 1 && iv.size == 16 && encryptedAesKey.size == LOCKED_KEY_HEADER_BYTES &&
        rawKey.size in AES_KEY_SIZES
    if (!wellFormed) return decryptAesToKeyHeader(driveKey)
    return try {
        decryptAesToKeyHeader(driveKey)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Error) {
        throw e
    } catch (e: Throwable) {
        // Throwable: on the web a rejected decrypt arrives as a bare Throwable.
        throw FileDecryptionException.WrongDriveKey(e)
    }
}

private val AES_KEY_SIZES = setOf(16, 24, 32)

// A 16-byte IV and a 16-byte key, padded to the next AES block.
private const val LOCKED_KEY_HEADER_BYTES = 48

/**
 * The key a key header doesn't carry: a comment's file's, or a shared file's, unlocked from its [shares]' row. Null
 * when this reader can't open it yet: the file is left out of the page ([FileDecryptionException.Withheld]).
 */
fun interface ExternalFileKey {
    suspend fun open(fileId: Uuid, globalTransitId: Uuid?, shares: List<ShareRow>, lockedFileKey: ByteArray): SecureByteArray?
}

// The sealed value is the file's IV then its AES key, as odin-js openClientLockedKeyHeader reads it.
private suspend fun EncryptedKeyHeader.openSealed(driveId: Uuid, keys: DriveKeys): KeyHeader {
    val writeOnlyKey = keys.sealedOpeningKey(driveId) ?: throw FileDecryptionException.Sealed()
    val opened = ZkSeal.open(encryptedAesKey, writeOnlyKey)
    return KeyHeader(opened.copyOf(16), SecureByteArray(opened.copyOfRange(16, opened.size)))
}

/**
 * [opened], this sealed header's file key, locked with the drive key under the same IV, and checked to open to the
 * same key: the server can't check it, and a wrong key would leave the file unreadable for good.
 */
internal suspend fun EncryptedKeyHeader.zkDriveFormOf(opened: KeyHeader, driveId: Uuid): EncryptedKeyHeader {
    // The server refuses any IV but the one it stores.
    check(opened.iv.contentEquals(iv)) { "the sealed IV doesn't match the header's" }
    val locked = opened.lockedWithDriveKey(driveId)
    check(locked.decryptAesToKeyHeader(SecureByteArray(zkDriveKey(driveId))) == opened) { "the drive-key header doesn't open to the same file key" }
    return locked
}

/**
 * Locks [keyHeader] for an upload to [driveId]: with the shared secret under [transferIv], which the server
 * re-locks with the drive key; or on a zero-knowledge drive with its key under the file's own IV, stored as sent;
 * or, [withCommentedFileKey], as the IV alone; or [sealedTo] another drive's write-only public key (a deposit).
 */
suspend fun lockKeyHeader(
    keyHeader: KeyHeader?,
    driveId: Uuid,
    sharedSecret: ByteArray,
    transferIv: ByteArray,
    withCommentedFileKey: Boolean = false,
    sealedTo: ByteArray? = null,
    keys: DriveKeys = ZkKeyStore,
): EncryptedKeyHeader =
    if (keyHeader != null && withCommentedFileKey) {
        EncryptedKeyHeader(encryptionVersion = 1, type = EncryptionType.FileKey, iv = keyHeader.iv, encryptedAesKey = ByteArray(0))
    } else if (keyHeader != null && sealedTo != null) {
        sealKeyHeader(keyHeader, sealedTo)
    } else {
        val zkKey = if (keyHeader != null) keys.lockingKey(driveId) else null
        if (keyHeader != null && zkKey != null) keyHeader.lockedWith(SecureByteArray(zkKey))
        else EncryptedKeyHeader.encryptKeyHeaderAes(keyHeader ?: KeyHeader.empty(), transferIv, SecureByteArray(sharedSecret))
    }

/** [keyHeader] sealed to a drive's write-only public point, `0x04 ‖ x ‖ y`: only that drive's owner opens it. */
suspend fun sealKeyHeader(keyHeader: KeyHeader, point: ByteArray): EncryptedKeyHeader =
    EncryptedKeyHeader(encryptionVersion = 1, type = EncryptionType.Sealed, iv = keyHeader.iv, encryptedAesKey = ZkSeal.seal(keyHeader.iv + keyHeader.aesKey.toByteArray(), point))

/** A member's change to a shared file, keeping its key: the new IV alone. */
fun keepFileKeyHeader(iv: ByteArray): EncryptedKeyHeader =
    EncryptedKeyHeader(encryptionVersion = 1, type = EncryptionType.Share, iv = iv, encryptedAesKey = ByteArray(0))

private suspend fun KeyHeader.lockedWith(driveKey: SecureByteArray): EncryptedKeyHeader =
    EncryptedKeyHeader.encryptKeyHeaderAes(this, iv, driveKey).apply { type = EncryptionType.ZkDrive }

private suspend fun KeyHeader.lockedWithDriveKey(driveId: Uuid): EncryptedKeyHeader = lockedWith(SecureByteArray(zkDriveKey(driveId)))

/** The key that locks key headers on the zero-knowledge drive [driveId] (a drive's id is its alias). */
private suspend fun zkDriveKey(driveId: Uuid, keys: DriveKeys = ZkKeyStore): ByteArray =
    keys.openingKey(driveId) ?: throw FileDecryptionException.NoDriveKey(driveId)

internal const val DECRYPTION_FAILURE_APP_DATA =
    """{"message":"Decryption Failure","deliveryStatus":50,"isEdited":false}"""

/** True when this file's appData could not be decrypted and holds the placeholder instead. */
fun HomebaseFile.appDataFailedToDecrypt(): Boolean =
    fileMetadata.appData.content == DECRYPTION_FAILURE_APP_DATA

fun FileMetadata.withDecryptedContent(bytes: ByteArray): FileMetadata =
    this.copy(
        appData = appData.copy(
            content = bytes.decodeToString()
        ),
        isEncrypted = false
    )

// Opened once, like appData (UPLOADS.md section 2).
private suspend fun FileMetadata.openDescriptorContents(keyHeader: KeyHeader): FileMetadata =
    copy(
        payloads = payloads?.map { p ->
            val content = p.descriptorContent ?: return@map p
            val opened = DescriptorContentSeal.open(content, keyHeader.aesKey)
            if (opened == content) p else p.copy(descriptorContent = opened)
        },
    )

private suspend fun FileMetadata.decryptAppData(
    keyHeader: KeyHeader
): FileMetadata {
    val content = appData.content
    if (content.isNullOrEmpty()) {
        return withDecryptedContent(ByteArray(0))
    }

    val encryptedBytes = try {
        Base64.decode(content)
    } catch (e: Throwable) {
        // Mirrors the AES-decrypt soft-fail immediately below: one file's undecodable content
        // must not take down the whole batch (DriveQueryProvider.mapQueryBatchResponse's
        // documented contract). A caller-side parser (e.g. ProfileAttributeParse) that requires
        // a `type` key on this placeholder will safely treat the file as unparseable and skip it.
        Logger.e("Base64 decode failure for AppData content: ${e.message}")
        return withDecryptedContent(
            DECRYPTION_FAILURE_APP_DATA.toByteArray(Charsets.UTF_8)
        )
    }

//    val decryptedBytes = try {
//        keyHeader.decrypt(encryptedBytes)
//    } catch (e: Throwable) {
//        throw FileDecryptionException.ContentDecryptionFailed(e)
//    }

    val decryptedBytes = try {
        keyHeader.decrypt(encryptedBytes)
    } catch (_: Throwable) {
        Logger.e("Decryption failure for AppData content")
        DECRYPTION_FAILURE_APP_DATA.toByteArray(Charsets.UTF_8)
    }

    return withDecryptedContent(decryptedBytes)
}

private suspend fun FileMetadata.decryptLocalAppData(
    keyHeader: KeyHeader
): FileMetadata {
    val local = localAppData ?: return this
    val content = local.content ?: return this

    val encryptedBytes = try {
        Base64.Default.decode(content)
    } catch (e: Throwable) {
        throw FileDecryptionException.ContentBase64DecodeFailed(e)
    }

    val ivBytes = local.iv?.bytes

    val decryptedBytes = try {
        keyHeader.decryptWithIv(encryptedBytes, ivBytes)
    } catch (e: Throwable) {
        Logger.e("Decryption failure for LocalAppData content")
        """{}""".toByteArray(Charsets.UTF_8)
//        throw FileDecryptionException.ContentDecryptionFailed(e)
    }

    return this.copy(
        localAppData = local.copy(
            content = decryptedBytes.decodeToString(),
            iv = null
        )
    )
}


sealed class FileDecryptionException(message: String, cause: Throwable? = null) :
    Exception(message, cause) {

    class MissingEncryptedHeader :
        FileDecryptionException("File is marked encrypted but has no encrypted key header")

    class KeyHeaderDecryptionFailed(cause: Throwable) :
        FileDecryptionException("Failed to decrypt key header", cause)

    class ContentBase64DecodeFailed(cause: Throwable) :
        FileDecryptionException("Failed to decode encrypted content (Base64)", cause)

    class ContentDecryptionFailed(cause: Throwable) :
        FileDecryptionException("Failed to decrypt file content", cause)

    /** The drive key this device holds doesn't open the key header: the file was locked with another key. */
    class WrongDriveKey(cause: Throwable) :
        FileDecryptionException("The drive key doesn't open this key header", cause)

    class NoDriveKey(driveId: Uuid) : FileDecryptionException("$MESSAGE_PREFIX $driveId") {
        companion object {
            // Kept in ledgers as a photo's last error: a saved one is found by it.
            const val MESSAGE_PREFIX = "This device holds no key for the zero-knowledge drive"
        }
    }

    class Sealed :
        FileDecryptionException("The key header is sealed to the drive's write-only key")

    class NoFileKey :
        FileDecryptionException("A key header whose key comes from outside, read without it")

    /** The outside key isn't this reader's to use yet ([ExternalFileKey] gave none). */
    class Withheld :
        FileDecryptionException("The file's outside key isn't open to this reader yet")
}

fun Throwable.isMissingDriveKey(): Boolean = causes().any { it is FileDecryptionException.NoDriveKey }
