# Opening Settings with Ctrl+Comma

Droidcast opened Settings in all four measured transitions on the Android 16 tablet. On both APKs, the input dispatcher sometimes reported a focused application with no focused window while switching activities. Each transition subsequently reached the General page. The intermittent no-focused-window ANR remains unexplained. [Issue #121](https://github.com/moikdev/droidcast/issues/121)

The historical failure stopped after three successful shortcut checks. The screenshot showed the palette. The subsequent hierarchy contained the system ANR dialog, Android reported an input-dispatch timeout, and the captured main-thread stack was in the message queue. The earlier broad run on that same APK had already passed the Settings step before encountering the separate typing discrepancy in #59. [Historical screenshot, hierarchy and stack](HTML-VIEWER-EVIDENCE.md#regression-checks)

## Matched tablet runs

On the dedicated API 36 arm64 tablet at 1920×1200 and 240 dpi, the guarded hardware runner recorded and saved Ctrl+Alt+Space, then sent Ctrl+F to focus the Settings search. With the shortcut service bound, the global chord opened the palette. Ctrl+Comma then opened General. The final hierarchy contained the page description and Global shortcut, and the focused window was Settings immediately before and after the screenshot. The hierarchy and screenshot were captured sequentially. [Saved binding](screenshots/settings-focus/current-binding.png) · [Current destination hierarchy](validation/settings-focus/final/2-current/destination.xml)

| Run, in order | Destination | Input samples | Samples with an app selected and no focused window | Host one-minute load | Guest one-minute load |
| --- | --- | ---: | ---: | ---: | ---: |
| Earlier 1 | [General](screenshots/settings-focus/1-earlier-destination.png) | 22 | 2 | 15.06–19.75 | 1.16–2.01 |
| Current 1 | [General](screenshots/settings-focus/2-current-destination.png) | 23 | 2 | 24.89–26.75 | 2.99–3.17 |
| Current 2 | [General](screenshots/settings-focus/3-current-destination.png) | 22 | 1 | 36.78–42.96 | 2.22–3.67 |
| Earlier 2 | [General](screenshots/settings-focus/4-earlier-destination.png) | 21 | 2 | 24.01–25.75 | 3.41–3.70 |

Each run passed all four UI checks and all twelve trace checks. The event log recorded entry of input focus and activity resume callbacks in palette-then-Settings order. The samples found a ready, drawn window for each activity and enabled, unfrozen input dispatch with the input filter active. No Droidcast ANR event appeared in these four trace intervals. The guest event log uses guest epoch time. Host phase markers and sample boundaries use monotonic time. Input, activity, window and load queries run sequentially. The gaps between samples leave the continuous duration of a focus change unknown, and the load readings do not establish what triggered the historical timeout. [Per-run traces](validation/settings-focus/final)

The measured APKs were the earlier `f29d95f5` and current `b4f3fe7c` binaries already used for the HTML Viewer investigation. Installed bytes were checked in each run. The host script at `8ab600c4` records only selected activity names, state flags, timing and load from the system reports. The four earlier exploratory passes used `9829feba`, before the final trace assertions and screenshot focus guards. Their receipts are retained separately. [Binary and script identities](validation/settings-focus/identities.json) · [Exploratory traces](validation/settings-focus/initial)

## Omitted-shortcut control

On the current APK, a separate runner omitted the Ctrl+Comma injection and labeled the omission in its trace. The first three cases passed. The destination assertion timed out while the palette was visible. The trace also lacked a return to Settings in both the input-focus and resume events. This control exercises detection of a missed transition. The historical ANR has a different failure record. [Control screenshot](screenshots/settings-focus/omitted-comma-palette.png) · [Trace and source difference](validation/settings-focus/omit-comma)

## Full shortcut suite and local checks

The unmodified one-round suite passed all 16 cases on the current APK, including the Settings destination, warm document shortcut, exact external typing and service reconnect. This run used the normal runner without the focus sampler. Each of the four measured runs, the omitted-key control and the full-suite run passed four restoration checks. The outer harness also verified five conditions for each run, covering the installed app hash, preference bytes, original accessibility settings, unprivileged adbd and the app UID. These comparisons cover the same emulator boot. [Full suite](validation/settings-focus/broad/cases.json) · [Full-suite General page](screenshots/settings-focus/broad-destination.png)

After integration with the keyboard-observation change, the debug and benchmark app and instrumentation builds succeeded at `e1b64df8`. The JVM task executed 343 cases with zero failures, errors or skips. Python passed 146 tests in each of normal and optimized mode. Both lint variants reported 47 warnings and zero errors. The device runs used the two frozen APKs listed above. The identity file records the later build products separately. [Host results](validation/settings-focus/identities.json) · [Original capture bindings](validation/settings-focus/bindings.json)

## Holding Find after Settings Search gains focus

Settings now matches a handled navigation press by keyboard device, key code and original down time. It consumes repeats and the release even when the modifier is released first. The Settings window checks ownership before forwarding events to the input method. A fresh press can still type. Losing window focus or pausing the activity clears ownership.

On the API 36 tablet, three unmodified F repeats after Ctrl+F inserted `fff` on main at `573328a7`. With the same instrumentation, the app at `92c53a2c` kept the focused search field empty and accepted exactly `f` after release and a fresh press. Both tablet and phone layouts also passed the existing legacy binding and Settings navigation test. The tests opened Settings with Ctrl+Comma. The Ctrl+F sequence and fresh F were injected through Android. The matched Meta sequence used direct activity dispatch for the shortcut and its repeats, followed by a fresh F through Android. Physical keyboards and system delivery of Meta+F remain unverified. The historical no-focused-window ANR remains open in #121.

The preliminary tablet control used instrumentation `2105be51`. Ctrl reached the query assertion with `fff`. Its earlier sequential hierarchy and screenshot captured `ff`. The injected Meta case failed at the initial focus assertion before reaching the repeats. With the final instrumentation, both earlier-app cases failed on `fff`; all three repaired cases passed per layout. The three matched batches recorded 56 successful cleanup checks, and the preliminary batch recorded another 18. All captures are cropped to the focused editor's native bounds. [Device results](validation/settings-search-keys/runs.json) · [Screenshots and hierarchy bindings](validation/settings-search-keys/bindings.json) · [Builds and host checks](validation/settings-search-keys/host.json).

## Installed extension loading at activity startup

Settings and the palette both create a `PaletteStore`. Previously, its constructor opened the installed-extension directory and read and parsed each extension's Store metadata and command manifest on the UI thread. The initial directory scan now runs on the I/O dispatcher. Shortcuts and the Settings shortcut inspector wait for the installed inventory and app list before resolving a command. Store installation and removal await the initial scan. Installed and reviewed-text views can show loading while the inventory is pending.

On the dedicated API 36 emulator, a controlled application context supplied an isolated directory with one installed command to the production store. The instrumentation counted calls to obtain the catalog's files directory. It held the worker at that access and checked whether the UI could report loading while the command was still unavailable. After release, it checked the exact command title. These observations measure thread ownership and command readiness. Activity launch duration, real-world collections and the cause of the earlier ANR in #121 remain unmeasured.

| App and layout | Files directory accesses on UI / worker | UI responded with inventory pending | Exact command resolved |
| --- | --- | --- | --- |
| Earlier tablet, `56687e37` | 1 / 0 | No worker to hold | Yes |
| Repaired tablet, `5ed3508f` | 0 / 1 | Yes | Yes |
| Repaired phone layout, same emulator and APK | 0 / 1 | Yes | Yes |

All three invocations used the same instrumentation built at `38cbccef`. The earlier run failed the zero-UI-access assertion. Its legacy runner retained ownership after the failure, and the next attempted run stopped at the ownership check. The separate recovery verified fixture removal, the clipboard restoration receipt, preferences, device settings and original APKs before releasing ownership. The two repaired runs passed, with 19 and 21 successful cleanup checks respectively and verified package restoration. The screenshots show the actual palette displaying 42 as an app smoke check. Thread and command observations are in the probe records.

Both APK variants and instrumentation built. The debug JVM suite passed 358 tests, Python passed 150 tests per interpreter mode, and lint reported zero errors and 57 warnings per variant. The 23 packaged assets and notices match between the compared apps. See the [device runs](validation/extension-catalog-startup/runs.json), [host results](validation/extension-catalog-startup/host.json), [source inventories](validation/extension-catalog-startup/sources.json) and [capture identities](validation/extension-catalog-startup/bindings.json).

### Integrated startup and alias focus

After merging the Settings Find change, app `df3aa210` passed the same catalog probe on both layouts, with 40 successful cleanup checks. Integration preserved both named test-runner permissions. [Device records](validation/extension-catalog-startup/integration/runs.json)

A second issue affected a pending Set alias request. If the inspector first composed while its command was unavailable, the text field could stay unfocused after the command arrived. Settings now reacts to command availability and holds the extension inspector in a loading state until the catalog is ready. The palette's empty Extensions view also indicates a pending scan.

The alias test opened Settings, requested an alias for an absent local note, let the disabled field lay out, and added the note through the store. This exercises the shared inspector's availability transition. The catalog probe separately exercises real extension manifest loading. Preliminary instrumentation expected a disabled editor to expose a false focus property. Both apps failed that precondition before publication and both restored the device (36 checks total). Revised instrumentation `bceb1819` checks that no focused alias matches. With it, `df3aa210` reached the intended failure on the enabled field. App `42b6c947` passed on tablet and phone, including focus, request consumption and target identity. The original startup instrumentation also passed twice on that app. The final five batches recorded four passes, one intended failure, 96 successful cleanup checks and verified package restoration.

The repaired phone capture shows the alias caret. The repaired tablet capture shows the upper inspector with the field outside the captured view, although its Compose focus assertion passed. [#153 tracks field visibility](https://github.com/moikdev/droidcast/issues/153). The final Android host build used `bceb1819`; only the instrumentation precondition changed after `42b6c947`. It built debug and benchmark app and test APKs, with 358 passing JVM cases and zero lint errors / 57 warnings per variant. Python ran 151 cases per mode at the unchanged `42b6c947` scripts. [Final runs](validation/extension-catalog-startup/alias-final/runs.json) · [Initial alias attempts](validation/extension-catalog-startup/alias-final/initial-alias-attempts.json) · [Host and source identities](validation/extension-catalog-startup/alias-final/host.json)

### Settings Find during the installed-command scan

A search for the title of an installed command could say “No matching settings or commands.” while the catalog worker was still reading its manifest. Settings Find now displays “Loading installed extensions…” in that interval. Once the scan publishes, the same query shows its command row and selecting it opens the corresponding inspector. A completed search with no match still displays the empty message.

The matched tablet control ran app `42b6c947` with instrumentation `134a7a76`. The test held one synthetic extension on the worker and used the real Settings activity. The earlier app displayed a definitive empty result for the held command. The test then released the worker, opened the published command and failed its pending-feedback assertion. With app and instrumentation `134a7a76`, both the tablet and resized phone passed the entire sequence, including the focused editor and a separate genuine miss. The original startup regression also passed once per layout. Across the five batches, all 96 inner cleanup checks passed and the host restored the original packages. Debug and benchmark builds passed, JVM passed 358, Python passed 151 per mode, and both lint variants reported 57 warnings and zero errors. The fixture controls worker release and does not measure real-world loading duration. [Captures](screenshots/extension-catalog-startup/find) and [results](validation/extension-catalog-startup/find/runs.json).

### Alias field visibility with the keyboard open

The earlier tablet capture in #152 showed the upper shortcut inspector while the alias editor had focus. For #153 we tested whether the field could settle out of sight after opening Settings. The first three instrumentation builds used the same application APK (`42b6c947`). We exercised the palette’s Set alias action on a synthetic note, then a separate scenario in which a requested note became available after the disabled editor was placed. Both used the dedicated API 36 emulator in tablet and resized phone layouts at the default font scale.

Each scenario verified the requested command, field focus and the exact draft produced by an Android-injected X key. After focus, the opening probe sampled clipped and measured field dimensions and IME visibility for a settling interval of at least 1.6 seconds. The second fixture also hid and reopened the IME through the window controller and checked the field against the visible display frame. It deliberately scrolled the inspector through its Compose scroll action. The final fixture used a Compose-injected touch swipe and measured the scroll offset before and after the gesture and again after 350 ms.

| Final observations on both entry paths | Tablet | Phone layout |
| --- | --- | --- |
| Fully visible field height before typing and after entering x | 60 px | 105 px |
| Inspector offset before → after touch swipe | 194 → 0 px | 641 → 0 px |
| Visible field height after swipe | 0 px | 0 px |
| Focus, keyboard, target and draft after swipe | Retained | Retained |

The application kept the editor visible for typing without a test scroll to reveal it after focus. Scrolling it away deliberately produced a hidden field with focus retained, and the inspector stayed at the new position. These runs did not reproduce a field that settled hidden without a scroll. The earlier capture remains unexplained. Bounds and IME observations are discrete samples; XML and PNG capture happen sequentially. These are injected interactions on one emulator. Physical keyboards, OEM IMEs, large fonts, orientation changes and draft persistence after saving are outside the coverage.

The three instrumentation builds (`930023ad`, `166b9a5f`, `3de0036d`) each passed four device cases. The six batches recorded 114 successful cleanup checks and verified original APK restoration. The final debug and benchmark app and instrumentation builds succeeded. The debug JVM suite passed 358 cases, lint reported zero errors and 57 warnings per variant, and Python passed 151 tests in both interpreter modes on the same script sources. The evidence includes 32 native app crops and hierarchy projections. [Device results](validation/settings-alias-viewport/runs.json) · [Per-case measurements](validation/settings-alias-viewport/probes) · [Host results](validation/settings-alias-viewport/host.json) · [Capture bindings](validation/settings-alias-viewport/bindings.json)

The integrated test at `54b29c04` now requires the complete field to be visible with the IME open before any keyboard reset. The post-typing touch swipe must move the inspector toward the header by at least one editor height and leave the field clipped. The test checks the new position, clipping, IME, focus and draft again after 350 ms. A swallowed swipe and immediate snapback would both fail the movement check. The ordinary and delayed routes passed on both layouts. Offset changes were 194 to 0 px on tablet and 641 to 0 px on phone. These two batches passed 38 cleanup checks and restored the original APKs. Sixteen new Android captures include the opening before the IME reset. The host initially selected a benchmark instrumentation task under the debug test configuration. Selecting the benchmark test build type produced successful benchmark app and instrumentation builds. [Integrated device results](validation/settings-alias-viewport/asserted/runs.json) · [Opening and swipe measurements](validation/settings-alias-viewport/asserted/probes) · [Host results](validation/settings-alias-viewport/asserted/host.json).

## Time without a focused window while Settings opens

Android reports “Application does not have a focused window” when a key waits five seconds and no window can take it. Settings can take input only after its first frame, and the palette and Settings share one main thread. Droidcast did avoidable work there: it ranked the closing palette again, parsed every saved collection a second time, and built the whole page before the first frame. A closing palette now keeps its list, an unchanged collection is parsed once per process, and the page is built in the frame after the first.

The runs opened Settings with Ctrl+Comma or Ctrl+Shift+Comma, in blocks ordered main, fix, fix, main. “Over 5 s” includes runs that ended without Settings in focus.

| API 36 tablet emulator | Runs per build | Median gap, main → fix | Over 5 s | ANR |
| --- | ---: | ---: | ---: | ---: |
| 2,000 notes, 6 busy loops, cold, General | 21 | 4,320 → 862 ms | 9 → 2 | 6 → 0 |
| 2,000 notes, 6 busy loops, cold, Shortcuts | 21 | 4,517 → 804 ms | 9 → 2 | 8 → 1 |
| No saved items, 6 busy loops, cold, General | 9 | 788 → 512 ms | 0 → 0 | 0 → 0 |
| No saved items, 6 busy loops, cold, Shortcuts | 9 | 816 → 499 ms | 0 → 0 | 0 → 0 |
| 2,000 notes, idle, cold, General | 6 | 981 → 722 ms | 0 → 0 | 0 → 0 |
| 2,000 notes, idle, cold, Shortcuts | 6 | 1,234 → 734 ms | 0 → 0 | 0 → 0 |
| 2,000 notes, idle, warm, General | 6 | 686 → 280 ms | 0 → 0 | 0 → 0 |
| 2,000 notes, idle, warm, Shortcuts | 6 | 703 → 351 ms | 0 → 0 | 0 → 0 |

Five of 32 blocks were rejected because the host was too busy, and one session was repeated for balance. Counting every loaded block, ANRs fell from 25 to 4 in 84 runs per build. The ANR still occurs on a starved device. These runs do not show that this work caused the historical reports, which came from a heavily loaded host (one-minute load near 972 in the second). The palette was opened directly, not through the global shortcut service. The three changes were not measured separately, and no physical device was used. [Every run](validation/settings-first-frame/runs.json)
