package dev.tinycast.android.extensions

import android.util.Base64
import org.json.JSONArray
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** Node's `crypto` calls. Extensions hash, sign and decrypt their own data; no Droidcast key is reachable here. */
internal object ExtensionCrypto {
    private val digests = mapOf("md5" to "MD5", "sha1" to "SHA-1", "sha256" to "SHA-256", "sha384" to "SHA-384", "sha512" to "SHA-512")
    private fun digest(name: String) = requireNotNull(digests[name.lowercase().replace("-", "")]) { "crypto digest $name is not supported on Android" }

    /** [running] throws once the command has closed, because every extension shares the thread this runs on. */
    fun call(method: String, a: JSONArray, running: () -> Unit = {}): Any = when (method) {
        "uuid" -> UUID.randomUUID().toString()
        "random" -> { val n = a.getInt(0); require(n in 0..65536) { "crypto.randomBytes is limited to 65536 bytes" }; encode(ByteArray(n).also(SecureRandom()::nextBytes)) }
        "hash" -> encode(MessageDigest.getInstance(digest(a.getString(0))).digest(bytes(a, 1)))
        "hmac" -> encode(hmac(a.getString(0), bytes(a, 2), bytes(a, 1)))
        "pbkdf2" -> encode(pbkdf2(a.getString(0), bytes(a, 1), bytes(a, 2), a.getInt(3), a.getInt(4), running))
        "cipher" -> encode(aes(a.getString(0), a.getBoolean(1), bytes(a, 2), bytes(a, 3), bytes(a, 4), a.getBoolean(5)))
        else -> error(unsupportedApi("crypto", method))
    }

    fun hmac(algorithm: String, key: ByteArray, data: ByteArray): ByteArray {
        val name = "Hmac" + digest(algorithm).replace("-", "")
        // Java rejects an empty key; HMAC pads keys with zeros, so one zero byte is the same key.
        return Mac.getInstance(name).run { init(SecretKeySpec(key.ifEmpty { ByteArray(1) }, name)); doFinal(data) }
    }

    /** Written over [Mac] because Android's PBKDF2 accepts characters, not the bytes Node passes. */
    fun pbkdf2(algorithm: String, password: ByteArray, salt: ByteArray, iterations: Int, length: Int, running: () -> Unit = {}): ByteArray {
        val name = "Hmac" + digest(algorithm).replace("-", "")
        val mac = Mac.getInstance(name).apply { init(SecretKeySpec(password.ifEmpty { ByteArray(1) }, name)) }
        val blocks = (length.coerceIn(0, 1025) + mac.macLength - 1) / mac.macLength
        require(iterations in 1..2_000_000 && length in 0..1024 && iterations.toLong() * blocks <= 2_000_000) {
            "crypto.pbkdf2 is limited to 1024 bytes and 2,000,000 rounds on Android, counted for each ${mac.macLength} bytes of key"
        }
        val output = ByteArray(length)
        for (block in 0 until blocks) {
            var round = mac.doFinal(salt + byteArrayOf((block + 1 ushr 24).toByte(), (block + 1 ushr 16).toByte(), (block + 1 ushr 8).toByte(), (block + 1).toByte()))
            val sum = round.copyOf()
            repeat(iterations - 1) { if (it % 1024 == 0) running(); round = mac.doFinal(round); for (i in sum.indices) sum[i] = (sum[i].toInt() xor round[i].toInt()).toByte() }
            sum.copyInto(output, block * mac.macLength, 0, minOf(sum.size, length - block * mac.macLength))
        }
        return output
    }

    fun aes(mode: String, decrypt: Boolean, key: ByteArray, iv: ByteArray, data: ByteArray, padding: Boolean): ByteArray {
        require(mode in setOf("cbc", "ecb")) { "crypto cipher aes-$mode is not supported on Android" }
        val cipher = Cipher.getInstance("AES/${mode.uppercase()}/${if (padding) "PKCS5Padding" else "NoPadding"}")
        val direction = if (decrypt) Cipher.DECRYPT_MODE else Cipher.ENCRYPT_MODE
        if (mode == "cbc") cipher.init(direction, SecretKeySpec(key, "AES"), IvParameterSpec(iv)) else cipher.init(direction, SecretKeySpec(key, "AES"))
        return cipher.doFinal(data)
    }

    private fun ByteArray.ifEmpty(other: () -> ByteArray) = if (isEmpty()) other() else this
    private fun bytes(a: JSONArray, index: Int): ByteArray = Base64.decode(a.getString(index), Base64.DEFAULT)
    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
}
