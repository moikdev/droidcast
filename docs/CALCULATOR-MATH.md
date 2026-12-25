# Calculator math, units and worded sums

The calculator answers the same offline questions as Tinycast's: sums with units, tax, tip and loans, averages, rounding, constants, cooking amounts, musical pitch and short text questions. Everything is computed on the device. Part of [#13](https://github.com/moikdev/droidcast/issues/13).

| Ask | Examples |
| --- | --- |
| Tax, tip and split bills | `20% tip on 42`, `85 + 20% split 3`, `split 120 between 4`, `100 plus 8% tax` |
| Loans, interest and growth | `monthly payment on 200000 at 5% for 30 years`, `total interest on 10000 for 5 years at 6%`, `1000 at 5% for 10 years`, `time from 20 to 30 at 5% every year` |
| Statistics | `average of 3, 4 and 8`, `median of 1, 9 and 5`, `max(2, 7)`, `gcd(12, 18)` |
| Spoken math | `two plus three`, `half of 80`, `square root of 81`, `5 choose 2`, `is 97 prime`, `remainder of 17 divided by 5` |
| Percentages and ratios | `20% off 500`, `30 is 20% of what`, `% change from 10 to 20`, `ratio of 1920 to 1080` |
| Rounding and number forms | `2.567 to 1 dp`, `17 rounded to nearest 5`, `0.75 as fraction`, `255 to hex`, `12345 in scientific notation` |
| Operators | `12 % 5`, `5!`, `2 ** 3`, `6 & 3`, `5 xor 3`, `1 << 4`, `3 km > 2 mi` |
| Units | `(10kg + 5kg) * 3%`, `60 mph * 2 h`, `100 km / 2 h`, `5'10" + 3 cm`, `30 mpg to l/100km`, `24px to rem`, `ppi of 27 inch display at 3840x2160` |
| Science | `speed of light`, `molar mass of H2O`, `planck constant * 5`, `boltzmann constant * 300` |
| Cooking and music | `2 cups butter to g`, `density of honey`, `a4 to hz`, `440 hz to note` |
| Text | `length of "hello world"`, `"hello" in uppercase`, `reverse "abc"` |

[Dates and time zones](CALCULATOR-DATES.md) also gained moments halfway between two dates, whole weeks, 258 country names, and Islamic, Jewish and Orthodox holidays. Holidays that depend on sighting the moon show `(±1 day)`.

## What changed for answers that already worked

- Large numbers are grouped on the card: `1,200,000`. Copying and Put Answer in Search Bar use `1200000`.
- Answers have ten significant digits, as in Tinycast. `10 km to mi` was `6.2137119224 mi` and is now `6.213711922 mi`. Very large and very small answers read `1e+308` and `1e-12`.
- Unit names follow Tinycast: `212 °F`, `1,024 MiB`, `24 hr`.
- `10^308` can now be put back in the search bar.
- `= 5ft` answers in meters. An amount written as answers are, such as `= 100 cm`, stays as it is so the next sum can continue from it.

## What stays a search

Text that only looks like a sum is still a search: a number, one amount (`5ft`), a lone moment (`today`), `10k`, `10 +`, `2 of 3`, `round 2`, `pi e`. Begin with `=` to work it out. App, command and product names such as `Prime Video`, `Pixel 9 Pro`, `Tax return` and `Split screen` are covered by a test.

So are phone numbers with hyphens, such as `555-123-4567`, `1-800-555-0199` and `+62-812-3456-7890`. `555 - 123 - 4567` is a sum.

## What has no answer because it could mean two things

| Question | Instead |
| --- | --- |
| `5 choose 2 + 1`, `5 + 20% off 50`, `17 to nearest 5 + 1`, `average of 3, 4 and 8 + 1`: a sum beside a phrase | Brackets: `(5 choose 2) + 1`. `20% off 50 * 2` needs none, because it is 80 either way |
| `20% discount on 50`, `5% commission on 1000` | `20% off 50`, `5% of 1000`. A tax or a markup `on` an amount is added to it |
| `1.5M * 2`, `2B + 3B`: millions or meters, billions or bytes | `1.5 million * 2`. `1.5m to cm` and `1h 30m + 45m` are clear |
| `5-1/2 in`: five and a half inches, or a subtraction | `5 1/2 in` or `5 - 1/2 in` |

## Compared with Tinycast

`CalcUpstreamTest` runs Tinycast's own test inputs and expected answers. Of its 2,085 cases, 365 are about money, exchange rates or other separators and are [counted separately](CALCULATOR-MONEY.md#compared-with-tinycast); the rest are repeats. The other 1,700 are in [upstream-cases.tsv](../app/src/test/resources/calculator/upstream-cases.tsv).

| | Cases |
| --- | --- |
| **Same** | **1,560** |
| Different | 140 |

The test fails if any of these 140 changes:

| Cases | Difference | Why |
| --- | --- | --- |
| 84 | `10k`, `5ft`, `today` and `10 +` answer only after `=`; the answer is then the same | A plain number, amount or date is more often a search |
| 25 | The card shows the question as typed, with `×`; Tinycast rewrites `10kg` as `10 kg`. Eight of these, such as `1m` and `10kg +`, are searches until they begin with `=` | Droidcast's Copy Calculation copies what was typed |
| 24 | `= 24px` stays `24px`; Tinycast converts it to `1.5 rem` | An answer put back in the search bar must not change |
| 2 | `pi` and `e` answer by themselves | Droidcast already did this |
| 2 | `time in tokyo - 2` has no `(tomorrow)` when it is still today there | Droidcast counts from today, Tinycast from the day the shift lands on |
| 1 | `10kg + -20%` is `8 kg`; Tinycast says `9.8 kg` | A percentage with a minus is still a share of the 10 kg |
| 1 | `feet in mile` is `5,280 ft`, as `feet in a mile` is; Tinycast converts one foot | The question asks for feet |
| 1 | `hrs till july` shows the day beside both times | Two clock times do not say that the count ends on another day |

Also different, outside those counts:

- When Tinycast explains that kilograms cannot become meters, Droidcast shows no answer.
- Labels are in sentence case: `Miles per gallon`.
- Number words (`two plus three`) work in Droidcast only. They need the whole question in words, so `one plus 12` stays a search. Fractions with a hyphen or an `of` are the exception: `one-half`, `two-thirds of 90`. `two-half` and `one-half marathon` have no answer.
- `1h 30m + 45m` reads `m` as minutes beside hours. Tinycast reads meters and gives no answer.
- `5 m^2` is five square meters, so `5 m^3 to l` is `5,000 L`. Tinycast raises the 5 as well. `(5 m)^2` is `25 m²` in both.
- `0.1 + 0.2 - 0.3` is `0` and `1.005 to 2 dp` is `1.01`. Tinycast shows what binary arithmetic leaves.
- `compounded daily` after a loan changes its payment. Tinycast ignores it.
- `5pm + 20%` has no answer. Tinycast reads picometers.
- `100 Mb` are megabits, as in `Mb/s`, so `100 Mb to MB` is `12.5 MB`. `100 mb` and `100 kb` are bytes.
- Without brackets a function takes the power and constant after it: `log 10^3` is 3 and `sin pi/2` is 1. `sqrt 16 / 2` is still 2.
- What follows the brackets of a function is not in them: `sqrt(16) m` is `4 m`, `sqrt(9)!` is 6 and `100 + sqrt(16)%` is 104. Tinycast takes the root of the unit, the factorial or the percentage too. `sin(30) deg` is 0.5 in both.
- `2 min(3, 5)` and `2 sec(0)` are functions. Tinycast reads minutes and seconds. `3 min (2)`, with a space, is 6 minutes.
- `log(1,234)` is the logarithm of 1,234. In Tinycast it is 0, the logarithm of 1 to the base 234. `log(8,2)` is 3 in both.
- `10 m / s + 5 s` and `10 m / 2 s + 5 s` have no answer, as in Tinycast.
- `10 / 2/5` is 1, also with `in hex` or `as %` after it. Tinycast then reads 10 divided by two fifths.
- `12 % 5 % 2`, `12 % -5`, `12 % pi` and `12 % sqrt(25)`, with a space before the `%`, are remainders. Tinycast answers only the last three, as percentages. `12% -5` is -4.88 in both.
- `sum(1,234,5, 6)`, `average of 3,4,100`, `average of 100,200 and 300` and `average of 5,10,100 and 200` can be read two ways and have no answer. In Tinycast they are 246, no answer, 50,250 and 255,150. `average of 3, 4, 100`, with spaces, is 35.66666667.
- `-7 mod 3` is -1, with the sign of the first number. This is the same in Tinycast.
- `90 min to days and hours` is `1.5 hr`. Tinycast rounds to whole hours. `1e-10 in to ft and in` is `1e-10 in`, not 0.
- `average of 10 km and 20 km in miles` converts the average. Tinycast ignores `in miles`.

## Not implemented

- Questions in languages other than English.

## Commas

[Money, decimal commas and other separators](CALCULATOR-MONEY.md) have their own page. With a decimal point, a comma groups thousands, as in `1,234,567` and `12,34,567`, or separates a list. `1,5 + 2` has no answer. `1,234` means one thousand two hundred thirty-four. Only in the brackets of a list function without spaces, as in `max(5,100)` but not in `log(1,234)`, does the comma part two numbers. With spaces, `sum(1,000, 2,000)` is 3,000.

## Limits

Numbers are kept to about 16 digits: `9007199254740993` is worked out as `9,007,199,254,740,992`. A whole number that long has no answer in another base.

A question can have 256 characters and brackets can nest 31 deep. Tests give the calculator deep brackets, towers of powers, huge factorials and combinations, and 80,000 random questions, each with three regions and number formats. Each hand-written case must answer or give up within a second.

The engine, unit table and test cases are ported from [Tinycast](https://github.com/abue-ammar/tinycast)'s CalculatorEngine under AGPL-3.0.

## Captures

Real app on API 36 emulators, with nothing seeded.

| Before | After |
| --- | --- |
| ![A loan question offers only a web search](screenshots/calculator-math/before-loan.png) | ![The monthly payment is 1,073.643246](screenshots/calculator-math/tablet-loan.png) |
| ![Weights in brackets offer only a web search](screenshots/calculator-math/before-units.png) | ![3 percent of 15 kg is 0.45 kg](screenshots/calculator-math/tablet-units.png) |

| Split bill | Large number | Still a search |
| --- | --- | --- |
| ![34 per person](screenshots/calculator-math/tablet-split.png) | ![1,200,000](screenshots/calculator-math/tablet-large.png) | ![Prime video offers a web search](screenshots/calculator-math/tablet-search.png) |

Phone size, and phone size at 200% font. The long question is shown after scrolling:

| Phone | 200% font | 200% font, scrolled |
| --- | --- | --- |
| ![Loan on a phone](screenshots/calculator-math/phone-loan.png) | ![Split bill at 200% font](screenshots/calculator-math/phone-200-split.png) | ![Loan at 200% font](screenshots/calculator-math/phone-200-scrolled-loan.png) |
