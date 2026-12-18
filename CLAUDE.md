# TikLive — notes for Claude

- Tj's app. Read HANDOFF.md first; update it (State / Next) and push after every step.
- Java + Views only (the tablet is Android 10 Go, armv7, 2 GB). minSdk 29.
- Builds and releases only on GitHub Actions (push to main). `[no-release]` in a commit message skips the release.
- Never ADB. Never sign in to TikTok on the tablet. Public lives only. Don't use ports 8765-8767 (LinkMeter) or 8797 (FastWifi).
- Ask Tj before making the repo public/private or changing anything outside this repo.
