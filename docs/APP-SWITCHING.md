# Switching apps and split screen

What Droidcast can do with other Android apps and their windows, and what Android does not let it do. Tracked in [#16](https://github.com/moikdev/droidcast/issues/16) and [#15](https://github.com/moikdev/droidcast/issues/15).

## What it does

- **Open Application** brings an app back as you left it when it is already open.
- **Open beside another app…** opens two apps in split screen. Choose the second app from the list. The first goes on the right, or at the bottom on an upright phone. If split screen is already open, the new pair replaces it.
- **Restart from first screen** closes the app's open screens and starts it again. Its process may keep running, and anything unsaved in those screens can be lost.
- **App info**, **Notification settings** and **Uninstall…** open Android's own screens. Android asks before it removes an app. Uninstall is not offered for apps that are part of the system.
- **Show app shortcuts** lists the shortcuts an app publishes and runs the one you choose. Android shares these only with the Home app and the selected digital assistant, so Droidcast must be your assistant. Otherwise it explains this and links to the setting.
- **Recently used apps** lists apps used in the last 7 days, newest first. It needs Android's usage access, which is off until you turn it on. The times are read when you open the list and are not saved or sent. With access on, recently used apps also come first in the list of apps to open beside.
- **Show Home screen** leaves every app open and goes to Home.
- Apps in a work profile appear with Android's own label, such as "Work Contacts", and open in that profile. Their notification settings and uninstall are on their app info page.

An app that is uninstalled or disabled leaves the list at once. If it disappears between searching and opening, Droidcast says it is no longer available and keeps the palette open.

## Upstream actions with no Android equivalent

| Tinycast | On Android |
| --- | --- |
| Running dot | Android does not tell apps what else is running. Droidcast shows when an app was last used and never calls it running |
| Quit, Force Quit, Quit All | An app cannot stop another app. App info has Android's **Force stop** button |
| Hide, Hide Others, Show Desktop | **Show Home screen** is the nearest action. Android has no hidden state for apps |
| Restart Application | **Restart from first screen** restarts the app's screens, not its process |
| Switch Windows | Android does not share the list of open windows. **Recently used apps** is the nearest action |

## Upstream window commands

All 39 commands in Tinycast's `WindowCommand.swift` were checked.

| Commands | On Android |
| --- | --- |
| Left, Right, Top and Bottom Half | Partial. **Open beside another app…** gives each app one half. Android chooses side by side or stacked from the screen's shape. An app cannot move a window that is already open |
| Quarters, fourths, thirds, center sizes (13) | Not possible. Android gives apps no way to set the divider or place a third window |
| Maximize, Toggle Fullscreen | Opening an app that is not in the split shows it full screen. There is no action for the window in front |
| Almost Maximize, Reasonable Size, Maximize Height or Width, Center, Larger, Smaller, Restore, the 8 moves | Not possible for another app's window |
| Next and Previous Display, Next and Previous Space | Not possible. Android has no Spaces, and moving another app's window between displays is reserved for the system |

**Launch bounds.** Android honors a requested window size only on devices with freeform windows. The test emulators do not have them: a requested 900×700 window opened full screen. No sized-window action is offered, because it could not be tested.

**Window layouts.** Opening two apps together is the only part of Tinycast's saved layouts that works. Pairs are not saved.

**Recents and Android's split-screen toggle.** Only an accessibility service can trigger these. Droidcast's service tells you it is for keyboard shortcuts, and people turned it on for that. Using it to control windows would go beyond what they agreed to, so it is not used here.

## Limits

- Opening two apps together needs Android 12L or later on a device with split screen. On older versions Droidcast says so.
- On a phone, an app that does not allow resizing cannot be in split screen. Droidcast then opens that app alone. Large screens put it in split screen anyway.
- Android hides apps in a locked private space, so they are not listed.
- Device makers can change split screen. Only the emulator below was tested.
