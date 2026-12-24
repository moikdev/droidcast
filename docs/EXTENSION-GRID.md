# Extension Grid on Android

Raycast Store commands that return `Grid` now use native image cells rather than flattened List rows. Type in search and use the arrow keys to select a cell. Enter, keypad Enter or D-pad Center runs its primary action; Ctrl+K opens Actions. Ctrl+L switches Left/Right/Home/End to editing the query; Up/Down returns to cell navigation. During IME composition, editing keys stay with the input method.

The renderer supports columns/item size, aspect ratio, fit and inset for the grid and for each section; section headings; titles/subtitles and keyword filtering; stable item IDs; search and selection callbacks; dropdown options and `storeValue`; loading/empty states; and pages that load near the end, with a **Load more** button as a fallback. Selection and search are retained when returning from a pushed Detail view or cancelling running-command preferences. List/Grid, setup and Store share the palette activity; install/uninstall reviews are inline. The same primary/action capsule and searchable Actions panel are used across native modes.

Package, `data:` and HTTPS images, including static SVG, are decoded as bounded thumbnails. [Extension views](EXTENSION-VIEWS.md) lists the current limits. Image reads stay within the extension package after canonical path and symlink resolution. Leaving the command cancels requests. Missing, oversized, invalid and unsupported images display a placeholder. Color swatches, emoji and every built-in icon name are also supported.

This is a subset of [Raycast Grid](https://developers.raycast.com/api-reference/user-interface/grid) and [Images](https://developers.raycast.com/api-reference/user-interface/icons-and-images). The [inventory](EXTENSION-VIEWS.md#inventory) lists what is missing. A successful Grid render does not establish support for an extension's other APIs or commands.

The real **Palette Colors** Store bundle is used for color rendering, copying, dropdown callbacks and reopening with the stored scheme. **Tailwind CSS** was rejected by the archive file-size limit then; it [installs now](EXTENSION-WORKFLOWS.md), without its oversized source map. Store versions and checks are recorded in the [validation record](validation/extension-grid.md).

Controlled selectedItemId requests are resolved with fallback in one policy. Unavailable requested IDs remain pending until their items arrive; explicit local selection cancels a pending request. Section boundaries, including untitled ones, share the rendering/scroll slot plan. Native late-error Back/Close leaves the failed command without JS navigation and restores its launcher or Store caller.

## Searching keyword text

The native Grid indexes the text of each string in a card’s keyword array. A quote or backslash inside a keyword is searchable as typed. Search still includes the card’s title and subtitle, ignores case and honors an extension that turns off built-in filtering.

For #157, a local React extension supplied Mint and Rose cards. In the earlier app, typing `[` matched both cards, and typing `ROSE "red"` missed Rose. The repaired app showed the empty view for the bracket and selected Rose for the quoted keyword. The same test also searched a keyword containing a backslash, found Rose by subtitle and title, copied the selected card’s exact `rose` payload, and switched built-in filtering off to show both cards for the bracket.

The comparison used app build `90e41155` and repaired build `7da6c3e3` with identical instrumentation on Tinycast_Tablet_API_36. The earlier tablet failed the bracket assertion after both searches were captured. The repaired tablet and resized phone passed. The three batches recorded 56 successful cleanup checks and restoration of the original app and instrumentation. Text replacement and action clicks used Compose. The screenshots are native palette crops, with each hierarchy captured before its PNG. Physical typing, other IMEs, fuzzy matching parity and Store-wide behavior remain outside this comparison. [Run records](validation/extension-grid-keywords/runs.json) · [Native captures](screenshots/extension-grid-keywords) · [Host checks](validation/extension-grid-keywords/host.json)
