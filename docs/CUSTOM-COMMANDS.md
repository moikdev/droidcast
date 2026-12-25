# Custom commands

Give something you often do in another app its own name, then run it from search, a pin, an alias or a keyboard shortcut. Tracked in [#32](https://github.com/moikdev/droidcast/issues/32).

- **Create a custom command** opens the editor. **Search custom commands** lists the whole library, including commands that are off.
- Actions adds edit, turn off, pin, alias, keyboard shortcut and delete. A command keeps its identity when you edit it, so its pin, alias and shortcut stay.

## What a command can do

| Choice | What Droidcast asks Android to do |
| --- | --- |
| Open an app | Start the app's launcher activity |
| Open an app shortcut | Start a shortcut the app publishes, such as a new event. Android allows this only while Droidcast is your digital assistant, and only since Android 9; otherwise Droidcast says so |
| Send text | `ACTION_SEND` with `text/plain`, to one app or through Android's share sheet |
| Start an intent | Start an activity from an action, data address, package, activity and typed extras (text, int, long, float, double, true/false) |

## Values you fill in

Text, data and extra values accept the [snippet placeholders](SNIPPETS.md#placeholders), except references to other snippets. A command with arguments opens its fields and shows exactly what will run. Clipboard text and the date are read once, when the command opens. If the clipboard text it needs is missing, the command shows what it would do instead of running.

- Each field is filled separately. Text you type is never read as a placeholder, an intent or part of another field.
- A value inserted in the data address is always percent-encoded, so it cannot add a path, query or fragment. The address must start with a fixed scheme.
- An extra keeps its type. `ten` in a whole number is refused before anything starts.

## Safety

- Every way of running a command goes through one check. A command that is off opens a review of what it does and starts nothing.
- **Ask before it runs** shows the final values first. A key still held from the launcher does not answer it.
- Backups never record which commands are on. Commands added by a merge arrive off; replacing the category turns every command off. You turn each one on after reviewing it. Turning one on does not run it. The review spells out characters that hide or reorder text, for example `[U+202E]`. A value over 4,000 characters is cut at first, says so, and opens in full, in parts of 4,000, with **Show all of it**.
- A command cannot name Droidcast as its target, use `file:` addresses, pass on file access, or gain a permission. A send action with a `content:` address is refused, because Android would add read access to it. Droidcast starts activities only.
- When a target is missing, private or needs a permission, the command stays open and says why.

Starting an activity returns at once, so there is no running job to stop. Cancel closes a command before it starts.

## Limits

2,000 commands, 20 extras each, 8,192 characters per data address or extra value, 32,768 characters of text, and 100,000 characters in total once filled in. One command can ask for up to 40 arguments with 200 choices in total.

## Not implemented

- Scripts. Android has no shell for apps to share, and [extensions](EXTENSION-WORKFLOWS.md) already cover sandboxed code. So there is no output window, working folder or Raycast script import either.
- Broadcasts and background services. They give no visible result and many apps leave them unprotected.
- MIME types, intent categories, flags, and list or nested extras.
- Targets that need a permission Droidcast does not hold, such as calling a number or setting a Clock timer.
- Arguments beside the search field, per-command icons, and hiding a command from search while its shortcut works.

## Verified on Android

Real captures from `Tinycast_Tablet_API_36` (API 36), debug build of `2a48577`. Phone captures use the same emulator at 1080×2340 and 420 dpi. Every command shown was made in the app.

| Create | Fill in | Result |
| --- | --- | --- |
| ![Editor with an intent and one argument](screenshots/custom-commands/tablet-editor.png) | ![Argument field](screenshots/custom-commands/tablet-fill.png) | ![Android's app info for Chrome](screenshots/custom-commands/tablet-result.png) |

| Ask before it runs | Could not start | Library with a command that is off |
| --- | --- | --- |
| ![Confirmation](screenshots/custom-commands/tablet-confirm.png) | ![No installed app can handle this action](screenshots/custom-commands/tablet-error.png) | ![Library](screenshots/custom-commands/tablet-library.png) |

| Phone, send text | Phone, off | Phone, app shortcuts without access | Phone, 200% font |
| --- | --- | --- | --- |
| ![Editor](screenshots/custom-commands/phone-editor.png) | ![Review](screenshots/custom-commands/phone-review.png) | ![Explanation](screenshots/custom-commands/phone-shortcut-access.png) | ![Fill in at 200%](screenshots/custom-commands/phone200-fill.png) |

App shortcuts, restore and refused targets are covered by `CustomCommandDeviceTest`. The tests also run on Android 8 (API 26), without the app shortcut case. Not tested: physical devices, a TalkBack session, and Android 9 to 15.
