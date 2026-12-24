package dev.tinycast.android

import android.app.Application
import android.app.LocaleManager
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.icu.text.RelativeDateTimeFormatter
import android.icu.text.RelativeDateTimeFormatter.RelativeUnit
import android.os.Build
import android.os.LocaleList
import androidx.activity.ComponentActivity
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.Collator
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The text of [id] in the language Droidcast shows, with [values] in its places. It works anywhere, and a composable
 * that calls it follows a change of language. So call it when the text is needed and never keep the result in a
 * top-level value, an object or an enum constant. docs/LOCALIZATION.md has the rules.
 */
internal fun tr(@StringRes id: Int, vararg values: Any?): String = Languages.shown.text(id).filled(values)

/** The form of [id] for [count]. The count is value 1 in the text and [values] follow it. */
internal fun trCount(@PluralsRes id: Int, count: Int, vararg values: Any?): String =
    Languages.shown.count(id, count).filled(arrayOf(count, *values))

internal fun String.filled(values: Array<out Any?>) = if (values.isEmpty()) this else String.format(Locale.ROOT, this, *values)

/** Where [tr] reads. Unit tests on the build machine have no Android resources and use their own. */
internal interface Words {
    fun text(id: Int): String
    fun count(id: Int, count: Int): String
}

private class ResourceWords(private val resources: Resources) : Words {
    // The list of commands is built again on every key press.
    private val texts = ConcurrentHashMap<Int, String>()
    override fun text(id: Int) = texts.getOrPut(id) { resources.getString(id) }
    override fun count(id: Int, count: Int) = resources.getQuantityText(id, count).toString()
}

/** The languages Tinycast ships. Each one names itself, so someone who picked the wrong one can find their own again. */
internal enum class AppLanguage(val tag: String, val label: String) {
    ENGLISH("en", "English"), GERMAN("de", "Deutsch"), SPANISH("es", "Español"), FRENCH("fr", "Français"),
    JAPANESE("ja", "日本語"), KOREAN("ko", "한국어"), PORTUGUESE("pt", "Português"), RUSSIAN("ru", "Русский"),
    CHINESE("zh-Hans", "简体中文");

    val locale: Locale get() = Locale.forLanguageTag(tag)
    companion object {
        /** Null means "follow the system". Reads a regional tag such as `de-AT` too. */
        fun of(tag: String?): AppLanguage? = tag?.takeIf(String::isNotEmpty)?.let(Locale::forLanguageTag)?.let { asked ->
            entries.firstOrNull { it.locale.language == asked.language && (asked.script.isEmpty() || it.locale.script.isEmpty() || it.locale.script == asked.script) }
        }
    }
}

/**
 * One language for the whole process. Android 13 and later store the choice and show it in Android's own settings.
 * Older versions keep it in the "palette" preferences. Nothing here changes the device's own language.
 */
internal object Languages {
    private const val KEY = "language"
    private lateinit var app: Application
    @Volatile private var showing: Pair<AppLanguage?, LocaleList>? = null
    private var words by mutableStateOf<Words?>(null)
    val shown: Words get() = checkNotNull(words) { "Tests that need Droidcast's text use the EnglishText rule" }

    /** The English words while another language is shown, otherwise null. */
    private var english: Words? = null
    /** Droidcast's own command names stay findable in English. Empty while English is shown. */
    fun englishName(@StringRes id: Int): String = english?.text(id).orEmpty()
    /** For a reader that is not a person, such as a model. */
    val inEnglish: Words get() = english ?: shown

    /** The device's own languages, best first. What people type and how their region writes dates follow these, not the choice here. */
    var device by mutableStateOf(listOf(Locale.getDefault())); private set

    /** For dates and names that Droidcast shows: its language, with the device's region if it has one for that language. */
    val locale: Locale get() {
        val language = AppLanguage.of(tr(R.string.language_tag))!!.locale
        return device.firstOrNull { it.language == language.language && it.script in setOf("", language.script) } ?: language
    }

    /** "2,000", as Droidcast's language writes it. */
    fun number(value: Int): String = "%,d".format(locale, value)

    /** Sorts names the way the shown language does: "Ö" beside "O", not after "Z". */
    fun byName(): Comparator<String> = Collator.getInstance(AppLanguage.of(tr(R.string.language_tag))!!.locale)
        .let { collator -> Comparator { a, b -> collator.compare(a, b) } }

    /** "5 minutes ago". For less than a minute, use a text of its own. */
    fun ago(millis: Long): String {
        val minutes = millis / 60_000
        val (count, unit) = when {
            minutes < 60 -> minutes to RelativeUnit.MINUTES
            minutes < 24 * 60 -> minutes / 60 to RelativeUnit.HOURS
            else -> minutes / (24 * 60) to RelativeUnit.DAYS
        }
        return RelativeDateTimeFormatter.getInstance(locale).format(count.toDouble(), RelativeDateTimeFormatter.Direction.LAST, unit)
    }

    /** The name the Home screen shows for an app. From Android 13 a language chosen here would otherwise change it too. Called for every app, so it must not ask Android for the choice. */
    fun appName(context: Context, activity: ActivityInfo, name: () -> CharSequence): String {
        val id = activity.labelRes.takeIf { it != 0 } ?: activity.applicationInfo.labelRes
        val own = if (Build.VERSION.SDK_INT < 33 || showing?.first == null || id == 0) null
            else runCatching { context.packageManager.getResourcesForApplication(activity.applicationInfo, only(LocaleList(*device.toTypedArray()))).getString(id) }.getOrNull()
        return own ?: name().toString()
    }

    fun start(application: Application) {
        app = application
        val stored = preferences().getString(KEY, null)
        // The device was updated to a version that keeps the choice itself.
        if (Build.VERSION.SDK_INT >= 33 && stored != null) { preferences().edit().remove(KEY).apply(); choose(AppLanguage.of(stored)) } else refresh()
    }

    /** Null follows the system. */
    val chosen: AppLanguage? get() = AppLanguage.of(if (Build.VERSION.SDK_INT < 33) preferences().getString(KEY, null)
        else app.getSystemService(LocaleManager::class.java).applicationLocales.let { if (it.isEmpty) null else it[0].toLanguageTag() })

    fun choose(language: AppLanguage?) {
        if (Build.VERSION.SDK_INT >= 33) app.getSystemService(LocaleManager::class.java).applicationLocales =
            language?.let { LocaleList(it.locale) } ?: LocaleList.getEmptyLocaleList()
        else preferences().edit().apply { if (language == null) remove(KEY) else putString(KEY, language.tag) }.apply()
        show(language)
    }

    /** Call when the device's configuration changed: its language, or the choice in Android's settings. */
    fun refresh() = show(chosen)

    private fun show(language: AppLanguage?) {
        val system = if (Build.VERSION.SDK_INT >= 33) app.getSystemService(LocaleManager::class.java).systemLocales
            else Resources.getSystem().configuration.locales
        val asked = language to system
        if (asked == showing) return
        showing = asked
        device = (0 until system.size()).map(system::get)
        val texts = ResourceWords(resources(language?.let { LocaleList(it.locale) } ?: system))
        english = if (texts.text(R.string.language_tag) == AppLanguage.ENGLISH.tag) null else ResourceWords(resources(LocaleList(AppLanguage.ENGLISH.locale)))
        words = texts
    }

    private fun preferences() = app.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private fun resources(locales: LocaleList) = app.createConfigurationContext(only(locales)).resources
    // A new Configuration asks for normal text size. Zero leaves the user's own.
    private fun only(locales: LocaleList) = Configuration().apply { fontScale = 0f; setLocales(locales) }

    /** Before Android 13, gives what Android itself draws in [activity] the chosen language, such as a date picker. */
    fun attach(activity: ComponentActivity) {
        // The device's languages follow the chosen one, as Android 13 does it.
        if (Build.VERSION.SDK_INT < 33) chosen?.let { activity.applyOverrideConfiguration(only(LocaleList(it.locale, *device.filter { own -> own != it.locale }.toTypedArray()))) }
    }

    @VisibleForTesting fun use(shown: Words?, english: Words? = null) { this.english = english; words = shown }
}

class DroidcastApplication : Application() {
    override fun onCreate() { super.onCreate(); Languages.start(this) }
    override fun onConfigurationChanged(newConfig: Configuration) { super.onConfigurationChanged(newConfig); Languages.refresh() }
}

/** Every window with Droidcast's own text extends this. */
abstract class LocalizedActivity : ComponentActivity() {
    override fun attachBaseContext(newBase: Context) { super.attachBaseContext(newBase); Languages.attach(this) }
}
