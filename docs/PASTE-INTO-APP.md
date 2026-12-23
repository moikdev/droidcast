# Paste into the app behind Droidcast

Choose a snippet, clip or emoji and it goes straight into the text field you were using. Tracked in [#208](https://github.com/moikdev/droidcast/issues/208). Modelled on Tinycast's `Paster`.

## Turn it on

1. In Droidcast, open **Settings → General → Paste into apps** and turn on **Paste into the app behind Droidcast**.
2. Turn on **Droidcast app actions** in Android's Accessibility settings, if it is not on yet.

Both are needed. Pasting is off until you turn it on, also for people who already use the service for [Search app actions](MENU-SEARCH.md). With either one off, Droidcast copies as before. The switch is not part of backups, so restoring a backup never turns pasting on.

## Use it

| Item | Enter or tap | Copy without pasting |
| --- | --- | --- |
| Saved clip | Paste into App | Ctrl+Enter, or **Copy to Clipboard** in Actions |
| Snippet | Paste Snippet | Ctrl+Enter, or **Copy Snippet** in Actions |
| Snippet with fields to fill in | Opens the fields, then **Paste snippet** (Ctrl+Enter) | **Copy** next to it |
| Emoji or symbol | Paste into App | Ctrl+Enter, or **Copy to Clipboard** in Actions |

The palette closes and the text appears at the cursor, or replaces the selected text. The text stays on the clipboard. Ctrl+Enter already copied these items before, and matches Tinycast's ⌘↵.

When Droidcast cannot paste, it copies the text and shows one of these for a few seconds. TalkBack reads it out.

| Situation | Message |
| --- | --- |
| Password field, also when the password is shown | Copied. Droidcast does not paste into password fields. |
| No text field selected, or opened over the home screen | Copied. No text field was selected in the app. |
| Another app or window is in front after closing, or opened from Recents | Copied. The app behind Droidcast changed, so nothing was pasted. |
| The field refused | Copied. This field did not accept the paste. |
| The app did not answer within 3 seconds | Copied. The app did not answer, so check it before you paste. |
| The service was turned off while pasting | Copied. “Droidcast app actions” was turned off. |
| Droidcast could not tell which window it opened over | Copied. Droidcast could not tell which app is behind it. (The palette stays open.) |

## How it decides where to paste

- As the palette opens, before it has a window of its own, Droidcast notes the number of the window in front. Nothing inside that window is read then.
- After you choose something, the palette closes. Droidcast waits until that same window is in front again, for 2 seconds at most, and looks up its selected field. On the emulators the window was back after about 20 to 230 ms. If the window is back but no field is selected, it stops after 0.6 seconds.
- It pastes once, only if the field is selected, editable and not a password. A second Enter is ignored because the palette is already closing.
- Android hands over the field as one object, which includes its text. Droidcast uses only its type and state, never the text. In a web page it goes through the page's elements (2,000 at most) to find the selected field, and looks only at whether each one is a selected text field.
- Nothing from the app is saved, logged or sent. The service still listens for no events and has no new permission or flag.

### Why Android's paste action

Three methods were tried on API 26 (WebView 58) and API 36 (WebView 133), in a normal text field, a web `<input>` and a web `contenteditable`.

| Method | Result |
| --- | --- |
| `ACTION_PASTE` | Worked in every field on both versions, and replaced a selection. **Used.** |
| `ACTION_SET_TEXT` | Replaces the whole field, so the existing text has to be read first. On API 26 web fields do not report the cursor, and `contenteditable` reported success but did not change. |
| Accessibility input method, `commitText` | Worked in every field on API 36. Needs Android 13 and an extra flag for everyone who uses the service. |

## Limits

- The app behind must keep its window. If it closes and rebuilds it while the palette is open, for example after rotating the device, the text is only copied.
- Within the same window, the text goes to the field that is selected when the palette closes.
- Fields marked as “visible password” count as password fields. Some apps, such as terminals, use that type for ordinary text; there the text is only copied. A web page that turns its password field into an ordinary text field to show the password cannot be told apart from other text fields.
- Games, remote desktops and apps that draw their own text fields without accessibility support report no field, so the text is only copied.
- If the service is turned off during the short wait on Android 13 or later, Android may hide Droidcast's message. The text is still copied.
- Android may show its own “pasted from your clipboard” message and a preview of the copied text.
- While the on-screen keyboard still underlines the word you are typing in the palette, Enter waits, as it does for every item. Tap the item or the button instead.
- Checked on emulators only. Physical devices, TalkBack with real speech, and browsers other than Chrome were not tested.

## Not implemented

- Pasting images ([#171](https://github.com/moikdev/droidcast/pull/171) adds image clips)
- Replacing a snippet's keyword while you type in another app
- Pasting several clips in a row
- Pasting dictated text
- Placing the cursor at `{cursor}` after pasting
- Pasting from extensions
