package dev.tinycast.android

import dev.tinycast.android.extensions.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ExtensionHostApisTest {
    @get:Rule val english = EnglishText()
    private val challenge = "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM"
    private fun url(state: String = "&state=one%2Btwo", method: String = "S256", base: String = "https://auth.example.test/authorize") =
        "$base?client_id=fixture&code_challenge=$challenge&code_challenge_method=$method$state"
    private fun rejected(url: String, scheme: String = "raycast") =
        assertThrows(IllegalArgumentException::class.java) { ExtensionSignInRequest.parse(url, scheme) }.message!!

    @Test fun signInNeedsHttpsPkceStateAndAKnownRedirect() {
        assertEquals("auth.example.test", ExtensionSignInRequest.parse(url(), "raycast").host)
        for (base in listOf("http://auth.example.test/a", "javascript:alert(1)", "https://", "https://name@auth.example.test/a", "intent://auth.example.test", ""))
            assertTrue(base, rejected(url(base = base)).contains("https"))
        assertTrue(rejected(url(method = "plain")).contains("S256"))
        assertTrue(rejected(url() + "&code_challenge_method=plain").contains("S256"))
        for (state in listOf("", "&state=", "&state=a&state=a")) assertTrue(state, rejected(url(state)).contains("state"))
        for (scheme in listOf("https", "droidcast", "")) rejected(url(), scheme)
        rejected(url() + "&x=" + "a".repeat(9000))
        // The state must come from the query, not from a fragment the provider never sees.
        assertTrue(rejected(url("") + "#&state=one").contains("state"))
    }

    @Test fun onlyTheMatchingRedirectIsAccepted() {
        val web = ExtensionSignInRequest.parse(url(), "raycast")
        assertTrue(web.accepts("raycast://oauth?code=a&state=one%2Btwo"))
        assertTrue(web.accepts("raycast://oauth/?package_name=Extension&state=one%2Btwo&error=access_denied"))
        for (bad in listOf(null, "", "raycast://oauth", "raycast://oauth?code=a", "raycast://oauth?code=a&state=", "raycast://oauth?code=a&state=wrong",
            "raycast://oauth?state=one%2Btwo&state=one%2Btwo", "raycast://oauth?state=one+two", "raycast://oauth#state=one%2Btwo", "raycast://other?state=one%2Btwo",
            "raycast://oauth.evil?state=one%2Btwo", "com.raycast:/oauth?state=one%2Btwo", "https://oauth?state=one%2Btwo", "raycast://oauth?state=one%2Btwo&x=" + "a".repeat(9000)))
            assertFalse(bad, web.accepts(bad))
        val app = ExtensionSignInRequest.parse(url(), "com.raycast")
        assertTrue(app.accepts("com.raycast:/oauth?package_name=Extension&code=a&state=one%2Btwo"))
        assertFalse(app.accepts("raycast://oauth?code=a&state=one%2Btwo"))
    }

    private fun signIn(prompts: ExtensionPrompts, timeout: Long = 60_000, opened: MutableList<String> = mutableListOf(), block: suspend CoroutineScope.(Deferred<Result<String>>) -> Unit) = runBlocking {
        val result = async(start = CoroutineStart.UNDISPATCHED) {
            try { Result.success(ExtensionSignIn.authorize(prompts, "Fixture", ExtensionSignInRequest.parse(url(), "raycast"), timeout) { opened += it }) }
            catch (failure: IllegalStateException) { Result.failure(failure) }
        }
        try { block(result) } finally { result.cancelAndJoin(); assertFalse(ExtensionSignIn.waiting); assertNull(prompts.current) }
    }
    private suspend fun ExtensionPrompts.next(after: ExtensionPrompt? = null): ExtensionPrompt { while (current == null || current === after) yield(); return current!! }

    @Test fun nothingOpensBeforeConsentAndARedirectWorksOnce() {
        val prompts = ExtensionPrompts(); val opened = mutableListOf<String>()
        signIn(prompts, opened = opened) { result ->
            val consent = prompts.next()
            assertTrue(consent.title, consent.title.contains("auth.example.test"))
            assertTrue(opened.isEmpty())
            consent.answer.complete(true)
            prompts.next(consent)
            assertEquals(listOf(url()), opened)
            assertFalse(ExtensionSignIn.deliver("raycast://oauth?code=evil&state=wrong"))
            assertTrue("A forged redirect must not end the real sign-in", ExtensionSignIn.waiting && result.isActive)
            assertTrue(ExtensionSignIn.deliver("raycast://oauth?code=good&state=one%2Btwo"))
            assertFalse("Replayed redirect", ExtensionSignIn.deliver("raycast://oauth?code=good&state=one%2Btwo"))
            assertEquals("raycast://oauth?code=good&state=one%2Btwo", result.await().getOrThrow())
        }
        assertFalse(ExtensionSignIn.deliver("raycast://oauth?code=late&state=one%2Btwo"))
    }

    @Test fun declineCancelReopenTimeoutAndASecondRequestAllEndCleanly() {
        val prompts = ExtensionPrompts(); val opened = mutableListOf<String>()
        signIn(prompts, opened = opened) { result -> prompts.next().answer.complete(false); assertEquals("Sign-in was cancelled", result.await().exceptionOrNull()?.message) }
        assertTrue(opened.isEmpty())
        signIn(prompts, opened = opened) { result ->
            assertThrows(IllegalStateException::class.java) { runBlocking { ExtensionSignIn.authorize(ExtensionPrompts(), "Other", ExtensionSignInRequest.parse(url(), "raycast")) { fail() } } }
            val consent = prompts.next(); consent.answer.complete(true)
            val waiting = prompts.next(consent); waiting.answer.complete(true)
            val again = prompts.next(waiting); assertEquals(2, opened.size)
            again.answer.complete(false)
            assertEquals("Sign-in was cancelled", result.await().exceptionOrNull()?.message)
        }
        signIn(prompts, timeout = 30) { result -> prompts.next().answer.complete(true); assertTrue(result.await().exceptionOrNull()!!.message!!.contains("timed out")) }
        // Closing the command cancels its scope while the browser is still open.
        signIn(prompts) { result -> val consent = prompts.next(); consent.answer.complete(true); prompts.next(consent); result.cancelAndJoin() }
        assertFalse(ExtensionSignIn.deliver("raycast://oauth?code=late&state=one%2Btwo"))
    }

    @Test fun alertsAreBoundedAndDestructiveOnesSayso() {
        val plain = ExtensionPrompt.alert(JSONObject())
        assertEquals(listOf("Continue?", "", "Confirm", "Cancel", false), listOf(plain.title, plain.message, plain.confirm, plain.dismiss, plain.destructive))
        val alert = ExtensionPrompt.alert(JSONObject("""{"title":"${"t".repeat(500)}","message":"${"m".repeat(9000)}","primaryAction":{"title":"Delete","style":"destructive"},"dismissAction":{"title":"Keep"}}"""))
        assertEquals(200, alert.title.length); assertEquals(4000, alert.message.length)
        assertEquals("Delete", alert.confirm); assertEquals("Keep", alert.dismiss); assertTrue(alert.destructive)
    }

    @Test fun aCautiousQuestionIgnoresAnEarlyYesButNotAnEarlyNo() {
        val plain = ExtensionPrompt.alert(JSONObject()); plain.agree(0); assertTrue(plain.answer.isCompleted)
        val cautious = ExtensionPrompt("Share?", "", "Share", "Cancel", cautious = true)
        cautious.agree(9_000); assertFalse("Not on screen yet", cautious.answer.isCompleted)
        cautious.shownAt = 10_000
        cautious.agree(10_499); assertFalse(cautious.answer.isCompleted)
        // Tab and Enter typed for a form below: Tab moves to the yes, so the Enter after it is too early again.
        val typed = ExtensionPrompt("Share?", "", "Share", "Cancel", cautious = true); typed.typed(9_000)
        typed.agree(9_900); assertFalse("Not on screen yet", typed.answer.isCompleted)
        typed.shownAt = 10_000; typed.typed(12_000)
        typed.agree(12_499); assertFalse(typed.answer.isCompleted)
        typed.agree(12_500); assertTrue(typed.answer.isCompleted)
        cautious.agree(10_500); assertTrue(cautious.answer.isCompleted)
        val destructive = ExtensionPrompt.alert(JSONObject("""{"primaryAction":{"style":"destructive"}}"""))
        destructive.shownAt = 0; destructive.agree(100); assertFalse(destructive.answer.isCompleted)
    }

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }
    @Test fun cryptoMatchesPublishedVectors() {
        // RFC 4231 case 2, RFC 6070 cases 2 and 5, RFC 7914 section 11, NIST SP 800-38A F.2.1.
        assertEquals("5bdcc146bf60754e6a042426089575c75a003f089d2739839dec58b964ec3843", hex(ExtensionCrypto.hmac("sha256", "Jefe".toByteArray(), "what do ya want for nothing?".toByteArray())))
        assertEquals("b613679a0814d9ec772f95d778c35fc5ff1697c493715653c6c712144292c5ad", hex(ExtensionCrypto.hmac("SHA-256", ByteArray(0), ByteArray(0))))
        assertEquals("ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957", hex(ExtensionCrypto.pbkdf2("sha1", "password".toByteArray(), "salt".toByteArray(), 2, 20)))
        assertEquals("3d2eec4fe41c849b80c8d83662c0e44a8b291a964cf2f07038", hex(ExtensionCrypto.pbkdf2("sha1", "passwordPASSWORDpassword".toByteArray(), "saltSALTsaltSALTsaltSALTsaltSALTsalt".toByteArray(), 4096, 25)))
        assertEquals("55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc", hex(ExtensionCrypto.pbkdf2("sha256", "passwd".toByteArray(), "salt".toByteArray(), 1, 64)).take(64))
        val key = "2b7e151628aed2a6abf7158809cf4f3c".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val iv = ByteArray(16) { it.toByte() }; val block = "6bc1bee22e409f96e93d7e117393172a".chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val sealed = ExtensionCrypto.aes("cbc", false, key, iv, block, false)
        assertEquals("7649abac8119b246cee98e9b12e9197d", hex(sealed))
        assertArrayEquals(block, ExtensionCrypto.aes("cbc", true, key, iv, sealed, false))
        assertThrows(IllegalArgumentException::class.java) { ExtensionCrypto.hmac("whirlpool", key, key) }
        assertThrows(IllegalArgumentException::class.java) { ExtensionCrypto.pbkdf2("sha1", key, key, 2_000_001, 20) }
        assertThrows(IllegalArgumentException::class.java) { ExtensionCrypto.aes("gcm", false, key, iv, block, false) }
    }

    @Test fun unsupportedCallsNameTheApiAnAuthorWrote() {
        assertTrue(unsupportedApi("proc", "run").startsWith("child_process is not supported on Android"))
        assertTrue(unsupportedApi("websocket", "open").startsWith("WebSocket is not supported on Android"))
        assertTrue(unsupportedApi("system", "selectedFinderItems").startsWith("getSelectedFinderItems is not supported on Android"))
        assertTrue(unsupportedApi("system", "frontmostApplication").startsWith("getFrontmostApplication is not supported on Android"))
        assertEquals("zlib.gunzip is not supported on Android.", unsupportedApi("zlib", "gunzip"))
        assertEquals("future.call is not supported on Android.", unsupportedApi("future", "call"))
    }

    @Test fun subtitlesAreOneShortLineOrReset() {
        assertNull(commandSubtitle(null)); assertNull(commandSubtitle(JSONObject())); assertNull(commandSubtitle(JSONObject("""{"subtitle":null}""")))
        assertNull(commandSubtitle(JSONObject("""{"subtitle":"  "}""")))
        assertEquals("Row 3 of 9", commandSubtitle(JSONObject().put("subtitle", " Row 3\nof 9 ")))
        assertEquals(200, commandSubtitle(JSONObject().put("subtitle", "x".repeat(5000)))!!.length)
        assertThrows(IllegalArgumentException::class.java) { commandSubtitle(JSONObject().put("subtitle", 4)) }
    }

    @Test fun aFullCacheDropsOtherEntriesButKeepsTheNewWrite() {
        val caches = JSONObject()
        writeCache(caches, "a", "k1", "x".repeat(40), 100); writeCache(caches, "b", "k2", "x".repeat(40), 100)
        writeCache(caches, "b", "k3", "x".repeat(50), 100)
        assertFalse("Other namespaces give way first", caches.has("a"))
        assertEquals(2, caches.getJSONObject("b").length())
        writeCache(caches, "b", "k3", null, 100)
        assertFalse(caches.getJSONObject("b").has("k3"))
        assertThrows(IllegalArgumentException::class.java) { writeCache(caches, "b", "k4", "x".repeat(101), 100) }
        assertTrue("A rejected write keeps what was saved", caches.getJSONObject("b").has("k2"))
    }

    @Test fun cacheNamesCountTowardsTheLimitToo() {
        val caches = JSONObject()
        assertThrows(IllegalArgumentException::class.java) { writeCache(caches, "a", "k".repeat(101), "", 100) }
        assertThrows(IllegalArgumentException::class.java) { writeCache(caches, "n".repeat(101), "k", "", 100) }
        for (index in 0 until 50) writeCache(caches, "$index" + "n".repeat(60), "k", "", 100)
        writeCache(caches, "x".repeat(500), "k", null, 100)
        assertTrue("Stored ${caches.toString().length} characters", caches.toString().length < 150)
        assertTrue(caches.has("49" + "n".repeat(60)))
    }

    @Test fun keyDerivationIsBoundedAsAWholeAndEndsWithTheCommand() {
        val key = ByteArray(16)
        // 1024 bytes of MD5 output need 64 times the rounds that 16 bytes do.
        assertThrows(IllegalArgumentException::class.java) { ExtensionCrypto.pbkdf2("md5", key, key, 31_251, 1024) { fail("Work started") } }
        var checks = 0
        assertThrows(IllegalStateException::class.java) { ExtensionCrypto.pbkdf2("sha256", key, key, 2_000_000, 32) { check(++checks < 3) } }
        assertEquals(3, checks)
    }

    @Test fun anOrganizationsExtensionInstallsFromItsOwner() {
        val listing = JSONObject("""{"id":"1","name":"globalping","download_url":"https://example.com/a.zip","author":{"name":"Author","handle":"author"},"owner":{"handle":"globalping"}}""")
        val parsed = StoreExtension.parse(listing)
        assertEquals("globalping", parsed.handle); assertEquals("Author", parsed.author)
        assertEquals("The saved copy keeps it", parsed, StoreExtension.parse(parsed.json()))
        listing.remove("owner"); assertEquals("author", StoreExtension.parse(listing).handle)
    }
}
