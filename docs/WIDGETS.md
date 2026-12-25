# Launcher widgets

An optional row of up to four cards above the results. Tracked in [#194](https://github.com/moikdev/droidcast/issues/194).

Run **Manage widgets**, or open Settings and choose **Widgets**, to add the first card. With no cards, or with the row switched off, it takes no space. The row appears only when the search is empty and the category is All. The first typed character, even a space, removes it.

| Card | Shows | Enter or tap |
| --- | --- | --- |
| World Clocks | Up to twelve cities, with the weekday when it differs from yours, or +1 or −1 on a narrow card | Copies the time |
| Weather | The next hours for one city, on up to four pages: 4 hours on the narrowest card, up to 36 on a full-width one | Turns the page, or opens Settings when no city is chosen |
| Now Playing | Title, artist and artwork from the app that is playing | Plays or pauses |
| Agenda | The next 12 events within 7 days, three at a time, without the one the meeting row already shows. A narrow card puts the time under the title and shows two at a time | Enter opens the first event shown, a tap the one you touch |
| Notes | Your 12 newest notes, three at a time | Enter opens the first note shown, a tap the one you touch. With no notes, both create one |
| AI Chat | The 12 chats used last, three at a time, with their age unless the card is narrow | Enter opens the first chat shown, a tap the one you touch. With no saved chats, both start a chat, or open AI setup if it is not set up |
| Memory | Memory in use and the last minute | Opens app settings |
| Network | Download and upload speed and the last minute | Opens Wi-Fi settings |

## Keys and touch

- A fresh **Up** from the first result reaches the row. Holding Up stops at the first result. **Left** and **Right** move between cards, and **Down** returns to the results.
- **Enter** runs the card. **Ctrl+K** opens its actions: pages, move, width and remove. **Ctrl++** and **Ctrl+−** make the selected card wider or narrower.
- Tap a card to run it, or hold it for the same actions. Rows on the Agenda, Notes and AI Chat cards are lower than 48 dp; the actions list the same items at full size. TalkBack opens the first item, and the others from the actions. TalkBack reads each card's contents once and says whether it is selected.
- The first result stays selected when the palette opens.
- Widths use Tinycast's twelve tracks: one card is full width, two are 25% to 75%, three are 25% to 50%, and four are 25% each. When a card would be narrower than 170 dp, scaled with the text size, the row scrolls sideways instead.

## What each card may use

A card never turns on its own source. Work stops when you type, choose a category, switch the row off or leave the palette.

- **Weather** sends nothing until you choose a city. Android's geocoder looks up the name, so the device's geocoding provider sees the text you search for. A device without a geocoder says so. Droidcast then asks [MET Norway](https://api.met.no/) over HTTPS for the city's coordinates rounded to three decimals. It keeps one forecast, waits at least three hours and until the service's own expiry, and asks only for changes after that. The request names the app, its version and this repository.
- **Now Playing** needs notification access, because Android protects other apps' media sessions with it. Settings explains this and opens the Android page. Droidcast disconnects its listener as soon as Android starts it and does not read notifications. Newer Android versions may block this access for apps installed outside a store until you allow restricted settings in App info.
- **Agenda** reads events only when you have turned on Droidcast's calendar. It never asks for calendar access itself.
- **Notes** and **AI Chat** read what Droidcast has already saved and send nothing. **Hide titles** in Settings, Widgets makes both cards show only a count.
- **Memory** and **Network** read Android's own counters and need no permission.

Weather data is from MET Norway under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The card and its settings name the source, and `NOTICE.md` records it.

## Backup

The layout, the on/off switch and the clock cities travel with **Pins and aliases**. The weather city, the forecast, **Hide titles** and notification access do not. See [backup details](BACKUP.md#launcher-widgets).

The layout, the switch, the clock cities, the weather city and **Hide titles** are not in the [settings file](SETTINGS-FILE.md).

## Adding another card

Append one `WidgetKind` to `widgetKinds` in `Widgets.kt`:

```kotlin
WidgetKind("timer", "Timer", "See running timers.", "clock", { TimerSettings(it) }) { timerFace(it) }
```

The row, keys, actions, Settings page and backup read that list. The settings block is optional. `timerFace` returns a `WidgetFace` with the spoken description, at least one action (the first is Enter) and the card's content. Put loading inside `WhileShown { }` so that it stops with the row. If the feature is off, return a `WidgetStatus` and an action that opens the feature's own settings. A layout that names a card this build lacks drops only that card.

## Limits

- Weather hours are relative (Now, +1 h) because Android's geocoder does not return a time zone.
- A VPN can make Android count the same traffic twice, so Network can read high.
- Now Playing shows one session, preferring the one that is playing.

## Not implemented

- **CPU:** current Android versions do not let ordinary apps read total processor use.
- **Flight Tracker:** Tinycast uses its own service. No general keyless source was found that Droidcast may use.
- **AI Usage, extension widgets, the compact palette's row, and the live preview in Settings.**

## Verified on Android

Real captures from debug builds on API 36 emulators. The three rows of cards are from `155857d1` on `Tinycast_Tablet_API_36_B`. The Now Playing track is from `e6dcc549` on the same emulator, and the rest are from `9bbd2cb5` on `Tinycast_Tablet_API_36_C`. Phone captures use the same emulators at 1080×2340 and 420 dpi.

The cards were added in Settings, the city came from Android's geocoder, and the forecast from MET Norway. Offline captures used airplane mode. The track is a media session created by the device test.

| Before, or with no cards | With four cards |
| --- | --- |
| ![Palette without widgets](screenshots/widgets/tablet-before.png) | ![Row of four cards](screenshots/widgets/tablet-row.png) |

| Card selected by keyboard | Weather with no connection |
| --- | --- |
| ![Selected Weather card](screenshots/widgets/tablet-selected.png) | ![Offline Weather card](screenshots/widgets/tablet-offline.png) |

| Phone | Card actions | Phone, 200% font | Now Playing without access |
| --- | --- | --- | --- |
| ![Phone row](screenshots/widgets/phone-row.png) | ![Phone actions](screenshots/widgets/phone-actions.png) | ![Row at 200%](screenshots/widgets/phone200-row.png) | ![Needs access](screenshots/widgets/phone200-needs-access.png) |

| Widgets page | City found | City search with no connection |
| --- | --- | --- |
| ![Settings](screenshots/widgets/tablet-settings.png) | ![Oslo found](screenshots/widgets/tablet-weather-found.png) | ![Search error](screenshots/widgets/tablet-search-offline.png) |

| Now Playing with a test session | Access explained, 200% font |
| --- | --- |
| ![Test track](screenshots/widgets/tablet-now-playing.png) | ![Access explanation](screenshots/widgets/phone200-settings-access.png) |

| Agenda, Notes and AI Chat | Titles hidden |
| --- | --- |
| ![Events, notes and chats](screenshots/widgets/sources.png) | ![Counts only](screenshots/widgets/sources-hidden.png) |

| Calendar and AI not set up | Light |
| --- | --- |
| ![Setup prompts](screenshots/widgets/sources-setup.png) | ![Light cards](screenshots/widgets/sources-light.png) |

| Agenda on a narrow card, phone | Phone, 200% font |
| --- | --- |
| ![Two events with their times under the titles](screenshots/widgets/agenda-phone.png) | ![The same card at 200%](screenshots/widgets/agenda-phone200.png) |

The events, notes and chats in these six are owned samples. The notes were typed in the app; the events were added to a local test calendar and the chats to the app's database.

| Selected card after Ctrl++ (from 50% to 67%) |
| --- |
| ![Wider Memory card](screenshots/widgets/tablet-width-key.png) |

On the Android 8 phone emulator (API 26) the widget tests pass and the row draws correctly. Its DNS could not find MET Norway while the app was open, so the card showed its offline message there. A live forecast in the app was seen only on API 36.
