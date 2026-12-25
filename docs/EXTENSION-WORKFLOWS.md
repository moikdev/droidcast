# Frozen extension workflow batches

This is the execution portion of [#72](https://github.com/moikdev/droidcast/issues/72), under [#7](https://github.com/moikdev/droidcast/issues/7). [Command discovery](EXTENSION-CATALOG.md) records declarations from a pinned open-source repository. A workflow batch executes specific prebuilt Store bundles on Android. These are different versioned populations; a Store result does not change the pinned source inventory's untested declarations.

## Batch 003: twenty more popular extensions

This batch runs one named workflow in each of twenty Store extensions that had no recorded run on Android. **Seventeen work, one works in part and two fail.** Before the fixes below, the same workflows stopped or lost something in eight of them.

They were not picked by hand. The list is the Raycast Store's own order on 24 December 2026, from the first place down, leaving out an extension only if it needs an account, a key or a service of your own, needs a program, hardware or files of a desktop computer, is offered for macOS only, was already run, only pastes into other apps, or exists to get around paywalls. [`batch-003-selection.json`](validation/extension-compatibility/batch-003-selection.json) gives the place and the reason for all 125 extensions down to the twentieth choice. None was exchanged afterwards.

[`batch-003-snapshot.json`](validation/extension-compatibility/batch-003-snapshot.json) holds the versions and command hashes, [`batch-003-results.json`](validation/extension-compatibility/batch-003-results.json) the results.

**Working** means only that the workflow in that row gave the expected result. Other actions, settings and commands of the same extension are untested.

| Command | Tablet | Phone | What was done, and what had to happen |
| --- | --- | --- | --- |
| `google-search/index` | Working | Working | Type “tokyo tower”: the suggestions are those the same public service gives; copy the address of the first row; choose it: the browser opens that search. |
| `gif-search/search` | Working | Working | Search “cat”: pictures appear; copy the first link: it serves a GIF. |
| `youtube/quick-search` | Working | Working | Type “tokyo tower” without an API key, copy the address, then search: YouTube opens with that search. |
| `tailwindcss/search-classes` | Working | Working | Search “mt-4”: the class .mt-4 is listed with margin-top: 1rem; find .line-clamp-3 and copy its CSS. |
| `emoji/emoji` | Working | Working | Search “snowman”, copy the first emoji; open the command again: it is listed as recently used. |
| `perplexity/ask-perplexity` | Working | Working | Submit the empty form: it asks for a question. Type one and submit: the browser opens Perplexity with it. |
| `google-maps-search/quickSearchMaps` | Working | Working | Set a home address (Tokyo Station), search “Tokyo Tower”: the browser or Maps opens that search. |
| `easydict/easydict` | Working | Working | Refuse to share the app list. Type “hello” with the default languages: a Chinese translation is listed; copy it. |
| `raycast-explorer/explore-snippets` | Working | Working | Find the snippet “Shrug” and copy it: the text is the one in the public catalog. |
| `myip/index` | Working | Working | Open: the public address is the one another service reports; copy it. The address itself is not recorded. |
| `qrcode-generator/index` | Working | Working | Type an address, choose PNG with a background, generate and show: the code on the screen reads back as that address. |
| `ray-so/create-a-snippet` | Working | Working | Type a line of code, choose Python, submit: ray.so opens with exactly that code. |
| `random/index` | Working | Working | Find “Uuid”, copy it twice: two different version 4 UUIDs. |
| `cheatsheets/show-cheatsheets` | Working | Working | Find the “bash” sheet and open it: its headings and code come from the public sheet. |
| `curl/index` | Working | Working | Request a public JSON address: status 200 and the same JSON as a separate request; copy the response. |
| `google-fonts/search-fonts` | Working | Working | Search “Noto Serif JP”: the family is shown; copy its link tag: the address serves that font. |
| `ip-geolocation/query-ip-geolocation` | Failed | Failed | Look up 8.8.8.8, a public DNS server: Google in the United States; copy everything as JSON. **Result:** The command says “Geolocation Service Unavailable”: its service is http://ip-api.com without encryption, and Droidcast allows only HTTPS. |
| `iconify/search-icons` | Partial | Partial | Search “home”: icons are drawn; copy one by name and as SVG: the picture is the one the public service has under that name. **Result:** material-symbols:home is right. Animated icons, such as those of Line-MD, say “Image unavailable”. |
| `reddit-search/index` | Failed | Failed | Search “android” without an account: posts are listed; copy the address of the first: it is a Reddit post. **Result:** The command says “Reddit responded with 404 Not Found.” |
| `raycast-timezone-converter/index` | Working | Working | Choose a sort order. Add Asia/Tokyo and America/New York: both show the time computed separately; open the command again: they are kept. |

### What this found, and what changed

Each change is general. Nothing in the app knows the name of an extension, and each has a test with our own small extension or data that fails without it.

- **Tailwind CSS did not install.** Its source map is over the 16 MB limit for one file. Droidcast never reads source maps, so one that is too large is now left out. The limits for all other files and for the whole extension (96 MB, source maps included) stay.
- **cURL said “Network Error” for every address.** Libraries such as axios use a web page's `XMLHttpRequest` when there is one, and Droidcast's engine blocks it. Node has none, so it is now absent and they use `http`.
- **Google Fonts closed Droidcast.** Its 1,961 fonts with a dozen actions each filled Android's memory. Droidcast now draws only the newest state of a view, and keeps the actions of a very large list as text until you select an item.
- **Iconify showed a Java error.** It asks for up to 100 icons with one request per icon set, and Droidcast refused more than 36 requests at once. It now takes 264.
- **Easy Dictionary showed an error for one of its services.** When an extension's `fetch` chose the compression, the answer arrived packed. Android now chooses, and unpacks it.
- **IP Geolocation stopped on `net.isIP`.** That call and its two relatives now work. The command still fails, for the reason below.
- **Requests that no recorded workflow needed.** Addresses with characters such as `|` are accepted, and a redirect to another host is followed even when the request has headers. [Details](EXTENSION-FETCH-ROUTING.md#redirects-and-addresses-since-223).
- **Cheatsheets showed HTML comments as code.** Comments are now left out.
- **Timezone Converter drew its world map as small as a letter.** A picture with a line to itself now gets its own size.

| Before | After |
| --- | --- |
| ![Tailwind CSS before](screenshots/extension-workflows-3/before-tailwind-css.png) | ![Tailwind CSS after](screenshots/extension-workflows-3/after-tailwind-css.png) |
| ![cURL before](screenshots/extension-workflows-3/before-curl.png) | ![cURL after](screenshots/extension-workflows-3/after-curl.png) |
| ![Google Fonts before](screenshots/extension-workflows-3/before-google-fonts.png) | ![Google Fonts after](screenshots/extension-workflows-3/after-google-fonts.png) |
| ![Iconify before](screenshots/extension-workflows-3/before-iconify.png) | ![Iconify after](screenshots/extension-workflows-3/after-iconify.png) |
| ![Easy Dictionary before](screenshots/extension-workflows-3/before-easy-dictionary.png) | ![Easy Dictionary after](screenshots/extension-workflows-3/after-easy-dictionary.png) |
| ![IP Geolocation before](screenshots/extension-workflows-3/before-ip-geolocation.png) | ![IP Geolocation after](screenshots/extension-workflows-3/after-ip-geolocation.png) |
| ![Cheatsheets before](screenshots/extension-workflows-3/before-cheatsheets.png) | ![Cheatsheets after](screenshots/extension-workflows-3/after-cheatsheets.png) |
| ![Timezone Converter before](screenshots/extension-workflows-3/before-timezone-converter.png) | ![Timezone Converter after](screenshots/extension-workflows-3/after-timezone-converter.png) |

### Failures and gaps that stay

- **IP Geolocation** uses `http://ip-api.com` without encryption. Droidcast allows only HTTPS, on purpose.
- **Reddit Search** gets “404 Not Found” from Reddit. The same request from a computer got the same answer on that day, so this is not about Android.
- **Iconify** cannot show animated icons, for example those of the Line-MD set. Droidcast refuses animated SVG files. The other icons and both copies are right.
- Search in a list or grid finds the typed text but does not put the best match first, as Raycast does. “bash” in Cheatsheets comes after “bash-arrays”, and “.mt-4” in Tailwind CSS after “.-mt-4”.
- A required choice without a default, such as the sort order of Timezone Converter, has to be made before the first run. What Raycast does here was not checked.
- Easy Dictionary asks for the list of installed apps. The workflow refuses, and the translation works without it.

### How it was run

The method is that of [batch 002](#how-it-was-run-1), with the workflows in [`store_workflow_cases_003.py`](../scripts/store_workflow_cases_003.py). Expected values come from elsewhere: the same public service asked separately, the published source of a cheat sheet, the time zone rules of the computer, or macOS reading the QR code from the screen. No account, key or personal data was used. The public address that My IP shows is compared but not recorded.

The app is commit `e15c835f151b` on Android 16 (API 36, arm64) emulators with WebView 133.0.6943.137: tablet 1920x1200 and phone 1080x2340.

Several rows first said `needs-triage` because of the script: a wrong action title, a row that was not scrolled into view, a question of Droidcast, Chrome or the YouTube app that it did not expect, or an earlier screen read again while a video kept the current one moving. Those steps were corrected and run again. In some runs the YouTube app stood on its home page. While it stays open, Android only shows that page again for the same address, also without Droidcast, so that step closes the YouTube app before each of at most three tries. Two workflow texts were made more exact on the way: Easy Dictionary refuses the app list, and Timezone Converter chooses a sort order.

### Not tested

- Everything outside the listed workflows, including other settings, other actions and the other commands of these extensions.
- Whether translations, suggestions or search results are good.
- Offline use, 200% text, short landscape, TalkBack, physical devices, and Android versions other than 16.

### Versions

| Extension | Store author | Archive SHA-256 |
| --- | --- | --- |
| Google Search | `mblode` | `cf38fd326db29c8c88ff0191e38dd8834f2b46efe87378bc19c53d4e4bea7107` |
| GIF Search | `josephschmitt` | `fcb20743ad1bb9d785667ee512b90c2d829ca6c57170921045d02ca2899de7b8` |
| YouTube | `tonka3000` | `4daeb062e6adc8af978ddda7a708da30aa301ce105529930d1f08b076802e942` |
| Tailwind CSS | `vimtor` | `c9bf8242916827a04c9395728878c3ef5f393255e2dc00247135860fad9bcd50` |
| Emoji Search | `FezVrasta` | `002c79c20a82ce8c86041de793ce9ea88356f35e83db63ef7a0a2e49f0b1741b` |
| Perplexity | `third774` | `9692310d2664abdee53f532c0be7b1466bdc0e1879da60ae6a2a3a84b27e1163` |
| Google Maps Search | `ratoru` | `0956913c5fbb70a61e6cc59788ba83a67abf7ab95ba1ed7a3d6a49fb467a31af` |
| Easy Dictionary | `isfeng` | `5043c6a91db2d1395d2b6fbaaa5e3dc5a9a3952afef0628ef7a052780f48ddde` |
| Raycast Explorer | `raycast` | `d46d2947608b80c3386c6287424d1ce202b48d32c284b476d90616d6ceed859c` |
| MyIP | `Kang` | `f7490c25b407c76d322c78ed57b271002a40bbc61ee8836f9466c28c0ed98e72` |
| QR Code Generator | `Melvynx` | `ac6a819f018bd5e5db8cba34c45bba91a7e34a4594731e3f82c0f4f7f0d0d9c2` |
| ray.so | `garrett` | `9c0d9ec22ebe6e4f921c15a917666396bba0d98feecdf4364021f9f76da8d6ab` |
| Random Data Generator | `loris` | `226c7a612cf26a1488aa4cfa7b72ccac78ec994fa783ee7832c33215eb6e490d` |
| Cheatsheets | `destiner` | `e0011335e43b137a932982c1ef8b11f23b134cc3e2da8fdb918b30113c5800e3` |
| cURL | `jonathangiardino` | `5060ac40c286cdea57e87b7286593b4b5f75d41dada7231b6745742b0f643be3` |
| Google Fonts | `GastroGeek` | `46ae8c964f5f1d970e1c8bf253a919348bc45d96845f8360a35729e510f8ac7f` |
| IP Geolocation | `koinzhang` | `3e9020a8c5204e22570c3fb66eba12e5e223908c907604a29d5a78da75fa8078` |
| Iconify — Search Icons | `destiner` | `26f6d234c87d8545dc1dd2c785d5520c58a392948ede4ebc714dbe0648f6be97` |
| Reddit Search | `ewlcheng` | `2f7329f3e2c6a10eb4f3c398b8111b8677c080322f91b393f1c2b9474a4ce08f` |
| Timezone Converter | `joao.mainka` | `6ed8e985ace797e2260630eb612784b16fab08edf457945e97e356d64220a055` |

## Batch 002: current Store versions, through the real app

This batch gives every command left in [#95](https://github.com/moikdev/droidcast/issues/95) a result, and adds fourteen commands from ten popular extensions that need no key or account. **It uses different bundles from the batches below.** The nine frozen archives of batch 001 are not kept in this repository. Raycast Store now serves other files for eight of them, and answers 404 for the ninth, Palette Colors by `douglas-pires`. The older results keep their own versions, and these do not replace them.

[`batch-002-snapshot.json`](validation/extension-compatibility/batch-002-snapshot.json) holds the versions and command hashes, [`batch-002-results.json`](validation/extension-compatibility/batch-002-results.json) the results.

**Working** means only that the workflow in that row gave the expected result. Other actions, settings and commands of the same extension are untested.

### The twenty commands from #95

| Command | Tablet | Phone | What was done, and what had to happen |
| --- | --- | --- | --- |
| `uuid-generator/generateV7` | Working | Working | Type a count of 3, run, read the clipboard: three distinct UUIDs with version 7, the RFC variant and a time inside the run. |
| `uuid-generator/generateUlid` | Working | Working | Type a count of 3, run, read the clipboard: three distinct, increasing ULIDs with a time inside the run. |
| `uuid-generator/generateTypeID` | Working | Working | Type the prefix “user” and a count of 2, run, read the clipboard: two TypeIDs whose suffix decodes to a UUID v7 made during the run. |
| `uuid-generator/parseTypeID` | Working | Working | Type the example from the TypeID specification, run, read the clipboard: the UUID the specification gives. |
| `uuid-generator/formatUuid` | Working | Working | Type a UUID in capitals without hyphens, run, read the clipboard: the same digits with hyphens. |
| `uuid-generator/packTypeID` | Working | Working | Type the prefix “order” and a UUID, run, read the clipboard: the TypeID computed from the specification. |
| `json-format/formatSelection` | Working | Working | Select Unicode JSON in another app, review it, run, read the clipboard: the exact text indented with tabs; the source is unchanged. |
| `json-format/formatJsonLines` | Working | Working | Paste a Unicode JSON array into the form, choose View Result, copy it: one compact JSON value on each line. |
| `json-format/formatToJsonValue` | Working | Working | Paste text with quotes, a backslash, a line break and Japanese, copy it: the exact JSON string. Open the command again: the text is still there. |
| `lorem-ipsum/paragraphs` | Working | Working | Type 3, run, read the clipboard: three paragraphs of 4 to 8 sentences. |
| `lorem-ipsum/sentences` | Working | Working | Type 5, run, read the clipboard: five sentences of 4 to 16 words. |
| `lorem-ipsum/ai-generate` | Failed | Failed | Type a topic and run. AI is not available to extensions, so the command must say so and leave the clipboard alone. **Result:** “You don't have access to AI.”, with Droidcast's reason under it. The clipboard is unchanged. **Since then:** extensions can use AI, and this command [works with a mock provider](EXTENSION-AI.md#checked-with-store-extensions) on a tablet. |
| `weather/menubar` | Unsupported | Unsupported | Open the command from search: Droidcast must explain that it cannot run. **Result:** “This command needs a desktop menu bar. It can be installed, but cannot run on Android.” |
| `translate/translate-form` | Working | Working | Choose Japanese in the preferences, type “hello”, wait for the translation, copy it. |
| `translate/instant-translate-copy` | Working | Working | Select “hello” in another app, review it, run, read the clipboard: the Japanese greeting; the source is unchanged. |
| `translate/instant-translate-paste` | Working | Working | Turn on [Paste into apps](PASTE-INTO-APP.md#extensions). Select “hello” in another app, review it, run, choose Cancel in the question: nothing is copied. Run it again and choose Paste: the Japanese greeting replaces the selection. |
| `translate/instant-translate-view` | Working | Working | Select “hello” in another app, review it, run: the Japanese greeting is shown; the source is unchanged. |
| `translate/translate` | Working | Working | Type “hello” in the search field, wait for the Japanese row, copy it. |
| `translate/quick-translate-view` | Working | Working | Type “hello” in the search field, wait for the Japanese and English rows, copy the first. |
| `translate/quick-translate` | Working | Working | Select “hello” in another app, review it, run: the results command opens with the text already filled in; copy the Japanese row. |

### Popular extensions

| Command | Tablet | Phone | What was done, and what had to happen |
| --- | --- | --- | --- |
| `change-case/convert-kebab-case` | Working | Working | Turn on Paste into apps. Select “Hello Big World” in another app, review it, run with the default Paste action, choose Cancel in the question: nothing is copied. Run it again and choose Paste: `hello-big-world` replaces the selection. |
| `change-case/change-case` | Working | Working | Copy “hello big world”, open the list, find Constant Case, copy it. |
| `word-count/count` | Working | Working | Copy two lines of text, open the form: characters, words, sentences and paragraphs match a hand count. Turn off whitespace: the characters without spaces. |
| `unix-timestamp/current-timestamp` | Working | Working | Run, read the clipboard: the time of the run in seconds. |
| `unix-timestamp/timestamp-to-date` | Working | Working | Type 1700000000, convert: 14 November 2023, 10:13:20 PM UTC. |
| `unix-timestamp/date-to-timestamp` | Working | Working | Type 2026-02-03 04:05:06 into six fields, convert, read the clipboard: the UTC time in seconds. |
| `password-generator/copy-random-password` | Working | Working | Run twice, read the clipboard: two different 16-character passwords with a digit and a special character. |
| `password-generator/generate-random-password` | Working | Working | Type a length of 24, turn off special characters, generate, read the clipboard: 24 letters and digits. |
| `cron-description/index` | Working | Working | Type “30 4 * * 1”: the description and the next Monday at 4:30; copy the description. Then a wrong expression shows an error. |
| `diff-checker/check-diff` | Working | Working | Type two three-line texts that differ in the second line, find the difference: one removed and one added line. |
| `hacker-news/frontpage` | Working | Working | Open the front page: the listed stories are those of the same public feed; copy the first link. |
| `unicode-symbols/index` | Working | Working | Search “snowman” in the grid, copy the first symbol: U+2603. Open the command again: it comes first, as a recently used symbol. |
| `todo-list/index` | Working | Working | Type “Buy tea”, create it, stop the app and open the command again: the item is still there; mark it as completed and open the command once more: it is still completed. |
| `xkcd/index` | Working | Working | Find comic 2347: its title, text and picture; open the command again: Last Viewed shows the same comic. |

### How it was run

[`scripts/store_workflows.py`](../scripts/store_workflows.py) works the screen the way a person does. It installs the extension from Raycast Store inside the app, checks that the installed files are the frozen ones, finds the command by search, types, taps, and reads the clipboard by pasting into a separate test app. Selected text comes from that app too, through the review screen and its Run button. Expected values are computed in [`store_workflow_cases.py`](../scripts/store_workflow_cases.py), not taken from the extension: the TypeID specification's own example, a separate port of js-beautify, hand-counted text, or the public feed a list is built from.

The app is commit `b4411f6a6e18` on Android 16 (API 36, arm64) emulators with WebView 133.0.6943.137: tablet 1920x1200 and phone 1080x2340.

The two commands that paste, `translate/instant-translate-paste` and `change-case/convert-kebab-case`, were run again on the same layouts after extensions could paste, with app commit `ac7daf1e9a36`. Before that they were partial: Droidcast could only offer a copy. While pasting is off they still do. On the same build, outside this table, the default paste actions of `change-case/change-case` (Constant Case) and `unicode-symbols/index` (snowman) each replaced selected text in another app without a question, on both layouts.

```sh
python3 scripts/extension_bundle_snapshot.py --limit 15 \
  --plan docs/validation/extension-compatibility/batch-002-plan.json --output artifacts/extension-catalog/batch-002
python3 scripts/store_workflows.py --adb "$ANDROID_HOME/platform-tools/adb" --serial emulator-5580 \
  --bundles artifacts/extension-catalog/batch-002 --output artifacts/workflows
```

The script needs the debug app and its test app installed. It stops the app and replaces the clipboard, so use a test emulator. A row it cannot judge says `needs-triage` and needs a person to look. That includes a newer Store version: it is not tested under the old hash. Several rows did on the way: the driver scrolled a list too early, swiped outside the palette or lost characters. Those runs were repeated and are not in the results.

### What this found

- **Todo List stopped while loading.** Android's WebView hides `SharedArrayBuffer`, which Node always has, and its lock file needs `fs.openSync`. Both now work. So does `Atomics.wait` with a time limit, which it uses while its list is locked and which a web page normally refuses.
- **Translate lists 250 languages with no way to search them.** Dropdowns with more than ten options, in preferences and in forms, now have a search field. Tag pickers and the filter beside a search field do not.
- **“You don't have access to AI.” reads like a missing subscription.** In this batch, Droidcast said under it that it did not offer AI to extensions yet. It now offers to [set up AI](EXTENSION-AI.md) there.
- **Unicode Symbols showed “Image unavailable” for every character.** The SVG check refused a whole picture over `alignment-baseline`. It now ignores that attribute and `dominant-baseline` when they only shift text a little. A picture whose text hangs from its position is still refused, because Droidcast would draw that text a line too high.
- **Hacker News and Quick Translate needed the List dropdown and controlled search text** from [#181](https://github.com/moikdev/droidcast/pull/181). Before that work reached this branch, Hacker News stayed empty and Quick Translate left the search field blank.

### Not tested

- Everything outside the listed workflows, including other settings, other actions and the other commands of these extensions.
- AI answers, and the weather itself. Show Weather was not part of this batch.
- Whether translations are good. Only that “hello” becomes “こんにちは”.
- Offline use, 200% text for every row, short landscape, TalkBack, physical devices, and Android versions other than 16.
- Tailwind CSS could not be frozen or installed at that time: its source map is over the 16 MB limit for a single file. It is part of batch 003.

### Versions

| Extension | Store author | Archive SHA-256 |
| --- | --- | --- |
| UUID Generator | `jmaeso` | `6a930f875a85a943e7e86fe4f540481e48f1780f62a4930f518f33cd32a5e2ba` |
| Format JSON | `destiner` | `216de3c0a35f03ccffa0bf35111cdf1c8d81ccb5d78f5e82a2e8d6ed250f7cf1` |
| Lorem Ipsum | `AntonNiklasson` | `3dc00fdb93783a8592b4351653a36ff70d7fe97870cfb18c59575370a321fc35` |
| Google Translate | `gebeto` | `eb86a30a36e15714fd98ec51d5caf330997c438695232523e696afbd34042b31` |
| Weather | `tonka3000` | `afc715bd444bf54d3e6c66a61d0ae55227f9107de62cf7e161736a9eaef69e29` |
| Change Case | `erics118` | `07d0aa24111776e7da8fb286f961a2305d0706040857c957dad46c018e75f485` |
| Word Count | `itsmingjie` | `6dc5ca977919111780af1dfbb2084e4e5c2bca3957781bb86471a0a50ba931e5` |
| Unix Timestamp | `destiner` | `c775abf1fda254e702cc7cea06a41f496be6caa71022b9b2ed5e256504c5a4f3` |
| Password Generator | `joshuaiz` | `ec3146bc4f88ae67d404b11d03ba776e4e5e5299cc96fb70cb43ecf3d7210f82` |
| Cron Description | `niall-maloney` | `465fd7c78746e0bb7ce43113749b3880a4690b825cbcc88df64f17a8bfb1bc0b` |
| Diff Checker | `destiner` | `062e65bf81b968a07dac35efe1e652903765ff123680cc69a4a29081cd2c1972` |
| Hacker News | `thomas` | `ffc99116df88d7faceb4a546cf0f4b78d8a07d1c87c381e0ebe273783053965d` |
| Unicode Symbols Search | `mmazzarolo` | `d3933f4185df1461b5ba7446ba9ab1d2130917b02271415cd43ce0e624567736` |
| Todo List | `maggie` | `1bdc444d281ce81e2644d50933fd89c5d66d9b746972202bc841b61334531d1a` |
| XKCD Comics | `maggie` | `c01a5cfffb1316c89dfe8569d14d0e3cc6ebcca891a1fa75d4af2b6162972c1e` |

## Offline commands and completed touch Return

The [offline report](OFFLINE-COMMANDS-AND-RETURN.md) and [checkpoint](validation/offline-workflows/checkpoint.json) bind eleven newly exercised commands in three frozen bundles. All listed workflows complete on tablet and phone with the `ed38313` app / `5c06415` harness. The final set has **48 executions / 17 whole cohorts / 326 restoration checks**, including Return ownership, keyboard/pending behavior, representative enlarged-font workflows on all layouts, and existing reviewed-input regressions. Four matched controls have zero JUnit passes at their intended missing-control/initial-target assertions, followed by repaired positives. Historical app/harness identities and failures remain distinct.

| Frozen bundle | Newly completed listed workflows | Scope |
| --- | --- | --- |
| UUID Generator | `generateV7`, `generateUlid`, `generateTypeID`, `parseTypeID`, `formatUuid`, `packTypeID` | Independent vectors or timestamp/version/variant checks, exact fresh Copy, owned history where applicable, touch return. |
| Lorem Ipsum | `paragraphs`, `sentences` | Exact requested counts, bounded output, fresh Copy and touch return. |
| JSON Format | `formatSelection`, `formatJsonLines`, `formatToJsonValue` | Explicit reviewed Run/source return, readable invalid input, exact native code/Unicode Copy and same-process owned input retention, as detailed per command. |

Seven #95 declarations were unattempted at that point; batch 002 above covers them with newer versions. Preference seeding/editor setup, 200% samples, private restoration, physical/OEM/accessibility and whole-Store limits remain explicit in the report. This does not reclassify the pinned source inventory or older workflow populations.

## Native Detail audit repair

The [repair checkpoint](EXTENSION-MARKDOWN-DETAIL-REPAIR.md) records four commands in three frozen bundles on the `8e75546` app/test pair. Its twelve workflow executions are part of the 185 positive same-APK executions: six Blue cases retain their completed v2 receipts; JSON three and the two-command Mood scenario three execute in v3 after transport recovery with the bounded runner. The failed transport cohort and separate recovery earn no workflow credit. Actual output/Copy/source return, owned persistence/detail toggles and SVG/metadata retain their listed scope. The initial `4bb10aa` observations below remain historical. The blank-image observation had no explanation then; its [cause](EXTENSION-IMAGE-READINESS.md#cause-of-the-blank-image) was found later, in the tests and not in the app. Static inventory remains untested.

## Native Markdown/Detail follow-up

The [native rendering milestone](EXTENSION-MARKDOWN-DETAIL.md) refreshes four named commands in three frozen bundles on implementation `4bb10aa`. JSON and the Mood scenario run on tablet100%, phone200% and landscape200%; HTML Colors also runs on all six 100%/200% profiles. These twelve scenarios retain their own archive/command/app/test identities and do not rerun or reclassify the earlier sixteen-command batch.

| Frozen command | Listed current outcome | Limit |
| --- | --- | --- |
| `json-format/formatSelectionAndShow` | Native exact monospace output after explicit reviewed Run; fresh exact Copy and unchanged owned external source return. | Other formatter commands/configurations and arbitrary callers remain untested. |
| `mood/record-mood` + `mood/search-moods` | Exact persisted entry; new Search respects false/true detail mode, renders native notes, toggles by touch and preserves saved bytes/caller. | AI/charts/drafts/storeValue and other actions remain open. The old 350c2fe raw-Detail observation below is historical. |
| `html-colors/html-color` | Default Blue SVG/HEX/RGB metadata, actual detail toggle, exact HEX Copy and return. | Overall command remains partial: dropdown/accessory modes, other colors/actions untested. |

Startup/rendering/interaction/destination/configuration/service phase outcomes are retained separately. Static **3,491 directories / 11,153 declarations remain untested**, and Store-reported commits are not source-correspondence certification.

## Typed Form workflows

The separate [typed Form milestone](EXTENSION-TYPED-FORMS.md) exercises frozen Mood and Checksum bundles on the repaired `350c2fe` app, with its current compiled instrumentation. The earlier `55e641a` observations retain their original identities. These are two scenarios spanning three named commands on tablet 100%, phone 200% and short landscape 200%. Their six real-workflow executions are part of an eighteen-execution group that also checks reset and typed-error correction. They are not eighteen Store compatibility passes, and they do not rerun the earlier sixteen-command batch.

| Frozen command | Tablet / phone / landscape | Exercised workflow and limit |
| --- | --- | --- |
| `mood/record-mood` | Working / working / working for listed workflow | Touch-edit date/time and tags, enter owned Unicode notes, save one exact persisted entry and verify its bytes in a fresh Search session. AI, charts, drafts and storeValue are untested. |
| `mood/search-moods` | Partial / partial / partial | Reload the exact saved entry and return to the caller. Existing raw-Markdown rendering and Detail visibility despite `isShowingDetail:false` remain unresolved. A passing data/persistence probe does not clear rendering parity. |
| `checksum/hashfile` | Working / working / working for listed workflow | Set the actual command preference, select an owned Unicode file through DocumentsUI, verify all four hashes, select a laid-out SHA-256 row and require a fresh explicit Copy to replace a new sentinel. Back to Form, caller-query restoration and retained imported bytes are checked. Other providers/configurations/actions are not certified. |

The [workflow receipt](validation/extension-compatibility/typed-forms/audit-repair/real-workflow-verification.json) and [bundle identities](validation/extension-compatibility/typed-forms/bundle-identities.json) bind exact archive/command hashes. Store-reported commits remain distinct from the pinned source inventory. Its 3,491 directories and 11,153 declarations remain statically untested. Historical Copy checks without a fresh sentinel do not earn explicit-action credit; the current protocol preserves their original outcomes separately.

## HTTP startup follow-up

The separate [HTTP startup repair](EXTENSION-HTTP-STARTUP.md) records the original owned-root error, the intermediate CPU error, matched negative controls and the repaired `965d470` app/test pair. The same frozen HTTP command now completes native 404 search, Copy Code and touch return on both layouts. Fresh sixteen-command collectors on this runtime complete **12 listed workflows per layout**, with three still partial and Weather still failing at the service request. All eleven previously working workflows are preserved. The [new checkpoint](validation/extension-compatibility/http-startup-checkpoint.json) keeps these new binaries and observations separate from the original batch below. Neither checkpoint certifies full Store/source parity.

## Batch 001 checkpoint

The frozen `eef1b8d` app/test pair ran sixteen named commands on each layout, followed by one focused tablet history workflow. **Eleven commands have a completed listed workflow on both layouts; three remain partial and two have observed workflow failures.** The broad tablet run itself records ten working, three partial, two failed and one untested row. Its history row was interrupted by the SystemUI clipboard-dismissal helper before opening History. The same-APK focused run supplements that row; it does not rewrite the broad result. Phone records eleven working, three partial and two failed rows.

The [checkpoint](validation/extension-compatibility/batch-001-checkpoint.json) binds all 119 Android/build source hashes, six Python tool/test hashes, both APKs, the original nine archives, command hashes and all **70 raw PNG/XML/frame-receipt sets**. Three one-test collectors completed; their **33 command observations are not 33 compatibility passes**. All **41 host cleanup checks** passed (13 tablet, 15 phone, 13 focused tablet), and every recorded workflow returned by Back/Close with the caller query preserved. Installed APK hashes were reconfirmed afterward; the dedicated emulator was idle, unprivileged and restored to physical geometry/font/settings.

Environment: `Tinycast_Tablet_API_36`, API36 arm64, Android System WebView `133.0.6943.137`; tablet 1920×1200/240 dpi and phone 1080×2340/420 dpi, font scale 1. Input uses Compose pointer actions and text semantics. Local debug/test builds, **147 JVM cases**, **44 Python cases normally and optimized**, and lint **0 errors/43 warnings** pass. The Python receipts were produced at `bc06044`; all six tool/test sources are unchanged at `eef1b8d`. Actual hosted CI and independent audits are reported separately on the final PR head.

The later `06d16ed` collector revision adds an explicit fixture opt-in before reading fixture data. Its [separate checkpoint](validation/extension-compatibility/batch-001-opt-in-checkpoint.json) verifies the old missing-fixture failure, the repaired assumption skip and a freshly configured History workflow on the new APK pair. All 25 additional cleanup checks pass. Debug/test builds, 147 JVM cases and lint 0 errors/43 warnings also pass for that revision. The production sources, Python tooling and workflow/capture bodies are unchanged. The 33 earlier observations and 70 captures above retain their **`eef1b8d` binary identity**; they are not claimed as a full rerun on `06d16ed`. Two additional raw captures accompany the new configured probe.

In the table, “Working” means **tested-working-for-listed-workflow**, with the limits in its row. It is not certification of every command, action, configuration or environment in that extension.

| Frozen command | Tablet / phone | Exercised workflow or remaining limit |
| --- | --- | --- |
| `uuid-generator/generate` | Working / working | Enter count two; verify two distinct UUIDv4 clipboard values. |
| `uuid-generator/generateV5` | Working / working | DNS namespace and owned name; exact deterministic UUIDv5 output. |
| `uuid-generator/viewHistory` | Focused working / working | Generate owned values, reopen History and copy a persisted value. Tablet broad interruption remains untested in its original receipt. |
| `oklch-color-converter/convert-color` | Working / working | Type red, select OKLCH, check numeric conversion and exact displayed clipboard copy. |
| `palette-colors/index` | Working / working | Copy displayed colors, select Contrast by touch and reopen with the persisted scheme/items. |
| `base64/encode`, `base64/decode` | Working / working | Exact owned Unicode clipboard round trip. |
| `base64/index` | Working / working | Copy the clipboard-derived encoding, type new native search input and copy its exact encoding; filtering stays disabled as the extension requests. |
| `json-format/formatClipboard` | Working / working | Format owned JSON with two-space indentation and unchanged values. |
| `json-format/index` | Working / working | Native Form input → Actions / View Result → Detail → verified clipboard output. |
| `lorem-ipsum/words` | Working / working | Native argument seven; verify seven alphabetic clipboard words. |
| `json-format/formatSelectionAndShow` | Partial / partial | Empty/loading Detail observed for five seconds, owned clipboard unchanged. No external selection supplied; no formatted selected-text output or bridge-error receipt certified. |
| `translate/translate-form` | Partial / partial | Owned `hello` reaches Form state with English/Japanese preferences; no Japanese result verified within 60 seconds. Service/bridge result needs diagnosis; no translation or copy success claimed. |
| `translate/instant-translate-copy` | Partial / partial | No-selection HUD and unchanged owned clipboard. Translation and selected-text replacement are unverified. |
| `http-status-codes/index` | Observed failure / observed failure | Startup rejects a filesystem `realpathSync` request. No status List or 404 copy workflow completes; [#75](https://github.com/moikdev/droidcast/issues/75). |
| `weather/index` | Observed failure / observed failure | Tokyo request yields the extension's `List.EmptyView` with “Could not fetch data from wttr.in · Failed to fetch”. Native UI shows “No results”; hourly destination is unverified. This is an observed service workflow failure, not a blanket Android-incompatibility classification. |

Persistence above means a new command session in the same process. Native preference editing, Store UI installation, process-death and airplane-mode operation are not certified by this batch. The other eighteen declarations in these nine bundles remain untested, as does the larger source inventory for these exact source versions.

Real tablet Form input and phone Detail destination from the same frozen build:

![Owned JSON in native Form](screenshots/extension-compatibility/batch-001-tablet/workflow-json-format-index-f21eab79-form-input.png)

![Formatted JSON Detail and copy destination on phone](screenshots/extension-compatibility/batch-001-phone/workflow-json-format-index-f21eab79.png)

Real HTTP startup failure and selected-text no-selection branch:

![HTTP filesystem startup error](screenshots/extension-compatibility/batch-001-tablet/workflow-http-status-codes-index-604c4097.png)

![Instant Translate Copy no-selection branch](screenshots/extension-compatibility/batch-001-phone/workflow-google-translate-instant-translate-copy-d11e8082.png)

## Freeze a bounded batch

Run from the repository root with Python 3.10+:

```sh
python3 scripts/extension_bundle_snapshot.py \
  --plan docs/validation/extension-compatibility/batch-001-plan.json \
  --output artifacts/extension-catalog/my-frozen-batch \
  --limit 9
```

The first metadata response and archive are pinned in an owner-only local cache. Repeat the command to resume; `--limit 0` rebuilds the export without new retrievals. Permanent errors need `--retry-errors`. An incomplete batch, a missing planned command or an integrity failure returns a nonzero exit status. A frozen snapshot remains **untested**, including after a separate execution report has been written.

The downloader requests only the fixed public Store metadata endpoint and the exact HTTPS Store release host. Requests have a 20-second timeout, one retry for transient failures and serial pacing. Each archive is bounded to 32 MiB, 4,000 entries, 16 MiB per file and 96 MiB expanded data. A larger source map is left out, as in the app. Unsafe, duplicate, encrypted and special-file entries are rejected. The tool hashes the archive, manifest, file inventory and each declared command; it executes no extension code, package script or dependency.

Raw metadata can contain signed download addresses. It stays in the private cache and is never the device fixture or a public evidence file. The export omits those addresses, preference defaults and non-semver dependency addresses. A Store-reported commit is identified as reported metadata; it is not independent certification of source correspondence. A fresh cache may retrieve a different Store version. Reuse the original hash-matching archives for the same checkpoint; never silently substitute a newer build.

Batch 001 plans nine bundles with **34 declared commands and 16 named workflow commands**. The source directory `google-translate` uses Store package name `translate`. The [plan](validation/extension-compatibility/batch-001-plan.json) and [untested frozen snapshot](validation/extension-compatibility/batch-001-snapshot.json) retain their separate identities.

## Execute on the dedicated emulator

Use the owned `Tinycast_Tablet_API_36` emulator with ordinary adbd and app UIDs. Set `ANDROID_HOME`, or provide the SDK in `local.properties`. Build with the repository's supported Java version and an explicit source stamp:

```sh
DROIDCAST_BUILD_COMMIT="$(git rev-parse HEAD)"
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest \
  -PdroidcastBuildCommit="$DROIDCAST_BUILD_COMMIT"

python3 scripts/test-extension-workflows.py \
  --serial emulator-5580 --avd Tinycast_Tablet_API_36 --layout tablet \
  --output artifacts/extension-catalog/my-run-tablet \
  --bundle-snapshot artifacts/extension-catalog/my-frozen-batch/snapshot.json \
  --apk app/build/outputs/apk/debug/app-debug.apk \
  --test-apk app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

Archive the source identity, build log and both APK hashes together before execution. The runner copies both inputs into its new output directory and verifies installed APK bytes. Use `--layout phone` and a new output directory for the phone viewport. Runs are serial; never replace another instrumentation owner or restart an unfinished run without inspecting its journal and verifying cleanup.

The runner rejects other devices/AVDs, root adbd, active instrumentation, existing display overrides and active accessibility services before fixture mutation. These guards use explicit checks and also operate under optimized Python. It validates every archive and reconstructs command declarations before preparing a minimal device fixture; arbitrary cached fields and signed metadata are excluded. The total archive bound for execution is 256 MiB.

Each command gets a random owned cache/data identity registered in a recovery lease before files are created. Native archive extraction is exercised; Store browsing, download UI and persistent installation are not. Existing installed extensions and their data/preferences are fingerprinted and preserved. Only owned fixture text and nonsecret test preferences are used. Native argument controls are exercised where specified; seeded preferences do not certify native preference editing.

The collector records archive extraction, startup, rendering, interaction/action, destination, persistence, touch return and cleanup separately. Clipboard output is checked against controlled values. Persistence checks reopen a command in the same app process; they do not certify process-death recovery. Back/Close actions must close the command and retain the caller query. Cleanup restores palette/emoji preferences, settings and geometry, removes only leased data and verifies ordinary UIDs. A failed cleanup keeps the relevant lease for recovery.

Without the fixture-hash argument, the collector is skipped through an explicit JUnit assumption. A supplied hash must be well formed and match the uploaded fixture. Supporting commands are identified separately; phase progress can belong to such a command. In particular, the interrupted broad tablet History row reached its supporting generator, not History itself. The focused result is the actual History workflow evidence.

**A passing collector is not a compatibility pass.** Inspect every command's status and exact workflow. A test assertion or timeout needs triage; it does not automatically prove Android incompatibility. Empty/loading screens do not certify the requested action. Selected-text observations without an external selection do not certify an Android selected-text replacement.

## Evidence and limits

Captures are raw Android PNGs with native hierarchy XML and frame receipts. Collection waits for matching native semantics and actual display frames, dumps XML before the PNG, and checks that the session/runtime state stayed stable throughout capture. Runtime-tree diagnostics are retained for investigation. IME hiding for a frame is explicitly labeled; it is not a touch IME-transition certification. Review raw files for credentials, signed addresses and unrelated data before copying any into public docs.

The initial tablet attempt is retained as preliminary: its capture path could race native composition and show a loading screen after runtime state advanced. The next attempt stopped at a multiline error-text assertion; its native semantics contained the expected first line, but the harness had requested whole-string matching. Both attempts restored all 13 host cleanup checks. Neither is a completed final synchronized batch.

The Android production sources and upstream runtime assets remain unchanged in this tooling slice. [HTTP Status Codes startup](https://github.com/moikdev/droidcast/issues/75) is the first concrete runtime follow-up. The missing native `List.EmptyView` error explanation belongs to [#6](https://github.com/moikdev/droidcast/issues/6); an explicit session input through Android's process-text contract is proposed under [#19](https://github.com/moikdev/droidcast/issues/19). Translation Form/service diagnosis and remaining batches stay in #72. Broader Form readability [#71](https://github.com/moikdev/droidcast/issues/71), physical/OEM devices, other Android/WebView versions, accessibility and whole-Store coverage remain open. Do not derive a whole-catalog success percentage from this representative batch.


## Native transport follow-up under #95/#96

The [fetch-routing checkpoint](EXTENSION-FETCH-ROUTING.md) uses repaired app `b2545057…0e5e` and the same frozen Translate/Weather archives. On both phone and tablet, Translate Form receives owned `hello`, publishes a nonempty Japanese result, copies it exactly through Copy Translated and returns. Instant Translate Copy separately requires review → choose → explicit Run from a distinct owned caller; its observed service request contains the approved input, the clipboard equals the command's copy value, and source text/selection remain unchanged. These are successes for those configured paths only, with no translation-quality claim.

Weather's owned Tokyo request returns HTTP 200 and rows are rendered. It remains **partial**: retained prior-city data is possible, and forecast detail/actions and menu-bar behavior are untested. Collector passes are separate from command outcomes. These observations retain their exact app/test/archive identities and do not replace historical failures or update the statically untested inventory. The eighteen-declaration #95 queue was still open then; see batch 002.
