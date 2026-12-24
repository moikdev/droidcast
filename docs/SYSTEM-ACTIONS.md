# System actions

Android versions of Tinycast's system actions. Tracked in [#201](https://github.com/moikdev/droidcast/issues/201).

Each action is a palette command. It works with search, aliases, pins, usage ranking and recorded shortcuts, and its id is stored in backups like any other command id. In the [settings file](SETTINGS-FILE.md) its shortcut and alias are under `systemActions.actions`. A `droidcast://` link to an action asks before it runs, unless you chose to always allow that link. Messages state what Droidcast read back from Android, not what it asked for.

## Every Tinycast action

| Tinycast action | Droidcast | How, or why not |
| --- | --- | --- |
| Play / Pause | Works | Sends Android's media key. Says **Paused** or **Playing** only when media sound on this device really stopped or started. Otherwise it says that there is no sound on this device yet, or that sound is still playing. |
| Next Track, Previous Track | Works | Sends the media key. Android does not tell ordinary apps which player got it, so the message says **Sent**, and adds when nothing is playing on this device. |
| Turn Volume Up, Turn Volume Down | Works | Tinycast's 5% grid from the nearest line, on Android's own steps. Most devices have fewer steps than 20, so each press moves at least one. The palette stays open. |
| Set Volume… | Works | Asks for a whole number from 0 to 100. |
| Set Volume to 0, 25, 50, 75, 100% | Works | Goes to the closest step and says so, for example **Volume 53%, the closest step to 50%**. |
| Toggle Mute | Works | Mutes media sound only, not calls, alarms or ringtones. |
| Lock Screen | Works, Android 9 or later | Through the opt-in **Droidcast app actions** accessibility service. Not listed on Android 8, which has no such action. |
| Sleep, Sleep Displays | Replaced by **Lock screen** | It turns the screen off. Android has no separate sleep for apps. |
| Restart, Shut Down | Replaced by **Power menu** | Opens Android's own menu through the same service. Nothing happens until you choose there. |
| Show Desktop | Separate | **Show Home screen** is part of [app switching](https://github.com/moikdev/droidcast/pull/180). |
| Dismiss Notifications | Works | Needs notification access. See below. |
| Toggle Bluetooth | Replaced by **Bluetooth settings** | Since Android 13 an app cannot turn Bluetooth on or off directly. Android's request to turn it on would need another permission and has no counterpart for turning it off. |
| Toggle System Appearance | Replaced by **Display settings** | Dark theme is on that page. Changing it needs a permission reserved for system apps. |
| Show Screen Saver | Replaced by **Screen saver settings** | Android gives apps no public way to start a screen saver. |
| Eject All Disks | Replaced by **Storage settings** | Unmounting storage is reserved for system apps. |
| Toggle Microphone Mute | Not included | Android has a call for this, and on the emulator Android reported the microphone as muted for the whole system. The emulator's microphone is silent, though, so it could not be shown that other apps stop hearing. A wrong "muted" is a privacy problem, so it is left out until it is tested on a real device. |
| Log Out | Not possible | Android has no log out for apps to start. |
| Open Trash, Empty Trash | Not possible | Android has no shared trash. Each app keeps its own. |
| Quit All Applications | Not possible | An app cannot close other apps. |
| Hide All Apps Except Frontmost, Unhide All Hidden Apps | Not possible | Android apps have no hidden state. |
| Toggle Stage Manager, Toggle Hidden Files | Not possible | These are macOS features. |

**Toggle Do Not Disturb** is an addition that Tinycast does not have. It was asked for in #201.

## Access

Nothing is requested until you run the action. Then Droidcast explains the access and opens Android's page for it. If the access is refused or removed later, the same explanation comes back.

- **Lock screen and Power menu** use the service that [Search app actions](MENU-SEARCH.md) uses. That service can read the screen, and does so only for Search app actions and, if you turned it on, for [pasting](PASTE-INTO-APP.md). These two actions make one request to Android and read nothing.
- **Toggle Do Not Disturb** uses Android's Do Not Disturb access, which newer versions call Modes access. It keeps your exceptions. Since Android 15 an app can end only the Do Not Disturb it started itself. If something else turned it on, Droidcast says that it is still on.
- **Dismiss notifications** needs notification access for **Droidcast dismiss notifications**. The access of the Now Playing card is separate, and neither turns the other on. Android grants this access only together with reading notifications. To keep that small, Droidcast disconnects as soon as Android connects it. It reconnects only while the command runs, checks whether each notification can be cleared, clears them and disconnects. It does not look at their text, and saves, logs and sends nothing. Android's notification access also includes Do Not Disturb access.

## Recorded shortcuts

A shortcut pressed in another app runs the action without opening the palette, so a video is not paused. Pressed while a form is open in Droidcast, it keeps the form and what you typed. The result shows in Android's volume panel or a short message. Set volume, and any action that still needs access, open the palette. While the screen is locked, only media and volume shortcuts work.

## Limits

- Volume is media volume on this device. A TV or speaker you cast to has its own, and Droidcast cannot see whether it is playing. The media keys may still work there.
- On a device with a fixed volume Droidcast says that it cannot change it. If Android's hearing-protection limit holds the volume back, the message gives the level that was kept. Neither could be tested on the emulator.
- Lock screen locks as your Android settings say. With no screen lock it only turns the screen off.
- Tested on emulators only: no physical device, manufacturer power menu or TalkBack.

## Captures

[Real app captures](screenshots/system-actions/) on an Android 16 tablet emulator, at phone size and at phone size with 200% font. The `before-*` files show the same searches without this feature.
