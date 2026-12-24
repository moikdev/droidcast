# Typing in extension fields

Typing quickly into an extension's form or search field used to lose letters or put them in the wrong order, for example "Demo" became "Deo" ([#189](https://github.com/moikdev/droidcast/issues/189)).

## Cause

An extension often keeps a field's text itself. Droidcast shows each letter at once and sends the new text to the extension, which answers a moment later with the text to show. Droidcast put every answer in the field, including answers to earlier letters. The next letter then went into that older text.

This trace is from the build before the fix. The edits went straight into the app's own input connection, so the test driver dropped nothing.

| Typed | Field then showed |
| --- | --- |
| `D` | `D` |
| `e` | `De` |
| `m` | `Dem` |
| `o` | `De` |
| `(space)` | `Demo` |
| `t` | `De ` |
| `e` | `Demto` |
| `x` | `Demtxo` |
| `t` | `Demtxo` |
| `(space)` | `Demtxto` |
| `1` | `Demtxto1` |
| `2` | `Demtxto1` |

What the extension saw, in order:

```text
returned ""
sent "D"
sent "De"
returned "De"
sent "Dem"
sent "Demo"
returned "Demo"
sent "De "
returned "De "
sent "Demto"
returned "Demto"
sent "De e"
sent "Demtxo"
returned "Demtxo"
sent "Demtxto"
returned "Demtxto"
sent "Demtxo "
sent "Demtxto1"
returned "Demtxto1"
sent "Demtxto12"
sent "Demtxto1"
returned "Demtxto1"
```

## Now

The Android adapter counts how many edits each form field has handled and publishes that number with the field. Droidcast ignores an answer until it covers the newest edit. That answer is then final, so an extension can still change the text, reject it or clear the field. The caret keeps its distance from the end of the text.

A list or grid search field works from the text itself. An answer that repeats an earlier search is ignored. Text the extension made itself, such as an upper-case copy, waits until the extension has received the newest search. The adapter reports that even when the extension gives two searches the same answer.

The upstream runtime files are unchanged.

## What was run

`ExtensionTypingDeviceTest` types into a fixture extension that takes 120 ms to answer each edit. It covers text, password and text-area fields, a field without its own state, a rejected edit, a search field, hardware keys, deletion, a caret in the middle, paste and Japanese composition. It ran at tablet size and at phone size with 200% text, on `Tinycast_Tablet_API_36`.

| Build | Runs | Cases passed |
| --- | --- | --- |
| `79ba8c75`, before | 4 | 5 of 28 |
| With this change | 10 | 70 of 70 |

Composition uses a test keyboard that never edits, because the emulator's own keyboard can end a composition it did not start.

## Limits

- An extension that waits before accepting an edit, for example with `await`, answers first with its old text. That still replaces the typing, because it looks the same as a rejected edit.
- On Android 8 to 10, extension lists and grids still ignore Enter while the keyboard is composing a word. #190 describes the fix. It needs the helper added there, and a WebView new enough to run extensions.
