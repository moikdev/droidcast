# Android 8

How the palette behaves on its oldest supported versions, Android 8.0 to 10: mostly typing, plus the emoji those versions can draw. Tracked in [#69](https://github.com/moikdev/droidcast/issues/69) and [#118](https://github.com/moikdev/droidcast/issues/118).

## Cause

Android 8's stock keyboard keeps every word you type underlined as "composing" so it can still correct it, even when the letters come from a hardware keyboard. Droidcast ignored arrows, Enter and Save while any text was composing, because in Japanese or Chinese those keys choose the converted text. On Android 8 that meant they did nothing after an ordinary English word.

The keyboard passed the arrows and Enter on. Droidcast dropped them. Escape was different: the keyboard used that press itself to hide, so the palette never saw it.

## What works now

- **Emoji:** arrows move through the grid and Enter copies while a typed word is still underlined. One Escape clears the search.
- **Launcher:** Enter and the keyboard's Search key open the selected result right after typing. One Escape clears the search.
- **Calculator history:** arrows and Enter work after you type in its search. One Escape clears the search.
- **Actions menus:** arrows and Enter work after you type a filter.
- **Custom keywords:** Save works while the last word is underlined, and one Escape cancels.
- **Menu keyboard button:** its icon, label and first tap follow the real keyboard after Back. This was already in place; it now has a test on the real keyboard.

Text being converted still keeps its keys. Below Android 11, a composition counts as a conversion when it contains Han, Hiragana, Katakana, Bopomofo or Hangul characters, or when the keyboard language is Chinese, Japanese or Korean. Android 11 and later are unchanged: any composition keeps its keys. Escape in a menu is the exception: it closes the menu even during a conversion, on every version, as before.

## Emoji the device cannot draw

The picker leaves out any emoji, or whole sequence, that the system font cannot draw. On Android 8.0 that is 1,342 of 4,042. This applies to every Android version, so newer versions also hide the few they lack.

- Favorites, recents and custom keywords for a hidden emoji stay saved. Backups still include every favorite, and a device that can draw them shows them again.
- When every saved favorite, or every recent copy, is hidden, the picker says so instead of showing the text for an empty list.
- A skin tone menu appears only when the device can draw the whole set.

At large text, Copy and Actions now stay in view after copying an emoji with a long name.

## Limits

- Droidcast asks the system font only. An emoji that Android could draw through a downloaded font is still hidden.
- Escape reaches Droidcast before the keyboard only in the launcher, Emoji, calculator history, menus and custom keywords. On every other screen with a text field, such as the note, snippet and quicklink editors, calendar search and Settings, Android 8's keyboard still uses the first Escape to hide itself, so it takes a second one.
- With a Chinese, Japanese or Korean keyboard, its first Escape still hides the keyboard, even when nothing is being converted.
- The language check relies on what the keyboard reports. A keyboard that reports no language falls back to the device language.
- Only Android 8.0 with its stock keyboard was run. Android 8.1 to 10 use the same rule but were not tested.
- The Japanese case is a test-driven composition, not a real Japanese keyboard.

## Not implemented

- Extension lists still ignore Enter, and extension grids ignore arrows and Enter, while a word is composing. Android 8.0's own WebView 58 cannot run extensions ([#68](https://github.com/moikdev/droidcast/issues/68)); Droidcast says "WebView update needed" and does not start the command. A device with a newer WebView does run them and has this gap.

Screenshots: [`docs/screenshots/android-8-input`](screenshots/android-8-input).
