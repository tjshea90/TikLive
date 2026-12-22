#!/usr/bin/env python3
"""Lab: one released app, unchanged, not compiled against compiled whole. The same random walk through its screens (monkey, fixed seeds): CPU by kind of thread, slow frames, memory."""
import os, re, statistics as st, subprocess, sys, tempfile, time
API, PKG, ACT, APK = int(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
ROUNDS, PER, EVENTS = int(os.environ.get("ROUNDS", 4)), int(os.environ.get("PER", 3)), int(os.environ.get("EVENTS", 220))
def sh(c, t=240):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=300); return (r.stdout + r.stderr).strip()
print("api", API, sh("getprop ro.product.cpu.abi"), "enforce", sh("getenforce"), "cores", sh("nproc"))
sh("settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; settings put system accelerometer_rotation 0")
if os.environ.get("NET") != "1": sh("svc wifi disable; svc data disable; cmd connectivity airplane-mode enable")
W = tempfile.mkdtemp(); subprocess.run(["unzip", "-q", "-o", APK, "classes*.dex", "-d", W], check=True)
dex = sorted((f for f in os.listdir(W) if re.fullmatch(r"classes\d*\.dex", f)), key=lambda f: int(re.sub(r"\D", "", f) or 1))
print(subprocess.run(["java", "lab/SpeedProfile.java", "make", f"{W}/all", *[f"{W}/{f}" for f in dex]], capture_output=True, text=True).stdout.strip())
adb("uninstall", PKG); print(adb("install", "-g", APK).splitlines()[-1]); sh(f"cmd appops set {PKG} SYSTEM_ALERT_WINDOW allow")
print(sh(f"am start -W -n {PKG}/{ACT}")); time.sleep(12); sh(f"input keyevent HOME; sleep 1; am force-stop {PKG}")
UID = sh(f"stat -c %u /data/data/{PKG}"); CUR = f"/data/misc/profiles/cur/0/{PKG}/primary.prof"; REF = f"/data/misc/profiles/ref/{PKG}/primary.prof"
adb("push", f"{W}/all/" + ("speed/primary.prof" if API <= 33 else "art-profile/baseline.prof"), "/data/local/tmp/all.prof"); os.makedirs("shots", exist_ok=True)
def put(state):
    sh(f"am force-stop {PKG}; rm -f {REF}; cmd package compile -m verify -f {PKG}")
    if state == "all":
        if API <= 33: sh(f"cat /data/local/tmp/all.prof > {CUR}; chown {UID}:{UID} {CUR}")
        else: sh(f"rm -f {CUR}; cp /data/local/tmp/all.prof {REF}; chown system:{UID} {REF}; chmod 640 {REF}; restorecon {REF}")
    return sh(f"cmd package compile -m {'speed-profile' if state == 'all' else 'verify'} -f {PKG}")[:30]
def cpu(p):
    out = sh(f"cd /proc/{p}/task && for t in *; do echo \"$(cut -d' ' -f1 $t/schedstat) $t $(cat $t/comm)\"; done 2>/dev/null"); d = dict(main=0, jit=0, gc=0, render=0, other=0)
    for l in out.split("\n"):
        m = re.match(r"(\d+) (\d+) (.*)", l)
        if not m: continue
        n = m[3]; k = "main" if m[2] == p else "jit" if n.startswith("Jit") else "gc" if n in ("HeapTaskDaemon", "FinalizerDaemon", "ReferenceQueueD") else "render" if n in ("RenderThread", "hwuiTask0", "hwuiTask1") or n.startswith("mali") else "other"
        d[k] += int(m[1]) / 1e6
    return d
def walk(seed, shot=None):
    sh(f"am force-stop {PKG}; input keyevent HOME; logcat -c"); time.sleep(.6)
    sh(f"am start -W -n {PKG}/{ACT}; sleep 3"); p = sh(f"pidof {PKG} | cut -d' ' -f1"); sh(f"dumpsys gfxinfo {PKG} reset >/dev/null")
    sh(f"monkey -p {PKG} -s {seed} --throttle 90 --pct-touch 72 --pct-motion 20 --pct-appswitch 8 --pct-trackball 0 --pct-nav 0 --pct-majornav 0 --pct-syskeys 0 --pct-anyevent 0 --pct-flip 0 --pct-pinchzoom 0 --pct-rotation 0 --ignore-crashes --ignore-timeouts --ignore-security-exceptions {EVENTS}; sleep 1")
    q = sh(f"pidof {PKG} | cut -d' ' -f1"); d = cpu(p) if q == p else None; g = sh(f"dumpsys gfxinfo {PKG} | grep -E 'Total frames|Janky frames:|th percentile'; dumpsys meminfo {PKG} | grep -m1 TOTAL")
    if shot: sh("screencap -p /data/local/tmp/s.png"); adb("pull", "/data/local/tmp/s.png", f"shots/{PKG}-{API}-{shot}.png")
    crash = sh("logcat -d -b crash -v brief | grep -m1 -A1 FATAL")
    if d is None: return dict(seed=seed, died=crash or f"process {p} -> {q or 'none'}")
    f = lambda k: (lambda m: float(m[1]) if m else None)(re.search(k, g))
    d.update(seed=seed, sum=sum(d.values()), frames=f(r"Total frames rendered: (\d+)"), slow=f(r"Janky frames: (\d+)"), p90=f(r"90th percentile: (\d+)"), p99=f(r"99th percentile: (\d+)"), pss=(f(r"TOTAL(?: PSS:)?\s+(\d+)") or 0) / 1024); return d
got = {"verify": {}, "all": {}}; end = time.time() + 60 * float(os.environ.get("MIN", 22))
for r in range(ROUNDS):
    if time.time() > end: break
    for s in (["verify", "all"] if r % 2 == 0 else ["all", "verify"]):
        print(s, put(s)); walk(1)
        for i in range(PER):
            x = walk(100 + r * PER + i, f"{s}{i}" if r == 0 else None); got[s][x["seed"]] = x; print("  ", s, {k: round(v) if isinstance(v, float) else v for k, v in x.items()})
seeds = [i for i in got["verify"] if i in got["all"] and "died" not in got["verify"][i] and "died" not in got["all"][i]]
print(f"\nRESULT walk {PKG} api {API}, {len(seeds)} walks each (median [middle half], CPU ms from process start)\n| what | not compiled | compiled | same walk, difference |\n| - | - | - | - |")
for k in ("sum", "main", "jit", "gc", "render", "other", "frames", "slow", "p90", "p99", "pss"):
    a, b = [[got[s][i][k] or 0 for i in seeds] for s in ("verify", "all")]
    if len(a) < 3: continue
    c = lambda v: (lambda q: f"{st.median(v):.0f} [{q[0]:.0f}-{q[2]:.0f}]")(st.quantiles(v, n=4)); print(f"| {k} | {c(a)} | {c(b)} | {c([y - x for x, y in zip(a, b)])} |")
