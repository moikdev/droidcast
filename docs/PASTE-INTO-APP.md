# Paste into the app behind Droidcast

Choose a snippet, clip or emoji and it goes straight into the text field you were using. Tracked in [#208](https://github.com/moikdev/droidcast/issues/208). Modelled on Tinycast's `Paster`.

## Turn it on

1. In Droidcast, open **Settings → General → Paste into apps** and turn on **Paste into the app behind Droidcast**.
2. Turn on **Droidcast app actions** in Android's Accessibility settings, if it is not on yet.

Both are needed. Pasting is off until you turn it on, also for people who already use the service for [Search app actions](MENU-SEARCH.md). With either one off, Droidcast copies as before. The switch is not part of backups or the settings file, so neither can turn pasting on.

## Use it

| Item | Enter or tap | Copy without pasting |
| --- | --- | --- |
| Saved clip | Paste into App | Ctrl+Enter, or **Copy to Clipboard** in Actions |
| Snippet | Paste Snippet | Ctrl+Enter, or **Copy Snippet** in Actions |
| Snippet with fields to fill in | Opens the fields, then **Paste snippet** (Ctrl+Enter) | **Copy** next to it |
| Emoji or symbol | Paste into App | Ctrl+Enter, or **Copy to Clipboard** in Actions |
| An extension's paste action | [Pastes its text](#extensions) | Only if the extension has its own copy action |

The palette closes and the text appears at the cursor, or replaces the selected text. The text stays on the clipboard. Ctrl+Enter already copied these items before, and matches Tinycast's ⌘↵.

When Droidcast cannot paste, it copies the text and shows one of these for a few seconds. TalkBack reads it out.

| Situation | Message |
| --- | --- |
| Field marked as a password, also when an Android text field shows it (see [Limits](#limits)) | Copied. Droidcast does not paste into password fields. |
| No text field selected, or opened over the home screen | Copied. No text field was selected in the app. |
| Another app or window is in front after closing, or opened from Recents | Copied. The app behind Droidcast changed, so nothing was pasted. |
| The field refused | Copied. This field did not accept the paste. |
| The app did not answer within 3 seconds | Copied. The app did not answer, so check it before you paste. |
| The service was turned off while pasting | Copied. “Droidcast app actions” was turned off. |
| Droidcast could not tell which window it opened over | Copied. Droidcast could not tell which app is behind it. (The palette stays open.) |

## How it decides where to paste

- As the palette opens, before it has a window of its own, Droidcast notes the number of the window in front and which app it belongs to. Android hands over that window's outermost element for this, and Droidcast uses only its app name.
- After you choose something, the palette closes. Droidcast waits until that same window is in front again, for 2 seconds at most, and looks up its selected field. On the emulators the window was back after about 20 to 230 ms. If the window is back but no field is selected, it stops after 0.6 seconds, or later when a long page takes longer to look through.
- It pastes once, only if the field is selected, editable and not marked as a password. A second Enter is ignored because the palette is already closing.
- Android hands over the field as one object, which includes its text. Droidcast uses only its type and state, never the text. A web page is reported as one selected view, so Droidcast goes through the elements inside that view (2,000 at most) to find the selected field, and looks only at whether each one is a selected text field.
- If the app does not answer within 3 seconds, Droidcast gives up. It does not paste later, unless the paste was already on its way to the app. That is why the message asks you to check.
- Nothing from the app is saved, logged or sent. The service still listens for no events and has no new permission or flag.

### Why Android's paste action

Three methods were tried on API 26 (WebView 58) and API 36 (WebView 133), in a normal text field, a web `<input>` and a web `contenteditable` of a test app.

| Method | Result |
| --- | --- |
| `ACTION_PASTE` | Worked in every field on both versions, and replaced a selection. **Used.** |
| `ACTION_SET_TEXT` | Replaces the whole field, so the existing text has to be read first. On API 26 web fields do not report the cursor, and `contenteditable` reported success but did not change. |
| Accessibility input method, `commitText` | Worked in every field on API 36. Needs Android 13 and an extra flag for everyone who uses the service. |

## Extensions

`Clipboard.paste` and `Action.Paste` in a Raycast extension use the same two switches, the same checks and the same messages.

- **You choose an action** (Enter, a tap, its shortcut, or a button in a toast): the extension can paste once, within 5 seconds, without a question. An Enter still held from the screen before does not count.
- **The command pastes by itself**, as commands without a view do, or needs more than 5 seconds: Droidcast asks “Paste into Chrome?”, names the extension and shows the whole text. Characters that hide or reorder text are spelled out. A text with so many of them that it cannot be shown whole is refused. The question starts on **Cancel**, and Enter then pastes nothing. After **Cancel**, the command cannot ask again until you choose one of its actions or start it again yourself.
- **Droidcast cannot paste**, because a switch is off, the palette was opened by a [command link](COMMAND-LINKS.md) or a home screen icon, you left the palette while the question was open, the window in front is Droidcast's own, or its app did not say which one it is: the command offers **Copy result instead**, as before. Nothing is copied until you choose it.

After you agree, the palette closes. The command then hears whether the text arrived: `Clipboard.paste` resolves after a paste, and otherwise rejects with the message you see. It gets about 2 seconds to finish its work before it ends. One exception: a palette opened from selected text is part of the other app's task and has to close at once, so there the command ends without hearing the result. A command pastes once each time it runs. It cannot choose the app or the field, and it never learns which app it was.

Droidcast cannot see which part of an extension asks to paste. In the 5 seconds after you choose any of its actions, also one that does not mention pasting, it can paste once without a question. Web browsers use the same kind of limit for pop-ups.

Text only: `{ text, html }` pastes the text. Files are refused with “Droidcast can paste text, not files”. Up to 65,536 characters.

| Before: only a copy | A command asks | After Cancel | After Paste |
| --- | --- | --- | --- |
| ![Paste is unavailable, with Copy result instead](screenshots/extension-paste/before-copy-offer.png) | ![Paste into this app, with the text, Cancel and Paste](screenshots/extension-paste/phone-question.png) | ![You chose not to paste this text](screenshots/extension-paste/phone-cancelled.png) | ![The converted text in place of the selection](screenshots/extension-paste/phone-pasted.png) |

| Paste action of an extension | Pasted without a question | Field marked as a password | 200% text |
| --- | --- | --- | --- |
| ![Unicode Symbols with its paste action](screenshots/extension-paste/phone-action.png) | ![The snowman in place of the selection](screenshots/extension-paste/phone-action-pasted.png) | ![Nothing pasted into a field marked as a password](screenshots/extension-paste/phone-password.png) | ![The question at 200% text](screenshots/extension-paste/phone200-question.png) |

| Tablet, light | Tablet, dark | Settings |
| --- | --- | --- |
| ![The question in light mode](screenshots/extension-paste/tablet-question-light.png) | ![The question in dark mode](screenshots/extension-paste/tablet-question.png) | ![Paste into apps in Settings](screenshots/extension-paste/phone-settings-light.png) |

These are the Store extensions Change Case and Unicode Symbols on Android 16 emulators (tablet 1920×1200, phone 1080×2340). The app behind is a test app without a name of its own, so the question shows its package name. Android 8's built-in WebView 58 cannot run extensions at all, so nothing here was checked there.

## Limits

- A snippet opened by a [command link](COMMAND-LINKS.md) or a home screen icon is only copied. The app behind Droidcast may be the one that sent the link.
- Saved images are copied, not pasted.
- The app behind must keep its window. If it closes and rebuilds it while the palette is open, for example after rotating the device, the text is only copied.
- Within the same window, the text goes to the field that is selected when the palette closes.
- Fields marked as “visible password” count as password fields. Some apps, such as terminals, use that type for ordinary text; there the text is only copied. Web pages, and apps made with Jetpack Compose, report an ordinary text field while they show the password. Droidcast cannot tell that field apart from others, so it does paste there. For Compose this was read in its code (1.7.6), not tried in an app.
- Android pastes what is on the clipboard at that moment. If another app copies something during the short wait, that is pasted instead.
- With the palette on a second screen, the text was only copied in a test with a simulated display.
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
- Pasting files, images or formatted text from extensions

## Checked on Android

Real captures from the API 36 emulator (tablet 1920×1200, and the same emulator at 1080×2340 and 420 dpi as a phone) and the API 26 phone emulator. The saved clip and the snippets were seeded into app storage. The web page is a small form served locally to Chrome 133.

| Before: Enter only copies | Choose | Pasted in Chrome | Pasted in Contacts |
| --- | --- | --- | --- |
| ![Copied to clipboard, palette still open](screenshots/paste-into-app/before-copy-only.png) | ![Palette with Paste into App](screenshots/paste-into-app/phone-palette.png) | ![Address in the Subject field](screenshots/paste-into-app/phone-chrome-pasted.png) | ![Address in the First name field](screenshots/paste-into-app/phone-contacts-pasted.png) |

| Snippet with a field to fill in | Pasted in a web editor | Password field | No field selected |
| --- | --- | --- | --- |
| ![Paste snippet and Copy buttons](screenshots/paste-into-app/phone-snippet-fields.png) | ![Filled snippet in the page](screenshots/paste-into-app/phone-snippet-pasted.png) | ![Password message](screenshots/paste-into-app/phone-chrome-password.png) | ![No text field message](screenshots/paste-into-app/phone-chrome-no-field.png) |

| Emoji | Pasted |
| --- | --- |
| ![Emoji picker with Paste into App](screenshots/paste-into-app/tablet-emoji.png) | ![Rocket in the Message field](screenshots/paste-into-app/tablet-emoji-pasted.png) |

| Setting off | On, service still off | Tablet |
| --- | --- | --- |
| ![Switch off](screenshots/paste-into-app/settings-off.png) | ![Droidcast only copies until the service is on](screenshots/paste-into-app/settings-service-missing.png) | ![Tablet settings](screenshots/paste-into-app/tablet-settings.png) |

| Actions | Tablet | Pasted in Chrome |
| --- | --- | --- |
| ![Paste Snippet and Copy Snippet in Actions](screenshots/paste-into-app/phone-actions.png) | ![Tablet palette](screenshots/paste-into-app/tablet-palette.png) | ![Address in the Subject field](screenshots/paste-into-app/tablet-chrome-pasted.png) |

| 200% font | Fields | Password field | Settings |
| --- | --- | --- | --- |
| ![Palette at 200%](screenshots/paste-into-app/phone200-palette.png) | ![Snippet fields at 200%](screenshots/paste-into-app/phone200-snippet-fields.png) | ![Password message at 200%](screenshots/paste-into-app/phone200-chrome-password.png) | ![Settings at 200%](screenshots/paste-into-app/phone200-settings.png) |

| API 26: Contacts | API 26: web page in a test app | API 26: password field |
| --- | --- | --- |
| ![Address pasted](screenshots/paste-into-app/api26-contacts.png) | ![Snippet pasted](screenshots/paste-into-app/api26-web.png) | ![Password message](screenshots/paste-into-app/api26-password.png) |

Split screen is covered by a device test on both versions: the text goes to the half that was in use.
