---
name: android-basics
description: Android in general: intents for alarms, timers, settings pages, calendar, calls, messages, email, maps, search and sharing, and navigation that works on every phone.
metadata:
  covers: alarms, timers, settings, calendar, dial, sms, email, maps, search, share, navigation
  rom: any
  verified-on: Pixel emulator, Android 15
  version: 1
---

## Fast paths

```
phone intent android.intent.action.SET_ALARM android.intent.extra.alarm.HOUR:int=6 android.intent.extra.alarm.MINUTES:int=15 'android.intent.extra.alarm.MESSAGE=Gym' android.intent.extra.alarm.SKIP_UI:bool=true
phone intent android.intent.action.SET_TIMER android.intent.extra.alarm.LENGTH:int=300 android.intent.extra.alarm.SKIP_UI:bool=true
phone intent android.intent.action.DIAL data=tel:+15551234567
phone intent android.intent.action.VIEW 'data=geo:0,0?q=coffee+near+me'
phone intent android.intent.action.WEB_SEARCH 'query=weather in Pune'
phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/event title=Dentist
phone intent android.intent.action.SENDTO data=smsto:+15551234567 'sms_body=Running late'
phone intent android.intent.action.SENDTO 'data=mailto:a@example.com?subject=Hi&body=See you'
phone intent android.intent.action.SEND type=text/plain 'android.intent.extra.TEXT=See you at 6'
```

## Recipes

- Alarms: `HOUR` (0-23) and `MINUTES` as `:int`, `SKIP_UI` as `:bool`; repeat with `android.intent.extra.alarm.DAYS:ints=2,3,4,5,6` (1 is Sunday). `SKIP_UI` saves it silently and its printed line is the confirmation; without it Clock opens on the new alarm. If Clock comes to the front anyway (`opened Clock`), the intent has already added a new alarm: the matching one that is on is yours, even beside an older alarm at that time, so report it as set, not as one that was already there. Check with `SHOW_ALARMS` or `SHOW_TIMERS` only when the task asks.
- Settings pages, `phone intent android.settings.NAME`: `BLUETOOTH_SETTINGS`, `DISPLAY_SETTINGS`, `DARK_THEME_SETTINGS`, `SOUND_SETTINGS`, `LOCATION_SOURCE_SETTINGS`, `BATTERY_SAVER_SETTINGS`, `DATE_SETTINGS`, `ZEN_MODE_SETTINGS` (Do Not Disturb), `WIRELESS_SETTINGS` (Network & internet), `NFC_SETTINGS`, `LOCALE_SETTINGS`, `INTERNAL_STORAGE_SETTINGS`, `DEVICE_INFO_SETTINGS`, `APPLICATION_SETTINGS`. Small panels: `panel.action.WIFI`, `panel.action.INTERNET_CONNECTIVITY`, `panel.action.VOLUME`.
- Battery level and whether it is charging: `phone intent android.intent.action.POWER_USAGE_SUMMARY` opens the Battery page, which shows both at the top.
- New contact: `phone intent android.intent.action.INSERT type=vnd.android.cursor.dir/contact 'name=Priya Shah' phone=5550199`, then `phone tap "Save"`; the contact's own page that opens next is the confirmation, so don't search for it again.
- Screenshot: `phone do 'recents' 'tap "Screenshot"'` saves the app shown first in Recents to Photos. Nothing on screen confirms it, so tap once, never again, and say it is saved.
- One app's page: `android.settings.APPLICATION_DETAILS_SETTINGS data=package:PKG`; its notifications: `android.settings.APP_NOTIFICATION_SETTINGS android.provider.extra.APP_PACKAGE=PKG`.
- Calendar `INSERT` opens a new event with the title filled in: set the start date and time on that screen (today's date comes with the task), tap Save, then check the event shows on that day.
- `SENDTO` and `SEND` only fill in the compose screen (SMS or email); nothing is sent until you tap send. `SEND` opens a Share list: tap the app, then "Just once".
- If Calendar or the mail app asks to sign in or add an account, stop and tell the user.

## Navigation

- `phone notifications` opens the shade with quick tiles as switches such as `"Bluetooth, On"` and `"Flashlight, Off"`; tap the whole label.
- Wi-Fi: read `switch "Wi‑Fi"` in `panel.action.INTERNET_CONNECTIVITY`, never the shade's "Internet" tile (it reads OFF even on Wi-Fi).
- Find any setting by name: `phone do 'open Settings' 'tap "Search Settings"' 'type "dark theme"' 'expect "Dark theme"'`, then tap the result.
- Submit a search box or a chat field without a button: type, then `phone key search` (`enter`, `send` and `done` do the same: the field's own keyboard action). `phone key tab` moves to the next field; in `phone do` write `key search`.

## Gotchas

- `WIFI_SETTINGS` and `SECURITY_SETTINGS` open pages Android hides from you; use `panel.action.WIFI`.
- The screen printed right after an intent can still be the previous app; run `phone screen`.
- First-run screens (Chrome, Maps, Gmail, Calendar) can come first: tap "SKIP", "No thanks" or "Use without an account".
- `phone` can't drag a slider to a level, such as brightness or a volume. Don't try other ways: open the page with the slider (`DISPLAY_SETTINGS`, `panel.action.VOLUME`) and tell the user to set it there. Switches beside it, such as "Adaptive brightness", work as usual.
