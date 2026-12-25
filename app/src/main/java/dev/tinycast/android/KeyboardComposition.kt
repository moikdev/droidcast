package dev.tinycast.android

import android.os.Build
import android.os.LocaleList
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.compose.ui.text.input.TextFieldValue
import java.util.Locale

private val convertedScripts = setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
    Character.UnicodeScript.KATAKANA, Character.UnicodeScript.BOPOMOFO, Character.UnicodeScript.HANGUL)
private val convertedLanguages = setOf("zh", "yue", "ja", "ko")

/** Whether arrows, Enter and Escape still belong to the input method that is turning [composing] into other text. */
internal fun convertsText(composing: String, inputLanguage: String): Boolean =
    inputLanguage in convertedLanguages || composing.codePoints().anyMatch { Character.UnicodeScript.of(it) in convertedScripts }

/** Keyboards name their language in [tag], or only in the older [locale] form such as "zh_CN", or not at all. */
internal fun inputLanguage(tag: String?, locale: String?, device: Locale): String {
    val named = tag.orEmpty().ifEmpty { locale.orEmpty().replace('_', '-') }
    return if (named.isEmpty()) device.language else Locale.forLanguageTag(named).language
}

private fun View.inputLanguage(): String {
    val subtype = context.getSystemService(InputMethodManager::class.java).currentInputMethodSubtype
    @Suppress("DEPRECATION") return inputLanguage(subtype?.languageTag, subtype?.locale, LocaleList.getDefault()[0])
}

/**
 * Whether the keyboard owns the next command. Android 8's stock keyboard keeps every typed word
 * composing so it can still correct it, so there a composition alone does not mean a conversion.
 */
internal fun TextFieldValue.isConverting(view: View): Boolean {
    val range = composition ?: return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return true
    return convertsText(text.substring(range.min, range.max), view.inputLanguage())
}

/** Android 8's stock keyboard uses up the Escape press to hide itself, so the palette has to take it first. */
internal fun TextFieldValue.takesEscapeFromKeyboard(event: KeyEvent, view: View): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.R && event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
        event.action == KeyEvent.ACTION_DOWN && event.asChord().modifiers == 0 &&
        !convertsText(composition?.let { text.substring(it.min, it.max) }.orEmpty(), view.inputLanguage())
