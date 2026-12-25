package dev.tinycast.android

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

internal fun importFixture(name: String) = File("src/androidTest/assets/import/$name").readBytes()

/** Builds an Apple Archive by hand, so a test can say things Apple's encoder would refuse to. */
internal class ArchiveBuilder {
    private val archive = ByteArrayOutputStream()

    fun file(path: String, content: String) = apply { entry('F', path, content.toByteArray()) }
    fun entry(type: Char, path: String, content: ByteArray = ByteArray(0), extra: ByteArray = ByteArray(0), declared: Int = content.size) = apply {
        val name = path.toByteArray()
        val fields = "TYP1".toByteArray() + type.code.toByte() + "PATP".toByteArray() + short(name.size) + name + extra +
            if (type == 'F') "DATB".toByteArray() + int(declared) else ByteArray(0)
        archive.write("AA01".toByteArray() + short(fields.size + 6) + fields)
        archive.write(content)
    }
    fun raw(bytes: ByteArray) = apply { archive.write(bytes) }
    /** Stored blocks, which the container marks by giving both sizes the same value. */
    fun seal(blockSize: Int = 1 shl 20, magic: String = "pbze"): ByteArray {
        val output = ByteArrayOutputStream()
        output.write(magic.toByteArray() + long(blockSize.toLong()))
        archive.toByteArray().toList().chunked(blockSize).forEach { output.write(long(it.size.toLong()) + long(it.size.toLong()) + it.toByteArray()) }
        return output.toByteArray()
    }

    companion object {
        fun short(value: Int): ByteArray = ByteBuffer.allocate(2).order(ByteOrder.LITTLE_ENDIAN).putShort(value.toShort()).array()
        fun int(value: Int): ByteArray = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(value).array()
        fun long(value: Long): ByteArray = ByteBuffer.allocate(8).putLong(value).array()
    }
}

internal object RaycastBuilder {
    /** Java's own AES-GCM accepts a 16-byte nonce, like the provider Android falls back to. */
    fun seal(json: String, password: String = "synthetic", version: Int = 3, nonce: ByteArray = ByteArray(16) { 3 }, salt: ByteArray = ByteArray(16) { 2 }, payload: ByteArray = gzip(json.toByteArray())): ByteArray {
        val hex = { bytes: ByteArray -> bytes.joinToString("") { "%02x".format(it) } }
        val header = gzip("""{"encryption":{"iv":"${hex(nonce)}","salt":"${hex(salt)}"},"schemaVersion":$version}""".toByteArray())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(Scrypt.derive(password.toByteArray(), salt, 16384, 8, 32), "AES"), GCMParameterSpec(128, nonce))
        return "RAYCFG3\n".toByteArray() + ArchiveBuilder.int(header.size) + header + cipher.doFinal(payload)
    }
    fun gzip(bytes: ByteArray): ByteArray = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
}

class ImportContainersTest {
    @get:Rule val english = EnglishText()

    private fun files(bytes: ByteArray, maxDecoded: Long = 1 shl 26, maxEntries: Int = 1000): Map<String, ByteArray> {
        val result = LinkedHashMap<String, ByteArray>()
        AppleArchive.read(ByteArrayInputStream(bytes), maxDecoded, maxEntries) { path, content -> result[path] = content.readBytes() }
        return result
    }
    private fun refusal(work: () -> Unit): String = assertThrows(ImportFailure::class.java) { work() }.message!!
    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test fun opensArchivesSealedByApplesEncoder() {
        assertArrayEquals("bvxn".toByteArray(), importFixture("small.tinycast").copyOfRange(28, 32))
        assertEquals("Hi\n", files(importFixture("small.tinycast")).getValue("notes/Hello.md").decodeToString())
        assertArrayEquals("bvx2".toByteArray(), importFixture("sample.tinycast").copyOfRange(28, 32))
        val sample = files(importFixture("sample.tinycast"))
        // The generator's own arithmetic, repeated here, checks every byte the entropy coder produced.
        var seed = 7L
        fun next(): Int { seed = (seed * 48271) % 2147483647; return seed.toInt() }
        val words = "harbor lantern meadow copper violet orbit thistle granite willow ember".split(" ")
        val essay = "# Field notes\n\n" + (1..6000).joinToString(" ") { words[next() % 10] + next() % 97 } + "\n"
        assertEquals(essay, sample.getValue("notes/Field notes.md").decodeToString())
        assertArrayEquals(ByteArray(3000) { (next() % 256).toByte() }, sample.getValue("clipboard/images/a.png"))
    }

    @Test fun refusesEveryTruncationOfARealArchive() {
        val whole = importFixture("small.tinycast")
        // 12 bytes is an empty archive: a valid container that the manifest check refuses instead.
        for (length in 0 until whole.size) if (length != 12) assertThrows("$length", Exception::class.java) { files(whole.copyOf(length)) }
    }

    @Test fun corruptedCompressionFailsCleanlyOrStaysWithinItsDeclaredSize() {
        val whole = importFixture("sample.tinycast")
        val random = Random(4)
        repeat(3000) {
            val bytes = whole.copyOf()
            repeat(1 + random.nextInt(4)) { bytes[28 + random.nextInt(bytes.size - 28)] = random.nextInt(256).toByte() }
            try { files(bytes) } catch (_: ImportFailure) { } catch (_: java.io.IOException) { }
        }
    }

    @Test fun refusesTraversalLinksDuplicatesAndUnknownEntries() {
        for (path in listOf("../escape.md", "notes/../../escape.md", "/etc/passwd", "notes//a.md", "./a.md", "notes\\a.md", "a\u0000b", "C:a", "")) {
            assertTrue(path, "unsafe file path" in refusal { files(ArchiveBuilder().file(path, "x").seal()) })
        }
        for (type in "LHbcpsX") {
            val link = "LNKP".toByteArray() + ArchiveBuilder.short(4) + "/etc".toByteArray()
            assertTrue("links or special files" in refusal { files(ArchiveBuilder().entry(type, "notes", extra = link).seal()) })
        }
        assertTrue("twice" in refusal { files(ArchiveBuilder().file("a", "1").file("a", "2").seal()) })
        assertTrue("damaged" in refusal { files(ArchiveBuilder().file("notes/" + "a".repeat(600), "1").seal()) })
        assertEquals(1, files(ArchiveBuilder().file("notes/" + "a".repeat(255), "1").seal()).size)
        assertTrue("too many files" in refusal { files(ArchiveBuilder().file("a", "1").file("b", "2").file("c", "3").seal(), maxEntries = 2) })
        assertTrue("isn't compressed" in refusal { files(ArchiveBuilder().file("a", "1").seal(magic = "pbzx")) })
        assertThrows(Exception::class.java) { files(ArchiveBuilder().file("a", "1").raw("junk!!".toByteArray()).seal()) }
        assertThrows(Exception::class.java) { files(ArchiveBuilder().entry('F', "a", ByteArray(2), declared = Int.MAX_VALUE).seal()) }
    }

    @Test fun unreadFilesAndBlockBoundariesDoNotShiftTheNextEntry() {
        val archive = ArchiveBuilder().file("skipped", "s".repeat(5000)).file("read", "content").seal(blockSize = 61)
        var found = ""
        AppleArchive.read(ByteArrayInputStream(archive), 1 shl 20, 10) { path, content -> if (path == "read") found = content.readBytes().decodeToString() }
        assertEquals("content", found)
    }

    @Test fun stopsAnArchiveThatExpandsPastTheLimit() {
        // 8 MiB of zeros per block from a few dozen bytes: one literal, then matches of up to 271 bytes.
        val size = 1 shl 20
        val ops = ByteArrayOutputStream()
        ops.write(byteArrayOf(0xe1.toByte(), 0, 0x00, 0x01)) // literal 0, then 3 more at distance 1
        var made = 4
        while (made + 271 <= size) { ops.write(byteArrayOf(0xf0.toByte(), 0xff.toByte())); made += 271 }
        while (made < size) { val count = minOf(15, size - made); ops.write(0xf0 or count); made += count }
        ops.write(byteArrayOf(6, 0, 0, 0, 0, 0, 0, 0))
        val block = "bvxn".toByteArray() + ArchiveBuilder.int(size) + ArchiveBuilder.int(ops.size()) + ops.toByteArray() + "bvx$".toByteArray()
        assertTrue(Lzfse.decode(block, size).all { it == 0.toByte() })
        val header = "TYP1F".toByteArray() + "PATP".toByteArray() + ArchiveBuilder.short(1) + "z".toByteArray() + "DATC".toByteArray() + ByteArray(5) + byteArrayOf(1, 0, 0)
        val first = "AA01".toByteArray() + ArchiveBuilder.short(header.size + 6) + header
        val bomb = object : InputStream() {
            private var current = ByteArrayInputStream("pbze".toByteArray() + ArchiveBuilder.long(size.toLong()) +
                ArchiveBuilder.long(first.size.toLong()) + ArchiveBuilder.long(first.size.toLong()) + first)
            var blocks = 0
            override fun read(): Int = current.read().let { if (it >= 0) it else { blocks++; current = ByteArrayInputStream(ArchiveBuilder.long(size.toLong()) + ArchiveBuilder.long(block.size.toLong()) + block); current.read() } }
        }
        assertTrue("expands" in refusal { AppleArchive.read(bomb, 10L * size, 10) { _, content -> val sink = ByteArray(8192); while (content.read(sink) >= 0) Unit } })
        assertTrue("${bomb.blocks}", bomb.blocks <= 12)
    }

    @Test fun theOlderBlockTypeIsRefusedByName() {
        assertTrue("LZFSE variant" in refusal { Lzfse.decode("bvx1".toByteArray() + ByteArray(800), 100) })
    }

    @Test fun cancellingStopsABlockThatDecodesToNothing() {
        // Raw blocks of zero bytes, which are valid and never fill the output.
        val block = ("bvx-".toByteArray() + ByteArray(4)).let { empty -> ByteArray(8 * 1024) { empty[it % 8] } }
        Thread.currentThread().interrupt()
        try { assertThrows(InterruptedException::class.java) { Lzfse.decode(block, 1) } } finally { Thread.interrupted() }
    }

    @Test fun scryptMatchesRfc7914() {
        assertEquals("77d6576238657b203b19ca42c18a0497f16b4844e3074ae8dfdffa3fede21442fcd0069ded0948f8326a753a0fc81f17e8d3e0fb2e0d3628cf35e20c38d18906",
            hex(Scrypt.derive(ByteArray(0), ByteArray(0), 16, 1, 64)))
        assertEquals("7023bdcb3afd7348461c06cd81fd38ebfda8fbba904f8e3ea9b543f6545da1f2d5432955613f0fcf62d49705242a9af9e61e85dc0d651e40dfcf017b45575887",
            hex(Scrypt.derive("pleaseletmein".toByteArray(), "SodiumChloride".toByteArray(), 16384, 8, 64)))
        // The precomputed key in Tinycast's RaycastTests.
        assertEquals("6bde995d0108cc306025fb76b772bf5bbf54dd40ccc5828e8233b5db6fbc72eb", hex(Scrypt.derive("12345678".toByteArray(), ByteArray(16) { 0x22 }, 16384, 8, 32)))
    }

    @Test fun jsonIsStrictBoundedAndSkipsWithoutKeeping() {
        fun value(text: String) = BoundedJson(ByteArrayInputStream(text.toByteArray())).value()
        assertEquals(mapOf("a" to listOf(1.0, -2.5e3, true, null, "é\n\"/😀")), value("""{"a":[1,-2.5e3,true,null,"\u00e9\n\"\/\ud83d\ude00"]}"""))
        for (bad in listOf("", "{", "[1,]", "{\"a\":1,}", "{\"a\":1,\"a\":2}", "{\"a\":null,\"a\":null}", "{a:1}", "\"\u0001\"", "\"\\x\"", "\"\\u12g4\"", "\"open", "tru", "--1", "[1 2]")) {
            assertThrows(bad, ImportFailure::class.java) { value(bad) }
        }
        assertThrows(java.nio.charset.CharacterCodingException::class.java) { BoundedJson(ByteArrayInputStream(byteArrayOf('"'.code.toByte(), 0xc3.toByte(), 0x28, '"'.code.toByte()))).value() }
        assertTrue("nested" in refusal { value("[".repeat(100_000)) })
        assertTrue("nested" in refusal { BoundedJson(ByteArrayInputStream("[".repeat(100_000).toByteArray())).skip() })
        assertTrue("too large" in refusal { value("[" + "1,".repeat(5_000_000) + "1]") })
        // Empty objects are short in the file and large in memory.
        assertTrue("too large" in refusal { value("[" + "{},".repeat(200_000) + "1]") })
        assertEquals(BoundedJson.MAX_TEXT + 1, (value("\"" + "x".repeat(300_000) + "\"") as String).length)
        // A skipped section may be larger than any value the reader would keep.
        val skipped = BoundedJson(ByteArrayInputStream(("[" + "{\"some key\":[1,2]},".repeat(600_000) + "1] 7").toByteArray()))
        skipped.skip()
        assertEquals(7.0, skipped.value())
    }
}
