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
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkSeal
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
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
        val merryKeys = keyPair()
        val points = mapOf(
            sam to samKeys.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW),
            merry to merryKeys.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW),
        )
        val asked = mutableListOf<OdinId>()
        val seals = RecipientSeals { recipient ->
            asked += recipient
            points[recipient] ?: error("$recipient has no drive key")
        }
        val fileKey = KeyHeader.newRandom16()

        val sealed = seals.seal(chat, listOf(sam, merry, pippin, sam), fileKey)!!

        assertEquals(listOf(sam, merry), sealed.keys.toList(), "pippin has no key, and sam is named once")
        val samHeader = sealed.getValue(sam)
        assertEquals(EncryptionType.Sealed, samHeader.type)
        assertContentEquals(fileKey.iv, samHeader.iv)
        val opened = ZkSeal.open(samHeader.encryptedAesKey, samKeys.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER.Generic))
        assertContentEquals(fileKey.iv + fileKey.aesKey.toByteArray(), opened)
        assertEquals(setOf(sam, merry, pippin), asked.toSet())

        seals.seal(chat, listOf(sam, merry), KeyHeader.newRandom16())
        assertEquals(3, asked.size, "a key fetched once is kept")
    }

    @Test
    fun aSendFromAnotherDriveIsNotSealed() = runTest {
        assertNull(RecipientSeals { error("not asked") }.seal(Uuid.random(), listOf(sam), KeyHeader.newRandom16()))
    }

    @Test
    fun anUploadSendsOnlyToWhoItSealedFor() = runTest {
        val point = keyPair().publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        val seals = RecipientSeals { recipient -> if (recipient == sam) point else error("no key") }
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
