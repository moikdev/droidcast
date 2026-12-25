# Interface size

Draw the palette larger without changing the rest of the device. Tracked in [#20](https://github.com/moikdev/droidcast/issues/20), after Tinycast's setting of the same name.

Open **Settings → General → Appearance** and choose under **Interface size**. The change applies at once, also to a palette that is already open, and is kept after a restart.

| Choice | Size | Stored as `interfaceSize` |
| --- | --- | --- |
| Default | 100% | `standard` |
| Large | 110% | `large` |
| Larger | 120% | `larger` |

These are Tinycast's options and sizes. Default looks exactly as before. Tinycast has no size below Default, so touch targets never shrink: 48 dp at Default is 52.8 dp at Large and 57.6 dp at Larger.

## What it changes

- The palette, its rows, icons, menus and notices, the editors and confirmations, the emoji picker, extension views and **Replace with emoji**.
- The dialogs an extension form opens for a date, tags or files, and the information shown for an image.
- Not Settings, as in Tinycast.
- Not the title and text of a note, as in Tinycast. The frame, buttons and menus around them do change, also in the separate note window.

It multiplies with Android's font size. A 200% font at Larger draws text 1.2 times as large as a 200% font at Default, and Android 14's gentler growth of already large text still applies.

## How it works

`InterfaceScale` in `InterfaceSize.kt` replaces Compose's `LocalDensity` around the palette, so every dp and sp inside grows together and no size is written twice. When you add a screen:

- **A new window needs it again.** A Compose `Dialog` or `Popup` starts from the device density. Use `ScaledDialog`, or wrap the content of a popup in `InterfaceScale`. A `ScaledDialog` that opens from Settings keeps its size, like Settings.
- **A limit that belongs to the window must not grow.** Write `700.dp.ofWindow()` for a breakpoint or a screen height. Without it a tablet at Larger would switch to the phone layout, which also raises the keyboard by itself.
- **A list with a selected row** has to look at `InterfaceSize.current` when it decides to scroll, or that row can end up outside the list.
- **Text that keeps its size** goes inside `InterfaceScale(1f)`.
- **Use Droidcast's `BoxWithConstraints`,** which files in `dev.tinycast.android` get by default and extension files import. Compose's own keeps its old `maxWidth` when only the density changes, so an open palette would keep the layout of the previous size.

The width and height of the palette still stop at the window, so on a phone a larger size shows fewer rows instead of a larger panel.

## Limits

- An extension's date calendar has a fixed width in Material. Its dialog grows only as far as the window allows, so on most phones it stays close to Default.
- On a phone narrower than 432 dp, Larger hides the shortcut shown in a row, as Default already does below 360 dp. TalkBack still reads it.
- On a phone held sideways with a 200% font and the keyboard open, the actions menu has room for its search field and little else. Default shows part of one action there and Larger shows none. The button beside the field hides the keyboard and brings the list back.
- With the keyboard hidden on that same screen, Larger makes the palette taller than the window. The whole palette then scrolls to reach its bottom bar, as Default does when there is less room. The note window does the same, and so does the palette in half of a phone's split screen.
- Text selection handles and the copy and paste toolbar belong to Android and keep their size.
- Extensions still read `environment.textSize` as `medium`.
- Interface size is not part of a backup, the same as color mode. Tinycast includes both.
- Tinycast's icon style and window mode are not implemented.
