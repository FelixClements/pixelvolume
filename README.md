# Pixel Volume

An Android 16 (QPR2) Pixel-style volume panel for ColorOS 16 phones (built for and tested on a Realme 14 5G, RMX5070), with a
locked bootloader and no root.

- Tall rounded slider at the right edge, ringer button above it (ring / vibrate / mute drawer), "…" button below it that opens the
  Volume Panel sheet with every stream (media, call, ring, notification, alarm).
- Material You colours (light and dark), Pixel springs, slider haptics, 3 s auto-dismiss (honours the accessibility timeout).
- Volume keys change media volume, or call volume during a call. Holding a key repeats.
- Works on the lock screen.

## Screenshots

| Panel | Ringer | Volume Panel | Lock screen |
|:---:|:---:|:---:|:---:|
| <img src="docs/screenshots/panel.png" width="200" alt="Volume panel with the media slider"> | <img src="docs/screenshots/ringer.png" width="200" alt="Ringer drawer: vibrate, mute, ring"> | <img src="docs/screenshots/volume-panel.png" width="200" alt="Volume Panel with all streams expanded"> | <img src="docs/screenshots/lock-screen.png" width="200" alt="Volume panel on the lock screen"> |

| Dark theme | Dark theme |
|:---:|:---:|
| <img src="docs/screenshots/dark-panel.png" width="200" alt="Ringer drawer in dark theme"> | <img src="docs/screenshots/dark-volume-panel.png" width="200" alt="Volume Panel in dark theme"> |

## How it works

- An accessibility service filters the **physical** volume keys (`flagRequestFilterKeyEvents`). It consumes them and changes the
  volume itself with `AudioManager.adjustStreamVolume` (no `FLAG_SHOW_UI`), so the ColorOS slider is never asked for.
- Keys are passed through untouched when the screen is off (they never reach the filter anyway), while the phone is ringing or an
  alarm is going off, and while a camera app is in front (shutter). The in-app switch also passes them through.
- **Fail-safe:** nothing in the system is changed. If the service stops or crashes, the keys simply go back to ColorOS.
- The panel windows are `TYPE_ACCESSIBILITY_OVERLAY`, so they sit above the keyguard and the navigation bar.
- ColorOS SystemUI watches the raw volume keys itself (`OplusKeyEventManager`, ahead of the accessibility filter) and shows its own
  volume window on the next volume change. With Shizuku, Pixel Volume closes it straight away with `ACTION_CLOSE_SYSTEM_DIALOGS`,
  sent as the shell user. Without Shizuku, the Pixel panel just stays up until the ColorOS window has gone.

## Requirements

- Android 15 or newer; made for ColorOS 16 / Realme UI 7 (other ROMs may work but are untested).
- [Shizuku](https://shizuku.rikka.app/) running (for one-tap setup and for closing the ColorOS volume window).

## Setup

1. Download `PixelVolume-<version>.apk` from [Releases](https://github.com/FelixClements/pixelvolume/releases), install it and
   open **Pixel Volume**.
2. Tap **Grant Shizuku access**, then **Finish setup with Shizuku**. This enables the accessibility service, appending it to the
   existing list, and grants Do Not Disturb access so the ringer can be muted. Or by hand over adb:
   `cmd notification allow_dnd app.pixelvolume`, and enable the service in Settings > Accessibility.

## Turning it off

- Switch off **Use the Pixel volume panel** in the app. The keys go straight back to ColorOS.
- Or disable the Pixel Volume accessibility service, or uninstall the app.

## Known limits

- Volume changes made by other apps, or by Bluetooth devices, still show the ColorOS slider, because only key presses are intercepted.
- The volume up + down accessibility shortcut is consumed.
- There is no safe-volume (hearing) warning, no output switcher row in the sheet, and no floating extra-stream sliders.
- Closing the ColorOS window sends a close-system-dialogs broadcast once per key press. That also closes the notification shade if it
  happens to be open.

## Testing hooks

`TestReceiver` is protected by `android.permission.DUMP`, so only adb can use it:

```
am broadcast -a app.pixelvolume.SHOW   -n app.pixelvolume/.TestReceiver --ei stream 3
am broadcast -a app.pixelvolume.DRAWER -n app.pixelvolume/.TestReceiver
am broadcast -a app.pixelvolume.SHEET  -n app.pixelvolume/.TestReceiver [--ez expand true]
am broadcast -a app.pixelvolume.ADJUST -n app.pixelvolume/.TestReceiver --ei dir 1
am broadcast -a app.pixelvolume.HIDE   -n app.pixelvolume/.TestReceiver
```

## Building

Use JDK 17 or newer and the Android SDK (compileSdk 36), then run `./gradlew assembleDebug`. For a signed release, put
`release.signing=<path to a properties file with storeFile, storePassword, keyAlias and keyPassword>` in `local.properties`
and run `./gradlew assembleRelease`.

## License

MIT, see [LICENSE](LICENSE).

## Credits

The layout, dimensions, colours, animation and haptic values follow AOSP SystemUI (`android16-qpr2-release`). The volume and ringer
icons are AOSP vector drawables. Both are © The Android Open Source Project, under the Apache License 2.0.
