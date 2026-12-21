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

/** A Chat send seals its key to each recipient's own Chat drive; one whose key can't be had is left out. */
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
        val asked = mutableListOf<String>()
        val seals = RecipientSeals(driveKey = { recipient, app, drive ->
            asked += "$recipient $app/$drive"
            points[recipient] ?: error("$recipient has no drive key")
        }, enabled = true)
        val fileKey = KeyHeader.newRandom16()

        val sealed = seals.seal(chat, listOf(sam, merry, pippin, sam), fileKey)!!

        assertEquals(listOf(sam, merry), sealed.keys.toList(), "pippin has no key, and sam is named once")
        val samHeader = sealed.getValue(sam)
        assertEquals(EncryptionType.Sealed, samHeader.type)
        assertContentEquals(fileKey.iv, samHeader.iv)
        val opened = ZkSeal.open(samHeader.encryptedAesKey, samKeys.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER.Generic))
        assertContentEquals(fileKey.iv + fileKey.aesKey.toByteArray(), opened)
        assertEquals(setOf("sam.dotyou.cloud chat/chat", "merry.dotyou.cloud chat/chat", "pippin.dotyou.cloud chat/chat"), asked.toSet())

        seals.seal(chat, listOf(sam, merry), KeyHeader.newRandom16())
        assertEquals(3, asked.size, "a key fetched once is kept")
    }

    @Test
    fun offOrFromAnotherDriveNothingIsSealed() = runTest {
        val never = { _: OdinId, _: String, _: String -> error("not asked") }
        assertNull(RecipientSeals(driveKey = { r, a, d -> never(r, a, d) }, enabled = false).seal(chat, listOf(sam), KeyHeader.newRandom16()))
        assertNull(RecipientSeals(driveKey = { r, a, d -> never(r, a, d) }, enabled = true).seal(Uuid.random(), listOf(sam), KeyHeader.newRandom16()))
    }

    @Test
    fun anUploadSendsOnlyToWhoItSealedFor() = runTest {
        val point = keyPair().publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        val seals = RecipientSeals(driveKey = { recipient, _, _ -> if (recipient == sam) point else error("no key") }, enabled = true)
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
