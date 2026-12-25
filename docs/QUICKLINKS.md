# Quicklinks

A quicklink turns a website, a search or an app link into a command. Tracked in [#8](https://github.com/moikdev/droidcast/issues/8).

- **Create a quicklink** opens the editor. Give it a title, a link and an optional alias. **Insert placeholder…** adds a token at the cursor.
- A link that needs nothing from you opens at once. One with arguments or `{selection}` opens the same fill-in screen as [snippets](SNIPPETS.md), with a preview of the finished link. **Open quicklink** (or Ctrl+Enter) opens exactly the link shown.
- With an alias, type the alias and some text, such as `g android tablets`. The text fills the first required text field, or the first one when all are optional. The link opens at once unless something else is still needed.
- If no app accepts the link, Droidcast names the kind of link and keeps what you typed.

Links that use `{query}` keep their saved text, alias, pin and shortcut. Nothing is migrated.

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

An `intent:` link may set only a scheme, a package, the view action and the browsable category. The scheme is a bare name, and the scheme and the package can each be set once. Anything else, including a component, selector, extra, flag or type, refuses the whole link. Droidcast reads these links itself and builds a new view intent, so nothing else in them reaches Android. It never grants file access.

The same check runs when a link is saved, when a backup is read, and again on the filled-in link before it opens. A filled-in link can be up to 100,000 characters.

Quicklinks are included in [backups](BACKUP.md). The format is unchanged and old backups still import. An older Droidcast refuses a backup that contains app links, because it only knows web links.

## Not implemented

- Links to files and folders, and choosing an app from a list. An `intent:` link with a package is the only way to pick one.
- A link made only of a placeholder, such as `{clipboard | raw}`, and links without `https://`. Tinycast accepts both.
- Argument fields beside the search field. Droidcast uses a separate screen.
- Running Droidcast commands from a `tinycast://` link, copying a deeplink, icons per link, duplicate, and separate import and export. A Tinycast backup or a Raycast 2 export can bring quicklinks along: see [Import from Tinycast or Raycast](FOREIGN-IMPORT.md).
- Apps that accept a link only from other apps, not from browsers, are not found.

## Verified on Android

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
