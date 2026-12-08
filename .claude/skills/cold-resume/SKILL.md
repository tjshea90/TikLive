---
name: cold-resume
description: Start or resume work on TikLive after an interruption or in a brand-new session with no context. Use at the start of EVERY session in this repo, after a usage-limit cut-off, or when unsure what is done and what is next.
---

# Cold resume (TikLive)

The user's usage limit can end a session at any moment, mid-edit. Everything below exists so a new session loses nothing.

1. `bash tools/resume.sh` (the SessionStart hook already ran `--brief`; run the full one if you need all of HANDOFF.md).
   It shows branch, unpushed commits, last push, whether the Android SDK is installed, the autosave loop, recent commits,
   and the `## Status` + `## NEXT STEPS` sections of HANDOFF.md.
2. Write this session's commit trailers (the two attribution lines your system reminder gives) to `.checkpoint/trailers`.
3. If it says **NO GIT REMOTE** or **Unpushed commits > 0**: `add_repo` tjshea90/TikLive (access: push) if needed,
   `git remote add origin https://github.com/tjshea90/tiklive` if missing, then `bash tools/checkpoint.sh "sync"`.
4. If it says **Android SDK: MISSING**: `bash tools/setup.sh` (2-4 min). Add `--build` to prove the toolchain.
5. Read `CLAUDE.md` and `HANDOFF.md` fully. Do not redo anything under `## Done`.
6. Look at the newest commits: if the tip is `wip: autosave ...`, the last session was cut off mid-step. `git show --stat HEAD`
   and the IN PROGRESS line of HANDOFF.md tell you which step; finish it, build, then make a real checkpoint.
7. Continue with the first unchecked item of `## NEXT STEPS`.

## While working: the checkpoint ladder
- L0 every Write/Edit -> throttled (90 s) `wip:` commit + background push (PostToolUse hook)
- L0b `tools/autosave-loop.sh` every 90 s in the background (long builds, edits made by scripts)
- L1 end of every turn -> forced `wip:` commit + push (Stop hook)
- L2 after each finished unit of work -> `bash tools/checkpoint.sh "feat: ..."` (real message)
- L3 each milestone -> update HANDOFF.md FIRST, then `bash tools/checkpoint.sh --tag mN-name "what it delivers"`
  (pushing that commit to `main` as the TIP makes CI publish GitHub Release `mN-name` with `TikLive-mN-name.apk`)

Rules: before a task longer than about 10 minutes, write its plan and first step into HANDOFF.md under NEXT STEPS
(mark it `IN PROGRESS`) and checkpoint. Never leave HANDOFF.md describing work that is not in a commit.
If the hooks do not fire (session opened in another folder): `bash tools/autosave-loop.sh start` and call
`tools/checkpoint.sh` by hand after each unit of work.
