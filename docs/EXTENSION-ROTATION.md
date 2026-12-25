# Extension commands and screen changes

A command starts once. It keeps running when you turn the device, resize a split or free-form window, connect a keyboard, or change dark mode, text size, display size or language. ([#226](https://github.com/moikdev/droidcast/issues/226))

| Before, after turning the device | Now, after turning the device |
| --- | --- |
| ![The reminder was sent a second time](screenshots/extension-rotation/before-finished-2-turned.png) | ![The reminder was sent once](screenshots/extension-rotation/after-finished-2-turned.png) |

## What stays

- The open page and the pages behind it, with their scroll positions and the chosen row.
- Text in the search field and in forms, with the cursor.
- An open question and the buttons on a toast.
- A sign-in that waits for the browser.
- A finished command stays finished, and a stopped engine stays stopped.

The rest of the palette also stays open and fits itself to the new size. In a wide layout the on-screen keyboard still goes away from the search field, and it comes back in a narrow one.

## What ends a command

Leaving it, starting another one, uninstalling its extension, or opening **Backup and restore** in the palette. A restore in the separate Settings window leaves a command in the palette alone, as before.

Android can also end Droidcast while it is in the background. The palette then opens on its search page, or on the note that was open. No command starts again by itself, and what was open in one is gone.

## How it works

The command runs in a web view that belongs to the palette's window. Android normally replaces that window for each of these changes, and the new one started the command again. The palette now tells Android that it handles every such change itself (`configChanges` in the manifest), so the window stays.

Moving the web view into the view model instead would leave the rest behind: lists, scroll positions, forms, menus and questions all live in the window.

A page of the palette must therefore not assume that a new screen size, density or color mode comes with a new window. Compose follows them by itself. Platform views and values read once in `onCreate` do not; see `MainActivity.onConfigurationChanged` and `NoteBody`.

## Limits

- An open **Actions** menu can close when the device turns. Android takes the focus from the window for a moment, and menus close then.
- A phone in landscape has little room above the keyboard. While you type in a form, it can show one line only.
- `environment.appearance` keeps its value until the command is opened again.
- The settings and note windows are still replaced. They run no extension.
