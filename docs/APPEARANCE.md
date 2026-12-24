# Appearance

Droidcast can follow the device or stay in one color mode. Tracked in [#20](https://github.com/moikdev/droidcast/issues/20).

Open **Settings → General → Appearance** and choose **System**, **Light** or **Dark**. The change applies at once and is kept after a restart. Dark is the default, so an existing install looks the same until you change it.

- It covers the palette, menus, notes and other editors, confirmations, extension views, Settings and **Replace with emoji**.
- The area around the floating palette stays clear in every mode.
- Status and navigation bar icons turn dark in Light and white in Dark.
- With **System**, an open screen follows when Android switches its dark theme. Your search text stays.
- Extensions read the mode as `environment.appearance`. Images and colors with light and dark versions use the matching one, or the only one they have.

## Colors

Every color comes from `PaletteTheme`, which reads one light or dark set. Dark keeps the values Droidcast already shipped. Light uses Tinycast's light ramp with two changes for contrast:

| Color | Tinycast | Droidcast | Why |
| --- | --- | --- | --- |
| Tertiary text | black at 42% | black at 57% | 42% is about 3:1, and Droidcast uses this color for small text |
| Field, button and chip outlines | black at 18% | black at 47% | An empty field has no other visible edge |

`AppearanceTest` measures each Light pair and fails below WCAG AA: 4.5:1 for text and 3:1 for control edges and icons. It does not cover colors an extension sets by hex value, which are drawn as given.

Dark is not measured that way, because it keeps its old values, and two of them are below AA: tertiary text is 3.1:1 to 3.8:1, and field, button and chip outlines are under 2:1.

When you add a screen, read `PaletteTheme` where you draw. A top-level `val ink = PaletteTheme.ink` keeps the mode it was created in; write `val ink get() = PaletteTheme.ink`. An Android view, such as the field for notes, needs its colors set again in the `update` block of `AndroidView`. Use `PaletteTheme.materialColors()` for `MaterialTheme`, and `PaletteTheme.destructive` for delete buttons.

## TalkBack

`TalkBackSemanticsDeviceTest` checks that every control on the palette, its menus, the note editor and each Settings page has a name and a role. It also checks headings, the selected row, the open Settings page, the current menu choice and unavailable actions.

## Limits

- The interface speaks nine languages. [Languages](LOCALIZATION.md#still-in-english) says what is still in English.
- In the palette, the system bars sit over the app behind it. Their icons follow Droidcast's mode, so they can be hard to see over a background of the same shade.
- Android draws the first frame of Settings before Droidcast runs, so that frame may not match your choice.
- `environment.appearance` is read when a command starts. A running extension keeps that value until you open it again; the colors Droidcast draws for it do change.
- Color mode is not part of a [backup](BACKUP.md#coverage-and-exclusions) or the [settings file](SETTINGS-FILE.md). Tinycast's `appearance.theme` in that file is listed as unknown and kept.
- Android's contrast setting (Android 14 and later) does not change Droidcast's colors.
- Android 8 has no dark theme setting, so **System** is Light there.
- The semantics test reads what Droidcast gives TalkBack. Nobody has done a listening pass, and extension views are outside it.
- [Interface size](INTERFACE-SIZE.md) is a separate setting below this one. Tinycast's icon style and window mode settings are not implemented.

## Captures

`docs/screenshots/appearance/` holds the real app on Android 16 at tablet size (1920 × 1200) and phone size (1080 × 2340), and on an Android 8 phone. The mode was chosen by touch in Settings, then the app was started again. `before` is the build without this change, `system-dark` is **System** with Android's dark theme on.

![Light palette on a tablet](screenshots/appearance/tablet-light-palette.png)

![Color mode in Settings on a phone](screenshots/appearance/phone-light-settings.png)
