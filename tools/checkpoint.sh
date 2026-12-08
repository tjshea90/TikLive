#!/usr/bin/env bash
# Checkpoint ladder: assume Claude can be cut off at ANY moment (usage limit, crash, container reclaimed).
#   bash tools/checkpoint.sh "feat: message"          L2  commit everything + push (retries), real message
#   bash tools/checkpoint.sh --auto                   L0  throttled "wip:" commit + background push (PostToolUse hook)
#   bash tools/checkpoint.sh --auto --force           L1  "wip:" commit + push now, no throttle (Stop hook, autosave loop)
#   bash tools/checkpoint.sh --tag NAME "message"     L3  milestone: commit "milestone(NAME): message" + local tag + push
# Never fails the caller (hooks must not block work). State lives in .checkpoint/ (untracked).
# A pushed commit on main whose message starts with "milestone(NAME):" makes CI publish GitHub Release NAME with the APK
# (the cloud git proxy refuses tag pushes with 403, so the Release and its tag are created by CI, not from here).
set -u
cd "$(git rev-parse --show-toplevel 2>/dev/null)" || exit 0
S=.checkpoint; mkdir -p "$S"
THROTTLE=${CHECKPOINT_THROTTLE:-90}
auto=0; force=0; tag=""; msg=""
while [ $# -gt 0 ]; do
  case "$1" in
    --auto) auto=1;; --force) force=1;; --tag) tag="${2:-}"; shift;;
    *) msg="$1";;
  esac; shift
done
now=$(date +%s)

# never commit in the middle of a merge / rebase / cherry-pick: a half-resolved tree must not become a checkpoint
G=$(git rev-parse --git-dir)
for f in MERGE_HEAD REBASE_HEAD CHERRY_PICK_HEAD rebase-merge rebase-apply; do [ -e "$G/$f" ] && exit 0; done

have_remote() { git remote get-url origin >/dev/null 2>&1; }

push_now() {
  have_remote || { echo "NO_REMOTE $(date -u +%FT%TZ)" > "$S/push_status"; return 1; }
  local d=2
  for i in 1 2 3 4; do
    if git -c push.negotiate=true push -u origin HEAD >/dev/null 2>&1; then
      echo "OK $(git rev-parse --short HEAD) $(date -u +%FT%TZ)" > "$S/push_status"; return 0
    fi
    sleep $d; d=$((d*2))
  done
  echo "FAILED $(git rev-parse --short HEAD) $(date -u +%FT%TZ)" > "$S/push_status"; return 1
}

if [ $auto -eq 1 ] && [ $force -eq 0 ]; then
  last=$(cat "$S/last_auto" 2>/dev/null || echo 0)
  [ $((now-last)) -lt "$THROTTLE" ] && exit 0
fi

git add -A >/dev/null 2>&1
if git diff --cached --quiet; then
  # nothing new to commit, but retry an earlier failed or pending push
  if have_remote && { [ -n "$(git log '@{u}..' --oneline 2>/dev/null)" ] || ! git rev-parse '@{u}' >/dev/null 2>&1; } \
     && git rev-parse HEAD >/dev/null 2>&1; then
    if [ $auto -eq 1 ]; then ( push_now ) >/dev/null 2>&1 &
    else push_now && echo "pushed: $(git log -1 --format='%h %s')" || echo "push FAILED ($(cat $S/push_status))" >&2; fi
  elif [ $auto -eq 0 ]; then echo "nothing to checkpoint (tree clean, nothing unpushed)"; fi
  exit 0
fi

echo "$now" > "$S/last_auto"
if [ $auto -eq 1 ]; then
  git commit -q --no-verify -m "wip: autosave $(date -u +%FT%TZ)" >/dev/null 2>&1
else
  case "$tag" in "") :;; *) case "$msg" in milestone\(*) :;; *) msg="milestone($tag): ${msg:-milestone}";; esac;; esac
  # The attribution trailers are THIS session's: the system reminder gives them; write them once per session to
  # .checkpoint/trailers (untracked) and every checkpoint uses them. Without that file: a generic co-author line.
  TRAILERS=$(cat "$S/trailers" 2>/dev/null)
  [ -z "$TRAILERS" ] && TRAILERS="Co-Authored-By: Claude <noreply@anthropic.com>"
  git commit -q --no-verify -m "${msg:-checkpoint}

$TRAILERS" >/dev/null 2>&1
fi
[ -n "$tag" ] && git tag -f -a "$tag" -m "${msg:-milestone $tag}" >/dev/null 2>&1   # local only (tag pushes get 403)

if [ $auto -eq 1 ]; then ( push_now ) >/dev/null 2>&1 &   # never slow the editor down
else
  push_now && echo "checkpoint pushed: $(git log -1 --format='%h %s')" \
           || echo "checkpoint committed LOCALLY ONLY ($(cat $S/push_status)) - NOT safe on GitHub yet" >&2
fi
exit 0
