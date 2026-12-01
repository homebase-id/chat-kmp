package id.homebase.api.crypto

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.operations.IvCipher
import id.homebase.api.common.SecureByteArray
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow

/** AES-CBC encryption/decryption utilities using cryptography-kotlin */
object AesCbc {

    private val crypto = CryptographyProvider.Companion.Default
    private val aes = crypto.get(AES.CBC)
    private const val BLOCK_SIZE = 16
    private val FULL_PAD = ByteArray(BLOCK_SIZE) { BLOCK_SIZE.toByte() }

    /**
     * Encrypt data with AES-CBC using the provided key and IV Use this when you need to reencrypt
     * with the same IV (e.g., transforming headers)
     */
    suspend fun encrypt(data: ByteArray, key: SecureByteArray, iv: ByteArray): ByteArray {
        return encrypt(data, key.unsafeBytes, iv)
    }

    /** Encrypt data with AES-CBC using the provided key and IV */
    suspend fun encrypt(data: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        require(data.isNotEmpty()) { "Data cannot be empty" }
        require(key.isNotEmpty()) { "Key cannot be empty" }
        require(iv.size == 16) { "IV must be 16 bytes" }

        val cipher = cipher(key)
        return cipher.encryptWithIv(iv, data)
    }

    /**
     * Encrypt data with AES-CBC using the provided key and a randomly generated IV Returns a pair
     * of (IV, ciphertext)
     */
    suspend fun encrypt(data: ByteArray, key: SecureByteArray): Pair<ByteArray, ByteArray> {
        require(data.isNotEmpty()) { "Data cannot be empty" }

        val iv = ByteArrayUtil.getRndByteArray(16)
        val ciphertext = encrypt(data, key.unsafeBytes, iv)

        return Pair(iv, ciphertext)
    }

    /** Decrypt data with AES-CBC using the provided key and IV */
    suspend fun decrypt(cipherText: ByteArray, key: SecureByteArray, iv: ByteArray): ByteArray {
        return decrypt(cipherText, key.unsafeBytes, iv)
    }

    /** Decrypt data with AES-CBC using the provided key and IV */
    suspend fun decrypt(cipherText: ByteArray, key: ByteArray, iv: ByteArray): ByteArray {
        require(cipherText.isNotEmpty()) { "CipherText cannot be empty" }
        require(key.isNotEmpty()) { "Key cannot be empty" }
        require(iv.size == BLOCK_SIZE) { "IV must be $BLOCK_SIZE bytes" }
        require(cipherText.size % BLOCK_SIZE == 0) { "CipherText must be whole blocks" }

        val cipher = cipher(key)
        val end = cipherText.size
        val before = if (end > BLOCK_SIZE) cipherText.copyOfRange(end - 2 * BLOCK_SIZE, end - BLOCK_SIZE) else iv
        cipher.decryptRaw(before, cipherText.copyOfRange(end - BLOCK_SIZE, end)).padCount()
        return cipher.decryptWithIv(iv, cipherText)
    }

    private suspend fun cipher(key: ByteArray): IvCipher = aes.keyDecoder().decodeFromByteArray(AES.Key.Format.RAW, key).cipher()

    // Web Crypto always unpads: a full pad block encrypted after the last block is what it strips, leaving them raw.
    private suspend fun IvCipher.decryptRaw(iv: ByteArray, blocks: ByteArray): ByteArray {
        require(blocks.size % BLOCK_SIZE == 0) { "Blocks must be whole" }
        if (blocks.isEmpty()) return blocks
        val pad = encryptWithIv(blocks.copyOfRange(blocks.size - BLOCK_SIZE, blocks.size), FULL_PAD).copyOfRange(0, BLOCK_SIZE)
        return decryptWithIv(iv, blocks + pad)
    }

    // Apple's provider checks only the last pad byte; every platform checks them all here.
    private fun ByteArray.padCount(): Int {
        val pad = last()
        val count = pad.toInt() and 0xff
        check(count in 1..BLOCK_SIZE && (size - count until size).all { this[it] == pad }) { "Bad padding" }
        return count
    }

    private fun ByteArray.unpadded(): ByteArray = copyOfRange(0, size - padCount())

    // ========================================================================
    // Stream Encryption/Decryption Functions
    // ========================================================================

    /**
     * Stream encrypt data with AES-CBC + PKCS7 padding. Accepts a [dataStream] of any chunk
     * shape — the function buffers internally so callers don't need to align their producer
     * to the AES block size.
     *
     * The output ciphertext is byte-identical to [encrypt] applied to the concatenation of
     * all incoming chunks: same CBC chaining, same single PKCS7 pad block at the end.
     *
     * Algorithm: keep a [carry] buffer of unprocessed bytes (always < 2 * BLOCK_SIZE). On
     * each incoming chunk, peel off the largest block-aligned prefix that still leaves at
     * least one block in carry, encrypt + emit that prefix (stripping the cipher's PKCS7
     * pad block since the input is aligned), and roll the chain IV. On flow end, encrypt
     * whatever's left in carry — the cipher applies the final PKCS7 padding for us.
     *
     * @param dataStream Flow of byte arrays representing the data stream
     * @param key Encryption key
     * @param iv Initialization vector (16 bytes)
     * @return Flow of encrypted byte arrays
     */
    fun streamEncryptWithCbc(
            dataStream: Flow<ByteArray>,
            key: ByteArray,
            iv: ByteArray
    ): Flow<ByteArray> = channelFlow {
        require(key.isNotEmpty()) { "Key cannot be empty" }
        require(iv.size == BLOCK_SIZE) { "IV must be $BLOCK_SIZE bytes" }

        val cipher = cipher(key)

        var carry = ByteArray(0)
        var chainIv = iv

        dataStream.collect { incoming ->
            if (incoming.isEmpty()) return@collect
            val combined = if (carry.isEmpty()) incoming else carry + incoming
            // Hold back at least BLOCK_SIZE bytes so the eventual final emit is always
            // ≥ BLOCK_SIZE — required because we strip a PKCS7 pad block from each
            // mid-stream encryption, which would underflow if the chunk were too small.
            val processSize = ((combined.size - BLOCK_SIZE) / BLOCK_SIZE) * BLOCK_SIZE
            if (processSize > 0) {
                val toEncrypt = combined.copyOfRange(0, processSize)
                val encrypted = cipher.encryptWithIv(chainIv, toEncrypt)
                // Strip the PKCS7 pad block (always exactly BLOCK_SIZE since input is aligned).
                val streamed = encrypted.copyOfRange(0, encrypted.size - BLOCK_SIZE)
                chainIv = streamed.copyOfRange(streamed.size - BLOCK_SIZE, streamed.size)
                carry = combined.copyOfRange(processSize, combined.size)
                send(streamed)
            } else {
                carry = combined
            }
        }

        // Final emit: encrypt whatever's left in carry (0..N bytes) — the cipher's own
        // PKCS7 padding produces the trailing block(s).
        send(cipher.encryptWithIv(chainIv, carry))
    }

    /** Stream encrypt data with AES-CBC using SecureByteArray key. */
    fun streamEncryptWithCbc(
            dataStream: Flow<ByteArray>,
            key: SecureByteArray,
            iv: ByteArray
    ): Flow<ByteArray> = streamEncryptWithCbc(dataStream, key.toByteArray(), iv)

    /** Stream decrypt data with AES-CBC. Chunks may be any size, as network reads deliver them. */
    fun streamDecryptWithCbc(
            dataStream: Flow<ByteArray>,
            key: ByteArray,
            iv: ByteArray
    ): Flow<ByteArray> = channelFlow {
        require(key.isNotEmpty()) { "Key cannot be empty" }
        val decryptor = StreamDecryptor(cipher(key), iv)
        dataStream.collect { incoming -> decryptor.update(incoming).takeIf { it.isNotEmpty() }?.let { send(it) } }
        decryptor.finish()?.let { send(it) }
    }

    suspend fun streamDecryptor(key: SecureByteArray, iv: ByteArray): StreamDecryptor = StreamDecryptor(cipher(key.toByteArray()), iv)

    /** One CBC stream at a time, fed in chunks of any size; [restart] begins the next under its own IV. */
    class StreamDecryptor internal constructor(private val cipher: IvCipher, iv: ByteArray) {
        private var carry = ByteArray(0)
        private var chainIv = iv.also(::requireIv)

        fun restart(iv: ByteArray) {
            check(carry.isEmpty()) { "the stream before wasn't finished" }
            chainIv = iv.also(::requireIv)
        }

        /** What [incoming] decides; the last 1..BLOCK_SIZE bytes wait, as the stream's last block carries its pad. */
        suspend fun update(incoming: ByteArray): ByteArray {
            if (incoming.isEmpty()) return incoming
            val combined = if (carry.isEmpty()) incoming else carry + incoming
            val processSize = ((combined.size - 1) / BLOCK_SIZE) * BLOCK_SIZE
            carry = combined.copyOfRange(processSize, combined.size)
            if (processSize == 0) return ByteArray(0)
            val blocks = combined.copyOfRange(0, processSize)
            return cipher.decryptRaw(chainIv, blocks).also { chainIv = blocks.copyOfRange(processSize - BLOCK_SIZE, processSize) }
        }

        /** The stream's last block, unpadded; null when nothing was fed. */
        suspend fun finish(): ByteArray? {
            if (carry.isEmpty()) return null
            return cipher.decryptRaw(chainIv, carry).unpadded().also { carry = ByteArray(0) }
        }

        private fun requireIv(iv: ByteArray) = require(iv.size == BLOCK_SIZE) { "IV must be $BLOCK_SIZE bytes" }
    }

    /** Stream decrypt data with AES-CBC using SecureByteArray key. */
    fun streamDecryptWithCbc(
            dataStream: Flow<ByteArray>,
            key: SecureByteArray,
            iv: ByteArray
    ): Flow<ByteArray> = streamDecryptWithCbc(dataStream, key.toByteArray(), iv)
}
