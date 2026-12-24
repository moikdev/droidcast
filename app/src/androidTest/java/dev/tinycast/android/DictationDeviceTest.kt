package dev.tinycast.android

import android.Manifest
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.system.Os
import android.system.OsConstants
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import dev.tinycast.android.Dictation.Phase
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern
import org.junit.After
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters

/**
 * Words come from [ScriptedSpeechService], a fake in the test APK that is reached through Android's real
 * SpeechRecognizer. Only the two theRealRecognizer tests use the device's own recognizer, and neither uses a person's voice.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class DictationDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val context = instrumentation.targetContext
    private val store get() = compose.activity.store
    private val dictation get() = store.dictation
    private val spoken = "Book a table for two on friday"
    private val fake = SpeechService(ScriptedSpeechService.COMPONENT, "Scripted test speech (fake)")

    /** Android's engine, limited to the fake service. */
    private inner class FakeServiceEngine(private val real: AndroidSpeechEngine = AndroidSpeechEngine(context)) : SpeechEngine by real {
        override fun onDeviceAvailable() = false
        override fun service() = fake
        override fun listen(route: SpeechRoute, language: String, listener: SpeechListener): SpeechSession {
            assertEquals(SpeechRoute.SERVICE, route)
            return object : AndroidSpeechEngine(context) { override fun service() = fake }.listen(route, language, object : SpeechListener by listener {
                override fun failed(code: Int) { println("ScriptedSpeech failed with $code in ${dictation.phase}"); listener.failed(code) }
            })
        }
    }

    @Before fun reset() {
        // Android also asks this of whichever app hosts the recognizer.
        allowMicrophone(instrumentation.context.packageName)
        clean()
    }
    @After fun removeFixtures() = clean()
    private fun clean() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.store.reset()
            activity.store.dictation.run { close(); engine = FakeServiceEngine(); chooseLanguage(null); chooseCapitals(true); allowService(null) }
            (activity.store.notes + activity.store.clips).filter { it.body.startsWith("Book a") }.forEach { activity.store.delete(it.id) }
        }
        compose.waitForIdle()
    }
    companion object {
        private var constants = "null"
        private fun shell(command: String) = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).executeShellCommand(command).trim()

        /**
         * Android 16 refuses the microphone to the fake service once the test APK has been out of the foreground for
         * 5 seconds, which a busy machine easily exceeds. The app under test is always in front and not affected.
         */
        @BeforeClass @JvmStatic fun keepTheFakeServiceAllowed() {
            constants = shell("settings get global app_ops_constants")
            shell("settings put global app_ops_constants top_state_settle_time=1800000")
        }
        @AfterClass @JvmStatic fun restoreAndroid() {
            shell(if (constants == "null") "settings delete global app_ops_constants" else "settings put global app_ops_constants $constants")
        }
    }
    private fun allowMicrophone(app: String) {
        if (Build.VERSION.SDK_INT >= 28) instrumentation.uiAutomation.grantRuntimePermission(app, Manifest.permission.RECORD_AUDIO)
        else shell("pm grant $app ${Manifest.permission.RECORD_AUDIO}")
    }
    private fun microphoneAllowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    private fun open(language: String = ScriptedSpeechService.UNTIL_STOPPED, allow: Boolean = true) {
        compose.onNodeWithTag("search").performTextReplacement("Dictate")
        compose.onNodeWithTag("result-dictate").performClick()
        compose.waitForIdle()
        compose.runOnUiThread { dictation.chooseLanguage(language); if (allow) dictation.allowService(fake) }
        compose.waitForIdle()
    }
    private fun listen(language: String = ScriptedSpeechService.UNTIL_STOPPED) {
        allowMicrophone(context.packageName)
        if (store.dialog != "dictate") open(language)
        compose.onNodeWithTag("dictate-start").performClick()
    }
    private fun heard() = compose.waitUntil(8000) { dictation.partial.endsWith("friday") }
    private fun idle() = compose.waitUntil(12_000) { !dictation.busy }
    private fun copied() = compose.runOnUiThread<String> { compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).text.toString() }

    /** Saves the real screen for the documentation when run with `-e dictationCapture <prefix>`. */
    private fun capture(name: String) {
        val prefix = InstrumentationRegistry.getArguments().getString("dictationCapture") ?: return
        compose.waitForIdle(); Thread.sleep(500)
        device.takeScreenshot(File(context.getExternalFilesDir("dictation"), "$prefix-$name.png"))
    }

    // Must run first and on a fresh install: revoking a permission kills the process under test.
    @Test fun aFirstStartAsksForTheMicrophoneAndARefusalExplainsItself() {
        assumeFalse("needs a fresh install", microphoneAllowed())
        val real = AndroidSpeechEngine(context)
        val useReal = real.onDeviceAvailable()
        open(allow = !useReal)
        if (useReal) {
            // Android 16 denies a cold non-privileged test RecognitionService under foreground-only RECORD_AUDIO;
            // use the device's real on-device recognizer here so the permission auto-start flow is tested unmocked.
            compose.runOnUiThread { dictation.engine = real; dictation.chooseLanguage(null); dictation.refresh() }
            compose.waitUntil(Dictation.CHECK_LIMIT + 2000) { !dictation.checking }
            assumeTrue("English is not on this device", dictation.route == SpeechRoute.DEVICE && dictation.language.second == DictationLanguages.Status.INSTALLED)
        }
        compose.onNodeWithText("The microphone is off.", substring = true).assertIsDisplayed()
        assertFalse(device.hasObject(By.pkg(Pattern.compile(".*permissioncontroller"))))
        fun answer(button: String) {
            compose.onNodeWithTag("dictate-start").performClick()
            val choice = By.res(Pattern.compile(".*:id/$button"))
            assertTrue(device.wait(Until.hasObject(choice), 8000))
            device.findObject(choice).click()
        }
        // Closing Android's question without an answer: Android will ask again, so app settings are not the only way.
        // Android 8's question can't be closed that way.
        if (Build.VERSION.SDK_INT >= 30) {
            compose.onNodeWithTag("dictate-start").performClick()
            assertTrue(device.wait(Until.hasObject(By.res(Pattern.compile(".*:id/permission_deny_button"))), 8000))
            device.pressBack()
            compose.waitUntil(8000) { dictation.notice != null }
            compose.onNodeWithTag("dictate-notice").assertTextContains("Press Start listening. If Android doesn't ask", substring = true)
            compose.onNodeWithTag("dictate-app-settings").assertExists()
        }
        answer("permission_deny_button")
        compose.waitUntil(8000) { dictation.notice?.text?.contains("asked again") == true }
        assertFalse(dictation.busy)
        compose.onNodeWithTag("dictate-notice").assertTextContains("Press Start listening to be asked again", substring = true)
        compose.onNodeWithTag("dictate-app-settings").assertDoesNotExist()
        answer(if (Build.VERSION.SDK_INT >= 29) "permission_allow_foreground_only_button" else "permission_allow_button")
        // Allowing it is part of the same request, so listening starts without another press.
        // The refusal's message stays until Android reports the new answer.
        compose.waitUntil(20_000) { dictation.phase == Phase.LISTENING || dictation.notice?.text?.contains("asked again") == false }
        assertNull(dictation.notice?.text, dictation.notice); assertEquals(Phase.LISTENING, dictation.phase)
    }

    @Test fun aServiceIsUsedOnlyAfterItIsChosenAndTheChoiceCanBeUndone() {
        open(allow = false)
        compose.onNodeWithTag("dictate-service").assertExists()
        compose.onNodeWithText("may send your speech over the internet", substring = true).assertExists()
        compose.onNodeWithTag("dictate-start").assertIsNotEnabled()
        compose.onNodeWithTag("dictate-service-on").performScrollTo().performClick()
        compose.waitForIdle()
        assertFalse(dictation.busy)
        compose.onNodeWithTag("dictate-start").assertIsEnabled()
        compose.onNodeWithTag("dictate-service-off").performScrollTo().performClick()
        compose.onNodeWithTag("dictate-start").assertIsNotEnabled()
    }

    @Test fun partialWordsAppearThenStopGivesTextToEditAndCopy() {
        listen()
        compose.waitUntil(8000) { dictation.phase == Phase.LISTENING && dictation.partial.isNotEmpty() }
        compose.onNodeWithTag("dictate-phase").assertTextEquals("Listening")
        compose.onNodeWithTag("dictate-partial").assertTextContains("Book", substring = true)
        heard()
        capture("fake-listening")
        compose.onNodeWithTag("dictate-stop").performClick()
        idle()
        compose.onNodeWithTag("dictate-text").assertTextContains(spoken).performTextReplacement("$spoken at seven")
        compose.onNodeWithTag("dictate-copy").performClick()
        compose.waitForIdle()
        assertEquals("$spoken at seven", copied())
        assertNull(store.dialog); assertEquals("", dictation.text.text)
    }

    @Test fun aPauseEndsTheRecordingAndDictateMoreJoinsTheSentence() {
        listen(ScriptedSpeechService.PAUSES); idle()
        assertEquals(spoken, dictation.text.text); assertNull(dictation.notice)
        listen(); idle()
        assertEquals("$spoken ${spoken.replaceFirstChar { it.lowercase() }}", dictation.text.text)
    }

    @Test fun cancelAndEscapeDiscardTheWordsAndNothingArrivesLater() {
        listen(); heard()
        compose.onNodeWithTag("dictate-cancel").performClick()
        // The fake sends a result 200 ms after it is cancelled.
        Thread.sleep(600); compose.waitForIdle()
        assertFalse(dictation.busy); assertEquals("", dictation.text.text); assertEquals("dictate", store.dialog)
        compose.onNodeWithTag("dictate-notice").assertTextContains("Cancelled", substring = true)
        listen(); heard()
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        idle(); Thread.sleep(600); compose.waitForIdle()
        assertEquals("", dictation.text.text); assertEquals("dictate", store.dialog)
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        compose.waitUntil(5000) { store.dialog == null }
    }

    @Test fun enterStartsAndStopsAndCtrlEnterCopies() {
        allowMicrophone(context.packageName)
        open()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        compose.waitUntil(8000) { dictation.phase == Phase.LISTENING }
        heard()
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        idle()
        assertEquals(spoken, dictation.text.text)
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER, KeyEvent.META_CTRL_ON)
        compose.waitUntil(5000) { store.dialog == null }
        assertEquals(spoken, copied())
    }

    @Test fun enterOnCancelCancels() {
        listen(); heard()
        repeat(8) {
            if (compose.onAllNodes(hasTestTag("dictate-cancel") and isFocused()).fetchSemanticsNodes().isEmpty()) { device.pressKeyCode(KeyEvent.KEYCODE_TAB); compose.waitForIdle() }
        }
        compose.onNodeWithTag("dictate-cancel").assertIsFocused()
        // A person holds a key for a moment. An instant press would hide what the key going down does.
        val down = android.os.SystemClock.uptimeMillis()
        fun enter(action: Int) = assertTrue(instrumentation.uiAutomation.injectInputEvent(KeyEvent(down, android.os.SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_ENTER, 0, 0,
            android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD), true))
        enter(KeyEvent.ACTION_DOWN)
        try { Thread.sleep(300); assertEquals("Holding the key does not stop and keep the words", Phase.LISTENING, dictation.phase) }
        finally { enter(KeyEvent.ACTION_UP) }
        idle(); Thread.sleep(600); compose.waitForIdle()
        assertEquals("", dictation.text.text)
        compose.onNodeWithTag("dictate-notice").assertTextContains("Cancelled", substring = true)
    }

    @Test fun rotationKeepsListeningButLeavingTheScreenStopsAndKeepsTheWords() {
        listen(); heard()
        try {
            // Android 8 refuses this for a see-through activity. Recreating it below is what rotation does.
            if (Build.VERSION.SDK_INT > 27) compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertEquals(Phase.LISTENING, dictation.phase)
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            assertFalse(dictation.busy)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            compose.onNodeWithTag("dictate-text").assertTextContains(spoken)
            compose.onNodeWithTag("dictate-notice").assertTextContains("you left this screen", substring = true)
        } finally {
            if (Build.VERSION.SDK_INT > 27) compose.activityRule.scenario.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        }
    }

    @Test fun replacingTheRouteStopsListening() {
        listen(); heard()
        compose.runOnUiThread { store.reset() }
        compose.waitForIdle()
        assertFalse(dictation.busy); assertEquals("", dictation.text.text)
    }

    @Test fun anotherAppTakingAudioFocusStopsAndSaysSo() {
        listen(); heard()
        val audio = context.getSystemService(AudioManager::class.java)
        val other = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setOnAudioFocusChangeListener { }.build()
        try {
            audio.requestAudioFocus(other)
            idle()
            assertEquals(spoken, dictation.text.text)
            compose.onNodeWithTag("dictate-notice").assertTextContains("another app started using audio", substring = true)
            capture("fake-interrupted")
        } finally { audio.abandonAudioFocusRequest(other) }
    }

    @Test fun recognizerErrorsAreExplained() {
        listen(ScriptedSpeechService.FAILS); idle()
        compose.onNodeWithTag("dictate-notice").assertTextContains("could not reach the network", substring = true)
        assertEquals(spoken, dictation.text.text)
        compose.runOnUiThread { dictation.close(); dictation.refresh() }
        compose.waitForIdle()
        compose.runOnUiThread { dictation.chooseLanguage(ScriptedSpeechService.HEARS_NOTHING) }
        compose.waitForIdle()
        listen(); idle()
        compose.onNodeWithTag("dictate-notice").assertTextContains("No speech was heard", substring = true)
    }

    @Test fun savedNotesClipsAndSearchReceiveTheText() {
        listen(ScriptedSpeechService.PAUSES); idle()
        compose.onNodeWithTag("dictate-note").performScrollTo().performClick(); compose.waitForIdle()
        assertEquals(spoken, store.notes.first().body); assertNull(store.dialog)
        listen(ScriptedSpeechService.PAUSES); idle()
        compose.onNodeWithTag("dictate-clip").performScrollTo().performClick(); compose.waitForIdle()
        assertEquals(spoken, store.clips.first().body)
        listen(ScriptedSpeechService.PAUSES); idle()
        compose.runOnUiThread { dictation.text = androidx.compose.ui.text.input.TextFieldValue("Calculator.") }
        compose.onNodeWithTag("dictate-search").performScrollTo().performClick(); compose.waitForIdle()
        assertEquals("Calculator", store.query); assertEquals("calculator", store.results().first().id)
        compose.onNodeWithTag("search").assertTextContains("Calculator")
    }

    @Test fun choicesStayOutOfBackups() {
        open()
        val encoded = BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet())
        assertFalse(encoded.contains(ScriptedSpeechService.COMPONENT))
        assertEquals(ScriptedSpeechService.COMPONENT, context.getSharedPreferences("dictation", Context.MODE_PRIVATE).getString("service", null))
        assertFalse(context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toString().contains(ScriptedSpeechService.COMPONENT))
    }

    @Test fun withoutAnyRecognizerTheScreenSaysSo() {
        open(allow = false)
        compose.runOnUiThread {
            dictation.engine = object : SpeechEngine by FakeServiceEngine() { override fun service(): SpeechService? = null }
            dictation.refresh()
        }
        compose.onNodeWithTag("dictate-unavailable").assertIsDisplayed()
        compose.onNodeWithTag("dictate-start").assertIsNotEnabled()
        capture("fake-unavailable")
    }

    /** The other speech service installed on this device, as if there were no on-device recognizer. */
    @Test fun theRealServiceIsNamedAndEndsWithAnExplanation() {
        val real = object : AndroidSpeechEngine(context) { override fun onDeviceAvailable() = false }
        val service = real.service()
        assumeTrue("no other speech service", service != null && service.id != ScriptedSpeechService.COMPONENT)
        open(allow = false)
        compose.runOnUiThread { dictation.engine = real; dictation.refresh() }
        compose.onNodeWithText("Use ${service!!.label}").assertExists()
        capture("real-service-choice")
        compose.onNodeWithTag("dictate-service-on").performScrollTo().performClick()
        listen()
        compose.waitUntil(60_000) { !dictation.busy }
        assertNotNull(dictation.notice)
        capture("real-service-error")
    }

    private fun openReal(engine: SpeechEngine = AndroidSpeechEngine(context)) {
        assumeTrue(Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context))
        open(allow = false)
        compose.runOnUiThread { dictation.engine = engine; dictation.refresh() }
        compose.waitUntil(Dictation.CHECK_LIMIT + 2000) { !dictation.checking }
        assertEquals(SpeechRoute.DEVICE, dictation.route)
        assumeTrue("English is not on this device", dictation.language.second == DictationLanguages.Status.INSTALLED)
        allowMicrophone(context.packageName)
    }

    /** The device's own recognizer with an emulator's silent microphone. */
    @Test fun theRealRecognizerHearingSilenceEndsByItselfAndSaysSo() {
        openReal()
        compose.onNodeWithTag("dictate-start").performClick()
        compose.waitUntil(8000) { dictation.phase == Phase.LISTENING }
        compose.waitUntil(60_000) { !dictation.busy }
        compose.onNodeWithTag("dictate-notice").assertTextContains("No speech was heard", substring = true)
    }

    /** The device's own recognizer on synthesized speech, handed over as audio data instead of through a microphone. */
    @Test fun theRealRecognizerTurnsSynthesizedSpeechIntoText() {
        assumeTrue(Build.VERSION.SDK_INT >= 33)
        val audio = File(context.cacheDir, "dictation-test.wav")
        try {
            synthesize("Book a table for two on Friday.", audio)
            openReal(object : AndroidSpeechEngine(context) {
                override fun request(language: String): Intent {
                    val format = MediaExtractor().run { setDataSource(audio.path); getTrackFormat(0).also { release() } }
                    val source = ParcelFileDescriptor.open(audio, ParcelFileDescriptor.MODE_READ_ONLY)
                    Os.lseek(source.fileDescriptor, 44, OsConstants.SEEK_SET)
                    return super.request(language).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, source)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1).putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, format.getInteger(MediaFormat.KEY_SAMPLE_RATE))
                }
            })
            compose.onNodeWithTag("dictate-start").performClick()
            compose.waitUntil(30_000) { dictation.text.text.isNotEmpty() || dictation.notice != null }
            assertEquals("book a table for two on friday", dictation.text.text.lowercase().trimEnd('.'))
            assertNull(dictation.notice)
            capture("real-synthesized-result")
        } finally { audio.delete() }
    }

    private fun synthesize(words: String, target: File) {
        val ready = CountDownLatch(1); val done = CountDownLatch(1)
        var state = TextToSpeech.ERROR
        val voice = TextToSpeech(context) { state = it; ready.countDown() }
        try {
            assumeTrue("no text-to-speech voice", ready.await(20, TimeUnit.SECONDS) && state == TextToSpeech.SUCCESS && voice.setLanguage(Locale.US) >= TextToSpeech.LANG_AVAILABLE)
            voice.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(id: String?) = Unit
                override fun onDone(id: String?) = done.countDown()
                @Deprecated("Required by the base class") override fun onError(id: String?) = done.countDown()
            })
            voice.synthesizeToFile(words, Bundle(), target, "words")
            assumeTrue("no synthesized audio", done.await(60, TimeUnit.SECONDS) && target.length() > 1000)
        } finally { voice.shutdown() }
    }
}
