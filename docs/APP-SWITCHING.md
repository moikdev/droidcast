# Switching apps and split screen

What Droidcast can do with other Android apps and their windows, and what Android does not let it do. Tracked in [#16](https://github.com/moikdev/droidcast/issues/16) and [#15](https://github.com/moikdev/droidcast/issues/15).

## What it does

- **Open Application** brings an app back as you left it when it is already open.
- **Open beside another app…** opens two apps in split screen. Choose the second app from the list. The first goes on the right, or at the bottom on an upright phone. If split screen is already open, the new pair replaces it.
- **Restart from first screen** closes the app's open screens and starts it again. Its process may keep running, and anything unsaved in those screens can be lost.
- **App info**, **Notification settings** and **Uninstall…** open Android's own screens. Android asks before it removes an app. Uninstall is not offered for apps that are part of the system.
- **Show app shortcuts** lists the shortcuts an app publishes and runs the one you choose. Android shares these only with the Home app and the selected digital assistant, so Droidcast must be your assistant. Otherwise it explains this and links to the setting.
- **Recently used apps** lists apps used in the last 7 days, newest first. It needs Android's usage access, which is off until you turn it on. With access on, recently used apps also come first in the list of apps to open beside. The times are read only when you open one of these two lists, and are not saved or sent.
- **Show Home screen** leaves every app open and goes to Home.
- Apps in a work profile appear with Android's own label, such as "Work Contacts", and open in that profile. Their notification settings and uninstall are on their app info page. They are not in **Recently used apps**, because Android reports use only for Droidcast's own profile. **Restart from first screen** and **Open beside another app…** are not offered for them.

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
- Split screen usually opens in a few seconds. If a very busy device has not managed it after a minute, each app opens on its own, the second one in front, and a message says so.
- Apps in a private space are never listed, locked or not. Android shows them only to the Home app.
- Shortcuts of a work-profile app can be listed only while the profile is turned on and unlocked. Otherwise Droidcast says so.
- Custom commands can open only apps of your own profile.
- Device makers can change split screen. Only the emulators below were tested.

## Evidence

Captured on Android 16 (API 36) tablet emulators from commit `52991c01`. The phone images use the same emulators at 1080×2340. The *before* image is from `e29e0681`, and the work-profile image is from the earlier commit `5ef09842`. The usage-access images were taken again after their text was corrected. Usage access, the assistant role and the work profile were set up with test commands.

| App actions before | App actions now |
| --- | --- |
| ![Actions before](screenshots/app-switching/before-app-actions.png) | ![Actions now](screenshots/app-switching/tablet-app-actions.png) |

| Choose the second app | Both open in split screen |
| --- | --- |
| ![Second app list](screenshots/app-switching/tablet-pair-picker.png) | ![Settings and Clock side by side](screenshots/app-switching/tablet-split-screen.png) |

| Phone | Phone at 200% font |
| --- | --- |
| ![Phone split screen](screenshots/app-switching/phone-split-screen.png) | ![Phone split screen at 200% font](screenshots/app-switching/phone200-split-screen.png) |

| Palette over an open split | Recently used apps |
| --- | --- |
| ![Palette over split screen](screenshots/app-switching/tablet-palette-over-split.png) | ![Recently used apps](screenshots/app-switching/tablet-recent.png) |

| App shortcuts with the assistant role | Without it |
| --- | --- |
| ![Settings shortcuts](screenshots/app-switching/tablet-shortcuts.png) | ![Assistant role explained](screenshots/app-switching/tablet-shortcuts-role.png) |

| Usage access off | Work-profile app |
| --- | --- |
| ![Usage access explained](screenshots/app-switching/tablet-usage-off.png) | ![Work Contacts](screenshots/app-switching/tablet-work-app.png) |

`AppSwitchingDeviceTest` covers returning to an open app, restarting it, missing and disabled apps, usage access given and taken away, the system screens, shortcuts with and without the assistant role, a work-profile copy of an app, and split screen from Home and over an existing split. Its two split-screen tests also pass at phone size.
