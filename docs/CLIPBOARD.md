# Saved clips

Text and images you choose to keep. Tracked in [#14](https://github.com/moikdev/droidcast/issues/14).

Android lets an app read the clipboard only while its own window is in front, so Droidcast has no automatic history. Nothing is saved until you ask.

- **Save clipboard** keeps the text or image you just copied. Sharing an image to Droidcast opens the same screen: check the picture, change the name, then **Save image**. Shared or selected text still goes through [its own review](REVIEWED-TEXT-INPUT.md). Content its app marked as sensitive, as password managers do, is not saved.
- **Search saved clips** lists the collection. The button above the list shows all types, or only text, links, images or colors. Search covers names and saved text, including a first `#`, `@`, `:` or `>`, which elsewhere picks a category.
- Enter or a tap copies. Actions adds pin, alias, keyboard shortcut and delete for every clip, and:
  - text: **Open link** when it is a web address, **Share text**, **Edit saved clip**
  - images: **Preview image**, **Rename image**, **Share image**
- A saved color shows its swatch.

## Images

Droidcast keeps the original file, unchanged. That includes animation and anything stored in the photo, such as its location, so copying or sharing it passes those on. The save screen says so. Only the picture you see is turned to match the camera's orientation.

| Limit | Value |
| --- | --- |
| Formats | PNG, JPEG, WebP, GIF, HEIF and AVIF, as far as the Android version can open them |
| One image | 20 MB, 64 megapixels, 32,768 pixels per side |
| Collection | 100 images, 500 MB |
| Time to receive | 30 seconds |
| Free storage needed | 50 MB |

The file itself decides the format, not the name or type its sender claims. Its size is checked before any pixels are decoded, and pictures are decoded at a reduced size away from the main thread. Thumbnails are held in memory only.

Files live in private app storage. An image that is cancelled, refused or interrupted is deleted; anything a killed process leaves behind is removed at the next start. If the list of images is damaged, Droidcast rebuilds it from the files. Such an image keeps its picture but is then called "Recovered image".

Copying puts a link on the clipboard. Android grants the app you paste into permission to read that one image. Sharing grants the same to the app you choose. The provider is not exported and cannot reach any other file. After you delete an image, a link still on the clipboard stops working.

## Text

A clip is one type at a time, using Tinycast's rules: a color before a link, a link before plain text. `#RGB`, `#RRGGBB`, `rgb()`, `hsl()` and `oklch()` with or without alpha are colors, the same as in search. Six bare hex digits count only when they mix letters and numbers, so `facade` stays text. Email addresses are listed as text.

Droidcast keeps 100 text clips of up to 131,072 characters. When it is full you are asked to delete one. Earlier versions silently dropped the oldest.

## Backup

Text clips are in [backups](BACKUP.md). Images are not: the backup is one readable JSON file of at most 5 MiB, less than a single photo can take. Pins, aliases, ranking and shortcuts that belong to an image are left out too. Restoring a backup, including Replace, keeps the images on the device. Uninstalling Droidcast deletes them, so share the ones you need first.

## Not implemented

- Automatic history and pasting into other apps. Android does not offer either to an ordinary app.
- Sharing several images at once, and saving files other than images.
- Text recognition in images, sequential paste and deleting all clips at once.

## Verified on Android

Real captures from `Tinycast_Tablet_API_36` emulators (API 36), debug build of `312892d`. Phone captures use the same emulator at 1080×2340 and 420 dpi.

The screenshot was taken with the system's own screenshot tool and shared from its share sheet. The sample picture, the oversized image and the text clips were sent to Droidcast with test share requests, then named and saved in the app.

| Share a screenshot | Review it | Found with other clips |
| --- | --- | --- |
| ![Droidcast in the system share sheet](screenshots/clipboard/tablet-system-share.png) | ![Save image screen with the shared screenshot](screenshots/clipboard/tablet-from-system-share.png) | ![Text, color, link and image clips](screenshots/clipboard/tablet-clips.png) |

| Filter by type | Preview | Copied, with Android's own confirmation |
| --- | --- | --- |
| ![Type menu](screenshots/clipboard/tablet-type-menu.png) | ![Image preview](screenshots/clipboard/tablet-preview.png) | ![Image copied to clipboard](screenshots/clipboard/tablet-copied.png) |

| Phone | Phone, 200% font | Too large to save |
| --- | --- | --- |
| ![Saved clips on a phone](screenshots/clipboard/phone-clips.png) | ![Save image at 200%](screenshots/clipboard/phone200-save-image.png) | ![Oversized image explanation](screenshots/clipboard/phone-too-large.png) |

Checked by automated device tests: camera orientation, WebP and GIF, unreadable, mislabelled and oversized files, a sender that never responds, and that cancelled, failed and deleted images leave no file. They also check that the provider is not exported and refuses other files; reading a copied image from a separate app was not tested.

A full disk was only simulated in a unit test. HEIF and AVIF files and physical devices were not tested.
