package dev.tinycast.android

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.ModelDownloadListener
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi

/** DEVICE never leaves the phone. SERVICE is another app that may send speech to its own servers. */
internal enum class SpeechRoute { DEVICE, SERVICE }

internal data class SpeechService(val id: String, val label: String)

/** Language tags the on-device recognizer reports. */
internal data class SpeechLanguages(val installed: List<String>, val pending: List<String>, val downloadable: List<String>) {
    val all get() = (installed + pending + downloadable).distinct()
}

internal sealed interface ModelDownload {
    class Progress(val percent: Int) : ModelDownload
    /** Android took the request but reports nothing more about it. */
    data object Requested : ModelDownload
    data object Done : ModelDownload
    data object Failed : ModelDownload
}

internal interface SpeechListener {
    fun ready()
    fun level(decibels: Float)
    fun partial(text: String)
    /** The microphone is off; the final words may still be on their way. */
    fun ended()
    fun result(text: String)
    /** One of [SpeechRecognizer]'s ERROR_ codes. */
    fun failed(code: Int)
}

internal interface SpeechSession {
    fun stop()
    /** Turns the microphone off and releases the recognizer. Nothing is reported afterwards. */
    fun close()
}

/** Everything dictation needs from Android. Called, and answers, on the main thread. */
internal interface SpeechEngine {
    fun onDeviceAvailable(): Boolean
    fun service(): SpeechService?
    /** Null when the recognizer cannot say. */
    fun languages(result: (SpeechLanguages?) -> Unit)
    fun download(language: String, update: (ModelDownload) -> Unit)
    fun listen(route: SpeechRoute, language: String, listener: SpeechListener): SpeechSession
    /** Pauses other audio. Returns how to give it back, or null when Android refuses, as during a call. */
    fun holdAudio(lost: () -> Unit): (() -> Unit)?
    /** A call is ringing or in progress. */
    fun inCall(): Boolean
}

internal open class AndroidSpeechEngine(private val context: Context) : SpeechEngine {
    private val handler = Handler(Looper.getMainLooper())

    override fun onDeviceAvailable() = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

    override fun service(): SpeechService? {
        val packages = context.packageManager
        val installed = packages.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .mapNotNull { it.serviceInfo }.filter { it.exported && it.packageName != context.packageName }
        val chosen = runCatching { Settings.Secure.getString(context.contentResolver, "voice_recognition_service") }.getOrNull()
        val info = installed.firstOrNull { ComponentName(it.packageName, it.name) == chosen?.let(ComponentName::unflattenFromString) }
            ?: installed.firstOrNull() ?: return null
        return SpeechService(ComponentName(info.packageName, info.name).flattenToString(), info.loadLabel(packages).toString())
    }

    override fun languages(result: (SpeechLanguages?) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) return result(null)
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() ?: return result(null)
        recognizer.checkRecognitionSupport(request(DictationLanguages.device()), context.mainExecutor, object : RecognitionSupportCallback {
            override fun onSupportResult(support: RecognitionSupport) {
                recognizer.destroy()
                result(SpeechLanguages(support.installedOnDeviceLanguages, support.pendingOnDeviceLanguages, support.supportedOnDeviceLanguages))
            }
            override fun onError(error: Int) { recognizer.destroy(); result(null) }
        })
    }

    override fun download(language: String, update: (ModelDownload) -> Unit) {
        if (Build.VERSION.SDK_INT < 33) return update(ModelDownload.Failed)
        val recognizer = runCatching { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) }.getOrNull() ?: return update(ModelDownload.Failed)
        if (Build.VERSION.SDK_INT >= 34) recognizer.triggerModelDownload(request(language), context.mainExecutor, downloadListener(recognizer, update))
        else {
            recognizer.triggerModelDownload(request(language))
            // The request is queued until the service connects, so it must outlive this call.
            handler.postDelayed(recognizer::destroy, 10_000)
            update(ModelDownload.Requested)
        }
    }

    @RequiresApi(34)
    private fun downloadListener(recognizer: SpeechRecognizer, update: (ModelDownload) -> Unit) = object : ModelDownloadListener {
        override fun onProgress(completedPercent: Int) = update(ModelDownload.Progress(completedPercent.coerceIn(0, 100)))
        override fun onSuccess() { recognizer.destroy(); update(ModelDownload.Done) }
        override fun onScheduled() { recognizer.destroy(); update(ModelDownload.Requested) }
        override fun onError(error: Int) { recognizer.destroy(); update(ModelDownload.Failed) }
    }

    override fun listen(route: SpeechRoute, language: String, listener: SpeechListener): SpeechSession {
        val recognizer = runCatching {
            if (route == SpeechRoute.SERVICE) SpeechRecognizer.createSpeechRecognizer(context, ComponentName.unflattenFromString(service()!!.id))
            else if (Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else null
        }.getOrNull()
        val session = Session(recognizer, listener)
        if (recognizer == null) listener.failed(SpeechRecognizer.ERROR_CLIENT)
        else {
            recognizer.setRecognitionListener(session)
            recognizer.startListening(request(language).putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true))
        }
        return session
    }

    protected open fun request(language: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
        .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        .apply { if (Build.VERSION.SDK_INT >= 33) putExtra(RecognizerIntent.EXTRA_ENABLE_FORMATTING, RecognizerIntent.FORMATTING_OPTIMIZE_QUALITY) }

    private class Session(private val recognizer: SpeechRecognizer?, private val listener: SpeechListener) : SpeechSession, RecognitionListener {
        private var closed = false
        override fun stop() { if (!closed) recognizer?.stopListening() }
        override fun close() { if (!closed) { closed = true; recognizer?.cancel(); recognizer?.destroy() } }

        private fun words(results: Bundle?) = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
        override fun onReadyForSpeech(params: Bundle?) { if (!closed) listener.ready() }
        override fun onRmsChanged(rmsdB: Float) { if (!closed) listener.level(rmsdB) }
        override fun onPartialResults(partialResults: Bundle?) { if (!closed) listener.partial(words(partialResults)) }
        override fun onEndOfSpeech() { if (!closed) listener.ended() }
        override fun onResults(results: Bundle?) { if (!closed) listener.result(words(results)) }
        override fun onError(error: Int) { if (!closed) listener.failed(error) }
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    override fun holdAudio(lost: () -> Unit): (() -> Unit)? {
        val audio = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setOnAudioFocusChangeListener({ if (it < 0) lost() }, handler).build()
        if (audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return null
        return { audio.abandonAudioFocusRequest(request) }
    }

    override fun inCall() = context.getSystemService(AudioManager::class.java).mode != AudioManager.MODE_NORMAL
}
