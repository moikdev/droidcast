package dev.tinycast.android.extensions

import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException

class ExtensionOpenFilesTest {
    @get:Rule val folder = TemporaryFolder()
    private val files = ExtensionOpenFiles()
    private val file get() = File(folder.root, "file")
    @After fun close() = files.close()

    private fun code(block: () -> Unit): String = try { block(); "none" } catch (error: NodeError) { error.code } catch (_: FileNotFoundException) { "ENOENT" }
    // Values of the runtime's OPEN_FLAGS.
    private val r = 0; private val rPlus = 2; private val w = 1 or 512 or 1024; private val wx = w or 2048; private val a = 1 or 512 or 8

    @Test fun exclusiveCreationIsALock() {
        val lock = files.open(file, wx)
        assertEquals("EEXIST", code { files.open(file, wx) })
        files.close(lock); file.delete()
        files.close(files.open(file, wx))
    }
    @Test fun missingFilesAndFoldersAreNodeErrors() {
        assertEquals("ENOENT", code { files.open(file, r) }); assertEquals("ENOENT", code { files.open(file, rPlus) })
        assertFalse(file.exists())
        assertEquals("ENOENT", code { files.open(File(folder.root, "none/file"), w) })
        assertEquals("EISDIR", code { files.open(folder.root, r) })
    }
    @Test fun readsAndWritesKeepOnePositionUnlessTheCallNamesOne() {
        file.writeText("0123456789")
        val fd = files.open(file, rPlus)
        assertEquals("012", String(files.read(fd, 3, null))); assertEquals("89", String(files.read(fd, 9, 8L)))
        assertEquals(1, files.write(fd, "x".toByteArray(), null)); assertEquals("456", String(files.read(fd, 3, null)))
        assertEquals("", String(files.read(fd, 3, 99L))); assertEquals("012x456789", file.readText())
        val append = files.open(file, a); files.write(append, "+".toByteArray(), 0L); assertEquals("012x456789+", file.readText())
        files.open(file, w); assertEquals("", file.readText())
    }
    /** Node: `position` may be null or -1, and writing at the end of a file moves the position there. */
    @Test fun minusOneIsTheOwnPositionAndAppendingMovesIt() {
        file.writeText("0123456789")
        val fd = files.open(file, rPlus)
        assertEquals("012", String(files.read(fd, 3, -1L))); assertEquals("345", String(files.read(fd, 3, null)))
        files.write(fd, "x".toByteArray(), -1L); assertEquals("012345x789", file.readText())
        val append = files.open(file, 2 or 512 or 8)
        assertEquals("01", String(files.read(append, 2, null)))
        files.write(append, "+".toByteArray(), 0L); assertEquals("2", String(files.read(append, 1, null)))
        files.write(append, "-".toByteArray(), null); assertEquals("", String(files.read(append, 9, null)))
        assertEquals("012345x789+-", file.readText())
    }
    @Test fun wrongDirectionClosedAndForeignDescriptorsFail() {
        file.writeText("data")
        val read = files.open(file, r); val write = files.open(file, 1)
        assertEquals("EBADF", code { files.write(read, byteArrayOf(1), null) }); assertEquals("EBADF", code { files.read(write, 1, null) })
        files.close(read)
        assertEquals("EBADF", code { files.read(read, 1, null) }); assertEquals("EBADF", code { files.close(read) }); assertEquals("EBADF", code { files.close(0) })
        assertEquals("data", file.readText())
        assertThrows(IllegalArgumentException::class.java) { files.read(files.open(file, r), 1024 * 1024 + 1, null) }
    }
    @Test fun openFilesAreLimitedAndEndWithTheCommand() {
        file.writeText("data")
        val all = List(64) { files.open(file, r) }
        assertEquals("EMFILE", code { files.open(file, r) })
        files.close(all.first()); val last = files.open(file, r)
        files.close()
        assertEquals("EBADF", code { files.read(last, 1, null) })
        assertThrows(IllegalStateException::class.java) { files.open(file, r) }
    }
    @Test fun onlyPlainReadingCountsAsReading() {
        assertFalse(ExtensionOpenFiles.writes(r)); assertFalse(ExtensionOpenFiles.writes(256))
        listOf(rPlus, w, wx, a, 512, 1024).forEach { assertTrue(ExtensionOpenFiles.writes(it)) }
    }
}
