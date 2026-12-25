package dev.tinycast.android

import android.content.SharedPreferences
import android.speech.SpeechRecognizer
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import java.util.Locale

/** Kept out of the "palette" preferences, so a backup can neither carry nor grant any of it. */
internal interface DictationSettings {
    /** Null follows the device language. */
    var language: String?
    /** The service the user agreed to send speech to. A different one needs a new choice. */
    var service: String?
    var adaptCapitals: Boolean
}

internal class DictationPreferences(private val prefs: SharedPreferences) : DictationSettings {
    override var language by text("language")
    override var service by text("service")
    override var adaptCapitals: Boolean
        get() = prefs.getBoolean("adaptCapitals", true)
        set(value) = prefs.edit().putBoolean("adaptCapitals", value).apply()

    private fun text(key: String) = object : kotlin.properties.ReadWriteProperty<Any, String?> {
        override fun getValue(thisRef: Any, property: kotlin.reflect.KProperty<*>) = prefs.getString(key, null)
        override fun setValue(thisRef: Any, property: kotlin.reflect.KProperty<*>, value: String?) = prefs.edit().putString(key, value).apply()
    }
}

internal object DictationText {
    private const val MAX_WORDS = 20_000

    fun clean(raw: String) = raw.take(MAX_WORDS).filter { it == '\n' || it == '\t' || !it.isISOControl() }.trim()

    /** Ported from Tinycast's DictationTextFormatter: spaces and the first letter follow the text around the caret. */
    fun fit(words: String, before: String, after: String, adaptCapitals: Boolean): String {
        var text = words
        if (text.isEmpty()) return text
        if (adaptCapitals && text.first().isLetter()) {
            val tail = before.takeLastWhile(Char::isWhitespace)
            val last = before.dropLast(tail.length).lastOrNull()
            if (last == null || '\n' in tail || last in ".!?") text = text.first().uppercase() + text.drop(1)
            // Unlike upstream, "I" and acronyms keep their capitals mid-sentence.
            else if (!Regex("""I\b.*""", RegexOption.DOT_MATCHES_ALL).matches(text) && text.getOrNull(1)?.isUpperCase() != true)
                text = text.first().lowercase() + text.drop(1)
        }
        if (before.isNotEmpty() && !before.last().isWhitespace() && before.last() !in "([{/\"'‘’“—-" && text.first() !in ".,!?;:)]}/\"'”") text = " $text"
        if (after.isNotEmpty() && !after.first().isWhitespace() && !text.last().isWhitespace() && after.first() !in ".,!?;:)]}/\"'”") text += " "
        return text
    }

    fun insert(field: TextFieldValue, words: String, adaptCapitals: Boolean): TextFieldValue {
        val before = field.text.take(field.selection.min)
        val after = field.text.drop(field.selection.max)
        val fitted = fit(words, before, after, adaptCapitals)
        return TextFieldValue(before + fitted + after, TextRange(before.length + fitted.length))
    }

    /** Recognizers end a phrase with punctuation, which would stop a search from matching. */
    fun asSearch(text: String) = text.trim().replace(Regex("\\s+"), " ").trimEnd('.', '!', '?', ',', '。', '！', '？', '、', ' ')
}

internal object DictationLanguages {
    /** Offered when the recognizer can't list its own: the languages Tinycast's models name. */
    val common = listOf("ar-SA", "yue-Hant-HK", "zh-CN", "zh-TW", "cs-CZ", "da-DK", "nl-NL", "en-US", "en-GB", "en-AU", "en-IN", "fil-PH", "fi-FI",
        "fr-FR", "fr-CA", "de-DE", "el-GR", "hi-IN", "hu-HU", "id-ID", "it-IT", "ja-JP", "ko-KR", "mk-MK", "ms-MY", "fa-IR", "pl-PL", "pt-BR", "pt-PT",
        "ro-RO", "ru-RU", "es-ES", "es-MX", "sv-SE", "th-TH", "tr-TR", "vi-VN")

    enum class Status { INSTALLED, PENDING, DOWNLOADABLE, UNSUPPORTED, UNKNOWN }

    fun device(): String = Languages.device.first().stripExtensions().toLanguageTag()

    private fun family(tag: String) = Locale.forLanguageTag(tag.replace('_', '-')).language.let { if (it == "cmn") "zh" else it }
    private fun same(a: String, b: String) = a.replace('_', '-').equals(b.replace('_', '-'), true)

    /** The recognizer's own tag for [wanted]: that exact language first, then another region of it. */
    fun find(wanted: String, languages: SpeechLanguages?): Pair<String, Status> {
        if (languages == null || languages.all.isEmpty()) return wanted to Status.UNKNOWN
        val groups = listOf(languages.installed to Status.INSTALLED, languages.pending to Status.PENDING, languages.downloadable to Status.DOWNLOADABLE)
        for (match in listOf<(String) -> Boolean>({ same(it, wanted) }, { family(it) == family(wanted) }))
            for ((tags, status) in groups) tags.firstOrNull(match)?.let { return it to status }
        return wanted to Status.UNSUPPORTED
    }

    fun name(tag: String, locale: Locale = Languages.locale): String =
        Locale.forLanguageTag(tag.replace('_', '-')).getDisplayName(locale).replaceFirstChar { it.titlecase(locale) }.ifBlank { tag }
}

/**
 * One dictation screen. It lives with the palette's store, so rotation keeps the text and the session.
 * Only [start] opens the microphone, and each way out closes it before anything else happens.
 */
internal class Dictation(@get:VisibleForTesting var engine: SpeechEngine, private val settings: DictationSettings, private val after: (Long, () -> Unit) -> (() -> Unit)) {
    enum class Phase { IDLE, STARTING, LISTENING, FINISHING }
    class Notice(val text: String, val problem: Boolean = true, val opensSettings: Boolean = false)

    var phase by mutableStateOf(Phase.IDLE); private set
    var text by mutableStateOf(TextFieldValue())
    var partial by mutableStateOf(""); private set
    var levels by mutableStateOf(List(BARS) { 0f }); private set
    var notice by mutableStateOf<Notice?>(null)

    var onDevice by mutableStateOf(false); private set
    var service by mutableStateOf<SpeechService?>(null); private set
    private var allowedService by mutableStateOf(settings.service)
    var adaptCapitals by mutableStateOf(settings.adaptCapitals); private set
    var chosenLanguage by mutableStateOf(settings.language); private set
    var languages by mutableStateOf<SpeechLanguages?>(null); private set
    var checking by mutableStateOf(false); private set
    /** Percent, or -1 before the first report. Null when nothing is downloading. */
    var downloading by mutableStateOf<Int?>(null); private set
    /** Runs the screen's Start action, including its permission question. Set only while the screen is shown. */
    var requestStart: (() -> Unit)? = null
    /** Microphone access was just granted, but Android allows recording only once the window is in front again. Leaving first drops the start. */
    var startWhenFocused by mutableStateOf(false)

    val busy get() = phase != Phase.IDLE
    val route: SpeechRoute? get() = when {
        service != null && service?.id == allowedService -> SpeechRoute.SERVICE
        onDevice -> SpeechRoute.DEVICE
        else -> null
    }
    val language: Pair<String, DictationLanguages.Status> get() = (chosenLanguage ?: DictationLanguages.device()).let {
        if (route == SpeechRoute.DEVICE) DictationLanguages.find(it, languages) else it to DictationLanguages.Status.UNKNOWN
    }
    val canStart get() = !busy && route != null && !(checking && languages == null) && downloading == null &&
        language.second in setOf(DictationLanguages.Status.INSTALLED, DictationLanguages.Status.UNKNOWN)
    val preview get() = DictationText.insert(text, DictationText.clean(partial), adaptCapitals)

    private var session: Session? = null
    private var visit = Any()
    private var check = Any()

    /** Reads what this device offers. It never touches the microphone. */
    fun refresh() {
        if (busy) return
        onDevice = engine.onDeviceAvailable()
        service = engine.service()
        if (route != SpeechRoute.DEVICE) { checking = false; return }
        val asked = Any().also { check = it }
        checking = true
        val giveUp = after(CHECK_LIMIT) { if (check === asked) checking = false }
        engine.languages {
            if (check !== asked) return@languages
            giveUp(); languages = it; checking = false
            if (language.second == DictationLanguages.Status.INSTALLED) downloading = null
        }
    }

    fun chooseLanguage(tag: String?) { settings.language = tag; chosenLanguage = tag; notice = null }
    fun chooseCapitals(adapt: Boolean) { settings.adaptCapitals = adapt; adaptCapitals = adapt }
    /** Remembers the choice; it does not start listening. Null goes back to asking. */
    fun allowService(allowed: SpeechService?) { if (busy) return; settings.service = allowed?.id; allowedService = allowed?.id; notice = null; refresh() }

    fun download() {
        val (tag, status) = language
        if (busy || downloading != null || status != DictationLanguages.Status.DOWNLOADABLE) return
        val asked = visit
        downloading = -1; notice = null
        fun later() { downloading = null; notice = Notice("The speech service hasn't reported a finished download. If you accepted it, come back later. The language is ready when Start listening is available.", problem = false) }
        // Google's recognizer first shows its own question, and may never report anything.
        fun expectReport() = after(DOWNLOAD_LIMIT) { if (visit === asked && downloading != null) later() }
        var quiet = expectReport()
        engine.download(tag) { update ->
            quiet()
            if (visit !== asked) return@download
            when (update) {
                is ModelDownload.Progress -> { downloading = update.percent; quiet = expectReport() }
                ModelDownload.Requested -> later()
                ModelDownload.Done -> { downloading = null; refresh() }
                ModelDownload.Failed -> { downloading = null; notice = Notice("The language was not downloaded. If you didn't cancel it, check your connection and storage, then try again.") }
            }
        }
    }

    fun start() {
        val using = route
        if (!canStart || using == null) return
        notice = null
        val opened = Session(using, language.first)
        session = opened
        val release = engine.holdAudio { if (session === opened) opened.audioLost() }
        if (release == null) {
            session = null
            notice = Notice("Another app is using audio, such as a call. Try again when it ends.")
            return
        }
        opened.release = release
        phase = Phase.STARTING
        opened.connect()
    }

    /** Stops the microphone and keeps the words. */
    fun stop(reason: String? = null) { session?.finish(reason) }

    /** Stops the microphone and drops what was said since it started. */
    fun cancel() { if (busy) { end(); notice = Notice("Cancelled. What you just said was discarded.", problem = false) } }

    /** The screen is no longer in front. The words heard so far stay for when it returns. */
    fun leave() { startWhenFocused = false; session?.finishWith("Stopped because you left this screen.") }

    fun close() { end(); startWhenFocused = false; visit = Any(); check = Any(); text = TextFieldValue(); notice = null; downloading = null; checking = false }

    private fun end() {
        val ended = session ?: return
        // Cleared first: a late callback from this session must find it gone.
        session = null
        ended.cancelWait()
        ended.speech?.close()
        ended.release()
        phase = Phase.IDLE; partial = ""; levels = List(BARS) { 0f }
    }

    private inner class Session(private val route: SpeechRoute, private val language: String) : SpeechListener {
        var speech: SpeechSession? = null
        private var retried = false
        var release: () -> Unit = {}
        var cancelWait: () -> Unit = {}
        private var reason: String? = null
        private var lostEarly = false
        private val live get() = session === this

        fun wait(limit: Long, late: () -> Unit) { cancelWait(); cancelWait = after(limit) { if (live) late() } }

        fun connect() {
            // Apps can be removed, updated or made the default at any time. Speech goes only to the service the user chose.
            if (route == SpeechRoute.SERVICE && engine.service()?.id != allowedService) {
                finishWith("The speech service on this device changed. Nothing was recorded. Check which one is used, then start again.")
                return refresh()
            }
            wait(REPLY_LIMIT) { finishWith("The speech recognizer did not answer. Try again.") }
            val opened = engine.listen(route, language, this)
            // The engine may fail before it returns.
            if (live) speech = opened else opened.close()
        }

        fun finish(why: String?) {
            if (phase == Phase.FINISHING) return
            if (speech == null) return finishWith(why)
            reason = why
            awaitWords()
            speech?.stop()
        }

        private fun awaitWords() { phase = Phase.FINISHING; wait(REPLY_LIMIT) { finishWith(reason) } }

        /** Ends now, keeping the words shown so far. */
        fun finishWith(message: String?, words: String = partial) {
            end()
            val heard = DictationText.clean(words)
            if (heard.isNotEmpty()) text = DictationText.insert(text, heard, adaptCapitals)
            notice = (message ?: NOTHING_HEARD.takeIf { heard.isEmpty() })?.let { Notice(it) }
        }

        fun audioLost() {
            // Some recognizers take audio focus themselves while they start, so then only a call counts.
            if (phase == Phase.LISTENING) finish(AUDIO_LOST) else lostEarly = true
        }

        private fun listening() {
            if (phase != Phase.STARTING) return
            phase = Phase.LISTENING
            wait(LENGTH_LIMIT) { finish("Stopped after 5 minutes. Press Dictate more to go on.") }
            // Asked only now: Android takes the focus before it reports the call.
            if (lostEarly && engine.inCall()) finish(AUDIO_LOST)
        }

        override fun ready() { if (live) listening() }
        override fun level(decibels: Float) {
            if (live && phase == Phase.LISTENING) levels = levels.drop(1) + if (decibels.isFinite()) ((decibels + 2) / 12).coerceIn(0f, 1f) else 0f
        }
        override fun partial(text: String) { if (live && text.isNotBlank()) { partial = text; listening() } }
        override fun ended() { if (live && phase != Phase.FINISHING) awaitWords() }
        override fun result(text: String) { if (live) finishWith(reason, text.ifBlank { partial }) }
        override fun failed(code: Int) {
            if (!live) return
            // A recognizer still closing the last recording, or whose app has only just started, can refuse once.
            if (phase == Phase.STARTING && !retried && code in listOf(SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)) {
                retried = true
                speech?.close(); speech = null
                return wait(RETRY_DELAY, ::connect)
            }
            val quiet = code == SpeechRecognizer.ERROR_NO_MATCH || code == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
            finishWith(reason ?: if (quiet) null else errorMessage(code))
        }
    }

    companion object {
        const val BARS = 21
        const val LENGTH_LIMIT = 300_000L
        const val REPLY_LIMIT = 10_000L
        const val RETRY_DELAY = 700L
        const val CHECK_LIMIT = 5_000L
        const val DOWNLOAD_LIMIT = 30_000L
        private const val AUDIO_LOST = "Stopped because another app started using audio."
        const val NOTHING_HEARD = "No speech was heard. If you did speak, check that the microphone isn't turned off in Quick Settings."

        fun errorMessage(code: Int): String = when (code) {
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "The speech service could not reach the network. Check your connection and try again."
            SpeechRecognizer.ERROR_AUDIO -> "The microphone could not record. Another app may be using it."
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "The speech recognizer was refused the microphone. Check that Droidcast and the speech service are both allowed to use it."
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "The speech recognizer is busy. Wait a moment, then try again."
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "The speech recognizer doesn't support this language. Choose another one."
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "This language isn't downloaded on this device yet. Choose another one, or download it in your speech service's settings."
            else -> "The speech recognizer stopped with an error (code $code). Try again."
        }
    }
}
