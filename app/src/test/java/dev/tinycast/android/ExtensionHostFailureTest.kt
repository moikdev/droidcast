package dev.tinycast.android

import dev.tinycast.android.extensions.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** An extension's code reads English in every language; the person reads the language that is shown. */
class ExtensionHostFailureTest {
    @get:Rule val english = EnglishText()
    private val busy = KeptText(R.string.extensions_too_many_requests_at_once_try_again)
    private fun german() = Languages.use(FileWords("de"), FileWords("en"))

    @Test fun codeReadsEnglishAndPeopleReadTheirLanguage() {
        german()
        listOf(HostRefusal(busy), HostFailure(busy), MissingFile(busy), ConnectionFailure(busy)).forEach {
            assertEquals("Too many requests at once. Try again.", it.message)
            assertEquals("Zu viele Anfragen auf einmal. Versuche es erneut.", (it as Throwable).said()!!.text)
        }
        val hidden = HostFailure(busy, forCode = "Unavailable")
        assertEquals("Unavailable", hidden.message); assertEquals(busy, hidden.said())
        assertEquals("extension's own words", IllegalStateException("extension's own words").said()!!.text)
    }

    @Test fun aFailureThatStopsTheCommandIsShownInTheLanguageWithItsStack() {
        german()
        val failures = HostFailures().apply { remember(HostFailure(busy)); remember(IllegalStateException("not for people")) }
        val shown = failures.explain("Error: Too many requests at once. Try again.\n    at run (command.js:1:2)")
        assertEquals("Fehler: Zu viele Anfragen auf einmal. Versuche es erneut.\n    at run (command.js:1:2)", shown.text)
        assertEquals("Error: Too many requests at once. Try again.\n    at run (command.js:1:2)", shown.english)
        // What the extension's own code says is never changed.
        listOf("Error: not for people\n    at run (command.js:1:2)", "TypeError: x is undefined", "").forEach { assertEquals(it, failures.explain(it).text) }
        assertEquals(3000, failures.explain("x".repeat(9000)).text.length)
    }

    @Test fun yourOwnRefusalIsShownWithoutAStack() {
        german()
        val report = "Error: You chose not to run this command\n    at run (command.js:1:2)"
        val failures = HostFailures()
        assertEquals("You chose not to run this command", failures.explain(report).text)
        failures.remember(HostFailure(KeptText(R.string.extensions_you_chose_not_to_run_this_command)))
        assertEquals("Du hast diesen Befehl nicht ausgeführt", failures.explain(report).text)
    }

    @Test fun onlyRecentFailuresAreKept() {
        german()
        val failures = HostFailures().apply { remember(HostFailure(busy)); repeat(32) { remember(HostFailure(KeptText(R.string.extensions_error, "$it"))) } }
        assertEquals("Error: Too many requests at once. Try again.", failures.explain("Error: Too many requests at once. Try again.").text)
    }
}
