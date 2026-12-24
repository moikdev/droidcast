package dev.tinycast.android

import dev.tinycast.android.extensions.ExtensionArchive
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionArchiveTest {
    @get:Rule val folder = TemporaryFolder()
    private val manifest = """{"name":"owned","commands":[{"name":"index","title":"Owned"}]}"""
    private val limit = 16 * 1024 * 1024

    private fun extract(vararg files: Pair<String, Int>): File {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            fun add(name: String, body: ByteArray) { zip.putNextEntry(ZipEntry(name)); zip.write(body); zip.closeEntry() }
            add("package.json", manifest.toByteArray()); add("index.js", "module.exports={}".toByteArray())
            files.forEach { (name, size) -> add(name, ByteArray(size)) }
        }
        return ExtensionArchive.extract(bytes.toByteArray(), folder.newFolder())
    }

    @Test fun aSourceMapOverTheFileLimitIsLeftOutAndTheExtensionInstalls() {
        val root = extract("index.js.map" to limit + 1, "other.js.map" to limit, "assets/icon.png" to 4)
        assertFalse(File(root, "index.js.map").exists())
        assertEquals(limit.toLong(), File(root, "other.js.map").length())
        assertTrue(File(root, "index.js").isFile && File(root, "assets/icon.png").isFile)
    }

    @Test fun anyOtherFileOverTheLimitStillStopsTheInstall() {
        for (name in listOf("big.js", "assets/data.map", "index.js.map.bin")) {
            assertThrows(name, IllegalArgumentException::class.java) { extract(name to limit + 1) }
        }
    }

    @Test fun aSkippedSourceMapStillCountsTowardTheTotalLimit() {
        assertThrows(IllegalArgumentException::class.java) { extract("index.js.map" to 96 * 1024 * 1024) }
    }
}
