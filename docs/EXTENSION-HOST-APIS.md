# Extension host APIs

What a Raycast extension can ask Droidcast to do, tracked in [#7](https://github.com/moikdev/droidcast/issues/7). The list compares every host call the unchanged upstream runtime makes (`third_party/tinycast-runtime/src`) and the public `@raycast/api` surface with the Android host. It describes the host only: an extension that installs, or uses only "yes" rows, is still untested until someone runs it.

| API | Android | Notes |
| --- | --- | --- |
| `OAuth.PKCEClient` | Yes | See [Sign-in](#sign-in) |
| `LocalStorage` | Yes | 4 MB for each extension |
| `Cache` | Yes | 4 MB for each extension, names included. A write that does not fit first drops entries of the extension's other caches, then the oldest writes of its own. Two `Cache` objects made in one run do not see each other's writes |
| `confirmAlert`, `Alert` | Partial | A native question. `icon` is ignored and `rememberUserChoice` asks every time |
| `showHUD`, `showToast`, `Toast` | Partial | Text in the command's footer, or a bar with its primary and secondary buttons. A shown toast can be changed or hidden. A button's `shortcut` is ignored, and a toast ends with its command |
| `getApplications`, `getDefaultApplication` | Partial | Launchable apps, after you agree once. `bundleId` and `path` are the package name. Lookup by target works for web links and the extension's own files |
| `open`, `Action.Open`, `Action.OpenWith` | Partial | Web, `mailto:` and `geo:` links, an installed app, a link in a named app, and [the extension's own files and folders](#files-and-folders). Not `raycast://` links or Android app packages. Only while Droidcast is on screen |
| `launchCommand` | Partial | A command of [the same extension](EXTENSION-COMMAND-HANDOFF.md) or, after a question, of [another installed one](#launching-another-extension), with arguments, fallback text and launch context. Foreground only |
| `updateCommandMetadata` | Yes | The subtitle in search results, up to 200 characters, kept until reset or uninstall |
| `openExtensionPreferences`, `openCommandPreferences` | Yes | Both open the same screen |
| `popToRoot` | Yes | Returns to search and shows the last HUD. A no-view command finishes first |
| `closeMainWindow` | Partial | The palette stays open so you can see the result: closing it would end the command. `popToRootType: Immediate` returns to search |
| `clearSearchBar` | Yes | List and Grid |
| `Clipboard`, `Action.Paste` | Partial | Text only, and only the current item: a file, HTML without text, or an older item (`offset`) fails. `concealed` marks copied text as sensitive, so Droidcast does not save it as a clip; `paste` ignores it. Reading works only while Droidcast is on screen. `paste` and `Action.Paste` put text into the app behind Droidcast [once you turn that on](PASTE-INTO-APP.md#extensions), without a question after your own action and after one otherwise. With it off they offer a copy. Once per run |
| `getSelectedText` | Partial | Only [text you select or share and approve](REVIEWED-TEXT-INPUT.md) |
| `getPreferenceValues`, `environment` | Yes | `environment.canAccess` is true only for `AI`, while a provider is set up |
| `AI.ask`, `useAI` | Partial | Through [the provider you set up](EXTENSION-AI.md), after you agree for that extension. Streaming, `signal` and `creativity` work. Always your chosen model, whatever `model` says |
| `fetch`, `http`, `https` | Partial | HTTPS only, 8 MB replies, no streaming. Eight requests run at once and 256 more wait, each for up to 45 seconds. Answers arrive unpacked: Android chooses the compression, whatever `Accept-Encoding` says. `XMLHttpRequest` is absent, as in Node, so libraries such as axios use `http`. After a redirect to another host, headers that can hold a key stay behind |
| `net` | Partial | `isIP`, `isIPv4` and `isIPv6`. No sockets |
| `fs` | Partial | The extension's own package (read) and data folder. 64 open file descriptors for each command, closed with it. No permissions or `watch` |
| `SharedArrayBuffer` | Yes | The type and its memory. `Atomics.wait` needs a time limit, and keeps the processor busy while it waits |
| `crypto` | Partial | Hashes, HMAC, PBKDF2, AES-CBC/ECB, random values. No GCM or public keys. PBKDF2 stops at 1024 bytes and 2,000,000 rounds in all, and ends with the command |
| `os` | Partial | `cpus` and fixed values |
| Views, forms and actions | Partial | Tracked in [#6](https://github.com/moikdev/droidcast/issues/6) |
| `WebSocket`, `ws` | Partial | `wss://` only, with the certificate checks `fetch` uses. 8 MB a message, 8 open connections for each command, no compression, and no system HTTP proxy. They close with the command |
| `zlib` | Partial | gzip, deflate and raw deflate both ways, and Brotli decoding. 16 MB in and out. Options such as `level` are ignored and streams work in one piece. No Brotli encoding |
| `dns` | Missing | Possible later |
| `launchCommand` with `LaunchType.Background`, and commands with an `interval` | Missing | Possible later. See [Background commands](#background-commands) |
| AI tools (`tools` in `package.json`) | Missing | Droidcast does not offer them to its AI chat |
| `AI.refreshModels`, `AI.experimental_decide`, `Action.CreateSnippet`, `Action.CreateQuicklink`, `Action.ToggleQuickLook` | Missing | The upstream runtime rejects these before they reach Android |
| `MenuBarExtra` | Impossible | Android has no menu bar |
| `child_process`, AppleScript, `runAppleScript` | Impossible | Android does not run other programs for an app |
| `getFrontmostApplication`, `WindowManagement`, `BrowserExtension`, `getFrontmostBrowserTab` | Impossible | Android does not let an app see or move another app's windows |
| `getSelectedFinderItems`, `showInFinder`, `trash` | Impossible | Android has no Finder, shared selection or Trash, and extension files are private to Droidcast |

## What an extension sees when a call fails

A call Droidcast does not support fails with a message naming that API. It does not hang or report success. An asynchronous call rejects its promise and a synchronous one throws.

| Call | Message |
| --- | --- |
| `launchCommand` with `LaunchType.Background` | `launchCommand can only open a command in the foreground on Android. LaunchType.Background is not supported.` |
| `launchCommand` for an extension that is not installed | `owner/name is not installed. Install it from Raycast Store first.` |
| `launchCommand` when you choose **Cancel** | `You chose not to run this command` |
| `launchCommand` when the target needs setup | `Configure the target command from the launcher before launching it here` |
| `Clipboard.paste` when you choose **Cancel** | `You chose not to paste this text` |
| `Clipboard.paste` that needs your answer, with thousands of characters that hide or reorder text | `This text has too many hidden characters to show` |
| `Clipboard.paste` with a file | `Droidcast can paste text, not files` |
| `Clipboard.paste` when nothing was pasted after the palette closed | The message Droidcast shows, such as `Copied. Droidcast does not paste into password fields.` |
| `Clipboard.paste` while pasting is off or not possible | `Clipboard paste into another app is unavailable. Use Copy result instead in Droidcast.` |
| `open` for a file elsewhere on the device | `Extensions can only open files in their own package and data folder` |
| `open` for an `.apk` | `Extensions cannot open Android app packages` |
| `open` for `raycast://extensions/owner/name` | `Droidcast cannot open Raycast links. Look for “name” in Raycast Store.` |
| `open` when no app fits | `No app on this device can open this kind of file` |
| `new WebSocket("ws://…")` | An `error` event with `WebSocket needs a secure wss:// address on Android`, then `close` with code 1006 |
| `zlib.brotliCompressSync` | Throws `zlib brotli is not supported in Tinycast extensions.` |
| `zlib` data that is damaged, too large or needs a preset dictionary | Throws with `code` set to `Z_DATA_ERROR`, `Z_BUF_ERROR`, `ERR_BUFFER_TOO_LARGE` or `Z_NEED_DICT` |
| `getSelectedFinderItems`, `child_process` and the other rows Android receives | `getSelectedFinderItems is not supported on Android`, and a short reason |
| `dns.lookup` and other modules the upstream runtime leaves out | `dns.lookup is not supported in Tinycast extensions (no Node runtime).` |
| `AI.ask` without a provider | `No AI provider is set up. Choose Set up AI in Droidcast.` A bar under the command opens AI settings |
| `AI.ask` when you choose **Cancel** | `You chose not to let this extension use AI` |

`open` also shows its message in the command's footer, because extensions rarely wait for it.

## Launching another extension

Droidcast names both extensions and the command, and says when information goes along. Nothing runs until you choose **Run command**, and it asks every time. The question starts on **Cancel**, so an Enter meant for something else runs nothing. A launch that cannot work, because the target is missing, disabled, desktop-only or not set up, fails without asking. The error tells the first extension whether that extension is installed.

The target starts as a new command with only what the launch carried. Text you approved for the first extension does not go along unless that extension puts it in the launch. The first extension stops: it cannot act after the target starts. If you close it, or the target is updated or removed while the question is open, nothing runs. Going back returns to search, not to the first extension.

## Files and folders

An extension can open a file or folder in its own package or data folder. The app that opens a file gets a read-only `content://` address for that one item. It loses it when it closes the screen that opened the file, or when the extension is uninstalled.

Opening a folder shares more. Android's Files app then lists the extension's whole data folder, or its whole package folder if that is where the folder is, until Droidcast's process ends. In Files you can open or copy anything in it. Files shows up to 1,000 items in each folder, and nobody can change them there. `~/Downloads` and other paths under the home folder are inside the extension's data folder, not the device's Downloads.

Android app packages are refused, because Droidcast may be allowed to install its own updates and an extension must not borrow that.

## Background commands

Raycast runs a command with an `interval` by itself, and `LaunchType.Background` runs one without showing it. Droidcast does neither yet. What Android allows:

- `WorkManager` is the supported way. Its shortest repeat is 15 minutes, so Raycast's `10s`, `1m` or `5m` intervals would become 15 minutes or more. Android picks the exact moment, and waits longer in Doze, in Battery Saver and for apps you rarely open.
- One run may take about 10 minutes. The command needs a `WebView` in Droidcast's own process, which costs memory and start-up time on each run.
- A background run has no screen. It cannot ask questions, open apps or links, sign in, or read the clipboard. Useful results are limited to storage, cache, a command subtitle and, with permission, a notification.
- Exact alarms and a permanent foreground service could run more often. They need special permissions or a permanent notification, and are not meant for this.

A version for Android would offer it for no-view commands only, off until you turn it on for each command, with a visible last-run time.

## Sign-in

1. The command asks to sign in. Droidcast names the site and opens nothing until you choose **Open browser**.
2. The provider's page opens in your browser. Droidcast never sees your password. A **Waiting** question offers to open the page again or cancel. Opening Droidcast again from another app, such as a code generator, keeps the sign-in going: from its icon, the Quick Settings tile, the assistant gesture or its own keyboard shortcut. A shortcut for another command ends it.
3. The provider sends the browser back to `raycast://oauth` or `com.raycast:/oauth`, the addresses these extensions already registered.

Droidcast accepts that redirect only while a sign-in is open, only at its exact address, and only with exactly one matching `state`. It is used once. Anything else shows a short notice, does not open Droidcast and does not disturb the sign-in in progress. The page must use HTTPS, PKCE with S256 and a `state`. Another app could register the same address on Android, which is why PKCE is required: a stolen code is useless without the verifier, which the command sends only to the provider.

Closing the command, cancelling, or 10 minutes without an answer ends the sign-in. So does rotating the device while the browser is open, because Android then restarts the command.

Tokens are encrypted with AES-GCM under an Android Keystore key made for that extension, and the ciphertext is tied to the extension and provider. They are not in Droidcast backups or Android backup, and are not logged. **Sign out** in Raycast Store → Installed deletes them and the key; so does uninstalling. This does not revoke access at the provider, and an extension can keep its own copy of a token in its `LocalStorage` until it is uninstalled.

## App list

Installed apps can say a lot about a person and an extension can use the internet, so the first use asks. The question starts on **Don’t share**, so an Enter meant for something else shares nothing. Calls made together ask once. **Stop sharing app list** in Raycast Store → Installed takes it back. After a sign-in the same button reads **Sign out and stop sharing app list** and does both.

## Questions

An extension decides when a question appears, so it can appear just as you press or tap something else. A key that was already down when the question appeared does not answer it. A question about your app list, about running another extension, or about something destructive also starts on its safe button and ignores the other one for its first half second.

## Checked with Store extensions

Installed from Raycast Store through the app on an Android 16 emulator, without an account:

| Extension | What it uses | Result |
| --- | --- | --- |
| Row Counter | `updateCommandMetadata`, `showHUD`, `LocalStorage` | Add Row counts and its search result shows **Row 1**. It stopped with an error before |
| Two-Factor Authentication Code Generator | `crypto` HMAC, `confirmAlert` | Shows a code for a public example secret, and asks before removing it |
| Globalping | `OAuth.PKCEClient` through `@raycast/utils` | Asks before opening `auth.globalping.io`, ignores a forged redirect, keeps waiting, and stops when cancelled |
| Create Barcode | `zlib` deflate, toast buttons, `open` for a file and a folder | Saves a PNG. **Open File** shows it in Photos and **Open Folder** shows it in Files. It stopped with an error before |
| NumPy Documentation Search | `zlib` inflate | Finds and shows live documentation. It could not load any before |
| Hyperliquid, Markets | `WebSocket` | Prices keep changing while it is open. Its charts are SVG images, which do not show |
| Museum, Pick Color from Screen | `launchCommand` for Color Picker | Asks, then runs **Pick Color**, which fails by itself because it needs a program for Mac or Windows |
| Lorem Ipsum, Lucide Icons Search | `AI.ask`, and `useAI` from `@raycast/utils` | Work with a mock provider, after a question. See [AI for extensions](EXTENSION-AI.md#checked-with-store-extensions) |

Nobody signed in to Globalping, so a real provider finishing the sign-in is not checked. The device tests cover that part with a local provider: exchange, refresh, expiry, wrong state, replay and cancel.

Globalping also needed a Store fix. Extensions published by an organization, such as Linear or Todoist, could not be installed because Droidcast asked for them under their author instead of the organization.

Two more did not get as far as these APIs. Digger offers **Open in Wayback Machine** through the `raycast-cross-extension` helper, but the helper's copy in the Store package stops before it calls `launchCommand`, so nothing happens. Brand Icons stops when it starts, because the upstream runtime has no `diagnostics_channel.tracingChannel`.
