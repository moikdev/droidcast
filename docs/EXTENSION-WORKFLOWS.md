# Frozen extension workflow batches

This is the execution portion of [#72](https://github.com/moikdev/droidcast/issues/72), under [#7](https://github.com/moikdev/droidcast/issues/7). [Command discovery](EXTENSION-CATALOG.md) records declarations from a pinned open-source repository. A workflow batch executes specific prebuilt Store bundles on Android. These are different versioned populations; a Store result does not change the pinned source inventory's untested declarations.

## Batch 002: current Store versions, through the real app

This batch gives every command left in [#95](https://github.com/moikdev/droidcast/issues/95) a result, and adds fourteen commands from ten popular extensions that need no key or account. **It uses different bundles from the batches below.** The nine frozen archives of batch 001 are not kept in this repository. Raycast Store now serves other files for eight of them, and answers 404 for the ninth, Palette Colors by `douglas-pires`. The older results keep their own versions, and these do not replace them.

[`batch-002-snapshot.json`](validation/extension-compatibility/batch-002-snapshot.json) holds the versions and command hashes, [`batch-002-results.json`](validation/extension-compatibility/batch-002-results.json) the results.

**Working** means only that the workflow in that row gave the expected result. Other actions, settings and commands of the same extension are untested.

### The twenty commands from #95

| Command | Tablet / phone | With #181 and #198 | What was done, and what happened |
| --- | --- | --- | --- |
| `uuid-generator/generateV7` | Working | — | Type a count of 3, run, read the clipboard: three distinct UUIDs with version 7, the RFC variant and a time inside the run. |
| `uuid-generator/generateUlid` | Working | — | Type a count of 3, run, read the clipboard: three distinct, increasing ULIDs with a time inside the run. |
| `uuid-generator/generateTypeID` | Working | — | Type the prefix “user” and a count of 2, run, read the clipboard: two TypeIDs whose suffix decodes to a UUID v7 made during the run. |
| `uuid-generator/parseTypeID` | Working | — | Type the example from the TypeID specification, run, read the clipboard: the UUID the specification gives. |
| `uuid-generator/formatUuid` | Working | — | Type a UUID in capitals without hyphens, run, read the clipboard: the same digits with hyphens. |
| `uuid-generator/packTypeID` | Working | — | Type the prefix “order” and a UUID, run, read the clipboard: the TypeID computed from the specification. |
| `json-format/formatSelection` | Working | — | Select Unicode JSON in another app, review it, run, read the clipboard: the exact text indented with tabs; the source is unchanged. |
| `json-format/formatJsonLines` | Working | — | Paste a Unicode JSON array into the form, choose View Result, copy it: one compact JSON value on each line. |
| `json-format/formatToJsonValue` | Working | Working | Paste text with quotes, a backslash, a line break and Japanese, copy it: the exact JSON string. Open the command again: the text is still there. |
| `lorem-ipsum/paragraphs` | Working | — | Type 3, run, read the clipboard: three paragraphs of 4 to 8 sentences. |
| `lorem-ipsum/sentences` | Working | — | Type 5, run, read the clipboard: five sentences of 4 to 16 words. |
| `lorem-ipsum/ai-generate` | Failed | Failed | Type a topic and run. AI is not available to extensions, so the command must say so and leave the clipboard alone. **Result:** “You don't have access to AI.”, and now Droidcast's reason under it. The clipboard is unchanged. |
| `translate/translate-form` | Working | Working | Choose Japanese in the preferences, type “hello”, wait for the translation, copy it. |
| `translate/instant-translate-copy` | Working | — | Select “hello” in another app, review it, run, read the clipboard: the Japanese greeting; the source is unchanged. |
| `translate/instant-translate-paste` | Partial | — | Select “hello” in another app, review it, run. Android cannot paste into that app, so Droidcast offers a copy; copy and return. **Result:** the translation arrives by Copy, not by the paste the command promises. |
| `translate/instant-translate-view` | Working | — | Select “hello” in another app, review it, run: the Japanese greeting is shown; the source is unchanged. |
| `translate/translate` | Working | — | Type “hello” in the search field, wait for the Japanese row, copy it. |
| `translate/quick-translate-view` | Working | — | Type “hello” in the search field, wait for the Japanese and English rows, copy the first. |
| `translate/quick-translate` | Partial | Working | Select “hello” in another app, review it, run: the results command opens with the text already filled in; copy the Japanese row. **Result:** both rows show and copy, but the search field stays empty. #181 fills it. |
| `weather/menubar` | Unsupported | — | Open the command from search: Droidcast must explain that it cannot run. **Result:** “This command needs a desktop menu bar. It can be installed, but cannot run on Android.” |

### Popular extensions

| Command | Tablet / phone | With #181 and #198 | What was done, and what happened |
| --- | --- | --- | --- |
| `change-case/convert-kebab-case` | Partial | — | Select “Hello Big World” in another app, review it, run with the default Paste action. Android cannot paste into that app, so Droidcast offers a copy; copy and return. **Result:** `hello-big-world` arrives by Copy, not by paste. |
| `change-case/change-case` | Working | — | Copy “hello big world”, open the list, find Constant Case, copy it. |
| `word-count/count` | Working | — | Copy two lines of text, open the form: characters, words, sentences and paragraphs match a hand count. Turn off whitespace: the characters without spaces. |
| `unix-timestamp/current-timestamp` | Working | — | Run, read the clipboard: the time of the run in seconds. |
| `unix-timestamp/timestamp-to-date` | Working | — | Type 1700000000, convert: 14 November 2023, 10:13:20 PM UTC. |
| `unix-timestamp/date-to-timestamp` | Working | — | Type 2026-02-03 04:05:06 into six fields, convert, read the clipboard: the UTC time in seconds. |
| `password-generator/copy-random-password` | Working | — | Run twice, read the clipboard: two different 16-character passwords with a digit and a special character. |
| `password-generator/generate-random-password` | Working | — | Type a length of 24, turn off special characters, generate, read the clipboard: 24 letters and digits. |
| `cron-description/index` | Working | Working | Type “30 4 * * 1”: the description and the next Monday at 4:30; copy the description. Then a wrong expression shows an error. Quick typing was mixed up here; see below. |
| `diff-checker/check-diff` | Working | Working | Type two three-line texts that differ in the second line, find the difference: one removed and one added line. Quick typing was mixed up here; see below. |
| `hacker-news/frontpage` | Failed | Working | Open the front page: the listed stories are those of the same public feed; copy the first link. **Result:** “No results”. The command waits for its List dropdown, which this branch does not draw. With #181 the stories match the feed. |
| `unicode-symbols/index` | Partial | Partial | Search “snowman” in the grid, copy the first symbol: U+2603. Open the command again: it comes first, as a recently used symbol. **Result:** the right symbol is copied and remembered, but every picture says “Image unavailable”. |
| `todo-list/index` | Working | Working | Type “Buy tea”, create it, stop the app and open the command again: the item is still there; mark it as completed and open the command once more: it is still completed. It stopped while loading before this change. |
| `xkcd/index` | Working | Working | Find comic 2347: its title, text and picture; open the command again: Last Viewed shows the same comic. |

### How it was run

[`scripts/store_workflows.py`](../scripts/store_workflows.py) works the screen the way a person does. It installs the extension from Raycast Store inside the app, checks that the installed files are the frozen ones, finds the command by search, types, taps, and reads the clipboard by pasting into a separate test app. Selected text comes from that app too, through the review screen and its Run button. Expected values are computed in [`store_workflow_cases.py`](../scripts/store_workflow_cases.py), not taken from the extension: the TypeID specification's own example, a separate port of js-beautify, hand-counted text, or the public feed a list is built from.

The app is commit `bce83bb2ecd6` on Android 16 (API 36, arm64) emulators with WebView 133.0.6943.137: tablet 1920x1200 and phone 1080x2340. The column “With #181 and #198” is a local merge of this branch with those two open pull requests, on tablet, run only where they matter. It is not a published build.

```sh
python3 scripts/extension_bundle_snapshot.py --limit 15 \
  --plan docs/validation/extension-compatibility/batch-002-plan.json --output artifacts/extension-catalog/batch-002
python3 scripts/store_workflows.py --adb "$ANDROID_HOME/platform-tools/adb" --serial emulator-5580 \
  --bundles artifacts/extension-catalog/batch-002 --output artifacts/workflows
```

The script needs the debug app and its test app installed. It stops the app and replaces the clipboard, so use a test emulator. A row it cannot judge says `needs-triage` and needs a person to look. That includes a newer Store version: it is not tested under the old hash. Several rows did on the way: the driver scrolled a list too early, swiped outside the palette or lost characters. Those runs were repeated and are not in the results.

### What this found

- **Todo List stopped while loading.** Android's WebView hides `SharedArrayBuffer`, which Node always has, and its lock file needs `fs.openSync`. Both now work.
- **Translate lists about 240 languages with no way to search them.** Option lists longer than ten, in preferences and in forms, now have a search field.
- **“You don't have access to AI.” reads like a missing subscription.** Under it, Droidcast now says that it does not offer AI to extensions yet.
- **Quick typing can get mixed up in forms** when an extension answers late. The two rows marked above pass when typed one key at a time. [#198](https://github.com/moikdev/droidcast/pull/198) fixes this, and with it both pass at full speed. `quick_typing_failed_in` in the results names every field that needed slow typing; where only one layout has it, a busy emulator may have dropped the keys instead.
- **Unicode Symbols shows no pictures**, also with #181. Its SVG text uses `alignment-baseline`, and the SVG check in #181 refuses a whole picture over an attribute it does not know. Without that attribute the same picture passes the check.

### Not tested

- Everything outside the listed workflows, including other settings, other actions and the other commands of these extensions.
- A real desktop-style paste, AI answers, and the weather itself. Show Weather was not part of this batch.
- Whether translations are good. Only that “hello” becomes “こんにちは”.
- Offline use, 200% text for every row, short landscape, TalkBack, physical devices, and Android versions other than 16.
- Tailwind CSS could not be frozen: one of its files is over the 16 MB limit Droidcast sets for a single file, so installing it should fail too. That was read from the code, not tried.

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

The [repair checkpoint](EXTENSION-MARKDOWN-DETAIL-REPAIR.md) records four commands in three frozen bundles on the `8e75546` app/test pair. Its twelve workflow executions are part of the 185 positive same-APK executions: six Blue cases retain their completed v2 receipts; JSON three and the two-command Mood scenario three execute in v3 after transport recovery with the bounded runner. The failed transport cohort and separate recovery earn no workflow credit. Actual output/Copy/source return, owned persistence/detail toggles and SVG/metadata retain their listed scope. The initial `4bb10aa` observations below remain historical. The blank-image observation is still unexplained; later passes establish no repair. Static inventory remains untested.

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

The downloader requests only the fixed public Store metadata endpoint and the exact HTTPS Store release host. Requests have a 20-second timeout, one retry for transient failures and serial pacing. Each archive is bounded to 32 MiB, 4,000 entries, 16 MiB per file and 96 MiB expanded data. Unsafe, duplicate, encrypted and special-file entries are rejected. The tool hashes the archive, manifest, file inventory and each declared command; it executes no extension code, package script or dependency.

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
