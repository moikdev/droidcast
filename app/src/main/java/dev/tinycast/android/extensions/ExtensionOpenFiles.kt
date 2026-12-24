package dev.tinycast.android.extensions

import java.io.Closeable
import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile

/** Node file descriptors for one running command. The caller checks where a file is; all of them close with the command. */
internal class ExtensionOpenFiles : Closeable {
    private class Open(val file: RandomAccessFile, val flags: Int)
    private val files = HashMap<Int, Open>()
    private var next = 3
    private var closed = false

    @Synchronized fun open(file: File, flags: Int): Int {
        check(!closed) { "This command session has ended" }
        if (files.size >= MAX_OPEN) throw NodeError("EMFILE: too many open files", "EMFILE")
        if (file.isDirectory) throw NodeError("EISDIR: illegal operation on a directory, open '${file.name}'", "EISDIR")
        if (flags and CREATE != 0) {
            if (file.parentFile?.isDirectory != true) throw FileNotFoundException(file.name)
            if (!file.createNewFile() && flags and EXCLUSIVE != 0) throw NodeError("EEXIST: file already exists, open '${file.name}'", "EEXIST")
        } else if (!file.exists()) throw FileNotFoundException(file.name)
        val opened = RandomAccessFile(file, if (flags and ACCESS == READ_ONLY) "r" else "rw")
        if (flags and TRUNCATE != 0 && flags and ACCESS != READ_ONLY) opened.setLength(0)
        return next++.also { files[it] = Open(opened, flags) }
    }
    @Synchronized fun close(fd: Int) = (files.remove(fd) ?: throw badDescriptor()).file.close()
    @Synchronized fun read(fd: Int, length: Int, position: Long?): ByteArray {
        val open = files[fd]?.takeIf { it.flags and ACCESS != WRITE_ONLY } ?: throw badDescriptor()
        require(length in 0..MAX_READ) { "fs reads are limited to 1 MB at a time" }
        return open.at(position) { val bytes = ByteArray(length); bytes.copyOf(read(bytes).coerceAtLeast(0)) }
    }
    @Synchronized fun write(fd: Int, bytes: ByteArray, position: Long?): Int {
        val open = files[fd]?.takeIf { it.flags and ACCESS != READ_ONLY } ?: throw badDescriptor()
        require(bytes.size <= MAX_WRITE) { "fs writes are limited to 4 MB at a time" }
        open.at(position, append = open.flags and APPEND != 0) { write(bytes) }
        return bytes.size
    }
    /** Without a position (in Node, null or -1) the descriptor's own one is used and moves on. An explicit one leaves it alone. */
    private fun <T> Open.at(position: Long?, append: Boolean = false, block: RandomAccessFile.() -> T): T {
        val explicit = position?.takeIf { it != -1L }
        if (explicit == null && !append) return file.block()
        val before = file.filePointer
        file.seek(if (append) file.length() else explicit!!)
        return try { file.block() } finally { if (explicit != null) file.seek(before) }
    }
    private fun badDescriptor() = NodeError("EBADF: bad file descriptor", "EBADF")
    @Synchronized override fun close() { closed = true; files.values.forEach { runCatching { it.file.close() } }; files.clear() }

    companion object {
        private const val MAX_OPEN = 64
        private const val MAX_READ = 1024 * 1024
        private const val MAX_WRITE = 4 * 1024 * 1024
        // The runtime's fs.constants, which are those of macOS.
        private const val ACCESS = 3; private const val READ_ONLY = 0; private const val WRITE_ONLY = 1
        private const val APPEND = 8; private const val CREATE = 512; private const val TRUNCATE = 1024; private const val EXCLUSIVE = 2048
        /** Whether opening like this can change the file or its folder. */
        fun writes(flags: Int) = flags and (ACCESS or CREATE or TRUNCATE) != 0
    }
}
