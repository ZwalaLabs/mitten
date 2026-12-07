---
name: clock-google
description: Google Clock. List, switch, edit or delete alarms; timers and the stopwatch. New alarms and timers go through the android-basics intents.
metadata:
  packages: com.google.android.deskclock
  covers: alarms, timers, stopwatch
  aliases: clock, alarm, alarms, timer, timers, stopwatch, wake me
  rom: any
  verified-on: Pixel emulator, Android 15, Clock 7.5
  version: 1
---

## Fast paths

```
phone intent android.intent.action.SHOW_ALARMS
phone intent android.intent.action.SHOW_TIMERS
```

## Where things are

- Tabs: "Alarm", "Clock", "Timer", "Stopwatch", "Bedtime".
- Each alarm: `button "6:15 AM"`, `switch "6:15 AM alarm" ON`, a `text` with its days ("Mon, Tue" or "Tomorrow"), and its label as a button.
- Each timer: its label ("Pasta" or "2m Timer"), "Pause" or "Start", "Reset", "+1:00", "Delete".

## Recipes

- Which alarms are on: each `switch "… alarm" ON`. SHOW_ALARMS can open mid-list: `phone swipe down` until the list stops changing, then `phone swipe up` until no new alarms appear.
- Turn one on or off: `phone tap "7:30 AM alarm"`.
- Open one: `tap "Expand 7:30 AM alarm"`. It shows "Add label" (or the label), seven day boxes, "Delete".
- Label: tap "Add label" or the label, `type "Gym"`, tap "OK".
- New time: tap "7:30 AM", tap "Switch to text input mode for the time input.", `type "07"`, tap the minutes, type them, tap "AM" or "PM", tap "OK".
- Days: a new alarm takes `DAYS:ints` (android-basics). The boxes show only letters and start on Clock's "Start week on" day: count from the "M" box (next is Tue; Sun is just before M, or last) and tap by number from the latest screen.
- Change or delete only alarms the task named, else ask; never edit one into a new alarm. Delete: open it, tap "Delete".
- Stopwatch tab: "Start", "Lap", "Pause", "Reset".

## Gotchas

- Bedtime needs first-time setup: tell the user, don't set it up.
