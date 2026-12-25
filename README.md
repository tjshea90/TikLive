# TikLive

Watch public TikTok LIVE streams smoothly on an old Android tablet (made for an Android 10 Go tablet with 2 GB),
with the phone doing the TikTok part.

- **The phone** (helper) finds lives: the LIVE feed, searches, @names, and lives you share from the TikTok app.
  It opens TikTok's own web pages in a hidden browser (signed in to your TikTok account once you sign in on the phone)
  and reads the stream addresses from them.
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
  **All** (TikTok's LIVE feed), **GTA 6**, **Cats**, **Just chatting**, **Gaming**, **Music**, **Dance**, **Sports**,
  **ASMR**, **Cooking**, **Pets**, **Fitness**, or **＋** to type your own (each runs several TikTok LIVE searches and
  merges them; when TikTok finds nothing, the phone picks LIVE feed lives whose title, name, hashtags or emoji match,
  and the line under the count says so; when nothing matches, the grid says why instead of showing unrelated lives).
  The topics with the most viewers move to the front. **While All or ♀ Women is open the phone searches TikTok LIVE in the
  background** for women's first names and topics women go live about (306 words, picked by Tj's preferences; about 30 in the
  first minute, then 20 a minute, and in steps up to a steady 30 a minute as long as TikTok answers normally; the count line
  names the word), one search after another, and adds what it finds; it stops when you open a live, a profile or another topic, close
  Browse, or TikTok shows a check, and goes on where it stopped. Lives found later join below the ones you have seen, so the
  grid never jumps; tap the count line ("tap here to sort them in") to sort everything anew. The last list shows at once, marked with its age, while the
  phone finds today's. The order button (top bar) picks **▼ Most** / **▲ Fewest** viewers, **◎ TikTok**'s own order
  (with the phone signed in, that is your account's LIVE feed) or **✦ For you** (the default since 1.0 round 13).
  **✦ For you uses your TikTok account first**: ◉ live accounts you follow, ✦ lives your For You page points at (read at
  most every 10 minutes), then TikTok's LIVE feed for your account in TikTok's own order. Only when the account can't be
  used (phone not signed in, sign-in expired, a TikTok check, an empty feed) does it fall back to **TikLive's backup**:
  what it learned on the tablet from your favorites and the lives you watched longest (their order, plus ✧ LIVE searches of
  the learned words that are on TikLive's own lists; cleared in ⚙). The top line of Browse always says which source it is using and why. For All the phone sorts everything it has kept, and the count says "found so far" because TikTok never
  gives a full list. Scrolling near the end loads more by itself; ⟳ reloads (lives found in the last 30 minutes stay),
  **More lives** asks again. At the very end of **All** the phone looks again for fresh lives by itself (every 90 seconds;
  after three looks that found nothing it waits for a scroll or **More lives**), and new ones join at the bottom.
  Tap one to watch it; swiping then goes through the grid in that order, then on with lives like the ones you watched
  and a fresh look; when there is nothing new it says so and goes back to the first. The filter button
  opens a menu: **women only** (the default since round 23), hide ♂ / only marked ♀ / everyone / ♀ first (♂ hidden), **Mark all shown as ♀**, "count creators TikTok calls female as
  ♀", and 2 or 3 columns. Turn "Open on Browse" off in ⚙ to start on the feed.
- **🔍** on Browse searches **Accounts** (open a viewer's or creator's profile: their pictures, videos, ★ Favorite) or
  **Lives**. **★** on Browse lists your favorites. Live favorites are at the top of the grid with a gold ★ on the cover,
  whatever the filter; the phone checks up to 40 favorites a minute (all of them in turn) for lives the feed missed.
- **Women only is a guess:** TikTok does not say who is a woman, so All shows creators you marked ♀, women's first names, words
  and emoji in their names, and lives found by searching for women; names that say a man, and lives with no sign at all, are
  left out ("Show everyone" has them). Accounts you follow and your favorites always show, and topics such as GTA 6 and Cats
  show everyone but ♂. TikTok's gaming feed is no longer used.
- **Hold** a card or the video to mark that creator ♀ or ♂ (or save them). TikTok gives no gender, so these are your
  own labels, kept only on the tablet. Creators marked ♂ are hidden from Browse's default filter and from the LIVE
  feed and search (⚙ has a switch to show them).
- **Swipe up** for the next live, **swipe down** for the one before (or the **Next** button, or the d-pad).
- **Chat:** with "Show the live's chat" on (⚙), the phone reads the live's chat and the tablet shows it bottom-left,
  names in colour; a grey line says what the phone is doing (opening, waiting, no chat on this live, busy). Tap the
  chat for 15 lines instead of 8, hold it to hide it for this live. Sending (💬, off by default) needs you signed in to TikTok **on the phone**
  and the helper locked to the tablet; the 💬 box says what is missing and has **On the phone** (the TikTok app opens the live there).
  A message goes through TikTok's own chat box on the phone's page, once; the tablet says "sent" only when TikTok took it or the
  words showed up in the live's chat.
- **TikTok's check (captcha):** when TikTok shows the phone one, the tablet says so in Browse and on a live: tap
  **Solve it here** and do the check with your finger. The phone's page gets exactly your touches; TikLive solves nothing.
  It closes when TikTok is satisfied, and TikLive goes on. **Later** puts the notice away until TikTok's next check. It needs
  the helper locked to the tablet, and both devices on the same
  version. The phone's way works too: **Show TikTok page**, then **I passed the check: go on now**.
- **Hold** the video for **Open in the TikTok app on the phone**, to chat there with your own account.
- **Search** finds lives by words; `@name` opens that person's live directly.
- **☆** (Save; or double-tap the video) adds the person to Favorites. Favorites can be swiped through; ones that
  aren't live are skipped.
- **LIVE** reloads the LIVE feed; 🔊/🔇 turns the sound on or off.
- **Tap** the video to hide or show the buttons.
- **From the phone:** in the TikTok app, open a live, tap Share, then **TikLive**. The tablet plays it next.
- Hold a name in **Favorites** to remove it.
- ⚙ Settings: the **Phone** block at the top (awake / resting, memory, signed in, chat tests, **Sign in with the TikTok
  app**: a QR code on the tablet that you scan with the TikTok app on the phone), picture quality (720p by default; lower is smoother),
  stream mode (Smooth / Normal / Low delay), the phone's address, **Test the phone** (shows which route answered:
  hotspot, Wi-Fi Direct, USB or Bluetooth tether, VPN; all are tried at once), "Guess ♀ from names and emoji" (off by
  default; only orders "♀ first"), **Update TikLive**, and a log to send if something doesn't work.
- **Signing in (phone only; this is what lets Browse use your account):** on the phone press "Sign in to TikTok (your
  recommendations, Following and chat)"; the phone screen then says "Signed in to TikTok as @you", or that the sign-in
  expired. With "Let TikTok learn what I watch" (tablet ⚙, on by default) the phone keeps the live you watch open in its
  signed-in page (video off) so TikTok's recommendations follow your taste. TikTok's login page opens;
  while it is open (10 minutes at most) Google, Apple and Facebook pages may open too, but Google may still refuse an
  in-app page; then use the QR code (tablet ⚙ → Sign in with the TikTok app), email or the phone-number code, and press
  **Done signing in**. While the sign-in page is open, the tablet waits. Posting chat, updating the phone and the QR code
  need the helper locked to the tablet (offered once on the phone).
- **Rest:** the phone rests (no page, no CPU work) a minute after TikLive leaves the tablet's screen and wakes when it
  opens. Turning the helper off on the phone stops it completely; then even shares from the TikTok app are refused
  until you turn it on again.
- **Updating:** press Update on the tablet (it also asks the phone to update) or on the phone. The first time,
  Android asks to allow TikLive to install apps. The tablet (Android 10) always shows its own install screen; a recent
  phone may update without one. When the phone has a newer version, the tablet offers to update once.

If TikTok shows the helper a check ("verify you're human"), the tablet shows a notice: tap **Solve it here**. The
phone's notification says so too: open TikLive on the phone, tap **Show TikTok page** and do the check there.

## Limits

- Public lives only. Age-restricted lives need a signed-in account and won't open.
- Chat is read by the phone from TikTok's web page; it may be missing when TikTok shows no chat to a signed-out page.
  No gifts.
- TikTok changes its site often; when lives stop appearing, the log in ⚙ Settings shows which step failed.

## Build

GitHub Actions builds, signs and releases the APK on every push to `main` (`.github/workflows/build.yml`).
The signing key (`app/tiklive.keystore`, password `tiklive`) is in the repo on purpose so every build signs the same
way and updates install over each other.

The helper listens on port 8833 on the local network only.
