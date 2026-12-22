package id.homebase.api.client.drives.files

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.contacts.PublicKey
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkSeal
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.uuid.Uuid

class RecipientSealsTest {

    private val chat = SystemDriveConstants.chatDrive.alias
    private val sam = OdinId("sam.dotyou.cloud")
    private val merry = OdinId("merry.dotyou.cloud")
    private val pippin = OdinId("pippin.dotyou.cloud")

    private suspend fun keyPair() = CryptographyProvider.Default.get(ECDH).keyPairGenerator(EC.Curve.P384).generateKey()

    @Test
    fun eachRecipientGetsTheKeySealedToTheirDrive_andOneWithoutAKeyIsLeftOut() = runTest {
        val samKeys = keyPair()
        val merryPoint = keyPair().publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        val asked = mutableListOf<List<OdinId>>()
        val seals = RecipientSeals { recipients ->
            asked += recipients
            mapOf(
                sam to PeerKey.Ready(PublicKey("P-384", samKeys.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW), ""), isZeroKnowledge = false, sharingModel = null),
                merry to PeerKey.Ready(PublicKey("P-384", merryPoint, ""), isZeroKnowledge = false, sharingModel = null),
                pippin to PeerKey.Unknown(null),
            )
        }
        val fileKey = KeyHeader.newRandom16()

        val sealed = seals.seal(chat, listOf(sam, merry, pippin, sam), fileKey)!!

        assertEquals(listOf(listOf(sam, merry, pippin)), asked, "sam is asked for once")
        assertEquals(listOf(sam, merry), sealed.keys.toList(), "pippin's server didn't answer")
        val samHeader = sealed.getValue(sam)
        assertEquals(EncryptionType.Sealed, samHeader.type)
        assertContentEquals(fileKey.iv, samHeader.iv)
        val opened = ZkSeal.open(samHeader.encryptedAesKey, samKeys.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER.Generic))
        assertContentEquals(fileKey.iv + fileKey.aesKey.toByteArray(), opened)
    }

    @Test
    fun withNobodySealedForTheSendIsTriedAgainOnlyIfAServerDidNotAnswer() = runTest {
        val unreachable = RecipientSeals { mapOf(sam to PeerKey.NoDrive, merry to PeerKey.Unknown(null)) }
        assertFailsWith<RecipientKeysUnreachable> { unreachable.seal(chat, listOf(sam, merry), KeyHeader.newRandom16()) }

        val noDrives = RecipientSeals { mapOf(sam to PeerKey.NoDrive, merry to PeerKey.Unsupported) }
        assertEquals(emptyMap(), noDrives.seal(chat, listOf(sam, merry), KeyHeader.newRandom16()))
    }

    @Test
    fun aSendFromAnotherDriveIsNotSealed() = runTest {
        assertNull(RecipientSeals { error("not asked") }.seal(Uuid.random(), listOf(sam), KeyHeader.newRandom16()))
    }

    @Test
    fun anUploadSendsOnlyToWhoItSealedFor() = runTest {
        val point = keyPair().publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        val seals = RecipientSeals { mapOf(sam to PeerKey.Ready(PublicKey("P-384", point, ""), isZeroKnowledge = false, sharingModel = null), pippin to PeerKey.NoDrive) }
        val request = UploadFileRequest(
            driveId = chat,
            keyHeader = KeyHeader.newRandom16(),
            metadata = UploadFileMetadata(allowDistribution = true, isEncrypted = true, appData = UploadAppFileMetaData(fileType = 7878)),
            transitOptions = TransitOptions(recipients = listOf(sam, pippin)),
        )

        val sent = request.sealedForRecipients(seals).transitOptions!!

        assertEquals(listOf(sam), sent.recipients)
        assertEquals(setOf(sam), sent.recipientKeyHeaders!!.keys)
        val plain = request.copy(metadata = request.metadata.copy(isEncrypted = false))
        assertEquals(plain, plain.sealedForRecipients(seals), "an unencrypted file has no key to seal")
    }
}
