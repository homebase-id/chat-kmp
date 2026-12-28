package id.homebase.api.client.drives.files

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import id.homebase.api.client.KeyHeader
import id.homebase.api.client.NetworkException
import id.homebase.api.client.drives.SystemDriveConstants
import id.homebase.api.client.drives.upload.FileUpdateInstructionSet
import id.homebase.api.client.drives.upload.TransitOptions
import id.homebase.api.client.drives.upload.UpdateFileByUniqueIdRequest
import id.homebase.api.client.drives.upload.UpdateLocale
import id.homebase.api.client.drives.upload.UpdateManifest
import id.homebase.api.client.drives.upload.UploadAppFileMetaData
import id.homebase.api.client.drives.upload.UploadFileMetadata
import id.homebase.api.client.drives.upload.UploadFileRequest
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.contacts.PublicKey
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.EncryptionType
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.crypto.newP384Point as point
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.uuid.Uuid

class RecipientSealsTest {

    private val chat = SystemDriveConstants.chatDrive.alias
    private val sam = OdinId("sam.dotyou.cloud")
    private val merry = OdinId("merry.dotyou.cloud")
    private val pippin = OdinId("pippin.dotyou.cloud")

    private suspend fun keyPair() = CryptographyProvider.Default.get(ECDH).keyPairGenerator(EC.Curve.P384).generateKey()

    private fun ready(point: ByteArray) = PeerKey.Ready(PublicKey("P-384", point, ""), isZeroKnowledge = false, sharingModel = null)

    private fun message(recipients: List<OdinId>, isEncrypted: Boolean = true) = UploadFileRequest(
        driveId = chat,
        keyHeader = KeyHeader.newRandom16(),
        metadata = UploadFileMetadata(allowDistribution = true, isEncrypted = isEncrypted, appData = UploadAppFileMetaData(fileType = 7878)),
        transitOptions = TransitOptions(recipients = recipients),
    )

    @Test
    fun eachRecipientGetsTheKeySealedToTheirDrive() = runTest {
        val samKeys = keyPair()
        val merryPoint = point()
        val asked = mutableListOf<List<OdinId>>()
        val seals = RecipientSeals { recipients ->
            asked += recipients
            mapOf(sam to ready(samKeys.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)), merry to ready(merryPoint))
        }
        val fileKey = KeyHeader.newRandom16()

        val sealed = seals.seal(chat, listOf(sam, merry), fileKey)!!

        assertEquals(listOf(listOf(sam, merry)), asked)
        assertEquals(listOf(sam, merry), sealed.keys.toList())
        val samHeader = sealed.getValue(sam)
        assertEquals(EncryptionType.Sealed, samHeader.type)
        assertContentEquals(fileKey.iv, samHeader.iv)
        val opened = ZkSeal.open(samHeader.encryptedAesKey, samKeys.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER.Generic))
        assertContentEquals(fileKey.iv + fileKey.aesKey.toByteArray(), opened)
    }

    @Test
    fun aRecipientWhoseKeyCannotBeHadIsStillNamed_andTheOthersAreSealedTo() = runTest {
        val samPoint = point()

        listOf(PeerKey.NoDrive, PeerKey.Unsupported, PeerKey.Unknown(null)).forEach { pippins ->
            val sent = message(listOf(sam, pippin, sam)).sealedForRecipients(RecipientSeals { mapOf(sam to ready(samPoint), pippin to pippins) }).transitOptions!!
            assertEquals(listOf(sam, pippin), sent.recipients, "$pippins")
            assertEquals(setOf(sam), sent.recipientKeyHeaders!!.keys, "$pippins")
        }
        val nobodys = message(listOf(pippin)).sealedForRecipients(RecipientSeals { mapOf(pippin to PeerKey.NoDrive) }).transitOptions!!
        assertEquals(listOf(pippin), nobodys.recipients)
        assertEquals(emptyMap(), nobodys.recipientKeyHeaders)
    }

    @Test
    fun ourOwnDroppedConnectionFailsTheSend_soItIsTriedAgain() = runTest {
        val dropped = NetworkException(IllegalStateException("no network"))
        val seals = RecipientSeals { mapOf(sam to ready(point()), pippin to PeerKey.Unknown(dropped)) }

        assertSame(dropped, assertFailsWith<NetworkException> { message(listOf(sam, pippin)).sealedForRecipients(seals) })
    }

    @Test
    fun nothingIsSealedOrAskedForFromAnotherDrive_orUnencrypted() = runTest {
        assertNull(RecipientSeals { error("not asked") }.seal(Uuid.random(), listOf(sam), KeyHeader.newRandom16()))
        val plain = message(listOf(sam), isEncrypted = false)
        assertEquals(plain, plain.sealedForRecipients(RecipientSeals { error("not asked") }), "an unencrypted file has no key to seal")
    }

    @Test
    fun anUploadCarriesASealForEachRecipient() = runTest {
        val points = listOf(sam, merry).associateWith { ready(point()) }

        val sent = message(listOf(sam, merry)).sealedForRecipients(RecipientSeals { points }).transitOptions!!

        assertEquals(listOf(sam, merry), sent.recipients)
        assertEquals(setOf(sam, merry), sent.recipientKeyHeaders!!.keys)
    }

    @Test
    fun anEditIsSealedUnderItsOwnKeyHeader() = runTest {
        val samPoint = point()
        val edit = UpdateFileByUniqueIdRequest(
            driveId = chat,
            uniqueId = Uuid.random(),
            keyHeader = KeyHeader.newRandom16(),
            instructions = FileUpdateInstructionSet(ByteArray(16), UpdateLocale.Local, listOf(sam), UpdateManifest(emptyList())),
            metadata = UploadFileMetadata(allowDistribution = true, isEncrypted = true, appData = UploadAppFileMetaData(fileType = 7878)),
        )

        val sent = edit.sealedForRecipients(RecipientSeals { mapOf(sam to ready(samPoint)) }).instructions

        assertEquals(listOf(sam), sent.recipients)
        assertContentEquals(edit.keyHeader!!.iv, sent.recipientKeyHeaders!!.getValue(sam).iv)
        val unsealed = edit.sealedForRecipients(RecipientSeals { mapOf(sam to PeerKey.Unknown(null)) }).instructions
        assertEquals(listOf(sam), unsealed.recipients)
        assertEquals(emptyMap(), unsealed.recipientKeyHeaders)
    }
}
