# Search app actions

Android equivalent of Tinycast's frontmost-app menu search. Tracked in [#31](https://github.com/moikdev/droidcast/issues/31).

Run **Search app actions** while another app is open behind Droidcast. It lists labelled controls on that app's visible screen, filters them as you type, and activates the one you choose.

## Privacy and consent

- **Off by default.** Uses a separate accessibility service, **Droidcast app actions**, independent of the keyboard-shortcuts service. Turning on keyboard shortcuts does not enable screen reading.
- **No background reading.** The service listens for no accessibility events. For this command it reads the window directly behind Droidcast only when you run **Search app actions**, and re-reads to confirm the control right before activating it.
- **Private fields skipped.** Password fields, editable fields, `EditText`, and `AutoCompleteTextView` nodes (and anything inside them) are skipped before their text or actions are read.
- **Shared with two system actions.** [Lock screen and Power menu](SYSTEM-ACTIONS.md) use this service to ask Android for one global action. They read no window content.
- **No persistence or logging.** The action list stays in memory until you close the palette or for 2 minutes at most. It is not saved, logged, backed up, or sent. `MenuAction.toString()` returns only `"MenuAction"`.
- **Shared with pasting.** [Paste into the app behind Droidcast](PASTE-INTO-APP.md) uses the same service. It has its own switch, which is off until you turn it on.
- **Safe re-validation.** Before pressing, holding, or running a custom action, Droidcast checks that the same app and window are still in front, refreshes the node, and confirms the control is still visible, enabled, non-private, and matches the listed type, own text, checked state, and custom action label. If the screen changed, nothing is pressed.

## What it reads and limits

- Reads clickable, long-clickable, and app-defined custom accessibility actions, associating rows with their nearest preceding heading when a control has no text of its own.
- Bounded to 2,000 examined elements, depth 50, 20 custom actions per node, 2,000 listed actions, 160-character cleaned labels (bidi overrides and control characters stripped), and 1 second per read. If a limit is hit, the list reports that only part of the screen was read.
- Only reads the currently visible screen. Unlike macOS menu bars, Android does not expose a global menu hierarchy across unopened menus or submenus. Droidcast never opens a menu on its own.
- Apps that do not expose accessibility labels (such as games or custom canvases) report no actions.
- Physical OEM accessibility settings (including Android's restricted-settings approval) and TalkBack were not tested; only the emulator builds listed in the PR were run.
