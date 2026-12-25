package dev.tinycast.android

import androidx.annotation.StringRes
import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class AppearanceMode(val id: String, @StringRes private val title: Int) {
    SYSTEM("system", R.string.settings_system), LIGHT("light", R.string.settings_light), DARK("dark", R.string.settings_dark);

    val label get() = tr(title)
    companion object {
        /** Droidcast was dark only before this setting, so an unset or unknown value stays dark. */
        fun of(id: Any?) = entries.firstOrNull { it.id == id } ?: DARK
    }
}

/** One choice for every window in the process. [PaletteTheme] reads it, so open screens follow a change. */
internal object Appearance {
    const val KEY = "appearance"
    var mode by mutableStateOf(AppearanceMode.DARK)
    var systemDark by mutableStateOf(true)
    val dark: Boolean get() = when (mode) {
        AppearanceMode.SYSTEM -> systemDark
        AppearanceMode.LIGHT -> false
        AppearanceMode.DARK -> true
    }

    private fun preferences(context: Context) = context.getSharedPreferences("palette", Context.MODE_PRIVATE)

    fun choose(context: Context, value: AppearanceMode) {
        mode = value
        PalettePreferences.write(preferences(context), KEY, value.id)
    }

    fun systemChanged(configuration: Configuration) {
        systemDark = configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    }

    /**
     * Call once in onCreate, before setContent. An activity that Android does not recreate when the system mode
     * changes also calls [systemChanged].
     * The themes only matter for what Android draws itself, such as the text selection toolbar.
     */
    fun follow(activity: ComponentActivity, darkTheme: Int, lightTheme: Int, edgeToEdge: Boolean = true) {
        mode = AppearanceMode.of(preferences(activity).all[KEY])
        InterfaceSize.current = InterfaceSize.of(preferences(activity).all[InterfaceSize.KEY])
        NumberStyle.load(preferences(activity))
        systemChanged(activity.resources.configuration)
        var ownsBars = edgeToEdge
        fun apply(dark: Boolean) {
            activity.setTheme(if (dark) darkTheme else lightTheme)
            if (!dark) ownsBars = true
            if (!ownsBars) return
            val clear = android.graphics.Color.TRANSPARENT
            val bars = if (dark) SystemBarStyle.dark(clear) else SystemBarStyle.light(clear, clear)
            activity.enableEdgeToEdge(bars, bars)
        }
        apply(dark)
        activity.lifecycleScope.launch { snapshotFlow { dark }.drop(1).collect(::apply) }
    }
}

/** The side of a Raycast `{ light, dark }` value that fits the appearance, or the only side it has. */
internal fun themedVariant(value: JSONObject): Any? =
    (if (Appearance.dark) listOf("dark", "light") else listOf("light", "dark"))
        .firstNotNullOfOrNull { side -> value.opt(side)?.takeIf { it != JSONObject.NULL } }

@Composable
internal fun AppearanceChoice() {
    val context = LocalContext.current
    SettingsChoice(tr(R.string.settings_color_mode), tr(R.string.settings_system_follows_your_devices_dark_theme), "settings-appearance",
        AppearanceMode.entries.map { it.id to it.label }, Appearance.mode.id) { Appearance.choose(context, AppearanceMode.of(it)) }
    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 16.dp))
    SettingsChoice(tr(R.string.settings_interface_size), tr(R.string.settings_resizes_the_palette_its_menus_and_dialogs),
        "settings-interface-size", InterfaceSize.entries.map { it.id to it.label }, InterfaceSize.current.id) {
        InterfaceSize.choose(context, InterfaceSize.of(it))
    }
    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 16.dp))
    LanguageChoice()
    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 16.dp))
    SettingsChoice(tr(R.string.settings_number_format), tr(R.string.settings_the_separators_the_calculator_reads_and_writes), "settings-number-format",
        listOf("system" to "${tr(R.string.settings_system)} · ${NumberStyle.system.localized(NumberStyle.EXAMPLE)}", "english" to "${AppLanguage.ENGLISH.label} · ${NumberStyle.EXAMPLE}"),
        if (NumberStyle.english) "english" else "system") { NumberStyle.choose(context, english = it == "english") }
}

@Composable
private fun LanguageChoice() {
    // Read again after a change, whether it was made here or in Android's settings.
    val chosen = remember(Languages.shown) { Languages.chosen }
    SettingsChoice(tr(R.string.settings_language), tr(R.string.settings_changes_droidcasts_own_text_extensions_and), "settings-language",
        listOf("" to tr(R.string.settings_system)) + AppLanguage.entries.map { it.tag to it.label }, chosen?.tag.orEmpty()) { Languages.choose(AppLanguage.of(it)) }
}

/** One choice from a few. [options] are id to label; each chip's tag is [tag] and its id. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SettingsChoice(title: String, detail: String, tag: String, options: List<Pair<String, String>>, chosen: String, choose: (String) -> Unit) {
    Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    Text(detail, fontSize = 11.sp, lineHeight = 16.sp,
        color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
    FlowRow(Modifier.fillMaxWidth().selectableGroup().testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (id, label) ->
            val selected = id == chosen
            val shape = RoundedCornerShape(8.dp)
            Row(Modifier.clip(shape).background(if (selected) PaletteTheme.selection else PaletteTheme.surface)
                .border(1.dp, if (selected) PaletteTheme.ink else PaletteTheme.outline, shape)
                .selectable(selected, role = Role.RadioButton) { choose(id) }
                .heightIn(min = 48.dp).padding(horizontal = 16.dp).testTag("$tag-$id"),
                verticalAlignment = Alignment.CenterVertically) {
                if (selected) Text("✓", fontSize = 12.sp, modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics {})
                Text(label, fontSize = 13.sp)
            }
        }
    }
}
