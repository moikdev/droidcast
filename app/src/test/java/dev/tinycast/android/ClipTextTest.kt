package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ClipTextTest {
    @get:Rule val english = EnglishText()

    @Test fun textIsFiledUnderOneTypeLikeTinycast() {
        mapOf(
            ClipType.LINK to listOf("https://apple.com", "http://apple.com/path?q=1", "apple.com", "apple.com/store", "www.Apple.com",
                "vscode://file/tmp/x", "docs.google.com", "bit.ly/abc", "  https://apple.com\n"),
            ClipType.TEXT to listOf("hi@apple.com", "mailto:hi@apple.com", "report.pdf", "index.html", "App.swift", "Safari.app", "hello world",
                "visit apple.com today", "3.14", "", "   ", "no-dot-at-all", "@apple.com", "line one\nline two", "://", "apple..com", ".com",
                "https://apple.com/" + "a".repeat(4096), "645075", "red", "#12345", "rgb(1,2)", "facade", "decade"),
            ClipType.COLOR to listOf("#FF5733", "FF5733", "#0f0", "#0f08", "#645075", "rgb(255, 87, 51)", "rgba(255 87 51 / 50%)", "hsl(11, 100%, 60%)", "oklch(68% 0.21 33.7)", " #fff ")
        ).forEach { (type, samples) -> samples.forEach { assertEquals("“${it.take(40)}”", type, ClipText.type(it)) } }
    }

    @Test fun colorsKeepTheirExactChannelsAndMalformedOnesAreRefused() {
        fun hex(text: String) = ClipText.color(text)?.let { "%08X".format(it) }
        assertEquals("FFFF5733", hex("#FF5733")); assertEquals("FF00FF00", hex("#0f0")); assertEquals("8800FF00", hex("#0f08"))
        assertEquals("80112233", hex("#11223380")); assertEquals("80FF5733", hex("rgb(255 87 51 / 0.5)"))
        assertEquals("FFFF0000", hex("hsl(0, 100%, 50%)")); assertEquals("FF0000FF", hex("hsl(-120deg 100% 50%)"))
        assertEquals("FFFFFFFF", hex("rgb(999, 100%, 300)")); assertEquals("FF808080", hex("hsl(200, 0%, 50%)"))
        assertEquals("80FF0000", hex("oklch(62.8% 0.2577 29.23deg / 50%)"))
        listOf("rgb(255,,87,51)", "rgb(0 255 / 0.5)", "rgb(1,2,3/4)", "hsl(120, 100, 50)", "rgb(NaN,0,0)", "rgb(0x10,0,0)", "rgb(1e2,0,0)",
            "hsl(Infinity,1%,1%)", "rgb()", "()", "#", "##fff", "#ggg", "rgb(1,2,3,4,5)", "lab(1 2 3)", "#" + "f".repeat(5000)).forEach { assertNull(it.take(30), ClipText.color(it)) }
    }

    @Test fun onlyWebLinksCanBeOpened() {
        assertEquals("https://apple.com/store", ClipText.webLink("apple.com/store"))
        // Android compares schemes exactly, so no browser is found for `HTTPS:`.
        assertEquals("http://Apple.com/Store", ClipText.webLink(" HTTP://Apple.com/Store "))
        assertEquals("https://apple.com", ClipText.webLink("Https://apple.com"))
        listOf("intent://scan#Intent;end", "file:///data/data/x", "javascript:alert(1)", "vscode://file/x", "hello", "a@b.com").forEach { assertNull(it, ClipText.webLink(it)) }
    }

    @Test fun savedTextStaysWithinWhatABackupAccepts() {
        val item = SavedItem("clips:one", "Name", "x".repeat(131_072))
        ClipText.validate(item)
        listOf(item.copy(body = item.body + "x"), item.copy(body = " \n"), item.copy(title = "x".repeat(513)))
            .forEach { assertThrows(IllegalArgumentException::class.java) { ClipText.validate(it) } }
    }
}
