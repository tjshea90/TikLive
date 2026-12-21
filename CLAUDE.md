# TikLive — notes for Claude

- Tj's app. Read HANDOFF.md first; update it (State / Next) and push after every step.
- Java + Views only (the tablet is Android 10 Go, armv7, 2 GB). minSdk 29.
- Builds and releases only on GitHub Actions (push to main). `[no-release]` in a commit message skips the release.
- Never ADB. Never sign in to TikTok on the tablet. Public lives only. Don't use ports 8765-8767 (LinkMeter) or 8797 (FastWifi).
- Ask Tj before making the repo public/private or changing anything outside this repo.

## Cut-off handoff rule (Tj, 2026-12-20, permanent)

Any session can be cut off by a usage limit at any moment, and the next session may be a different Claude account that has nothing but this GitHub repo. So:
- **Before any work:** read `CLAUDE.md` and `HANDOFF.md`.
- **During work:** commit and push to your work branch (`claude/...`) after every finished step, never only at the end. `main` is for releases (CI releases every push to `main` unless the message has `[no-release]`). Work that is not pushed does not exist for the next account.
- **Keep `HANDOFF.md` current at every push:** what is done, what is in progress, the exact next step, the files touched, and how to resume (work branch, how it reaches `main`, build commands). If something in it is no longer true, fix it in the same push.

## Audit and improvement rule (Tj, 2026-12-21, permanent)

Added on top of the standing rules in this file; it changes and removes none of them. In Tj's words:

> If I ask claude to audit or look for improvements in apps, do not make up improvements if there are none or if they are likely to cause regressions. It is a legitimate response for claude to respond that it could not find updates or changes worth building into the app. Updates and changes must be legitimate and worth building, and unlikely to cause regressions or problems or slow down the app or waste battery.
