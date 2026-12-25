# Languages

Droidcast ships the languages Tinycast ships: English, German, Spanish, French, Japanese, Korean, Portuguese, Russian and Simplified Chinese. It follows the system, or the choice in **Settings > General > Language**. If the system uses none of these, Droidcast shows English.

Droidcast's own screens and messages are translated, including what it shows around an extension. [Still in English](#still-in-english) lists what stays in English, such as the text of an extension itself and what the calculator reads and answers.

## How it works

Text lives in ordinary Android string resources, and code reads it with one function:

```kotlin
Text(tr(R.string.done))
store.message = tr(R.string.commands_this_device_cant_open, name)
trCount(R.plurals.settings_commands, commands.size)
```

`tr` works everywhere: in a composable, in the store, in a service, on any thread. In a composable it also follows a change of language, so the screen redraws in place and keeps what was typed. [`Languages.kt`](../app/src/main/java/dev/tinycast/android/Languages.kt) holds all of it.

Why resources, and not a catalog keyed by the English text as in Tinycast:

- Android already picks the language, including the plural form and a fallback to English for each text. A catalog needs its own code for each of these.
- Lint, Android Studio and translation tools read resources. The names Android draws itself (the tile, the widgets, the share sheet) must be resources anyway.
- Android 13 lists the languages in its own App languages screen from the same tags.
- A text used in two meanings can have two translations. A catalog keyed by the text cannot do that. Tinycast's "Show" is both a verb and a heading.

What spoke for a catalog was a small change to the code on many open branches, and the use of Tinycast's translations. `scripts/localize.py` gives both: you write `tr("Copy $name")` around the English text, and the tool moves it to a resource and copies Tinycast's translation where the English is the same.

On Android 13 and later the system stores the choice, so Droidcast's setting and Android's always agree. On Android 8 to 12 it is stored with the other preferences. It is not part of a backup or of the settings file, because it belongs to the device.

## Convert a file

1. Pick a slice for the new text. Every slice has its own `strings_<slice>.xml`, so people who work on different slices do not touch the same files.
2. In the Kotlin files, put `tr(…)` around each text that people read:

   | English now | Mark it like this |
   | --- | --- |
   | `Text("Delete “$name”?")` | `Text(tr("Delete “$name”?"))` |
   | `"$n clip${if (n == 1) "" else "s"}"` | `trCount(n, "$n clip", "$n clips")` |
   | `enum class Kind(val label: String) { NOTE("Note") }` | `enum class Kind(@StringRes private val title: Int) { NOTE(R.string("Note")); val label get() = tr(title) }` |
   | `Command("new-note", "New note", "Write a note", icon = "note")` | `builtIn("new-note", R.string("New note"), R.string("Write a note"), icon = "note")` |

   | `throw AiFailure("Couldn't reach $host.")` | `throw AiFailure("Couldn't reach $host.")`, no change: the tool finds it |
   | a note that is stored or shown later: `note = "Stopped."` | `note = KeptText("Stopped.")`, `KeptText.count(n, "$n call", "$n calls")` |

   Inside `trCount`, use the same expression in the text as for the count. A second argument to `tr` chooses the name: `tr("Show", "show_heading")`.
3. Run `python3 scripts/localize.py extract <slice> <files>`. It writes the English resources and turns the marks into `tr(R.string.<slice>_…, …)`. Read the diff.
4. Run `python3 scripts/localize.py fill --tinycast <folder of a Tinycast checkout>`. Read what it filled in: the same English word can mean something else here.
5. Run `python3 scripts/localize.py todo <slice> > sheet.txt`, write the missing translations into the sheet, then run `python3 scripts/localize.py apply sheet.txt`. An entry looks like this, and `\n` stands for a new line:

   ```
   # clips_delete	Delete “%1$s”?
   de „%1$s“ löschen?
   fr Supprimer « %1$s » ?
   ```
6. Add `@get:Rule val english = EnglishText()` to each unit test that now fails with "use the EnglishText rule".
7. Run `./gradlew testDebugUnitTest lintDebug`, then look at the screens in German and Russian (the longest texts) at phone size with 200% text, and in Japanese. On Android 13 and later, `adb shell cmd locale set-app-locales dev.tinycast.android --locales de` switches the language, and `SettingsWordsDeviceTest` then finds words that are cut in two on the Settings pages. It does not suit Japanese and Chinese, where a line may end anywhere.

To change an English text later, edit `values/`, then change or delete the eight translations. `todo` lists the deleted ones. The check cannot know that a translation is out of date.

## What the check finds

`LocalizationTest` runs with the unit tests, so CI fails when

- a language lacks a text, has an empty one, or has one that English no longer has,
- a language lacks a plural form that it needs: `one` and `other` in German, also `many` in Spanish, French and Portuguese, `one`, `few`, `many` and `other` in Russian, only `other` in Japanese, Korean and Chinese,
- the values (`%1$s`) differ from the English text,
- a German text has no no-break space before `…`,
- code gives a text too many or too few values,
- code keeps the result of `tr` in a top-level value, an object or an enum constant,
- Android's list of languages differs from `AppLanguage`.

It also finds English text that code passes straight to the screen or to a screen reader, such as `Text("Open")` or `contentDescription = "Close"`, in files that are not listed under [Still in English](#still-in-english). It cannot find text that takes another way there. `python3 scripts/localize.py left` counts what looks like it.

## Rules

**Leave these in English or as they are:**

- What the user wrote or named: notes, clips, snippets, aliases, folders, custom commands.
- App names, product names (Droidcast, Raycast Store, GitHub), model names, and key names (Ctrl, Alt, Shift, Enter, Esc).
- Anything an extension supplies, and errors that an extension's code receives.
- Identifiers: command IDs, categories such as `"Clips"`, test tags, preference keys, file names, the names of fields in links. If one of them is shown, map it to a text where it is drawn, as `categoryLabel` does.
- Everything that is stored, backed up or exported, such as the title `Document` of a file without a name.
- Log text and error text that nobody sees.
- Prompts and tool descriptions that go to a model.
- Words that the calculator reads, and its answers, which can be typed, copied and saved in its history. That includes the names of units and cities inside an answer. The labels on a card are translated: the calculator names them in English, because its tests compare them, and [`CalcLabels`](../app/src/main/java/dev/tinycast/android/CalcLabels.kt) gives the text to show. A new unit, constant or ingredient needs an entry there, and `CalcLabelsTest` fails without one for a unit.
- Emoji keywords, and the names of the "Text symbols", which Unicode has only in English. The names of emoji come from the Unicode data in the app (`emoji-keywords/`), not from string resources.
- `keywords`. They are English search words. A built-in command is found by its shown name, by its English name and by its keywords.

**Writing code:**

- Call `tr` where the text is drawn or sent. Never keep the result in a `val` of a file, an object, an enum constant or `remember` without `Languages.shown` as a key. It would stay in the old language.
- For a text that is made now and read later, such as a failure, a status in a singleton or a note in a database, use [`KeptText`](../app/src/main/java/dev/tinycast/android/KeptText.kt). It holds the text's ID and values, so `text` follows the language and `english` gives a model or an extension's code the English words. `encode` stores it by name: if you rename such a text, notes that people have saved show the stored English words.
- An error that an extension's code receives and a person can also read is a `HostFailure`, `HostRefusal`, `MissingFile` or `ConnectionFailure` with a `KeptText`, in [`ExtensionHostFailure.kt`](../app/src/main/java/dev/tinycast/android/extensions/ExtensionHostFailure.kt). Its `message`, which goes to JavaScript, is always English. The screen shows `said`, also when the error comes back from JavaScript and stops the command. An error that only the author of an extension can do something about stays an ordinary English exception. Other failures with words for people, such as `ImportFailure`, implement `Said` too, and `failure.said()` gives the text to show.
- An action that an extension gives no title, such as `Action.CopyToClipboard`, gets one from Droidcast in the shown language (`actionTitle` in [`ExtensionActions.kt`](../app/src/main/java/dev/tinycast/android/extensions/ExtensionActions.kt)). A title that the extension wrote stays as it is, even if it is the same English words.
- One sentence is one text. Never join parts, and never put a translated noun into another text ("Search for $noun"): other languages change the sentence around it. Write the whole sentences instead, as `MenuList` does.
- Never compare against a shown text. Compare an ID.
- A number of things is a plural, also when English looks the same.
- Test code may look for English text, because test devices run in English. Prefer a test tag.
- `Languages.locale` is for dates and names that Droidcast shows. `Languages.device` is for what people type and for their region: first day of the week, date order, units, dictation. Use `Languages.ago(…)` for "5 minutes ago" and `Languages.byName()` to sort names.
- A new window extends `LocalizedActivity` and has `android:configChanges="locale|layoutDirection|screenLayout"`. Without the last one Android starts the window again on the first change.
- Let text wrap. German and Russian are often half as long again.

**Writing translations:**

- Write what an app of that language would say, not word for word. Labels are short, sentences are complete and end with a full stop.
- Address people with *du* in German, *tú* in Spanish, *vous* in French, *você* in Portuguese, *вы* in Russian, and politely in Japanese and Korean.
- Follow the punctuation of the language: „…“, « … », 「…」, “…”, and in German a no-break space before `…`, written `\u00a0…`. `apply` and `fill` turn an ordinary space there into one.
- For something in Android's own settings, use the name that Android shows in that language.
- Use these terms, which are Tinycast's:

| English | German | Spanish | French | Japanese | Korean | Portuguese | Russian | Chinese |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| palette, launcher | Launcher | lanzador | lanceur | ランチャー | 런처 | iniciador | лаунчер | 启动器 |
| keyboard shortcut | Kurzbefehl | atajo | raccourci | ショートカット | 단축키 | atalho | сочетание клавиш | 快捷键 |
| app shortcuts (Android) | Verknüpfungen | accesos directos | raccourcis | ショートカット | 바로가기 | atalhos | ярлыки | 快捷方式 |
| alias | Alias | alias | alias | エイリアス | 별칭 | apelido | псевдоним | 别名 |
| snippet | Textbaustein | fragmento | extrait | スニペット | 스니펫 | trecho | сниппет | 文本片段 |
| paste | einsetzen | pegar | coller | ペースト | 붙여넣기 | colar | вставить | 粘贴 |
| save | sichern | guardar | enregistrer | 保存 | 저장 | salvar | сохранить | 存储 |
| pin, unpin | anheften, loslösen | fijar | épingler | ピンで固定 | 고정 | fixar | закрепить | 置顶 |
| saved clip | gesicherter Clip | clip guardado | clip enregistré | 保存したクリップ | 저장된 클립 | clipe salvo | сохранённый клип | 已存剪贴内容 |

Right-to-left languages are not included, because Tinycast has none. The layouts have not been checked for them.

## Still in English

`localize.py left` counts the text that is still in the code. It is a guess: it includes identifiers and errors that nobody sees, and it misses single lower-case words. No screen of Droidcast is left to translate; this is what it still finds.

Text from an extension and its Store listing stays in its own language.

What `left` still counts in the AI and MCP files is prompts, words for a model, protocol errors, the names of providers and identifiers.

What `left` still counts in the `extensions` package is errors for the author of an extension, evidence of recorded tests, names of APIs, components and events, and log text. In the files for backup, import and the settings file it is keys, format names, stored titles and stored reasons: a backup and a settings file are the same in every language.

These files keep English words on purpose: `CalcWords`, `CalcParser` and `CalcTokens` hold what the calculator reads, and `CalcUnits`, `CalcFacts`, `CalcDates`, `CalcFormat` and `CalcZones` hold its answers and the English names of its labels. Coins and the sources of the exchange rates are product names. Android supplies the names of currencies. In the emoji, widget, weather, calendar and camera files, `left` still counts identifiers such as `"Recent"` or `"MMMd"`, names of meeting services and errors that nobody sees. What `left` still counts in `PaletteUi`, `PaletteStore`, `PaletteMenus`, `PaletteDialogs`, `SettingsUi`, `Shortcuts` and `MainActivity` is identifiers, key names and product names. In the files for notes, clips, folder search, snippets, quicklinks, custom commands and updates it is also stored titles (`Untitled`, which `NoteTitles.shown` translates where it is drawn), placeholders and errors that nobody sees.
