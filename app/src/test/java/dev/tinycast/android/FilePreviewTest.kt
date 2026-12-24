package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test
import java.io.InputStream

class FilePreviewTest {
    private fun decode(text: String, limit: Int = Int.MAX_VALUE) = text.toByteArray().let { FileText.decode(it.copyOf(minOf(it.size, limit)), it.size <= limit) }

    @Test fun textIsDecidedFromItsBytes() {
        assertEquals("héllo ✓", decode("héllo ✓")); assertEquals("", decode("")); assertEquals("marked", decode("\uFEFFmarked"))
        assertNull(FileText.decode(byteArrayOf(65, 0, 66), true))
        assertNull("UTF-16 is not UTF-8", FileText.decode("hello".toByteArray(Charsets.UTF_16LE), true))
        assertNull(FileText.decode(byteArrayOf(0xC3.toByte(), 0x28), true))
    }
    @Test fun aCharacterCutByTheLimitIsNotDamage() {
        // Each check mark is three bytes, so limits 4 and 5 land inside the second one.
        for (limit in 4..5) assertEquals("✓", decode("✓✓", limit))
        assertNull("A complete file that ends mid character is damaged", FileText.decode("✓".toByteArray().copyOf(2), true))
    }
    @Test fun readingStopsAtTheLimit() {
        val endless = object : InputStream() { override fun read() = 'a'.code; override fun read(b: ByteArray, off: Int, len: Int): Int { b.fill(97, off, off + minOf(len, 7)); return minOf(len, 7) } }
        assertEquals(1000, FileText.prefix(endless, 1000).size)
        var checks = 0
        assertThrows(IllegalStateException::class.java) { FileText.prefix(endless, 1000, { check(++checks < 3) }) }
        assertEquals(3, FileText.prefix("abc".byteInputStream(), 1000).size)
    }
    @Test fun kindsFollowTypeThenName() {
        fun kind(name: String, mime: String) = FilePreviewKind.of(name, mime)
        assertEquals(FilePreviewKind.ICON, kind("Photos.jpg", "vnd.android.document/directory"))
        assertEquals(FilePreviewKind.PICTURE, kind("a.bin", "image/png")); assertEquals(FilePreviewKind.TEXT, kind("a.svg", "image/svg+xml"))
        assertEquals(FilePreviewKind.PDF, kind("a", "application/pdf")); assertEquals(FilePreviewKind.PDF, kind("A.PDF", "application/octet-stream"))
        assertEquals("Android calls TypeScript a video", FilePreviewKind.TEXT, kind("index.ts", "video/mp2ts"))
        assertEquals(FilePreviewKind.MEDIA, kind("a.mp3", "audio/mpeg")); assertEquals(FilePreviewKind.TEXT, kind("a.unknown", "application/octet-stream"))
    }
    @Test fun picturesShrinkToTheLimit() {
        assertEquals(1, FilePreviews.sampleSize(1600, 900)); assertEquals(2, FilePreviews.sampleSize(1601, 900)); assertEquals(16, FilePreviews.sampleSize(20_000, 10))
        assertEquals(1, FilePreviews.sampleSize(0, 0))
    }
    @Test fun longLinesAreCut() {
        assertEquals(listOf("a", "", "b"), FilePreviews.lines("a\r\n\nb"))
        val rows = FilePreviews.lines("x".repeat(FilePreviews.LINE * 2 + 1))
        assertEquals(listOf(FilePreviews.LINE, FilePreviews.LINE, 1), rows.map { it.length })
    }
    @Test fun onlyTextFilesAreReadForTheirContents() {
        fun text(name: String, mime: String) = FileTextIndex.isText(IndexedDocument("id", "tree", "content://x", name, "D/$name", mime, 0))
        assertTrue(text("a", "text/plain")); assertTrue(text("Main.KT", "application/octet-stream")); assertTrue(text("a.json", "application/json"))
        assertFalse(text("a.zip", "application/zip")); assertFalse(text("notes.txt", "vnd.android.document/directory"))
    }
}
