package dev.tinycast.android

import java.io.EOFException
import java.io.InputStream
import kotlin.contracts.ExperimentalContracts
import kotlin.contracts.contract

/** Why a file from another app was refused. The message is shown as it is. */
internal class ImportFailure(val said: KeptText) : IllegalArgumentException() {
    override val message get() = said.text
}

/** Why something failed, for people. A failure that Droidcast wrote for them follows the language. */
internal fun Throwable.said(): KeptText? = (this as? ImportFailure)?.said ?: message?.let(KeptText::raw)

/** Like [require], with a [reason] that follows the language. */
@OptIn(ExperimentalContracts::class)
internal inline fun allow(allowed: Boolean, reason: () -> KeptText) {
    contract { returns() implies allowed }
    if (!allowed) throw ImportFailure(reason())
}

internal fun damaged(): Nothing = throw ImportFailure(KeptText(R.string.backup_this_file_is_damaged_or_incomplete))

/** Stops at [limit] bytes and when the reading thread is interrupted, which is how an import is cancelled. */
internal class LimitedInput(private val source: InputStream, private var limit: Long, private val reason: KeptText) : InputStream() {
    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (Thread.currentThread().isInterrupted) throw InterruptedException()
        val count = source.read(buffer, offset, length)
        if (count > 0) {
            limit -= count
            if (limit < 0) throw ImportFailure(reason)
        }
        return count
    }
}

internal fun InputStream.readExactly(count: Int): ByteArray {
    val bytes = ByteArray(count)
    var filled = 0
    while (filled < count) {
        val read = read(bytes, filled, count - filled)
        if (read < 0) throw EOFException()
        filled += read
    }
    return bytes
}

/**
 * Streams the files of an LZFSE-compressed Apple Archive, the container of a `.tinycast` backup.
 *
 * Nothing is written to storage, so an entry has nowhere to escape to. Paths and types that a genuine
 * backup never contains are refused anyway: they mean the file was made to do something else.
 */
internal object AppleArchive {
    private const val MAX_BLOCK = 8L * 1024 * 1024
    /** A Mac file name has at most 255 bytes, and a backup's folders have short names. */
    private const val MAX_PATH = 512

    fun isArchive(head: ByteArray): Boolean = head.size >= 4 &&
        String(head, 0, 4, Charsets.ISO_8859_1).let { it.startsWith("pbz") || it == "AA01" || it == "YAA1" }

    /** Calls [file] once per regular file. Whatever it leaves unread is skipped. */
    fun read(input: InputStream, maxDecoded: Long, maxEntries: Int, file: (path: String, content: InputStream) -> Unit) {
        val archive = LimitedInput(Blocks(input).buffered(), maxDecoded, KeptText(R.string.backup_this_backup_expands_to_more_data_than))
        val seen = HashSet<String>()
        while (true) {
            val first = archive.read()
            if (first < 0) return
            val head = archive.readExactly(5)
            if (first != 'A'.code || String(head, 0, 3, Charsets.ISO_8859_1) != "A01") damaged()
            val size = u16(head, 3)
            if (size < 6) damaged()
            val entry = Header(archive.readExactly(size - 6))
            if (seen.size >= maxEntries) throw ImportFailure(KeptText(R.string.backup_this_backup_contains_too_many_files))
            if (!seen.add(entry.path)) throw ImportFailure(KeptText(R.string.backup_this_backup_lists_the_same_file_twice))
            for ((key, length) in entry.blobs) {
                val content = Slice(archive, length)
                if (key == "DAT" && entry.type == 'F') file(entry.path, content)
                content.drain()
            }
        }
    }

    private fun u16(bytes: ByteArray, at: Int) = (bytes[at].toInt() and 0xff) or (bytes[at + 1].toInt() and 0xff shl 8)

    private class Header(bytes: ByteArray) {
        var type = ' '
        var path = ""
        val blobs = ArrayList<Pair<String, Long>>()

        init {
            val keys = HashSet<String>()
            var at = 0
            fun take(count: Int): Int = at.also { at += count; if (at > bytes.size) damaged() }
            fun number(count: Int): Long {
                val from = take(count)
                return (count - 1 downTo 0).fold(0L) { value, index -> value shl 8 or (bytes[from + index].toLong() and 0xff) }
            }
            while (at < bytes.size) {
                val key = String(bytes, take(3), 3, Charsets.ISO_8859_1)
                if (!keys.add(key)) damaged()
                when (val kind = bytes[take(1)].toInt().toChar()) {
                    '*' -> Unit
                    '1', '2', '4', '8' -> number(kind - '0').let { if (key == "TYP") type = it.toInt().toChar() }
                    'A', 'B', 'C' -> blobs += key to number(2 shl kind - 'A').also { if (it < 0) damaged() }
                    'F', 'G', 'H', 'I', 'J' -> take(intArrayOf(4, 20, 32, 48, 64)[kind - 'F'])
                    'S' -> take(8)
                    'T' -> take(12)
                    'P' -> {
                        val length = number(2).toInt()
                        val text = strictUtf8(bytes, take(length), length)
                        if (key == "PAT") { if (length > MAX_PATH) damaged(); path = text }
                    }
                    else -> damaged()
                }
            }
            if (type != 'D' && type != 'F') throw ImportFailure(KeptText(R.string.backup_this_backup_contains_links_or_special_files))
            val names = path.split('/')
            // The archive's own root is the one directory with no name.
            val root = type == 'D' && path.isEmpty()
            if (!root && names.any { it.isEmpty() || it == "." || it == ".." || it.any { char -> char in "\\:\u0000" } }) {
                throw ImportFailure(KeptText(R.string.backup_this_backup_contains_an_unsafe_file_path_so))
            }
        }
    }

    private fun strictUtf8(bytes: ByteArray, offset: Int, length: Int): String =
        Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes, offset, length)).toString()

    /** The compressed layer: a block size, then blocks that each state both of their sizes. */
    private class Blocks(private val input: InputStream) : InputStream() {
        private var block = ByteArray(0)
        private var at = 0
        private val blockSize: Long

        init {
            val magic = String(input.readExactly(4), Charsets.ISO_8859_1)
            if (magic != "pbze") throw ImportFailure(KeptText(R.string.backup_this_apple_archive_isnt_compressed_the_way))
            blockSize = number(input.readExactly(8), 0)
            if (blockSize !in 1..MAX_BLOCK) damaged()
        }

        private fun number(bytes: ByteArray, from: Int) = (from until from + 8).fold(0L) { value, index -> value shl 8 or (bytes[index].toLong() and 0xff) }

        override fun read(): Int = if (load()) block[at++].toInt() and 0xff else -1

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (!load()) return -1
            val count = minOf(length, block.size - at)
            System.arraycopy(block, at, buffer, offset, count)
            at += count
            return count
        }

        private fun load(): Boolean {
            if (at < block.size) return true
            val first = input.read()
            if (first < 0) return false
            val sizes = byteArrayOf(first.toByte()) + input.readExactly(15)
            val decoded = number(sizes, 0)
            val stored = number(sizes, 8)
            if (decoded !in 1..blockSize || stored !in 1..decoded) damaged()
            val bytes = input.readExactly(stored.toInt())
            block = if (stored == decoded) bytes else Lzfse.decode(bytes, decoded.toInt())
            at = 0
            return true
        }
    }

    private class Slice(private val source: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int {
            if (left == 0L) return -1
            left--
            return source.read().also { if (it < 0) throw EOFException() }
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (left == 0L) return -1
            val count = source.read(buffer, offset, minOf(length.toLong(), left).toInt())
            if (count < 0) throw EOFException()
            left -= count
            return count
        }

        fun drain() {
            val sink = ByteArray(16 * 1024)
            while (read(sink, 0, sink.size) >= 0) Unit
        }
    }
}
