# Calculator dates, time zones and worded math

Type a question about a date, a clock or an amount and the answer appears above the results. Enter copies it. Everything is computed on the device. Part of [#13](https://github.com/moikdev/droidcast/issues/13).

| Ask | Examples |
| --- | --- |
| Date arithmetic | `today + 3 weeks`, `aug 25 - 10 workdays`, `2 weeks ago`, `monday in 2 weeks` |
| Countdowns and differences | `days until 25 Dec`, `hours till 9am`, `may 1 to may 31`, `from 9:15 to 17:45`, `2026-08-01 - 2026-07-24` |
| Facts about a date | `week number`, `days left in 2026`, `workdays in march`, `age 1990-05-03`, `easter 2027` |
| Time zones | `time in Jakarta`, `5pm London in Tokyo`, `9am-5pm ET in CET`, `1pm ET in London, Tokyo`, `diff London Tokyo` |
| Timestamps | `unix 1784851200`, `now to unix`, `now to iso` |
| Durations | `1h 30min + 45min`, `145 mins to timespan` |
| Percentages | `450 + 20%`, `10kg - 15%`, `20% off 100`, `15% tip on 42`, `50 as % of 200`, `% change from 10 to 20` |
| Number bases | `255 to hex`, `0xff to decimal`, `255 to base 7` |
| Units | `10 miles to km`, `5'10" in cm`, `10kg + 500g to lb`, `how many feet in a mile` |

## How it reads a question

- Ordinary searches come first. A lone word such as `today` or `time`, a bare period such as `next week`, and a range such as `monday to friday` stay searches. Start with `=` to ask for them: `= today`.
- Questions are read in English. Month and weekday names, the first day of the week and the 12/24-hour clock follow the device. Every other word in an answer, such as `days`, `at`, `(tomorrow)` and the labels, is English.
- `5/6` in a date is month first. A day first is accepted after `until` or `since` when the other order is impossible, as in `29/10`. `25.12.2026` is day first.
- After `until`, `before`, `after` and `from`, and in a difference such as `jan 5 - today`, a date without a year means the next one. When the first side of a difference has a clock time, as in `now - jan 5`, it means this year's. After `since` it means the last one. `days until feb 29` counts to the next leap year.
- In a span or difference, a year on one side, also one of two digits, places the other: `jan 5 to mar 1 2025` and `jan 5 to mar 1 25` are 55 days. The other day is the nearest one that keeps the order asked for, so `jan 5 - mar 1 2025` is 310 days, to 5 January 2026. Without a year a span runs forward: `dec 25 to jan 5` is 11 days, `sep 1 to apr 1` is 212 days (-153 in Tinycast), `today to jan 5` ends at the next one, `dec 1 to today` starts at the last one, and `days between monday and friday` is 4 days.
- Anywhere else it means this year's date, even if that has passed: `jan 5 - 3 days`, `weekday on jan 5`, `jan 5 1pm ET`. `feb 29 + 1 day` has no answer in a year without that day.
- `(tomorrow)` beside a converted time is a note, counted from today in the place the question starts from. Copying gives only the time. `diff London Tokyo` copies only the difference, `+8h`. A list of places copies each name with its time. `(±1 day)` beside a holiday is not copied either.
- `chinese new year`, `lunar new year` and `spring festival`, and the eve of the first two, have dates from 1901 to 2100. They come from a table, because Java has no Chinese calendar. [generate-lunar-new-years.py](../scripts/generate-lunar-new-years.py) computes it from the new moons and the winter solstice. On 2026-12-25 all 200 dates were the same as in the [Hong Kong Observatory's conversion tables](https://www.hko.gov.hk/en/gts/time/conversion.htm).
- An answer keeps the moment it was asked at, so the card, its menu and the copy agree. It is read again when Droidcast returns to the front.
- Time zones and daylight saving come from Android's own zone data. Places are its zone cities plus a small table of other cities, countries and abbreviations. A name that is also a day is the day beside a clock: `christmas at 5pm in tokyo` is 25 December, and `christmas island` is the place. Everyday words such as `wake` or `nice` need a destination: `5pm nice in london`.
- A clock that daylight saving skips on the day you name has no answer: `march 8 2026 at 2:30am` in New York. Neither has a bare clock on such a day, as in `2:30am + 1 hour`. `until 2:30am` and `since 2:30am` pass over today if it skips that clock, and have no answer if the next or last day does.
- A shift after a list of places, as in `1pm ET in London, Tokyo + 2h`, moves every time in the list.
- Durations have ten significant digits, like other answers: `hrs till 9am` can be `8.696388889 hours`.

## Differences to know about

- Dates written as `yyyy-MM-dd` are now read as dates in a sum. `2026-08-01 - 2026-07-24` was -40 and is now 8 days. `2026-12-25` alone is still arithmetic, but `= 2026-12-25` was 1989 and is now 25 December. `12/25/2026` works the same way, so `12/25/2026 - 7/24/2026` is 154 days. `25/12/2026 - 24/7/2026` and `12/25/26 - 7/24/26` have no answer.
- A percentage after `+` or `-` is now a share of everything before it, as in Tinycast. `450 + 20%` was 450.2 and is now 540, and `450 - 20%` is 360. In a chain each step uses the running total, so `100 - 10% - 10%` is 81. `450 + -20%` is 360.
- Anywhere else a percentage is a plain number: `450 * 20%` is 90, `20% + 450` is 450.2 and `450 + 20% * 2` is 450.4. `50%%` no longer has an answer.
- Tinycast counts `(tomorrow)` from the day a shift lands on. Droidcast counts from today, so `time in tokyo - 2` has no note when it is still today there.
- A workday is eight hours in a conversion, as in `55h in workdays`. Tinycast also divides calendar time by it and says a week has 21 business days; Droidcast has no answer for days, weeks, months and years. `workdays in march` counts Monday to Friday.
- `hours until friday` has no answer on a Friday, because the day has already begun. `days until friday` is 0.
- In a difference, a bare clock is today's, so `today - 9am` is `-9 hr` all day. Tinycast takes tomorrow's once it has passed.
- `0x12`, `0b1010` and `0o17` alone are answered in decimal, 18, 10 and 15, as in Tinycast. `0x12` used to mean 0 × 12.
- **Put Answer in Search Bar** is off for dates and times, because the calculator cannot continue from them.

## Not implemented

- [Currency and crypto rates, and colors](CALCULATOR-COLORS-RATES.md) have their own page.
- [Money and number formats](CALCULATOR-MONEY.md) have their own page.
- [Sums, units, finance and statistics](CALCULATOR-MATH.md) have their own page.
- Questions in languages other than English.

The grammar, city aliases and most test cases are adapted from [Tinycast](https://github.com/abue-ammar/tinycast)'s CalculatorEngine under AGPL-3.0-or-later.

## Captures

Real app on API 36 emulators, with nothing seeded.

| Before | After |
| --- | --- |
| ![London time query offers only a web search](screenshots/calculator-dates/before-zone.png) | ![London time converted to Tokyo](screenshots/calculator-dates/tablet-zone.png) |
| ![Days until query offers only a web search](screenshots/calculator-dates/before-date.png) | ![Days until 25 December](screenshots/calculator-dates/tablet-date.png) |

A percentage added to a number:

![450 plus 20 percent is 540](screenshots/calculator-dates/tablet-percent.png)

Phone size, and phone size at 200% font after scrolling:

| Phone | 200% font |
| --- | --- |
| ![One time in three places](screenshots/calculator-dates/phone-list.png) | ![The same answer at 200% font](screenshots/calculator-dates/phone-200-list-scrolled.png) |

Six places at 200% font, scrolled. The times are in the order the places were typed:

![Six times, none cut off](screenshots/calculator-dates/phone-200-six-places.png)
