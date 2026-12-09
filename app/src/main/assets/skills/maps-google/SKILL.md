---
name: maps-google
description: Google Maps. Find a place, get directions and travel times, find places nearby, and share a place or route.
metadata:
  packages: com.google.android.apps.maps
  covers: find a place, directions, travel time, nearby, share a place or route
  aliases: maps, google maps, directions, travel time, walking time, driving time, near me
  rom: any
  verified-on: Pixel emulator, Android 15, Maps 11.129
  version: 1
---

## Fast paths

```
phone open Maps
phone tap "Search here"
phone do 'type "Search here" "coffee near Ferry Building"' 'key enter'
```

## Where things are

- Typing shows suggestions `button "Ferry Building · San Francisco, CA"`; tap one for its place, or `key enter` for a list.
- A list: per place, its name, stars, type, address, "Open · Closes 6 PM", then "Directions to NAME, ADDRESS" and "Share NAME". The first may be "Sponsored".
- A place: name, stars, hours; "Directions", "Share NAME", "Save"; `phone swipe up` for "Address: …".
- Directions: "Choose start location" or the start, the destination, mode tabs `"Transit mode: 13 min"`, routes `"14 min · (1.3 mi) · Fastest route"`, "Overflow menu".

## Recipes

- Travel time: on the place tap "Directions". Without the user's location, tap "Choose start location", type the start, tap its suggestion. Each mode tab carries its time.
- Nearby: search "coffee near PLACE"; "near me" needs location on.
- Share a place: "Share NAME". A route: "Overflow menu", "Share directions". Both open the share sheet: pick the app the user named, then that app's card.

## Gotchas

- "(no readable elements)": `phone wait 1`.
- Without location, don't pick "Your location" as the start.
- Navigate, only when asked: `phone intent android.intent.action.VIEW 'data=google.navigation:q=Ferry+Building+San+Francisco&mode=w'` (d drive, w walk, b bike) starts it at once, with no question. For times, read Directions.
- Live ETA sharing needs an account; share the route.
