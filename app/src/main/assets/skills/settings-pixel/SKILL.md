---
name: settings-pixel
description: Pixel and near-stock Settings. Wi‑Fi, Bluetooth, dark theme, Do Not Disturb, storage, Android version and app info, and the screens Android hides from you.
metadata:
  packages: com.android.settings
  covers: wi-fi, bluetooth, dark theme, do not disturb, volume, brightness, storage, android version, app info
  rom: stock
  verified-on: Pixel emulator, Android 15; Android 14 (setting)
  version: 2
---

## Fast paths

```
phone intent android.settings.DEVICE_INFO_SETTINGS
phone intent android.settings.panel.action.WIFI
phone intent android.settings.DARK_THEME_SETTINGS
phone intent android.settings.ZEN_MODE_SETTINGS
```

## Where things are

- Rows print as "Title · summary"; tap the title alone.
- `DEVICE_INFO_SETTINGS`: "Android version · 15" after one `phone swipe up`.
- `INTERNAL_STORAGE_SETTINGS`: "11 GB used", "16 GB total", then rows per kind.

## Recipes

- Wi‑Fi, Bluetooth, dark theme, Do Not Disturb, brightness: `phone setting` first; these taps only when it says it can't.
- Wi‑Fi: the WIFI panel, tap its `switch "Wi‑Fi"` by number (the "Wi‑Fi" button beside it opens a hidden page), then "Done".
- Dark theme: DARK_THEME_SETTINGS, tap "Use Dark theme".
- Do Not Disturb: ZEN_MODE_SETTINGS, tap "Turn on now" or "Turn off now".
- Volume: `phone volume`; SOUND_SETTINGS only to show the sliders.
- Brightness: DISPLAY_SETTINGS, tap "Brightness level", then `phone set "Display brightness" N`.
- Bluetooth: `BLUETOOTH_SETTINGS`, then `phone do 'tap "Connection preferences"' 'tap "Bluetooth"' 'tap "Use Bluetooth"'`.
- App info (`APPLICATION_DETAILS_SETTINGS data=package:PKG`): "Force stop", "Storage & cache" then "Clear cache". "Clear storage" wipes the app's data: only when the task asks for it.

## Gotchas

- Labels use a non-breaking hyphen: "Wi‑Fi" is not "Wi-Fi", so tap by number.
- Android hides the Wi‑Fi list and network pages, the Internet page, app Permissions and Default apps: `phone screen` says a protected screen is showing. Go back and tell the user to do that step.
- Settings reopens where it was left, even mid-search: start from an intent.
