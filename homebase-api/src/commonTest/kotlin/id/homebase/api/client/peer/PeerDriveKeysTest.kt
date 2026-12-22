package id.homebase.api.client.peer

import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ServerException
import id.homebase.api.client.contacts.PeerDrive
import id.homebase.api.client.contacts.PeerKey
import id.homebase.api.client.contacts.privateOnly
import id.homebase.api.common.OdinId
import id.homebase.api.crypto.ZkSeal
import id.homebase.api.crypto.jwkOf
import id.homebase.api.crypto.newP384Point
import kotlinx.coroutines.test.runTest
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

class PeerDriveKeysTest {

    private val sam = OdinId("sam.dotyou.cloud")
    private val merry = OdinId("merry.dotyou.cloud")
    private val pippin = OdinId("pippin.dotyou.cloud")
    private val rosie = OdinId("rosie.dotyou.cloud")
    private val lobelia = OdinId("lobelia.dotyou.cloud")
    private val bilbo = OdinId("bilbo.dotyou.cloud")
    private val ted = OdinId("ted.dotyou.cloud")
    private val offCurve = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(ByteArray(48) { 1 }).let {
        """{"kty":"EC","crv":"P-384","x":"$it","y":"$it"}"""
    }

    private suspend fun jwkAndPoint(): Pair<String, ByteArray> = newP384Point().let { jwkOf(it) to it }

    @Test
    fun lookupTellsNoDriveAndABadKeyFromAServerThatDidNotAnswer_andKeepsOnlyWhatItGot() = runTest {
        val (jwk, point) = jwkAndPoint()
        val asked = mutableListOf<OdinId>()
        val keys = PeerDriveKeys { member, _, _ ->
            asked += member
            when (member) {
                sam -> DrivePublicKey(jwk, isZeroKnowledge = true, sharingModel = "collaborative")
                merry -> throw NotFoundException()
                pippin -> throw ServerException(503, null, null)
                lobelia -> throw NotFoundException(fromIdentity = false)
                bilbo -> throw ClientException(400, OdinClientErrorCode.RemoteServerOfflineOrUnavailable, "offline", null, ProblemDetails(status = 400))
                ted -> DrivePublicKey(offCurve)
                else -> DrivePublicKey("""{"kty":"EC","crv":"P-384","x":"AA","y":"AA"}""")
            }
        }
        val everyone = listOf(sam, merry, pippin, rosie, lobelia, bilbo, ted)

        val found = everyone.associateWith { keys.lookup(it, PeerDrive.Chat) }

        val ready = assertIs<PeerKey.Ready>(found.getValue(sam))
        assertContentEquals(point, ready.key.bytes)
        assertEquals(ZkSeal.driveKeyId(point), ready.key.keyId)
        assertEquals(true, ready.isZeroKnowledge)
        assertEquals("collaborative", ready.sharingModel)
        assertEquals(PeerKey.NoDrive, found.getValue(merry), "their own server says there's no drive")
        assertIs<PeerKey.Unknown>(found.getValue(pippin))
        assertEquals(PeerKey.Unsupported, found.getValue(rosie), "a short key")
        assertIs<PeerKey.Unknown>(found.getValue(lobelia), "a 404 from something in front of the identity")
        assertIs<PeerKey.Unknown>(found.getValue(bilbo), "our server's 400 for a peer it can't reach")
        assertEquals(PeerKey.Unsupported, found.getValue(ted), "a point off the curve")

        everyone.forEach { keys.lookup(it, PeerDrive.Chat) }
        assertEquals(everyone + (everyone - sam), asked, "only sam's key is kept")

        keys.forget(sam)
        keys.lookup(sam, PeerDrive.Chat)
        assertEquals(sam, asked.last(), "a forgotten key is asked for again")
    }

    @Test
    fun privateOnlyTakesOnlyAZeroKnowledgeDriveThatIsNotCollaborative() = runTest {
        val (jwk, _) = jwkAndPoint()
        val answers = mapOf(
            sam to DrivePublicKey(jwk, isZeroKnowledge = true),
            merry to DrivePublicKey(jwk, isZeroKnowledge = false),
            pippin to DrivePublicKey(jwk, isZeroKnowledge = true, sharingModel = "collaborative"),
        )
        val keys = PeerDriveKeys { member, _, _ -> answers.getValue(member) }
        val files = PeerDrive("filesync", "files")

        assertIs<PeerKey.Ready>(keys.lookup(sam, files).privateOnly())
        assertEquals(PeerKey.Unsupported, keys.lookup(merry, files).privateOnly())
        assertEquals(PeerKey.Unsupported, keys.lookup(pippin, files).privateOnly())
    }
}
