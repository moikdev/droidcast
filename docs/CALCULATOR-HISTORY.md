# Calculator history

Answers you copy or use are saved, so you can find them again. History is on until you turn it off. Tracked in [#188](https://github.com/moikdev/droidcast/issues/188).

- Run **Calculator history** from search. It lists pinned answers first, then the rest, newest first, each with the date and time it was saved.
- Copying an answer, copying the calculation, or putting the answer in the search bar saves it. Typing alone does not. Copying the hex color saves it too, from its card or from Actions; copying another notation does not.
- Search looks at questions and answers. `12x3`, `12*3` and `12 × 3` find the same entry.

| Action | Keyboard | Result |
| --- | --- | --- |
| Copy answer | Enter, or tap the row | Copies the exact value that was copied the first time |
| Copy question and answer | Ctrl+Shift+Enter | Copies `12 × 3 = 36` |
| Use again | Ctrl+Enter | Puts the question back in the command search, where it is worked out again |
| Pin, Unpin | Ctrl+D | Keeps the answer at the top |
| Delete | | Removes one entry |
| Clear all | | Removes every entry, pinned ones too, after you confirm |
| Turn off history | | Stops saving. Saved answers stay until you delete them |

Ctrl+K or a long press opens Actions. Ctrl+L returns to the search field. Esc clears the search, then goes back.

## What is stored

Each entry is plain text and not encrypted by Droidcast: the question, with any quoted text such as in `length of "hello world"`, the answer as shown, the exact text to copy, the time and whether it is pinned. Droidcast never works out a saved answer again, so a converted amount or a date stays as it was when it was saved. The date and source of an exchange rate are not saved. Asking the same question and getting the same answer updates the entry's time. A different answer is saved as a new entry.

Entries stay on this device. They leave it only in a [backup](BACKUP.md#calculator-history) you export.

## Limits

- The newest 200 unpinned answers and up to 100 pinned ones are kept.
- A question over 512 characters or an answer over 2,048 is not saved.
- A search over 512 characters finds nothing.
- An answer that is copied from history keeps its original date.

## Not implemented

- Typing a calculation in the history search does not show a live answer, as Tinycast does. Use the command search for that.
- History can't be sorted or grouped by day.

## Verified on Android

Real captures from the API 36 tablet emulators, debug build of `06303f82`. Phone captures use the same emulators at 1080×2340 and 420 dpi. Every answer shown was calculated and copied in the app. They were taken before answers had ten digits and Tinycast's unit names: `72 f to c` now gives `22.22222222 °C`.

| Pinned and recent | Actions | History off |
| --- | --- | --- |
| ![Pinned and recent answers](screenshots/calculator-history/tablet-list.png) | ![Actions for an answer](screenshots/calculator-history/tablet-actions.png) | ![Saved answers with history off](screenshots/calculator-history/tablet-off.png) |

| Phone | Phone, 200% font | Phone, 200% font, no match |
| --- | --- | --- |
| ![Phone list](screenshots/calculator-history/phone-list.png) | ![Phone list at 200%](screenshots/calculator-history/phone200-list.png) | ![No matching answers at 200%](screenshots/calculator-history/phone200-no-match.png) |
