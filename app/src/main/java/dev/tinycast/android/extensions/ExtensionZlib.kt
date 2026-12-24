package dev.tinycast.android.extensions

import org.brotli.dec.BrotliInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/** A failure an extension can recognise by its Node error code. */
internal class NodeError(message: String, val code: String) : IllegalArgumentException(message)

/** Node's one-shot zlib calls. A small download can expand enormously, so the output is limited too. */
internal object ExtensionZlib {
    const val LIMIT = 16 * 1024 * 1024

    fun call(method: String, input: ByteArray, limit: Int = LIMIT): ByteArray {
        require(input.size <= limit) { "zlib input is limited to ${limit shr 20} MB on Android" }
        return when (method) {
            "gzip" -> ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(input) } }.toByteArray()
            "deflate" -> deflate(input, raw = false)
            "deflateRaw" -> deflate(input, raw = true)
            "gunzip" -> read(limit) { GZIPInputStream(input.inputStream()) }
            "inflate" -> inflate(input, raw = false, limit)
            "inflateRaw" -> inflate(input, raw = true, limit)
            "brotliDecompress" -> read(limit) { BrotliInputStream(input.inputStream()) }
            else -> error(unsupportedApi("zlib", method))
        }
    }

    private fun deflate(input: ByteArray, raw: Boolean): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, raw)
        try { return ByteArrayOutputStream().also { out -> DeflaterOutputStream(out, deflater).use { it.write(input) } }.toByteArray() }
        finally { deflater.end() }
    }
    private fun inflate(input: ByteArray, raw: Boolean, limit: Int): ByteArray {
        val inflater = Inflater(raw)
        try {
            return read(limit) { InflaterInputStream(input.inputStream(), inflater) }
                .also { if (inflater.needsDictionary()) throw NodeError("Missing dictionary", "Z_NEED_DICT") }
        } finally { inflater.end() }
    }
    private fun read(limit: Int, open: () -> InputStream): ByteArray = try {
        open().use { stream ->
            val out = ByteArrayOutputStream(); val buffer = ByteArray(16 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                if (count > limit - out.size()) throw NodeError("zlib output is limited to ${limit shr 20} MB on Android", "ERR_BUFFER_TOO_LARGE")
                out.write(buffer, 0, count)
            }
            out.toByteArray()
        }
    } catch (_: EOFException) { throw NodeError("unexpected end of file", "Z_BUF_ERROR") }
    catch (_: IOException) { throw NodeError("incorrect data check", "Z_DATA_ERROR") }
}
