---
name: youtube
description: YouTube and YouTube Music. Play a video, song, bhajan or the news, pause, resume, skip and say what's playing.
metadata:
  packages: com.google.android.youtube, com.google.android.apps.youtube.music
  covers: play videos, songs, bhajans, film songs, news, pause, resume, next, what's playing
  rom: any
  verified-on: Pixel emulator, Android 15, YouTube 21.50.522, YouTube Music 9.49.53 (signed out)
  version: 1
---

## Fast paths

Play a song or video:

1. Search by link, the user's words joined by `+`: `phone link 'https://www.youtube.com/results?search_query=hanuman+chalisa'`
2. A protected system screen now is Android asking about YouTube's notifications: `phone back` once, never "Allow". The results stay.
3. Tap the first row that fits, by number.
4. `phone media`: done when YouTube is playing what you tapped. "stopped" just after the tap is loading: `phone wait 3`, check again. If it can't tell which app, `phone screen`: the player page with that title is the check.
5. Answer in a few words; it's read out over the music.

From any screen: `phone media pause`, `phone media play`, `phone media next`.

## Results

- A video: `button "TITLE - 9 minutes, 42 seconds - Go to channel …"`. Tap the row, not "Go to channel" or "Action menu".
- "Mix - …", "Playlist - …" and long jukebox videos play many songs: good for "some songs".
- News: a "LIVE" row.
- Skip "Sponsored" rows and Shorts ("play Short") unless asked.

## Playing

- An ad first ("Skip ad"): `phone do 'wait 5' 'tap "Skip"'`. Never "Visit advertiser" or "Install".
- "Turn on accessibility controls for the video player?": "Dismiss".
- A Premium or free-trial offer: close it ("No thanks", "Skip trial"). Never a trial or payment.

## Gotchas

- YouTube Music without an account shows only "Sign in": use YouTube. Only when named: `phone link 'https://music.youtube.com/search?q=fela+kuti'`.
- "Subscribe" and "Like" change the user's account: only when asked.
