# Calculator colors and exchange rates

Type a color or a currency conversion in the launcher and the answer appears above the results. Part of [#13](https://github.com/moikdev/droidcast/issues/13). Behavior follows Tinycast's calculator, clipboard color and currency code.

## Colors

`#FF5733`, `#0f0`, `#0f08`, `#FF573380`, `FF5733`, `rgb(255, 87, 51)`, `rgb(0 255 0 / 0.5)`, `hsl(11, 100%, 60%)` and `oklch(68% 0.21 33.7)` show a swatch with the color in every notation. Translucent colors sit on a checkerboard.

- Enter copies hex, with alpha when the color has any. Actions copies any of the notations shown.
- Hue and saturation keep one decimal. `oklch()` is rounded, so converting it back can differ slightly. An `oklch()` color outside sRGB is shown as the nearest value in each channel.
- Other notations, such as `hwb()`, `lab()`, color names, `turn` and `none`, have no card.
- Without `#`, only six digits that mix letters and numbers count. `645075` may be a code and `facade` is a word. Tinycast also accepts all-letter values such as `facade`; Droidcast asks for the `#`.
- `#` also searches notes. For letters only, such as `#add`, notes with that word in their title stay first. For anything else, such as `#2024`, notes whose title begins with it do.

## Currency and crypto

`100 usd in eur`, `€20 to idr`, `eur to usd`, `100 usd eur`, `10k usd to jpy`, `$2M to eur`, `13 million idr to usd`, `2*50 usd to eur` and `0.5 btc to idr` all work, with codes, signs or names. There are 158 currencies and 21 coins, plus `sats`. The 158 include gold and silver, priced per troy ounce, and the IMF's special drawing rights.

- A word several countries share means the one Tinycast picks: `dollars` is USD, `pounds` is GBP. `krona` is left unassigned. `$100 cad` has no answer, because it is how 100 Canadian dollars are written; `$100 to cad` converts US dollars. `£100 egp` and `¥100 cny` work the same way.
- Amounts use a dot for decimals and may use commas for thousands, whatever the device language.
- Answers have two decimals, or four significant digits below 1. Coins have up to eight decimals, and four significant digits below 0.00001. The copied amount has no thousands separators.
- Copy Calculation gives `100 USD to EUR = 93.47 EUR`.

### Where rates come from

| Rates | Source | Reused for |
| --- | --- | --- |
| Currencies and POL | [Frankfurter](https://frankfurter.dev), daily reference rates from central banks and other official sources | 24 hours |
| Other coins | [CoinLore](https://www.coinlore.com), market prices in US dollars | 1 hour |

Neither needs a key. Frankfurter's site allows use in products and encourages caching, and asks for no credit but appreciates it. CoinLore's API page allows mobile apps and asks for a visible link, given here and in the [notices](../NOTICE.md), and it is named above each answer that uses it. Both were read on 2026-12-23. Tinycast uses its own server at `tinycast.dev`; Droidcast does not send its users there.

Above each answer is the source and the date the source gives. If two rates have different dates, the older one is shown.

- A request is made only after you type a conversion that needs rates, and only when the saved ones are missing or too old. There is no background refresh.
- Each request asks for the same fixed list. It never contains the amount, the currencies or your search. As with any web request, the source can see your IP address.
- HTTPS only, no redirects, five seconds to connect or read, ten seconds in all, 256 KB at most. An incomplete, malformed, negative or zero rate is dropped, and so is one dated more than a day ahead. A broken response, or one with fewer than half of the saved rates, never replaces them.
- If an update fails, the card says **Couldn't update** and shows the saved rates with their date. With nothing saved it says so and offers **Try again**. Otherwise it tries by itself at the next check, after at least a minute when offline or 30 minutes when the source is at fault.
- The age of the rates is checked when you type and when you return to Droidcast. A card left on screen does not change by itself.
- Rates are kept in the app's cache, which Android may clear. They are not in backups.

Rates are for reference. A bank, card or exchange will charge something different.

## Not implemented

- Arithmetic between currencies (`$10 + €5`), a conversion inside a longer calculation, and rates such as `25 USD/hr to EUR/hr`.
- A bare amount such as `100 usd` stays a search. Tinycast converts it to your region's currency.
- **Put Answer in Search Bar** is turned off for money and not offered for colors.
- BSV, LUNA and CLF, which neither source prices.
- Color swatches on saved clips.

## Seen on Android

Real captures from an API 36 tablet emulator (`Tinycast_Tablet_API_36_B`), debug build of `f5771242`, with live rates. Phone captures use the same emulator at 1080×2340 and 420 dpi. For the saved-rates capture, the cached download time was set back 25 hours by hand and airplane mode was on.

| Color | Currency | Coin |
| --- | --- | --- |
| ![Color card](screenshots/calculator-colors-rates/tablet-color.png) | ![Currency conversion](screenshots/calculator-colors-rates/tablet-currency.png) | ![Coin conversion](screenshots/calculator-colors-rates/tablet-crypto.png) |

| Offline, saved rates | Offline, nothing saved | After Try again |
| --- | --- | --- |
| ![Saved rates with their date](screenshots/calculator-colors-rates/phone-saved.png) | ![Plain error](screenshots/calculator-colors-rates/phone-offline.png) | ![Rates loaded](screenshots/calculator-colors-rates/phone-retried.png) |

| Phone, translucent color | Phone, 200% font, color | Phone, 200% font, coin |
| --- | --- | --- |
| ![Translucent color](screenshots/calculator-colors-rates/phone-color.png) | ![Color at 200%](screenshots/calculator-colors-rates/phone200-color.png) | ![Coin at 200%](screenshots/calculator-colors-rates/phone200-crypto.png) |
