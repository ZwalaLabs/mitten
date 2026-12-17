---
name: android-basics
description: Android in general: intents and navigation that work on every phone.
metadata:
  covers: alarms, timers, settings, volume, brightness, silent, calendar, sms, email, maps, search, share, navigation
  rom: any
  verified-on: Pixel emulator, Android 15; Oppo A5 2020, ColorOS 7.1 (volume)
  version: 2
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

- Alarms: repeat with `android.intent.extra.alarm.DAYS:ints=2,3,4,5,6` (1 is Sunday). With `SKIP_UI` the printed line is the confirmation. If Clock opens anyway (`opened Clock`), the alarm is added: the matching one that is on is yours, even beside an older one, so report it set. Open `SHOW_ALARMS` or `SHOW_TIMERS` only when the task asks.
- Settings pages, `phone intent android.settings.NAME`: `BLUETOOTH_SETTINGS`, `DISPLAY_SETTINGS`, `DARK_THEME_SETTINGS`, `SOUND_SETTINGS`, `LOCATION_SOURCE_SETTINGS`, `BATTERY_SAVER_SETTINGS`, `DATE_SETTINGS`, `ZEN_MODE_SETTINGS` (Do Not Disturb), `WIRELESS_SETTINGS` (Network & internet), `INTERNAL_STORAGE_SETTINGS`, `DEVICE_INFO_SETTINGS`, and `APPLICATION_DETAILS_SETTINGS data=package:PKG` for one app. Small panels: `panel.action.WIFI`, `panel.action.INTERNET_CONNECTIVITY`, `panel.action.VOLUME`.
- Songs with no app named: Spotify if it's under More skills, otherwise YouTube; videos, bhajans and news: YouTube. On YouTube: `phone link 'https://www.youtube.com/results?search_query=hanuman+chalisa'`, then `phone skill youtube`; not `MEDIA_PLAY_FROM_SEARCH`, which stops to ask the user. `phone media` says what's playing, and pauses, resumes or skips it from any screen.
- Volume: `phone volume media 30` (or `up`, `down`) sets it on any phone without opening Settings. Brightness: the shade's slider (`phone notifications`) works on most phones.
- Flashlight on, one call: `phone do 'quicksettings' 'expect "Flashlight" OFF' 'tap "Flashlight"' 'expect "Flashlight" ON' 'back'`; off: swap OFF/ON. First expect says "is ON"? Already on: `phone back`, say so.
- Silent or mute means the ringer, not Do Not Disturb: `phone volume ring 0` (vibrate on most phones), or a "Silent mode" switch for no vibration. Undo: `phone volume ring 60`. Do Not Disturb only when named or to block calls.
- Battery level and whether it is charging: `phone intent android.intent.action.POWER_USAGE_SUMMARY`; the Battery page shows both.
- New contact: `phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/contact 'name=Priya Shah' phone=5550199`, then `phone tap "Save"`; the contact's page that opens next is the confirmation, so don't search for it again.
- Screenshot: `phone do 'recents' 'tap "Screenshot"'` saves the app shown first in Recents to Photos. The tap is the confirmation: tap once, never again, and say it is saved.
- Calendar `INSERT` opens a new event with the title filled in: set the start date and time, tap Save, then check the event shows on that day. If Calendar or mail asks to sign in or add an account, stop and tell the user.
- `SENDTO` (`smsto:`, or `'data=mailto:a@example.com?subject=Hi&body=See you'` for email) and `SEND` only fill in the compose screen; nothing is sent until you tap send. `SEND` opens a Share list: tap the app, then "Just once".

## Navigation

- `phone quicksettings` opens all tiles. Tap tile labels (", On"/", Off" optional).
- Wi-Fi: read `switch "Wi‑Fi"` in `panel.action.INTERNET_CONNECTIVITY`, never the shade's "Internet" tile (it reads OFF even on Wi-Fi).
- Find any setting by name: `phone do 'open Settings' 'tap "Search Settings"' 'type "dark theme"' 'expect "Dark theme"'`, then tap the result.

## Gotchas

- `WIFI_SETTINGS` and `SECURITY_SETTINGS` open pages Android hides from you; use `panel.action.WIFI`.
- The screen printed right after an intent can still be the previous app; run `phone screen`.
- First-run screens (Chrome, Maps, Gmail, Calendar) can come first: tap "SKIP", "No thanks" or "Use without an account".
