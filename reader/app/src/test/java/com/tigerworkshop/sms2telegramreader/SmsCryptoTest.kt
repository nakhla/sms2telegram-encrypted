package com.tigerworkshop.sms2telegramreader

import com.tigerworkshop.sms2telegramreader.crypto.SmsCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class SmsCryptoTest {

    /**
     * Cross-language vector: produced by tools/smsenc.py (Python, `cryptography`)
     * with passphrase "test-passphrase-123", salt = bytes 0..15, iv = bytes 0..11,
     * plaintext "Hello OTP 123456". If this passes, the Android and Python
     * implementations derive identical keys and produce identical ciphertext.
     */
    @Test
    fun decryptsPythonVector() {
        val wire = "SMSENC1:AQABAgMEBQYHCAkKCwwNDg8AAQIDBAUGBwgJCgsLdUsZO+1LMtz5oDIq0JqPyV9XtCLj1yk8VL4DkoSjdA=="
        assertEquals("Hello OTP 123456", SmsCrypto.decrypt("test-passphrase-123", wire))
    }

    @Test
    fun encryptDecryptRoundTrip() {
        val wire = SmsCrypto.encrypt("correct horse battery staple", "Your OTP is 482913")
        assertTrue(wire.startsWith(SmsCrypto.PREFIX))
        assertEquals(
            "Your OTP is 482913",
            SmsCrypto.decrypt("correct horse battery staple", "🔒 Encrypted SMS\n$wire")
        )
    }

    @Test
    fun wrongPassphraseFails() {
        val wire = SmsCrypto.encrypt("right passphrase", "secret")
        try {
            SmsCrypto.decrypt("wrong passphrase", wire)
            fail("Decryption with the wrong passphrase must fail (GCM tag check)")
        } catch (expected: Exception) {
            // expected
        }
    }

    @Test
    fun samePlaintextEncryptsDifferentlyEachTime() {
        val a = SmsCrypto.encrypt("passphrase123", "same")
        val b = SmsCrypto.encrypt("passphrase123", "same")
        assertTrue(a != b) // fresh salt + IV per message
    }
}
