package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ClipImageRulesTest {
    @get:Rule val english = EnglishText()

    private val image = ClipImage("files:image:00000000-0000-0000-0000-000000000001", "Photo", "image/jpeg", 300, 400, 10)
    private fun rejection(block: () -> Unit) = assertThrows(ClipImageRejected::class.java) { block() }.message

    @Test fun copyStopsAtTheLimitAndSaysWhichSideFailed() {
        val output = ByteArrayOutputStream()
        assertEquals(100_000L, ClipImageRules.copy(ByteArrayInputStream(ByteArray(100_000) { 7 }), output, 100_000))
        assertTrue(output.toByteArray().all { it == 7.toByte() }); assertEquals(100_000, output.size())
        assertEquals(ClipImageRules.TOO_LARGE, rejection { ClipImageRules.copy(ByteArrayInputStream(ByteArray(100_001)), ByteArrayOutputStream(), 100_000) })
        var produced = 0L
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(buffer: ByteArray): Int { produced += buffer.size; return buffer.size }
        }
        assertEquals(ClipImageRules.TOO_LARGE, rejection { ClipImageRules.copy(endless, ByteArrayOutputStream(), 100_000) })
        assertTrue("Reading must stop at the limit", produced <= 200_000)
        val broken = object : InputStream() { override fun read(): Int = error("provider bug") }
        assertEquals(ClipImageRules.UNREADABLE, rejection { ClipImageRules.copy(broken, ByteArrayOutputStream()) })
        val full = object : OutputStream() { override fun write(value: Int) = throw IOException("No space left on device") }
        assertEquals(ClipImageRules.LOW_STORAGE, rejection { ClipImageRules.copy(ByteArrayInputStream(ByteArray(10)), full) })
        assertThrows(InterruptedException::class.java) { ClipImageRules.copy(endless, ByteArrayOutputStream()) { throw InterruptedException() } }
    }

    @Test fun dimensionsAreBoundedWithoutOverflow() {
        ClipImageRules.checkSize(8160, 6120); ClipImageRules.checkSize(32_768, 1)
        listOf(8001 to 8001, 32_769 to 1, Int.MAX_VALUE to Int.MAX_VALUE).forEach { (width, height) ->
            assertEquals(ClipImageRules.TOO_LARGE, rejection { ClipImageRules.checkSize(width, height) })
        }
        listOf(0 to 10, -1 to -1).forEach { (width, height) -> assertEquals(ClipImageRules.UNSUPPORTED, rejection { ClipImageRules.checkSize(width, height) }) }
        assertEquals(1, ClipImageRules.sampleSize(256, 100, 256)); assertEquals(2, ClipImageRules.sampleSize(257, 100, 256))
        assertEquals(128, ClipImageRules.sampleSize(1, 32_768, 256))
    }

    @Test fun listRoundTripsAndADamagedOneIsNotMistakenForEmpty() {
        val odd = image.copy(title = "日本 \"photo\"\n.jpg")
        ClipImageRules.decode(ClipImageRules.encode(listOf(odd))).let { assertEquals(listOf(odd), it.items); assertTrue(it.whole) }
        ClipImageRules.decode("[]").let { assertTrue(it.items.isEmpty()); assertTrue(it.whole) }
        val valid = ClipImageRules.encode(listOf(image))
        listOf("", "{", "[{}]", valid.replace("image/jpeg", "image/svg+xml"), valid.replace("files:image:0", "files:image:../../0")).forEach {
            val stored = ClipImageRules.decode(it); assertTrue(it, stored.items.isEmpty()); assertFalse(it, stored.whole)
        }
        ClipImageRules.decode(valid.dropLast(1) + ",{}]").let { assertEquals("One bad entry costs only itself", listOf(image), it.items); assertFalse(it.whole) }
    }

    @Test fun onlyFinishedFilesHaveAnId() {
        assertEquals(image.id, ClipImageRules.idOf(image.fileName))
        listOf(image.fileName.substringBefore('.'), "photo.jpg", ".jpg", "").forEach { assertNull(it, ClipImageRules.idOf(it)) }
    }

    @Test fun collectionIsBoundedByCountAndTotalSize() {
        ClipImageRules.validate(List(99) { image }, image)
        assertThrows(IllegalArgumentException::class.java) { ClipImageRules.validate(List(100) { image }, image) }
        val large = image.copy(bytes = ClipImageRules.MAX_BYTES)
        ClipImageRules.validate(List(24) { large }, large)
        assertThrows(IllegalArgumentException::class.java) { ClipImageRules.validate(List(25) { large }, large) }
        assertEquals("Trip", ClipImageRules.title("  Trip "))
        listOf(" ", "x".repeat(513)).forEach { assertThrows(IllegalArgumentException::class.java) { ClipImageRules.title(it) } }
    }

    @Test fun imagesStayOutOfPortableBackups() {
        // The prefix is what keeps pins, aliases, ranking and shortcuts for an image out of an export.
        assertTrue(image.command().id.startsWith("files:")); assertEquals(ClipType.IMAGE, ClipType.of(image.command()))
    }
}
