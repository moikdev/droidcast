# Launcher widgets

An optional row of up to four cards above the results. Tracked in [#194](https://github.com/moikdev/droidcast/issues/194).

Run **Manage widgets**, or open Settings and choose **Widgets**, to add the first card. With no cards, or with the row switched off, it takes no space. The row appears only when the search is empty and the category is All. The first typed character, even a space, removes it.

| Card | Shows | Enter or tap |
| --- | --- | --- |
| World Clocks | Up to twelve cities, with the day when it differs from yours | Copies the time |
| Weather | The next 48 hours for one city | Turns the page, or opens Settings when no city is chosen |
| Now Playing | Title, artist and artwork from the app that is playing | Plays or pauses |
| Memory | Memory in use and the last minute | Opens app settings |
| Network | Download and upload speed and the last minute | Opens Wi-Fi settings |

## Keys and touch

- A fresh **Up** from the first result reaches the row. Holding Up stops at the first result. **Left** and **Right** move between cards, and **Down** returns to the results.
- **Enter** runs the card. **Ctrl+K** opens its actions: pages, move, width and remove.
- Tap a card to run it, or hold it for the same actions. TalkBack reads each card's contents once and says whether it is selected.
- The first result stays selected when the palette opens.
- Widths use Tinycast's twelve tracks: one card is full width, two are 25% to 75%, three are 25% to 50%, and four are 25% each. When a card would be narrower than 160 dp, scaled with the text size, the row scrolls sideways instead.

## What each card may use

A card never turns on its own source. Work stops when you type, choose a category, switch the row off or leave the palette.

- **Weather** sends nothing until you choose a city. Android's geocoder looks up the name, so the device's geocoding provider sees the text you search for. A device without a geocoder says so. Droidcast then asks [MET Norway](https://api.met.no/) over HTTPS for the city's coordinates rounded to three decimals. It keeps one forecast, waits at least three hours and until the service's own expiry, and asks only for changes after that. The request names the app, its version and this repository.
- **Now Playing** needs notification access, because Android protects other apps' media sessions with it. Settings explains this and opens the Android page. Droidcast disconnects its listener as soon as Android starts it and does not read notifications. Newer Android versions may block this access for apps installed outside a store until you allow restricted settings in App info.
- **Memory** and **Network** read Android's own counters and need no permission.

Weather data is from MET Norway under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The card and its settings name the source, and `NOTICE.md` records it.

## Backup

The layout, the on/off switch and the clock cities travel with **Pins and aliases**. The weather city, the forecast and notification access do not. See [backup details](BACKUP.md#launcher-widgets).

## Adding another card

Append one `WidgetKind` to `widgetKinds` in `Widgets.kt`:

```kotlin
WidgetKind("agenda", "Agenda", "See your next event.", "calendar", { AgendaSettings(it) }) { agendaFace(it) }
```

The row, keys, actions, Settings page and backup read that list. The settings block is optional. `agendaFace` returns a `WidgetFace` with the spoken description, at least one action (the first is Enter) and the card's content. Put loading inside `WhileShown { }` so that it stops with the row. If the feature is off, return a `WidgetStatus` and an action that opens the feature's own settings. A layout that names a card this build lacks drops only that card.

## Limits

- Weather hours are relative (Now, +1 h) because Android's geocoder does not return a time zone.
- A VPN can make Android count the same traffic twice, so Network can read high.
- Now Playing shows one session, preferring the one that is playing.

## Not implemented

- **CPU:** current Android versions do not let ordinary apps read total processor use.
- **Flight Tracker:** Tinycast uses its own service. No general keyless source was found that Droidcast may use.
- **Agenda, Notes and AI Chat:** these belong to [#172](https://github.com/moikdev/droidcast/issues/172), [#173](https://github.com/moikdev/droidcast/issues/173) and [#178](https://github.com/moikdev/droidcast/issues/178) and can be registered once those merge. The switch that hides their titles belongs with them.
- **AI Usage, extension widgets, the compact palette's row, Ctrl+plus and Ctrl+minus for width, and the live preview in Settings.**
