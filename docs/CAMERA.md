# Camera

A live camera preview in the palette, and a photo when you press the button. Tracked in [#29](https://github.com/moikdev/droidcast/issues/29).

- **Open camera** shows the preview. Android asks for camera access the first time you run it, never at launch.
- **Take photo** (or Enter) saves one photo and closes the camera. The photo stays on screen with **Copy photo** (or Enter), **Share**, **Take another** and **Delete**.
- **Switch camera** appears when the device has cameras facing more than one direction. The front camera opens first, and your last choice is kept until the app process ends.
- **Mirror** appears for the front camera and starts on. The preview and the saved photo are mirrored together, as in Tinycast. Photos from other cameras are never mirrored.
- The whole 4:3 photo is visible in the preview; nothing outside it is saved.
- Escape, Back and a tap outside the palette close the camera. It is also closed whenever Droidcast is no longer visible. In split screen it stays open while Droidcast is on screen.

Nothing is recorded, taken in the background or uploaded. Droidcast does not ask for the microphone.

## Where photos go

| Android version | Folder | Permission |
| --- | --- | --- |
| 10 and later | `Pictures/Droidcast`, through MediaStore | None beyond the camera |
| 8 and 9 | `Android/media/dev.tinycast.android` | None beyond the camera |

Android 8 and 9 allow adding to the shared Pictures folder only with the storage permission, which covers every file on the device. The app's own media folder needs no permission and gallery apps can still show it. Two differences follow: Android removes that folder when Droidcast is uninstalled, and a gallery may list a deleted photo until its next scan.

Photos are JPEG files of up to about 12 megapixels where the camera offers that size. The pixels are stored upright and, if chosen, mirrored, so no app has to interpret a rotation tag. The camera's other details, including any location, are not kept. Photos are not part of a Droidcast backup.

## When there is no preview

| Situation | What the screen offers |
| --- | --- |
| Access refused once | **Allow camera** asks again |
| Access refused for good | **Open Android settings**; the preview starts when you return with access |
| Access removed in Android settings while open | Android ends the app. The next opening asks again |
| Access withheld, or turned off by a device policy | An explanation and **Try again** |
| Another app is using the camera | An explanation and **Try again**. The preview also returns by itself once the camera is free |
| No camera | An explanation |
| The camera fails or does not start within 20 seconds | An explanation and **Try again** |
| Android's own camera switch is off | Android asks whether to unblock it. If you cancel, the preview stays black |

## Library and size

The preview uses AndroidX CameraX 1.5.3 (`camera-camera2`, `camera-lifecycle`, `camera-compose`; Apache License 2.0). It covers the differences between manufacturers' cameras that direct Camera2 code would have to repeat. The unsigned release APK grows from 8,516,666 to 9,448,149 bytes (+0.93 MB, 11%). `camera-compose` also moves Compose UI from 1.7.6 to 1.7.8.

## Not implemented

- The preview before a calendar meeting, which Tinycast shares with this command.
- Copying as PNG. The copied photo is the saved JPEG; an app that accepts pasted images reads it from there.
- Flash, zoom, focus controls, choosing between several cameras that face the same way, and a shutter sound, including on devices sold where one is required.
