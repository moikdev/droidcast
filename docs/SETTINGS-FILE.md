# Settings file

Keep Droidcast's settings in one JSON file you can read, edit and carry between devices. Off until you turn it on. Tracked in [#27](https://github.com/moikdev/droidcast/issues/27), after Tinycast's `settings.json`.

Open **Settings → Settings file**, then **Create a file…** or **Use an existing file…**. Android's file chooser decides where it lives. Droidcast keeps read and write access to that one file only.

- **First use.** If the file already has content, Droidcast lists what would change and asks: use the file's settings, or replace the file. Cancel or Back changes nothing and gives up access to that file. If replacing fails, Droidcast's settings still win at the next check.
- **Droidcast → file.** A change in Droidcast is written about a third of a second later.
- **File → Droidcast.** The file is read each time you open or return to Droidcast. It is also read when the app that stores it reports a change. Many do not, including Android's own device storage, so this is not live watching.
- **Turn off** stops both directions and gives up access to the file. The file and your settings both stay.

## The format

```json
{
  "general": { "launcherShortcut": "ctrl+space" },
  "launcher": { "pins": ["calculator", "system:wifi", "app:com.android.chrome/com.google.android.apps.chrome.Main"] },
  "commands": { "builtIn": { "calculator": { "shortcut": "ctrl+alt+c", "alias": "sum" } } },
  "systemSettings": { "panes": { "wifi": { "shortcut": null, "alias": "wlan" } } },
  "applications": { "apps": {} },
  "emoji": { "gridColumns": 8, "favorites": ["grinning", "tada"] }
}
```

| Key | Values |
| --- | --- |
| `general.launcherShortcut` | A shortcut that shows or hides the palette, or `null` |
| `launcher.pins` | Command IDs. Apps start with `app:`, Android settings with `system:` |
| `commands.builtIn`, `systemSettings.panes`, `applications.apps` | One record for each command that has a shortcut or an alias of its own |
| `emoji.gridColumns` | 1 to 10, or `"automatic"` |
| `emoji.favorites` | Emoji names, in order |

- A key you leave out keeps its value. A record you leave out of its map has no shortcut, and its alias goes back to the built-in one. A field you leave out of a record keeps its value, and `null` clears it.
- Shortcuts are written `ctrl+alt+shift+meta+key` and read in any order. `control`, `opt`, `option`, `cmd` and `command` also work. Keys are the character, or `space`, `tab`, `enter`, `keypad-enter`, `backspace`, `delete`, `home`, `end`, `page-up`, `page-down`, `up`, `down`, `left`, `right`, `f1` to `f12`. `double-tap ctrl` and `double-tap left ctrl` work too. `delete` is Android's forward Delete key, unlike in Tinycast's file.
- Comments and trailing commas are not allowed, because the file is strict JSON.

## When something is wrong

- **A bad value** keeps the current setting. The page names the line and the key, and the value stays in the file. The other lines still apply.
- **A file that is not valid JSON** changes nothing. The page names the line. Droidcast does not write to the file until you fix it or choose **Replace the file…**.
- **Unknown keys**, such as Tinycast's Mac settings, are listed and kept.
- **An alias or shortcut that is already taken** is refused, with the name of what holds it.
- **The same setting changed in both places** stops the sync. Both values are shown, and you choose. If either value moves on before you answer, you are asked again. The first question works the same way.
- **A renamed, moved or deleted file, or removed access,** is explained, with buttons to choose the file again or create a new one. Droidcast never creates it again by itself.

Reading keeps your layout exactly. When Droidcast writes, it changes only the settings that moved, but prints the whole file again with two-space indents.

## Earlier settings

While the file is on, Droidcast keeps up to 20 earlier versions on the device: before each change from the file, before each restore, and before changes made in Droidcast (changes within ten minutes count as one). **Restore…** shows what would change first. The list stays after you turn the file off, and is not recorded while it is off. Only restoring from it then still keeps the settings it replaces.

## What never goes in the file

Notes, clips, snippets, quicklinks, recent files and folder access. Pins, aliases and shortcuts of those items and of extension commands also stay on the device. So do extension preferences and passwords, Android permissions, keyboard-service approval, usage ranking, emoji history and its consent, and custom emoji keywords. The code uses an allowlist, so a new setting stays out until it is added. The settings file itself is not part of [backups](BACKUP.md): importing one never turns it on.

Anyone who can edit the file can change these settings, including which shortcut opens which command. It cannot run a command, turn on the keyboard service or grant access.

## Limits

- 1 MB, 5,000 entries for each list or map, 100,000 values in all, 32 levels of nesting, and 10 seconds for each request to the app that stores the file.
- Android documents cannot be swapped atomically. Droidcast checks the file just before it writes and reads it back afterwards. A write that stopped partway is finished at the next check. Until a write is confirmed, Droidcast remembers what it was sending, so its own values are never taken for someone else's edit and a newer change in Droidcast wins. If the app that stores the file opens it for writing only after the 10 seconds are over, Droidcast no longer writes that older text. The file can then be left empty; Droidcast keeps its settings and offers **Replace the file…**. An edit saved by another app in the instant between the check and the write can still be lost.
- Nothing syncs while Droidcast is not running.

## Not implemented

- Tinycast settings that Droidcast does not have, `showInLauncher`, and shortcuts for extension commands.
- Folder search options, because they belong to folder access on this device.
- iCloud-style sync between devices. A file kept in a cloud app can travel, but Droidcast does not merge two devices' files itself.
