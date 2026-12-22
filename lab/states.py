#!/usr/bin/env python3
"""Lab: one released app, unchanged, in several compile states. Main-thread and whole-process CPU of a cold start (ns, from schedstat), start time, memory."""
import os, re, statistics as st, subprocess, sys, tempfile, time
API, PKG, ACT, APK = int(sys.argv[1]), sys.argv[2], sys.argv[3], sys.argv[4]
ROUNDS, PER = int(os.environ.get("ROUNDS", 3)), int(os.environ.get("PER", 4))
SCROLL = os.environ.get("SCROLL", "1") == "1"
def sh(c, t=180):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=300); return (r.stdout + r.stderr).strip()
def base(): return os.path.dirname(sh(f"pm path {PKG}").split("\n")[0].replace("package:", ""))
def files():
    out = sh(f"ls -l {base()}/oat/*/ 2>&1"); return {m[1]: int(m[0]) for m in re.findall(r"\s(\d+)\s+\d{4}-\d\d-\d\d \d\d:\d\d\s+(\S+)", out)}
def status():
    t = sh(f"pm art dump {PKG}") if API >= 34 else sh(f"dumpsys package dexopt | sed -n '/\\[{PKG}\\]/,/^  \\[/p'")
    return " ".join(sorted(set(re.findall(r"status=([^\]]*)", t))))
print("api", API, sh("getprop ro.product.cpu.abi"), "enforce", sh("getenforce"), "cores", sh("nproc"))
sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000")
if os.environ.get("NET") != "1": sh("svc wifi disable; svc data disable; cmd connectivity airplane-mode enable")
W = tempfile.mkdtemp(); subprocess.run(["unzip", "-q", "-o", APK, "classes*.dex", "-d", W], check=True)
dex = sorted((f for f in os.listdir(W) if re.fullmatch(r"classes\d*\.dex", f)), key=lambda f: int(re.sub(r"\D", "", f) or 1))
def make(d, *o): print("  ", subprocess.run(["java", "lab/SpeedProfile.java", "make", f"{W}/{d}", *o, *[f"{W}/{f}" for f in dex]], capture_output=True, text=True).stdout.strip())
make("all"); make("none", "--no-classes")
print("  dex:", {f: os.path.getsize(f"{W}/{f}") for f in dex}, "apk", os.path.getsize(APK))
adb("uninstall", PKG); print("  ", adb("install", "-g", APK).splitlines()[-1])
sh(f"cmd appops set {PKG} SYSTEM_ALERT_WINDOW allow")
print(sh(f"am start -W -n {PKG}/{ACT}")); time.sleep(14)   # its own profile, if it ships one, is written by its library 5 s after the first start
UID = sh(f"stat -c %u /data/data/{PKG}"); CUR = f"/data/misc/profiles/cur/0/{PKG}/primary.prof"
sh("input keyevent HOME"); time.sleep(1); sh(f"am force-stop {PKG}"); sh(f"cp {CUR} /data/local/tmp/own.prof"); own = int(sh("stat -c %s /data/local/tmp/own.prof 2>/dev/null") or 0)
OWN = subprocess.run(["unzip", "-l", APK], capture_output=True, text=True).stdout.count("dexopt/baseline.prof") > 0
print("  its own profile:", OWN, own, "bytes on the device")
sh("screencap -p /data/local/tmp/s.png"); os.makedirs("shots", exist_ok=True)
ext = "speed/primary.prof" if API <= 33 else "art-profile/baseline.prof"
for d in ("all", "none"): adb("push", f"{W}/{d}/{ext}", f"/data/local/tmp/{d}.prof")
def put(state):
    sh(f"am force-stop {PKG}")
    if API <= 33:
        sh(f"rm -f /data/misc/profiles/ref/{PKG}/primary.prof; : > {CUR}")
        if state in ("own", "all", "none"): sh(f"cat /data/local/tmp/{state}.prof > {CUR}; chown {UID}:{UID} {CUR}")
        f = {"verify": "verify", "speed": "speed"}.get(state, "speed-profile")
        sh(f"cmd package compile -m verify -f {PKG}"); t = time.time(); r = sh(f"cmd package compile -m {f} -f {PKG}"); d = time.time() - t
    else:
        sh(f"rm -f /data/misc/profiles/ref/{PKG}/primary.prof /data/misc/profiles/cur/0/{PKG}/primary.prof")
        sh(f"cmd package compile -m verify -f {PKG}")
        if state in ("own", "all", "none"):
            R = f"/data/misc/profiles/ref/{PKG}/primary.prof"; sh(f"cp /data/local/tmp/{state}.prof {R}; chown system:{UID} {R}; chmod 640 {R}; restorecon {R}")
        f = {"verify": "verify", "speed": "speed"}.get(state, "speed-profile"); t = time.time(); r = sh(f"cmd package compile -m {f} -f {PKG}"); d = time.time() - t
    return r.splitlines()[-1][:60], d
CPU = "awk '{s+=$1} END{printf \"%d\", s}' /proc/$P/task/*/schedstat"
def start(shot=None):
    sh(f"am force-stop {PKG}"); time.sleep(0.6); sh("logcat -c")
    r = sh(f"am start -W -n {PKG}/{ACT} | grep -E 'TotalTime|LaunchState'; P=$(pidof {PKG} | cut -d' ' -f1); echo pid $P; echo m1 $(cut -d' ' -f1 /proc/$P/schedstat); sleep 4; echo m2 $(cut -d' ' -f1 /proc/$P/schedstat); echo a2 $({CPU}); dumpsys meminfo {PKG} | grep -m1 TOTAL")
    g = lambda k: (lambda m: int(m[1]) if m else None)(re.search(k + r"\s+(\d+)", r))
    d = dict(total=g("TotalTime:"), m1=g("m1"), m2=g("m2"), a2=g("a2"), pss=g("TOTAL(?: PSS:)?"))
    disp = [int(x[1] or 0) * 1000 + int(x[2]) for x in re.findall(r"Displayed (\S+?)(?: for user 0)?: \+(?:(\d+)s)?(\d+)ms", sh("logcat -d -v brief -s ActivityTaskManager ActivityManager"))]
    d["disp"] = max(disp) if disp else d["total"]
    if SCROLL:
        W_, H_ = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
        sh("; ".join([f"input swipe {W_//2} {H_*3//4} {W_//2} {H_//4} 150; input swipe {W_//2} {H_//4} {W_//2} {H_*3//4} 150"] * 3) + "; sleep 1")
        q = sh(f"P=$(pidof {PKG} | cut -d' ' -f1); echo m3 $(cut -d' ' -f1 /proc/$P/schedstat); echo a3 $({CPU})")
        for k in ("m3", "a3"):
            m = re.search(k + r" (\d+)", q); d[k] = int(m[1]) if m else None
        d["ms"] = d["m3"] - d["m2"] if d["m3"] and d["m2"] and d["m3"] >= d["m2"] else None
    if shot: sh(f"screencap -p /data/local/tmp/s.png"); adb("pull", "/data/local/tmp/s.png", f"shots/{PKG}-{API}-{shot}.png")
    return d
states = ["verify"] + (["own"] if OWN and API <= 33 else []) + ["all", "none", "speed"]
got = {s: [] for s in states}; info = {}
for r in range(ROUNDS):
    for s in (states if r % 2 == 0 else states[::-1]):
        res, d = put(s); start(None if r else s)      # one start that does not count
        got[s] += [start() for _ in range(PER)]
        info[s] = (res, round(d, 1), status(), {k.replace("base.", ""): v // 1024 for k, v in files().items()})
def col(s, k, div=1.0):
    v = [x[k] / div for x in got[s] if x.get(k) is not None]
    if len(v) < 3: return "-"
    q = st.quantiles(v, n=4); return f"{st.median(v):.0f} [{q[0]:.0f}-{q[2]:.0f}]"
print(f"\nRESULT {PKG} api {API} (median [middle half], n={ROUNDS*PER} each, rounds interleaved)")
print("| state | compile s | files KB | start to screen ms | main thread CPU to screen ms | main thread CPU, 4 s | all threads CPU, 4 s | main thread CPU, 6 swipes | PSS MB |\n|" + " - |" * 9)
for s in states: print(f"| {s} | {info[s][1]} {info[s][2]} | {info[s][3]} | {col(s,'disp')} | {col(s,'m1',1e6)} | {col(s,'m2',1e6)} | {col(s,'a2',1e6)} | {col(s,'ms',1e6)} | {col(s,'pss',1024)} |")
