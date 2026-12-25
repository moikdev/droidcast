# Expand a snippet's keyword in another app

Type a snippet's keyword, such as `!sig`, in another app, and Droidcast replaces it with the snippet's text. Tracked in [#235](https://github.com/moikdev/droidcast/issues/235). Modelled on Tinycast's snippet keywords.

## Turn it on

1. In Droidcast, open **Settings → General → Snippet keywords** and turn on **Expand keywords in other apps**. Droidcast first says what it can then read.
2. Turn on **Droidcast snippet keywords** in Android's Accessibility settings.

Both are needed. The switch and the excluded apps are not part of backups or the settings file, so neither can turn it on. Turning it off in Droidcast also turns the Android service off. **Excluded apps** lists apps in which Droidcast does not read what you type.

It is an accessibility service of its own. Allowing [Droidcast app actions](MENU-SEARCH.md) or the keyboard shortcuts does not share what you type, and allowing this one does not turn those on.

## What expands

- The keyword is replaced as soon as it is complete, without a space or Enter after it. The longest keyword that fits wins, and capital letters do not matter. As in Tinycast, there is no check of the letter before it: with the keyword `sig`, typing `design` slowly gives `de`, the snippet and `n`. A sign in front, as in `!sig`, avoids that.
- If one keyword starts with another, such as `!sig` and `!signature`, the short one is replaced first unless you type very fast.
- Dates, `{uuid}`, `{clipboard}`, modifiers, nested snippets and arguments with a default are filled in. The cursor goes to `{cursor}`.
- **A snippet that needs an answer leaves the keyword alone**: an `{argument}` without a default, `{selection}`, or `{clipboard}` when there is no text to read. Open it from the palette instead. A snippet that is too large or has an error also leaves the keyword alone.
- Only typed text counts. A keyword that you paste, that undo brings back, or that was already there stays. So does one that you complete more than 15 seconds after you typed its beginning.

It does nothing in fields marked as passwords, in Droidcast itself, in excluded apps, or while a Chinese, Japanese or Korean keyboard is converting a word. It also does nothing if the text or the cursor changed again before the replacement.

## How it replaces

| | Android 13 and later | Android 8 to 12 |
| --- | --- | --- |
| Method | Accessibility input method (`flagInputMethodEditor`) | Text-changed events, then `ACTION_SET_TEXT` and `ACTION_SET_SELECTION` |
| What Android gives Droidcast | The text around the cursor that Droidcast asks for: 128 characters before it and 32 after it | The whole text of a field each time it changes. The service could also read the screen, but only looks at that field |
| When | At once, after a gap of 20 ms | After a pause of half a second |
| Rest of the text and its formatting | Kept | Kept, because a field with formatting is left alone |
| Undo | Brings the keyword back, sometimes in more than one step | The field may forget its earlier undo steps |
| Web pages | Text fields, text areas and editors | Text fields and text areas, if the page's browser says where the cursor is. Editors are left alone |
| `{clipboard}` | Read through an invisible window of one pixel that is in front for that moment | Android 8 and 9: read directly. Android 10 to 12: Android does not allow it, so the keyword stays |
| Chinese, Japanese and Korean keyboards | The keyword expands once the word is converted | Nothing expands, because Android does not say whether a word is being converted |

If a field takes only part of the snippet, such as one with a length limit, Droidcast puts the keyword back.

### Why these methods

Tried on API 26 (WebView 58) and API 36 (WebView 133) in a test app, in an ordinary text field, a web `<input>`, a `<textarea>` and a `contenteditable`.

| Method | Result |
| --- | --- |
| Accessibility input method | Worked in every field on API 36. A look at the text usually took 1 to 7 ms. Letters typed 0 to 60 ms after the keyword were all kept, in 78 of 78 tries. **Used from Android 13.** |
| `ACTION_SET_TEXT` | On API 26 it removed formatting and the undo history. WebView 58 does not say where the cursor is. The keyboard loses its place: letters typed within about 80 ms of the change ended up in the wrong place or twice. That is why Droidcast waits for a pause. **Used before Android 13.** |
| `ACTION_PASTE` | Would have to overwrite the clipboard, which Android 10 to 12 do not let Droidcast read and put back. Not used. |

## Privacy

- What you type is not saved, logged or sent. Each time the text or the cursor changes, Droidcast looks at the text around the cursor. It keeps at most 128 characters before the cursor and 32 after it, in memory only. It drops them after 15 seconds without a change and when the service stops, and from Android 13 also when you leave the field. Before Android 13 it also holds the text of the field from the moment a keyword is found until it is replaced.
- After it puts in a snippet, it reads that text back once, to see whether the field cut it short.
- Without a snippet that has a keyword, it does not read the field at all.
- The clipboard is read only when you type the keyword of a snippet that contains `{clipboard}`. Android 12 and later may show its own message about that.
- Android's own warning when you turn the service on is the same for every accessibility service, and describes more than this one does.

## Limits

- Fields marked as “visible password” count as password fields. Some apps, such as terminals, use that type for ordinary text, so nothing expands there. A web page that shows a password as plain text reports an ordinary field. Droidcast cannot tell, so it reads that one. Exclude the app if that matters to you.
- Terminals, games, remote desktops and apps that draw their own text fields often offer no text field to read, so nothing expands there.
- Before Android 13, if you type again in the very moment the keyword is replaced, letters can end up in the wrong place. The pause makes that unlikely, not impossible.
- Before Android 13, formatting that an app draws in its own way cannot be seen from outside, and may be lost.
- Keys that arrive only a few milliseconds apart, as from a barcode scanner or another program, are all kept, but two of them can change places if a keyword is replaced in between. From Android 13 Droidcast first waits for a gap of 20 ms. On API 36 this still happened once in 30 such bursts, and not in two later runs of 30.
- From Android 13 the keyword is selected and then replaced, in two steps right after each other. A key that arrives exactly between them would replace the keyword, and the snippet would follow it. This was not seen in the tries above.
- If a web field with a length limit has more than 32 characters after the cursor, a snippet that does not fit can stay cut short.
- While `{clipboard}` is read, for up to a second, keys go to the invisible window. Droidcast passes them on to the field, and then leaves the keyword alone. The app and a web page can notice that they were not in front for that moment.
- A keyboard that does not state its language expands a keyword only once it no longer underlines the word.
- A snippet of more than 100,000 characters is left alone. So is a field with more than that before Android 13.
- Android 13 and later may block accessibility services of an app that did not come from a store until you allow restricted settings for it. That step was not tested.
- Checked on emulators with Android 8 and Android 16 only. Android 9 to 15, physical devices, TalkBack with real speech, work profiles, other keyboards than the ones built in, and real Chinese, Japanese and Korean keyboards were not tested. For those languages a small test keyboard stands in.

## Not implemented

- Opening the fields of a snippet that needs an answer
- A sound or a message when a keyword is replaced
- Expanding only in chosen apps, or only after a space

## Checked on Android

Real captures from the API 36 tablet emulator (1920×1200, and the same kind of emulator at 1080×2340 and 420 dpi as a phone) and the API 26 phone emulator. The build is commit `c2cccc28d`, except for Android's service page and the Settings page at 200%, which show `4fd68e4fa` with the same Settings and texts. The snippets were seeded into app storage, the Android service was approved with a shell setting, and the keywords were typed with injected keys. The web page is a small form served locally to Chrome 133.

| Before: the keyword stays | Expanded in Contacts | In Chrome, with a date, another snippet and `{cursor}`, then typed on |
| --- | --- | --- |
| ![!co in the Company field](screenshots/snippet-expansion/phone-contacts-before.png) | ![Orchard Road Books in the Company field](screenshots/snippet-expansion/phone-contacts.png) | ![Hi Sari in the filled-in message](screenshots/snippet-expansion/phone-chrome.png) |

| Question before it is turned on | On, Android service still off | Both on | Android's page for the service |
| --- | --- | --- | --- |
| ![What Droidcast can read with Cancel and Turn on](screenshots/snippet-expansion/phone-question.png) | ![Enable service in Settings](screenshots/snippet-expansion/phone-settings-service-missing.png) | ![Manage service in Settings](screenshots/snippet-expansion/phone-settings-on.png) | ![The service with its description](screenshots/snippet-expansion/phone-android-service.png) |

| Exclude an app | Excluded |
| --- | --- |
| ![List of apps with a search field](screenshots/snippet-expansion/phone-exclude-menu.png) | ![Chrome with Remove](screenshots/snippet-expansion/phone-excluded.png) |

| 200% text: question | Contacts | Chrome | Settings |
| --- | --- | --- | --- |
| ![The question scrolls above its buttons at 200%](screenshots/snippet-expansion/phone200-question.png) | ![Orchard Road Books at 200%](screenshots/snippet-expansion/phone200-contacts.png) | ![The filled-in message at 200%](screenshots/snippet-expansion/phone200-chrome.png) | ![The switch at 200%](screenshots/snippet-expansion/phone200-settings.png) |

| Tablet: question | Contacts | Settings |
| --- | --- | --- |
| ![The question on a tablet](screenshots/snippet-expansion/tablet-light-question.png) | ![Orchard Road Books on a tablet](screenshots/snippet-expansion/tablet-light-contacts.png) | ![Snippet keywords on a tablet](screenshots/snippet-expansion/tablet-light-settings-on.png) |

| API 26: before | API 26: question, which says that the whole field is read | API 26: expanded | API 26: Settings |
| --- | --- | --- | --- |
| ![!co in the name field](screenshots/snippet-expansion/api26-contacts-before.png) | ![The question on Android 8](screenshots/snippet-expansion/api26-question.png) | ![Orchard Road Books in the name field](screenshots/snippet-expansion/api26-contacts.png) | ![Service on](screenshots/snippet-expansion/api26-settings-on.png) |
