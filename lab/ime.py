#!/usr/bin/env python3
"""Lab: the Swoop keyboard, one APK, not compiled against compiled: CPU to show it in a new process, CPU and time of glides, memory."""
import os, re, statistics as st, subprocess, sys, tempfile, time
API, APK = int(sys.argv[1]), sys.argv[2]; PKG = "app.swoop.keyboard"; IME = PKG + "/.KeysService"
ROUNDS, PER = int(os.environ.get("ROUNDS", 3)), int(os.environ.get("PER", 3))
def sh(c, t=180):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=300); return (r.stdout + r.stderr).strip()
print("api", API, sh("getprop ro.product.cpu.abi"), "enforce", sh("getenforce"))
sh("settings put secure show_ime_with_hard_keyboard 1; settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; svc wifi disable; svc data disable; settings put system screen_off_timeout 1800000")
W = tempfile.mkdtemp(); subprocess.run(["unzip", "-q", "-o", APK, "classes*.dex", "-d", W], check=True)
dex = sorted((f for f in os.listdir(W) if re.fullmatch(r"classes\d*\.dex", f)), key=lambda f: int(re.sub(r"\D", "", f) or 1))
print(subprocess.run(["java", "lab/SpeedProfile.java", "make", W + "/all", *[f"{W}/{f}" for f in dex]], capture_output=True, text=True).stdout, {f: os.path.getsize(W + "/" + f) for f in dex}, os.path.getsize(APK))
print(adb("install", "lab-edit.apk").splitlines()[-1], adb("install", APK).splitlines()[-1]); time.sleep(4)
OTHER = sh("settings get secure default_input_method"); print("other keyboard:", OTHER, "|", sh(f"ime enable {IME}"), "|", sh(f"ime set {IME}"))
UID = sh(f"stat -c %u /data/data/{PKG}"); CUR = f"/data/misc/profiles/cur/0/{PKG}/primary.prof"; REF = f"/data/misc/profiles/ref/{PKG}/primary.prof"
adb("push", f"{W}/all/" + ("speed/primary.prof" if API <= 33 else "art-profile/baseline.prof"), "/data/local/tmp/all.prof")
def put(state):
    sh(f"ime set {OTHER}; am force-stop {PKG}; rm -f {REF}; cmd package compile -m verify -f {PKG}")
    if state == "all":
        if API <= 33: sh(f"cat /data/local/tmp/all.prof > {CUR}; chown {UID}:{UID} {CUR}")
        else: sh(f"rm -f {CUR}; cp /data/local/tmp/all.prof {REF}; chown system:{UID} {REF}; chmod 640 {REF}; restorecon {REF}")
    t = time.time(); r = sh(f"cmd package compile -m {'speed-profile' if state == 'all' else 'verify'} -f {PKG}"); d = time.time() - t
    f = sh(f"ls -l $(dirname $(pm path {PKG} | cut -d: -f2))/oat/*/"); return r[:40], round(d, 1), {m[1].replace("base.", ""): int(m[0]) // 1024 for m in re.findall(r"\s(\d+)\s+\d{4}-\d\d-\d\d \d\d:\d\d\s+(\S+)", f)}
CPU = "echo $(cut -d' ' -f1 /proc/$P/schedstat) $(awk '{s+=$1} END{printf \"%d\", s}' /proc/$P/task/*/schedstat)"
def geom():
    t = sh("dumpsys window windows"); dens = int(re.findall(r"\d+", sh("wm density"))[-1]); dp = dens / 160
    b = next(x for x in re.split(r"\n\s*Window #\d+ ", t) if "InputMethod" in x.split("\n", 1)[0])
    l, top, r, bot = map(int, re.search(r"(?:mFrame|frame)=\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b).groups()); w = r - l; pad = 5 * dp
    pitch = (w - 2 * pad) / 10; gx = min(max(pitch * .14, 3 * dp), 8 * dp); rowh = min(max(pitch * 1.35, 44 * dp), 56 * dp); unit = (w - 2 * pad + gx) / 10
    y = lambda i: int(top + 22 * dp + pad + 40 * dp + i * (rowh + gx * 1.5) + rowh / 2); x = lambda c: int(l + pad + (c + .5) * unit - gx / 2)
    k = {c: (x(i), y(0)) for i, c in enumerate("qwertyuiop")}; k.update({c: (x(.5 + i), y(1)) for i, c in enumerate("asdfghjkl")}); k.update({c: (x(1.5 + i), y(2)) for i, c in enumerate("zxcvbnm")}); return k
GL = ["to", "it", "as", "on", "we", "in", "up", "of", "go", "my", "so", "at"]
def sample(shot=None):
    sh(f"ime set {OTHER}; am force-stop {PKG}; am force-stop lab.edit; logcat -c"); time.sleep(1); sh(f"ime set {IME}"); time.sleep(.3)
    t = time.time(); sh("am start -W -n lab.edit/.Main")
    for _ in range(60):
        if "mInputShown=true" in sh("dumpsys input_method | grep -m1 mInputShown"): break
        time.sleep(.1)
    shown = time.time() - t; time.sleep(5)
    a = sh(f"P=$(pidof {PKG}); {CPU}").split("\n"); k = geom()
    for w in GL: sh(f"input swipe {k[w[0]][0]} {k[w[0]][1]} {k[w[1]][0]} {k[w[1]][1]} 220; sleep 0.35")
    b = sh(f"P=$(pidof {PKG}); sleep 0.5; {CPU}").split("\n")
    sh("uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1"); m = re.search(r'text="([^"]*)"[^>]*class="android.widget.EditText"', sh("cat /data/local/tmp/u.xml"))
    pss = next((int(m[1]) / 1024 for m in (re.search(r"TOTAL(?: PSS:)?\s+(\d+)", sh(f"dumpsys meminfo {PKG}")) for _ in range(4)) if m), 0)
    if shot: sh("screencap -p /data/local/tmp/s.png"); os.makedirs("shots", exist_ok=True); adb("pull", "/data/local/tmp/s.png", f"shots/ime-{API}-{shot}.png")
    # the keyboard's own timings
    sh(f"am start -W -n {PKG}/.DiagnosticsActivity"); time.sleep(1.5); sh("uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1"); g = re.search(r"glide: ([^&]*)", sh("cat /data/local/tmp/u.xml")); sh("input keyevent BACK")
    m1, a1 = map(int, a[0].split()); m2, a2 = map(int, b[0].split())
    return dict(shown=shown * 1000, m1=m1 / 1e6, a1=a1 / 1e6, mg=(m2 - m1) / 1e6, ag=(a2 - a1) / 1e6, pss=pss, text=m[1] if m else None, diag=g[1][:400] if g else None)
got = {"verify": [], "all": []}; info = {}
for r in range(ROUNDS):
    for s in (["verify", "all"] if r % 2 == 0 else ["all", "verify"]):
        info[s] = put(s); x = sample(s if r == 0 else None); print(s, info[s], x)
        while len(got[s]) < PER * (r + 1):
            try: got[s].append(sample())
            except (ValueError, IndexError, TypeError, StopIteration, subprocess.TimeoutExpired) as e: print("   again:", repr(e)); bad = info.setdefault("bad", []); bad.append(1); assert len(bad) < 9
        print("  ", s, got[s][-1])
def col(s, k): v = [x[k] for x in got[s]]; q = st.quantiles(v, n=4); return f"{st.median(v):.0f} [{q[0]:.0f}-{q[2]:.0f}]"
print(f"\nRESULT keyboard api {API} (median [middle half], n={ROUNDS*PER} each)\n| state | compile | keyboard shown ms | main thread CPU 5 s | all threads CPU 5 s | main CPU 12 glides | all CPU 12 glides | PSS MB |\n|" + " - |" * 8)
for s in got: print(f"| {s} | {info[s]} | {col(s,'shown')} | {col(s,'m1')} | {col(s,'a1')} | {col(s,'mg')} | {col(s,'ag')} | {col(s,'pss')} |")
print({s: [x["text"] for x in got[s]][:3] for s in got})
