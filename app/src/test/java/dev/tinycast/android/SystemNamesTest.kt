package dev.tinycast.android

import org.junit.Assert.assertTrue
import org.junit.Test

/** A person looks for these words in Android's own settings, so each language uses the ones Android 16 shows. */
class SystemNamesTest {
    @Test fun allowRestrictedSettings() = listOf("settings_keyboard_service_steps", "launcher_if_the_switch_is_blocked_open_droidcast_app").forEach {
        check(it, "Eingeschränkte Einstellungen zulassen", "Permitir ajustes restringidos", "Autoriser les paramètres restreints", "制限付き設定を許可",
            "제한된 설정 허용", "Permitir configurações restritas", "Разрешить доступ к настройкам", "允许受限制的设置")
    }

    @Test fun apps() = listOf("settings_keyboard_service_steps", "settings_this_android_settings_page_is_unavailable").forEach {
        check(it, "→ Apps →", "→ Aplicaciones →", "→ Applications →", "→ アプリ →", "→ 앱 →", "→ Apps →", "→ Приложения →", "→ 应用 →")
    }

    @Test fun calendarPermission() = check("commands_open_android_settings_and_allow_calendar_for", "Kalender", "Calendario", "Agenda", "カレンダー", "캘린더", "Agenda", "Календар", "日历")

    private fun check(text: String, vararg names: String) = listOf("de", "es", "fr", "ja", "ko", "pt", "ru", "zh-Hans").zip(names).forEach { (tag, name) ->
        val shown = StringFiles.entries(tag).single { it.name == text }.forms.values.single()
        assertTrue("$tag: $text should name “$name”: $shown", shown.contains(name, ignoreCase = true))
    }
}
