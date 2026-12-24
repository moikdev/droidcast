# Extension host APIs

What a Raycast extension can ask Droidcast to do, tracked in [#7](https://github.com/moikdev/droidcast/issues/7). The list compares every host call the unchanged upstream runtime makes (`third_party/tinycast-runtime/src`) and the public `@raycast/api` surface with the Android host. It describes the host only: an extension that installs, or uses only "yes" rows, is still untested until someone runs it.

| API | Android | Notes |
| --- | --- | --- |
| `OAuth.PKCEClient` | Yes | See [Sign-in](#sign-in) |
| `LocalStorage` | Yes | 4 MB for each extension |
| `Cache` | Yes | 4 MB for each extension, names included. A write that does not fit first drops entries of the extension's other caches, then the oldest writes of its own. Two `Cache` objects made in one run do not see each other's writes |
| `confirmAlert`, `Alert` | Partial | A native question. `icon` is ignored and `rememberUserChoice` asks every time |
| `showHUD`, `showToast`, `Toast` | Partial | Text in the command's footer. Toast action buttons are not shown |
| `getApplications`, `getDefaultApplication` | Partial | Launchable apps, after you agree once. `bundleId` and `path` are the package name. Lookup by target works for web links, not files |
| `open`, `Action.OpenWith` | Partial | Web, `mailto:` and `geo:` links, an installed app, or a link in a named app. Not files or `raycast://` links. Only while Droidcast is on screen |
| `launchCommand` | Partial | [Another command of the same extension](EXTENSION-COMMAND-HANDOFF.md), in the foreground |
| `updateCommandMetadata` | Yes | The subtitle in search results, up to 200 characters, kept until reset or uninstall |
| `openExtensionPreferences`, `openCommandPreferences` | Yes | Both open the same screen |
| `popToRoot` | Yes | Returns to search and shows the last HUD. A no-view command finishes first |
| `closeMainWindow` | Partial | The palette stays open so you can see the result: closing it would end the command. `popToRootType: Immediate` returns to search |
| `clearSearchBar` | Yes | List and Grid |
| `Clipboard` | Partial | Text only, and only the current item: a file, HTML without text, or an older item (`offset`) fails. `concealed` marks the text as sensitive, so Droidcast does not save it as a clip. Reading works only while Droidcast is on screen. `paste` offers a copy instead: Android has no paste into another app |
| `getSelectedText` | Partial | Only [text you select or share and approve](REVIEWED-TEXT-INPUT.md) |
| `getPreferenceValues`, `environment` | Yes | `environment.canAccess` is always false |
| `fetch`, `http`, `https` | Partial | HTTPS only, 8 MB replies, no streaming |
| `fs` | Partial | The extension's own package (read) and data folder. No file descriptors, permissions or `watch` |
| `crypto` | Partial | Hashes, HMAC, PBKDF2, AES-CBC/ECB, random values. No GCM or public keys. PBKDF2 stops at 1024 bytes and 2,000,000 rounds in all, and ends with the command |
| `os` | Partial | `cpus` and fixed values |
| Views, forms and actions | Partial | Tracked in [#6](https://github.com/moikdev/droidcast/issues/6) |
| `WebSocket`, `zlib`, `dns` | Missing | Possible later. Android has no built-in WebSocket client |
| `launchCommand` for another extension or in the background | Missing | Possible later, with a question first |
| `AI`, `Action.CreateSnippet`, `Action.CreateQuicklink`, `Action.ToggleQuickLook` | Missing | The upstream runtime rejects these before they reach Android |
| `MenuBarExtra`, background refresh | Impossible | Android has no menu bar |
| `child_process`, AppleScript, `runAppleScript` | Impossible | Android does not run other programs for an app |
| `getFrontmostApplication`, `WindowManagement`, `BrowserExtension`, `getFrontmostBrowserTab` | Impossible | Android does not let an app see or move another app's windows |
| `getSelectedFinderItems`, `showInFinder`, `trash` | Impossible | Android has no Finder, shared selection or Trash, and extension files are private to Droidcast |

A call Droidcast does not support fails with a message naming that API, such as `getSelectedFinderItems is not supported on Android`. It does not hang or report success.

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

An extension decides when a question appears, so it can appear just as you press or tap something else. A key that was already down when the question appeared does not answer it. A question about your app list, or about something destructive, also starts on its safe button and ignores **Share app list** or the destructive button for its first half second.

## Checked with Store extensions

Installed from Raycast Store through the app on an Android 16 emulator, without an account:

| Extension | What it uses | Result |
| --- | --- | --- |
| Row Counter | `updateCommandMetadata`, `showHUD`, `LocalStorage` | Add Row counts and its search result shows **Row 1**. It stopped with an error before |
| Two-Factor Authentication Code Generator | `crypto` HMAC, `confirmAlert` | Shows a code for a public example secret, and asks before removing it |
| Globalping | `OAuth.PKCEClient` through `@raycast/utils` | Asks before opening `auth.globalping.io`, ignores a forged redirect, keeps waiting, and stops when cancelled |

Nobody signed in to Globalping, so a real provider finishing the sign-in is not checked. The device tests cover that part with a local provider: exchange, refresh, expiry, wrong state, replay and cancel.

Globalping also needed a Store fix. Extensions published by an organization, such as Linear or Todoist, could not be installed because Droidcast asked for them under their author instead of the organization.
