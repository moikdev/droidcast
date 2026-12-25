# Money in sums and number formats

Money works in the calculator's sums, percentages, tips, split bills, loans and prices by unit. Numbers are read and written with the separators of your region. Part of [#13](https://github.com/moikdev/droidcast/issues/13).

## Money

| Ask | Answer |
| --- | --- |
| `$10 + $5`, `$100 - 10%`, `$100 / 4` | 15.00 USD, 90.00 USD, 25.00 USD |
| `20% tip on $42`, `$85 + 20% split 3`, `15% tax on $80` | 8.40 USD, 34.00 USD, 92.00 USD |
| `monthly payment on €200,000 at 5% for 30 years`, `$1,000 at 5% for 10 years` | 1,073.64 EUR, 1,628.89 USD |
| `€1.20/l * 40 l`, `$50/hr for 3 hours`, `$60000/year to eur/month` | 48.00 EUR, 150.00 USD, and a price in EUR/mo |
| `$20 + €10`, `5 usd + 5 eur in gbp`, `100 usd to eur + 10%` | In EUR, GBP and EUR, with today's rates |
| `$10 > €9`, `$10 as % of €50` | A comparison and a share |

- A sum of several currencies is in the last one, as in Tinycast. `in gbp` at the end chooses another.
- A number without a currency takes the currency beside it: `$10 + 5` is 15.00 USD.
- Money has two decimals, or four significant digits below 1. A price by unit has up to ten significant digits. The copied amount has no thousands separators.
- `$5 * $3`, `$5 ^ 2` and `$10 + 5 kg` mean nothing and have no answer.
- **Put Answer in Search Bar** works for money, so the next sum can continue from it.

### A bare amount

`$20`, `100 usd`, `1 btc` or `$5/gal` is shown in the currency of your device's region. An amount already in that currency is shown in euros if it is in dollars, and in dollars if it is in euros; in another currency it stays a search. So does an amount when the region has no currency, or when the rates have been loaded and leave one of the two out. `= $20` then shows the amount itself.

Some codes and names are everyday words: `top 10`, `5 try`, `php 8`, `crc 32`, `euro 2024`, `all`, `gold`. They are money only beside another currency, after `to` or `in`, in a sum of two amounts such as `5 won + 3 won`, or after `=`.

### Rates

[Where rates come from](CALCULATOR-COLORS-RATES.md#where-rates-come-from) has not changed, and neither have the two requests, which never contain what you typed. A question that stays in one currency, such as `$10 + $5` or `split $120 between 4`, needs no rates and makes no request. Any other shows the source and the date of its rates above the answer. While they load, when you are offline, when saved rates could not be updated, and when a currency has no rate, the card says so.

A bare foreign amount and a sum of two currencies are now questions that need rates. They were searches before, and made no request.

## Decimal commas and other separators

With a decimal comma, `12,50 € + 7,50 €` is `20,00 EUR` and `1.234,56 + 0,44` is `1.235`. Copies use the same decimal separator and no thousands separators. French spaces, Swiss apostrophes and Indian groups (`12,34,567`) work too.

- **Settings > General > Number format** follows the region of the device, or always uses `1,234.5`. The choice stays on the device and is not in backups.
- With a decimal comma, a semicolon separates the values of a function: `max(1,5; 2)`. A comma followed by a space still separates a list.
- What can be read two ways has no answer. With a decimal comma these are `1.5 + 1`, `$1.50 + $2` and `1,2,3 + 1`; with a decimal point, `1,5 + 2` and `1.234,56 + 1`. On a device with a decimal comma, `1.5 + 1` was 2.5 before; choose **English** to type points.
- Only the no-break spaces that phones and web pages put into numbers group digits. An ordinary space does not: `1 500 + 2` has no answer.
- Dates, times and addresses such as `25.8.27`, `20:30` and `192.168.1.1` are not numbers.
- With a decimal point, nothing is read differently. Two regions see new thousands separators: India `12,34,567`, Switzerland `1’234’567`. This is as in Tinycast, and the setting turns it off.
- A region whose decimal separator is neither a point nor a comma, such as the Arabic one, uses `1,234.5`.

## Compared with Tinycast

`CalcMoneyUpstreamTest` runs Tinycast's own cases about money and separators with Tinycast's fixed rates. They are in [upstream-money-cases.tsv](../app/src/test/resources/calculator/upstream-money-cases.tsv). The test fails if any difference appears, disappears or changes.

| | Cases |
| --- | --- |
| **Same** | **333** |
| Different | 32 |
| All | 365 |

| Cases | Difference | Why |
| --- | --- | --- |
| 16 | `10$`, `$10 +`, `10 pounds`, `1,5 million` and `2,5 +` answer only after `=`; the answer is then the same | A plain number or amount is more often a search. Tinycast answers these |
| 12 | The card shows `20 EUR to USD` for a conversion and a sum as it was typed, with `×`; Tinycast shows only `20 EUR`, and rewrites `$10 + €5` as `10 USD + 5 EUR` | Copy Calculation copies what the card shows |
| 3 | `$1 / 6 split 2` is `0.08333 USD`, `1200 xof in eur / 2` is `0.9147 EUR` and a tiny negative amount is `-9.2e-14 EUR`; Tinycast says `0.08`, `0.91` and `0.00` | Droidcast keeps four digits of any amount below 1 |
| 1 | `2,3 + 1,5` has no answer with Indian separators; Tinycast says 38 | `2,3` is not a group of digits there |

Also different, outside those counts:

- Where Tinycast says "Cannot add Weight and Currency", Droidcast shows no answer.
- Tinycast rewrites its calculation history when the number format changes. Droidcast's history keeps calculations and answers as they were.
- `BSV`, `LUNA` and `CLF` are missing, because neither source prices them.

## Not implemented

- Money in other languages, such as `10 dólares más 5`.
- Regional signs with letters, such as `R$`, `C$`, `kr` and `zł`. Use the code: `50 brl to usd`.

## Captures

Real app on an API 36 tablet emulator (`Tinycast_Tablet_API_36_C`) with live rates of 25 December 2026. Before is `fb6f1ea9`, after is `9e6c8ba1`. The phone captures use the same emulator at 1080×2340 and 420 dpi. Nothing is seeded.

| Before | After |
| --- | --- |
| ![A sum of dollars and euros offers only a web search](screenshots/calculator-money/before-sum.png) | ![24.01 GBP with the date of the rates](screenshots/calculator-money/tablet-sum.png) |
| ![A loan in dollars offers only a web search](screenshots/calculator-money/before-loan.png) | ![1,342.05 USD a month, without rates](screenshots/calculator-money/tablet-loan.png) |
| ![Chinese new year offers only a web search](screenshots/calculator-money/before-holiday.png) | ![43 days, until 6 February 2027](screenshots/calculator-money/tablet-holiday.png) |

| Bare amount, region United States | Price by unit | Offline, nothing saved |
| --- | --- | --- |
| ![20 EUR is 21.38 USD](screenshots/calculator-money/tablet-bare.png) | ![40 liters cost 51.30 USD](screenshots/calculator-money/tablet-price.png) | ![Couldn't get rates, with Try again](screenshots/calculator-money/tablet-offline.png) |

With the region of the tablet set to Germany in Android's settings:

| Decimal commas | Bare amount | Setting |
| --- | --- | --- |
| ![12,50 eur + 7,50 usd is 20,86 USD](screenshots/calculator-money/tablet-comma-sum.png) | ![20 USD is 18,71 EUR](screenshots/calculator-money/tablet-comma-bare.png) | ![Number format: System 1.234,5 or English 1,234.5](screenshots/calculator-money/tablet-setting.png) |

| Phone | 200% font | Setting at 200% font |
| --- | --- | --- |
| ![Sum on a phone](screenshots/calculator-money/phone-sum.png) | ![Sum at 200% font](screenshots/calculator-money/phone-200-sum.png) | ![Number format at 200% font](screenshots/calculator-money/phone-200-setting.png) |
