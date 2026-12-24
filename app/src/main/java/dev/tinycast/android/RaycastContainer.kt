package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Thrown when an encrypted export needs a password. [said] is null the first time it is asked for. */
internal class PasswordNeeded(val said: KeptText?) : Exception() {
    override val message get() = said?.text
}

/**
 * Opens the `RAYCFG3` container written by Raycast 2: a readable header holding a salt and nonce, then
 * gzipped JSON sealed with AES-256-GCM under a scrypt key. Follows Tinycast's RaycastDecoder.
 */
internal object RaycastContainer {
    private val magic = "RAYCFG3\n".toByteArray()
    private const val TAG = 16
    private const val MAX_HEADER = 1024 * 1024
    private const val CHUNK = 1024 * 1024

    fun isExport(head: ByteArray) = head.size >= magic.size && head.copyOf(magic.size).contentEquals(magic)

    /** The decrypted JSON. Nothing is returned before the whole file has passed authentication. */
    fun open(file: ByteArray, password: String?, maxDecoded: Long): InputStream {
        val start = magic.size + 4
        if (!isExport(file) || file.size < start) damaged()
        val headerSize = (3 downTo 0).fold(0L) { value, index -> value shl 8 or (file[magic.size + index].toLong() and 0xff) }
        if (headerSize !in 1..MAX_HEADER || start + headerSize + TAG >= file.size) damaged()
        val payload = start + headerSize.toInt()
        val header = BoundedJson(LimitedInput(GZIPInputStream(ByteArrayInputStream(file, start, headerSize.toInt())), MAX_HEADER.toLong(), KeptText(R.string.backup_this_file_is_damaged_or_incomplete)))
            .value() as? Map<*, *> ?: damaged()
        val version = header["schemaVersion"] as? Double ?: damaged()
        if (version != 3.0) throw ImportFailure(KeptText(R.string.backup_this_raycast_export_uses_format_droidcast, BoundedJson.plain(version)))
        val encryption = header["encryption"] as? Map<*, *> ?: damaged()
        val nonce = hex(encryption["iv"])
        val salt = hex(encryption["salt"])
        if (password == null) throw PasswordNeeded(null)

        val key = Scrypt.derive(password.toByteArray(), salt, 16384, 8, 32)
        // Conscrypt takes only 12-byte nonces. Naming no provider lets Android fall back to one that takes Raycast's 16.
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG * 8, nonce)) }
        val plain = ByteArray(file.size - payload)
        var written = 0
        for (at in payload until file.size step CHUNK) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            written += cipher.update(file, at, minOf(CHUNK, file.size - at), plain, written)
        }
        try { written += cipher.doFinal(plain, written) } catch (_: BadPaddingException) {
            throw PasswordNeeded(KeptText(R.string.backup_that_password_doesnt_open_this_file_if_youre))
        }
        return LimitedInput(GZIPInputStream(ByteArrayInputStream(plain, 0, written)), maxDecoded, KeptText(R.string.backup_this_export_expands_to_more_data_than))
    }

    private fun hex(value: Any?): ByteArray {
        if (value !is String || !Regex("[0-9a-fA-F]{32}").matches(value)) damaged()
        return ByteArray(16) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}

/** RFC 7914 with parallelization 1, the only setting Raycast uses. Android has no scrypt of its own. */
internal object Scrypt {
    fun derive(password: ByteArray, salt: ByteArray, cost: Int, blockSize: Int, length: Int): ByteArray {
        val words = 32 * blockSize
        val block = pbkdf2(password, salt, words * 4)
        val x = IntArray(words) { i -> (3 downTo 0).fold(0) { value, byte -> value shl 8 or (block[i * 4 + byte].toInt() and 0xff) } }
        val table = IntArray(words * cost)
        val scratch = IntArray(words)
        for (i in 0 until cost) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            System.arraycopy(x, 0, table, i * words, words)
            mix(x, scratch)
        }
        repeat(cost) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val pick = (x[words - 16] and cost - 1) * words
            for (i in 0 until words) x[i] = x[i] xor table[pick + i]
            mix(x, scratch)
        }
        for (i in 0 until words) for (byte in 0..3) block[i * 4 + byte] = (x[i] ushr byte * 8).toByte()
        return pbkdf2(password, block, length)
    }

    /** One iteration of PBKDF2-HMAC-SHA256. Android's own factory refuses an empty password. */
    private fun pbkdf2(password: ByteArray, salt: ByteArray, length: Int): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC pads keys with zeros, so this one-byte key is the empty key.
        mac.init(SecretKeySpec(if (password.isEmpty()) ByteArray(1) else password, "HmacSHA256"))
        val result = ByteArray(length)
        for (index in 0 until (length + 31) / 32) {
            mac.update(salt)
            val number = index + 1
            val block = mac.doFinal(byteArrayOf((number ushr 24).toByte(), (number ushr 16).toByte(), (number ushr 8).toByte(), number.toByte()))
            block.copyInto(result, index * 32, 0, minOf(32, length - index * 32))
        }
        return result
    }

    private fun mix(x: IntArray, scratch: IntArray) {
        val last = x.copyOfRange(x.size - 16, x.size)
        val blocks = x.size / 16
        for (block in 0 until blocks) {
            for (i in 0..15) last[i] = last[i] xor x[block * 16 + i]
            salsa(last)
            last.copyInto(scratch, (block / 2 + (block and 1) * (blocks / 2)) * 16)
        }
        scratch.copyInto(x)
    }

    private fun salsa(block: IntArray) {
        val x = block.copyOf()
        fun quarter(a: Int, b: Int, c: Int, d: Int) {
            x[b] = x[b] xor (x[a] + x[d]).rotateLeft(7)
            x[c] = x[c] xor (x[b] + x[a]).rotateLeft(9)
            x[d] = x[d] xor (x[c] + x[b]).rotateLeft(13)
            x[a] = x[a] xor (x[d] + x[c]).rotateLeft(18)
        }
        repeat(4) {
            quarter(0, 4, 8, 12); quarter(5, 9, 13, 1); quarter(10, 14, 2, 6); quarter(15, 3, 7, 11)
            quarter(0, 1, 2, 3); quarter(5, 6, 7, 4); quarter(10, 11, 8, 9); quarter(15, 12, 13, 14)
        }
        for (i in 0..15) block[i] += x[i]
    }
}
