package dev.tinycast.android

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class KeptTextTest {
    @get:Rule val english = EnglishText()

    @Test fun aKeptTextFollowsTheLanguageAndStaysEnglishForCode() {
        val failure = KeptText(R.string.ai_mcp_unavailable, KeptText(R.string.mcp_server_problem, "Notes", KeptText(R.string.mcp_sign_in_was_declined)))
        val wait = KeptText.count(R.plurals.ai_rate_limit_reached_try_again_in_seconds, 1) + KeptText.raw("quota: 5% left")
        assertEquals("MCP unavailable: Notes: Sign-in was declined.", failure.text)
        assertEquals("Rate limit reached. Try again in 1 second.\nquota: 5% left", wait.text)
        Languages.use(FileWords("de"), FileWords("en"))
        assertEquals("MCP nicht verfügbar: Notes: Die Anmeldung wurde abgelehnt.", failure.text)
        assertEquals("Anfragelimit erreicht. Versuche es in 1 Sekunde erneut.\nquota: 5% left", wait.text)
        assertEquals("MCP unavailable: Notes: Sign-in was declined.", failure.english)
        assertEquals("Rate limit reached. Try again in 1 second.\nquota: 5% left", wait.english)
    }

    @Test fun whatAModelOrAnExtensionReadsIsEnglish() {
        Languages.use(FileWords("ru"), FileWords("en"))
        val result = McpToolResult.failed("1", KeptText(R.string.mcp_mcp_is_turned_off))
        assertEquals("MCP is turned off.", result.content); assertEquals("MCP выключен.", result.problem!!.text)
        assertEquals("Fix grammar", TextAction.FIX.storedName)
    }
}
