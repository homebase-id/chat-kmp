package id.homebase.api.client.drives.files

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import id.homebase.api.client.KeyHeader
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
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource
import kotlin.uuid.Uuid

class RecipientSealsTest {

    private val chat = SystemDriveConstants.chatDrive.alias
    private val sam = OdinId("sam.dotyou.cloud")
    private val merry = OdinId("merry.dotyou.cloud")
    private val pippin = OdinId("pippin.dotyou.cloud")

    private suspend fun keyPair() = CryptographyProvider.Default.get(ECDH).keyPairGenerator(EC.Curve.P384).generateKey()

    private fun ready(point: ByteArray) = PeerKey.Ready(PublicKey("P-384", point, ""), isZeroKnowledge = false, sharingModel = null)

    private fun seals(keysOf: suspend (List<OdinId>) -> Map<OdinId, PeerKey>) = RecipientSeals(keysOf)

    private suspend fun point() = keyPair().publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)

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
        val seals = seals { recipients ->
            asked += recipients
            mapOf(sam to ready(samKeys.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)), merry to ready(merryPoint))
        }
        val fileKey = KeyHeader.newRandom16()

        val sealed = seals.seal(chat, listOf(sam, merry, sam), fileKey)!!

        assertEquals(listOf(listOf(sam, merry)), asked, "sam is asked for once")
        assertEquals(listOf(sam, merry), sealed.keys.toList())
        val samHeader = sealed.getValue(sam)
        assertEquals(EncryptionType.Sealed, samHeader.type)
        assertContentEquals(fileKey.iv, samHeader.iv)
        val opened = ZkSeal.open(samHeader.encryptedAesKey, samKeys.privateKey.encodeToByteArray(EC.PrivateKey.Format.DER.Generic))
        assertContentEquals(fileKey.iv + fileKey.aesKey.toByteArray(), opened)
    }

    @Test
    fun aSendWithARecipientWhoseKeyCannotBeHadGoesUnsealedToEveryone() = runTest {
        val samPoint = point()
        val request = message(listOf(sam, pippin))

        listOf(PeerKey.NoDrive, PeerKey.Unsupported, PeerKey.Unknown(null)).forEach { pippins ->
            assertEquals(request, request.sealedForRecipients(seals { mapOf(sam to ready(samPoint), pippin to pippins) }), "$pippins")
        }
    }

    @Test
    fun aRecipientWithoutAKeyIsAskedForAgainOnlyAfterFiveMinutes() = runTest {
        val time = TestTimeSource()
        var asked = 0
        var pippins: PeerKey = PeerKey.Unknown(null)
        val both = listOf(sam, pippin)
        val seals = RecipientSeals(time) { recipients ->
            asked++
            recipients.associateWith { if (it == pippin) pippins else ready(point()) }
        }

        assertNull(seals.seal(chat, both, KeyHeader.newRandom16()))
        pippins = ready(point())
        time += 5.minutes - 1.seconds
        assertNull(seals.seal(chat, both, KeyHeader.newRandom16()))
        assertEquals(1, asked, "pippin was asked for a moment ago")
        assertEquals(setOf(sam), seals.seal(chat, listOf(sam), KeyHeader.newRandom16())!!.keys, "a chat without pippin is sealed as before")

        time += 1.seconds
        assertEquals(setOf(sam, pippin), seals.seal(chat, both, KeyHeader.newRandom16())!!.keys)
    }

    @Test
    fun nothingIsSealedOrAskedForFromAnotherDrive_orUnencrypted() = runTest {
        assertNull(seals { error("not asked") }.seal(Uuid.random(), listOf(sam), KeyHeader.newRandom16()))
        val plain = message(listOf(sam), isEncrypted = false)
        assertEquals(plain, plain.sealedForRecipients(seals { error("not asked") }), "an unencrypted file has no key to seal")
    }

    @Test
    fun anUploadCarriesASealForEachRecipient() = runTest {
        val points = listOf(sam, merry).associateWith { ready(point()) }

        val sent = message(listOf(sam, merry)).sealedForRecipients(seals { points }).transitOptions!!

        assertEquals(listOf(sam, merry), sent.recipients)
        assertEquals(setOf(sam, merry), sent.recipientKeyHeaders!!.keys)
    }

    @Test
    fun anEditIsSealedUnderItsOwnKeyHeader_orGoesUnsealedToEveryone() = runTest {
        val samPoint = point()
        val edit = UpdateFileByUniqueIdRequest(
            driveId = chat,
            uniqueId = Uuid.random(),
            keyHeader = KeyHeader.newRandom16(),
            instructions = FileUpdateInstructionSet(ByteArray(16), UpdateLocale.Local, listOf(sam), UpdateManifest(emptyList())),
            metadata = UploadFileMetadata(allowDistribution = true, isEncrypted = true, appData = UploadAppFileMetaData(fileType = 7878)),
        )

        val sent = edit.sealedForRecipients(seals { mapOf(sam to ready(samPoint)) }).instructions

        assertEquals(listOf(sam), sent.recipients)
        assertContentEquals(edit.keyHeader!!.iv, sent.recipientKeyHeaders!!.getValue(sam).iv)
        assertEquals(edit, edit.sealedForRecipients(seals { mapOf(sam to PeerKey.Unknown(null)) }))
    }
}
