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

- The tablet opens on **Browse**: a grid of the lives the phone found, with cover pictures. Pick a topic:
  **All** (TikTok's LIVE feed), **GTA 6**, **Cats** or **Chatting** (each runs several TikTok LIVE searches and merges
  them). **Most viewers / Fewest viewers** switches the order (fewest shows smaller, everyday streamers first).
  Scrolling near the end loads more by itself; ⟳ reloads (lives found in the last 30 minutes stay), **More lives**
  asks again. Tap one to watch it; swiping then goes through the grid in that order. The chip (♀ + new / ♀ only /
  All) filters by your own marks. Turn "Open on Browse" off in ⚙ to start on the feed.
- **Hold** a card or the video to mark that creator ♀ or ♂ (or save them). TikTok gives no gender, so these are your
  own labels, kept only on the tablet. Creators marked ♂ are hidden from Browse's default filter and from the LIVE
  feed and search (⚙ has a switch to show them).
- **Swipe up** for the next live, **swipe down** for the one before (or the ▲ button, or the d-pad).
- **Search** finds lives by words; `@name` opens that person's live directly.
- **☆** (Save; or double-tap the video) adds the person to Favorites. Favorites can be swiped through; ones that
  aren't live are skipped.
- **LIVE** reloads the LIVE feed; 🔊/🔇 turns the sound on or off.
- **Tap** the video to hide or show the buttons.
- **From the phone:** in the TikTok app, open a live, tap Share, then **TikLive**. The tablet plays it next.
- Hold a name in **Favorites** to remove it.
- ⚙ Settings: picture quality (720p by default; lower is smoother), the phone's address, **Test the phone**,
  **Update TikLive**, and a log to send if something doesn't work.
- **Updating:** press Update on the tablet (it also asks the phone to update) or on the phone. The first time,
  Android asks to allow TikLive to install apps. The tablet (Android 10) always shows its own install screen; a recent
  phone may update without one. When the phone has a newer version, the tablet offers to update once.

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
