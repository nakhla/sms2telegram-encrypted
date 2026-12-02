package com.tigerworkshop.sms2telegramreader.crypto

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * SMSENC1 envelope encryption — shared, identical format in:
 *  - SMS2Telegram forwarder (this app)
 *  - SMS2Telegram Reader (companion app)
 *  - tools/smsenc.py (desktop reference tool)
 *
 * Format:
 *   wire text = "SMSENC1:" + Base64( version || salt || iv || ciphertext+tag )
 *   version   = 0x01 (1 byte)
 *   salt      = 16 random bytes, fresh per message
 *   iv        = 12 random bytes, fresh per message
 *   key       = PBKDF2-HMAC-SHA256(passphrase, salt, 210_000 iterations, 256-bit)
 *   cipher    = AES-256-GCM, 128-bit authentication tag, AAD = "SMSENC1"
 *
 * Why this design:
 *  - AES-GCM is authenticated: a wrong passphrase or a tampered message fails
 *    loudly instead of decrypting to garbage.
 *  - A fresh salt + IV per message means the same OTP encrypted twice looks
 *    completely different, and PBKDF2 makes brute-forcing a weak passphrase
 *    expensive. Use a long passphrase (12+ characters) — see README.
 *  - Only a passphrase has to be typed into both apps: powerful, yet easy.
 *
 * NOTE: PBKDF2 is implemented manually on top of HmacSHA256 (instead of
 * SecretKeyFactory's PBKDF2WithHmacSHA256, which needs API 26+) so the exact
 * same key is derived on every Android version and in tools/smsenc.py.
 * dkLen == hashLen (32 bytes), so only PBKDF2 block 1 is needed.
 */
object SmsCrypto {
    const val PREFIX = "SMSENC1:"
    private const val VERSION: Byte = 0x01
    private const val SALT_LENGTH = 16
    private const val IV_LENGTH = 12
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 210_000
    private val AAD = "SMSENC1".toByteArray(Charsets.UTF_8)
    private val ENVELOPE_REGEX = Regex("""SMSENC1:([A-Za-z0-9+/=]+)""")

    fun isEncrypted(text: String): Boolean = ENVELOPE_REGEX.containsMatchIn(text)

    /** Returns the first SMSENC1 envelope found in [text], or null. */
    fun extractEnvelope(text: String): String? =
        ENVELOPE_REGEX.find(text)?.value

    fun encrypt(passphrase: String, plaintext: String): String {
        val random = SecureRandom()
        val salt = ByteArray(SALT_LENGTH).also { random.nextBytes(it) }
        val iv = ByteArray(IV_LENGTH).also { random.nextBytes(it) }
        return encrypt(passphrase, plaintext, salt, iv)
    }

    /** Visible for unit tests (fixed salt/IV produce a deterministic vector). */
    internal fun encrypt(passphrase: String, plaintext: String, salt: ByteArray, iv: ByteArray): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(AAD)
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val blob = ByteArray(1 + salt.size + iv.size + ciphertext.size)
        blob[0] = VERSION
        salt.copyInto(blob, 1)
        iv.copyInto(blob, 1 + salt.size)
        ciphertext.copyInto(blob, 1 + salt.size + iv.size)
        return PREFIX + base64Encode(blob)
    }

    // android.util.Base64 on device; java.util.Base64 fallback lets plain JVM
    // unit tests (where the Android stub throws) verify the same format.
    private fun base64Encode(data: ByteArray): String = try {
        Base64.encodeToString(data, Base64.NO_WRAP)
    } catch (e: RuntimeException) {
        java.util.Base64.getEncoder().encodeToString(data)
    }

    private fun base64Decode(text: String): ByteArray = try {
        Base64.decode(text, Base64.DEFAULT)
    } catch (e: RuntimeException) {
        java.util.Base64.getDecoder().decode(text)
    }

    /**
     * Decrypts an envelope. [wire] may be the bare envelope or any text
     * containing one (e.g. the full Telegram message).
     * @throws Exception on wrong passphrase, corruption or bad format.
     */
    fun decrypt(passphrase: String, wire: String): String {
        val envelope = extractEnvelope(wire)
            ?: throw IllegalArgumentException("No SMSENC1 envelope found")
        val blob = base64Decode(envelope.removePrefix(PREFIX))
        require(blob.size >= 1 + SALT_LENGTH + IV_LENGTH + 16) { "Envelope too short" }
        require(blob[0] == VERSION) { "Unsupported envelope version: ${blob[0]}" }
        val salt = blob.copyOfRange(1, 1 + SALT_LENGTH)
        val iv = blob.copyOfRange(1 + SALT_LENGTH, 1 + SALT_LENGTH + IV_LENGTH)
        val ciphertext = blob.copyOfRange(1 + SALT_LENGTH + IV_LENGTH, blob.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, deriveKey(passphrase, salt), GCMParameterSpec(GCM_TAG_BITS, iv))
        cipher.updateAAD(AAD)
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private fun deriveKey(passphrase: String, salt: ByteArray): SecretKeySpec {
        val password = passphrase.toByteArray(Charsets.UTF_8)
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(password, "HmacSHA256"))
        // U1 = HMAC(password, salt || INT_32_BE(1))
        mac.update(salt)
        var u = mac.doFinal(byteArrayOf(0, 0, 0, 1))
        val result = u.copyOf()
        repeat(PBKDF2_ITERATIONS - 1) {
            u = mac.doFinal(u)
            for (i in result.indices) result[i] = (result[i].toInt() xor u[i].toInt()).toByte()
        }
        return SecretKeySpec(result, "AES")
    }

    /** Human-friendly wrapper used when sending to Telegram. */
    fun encryptForTelegram(passphrase: String, plaintext: String): String =
        "🔒 Encrypted SMS — decrypt with SMS2Telegram Reader\n" + encrypt(passphrase, plaintext)
}
