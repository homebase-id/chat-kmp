package id.homebase.api.client.drives

import id.homebase.api.MemoryStore
import id.homebase.api.client.KeyHeader
import id.homebase.api.common.SecureByteArray
import id.homebase.api.crypto.ByteArrayUtil
import id.homebase.api.crypto.EncryptedKeyHeader
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkLock
import id.homebase.api.crypto.ZkSeal
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import id.homebase.api.serialization.OdinSystemSerializer
import id.homebase.api.share.ChatDriveKeys
import id.homebase.api.youauth.CallerContext
import id.homebase.api.youauth.DriveGrant
import id.homebase.api.youauth.DrivePermission
import id.homebase.api.youauth.DriveReference
import id.homebase.api.youauth.PermissionContext
import id.homebase.api.youauth.PermissionGroup
import id.homebase.api.youauth.PermissionedDrive
import id.homebase.api.youauth.SecurityContext
import id.homebase.api.youauth.ZkKeyStore
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import id.homebase.api.crypto.ShareKeys
import id.homebase.api.common.toSecureByteArray
import kotlin.uuid.Uuid
import id.homebase.api.client.auth.CredentialsManager
import id.homebase.api.client.drives.query.DriveQueryProvider
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.http.HttpStatusCode
import io.ktor.client.engine.mock.respond
import id.homebase.api.common.OdinId
import id.homebase.api.client.auth.ApiCredentials

class ZkDriveFilesTest {

    private val sharedSecret = ByteArrayUtil.getRndByteArray(16)
    private val appKey = ByteArrayUtil.getRndByteArray(16)
    private val driveKey = ByteArrayUtil.getRndByteArray(16)
    private val vault = Uuid.random()
    private val chat = Uuid.random()

    @BeforeTest
    fun inMemory() {
        ZkKeyStore.storage = MemoryStore()
    }

    @AfterTest
    fun reset() {
        ZkKeyStore.clear()
        SealedKeyHeaders.sink = null
    }

    private fun grant(alias: Uuid, locked: ByteArray?) = DriveGrant(
        permissionedDrive = PermissionedDrive(DriveReference(alias.toString(), Uuid.random().toString()), emptyList()),
        zkAppKeyEncryptedStorageKey = locked?.let(Base64::encode),
    )

    private suspend fun context() = SecurityContext(
        CallerContext(securityLevel = "app"),
        PermissionContext(listOf(PermissionGroup(driveGrants = listOf(grant(vault, ZkLock.lock(driveKey, appKey)), grant(chat, null))))),
    )

    @Test
    fun theContextOpensEachZeroKnowledgeDriveKeyWithTheAppKey() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(context())
        assertContentEquals(driveKey, ZkKeyStore.driveKey(vault))
        assertEquals(false, ZkKeyStore.isZeroKnowledge(chat))
        assertEquals(emptySet(), ZkKeyStore.lockedDrives.value)
    }

    @Test
    fun withoutTheAppKeyTheDriveIsZeroKnowledgeButLocked() = runTest {
        ZkKeyStore.openDriveKeys(context())
        assertTrue(ZkKeyStore.isZeroKnowledge(vault))
        assertNull(ZkKeyStore.driveKey(vault))
        assertEquals(setOf(vault), ZkKeyStore.lockedDrives.value)

        ZkKeyStore.saveAppKey(ByteArrayUtil.getRndByteArray(16))
        ZkKeyStore.openDriveKeys(context())
        assertEquals(setOf(vault), ZkKeyStore.lockedDrives.value, "another app key doesn't open it")
    }

    @Test
    fun aZeroKnowledgeDriveTheAppHasNoCopyForYetIsLocked() = runTest {
        ZkKeyStore.saveAppKey(appKey)
        val filesync = Uuid.random()
        val noCopy = grant(filesync, null).copy(isZeroKnowledge = true).let {
            it.copy(permissionedDrive = it.permissionedDrive.copy(permission = listOf(DrivePermission.Read)))
        }
        val depositOnly = grant(Uuid.random(), null).copy(isZeroKnowledge = true).let {
            it.copy(permissionedDrive = it.permissionedDrive.copy(permission = listOf(DrivePermission.Write)))
        }
        ZkKeyStore.openDriveKeys(SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(listOf(PermissionGroup(driveGrants = listOf(noCopy, depositOnly))))))
        assertTrue(ZkKeyStore.isZeroKnowledge(filesync))
        assertEquals(setOf(filesync), ZkKeyStore.lockedDrives.value, "a write-only grant isn't locked")
    }

    @Test
    fun aKeyHeaderOnAZeroKnowledgeDriveIsLockedWithItsKeyUnderTheFilesIv() = runTest {
        unlockVault()
        val fileKey = KeyHeader.newRandom16()

        val locked = lockKeyHeader(fileKey, vault, sharedSecret, ByteArrayUtil.getRndByteArray(16))
        assertEquals(EncryptionType.ZkDrive, locked.type)
        assertContentEquals(fileKey.iv, locked.iv)
        assertEquals(fileKey, locked.decryptAesToKeyHeader(SecureByteArray(driveKey)))
        assertEquals(fileKey, locked.open(vault, SecureByteArray(sharedSecret)))
        assertTrue(""""type":"zkDrive"""" in OdinSystemSerializer.serialize(locked))

        val elsewhere = lockKeyHeader(fileKey, chat, sharedSecret, ByteArrayUtil.getRndByteArray(16))
        assertEquals(EncryptionType.Aes, elsewhere.type)
        assertEquals(fileKey, elsewhere.open(chat, SecureByteArray(sharedSecret)))
    }

    @Test
    fun aZeroKnowledgeDriveThisDeviceCantOpenRefusesTheSharedSecret() = runTest {
        ZkKeyStore.openDriveKeys(context())
        assertFailsWith<FileDecryptionException.NoDriveKey> {
            lockKeyHeader(KeyHeader.newRandom16(), vault, sharedSecret, ByteArrayUtil.getRndByteArray(16))
        }
    }

    @Test
    fun aZkDriveFileFromTheServerOpensWithTheDriveKey() = runTest {
        unlockVault()
        val fileKey = KeyHeader.newRandom16()
        val keyHeader = lockKeyHeader(fileKey, vault, sharedSecret, ByteArrayUtil.getRndByteArray(16))
        val content = Base64.encode(fileKey.encryptDataAes("""{"name":"passport"}""".encodeToByteArray()))
        val json = """
            {
              "fileId": "${Uuid.random()}",
              "driveId": "$vault",
              "fileState": "active",
              "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "zkDrive", "iv": "${Base64.encode(keyHeader.iv)}", "encryptedAesKey": "${Base64.encode(keyHeader.encryptedAesKey)}" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 1, "content": "$content" } },
              "serverMetadata": {}
            }
        """

        val file = OdinSystemSerializer.deserialize<ServerFile>(json).asHomebaseFile(SecureByteArray(sharedSecret))
        assertEquals(fileKey, file.keyHeader)
        assertEquals("""{"name":"passport"}""", file.fileMetadata.appData.content)
    }

    @Test
    fun aSealedFileFromTheServerOpensWithTheDrivesWriteOnlyKey() = runTest {
        val ecdh = CryptographyProvider.Default.get(ECDH)
        val writeOnly = ecdh.keyPairGenerator(EC.Curve.P384).generateKey()
        val email = Uuid.random()
        val withWriteOnlyKey = DriveGrant(
            permissionedDrive = PermissionedDrive(DriveReference(email.toString(), Uuid.random().toString()), emptyList()),
            zkAppKeyEncryptedStorageKey = Base64.encode(ZkLock.lock(driveKey, appKey)),
            zkStorageKeyEncryptedWriteOnlyPrivateKey = Base64.encode(
                ZkLock.lock(writeOnly.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER.Generic), driveKey)
            ),
        )
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(listOf(PermissionGroup(driveGrants = listOf(withWriteOnlyKey))))))

        val fileKey = KeyHeader.newRandom16()
        val sealed = EncryptedKeyHeader(
            type = EncryptionType.Sealed,
            iv = fileKey.iv,
            encryptedAesKey = ZkSeal.seal(fileKey.combine().toByteArray(), writeOnly.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW.Uncompressed)),
        )
        assertEquals(fileKey, sealed.open(email, SecureByteArray(sharedSecret)))

        ZkKeyStore.clear()
        assertFailsWith<FileDecryptionException.Sealed> { sealed.open(email, SecureByteArray(sharedSecret)) }
    }

    // The golden vector odin-core ClientLockedKeyHeaderVectorTests and odin-js SecurityHelpers.test.ts check: change all three or none.
    private object Golden {
        val driveKey = Base64.decode("AAECAwQFBgcICQoLDA0ODw==")
        val iv = Base64.decode("EBESExQVFhcYGRobHB0eHw==")
        val aesKey = Base64.decode("ICEiIyQlJicoKSorLC0uLw==")
        val zkDriveEncryptedAesKey = Base64.decode("xqE7N4ePW4JvT4FiocjYeQeFPxlO+hclYcV072RPhmMJbAd9FxFTFUuXv4ql/85L")
        val writeOnlyPrivateKeyPkcs8 = Base64.decode(
            "MIG2AgEAMBAGByqGSM49AgEGBSuBBAAiBIGeMIGbAgEBBDCZAel29rv0BgBwa7LGp4+tmSi5g4LlRzkW9/ZLQNgeVdrB44imUOGeaKmn1eiPZsShZANiAATKPHfd0ojszgjchR06XVN2p/iaosbJedgQGD86jcH39CM7EjWiXa6wVTW3cWGdDXwWQYx4NHDg8lIWULARJhvn02W1/eoTtDkhdpQrY6KmVbxpY/ehNZlDlhlh3MntF40="
        )
        val sealedEncryptedAesKey = Base64.decode(
            "ARRSmXQEgEhVDqJf8V4wR/vfRnjuBiMDCgpqQ0EvwP8Sbhg/htjK6DPN0tPu9kf4VKIvY0JpI7ekZehCr+RJr6buacGObBkW+4KXwPFn4aNzze/w+3mTcGuj+8oKsvICcbFc5rPogLwn6Oz/OQuWmSn3xtY70ljeN7b6eV3wkBqmS0sKbr1o/iBvA+hgSlg/4KiDGsTq2pxlrCRLPvr2Vxjk"
        )
    }

    @Test
    fun theGoldenZkDriveAndSealedKeyHeadersOpenToTheSameFileKey() = runTest {
        val fileKey = KeyHeader(Golden.iv, SecureByteArray(Golden.aesKey))
        assertContentEquals(Golden.iv + Golden.aesKey, ZkSeal.open(Golden.sealedEncryptedAesKey, Golden.writeOnlyPrivateKeyPkcs8))
        val zkDrive = EncryptedKeyHeader(type = EncryptionType.ZkDrive, iv = Golden.iv, encryptedAesKey = Golden.zkDriveEncryptedAesKey)
        assertEquals(fileKey, zkDrive.decryptAesToKeyHeader(SecureByteArray(Golden.driveKey)))

        val email = unlockGoldenDrive()
        val sealed = EncryptedKeyHeader(type = EncryptionType.Sealed, iv = Golden.iv, encryptedAesKey = Golden.sealedEncryptedAesKey)
        assertEquals(fileKey, sealed.open(email, SecureByteArray(sharedSecret)))
        assertEquals(fileKey, zkDrive.open(email, SecureByteArray(sharedSecret)))
    }

    private suspend fun unlockGoldenDrive(drive: Uuid = Uuid.random()): Uuid {
        val grant = DriveGrant(
            permissionedDrive = PermissionedDrive(DriveReference(drive.toString(), Uuid.random().toString()), emptyList()),
            zkAppKeyEncryptedStorageKey = Base64.encode(ZkLock.lock(Golden.driveKey, appKey)),
            zkStorageKeyEncryptedWriteOnlyPrivateKey = Base64.encode(ZkLock.lock(Golden.writeOnlyPrivateKeyPkcs8, Golden.driveKey)),
        )
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(SecurityContext(CallerContext(securityLevel = "app"), PermissionContext(listOf(PermissionGroup(driveGrants = listOf(grant))))))
        return drive
    }

    @Test
    fun theNotificationExtensionOpensBothKeyHeadersWithOnlyTheSharedKeys() = runTest {
        val chatDrive = unlockGoldenDrive(SystemDriveConstants.chatDrive.alias)
        val shared = assertNotNull(ChatDriveKeys.held())
        ZkKeyStore.clear()

        val fileKey = KeyHeader(Golden.iv, SecureByteArray(Golden.aesKey))
        val sealed = EncryptedKeyHeader(type = EncryptionType.Sealed, iv = Golden.iv, encryptedAesKey = Golden.sealedEncryptedAesKey)
        val zkDrive = EncryptedKeyHeader(type = EncryptionType.ZkDrive, iv = Golden.iv, encryptedAesKey = Golden.zkDriveEncryptedAesKey)
        assertEquals(fileKey, sealed.open(chatDrive, SecureByteArray(sharedSecret), keys = shared))
        assertEquals(fileKey, zkDrive.open(chatDrive, SecureByteArray(sharedSecret), keys = shared))
        assertFailsWith<FileDecryptionException.NoDriveKey> { zkDrive.open(vault, SecureByteArray(sharedSecret), keys = shared) }
    }

    @Test
    fun onlyAPrivateChatDrivesKeysAreHeldForTheNotificationExtension() = runTest {
        unlockGoldenDrive()
        assertNull(ChatDriveKeys.held(), "another drive's keys")

        unlockGoldenDrive(SystemDriveConstants.chatDrive.alias)
        assertNotNull(ChatDriveKeys.held())

        val timesOpened = ZkKeyStore.timesOpened.value
        ZkKeyStore.openDriveKeys(context())
        assertNull(ChatDriveKeys.held(), "the Chat drive is no longer private")
        assertEquals(timesOpened + 1, ZkKeyStore.timesOpened.value)
    }

    // odin-core's ATransformOpensTheSealedKeyHeaderAndLocksItsFileKeyWithTheDriveKey pins the same bytes.
    @Test
    fun theGoldenSealedKeyHeaderTransformsIntoTheGoldenZkDriveOne() = runTest {
        val drive = unlockGoldenDrive()
        val sealed = EncryptedKeyHeader(type = EncryptionType.Sealed, iv = Golden.iv, encryptedAesKey = Golden.sealedEncryptedAesKey)

        val zkDrive = sealed.zkDriveFormOf(sealed.open(drive, SecureByteArray(sharedSecret)), drive)

        assertEquals(EncryptionType.ZkDrive, zkDrive.type)
        assertEquals(1, zkDrive.encryptionVersion)
        assertContentEquals(Golden.iv, zkDrive.iv)
        assertContentEquals(Golden.zkDriveEncryptedAesKey, zkDrive.encryptedAesKey)
    }

    @Test
    fun aSealedHeaderWhoseIvIsntTheSealedOneIsNotTransformed() = runTest {
        val drive = unlockGoldenDrive()
        val otherIv = Golden.iv.copyOf().also { it[0] = 0 }
        val sealed = EncryptedKeyHeader(type = EncryptionType.Sealed, iv = otherIv, encryptedAesKey = Golden.sealedEncryptedAesKey)

        assertFailsWith<IllegalStateException> { sealed.zkDriveFormOf(sealed.open(drive, SecureByteArray(sharedSecret)), drive) }
    }

    @Test
    fun aFileArrivingSealedHandsItsDriveKeyHeaderToTheOutbox() = runTest {
        val drive = unlockGoldenDrive()
        val handed = mutableListOf<SealedKeyHeader>()
        SealedKeyHeaders.sink = { handed += it }
        val fileId = Uuid.random()
        val versionTag = Uuid.random()
        val fileKey = KeyHeader(Golden.iv, SecureByteArray(Golden.aesKey))
        val json = """
            {
              "fileId": "$fileId", "driveId": "$drive", "fileState": "active", "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "sealed", "iv": "${Base64.encode(Golden.iv)}", "encryptedAesKey": "${Base64.encode(Golden.sealedEncryptedAesKey)}" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "$versionTag", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 1, "content": "${Base64.encode(fileKey.encryptDataAes("{}".encodeToByteArray()))}" } },
              "serverMetadata": {}
            }
        """
        val queries = offlineQueries()

        val file = queries.mapQueryBatchResponse("""{"searchResults":[$json]}""", SecureByteArray(sharedSecret)).searchResults.single()

        assertEquals("{}", file.fileMetadata.appData.content)
        val (handedDrive, transform) = handed.single()
        assertEquals(drive, handedDrive)
        assertEquals(fileId, transform.fileId)
        assertEquals(versionTag, transform.versionTag)
        assertContentEquals(Golden.zkDriveEncryptedAesKey, transform.keyHeader.encryptedAesKey)
    }

    @Test
    fun aCommentWithItsFilesKeySendsItsOwnIvAndNoKey() = runTest {
        unlockVault()
        val comment = KeyHeader(ByteArrayUtil.getRndByteArray(16), KeyHeader.newRandom16().aesKey)

        val locked = lockKeyHeader(comment, vault, sharedSecret, ByteArrayUtil.getRndByteArray(16), withCommentedFileKey = true)
        assertEquals(EncryptionType.FileKey, locked.type)
        assertEquals(1, locked.encryptionVersion)
        assertContentEquals(comment.iv, locked.iv)
        assertEquals(0, locked.encryptedAesKey.size)
        assertTrue(""""type":"fileKey"""" in OdinSystemSerializer.serialize(locked))
    }

    @Test
    fun aCommentFromTheServerOpensWithTheKeyOfTheFileItCommentsOn() = runTest {
        val file = KeyHeader.newRandom16()
        val iv = ByteArrayUtil.getRndByteArray(16)
        val content = Base64.encode(KeyHeader(iv, file.aesKey).encryptDataAes("""{"body":"nice"}""".encodeToByteArray()))
        val json = """
            {
              "fileId": "${Uuid.random()}",
              "driveId": "$vault",
              "fileState": "active",
              "fileSystemType": "comment",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "fileKey", "iv": "${Base64.encode(iv)}", "encryptedAesKey": "" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 801, "content": "$content" } },
              "serverMetadata": {}
            }
        """
        val serverFile = OdinSystemSerializer.deserialize<ServerFile>(json)

        assertEquals("""{"body":"nice"}""", serverFile.asHomebaseFile(SecureByteArray(sharedSecret), { _, _, _, _ -> file.aesKey }).fileMetadata.appData.content)
        assertFailsWith<FileDecryptionException.KeyHeaderDecryptionFailed> { serverFile.asHomebaseFile(SecureByteArray(sharedSecret)) }
    }

    @Test
    fun aDepositIsSealedToTheRecipientsDriveSoOnlyItsKeyOpensIt() = runTest {
        val fileKey = KeyHeader.newRandom16()
        val point = ShareKeys.pointOfJwk(
            """{"kty":"EC","crv":"P-384","x":"yjx33dKI7M4I3IUdOl1Tdqf4mqLGyXnYEBg_Oo3B9_QjOxI1ol2usFU1t3FhnQ18","y":"FkGMeDRw4PJSFlCwESYb59Nltf3qE7Q5IXaUK2OiplW8aWP3oTWZQ5YZYdzJ7ReN"}"""
        )

        val locked = lockKeyHeader(fileKey, SystemDriveConstants.transientTempDrive.alias, sharedSecret, ByteArrayUtil.getRndByteArray(16), sealedTo = point)

        assertEquals(EncryptionType.Sealed, locked.type)
        assertContentEquals(fileKey.iv, locked.iv)
        assertContentEquals(fileKey.iv + fileKey.aesKey.toByteArray(), ZkSeal.open(locked.encryptedAesKey, Golden.writeOnlyPrivateKeyPkcs8))
    }

    @Test
    fun aFileSharedWithTheReaderOpensWithTheKeyItsShareUnlocks() = runTest {
        val owner = Uuid.random()
        val fileId = Uuid.random()
        val circleId = Uuid.random()
        val circleKey = ShareKeys.newCircleKey()
        val file = KeyHeader.newRandom16()
        val locked = ShareKeys.lockFileKey(circleKey, file.aesKey.toByteArray(), owner, fileId, circleId)
        val content = Base64.encode(file.encryptDataAes("""{"name":"plan.pdf"}""".encodeToByteArray()))
        val json = """
            {
              "fileId": "$fileId", "driveId": "$owner", "fileState": "active", "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "share", "iv": "${Base64.encode(file.iv)}", "encryptedAesKey": "${Base64.encode(locked)}" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 7102, "content": "$content" } },
              "serverMetadata": {},
              "shares": [{ "circleId": "$circleId", "permissions": "read", "created": 1, "modified": 1 }]
            }
        """
        val byShare = ExternalFileKey { id, globalTransitId, shares, lockedFileKey ->
            ShareKeys.openFileKey(circleKey, lockedFileKey, owner, id, globalTransitId, shares.single().circleId).toSecureByteArray()
        }
        val queries = offlineQueries()

        val shared = queries.mapQueryBatchResponse("""{"searchResults":[$json]}""", SecureByteArray(sharedSecret), byShare).searchResults.single()

        assertEquals("""{"name":"plan.pdf"}""", shared.fileMetadata.appData.content)
    }

    @Test
    fun aSharedFileWhoseKeyWontOpenIsLeftOutNotThePage() = runTest {
        val owner = Uuid.random()
        val file = KeyHeader.newRandom16()
        suspend fun json(fileId: Uuid, name: String) = """
            {
              "fileId": "$fileId", "driveId": "$owner", "fileState": "active", "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": 1, "type": "share", "iv": "${Base64.encode(file.iv)}", "encryptedAesKey": "AAAA" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 7102, "content": "${Base64.encode(file.encryptDataAes(name.encodeToByteArray()))}" } },
              "serverMetadata": {},
              "shares": [{ "circleId": "${Uuid.random()}", "permissions": "read", "created": 1, "modified": 1 }]
            }
        """
        val opens = Uuid.random()
        val byShare = ExternalFileKey { id, _, _, _ -> if (id == opens) file.aesKey else null }
        val queries = offlineQueries()

        val page = queries.mapQueryBatchResponse("""{"searchResults":[${json(opens, "plan.pdf")},${json(Uuid.random(), "other.pdf")}]}""", SecureByteArray(sharedSecret), byShare)

        assertEquals(listOf("plan.pdf"), page.searchResults.map { it.fileMetadata.appData.content })

        // Only a withheld key leaves a file out; any other failure still fails the page.
        val broken = ExternalFileKey { _, _, _, _ -> error("the owner's server is down") }
        assertFailsWith<FileDecryptionException> {
            queries.mapQueryBatchResponse("""{"searchResults":[${json(opens, "plan.pdf")}]}""", SecureByteArray(sharedSecret), broken)
        }
    }

    private fun offlineQueries() = DriveQueryProvider(HttpClient(MockEngine { error("no requests") }), CredentialsManager())

    /** A vault file as the server returns it, its key header locked with [lockedWith]. */
    private suspend fun vaultFile(name: String, lockedWith: ByteArray = driveKey, version: Int = 1): String {
        val fileKey = KeyHeader.newRandom16()
        val keyHeader = EncryptedKeyHeader.encryptKeyHeaderAes(fileKey, fileKey.iv, SecureByteArray(lockedWith.copyOf()))
        return """
            {
              "fileId": "${Uuid.random()}", "driveId": "$vault", "fileState": "active", "fileSystemType": "standard",
              "sharedSecretEncryptedKeyHeader": { "encryptionVersion": $version, "type": "zkDrive", "iv": "${Base64.encode(keyHeader.iv)}", "encryptedAesKey": "${Base64.encode(keyHeader.encryptedAesKey)}" },
              "fileMetadata": { "isEncrypted": true, "versionTag": "${Uuid.random()}", "appData": { "uniqueId": "${Uuid.random()}", "fileType": 1, "content": "${Base64.encode(fileKey.encryptDataAes(name.encodeToByteArray()))}" } },
              "serverMetadata": {}
            }
        """
    }

    private suspend fun synced(vararg files: String) =
        offlineQueries().mapQueryBatchResponse("""{"searchResults":[${files.joinToString(",")}]}""", SecureByteArray(sharedSecret), skipUnreadable = true)

    @Test
    fun aSyncSkipsAFileLockedWithAnotherKeyAndKeepsTheRest() = runTest {
        unlockVault()
        val stray = vaultFile("stray", lockedWith = ByteArrayUtil.getRndByteArray(16))

        assertEquals(listOf("passport", "licence"), synced(vaultFile("passport"), stray, vaultFile("licence")).searchResults.map { it.fileMetadata.appData.content })
        assertFailsWith<FileDecryptionException>("any other query still fails") {
            offlineQueries().mapQueryBatchResponse("""{"searchResults":[$stray]}""", SecureByteArray(sharedSecret))
        }
    }

    @Test
    fun aSyncStillFailsWhileTheDriveKeyHasntArrived() = runTest {
        ZkKeyStore.openDriveKeys(context())
        // Skipped, a fresh login would read every zero-knowledge file twice: before its key arrives and after.
        val failure = assertFailsWith<FileDecryptionException.KeyHeaderDecryptionFailed> { synced(vaultFile("passport")) }
        // The missing key arrives wrapped: a reader asks with isMissingDriveKey, never by the outer type.
        assertTrue(failure.isMissingDriveKey())
    }

    @Test
    fun aSyncStillFailsOnAKeyHeaderInANewerFormat() = runTest {
        unlockVault()
        // An app update may read it; skipped, the cursor would be past it for good.
        assertFailsWith<FileDecryptionException.KeyHeaderDecryptionFailed> { synced(vaultFile("passport", version = 2)) }
    }

    @Test
    fun aSyncStillFailsOnARowThatWontDecodeAtAll() = runTest {
        unlockVault()
        assertFailsWith<IllegalStateException> { synced("""{"fileId":{}}""") }
    }

    @Test
    fun theSyncsSharedRequestSkipsTooSoOneDrivesFileCantFailTheOthers() = runTest {
        unlockVault()
        val credentials = CredentialsManager()
        credentials.setActiveCredentials(ApiCredentials.create(OdinId("test.homebase.id"), "token", SecureByteArray(sharedSecret.copyOf())))
        fun section(name: String, file: String) =
            """{"name":"$name","invalidDrive":false,"status":"ok","queryTime":0,"includeMetadataHeader":true,"cursorState":"c","hasMoreRows":false,"searchResults":[$file]}"""
        val body = """{"results":[${section("photos", vaultFile("stray", lockedWith = ByteArrayUtil.getRndByteArray(16)))},${section("chat", vaultFile("licence"))}]}"""
        val queries = DriveQueryProvider(HttpClient(MockEngine { respond(body, HttpStatusCode.OK) }), credentials)

        val results = queries.queryBatchCollection(QueryBatchCollectionRequest(queries = emptyList(), maxRecords = 10), skipUnreadable = true)
            .results.associateBy { it.name }

        assertEquals(emptyList(), results.getValue("photos").searchResults)
        assertEquals(listOf("licence"), results.getValue("chat").searchResults.map { it.fileMetadata.appData.content })
    }

    private suspend fun unlockVault() {
        ZkKeyStore.saveAppKey(appKey)
        ZkKeyStore.openDriveKeys(context())
    }
}
