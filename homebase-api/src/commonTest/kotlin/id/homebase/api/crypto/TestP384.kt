package id.homebase.api.crypto

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import kotlin.io.encoding.Base64

internal suspend fun newP384Point(): ByteArray =
    CryptographyProvider.Default.get(ECDH).keyPairGenerator(EC.Curve.P384).generateKey().publicKey.encodeToByteArray(EC.PublicKey.Format.RAW)

internal fun jwkOf(point: ByteArray): String = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).let {
    """{"kty":"EC","crv":"P-384","x":"${it.encode(point.copyOfRange(1, 49))}","y":"${it.encode(point.copyOfRange(49, 97))}"}"""
}
