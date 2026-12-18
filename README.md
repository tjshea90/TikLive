# TikLive

Watch public TikTok LIVE streams smoothly on an old Android tablet (made for an Android 10 Go tablet with 2 GB),
with the phone doing the TikTok part.

- **The phone** (helper) finds lives: the LIVE feed, searches, @names, and lives you share from the TikTok app.
  It opens TikTok's own web pages in a hidden, signed-out browser and reads the stream addresses from them.
- **The tablet** only plays the raw video stream in a light hardware-decoded player. It never signs in to TikTok
  and never loads TikTok's site.

## Setup

1. Download `TikLive.apk` from the newest release and install it on **both** the phone and the tablet.
2. On the phone: open TikLive, choose **This is the phone**, allow notifications. Leave the helper on.
3. Turn on the phone's hotspot and join it on the tablet.
4. On the tablet: open TikLive, choose **This is the tablet**. The LIVE feed starts.

The tablet finds the phone by itself (the phone is the hotspot's gateway). If the phone is on another network,
type its address in the tablet's ⚙ Settings.

## Using it

- **Swipe up** for the next live, **swipe down** for the one before (or the ▲ button, or the d-pad).
- **Search** finds lives by words; `@name` opens that person's live directly.
- **☆** (Save; or double-tap the video) adds the person to Favorites. Favorites can be swiped through; ones that
  aren't live are skipped.
- **LIVE** reloads the LIVE feed; 🔊/🔇 turns the sound on or off.
- **Tap** the video to hide or show the buttons.
- **From the phone:** in the TikTok app, open a live, tap Share, then **TikLive**. The tablet plays it next.
- ⚙ Settings: picture quality (720p by default; lower is smoother), the phone's address, and a log to send if
  something doesn't work.

If TikTok shows the helper a check ("verify you're human"), the phone's notification says so: open TikLive on the
phone, tap **Show TikTok page** and do the check there.

## Limits

- Public lives only. Age-restricted lives need a signed-in account and won't open.
- No chat, gifts or comments: video and sound only.
- TikTok changes its site often; when lives stop appearing, the log in ⚙ Settings shows which step failed.

## Build

GitHub Actions builds, signs and releases the APK on every push to `main` (`.github/workflows/build.yml`).
The signing key (`app/tiklive.keystore`, password `tiklive`) is in the repo on purpose so every build signs the same
way and updates install over each other.

The helper listens on port 8833 on the local network only.
