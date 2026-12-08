#!/usr/bin/env bash
# Cold-resume report. Runs automatically at session start (SessionStart hook) and by hand.
#   bash tools/resume.sh          full report (prints all of HANDOFF.md at the end)
#   bash tools/resume.sh --brief  compact (used by the hook)
cd "$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
brief=0; [ "${1:-}" = "--brief" ] && brief=1
echo "=== TIKLIVE RESUME REPORT ($(date -u +%FT%TZ)) ==="
echo "Branch: $(git branch --show-current)  HEAD: $(git log -1 --format='%h %s' 2>/dev/null || echo '(no commits)')"
if git remote get-url origin >/dev/null 2>&1; then
  echo "Remote: $(git remote get-url origin | sed 's#//[^@]*@#//#')"
  # a clone of an EMPTY repo (or some shallow clones) has no fetch refspec -> no origin/main -> "no upstream" forever
  git config --get remote.origin.fetch >/dev/null || git config remote.origin.fetch '+refs/heads/*:refs/remotes/origin/*'
  git fetch -q origin 2>/dev/null
  if git rev-parse '@{u}' >/dev/null 2>&1; then
    ahead=$(git rev-list --count '@{u}..' 2>/dev/null); behind=$(git rev-list --count '..@{u}' 2>/dev/null)
    echo "Unpushed commits: $ahead   Behind remote: $behind   (unpushed > 0 -> bash tools/checkpoint.sh \"sync\")"
  else
    echo "!! Branch has no upstream yet -> bash tools/checkpoint.sh \"sync\" (pushes with -u)"
  fi
else
  echo "!! NO GIT REMOTE: work exists only in this container. add_repo tjshea90/TikLive (access: push), then:"
  echo "   git remote add origin https://github.com/tjshea90/tiklive && bash tools/checkpoint.sh \"sync\""
fi
[ -f .checkpoint/push_status ] && echo "Last push: $(cat .checkpoint/push_status)"
[ -s .checkpoint/trailers ] || echo "Commit trailers NOT set for this session: write the two attribution lines from your system reminder (Co-Authored-By..., Claude-Session...) to .checkpoint/trailers"
echo "Uncommitted files: $(git status --porcelain | wc -l)"
if [ -n "${ANDROID_HOME:-}" ] && [ -d "${ANDROID_HOME}/platforms/android-36" ] || [ -d /opt/android-sdk/platforms/android-36 ]; then
  echo "Android SDK: present"
else
  echo "Android SDK: MISSING in this container -> bash tools/setup.sh   (about 2-4 min, needed before any Gradle build)"
fi
bash tools/autosave-loop.sh start 2>/dev/null | head -1
echo; echo "--- Recent commits ---"; git log --oneline -n $([ $brief = 1 ] && echo 8 || echo 20) 2>/dev/null
echo; echo "--- HANDOFF.md: status + exact next steps ---"
awk '/^## (Status|NEXT STEPS)/{p=1; print; next} /^## /{p=0} p' HANDOFF.md 2>/dev/null
[ $brief = 1 ] && { echo; echo "Read CLAUDE.md and HANDOFF.md fully before editing. Build check: ./gradlew :app:assembleRelease"; exit 0; }
echo; echo "--- Full HANDOFF.md ---"; cat HANDOFF.md 2>/dev/null
