# Quicklinks

A quicklink turns a website, a search, an app link, a file or a folder into a command. Tracked in [#8](https://github.com/moikdev/droidcast/issues/8).

- **Create a quicklink** opens the editor. Give it a title, a link and an optional alias. **Insert placeholder…** adds a token at the cursor. A plain website such as `github.com/a` is saved with `https://`. An email address needs `mailto:` in front.
- **Search quicklinks** lists only your quicklinks.
- A link that needs nothing from you opens at once. One with arguments shows [fields beside the search](#argument-fields).
- A link with `{selection}` opens the same fill-in screen as [snippets](SNIPPETS.md), with a preview of the finished link. **Open quicklink** (or Ctrl+Enter) opens exactly the link shown.
- Actions (Ctrl+K) add **Duplicate quicklink** and, when an app is chosen, **Open with default app** (Ctrl+Enter, also from the list).
- With an alias, type the alias and some text, such as `g android tablets`. The text fills the first required text field, or the first one when all are optional. The link opens at once unless something else is still needed.
- If no app accepts the link, Droidcast names the kind of link and keeps what you typed.

Links that use `{query}` keep their saved text, alias, pin and shortcut. Nothing is migrated.

## Icon and main search

The editor has two more settings, as in Tinycast.

- **Icon** opens a list of 72 icons you can search by name, also by the English name in any language. **Automatic** shows a link, a file or a folder. An import can bring any other icon from the bundled set.
- **Show in main search** decides whether the quicklink appears in the main list and its results. When it is off, the quicklink stays in the **Quicklinks** category, after `:`, in **Pinned** if you pinned it, and under its keyboard shortcut and command link. In the main list its alias no longer finds it either. Actions (Ctrl+K) have the same switch as **Hide from main search** and **Show in main search**.

As in Tinycast, a hidden quicklink with a text argument is still offered under **Use "…" with…**, because that list is about the typed text and not a search result.

## Argument fields

| Screen | Where the fields are |
| --- | --- |
| At least 700 dp wide, text up to 130% | In the search row, as soon as the quicklink is selected |
| Other screens at least 600 dp tall, including phones at 200% text | In a row under the search, after you run the quicklink |
| Smaller screens, such as a phone on its side with larger text | On the fill-in screen |

A larger [interface size](INTERFACE-SIZE.md) counts as a smaller screen: at **Larger**, the fields need 840 dp to fit in the search row. Most phones on their side are wide enough for the search row at normal sizes. If the fields no longer fit after you turn the device, the fill-in screen starts with what you typed in them.

- Enter runs the quicklink. If a required field is empty, Enter moves to it instead.
- Tab moves through the fields and then on to the other controls. Shift+Tab, or Backspace in an empty field, goes back. Escape returns to the search. Up and Down return to the search and move the selection.
- A choice opens a menu with Enter, Space or a tap. It starts empty, so nothing is chosen for you.
- TalkBack reads each field's name, whether it is required, its default, and "is required" once you leave it empty.

## Open with

**Open with** in the editor lists the installed apps that say they accept the link or file. For a link, the app must also offer it to browsers, or Droidcast could not open it there. **Default app** leaves the choice to Android.

The app is saved in the link as an `intent:` link with a package, the same restricted form described [below](#which-links-open). An older Droidcast opens it the same way. If the app is removed or stops accepting the link, Droidcast says so and offers **Open with default app** and **Edit quicklink**.

## Files and folders

**Choose a file** and **Choose a folder** use Android's picker. Droidcast can read only what you pick and keeps that access after a restart.

- A file opens in the app you chose, or the one Android assigns. That app can read this file, not change it.
- A folder opens Android's file picker at that folder, as [file search](FOLDER-SEARCH.md) does. Android has no standard way to open a folder in a file manager.
- If Droidcast can't reach a file any more, it asks you to choose it again. That happens when the file was deleted or its access was removed, and with some storage also when it was moved or renamed.
- Deleting the last quicklink that uses a file or folder gives up the access, unless recent files or folder search still use it.

A backup contains the file's name and the chosen app, never its address or access, because Android gives both to one installation only. After you restore on another device, the quicklink is listed and asks for its file once. On the same installation it keeps working.

## Typed and selected text

- What you type in the main search is also offered to quicklinks with a text argument or `{selection}`, under **Use "…" with…** at the end of the results. Pinned quicklinks come first. They are left out inside a category, after a first `@`, `#`, `:`, `>` or `=`, and when the calculator has an answer.
- When you share text to Droidcast, or select it and pick Droidcast, **Use in a quicklink…** opens a quicklink with that text. Droidcast cannot read a selection in another app by itself.

## Placeholders

Quicklinks use the [snippet placeholders](SNIPPETS.md#placeholders) and modifiers through the same engine.

```text
https://github.com/search?q={argument name="Words"}&type={argument name="Type" options="repositories, issues"}
https://translate.google.com/?text={clipboard}
mailto:{argument name="To"}?subject=Update {date}
geo:0,0?q={argument name="Place"}
tel:{argument name="Number"}
```

- Values are percent-encoded after the other modifiers, so a space or `&` cannot cut the link short. `| raw` turns this off, and `| percent-encode` is not applied twice. The text you write in the link itself is never changed.
- An argument with a default is still offered, so you can change it. Leave it empty to use the default.
- An empty clipboard stops a `{clipboard}` link on the preview instead of opening an incomplete link. An empty `{selection}` cannot be opened.
- `{snippet:…}` stays as text and `{cursor}` is removed. Neither means anything in a link.

## Which links open

The scheme (the part before `:`) must be typed in the link and can be up to 255 characters. A value can never choose it, even with `| raw`.

| Link | Result |
| --- | --- |
| `https:` `http:` | Opens in the browser or the app Android assigns. Needs a host |
| `mailto:` `tel:` `sms:` `geo:` and app schemes such as `spotify:` | Opens an app that offers that link to browsers (`BROWSABLE`). `tel:` fills in the dialer and does not call |
| `intent:…#Intent;scheme=…;package=…;end` | The scheme and path, limited to that app if a package is given |
| `javascript:` `vbscript:` `file:` `content:` `data:` `blob:` `filesystem:` `jar:` `view-source:` `android-app:` `android.resource:` | Refused |

An `intent:` link may set only a scheme, a package, the view action and the browsable category. The scheme is a bare name, and the scheme and the package can each be set once. Anything else, including a component, selector, extra, flag or type, refuses the whole link. Droidcast reads these links itself and builds a new view intent, so nothing else in them reaches Android. A link never grants file access. Only a file you picked does, for that file.

The same check runs when a link is saved, when a backup is read, and again on the filled-in link before it opens. A filled-in link can be up to 100,000 characters.

Quicklinks are included in [backups](BACKUP.md). Old backups still import. An icon and a hidden quicklink are saved as [two optional fields](BACKUP.md#format-and-limits), and an older Droidcast refuses the quicklinks of a backup that has them. File quicklinks have to be [connected again](#files-and-folders) on another device. An older Droidcast that supports app links keeps a file quicklink but cannot open it. One without app links refuses a backup that contains app links, a chosen app or a file, because it only knows web links.

## Not implemented

- A link made only of a placeholder, such as `{clipboard | raw}`. Tinycast accepts it. Here the kind of link must be visible in the saved text.
- Fields beside the search for links with `{selection}`, which need more room to review.
- A switch for the whole feature, and choosing which quicklinks appear under typed text.
- Typing a file path. Android gives access through its picker, not by path.
- Incoming `tinycast://` links. Droidcast has [its own links](COMMAND-LINKS.md), with **Copy link** in Actions.
- The app a quicklink opened in is not imported from [Tinycast or Raycast](FOREIGN-IMPORT.md), because it is a Mac app.
- Apps that accept a link only from other apps, not from browsers, are not found.

## Verified on Android

### Apps, files and argument fields

Real captures from the API 36 tablet emulators, debug build of `03fc1e3a`. Phone captures use the same emulators at 1080×2340 and 420 dpi. The quicklinks were made in the editor. "Old reader" names an app that was never installed, to show a missing app.

| Fields in the search row | Choose an app | Missing app |
| --- | --- | --- |
| ![Two fields beside the search](screenshots/quicklink-targets/tablet-filled.png) | ![List of apps](screenshots/quicklink-targets/tablet-open-with.png) | ![Missing app message](screenshots/quicklink-targets/tablet-missing-app.png) |

| A file as the target | The file was deleted | Typed text |
| --- | --- | --- |
| ![Chosen file in the editor](screenshots/quicklink-targets/tablet-file.png) | ![Droidcast asks for the file again](screenshots/quicklink-targets/tablet-file-lost.png) | ![Quicklinks under the results](screenshots/quicklink-targets/tablet-typed-text.png) |

| Phone fields | Phone fields, 200% text | Missing app, 200% text |
| --- | --- | --- |
| ![Fields under the search](screenshots/quicklink-targets/phone-fields.png) | ![Fields at 200%](screenshots/quicklink-targets/phone200-fields.png) | ![Missing app at 200%](screenshots/quicklink-targets/phone200-missing-app.png) |

| Light, a choice still missing | Interface size Larger | Phone, light and Larger |
| --- | --- | --- |
| ![Fields in the light theme](screenshots/quicklink-targets/tablet-light-fields.png) | ![Larger fields beside the search](screenshots/quicklink-targets/tablet-larger-fields.png) | ![Larger fields under the search](screenshots/quicklink-targets/phone-light-larger-fields.png) |

### Icons and main search

Real captures from the API 36 tablet emulators, with quicklinks imported from a made-up file. **Server room** is hidden from main search. Phone captures use the same emulators at 1080×2340 and 420 dpi.

| Main search leaves out Server room | The Quicklinks filter shows it | Hide another one |
| --- | --- | --- |
| ![Three quicklinks in main search](screenshots/item-files/tablet-results.png) | ![Four quicklinks after a colon](screenshots/item-files/tablet-category.png) | ![Hide from main search in Actions](screenshots/item-files/tablet-action.png) |

| Choose an icon | The chosen icon | Phone |
| --- | --- | --- |
| ![Icon list beside the editor](screenshots/item-files/tablet-icons.png) | ![Microphone icon in the editor](screenshots/item-files/tablet-editor-icon.png) | ![Icon list on a phone](screenshots/item-files/phone-icons.png) |

| Phone | Phone, light, switched off | Phone, 200% font | Icons, 200% font |
| --- | --- | --- | --- |
| ![Editor on a phone](screenshots/item-files/phone-editor.png) | ![Editor in the light theme](screenshots/item-files/phone-light-editor.png) | ![Editor at 200%](screenshots/item-files/phone200-editor.png) | ![Icon list at 200%](screenshots/item-files/phone200-icons.png) |

### Placeholders and links

These are older captures, from before the fields moved beside the search. Quicklinks with `{selection}` and small screens still use the fill-in screen shown here.

Real captures from `Tinycast_Tablet_API_36_C` (API 36), debug build of `86a1f939`. Phone captures use the same emulator at 1080×2340 and 420 dpi.

| Insert a placeholder | Refused when saving | No app for the link |
| --- | --- | --- |
| ![Placeholder menu](screenshots/quicklinks/tablet-insert.png) | ![Refused javascript link](screenshots/quicklinks/tablet-rejected.png) | ![Missing app message](screenshots/quicklinks/tablet-missing.png) |

| Fill in a number | Opened in the dialer | Encoded search in Chrome |
| --- | --- | --- |
| ![Number field](screenshots/quicklinks/tablet-call-fill.png) | ![Dialer with the number](screenshots/quicklinks/tablet-call.png) | ![Encoded address in Chrome](screenshots/quicklinks/tablet-web.png) |

| Phone | Phone, 200% font | Phone, 200% font, no app |
| --- | --- | --- |
| ![Phone fill-in](screenshots/quicklinks/phone-filled.png) | ![Phone fill-in at 200%](screenshots/quicklinks/phone200-filled.png) | ![Missing app at 200%](screenshots/quicklinks/phone200-missing.png) |

`mailto:` and `geo:` links opened Gmail and Maps, but both showed their first-run screens, so the address and place were not checked there. `sms:` was only checked by asking Android which app accepts it.
