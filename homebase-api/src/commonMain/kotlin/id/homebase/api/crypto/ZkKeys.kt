package id.homebase.api.crypto

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import kotlin.coroutines.cancellation.CancellationException

/** A locked or sealed value that doesn't open with the key given, or isn't one. Thrown alike on every platform. */
class ZkOpenException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** A recipient point that can't be sealed to: not on P-384, or not a point. Thrown alike on every platform. */
class ZkSealException(cause: Throwable) : Exception("Can't seal to this point", cause)

// WebCrypto rejects a bad tag or key as a kotlin.Throwable, not an Exception, so callers catching Exception miss it.
internal inline fun <T> opening(open: () -> T): T =
    try {
        open()
    } catch (e: CancellationException) {
        throw e
    } catch (e: ZkOpenException) {
        throw e
    } catch (e: Throwable) {
        throw ZkOpenException("Doesn't open with this key", e)
    }

/** The owner console's `zkLock` (odin-core docs/owner-keys.md): a 12-byte IV, then the AES-GCM ciphertext and its tag. */
object ZkLock {
    private const val IV_LENGTH = 12
    private const val TAG_LENGTH = 16
    const val OVERHEAD = IV_LENGTH + TAG_LENGTH

    suspend fun lock(data: ByteArray, key: ByteArray, aad: ByteArray? = null): ByteArray {
        val iv = ByteArrayUtil.getRndByteArray(IV_LENGTH)
        return iv + AesGcm.encrypt(data, key, iv, aad)
    }

    suspend fun open(locked: ByteArray, key: ByteArray, aad: ByteArray? = null): ByteArray {
        if (locked.size <= OVERHEAD) throw ZkOpenException("Not a zkLock value")
        return opening { AesGcm.decrypt(locked.copyOfRange(IV_LENGTH, locked.size), key, locked.copyOf(IV_LENGTH), aad) }
    }
}

/**
 * `seal` version 1 (odin-core `ZkSeal`): `0x01 ‖ key id ‖ throwaway P-384 point ‖ zkLock`, locked with
 * hkdf-sha256(ECDH, no salt, "homebase-zk-seal"). The key id is the IEEE CRC-32 of the recipient's point.
 */
object ZkSeal {
    private const val VERSION: Byte = 1
    internal const val POINT_OFFSET = 5
    internal const val POINT_LENGTH = 97
    private val info = "homebase-zk-seal".encodeToByteArray()
    private val ecdh = CryptographyProvider.Default.get(ECDH)

    fun keyId(recipientPoint: ByteArray): UInt = Crc32c.calculateCrc32c(0u, recipientPoint)

    /** The id odin-core names a drive key by: the one a value sealed to it carries. */
    fun driveKeyId(recipientPoint: ByteArray): String = "zkseal1:${keyId(recipientPoint)}"

    /** Whether [point] is an uncompressed P-384 point a value can be sealed to, on every platform. */
    suspend fun canSealTo(point: ByteArray): Boolean {
        if (point.size != POINT_LENGTH || point[0] != 0x04.toByte()) return false
        return try {
            seal(byteArrayOf(0), point)
            true
        } catch (e: ZkSealException) {
            false
        }
    }

    suspend fun seal(data: ByteArray, recipientPoint: ByteArray): ByteArray {
        val (head, key) = agree(VERSION, recipientPoint)
        return head + ZkLock.lock(data, key)
    }

    /** Opens [sealed] with the recipient's private key, PKCS8 DER. */
    suspend fun open(sealed: ByteArray, privateKeyPkcs8: ByteArray): ByteArray {
        // Agreeing first checks the length the cut below relies on.
        val key = agreed(VERSION, sealed, privateKeyPkcs8)
        return ZkLock.open(sealed.copyOfRange(POINT_OFFSET + POINT_LENGTH, sealed.size), key)
    }

    /** `version ‖ key id ‖ throwaway point`, and the AES key it agrees with [recipientPoint]. */
    internal suspend fun agree(version: Byte, recipientPoint: ByteArray): Pair<ByteArray, ByteArray> {
        val throwaway = ecdh.keyPairGenerator(EC.Curve.P384).generateKey()
        val secret = try {
            val recipient = ecdh.publicKeyDecoder(EC.Curve.P384).decodeFromByteArray(EC.PublicKey.Format.RAW.Uncompressed, recipientPoint)
            throwaway.privateKey.sharedSecretGenerator().generateSharedSecretToByteArray(recipient)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            throw ZkSealException(e)
        }
        val head = byteArrayOf(version) + ByteArrayUtil.uInt32ToBytes(keyId(recipientPoint)) +
            throwaway.publicKey.encodeToByteArray(EC.PublicKey.Format.RAW.Uncompressed)
        return head to key(secret)
    }

    /** The AES key [sealed], of [version], agreed with the recipient whose private key is [privateKeyPkcs8]. */
    internal suspend fun agreed(version: Byte, sealed: ByteArray, privateKeyPkcs8: ByteArray): ByteArray {
        if (sealed.size <= POINT_OFFSET + POINT_LENGTH || sealed[0] != version || sealed[POINT_OFFSET] != 0x04.toByte()) {
            throw ZkOpenException("Not a version $version sealed value")
        }
        val secret = opening {
            val me = ecdh.privateKeyDecoder(EC.Curve.P384).decodeFromByteArray(EC.PrivateKey.Format.DER.Generic, privateKeyPkcs8)
            val throwaway = ecdh.publicKeyDecoder(EC.Curve.P384)
                .decodeFromByteArray(EC.PublicKey.Format.RAW.Uncompressed, sealed.copyOfRange(POINT_OFFSET, POINT_OFFSET + POINT_LENGTH))
            me.sharedSecretGenerator().generateSharedSecretToByteArray(throwaway)
        }
        return key(secret)
    }

    private suspend fun key(secret: ByteArray): ByteArray = HashUtil.hkdf(secret, null, 16, info)
}
