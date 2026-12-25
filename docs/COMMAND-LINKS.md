# Command links

A `droidcast://` link runs a palette command from a browser, a note, an automation app or a home screen icon. Tracked in [#187](https://github.com/moikdev/droidcast/issues/187).

- **Copy link** in Actions copies the link for the selected row.
- **Add to home screen** in Actions asks Android to place an icon that runs the row. It appears only when your home screen app supports it.
- **Settings → General → Links** lists the commands you always allow, each with **Remove**.

## Links

A link is the command's ID with its first `:` written as `/`. Commands whose ID has no `:` go under `command`.

| Link | Opens |
| --- | --- |
| `droidcast://` | The palette |
| `droidcast://search?fallbackText=2%2B2` | The palette with that text, after you confirm |
| `droidcast://command/calculator` | A built-in command |
| `droidcast://system/wifi` | An Android settings page |
| `droidcast://app/<package>/<activity>` | An app |
| `droidcast://links/<id>`, `droidcast://snippets/<id>`, `droidcast://notes/<id>` | A saved item |
| `droidcast://custom/<id>` | A [custom command](CUSTOM-COMMANDS.md). One that is off opens its review |
| `droidcast://ext/<extension>/<command>` | An installed extension's command |

The ID stays the same when you rename an item. Saved clips and files have no link: a clip is private text, and a file is granted to Droidcast alone.

## Text in a link

- `fallbackText=…` fills the command's only text field.
- `arguments={"Name":"value"}` fills fields by name. Use one or the other, percent-encoded. `+` stays a plus sign.

Text can go to the search field, Calculator, emoji search, Search files, Search snippets, the new note, quicklink and snippet editors, quicklinks with `{query}`, snippet fields and extension arguments. Extension password fields never accept it. Text is only filled in: saving, copying, opening or running is still your tap. The one exception is a new note, which saves itself as every note does. The question says so.

A link may be 32,768 characters long, with 8,192 characters per value and 64 named values. A link with broken encoding, control characters, or an unknown or repeated parameter is refused whole. So is one for a command that is missing, or that can't take the text. A short message says so, and nothing runs.

## Permission

Any app or web page can open a link, so Droidcast asks before it runs a command and shows what will open, with any text. For a snippet it shows the text that would replace your clipboard. For a custom command it shows what the command does, and always asks. A line break inside one of its values shows as `↵`, so it cannot pass for another row. Each text is shown up to 2,000 characters. Characters that hide or reorder text are spelled out, for example `[U+202E]`.

- **Always allow** covers one command as it is now, for every app and web page. Android does not reliably say who opened a link, so there is no permission per sender.
- It ends when the command changes: a snippet's text, a quicklink's address, or an extension's version or definition. It does not notice a change in another snippet that the allowed one refers to.
- It never covers a link with text. Droidcast also always asks for quicklinks that open another app's address, and for quicklinks with a placeholder such as `{query}` or `{clipboard}`, because a page could otherwise send your clipboard to that address without a question.
- An always-allowed command does what a tap on its row does. An allowed snippet replaces your clipboard. It is only copied, also with [Paste into apps](PASTE-INTO-APP.md) on, because the app behind Droidcast may be the one that opened the link. An allowed extension command can do whatever that extension does when you run it.
- A second link never replaces the question on screen. An open form for a quicklink, clip, snippet or custom command stays underneath, and closes only if you continue. An open note does too, but loses nothing because it saves itself. An extension's screen, including its forms, and shared text you are reviewing close as soon as a link arrives, as they do when you open Droidcast again.
- The buttons wait a moment before they work, and ignore taps while another app draws over them.
- The list stays on this device. It is not part of a backup.

A home screen icon counts as your own tap, so it doesn't ask. Android starts it as Droidcast itself, through a screen no other app can open, and that screen passes the command on with a one-time code. Another app that copies the request has no valid code, so nothing runs.

Another app can also register `droidcast://`, and Android may then ask which app to use. Don't put secrets in a link.

## Not implemented

- Links to files, saved clips or a page of Settings.
- Links that create several items, or carry an extension's `context` or positional arguments.
- Copying a link together with the text you typed, and a keyboard shortcut for **Copy link**.
- NFC tags.
- `tinycast://` and `raycast://` links. Those belong to other apps.

## Verified on Android

Real captures from `Tinycast_Tablet_API_36_B` (API 36), debug build of `1dacd186`. Phone captures use the same emulator at 1080×2340 and 420 dpi. The Android 8 capture is from `Tinycast_Phone_API_26`, on the same build. The quicklink was made in the editor, and links were sent with `am start`, not from a browser page. The question, the text and the two filled-in captures were made again on `Tinycast_Tablet_API_36_C` with build `62210df8`. PNG colors are reduced to 256 to save space.

| Actions before (`78f1a88e`) | Actions now |
| --- | --- |
| ![Actions without a link](screenshots/command-links/tablet-before-actions.png) | ![Copy link and Add to home screen](screenshots/command-links/tablet-actions.png) |

| A link asks | A link with text | After Continue |
| --- | --- | --- |
| ![Question with Always allow](screenshots/command-links/tablet-ask.png) | ![Question showing hidden characters](screenshots/command-links/tablet-ask-text.png) | ![Text filled in, not opened](screenshots/command-links/tablet-filled.png) |

| A quicklink with a placeholder always asks | A linked note is a new note |
| --- | --- |
| ![Question without Always allow](screenshots/command-links/tablet-ask-placeholder.png) | ![A new note with the link's text](screenshots/command-links/tablet-note.png) |

A custom command shows what it does and always asks. This one was captured later, on `Tinycast_Tablet_API_36`, with the app code of `e231f361`. A test made the command and sent the link.

![Question for a custom command](screenshots/command-links/tablet-ask-custom.png)

| Android asks where to put the icon | Opened from the icon | Always allowed links |
| --- | --- | --- |
| ![Android's own dialog](screenshots/command-links/tablet-pin-dialog.png) | ![Calculator, without a question](screenshots/command-links/tablet-pin-opened.png) | ![Links in Settings](screenshots/command-links/tablet-settings.png) |

| Phone | Phone, 200% font | Android 8 |
| --- | --- | --- |
| ![Phone question](screenshots/command-links/phone-ask-text.png) | ![Phone question at 200%](screenshots/command-links/phone200-ask-text.png) | ![Android 8 question](screenshots/command-links/android8-ask.png) |

The question was also checked after a force-stop and after Android ended the process while it was open. It comes back only when the link is opened again.
