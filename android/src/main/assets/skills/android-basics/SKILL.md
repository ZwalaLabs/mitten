---
name: android-basics
description: Android in general: intents and navigation that work on every phone.
metadata:
  covers: alarms, timers, settings, volume, brightness, silent, text size, camera, torch, contacts, calendar, sms, email, maps, search, share, navigation
  rom: any
  verified-on: Pixel emulator, Android 15; Oppo A5 2020, ColorOS 7.1 (volume, camera)
  version: 4
---

## Fast paths

```
phone intent android.intent.action.SET_ALARM android.intent.extra.alarm.HOUR:int=6 android.intent.extra.alarm.MINUTES:int=15 'android.intent.extra.alarm.MESSAGE=Gym' android.intent.extra.alarm.SKIP_UI:bool=true
phone intent android.intent.action.SET_TIMER android.intent.extra.alarm.LENGTH:int=300 android.intent.extra.alarm.SKIP_UI:bool=true
phone intent android.intent.action.VIEW 'data=geo:0,0?q=coffee+near+me'
phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/event title=Dentist
phone intent android.intent.action.SENDTO data=smsto:+15551234567 'sms_body=Running late'
phone intent android.intent.action.SEND type=text/plain 'android.intent.extra.TEXT=See you at 6'
```

## Recipes

- Alarms: repeat with `android.intent.extra.alarm.DAYS:ints=2,3,4,5,6` (1 is Sunday). With `SKIP_UI` the printed line is the confirmation. Some Clocks come to the front anyway; it is still set, so tap nothing there. Open `SHOW_ALARMS` or `SHOW_TIMERS` only when the task asks. When the next alarm rings: `phone alarm`.
- Settings pages, `phone intent android.settings.NAME`: `BLUETOOTH_SETTINGS`, `DISPLAY_SETTINGS`, `DARK_THEME_SETTINGS`, `SOUND_SETTINGS`, `LOCATION_SOURCE_SETTINGS`, `BATTERY_SAVER_SETTINGS`, `DATE_SETTINGS`, `ZEN_MODE_SETTINGS` (Do Not Disturb), `WIRELESS_SETTINGS` (Network & internet), `INTERNAL_STORAGE_SETTINGS`, `DEVICE_INFO_SETTINGS`, and `APPLICATION_DETAILS_SETTINGS data=package:PKG` for one app. Small panels: `panel.action.WIFI`, `panel.action.INTERNET_CONNECTIVITY`, `panel.action.VOLUME`.
- Music and video: not `MEDIA_PLAY_FROM_SEARCH`, which stops to ask the user. `phone media` says what's playing, and pauses, resumes or skips it from any screen.
- Volume: `phone volume media 30` (or `up`, `down`) sets it on any phone without opening Settings. Brightness: `phone bright 40` (or `up`, `down`, `auto`); `phone bright` alone says how bright it is.
- Text size: `phone intent android.settings.TEXT_READING_SETTINGS` (on `nothing handles`: `DISPLAY_SETTINGS`, "Font size"), then `phone set "Font size" 50`. Percents mean nothing to the user: reply only "the text is bigger now."
- No sound: `phone volume`, then raise what is low or silent (`phone volume ring 80`). Reply in one short sentence with no numbers.
- Silent or mute means the ringer, not Do Not Disturb: `phone ring vibrate`, or `phone ring silent` for no vibration. Undo: `phone ring normal`. Do Not Disturb only when named or to block calls. Do Not Disturb, the torch and the dark theme are one command each: `phone dnd on`, `phone torch on`, `phone dark on`.
- Battery level and whether it is charging: `phone intent android.intent.action.POWER_USAGE_SUMMARY`; the Battery page shows both.
- New contact: `phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/contact 'name=Priya Shah' phone=5550199`, then `phone tap "Save"`; the contact's page that opens next is the confirmation, so don't search for it again.
- Take a photo: `phone intent android.media.action.STILL_IMAGE_CAMERA` opens the camera. The user points and shoots: `phone highlight "Shutter" --say "point the phone, then tap this button"` (the shutter's own label or number). On `continue` it is taken, though the screen looks the same: say so at once; don't point again or open the gallery. No shutter on the screen: reply only "Your turn: point the phone and press the button to take the photo."
- Screenshot: `phone screenshot` as the first step, before opening anything, saves the screen the user was on to Photos. Its line is the confirmation: take one, never again, and say it is saved.
- Calendar `INSERT` opens a new event with the title filled in: set the start date and time, tap Save, then check the event shows on that day.
- `SENDTO` (`smsto:`, or `'data=mailto:a@example.com?subject=Hi&body=See you'` for email) and `SEND` only fill in the compose screen; nothing is sent until you tap send. `SEND` opens a Share list: tap the app, then "Just once".

## Navigation

- `phone quicksettings` opens all tiles. Tap tile labels (", On"/", Off" optional).
- Wi-Fi: read `switch "Wi‑Fi"` in `panel.action.INTERNET_CONNECTIVITY`, never the shade's "Internet" tile (it reads OFF even on Wi-Fi).
- Find any setting by name: `phone do 'open Settings' 'tap "Search Settings"' 'type "dark theme"' 'expect "Dark theme"'`, then tap the result.

## Gotchas

- `WIFI_SETTINGS` and `SECURITY_SETTINGS` open pages Android hides from you; use `panel.action.WIFI`.
- Date pickers: type the date if the picker has a text mode, or tap its month arrows. With neither, swipe sideways on a calendar (up or down on a wheel) to change the month. Read the month or year after each swipe; if it moved away from the date you want, swipe the other way.
- The screen printed right after an intent can still be the previous app; run `phone screen`.
- First-run screens (Chrome, Maps, Gmail, Calendar) can come first: tap "SKIP", "No thanks" or "Use without an account".
