package id.homebase.api.client.peer

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import id.homebase.api.client.ClientException
import id.homebase.api.client.NotFoundException
import id.homebase.api.client.OdinClientErrorCode
import id.homebase.api.client.ProblemDetails
import id.homebase.api.client.ServerException
import id.homebase.api.common.OdinId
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

    private suspend fun jwkAndPoint(): Pair<String, ByteArray> {
        val point = CryptographyProvider.Default.get(ECDH).keyPairGenerator(EC.Curve.P384).generateKey()
            .publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)
        val url = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)
        val x = url.encode(point.copyOfRange(1, 49))
        val y = url.encode(point.copyOfRange(49, 97))
        return """{"kty":"EC","crv":"P-384","x":"$x","y":"$y"}""" to point
    }

    @Test
    fun keptKeysTellsNoDriveAndABadKeyFromAServerThatDidNotAnswer_andKeepsOnlyWhatItGot() = runTest {
        val (jwk, point) = jwkAndPoint()
        val asked = mutableListOf<OdinId>()
        val keys = PeerDriveKeys { member, _, _ ->
            asked += member
            when (member) {
                sam -> DrivePublicKey(jwk)
                merry -> throw NotFoundException()
                pippin -> throw ServerException(503, null, null)
                lobelia -> throw NotFoundException(fromIdentity = false)
                bilbo -> throw ClientException(400, OdinClientErrorCode.RemoteServerOfflineOrUnavailable, "offline", null, ProblemDetails(status = 400))
                ted -> DrivePublicKey(offCurve)
                else -> DrivePublicKey("""{"kty":"EC","crv":"P-384","x":"AA","y":"AA"}""")
            }
        }
        val everyone = listOf(sam, merry, pippin, rosie, lobelia, bilbo, ted)

        val found = keys.keptKeys(everyone, "chat", "chat")

        assertContentEquals(point, assertIs<MemberDriveKey.Ready>(found.getValue(sam)).point)
        assertEquals(MemberDriveKey.NoDrive, found.getValue(merry), "their own server says there's no drive")
        assertEquals(MemberDriveKey.Unknown, found.getValue(pippin))
        assertEquals(MemberDriveKey.Unsupported, found.getValue(rosie), "a short key")
        assertEquals(MemberDriveKey.Unknown, found.getValue(lobelia), "a 404 from something in front of the identity")
        assertEquals(MemberDriveKey.Unknown, found.getValue(bilbo), "our server's 400 for a peer it can't reach")
        assertEquals(MemberDriveKey.Unsupported, found.getValue(ted), "a point off the curve")

        keys.keptKeys(everyone, "chat", "chat")
        assertEquals(everyone + (everyone - sam), asked, "only sam's key is kept")

        keys.forget(sam, "chat", "chat")
        keys.keptKeys(listOf(sam), "chat", "chat")
        assertEquals(sam, asked.last(), "a forgotten key is asked for again")
    }

    @Test
    fun keyTakesOnlyAZeroKnowledgeDriveThatIsNotCollaborative() = runTest {
        val (jwk, _) = jwkAndPoint()
        val answers = mapOf(
            sam to DrivePublicKey(jwk, isZeroKnowledge = true),
            merry to DrivePublicKey(jwk, isZeroKnowledge = false),
            pippin to DrivePublicKey(jwk, isZeroKnowledge = true, sharingModel = "collaborative"),
        )
        val keys = PeerDriveKeys { member, _, _ -> answers.getValue(member) }

        val found = keys.keys(listOf(sam, merry, pippin), "filesync", "files")

        assertIs<MemberDriveKey.Ready>(found.getValue(sam))
        assertEquals(MemberDriveKey.Unsupported, found.getValue(merry))
        assertEquals(MemberDriveKey.Unsupported, found.getValue(pippin))
    }
}
