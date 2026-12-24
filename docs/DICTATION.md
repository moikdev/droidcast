# Dictation

Speak, then edit, copy or save the text. Tracked in [#28](https://github.com/moikdev/droidcast/issues/28).

- Run **Dictate**, then press **Start listening** (or Enter). Opening the screen, launching Droidcast, or importing a backup never turns the microphone on.
- While it listens, the screen shows a red microphone, moving level bars and the words so far. On Android 12 and later Android shows its own microphone indicator too.
- It stops when you pause, press **Stop** (or Enter), press **Cancel** (or Escape or Back), leave the screen, turn the display off, or when another app starts using audio. One recording lasts up to 5 minutes. **Cancel** discards what you just said. The other ways of stopping keep it on the Dictate screen. Closing the screen or opening Droidcast again from its icon or shortcut discards the text without asking. Unlike a note, dictated text has no draft, so it is also lost if Android stops Droidcast in the background.
- The result is ordinary text you can edit. **Copy** (Ctrl+Enter), **Save as note** (Ctrl+S), **Save as clip**, or **Search for this**. **Dictate more** adds words at the cursor.
- A keyboard shortcut assigned to Dictate opens the screen. Pressed again on that screen, it starts and stops listening.

## Where speech goes

Droidcast bundles no speech model. It uses the recognizer Android provides.

| Device | What happens |
| --- | --- |
| Android 12 or later with an on-device recognizer | Speech is turned into text on the device |
| Only another speech service is installed | Droidcast names the service, says it may send your speech over the internet, and waits for you to choose it. The choice is for that service only. If the device switches to another one, nothing is recorded until you choose again. You can undo the choice on the same screen |
| The on-device recognizer doesn't support your language, and another speech service is installed | Droidcast offers that service with the same explanation. Once you choose it, it is used for every language until you press **Stop using** |
| Android 8 to 11 | Android has no on-device recognizer interface, so only the second route exists |
| No speech service | Droidcast says that it can't dictate |

On Android 13 and later Droidcast asks the on-device recognizer which languages it has, and can ask Android to download a missing one. The speech service may show its own question with the download size. Android 14 and later also report progress. On Android 12 the recognizer can't list its languages, so a missing one shows as an error after you start.

## Privacy

- Droidcast asks for the microphone only when you press Start. After a refusal it explains how to be asked again, and offers Android's app settings in case Android no longer asks.
- Droidcast receives text, not audio. It keeps no recording and writes no dictated text to logs. Text stays in memory until you copy or save it, and closing the screen discards it.
- The language, the service choice and the capitalization setting are not in backups.

## Spacing and capitals

Adding words puts a space before or after them where one is needed. **Capitalize to fit the sentence** makes the first letter a capital at the start of the text, a line or a sentence, and small in the middle of one. The rules are Tinycast's, except that "I" and acronyms keep their capitals.

## Limits

- **Typing into other apps is not possible.** Android has no supported way for a launcher to insert text at another app's cursor. Tinycast's paste, paste-and-copy and live insertion rely on macOS Accessibility. Use Copy, then paste.
- Accuracy, punctuation, languages and how long a pause ends the recording depend on the device's recognizer.
- A recognizer that is still closing the last recording can refuse a new one. Droidcast tries once more before it shows an error.
- Some recognizers take audio focus while they start. Droidcast ignores a focus loss until the microphone is ready, so that a recognizer doesn't stop itself. If a call has come in by then, it stops.

## Not implemented

- Tinycast's own models (Parakeet, Qwen), with their choice, download, removal and memory settings.
- Hold to talk, sounds at start and stop, microphone selection, and dictating into AI Chat.

### Why no bundled model

The upstream models are Core ML conversions and don't run on Android. A bundled engine would work the same on every device, including Android 8 to 11, at a cost. These are upstream's sizes for its own conversions, for scale:

| Model | Size on disk |
| --- | --- |
| Parakeet Redux | about 220 MB |
| Parakeet Ultra | about 632 MB |
| Qwen3-ASR 0.6B | about 940 MB |
| Qwen3-ASR 1.7B | about 2.35 GB |

It would also add a native inference library for each processor type, and Droidcast would have to hold the microphone and audio itself. The license of each converted model has to be reviewed before it is distributed. A download the user starts would be the better form, and is left for a separate decision.
