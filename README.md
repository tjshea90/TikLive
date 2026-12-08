# TikLive

A tiny native Android player for **public TikTok LIVE streams**: no TikTok app, no login, no TikTok website scripts.
Built first for a 2 GB Android 10 (Go edition) tablet; also runs on newer phones.

Status: foundation only (M0). The first playable build is milestone M1. See [HANDOFF.md](HANDOFF.md).

- Install: download the newest `TikLive-*.apk` from Releases and open it on the device (allow installs from your browser).
  Each build is signed with the same key, so new versions install over old ones.
- How it works: one HTTPS request to a creator's `tiktok.com/@name/live` page gives the live status and a direct video
  stream link; Android's media player (Media3) plays it with the hardware video decoder.
- Not affiliated with TikTok. Public streams only; it never signs in.

For Claude sessions: start with `CLAUDE.md`, then `bash tools/resume.sh`.
