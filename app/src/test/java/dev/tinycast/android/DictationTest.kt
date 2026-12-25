package dev.tinycast.android

import android.speech.SpeechRecognizer
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.tinycast.android.Dictation.Phase
import dev.tinycast.android.DictationLanguages.Status
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class DictationTest {
    @get:Rule val english = EnglishText()
    private class FakeSession(val route: SpeechRoute, val language: String, val listener: SpeechListener) : SpeechSession {
        var stopped = 0; var closed = 0
        override fun stop() { stopped++ }
        override fun close() { closed++ }
    }
    private class FakeEngine : SpeechEngine {
        var device = true
        var installedService: SpeechService? = null
        var support: SpeechLanguages? = SpeechLanguages(listOf("en-US"), listOf("it-IT"), listOf("fr-FR"))
        var answersLanguages = true
        var focusAvailable = true
        var failsAtOnce = false
        var call = false
        val sessions = mutableListOf<FakeSession>()
        var focusHeld = 0
        lateinit var loseFocus: () -> Unit
        var download: Pair<String, (ModelDownload) -> Unit>? = null
        override fun onDeviceAvailable() = device
        override fun service() = installedService
        override fun languages(result: (SpeechLanguages?) -> Unit) { if (answersLanguages) result(support) }
        override fun download(language: String, update: (ModelDownload) -> Unit) { download = language to update }
        override fun listen(route: SpeechRoute, language: String, listener: SpeechListener) = FakeSession(route, language, listener).also {
            sessions += it
            if (failsAtOnce) listener.failed(SpeechRecognizer.ERROR_CLIENT)
        }
        override fun holdAudio(lost: () -> Unit): (() -> Unit)? {
            if (!focusAvailable) return null
            focusHeld++; loseFocus = lost
            return { focusHeld-- }
        }
        override fun inCall() = call
    }
    private class FakeSettings(override var language: String? = "en-US", override var service: String? = null, override var adaptCapitals: Boolean = true) : DictationSettings

    private val engine = FakeEngine()
    private val settings = FakeSettings()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val dictation by lazy {
        Dictation(engine, settings) { delay, action -> val timer = delay to action; timers += timer; { timers.remove(timer) } }
    }
    private fun elapse(delay: Long) = timers.filter { it.first == delay }.also { assertTrue("no $delay ms timer", it.isNotEmpty()) }.forEach { timers.remove(it); it.second() }
    private fun listening(): FakeSession { dictation.refresh(); dictation.start(); return engine.sessions.last().also { it.listener.ready() } }
    private fun assertMicrophoneOff(session: FakeSession) {
        assertEquals(Phase.IDLE, dictation.phase); assertEquals(1, session.closed); assertEquals(0, engine.focusHeld); assertTrue(timers.isEmpty())
    }

    @Test fun nothingListensUntilStartIsCalled() {
        dictation.refresh()
        assertTrue(dictation.canStart); assertTrue(engine.sessions.isEmpty()); assertEquals(0, engine.focusHeld)
    }

    @Test fun partialTextIsPreviewedThenReplacedByTheResult() {
        val session = listening()
        assertEquals(SpeechRoute.DEVICE, session.route); assertEquals("en-US", session.language)
        session.listener.partial("call the")
        assertEquals("Call the", dictation.preview.text); assertEquals("", dictation.text.text)
        dictation.stop()
        assertEquals(1, session.stopped); assertEquals(Phase.FINISHING, dictation.phase)
        session.listener.result("call the dentist")
        assertEquals("Call the dentist", dictation.text.text); assertNull(dictation.notice); assertMicrophoneOff(session)
    }

    @Test fun silenceEndsTheSessionWithoutAskingTheRecognizerToStopAgain() {
        val session = listening()
        session.listener.partial("hello"); session.listener.ended()
        assertEquals(0, session.stopped); assertEquals(Phase.FINISHING, dictation.phase)
        session.listener.result("")
        assertEquals("Hello", dictation.text.text); assertMicrophoneOff(session)
    }

    @Test fun nothingArrivesAfterCancelOrClose() {
        val session = listening()
        session.listener.partial("secret"); dictation.cancel()
        assertMicrophoneOff(session)
        session.listener.partial("late"); session.listener.level(5f); session.listener.ended(); session.listener.result("late words"); session.listener.failed(SpeechRecognizer.ERROR_AUDIO)
        assertEquals("", dictation.text.text); assertEquals("", dictation.partial); assertEquals(Phase.IDLE, dictation.phase)
        assertTrue(dictation.notice!!.text.startsWith("Cancelled"))

        val next = listening()
        session.listener.result("words from the old session")
        assertEquals(Phase.LISTENING, dictation.phase); assertEquals("", dictation.text.text)
        dictation.close(); next.listener.result("late")
        assertEquals("", dictation.text.text); assertNull(dictation.notice); assertMicrophoneOff(next)
    }

    @Test fun cancelKeepsEarlierTextAndLeavingKeepsTheWordsHeard() {
        dictation.text = TextFieldValue("First.", TextRange(6))
        listening().listener.partial("dropped"); dictation.cancel()
        assertEquals("First.", dictation.text.text)
        val session = listening()
        session.listener.partial("second part"); dictation.leave()
        assertEquals("First. Second part", dictation.text.text); assertMicrophoneOff(session)
        assertEquals("Stopped because you left this screen.", dictation.notice!!.text)
        dictation.leave()
        assertEquals("First. Second part", dictation.text.text)
    }

    @Test fun audioFocusLossStopsAndKeepsTheReason() {
        val session = listening()
        session.listener.partial("before the call"); engine.loseFocus()
        assertEquals(1, session.stopped)
        engine.loseFocus()
        assertEquals(1, session.stopped)
        session.listener.result("before the call")
        assertEquals("Before the call", dictation.text.text); assertTrue(dictation.notice!!.text.contains("another app")); assertMicrophoneOff(session)
    }

    @Test fun aRecognizerTakingFocusWhileStartingDoesNotStopItself() {
        dictation.refresh(); dictation.start(); engine.loseFocus()
        assertEquals(0, engine.sessions.single().stopped); assertEquals(Phase.STARTING, dictation.phase)
    }

    @Test fun aCallThatComesInWhileStartingStopsTheMicrophone() {
        dictation.refresh(); dictation.start(); engine.loseFocus(); engine.call = true
        val session = engine.sessions.single()
        session.listener.ready()
        assertEquals(1, session.stopped); assertEquals(Phase.FINISHING, dictation.phase)
        session.listener.result("")
        assertTrue(dictation.notice!!.text.contains("another app")); assertMicrophoneOff(session)
        // Without a call, losing focus this early is the recognizer's own doing.
        engine.call = false
        dictation.start(); engine.loseFocus(); engine.sessions.last().listener.ready()
        assertEquals(Phase.LISTENING, dictation.phase)
    }

    @Test fun leavingDropsAStartThatWaitsForTheWindow() {
        listOf(dictation::leave, dictation::close).forEach { away ->
            dictation.startWhenFocused = true; away()
            assertFalse(dictation.startWhenFocused)
        }
    }

    @Test fun refusedFocusNeverOpensTheMicrophone() {
        engine.focusAvailable = false
        dictation.refresh(); dictation.start()
        assertTrue(engine.sessions.isEmpty()); assertEquals(Phase.IDLE, dictation.phase); assertTrue(dictation.notice!!.text.contains("using audio"))
    }

    @Test fun sessionsAreBoundedAndSilentRecognizersAreReleased() {
        val long = listening()
        elapse(Dictation.LENGTH_LIMIT)
        assertEquals(1, long.stopped)
        long.listener.partial("still here"); elapse(Dictation.REPLY_LIMIT)
        assertEquals("Still here", dictation.text.text); assertTrue(dictation.notice!!.text.contains("5 minutes")); assertMicrophoneOff(long)
        dictation.start()
        val silent = engine.sessions.last()
        elapse(Dictation.REPLY_LIMIT)
        assertMicrophoneOff(silent); assertTrue(dictation.notice!!.text.contains("did not answer"))
    }

    @Test fun errorsKeepWordsAndAnImmediateFailureIsReleased() {
        val session = listening()
        session.listener.partial("half a thought"); session.listener.failed(SpeechRecognizer.ERROR_NETWORK)
        assertEquals("Half a thought", dictation.text.text); assertTrue(dictation.notice!!.text.contains("network")); assertMicrophoneOff(session)
        val quiet = listening()
        quiet.listener.failed(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertEquals(Dictation.NOTHING_HEARD.text, dictation.notice!!.text)
        engine.failsAtOnce = true
        dictation.start()
        assertMicrophoneOff(engine.sessions.last()); assertTrue(dictation.notice!!.text.contains("code 5"))
        (1..15).plus(-7).forEach { assertTrue(Dictation.errorMessage(it).text.endsWith(".")) }
    }

    @Test fun aRefusalWhileStartingIsRetriedOnceAndCanBeStopped() {
        dictation.refresh(); dictation.start()
        val first = engine.sessions.single()
        first.listener.failed(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(1, first.closed); assertEquals(Phase.STARTING, dictation.phase); assertEquals(1, engine.focusHeld)
        elapse(Dictation.RETRY_DELAY)
        val second = engine.sessions.last()
        assertEquals(2, engine.sessions.size)
        second.listener.failed(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertEquals(2, engine.sessions.size); assertMicrophoneOff(second); assertTrue(dictation.notice!!.text.contains("busy"))

        listOf(dictation::cancel, { dictation.stop() }, dictation::leave).forEach { stop ->
            dictation.start(); engine.sessions.last().listener.failed(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)
            val opened = engine.sessions.size
            stop()
            assertMicrophoneOff(engine.sessions.last()); assertEquals(opened, engine.sessions.size)
        }
        val listening = listening(); val opened = engine.sessions.size
        listening.listener.failed(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        assertMicrophoneOff(listening); assertEquals("only before the microphone is ready", opened, engine.sessions.size)
    }

    @Test fun aServiceIsNeverUsedWithoutAChoiceForThatExactService() {
        engine.device = false; engine.installedService = SpeechService("a/.Speech", "A")
        dictation.refresh(); dictation.start()
        assertNull(dictation.route); assertTrue(engine.sessions.isEmpty())
        dictation.allowService(engine.installedService)
        assertTrue("choosing must not start listening", engine.sessions.isEmpty())
        assertEquals("a/.Speech", settings.service)
        assertEquals(SpeechRoute.SERVICE, listening().route); dictation.cancel()
        engine.installedService = SpeechService("b/.Speech", "B")
        dictation.refresh()
        assertNull(dictation.route); assertFalse(dictation.canStart)
        engine.device = true; dictation.refresh()
        assertEquals(SpeechRoute.DEVICE, dictation.route)
    }

    @Test fun speechNeverGoesToAServiceThatReplacedTheChosenOne() {
        val chosen = SpeechService("a/A", "Chosen"); val other = SpeechService("b/B", "Other")
        engine.device = false; engine.installedService = chosen
        dictation.refresh(); dictation.allowService(chosen)
        engine.installedService = other // The screen has not looked again yet.
        dictation.start()
        assertTrue(engine.sessions.isEmpty()); assertEquals(0, engine.focusHeld); assertEquals(Phase.IDLE, dictation.phase)
        assertTrue(dictation.notice!!.text.contains("changed")); assertEquals(other, dictation.service); assertNull(dictation.route)

        engine.installedService = chosen; dictation.refresh(); dictation.start()
        engine.sessions.single().listener.failed(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
        engine.installedService = other; elapse(Dictation.RETRY_DELAY)
        assertEquals("Nor on the second try", 1, engine.sessions.size); assertFalse(dictation.busy); assertEquals(0, engine.focusHeld)
    }

    @Test fun languagesMustBeOnTheDeviceAndDownloadsReport() {
        dictation.refresh()
        dictation.chooseLanguage("fr-FR")
        assertEquals("fr-FR" to Status.DOWNLOADABLE, dictation.language); dictation.start()
        assertTrue(engine.sessions.isEmpty())
        dictation.download()
        val (tag, update) = engine.download!!
        assertEquals("fr-FR", tag); assertEquals(-1, dictation.downloading)
        update(ModelDownload.Progress(40)); assertEquals(40, dictation.downloading)
        dictation.refresh(); update(ModelDownload.Progress(60)); assertEquals("a refocus must not lose the download", 60, dictation.downloading)
        update(ModelDownload.Failed); assertNull(dictation.downloading); assertTrue(dictation.notice!!.text.contains("was not downloaded"))
        dictation.download(); elapse(Dictation.DOWNLOAD_LIMIT)
        assertNull("a silent recognizer must not leave the screen waiting", dictation.downloading); assertTrue(dictation.notice!!.text.contains("come back later"))
        dictation.download(); engine.support = SpeechLanguages(listOf("en-US", "fr-FR"), emptyList(), emptyList())
        engine.download!!.second(ModelDownload.Done)
        assertTrue(dictation.canStart); assertNull(dictation.downloading)
        dictation.chooseLanguage("xx-XX")
        assertEquals(Status.UNSUPPORTED, dictation.language.second); assertFalse(dictation.canStart)
        dictation.close(); engine.download!!.second(ModelDownload.Failed)
        assertNull(dictation.notice)
    }

    @Test fun aRecognizerThatCannotListLanguagesMayStillBeTried() {
        engine.answersLanguages = false
        dictation.refresh()
        assertFalse(dictation.canStart); elapse(Dictation.CHECK_LIMIT)
        assertTrue(dictation.canStart); assertEquals("en-US" to Status.UNKNOWN, dictation.language)
    }

    @Test fun languageMatchingPrefersTheExactRegionThenTheSameLanguage() {
        val languages = SpeechLanguages(listOf("en_US", "cmn-Hans-CN"), listOf("it-IT"), listOf("en-GB", "id-ID"))
        assertEquals("en-GB" to Status.DOWNLOADABLE, DictationLanguages.find("en-GB", languages))
        assertEquals("en_US" to Status.INSTALLED, DictationLanguages.find("en-ID", languages))
        assertEquals("cmn-Hans-CN" to Status.INSTALLED, DictationLanguages.find("zh-CN", languages))
        assertEquals("id-ID" to Status.DOWNLOADABLE, DictationLanguages.find("in-ID", languages))
        assertEquals("it-IT" to Status.PENDING, DictationLanguages.find("it-CH", languages))
        assertEquals("sw-KE" to Status.UNSUPPORTED, DictationLanguages.find("sw-KE", languages))
        assertEquals("sw-KE" to Status.UNKNOWN, DictationLanguages.find("sw-KE", SpeechLanguages(emptyList(), emptyList(), emptyList())))
        assertEquals("French (Canada)", DictationLanguages.name("fr-CA", Locale.US))
        assertEquals(DictationLanguages.common.size, DictationLanguages.common.map { DictationLanguages.name(it, Locale.US) }.distinct().size)
    }

    // The first nine rows are Tinycast's DictationTests.
    @Test fun capitalsAndSpacesFollowTheTextAroundTheCaret() {
        listOf(
            listOf("hello", "", "", "Hello"), listOf("World", "Hello", "", " world"), listOf("world", "Hello.", "", " World"),
            listOf("hello", "Wait. ", "", "Hello"), listOf("hello", "Wait\n  ", "", "Hello"), listOf("World", "Hello ", "again", "world "),
            listOf("hello", "(", ")", "hello"), listOf("application", "l’", "", "application"), listOf("World ", "prefix. ", " suffix", "World "),
            listOf("I think so", "well", "", " I think so"), listOf("I'm here", "well", "", " I'm here"), listOf("NASA called", "today", "", " NASA called"),
            listOf("It works", "today", "", " it works"), listOf("éclair", "", "", "Éclair"), listOf("你好", "a", "", " 你好"), listOf("", "a", "b", "")
        ).forEach { (words, before, after, expected) -> assertEquals("$before|$words|$after", expected, DictationText.fit(words, before, after, true)) }
        assertEquals(" Tinycast ", DictationText.fit("Tinycast", "Use", "again", false))
        assertEquals("hello", DictationText.fit("hello", "", "", false))
    }

    @Test fun wordsReplaceTheSelectionAndHostileTextIsBounded() {
        val field = DictationText.insert(TextFieldValue("Buy milk today", TextRange(8, 4)), "oat drink", true)
        assertEquals("Buy oat drink today", field.text); assertEquals(TextRange(13), field.selection)
        assertEquals("a\nb", DictationText.clean("\u0000 a\u0007\nb\u001b "))
        assertEquals(20_000, DictationText.clean("x".repeat(500_000)).length)
        assertEquals("open settings", DictationText.asSearch(" Open\n settings. ".lowercase()))
        assertEquals("", DictationText.asSearch("...!"))
    }

    @Test fun brokenLevelsStayInRange() {
        val session = listening()
        listOf(Float.NaN, Float.POSITIVE_INFINITY, -500f, 500f, 4f).forEach(session.listener::level)
        assertEquals(Dictation.BARS, dictation.levels.size); assertEquals(listOf(0f, 0f, 0f, 1f, .5f), dictation.levels.takeLast(5))
    }
}
