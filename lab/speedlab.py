#!/usr/bin/env python3
"""What a whole-app speed profile does: install states, compile time, sizes, cold starts, CPU, memory. Prints one table."""
import argparse, os, re, statistics as st, subprocess, sys, tempfile, time

def sh(cmd, timeout=180):
    r = subprocess.run(["adb", "shell", cmd], capture_output=True, text=True, timeout=timeout)
    return (r.stdout + r.stderr).replace("\r", "").strip()

def adb(*a, timeout=300):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=timeout)
    return (r.stdout + r.stderr).replace("\r", "").strip()

ap = argparse.ArgumentParser()
for x in ("api", "pkg", "activity", "old", "new", "dm", "prefs"): ap.add_argument("--" + x)
ap.add_argument("--pref", action="append", default=[])
ap.add_argument("--starts", type=int, default=8)
ap.add_argument("--rounds", type=int, default=2)
A = ap.parse_args(); API = int(A.api); PKG = A.pkg
rows = []

def base(): return os.path.dirname(sh(f"pm path {PKG}").split("\n")[0].replace("package:", ""))
def oat():
    out = sh(f"ls -l {base()}/oat/*/ 2>&1")
    return " ".join(f"{m[1]}={int(m[0])//1024}KB" for m in re.findall(r"\s(\d+)\s+\d{4}-\d\d-\d\d \d\d:\d\d\s+(\S+)", out)) or out[:200]
def status():
    if API >= 34: t = sh(f"pm art dump {PKG}")
    else: t = sh(f"dumpsys package dexopt | sed -n '/\\[{PKG}\\]/,/^  \\[/p'")
    return " | ".join(sorted(set(re.findall(r"\[status=[^\]]*\](?: ?\[reason=[^\]]*\])?", t)))) or t[:300]
def setprefs():
    if not A.pref: return
    xml = "<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>\n" + "".join(f'<string name="{k}">{v}</string>\n' for k, v in (p.split("=", 1) for p in A.pref)) + "</map>\n"
    f = tempfile.NamedTemporaryFile("w", delete=False, suffix=".xml"); f.write(xml); f.close()
    d = f"/data/data/{PKG}/shared_prefs"
    adb("push", f.name, "/data/local/tmp/p.xml")
    uid = sh(f"stat -c %u /data/data/{PKG}")
    print(sh(f"mkdir -p {d}; cp /data/local/tmp/p.xml {d}/{A.prefs}.xml; chown -R {uid}:{uid} {d}; chmod 771 {d}; chmod 660 {d}/{A.prefs}.xml; restorecon -R /data/data/{PKG}"))
def install(*a):
    t = time.time(); r = adb("install", *a); d = time.time() - t
    print(f"  install {' '.join(os.path.basename(x) for x in a)}: {r.splitlines()[-1] if r else '?'} in {d:.1f} s"); return d
def start(clean):
    sh(f"am force-stop {PKG}"); time.sleep(0.7)
    if clean: sh("sync; echo 3 > /proc/sys/vm/drop_caches")
    sh("logcat -c"); time.sleep(0.3)
    r = sh(f"am start -W -n {PKG}/{A.activity}")
    m = re.search(r"TotalTime: (\d+)", r); tot = int(m[1]) if m else None
    time.sleep(6)
    pid = sh(f"pidof {PKG}").split(" ")[0]
    cpu = pss = None
    if pid:
        f = sh(f"cat /proc/{pid}/stat").rsplit(")", 1)[-1].split()
        cpu = (int(f[11]) + int(f[12])) * 10
        m = re.search(r"TOTAL(?: PSS:)?\s+(\d+)", sh(f"dumpsys meminfo {PKG}")); pss = int(m[1]) // 1024 if m else None
    disp = [int(x.group(2) or 0) * 1000 + int(x.group(3)) for x in re.finditer(r"Displayed (\S+): \+(?:(\d+)s)?(\d+)ms", sh("logcat -d -v brief -s ActivityTaskManager ActivityManager"))]
    return tot, max(disp) if disp else None, cpu, pss
def med(v): v = [x for x in v if x is not None]; return f"{st.median(v):.0f} ({min(v)}-{max(v)})" if v else "-"
def measure(name):
    w, c = [], []
    for i in range(A.starts): (c if i % 2 else w).append(start(i % 2 == 1))
    al = w + c
    rows.append((name, status(), oat(), med([x[1] for x in w]), med([x[1] for x in c]), med([x[2] for x in al]), med([x[3] for x in al]), len(al)))
    print("  ", rows[-1])
def waitlog(pat, secs):
    t = time.time()
    while time.time() - t < secs:
        m = re.findall(pat, sh("logcat -d -v brief -s SpeedUp TikLive"))
        if m: return m
        time.sleep(1)
    return []

print("device:", sh("getprop ro.build.version.release"), "api", sh("getprop ro.build.version.sdk"), sh("getprop ro.product.cpu.abi"), "low_ram", sh("getprop ro.config.low_ram"), "install filter", sh("getprop pm.dexopt.install"), "art", sh("getprop pm.dexopt.bg-dexopt"))
sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; svc wifi disable; svc data disable; settings put global package_verifier_enable 0")
print("== 1. the released version, as it is installed today")
adb("uninstall", PKG); install(A.old); setprefs(); print("  state:", status(), "|", oat())
measure("old, just installed")
print("== 2. the new version over it, installed by hand (as from a browser)")
sh("logcat -c"); sh(f"am force-stop {PKG}"); t0 = time.time(); install("-r", A.new)
if API <= 33:
    print("  SpeedUp says:", waitlog(r"SpeedUp.*", 60), f"{time.time()-t0:.1f} s after the install began")
    time.sleep(4); print("  process after it:", repr(sh(f"pidof {PKG}")))
    print(sh("logcat -d -v time | grep -iE 'SpeedUp|dex2oat|avc: .*tiklive|PackageDexOptimizer|profman' | tail -25"))
else:
    print(sh("logcat -d -v time | grep -iE 'artd|ArtService|dex2oat|DexOpt' | tail -25"))
print("  state:", status(), "|", oat())
measure("new, just installed")
if API <= 33:
    print("== 3. as an update through the app's own updater (APK + profile in one session)")
    adb("push", A.new, "/data/local/tmp/n.apk"); adb("push", A.dm, "/data/local/tmp/n.dm")
    sh(f"cmd package compile --reset {PKG}"); print("  after reset:", status(), oat())
    sh("logcat -c"); sid = re.search(r"\[(\d+)\]", sh("pm install-create -r"))[1]
    print(" ", sh(f"pm install-write {sid} TikLive.apk /data/local/tmp/n.apk"), sh(f"pm install-write {sid} TikLive.dm /data/local/tmp/n.dm"))
    t = time.time(); print("  commit:", sh(f"pm install-commit {sid}"), f"{time.time()-t:.1f} s"); print("  state:", status(), "|", oat())
    print("  SpeedUp says:", waitlog(r"SpeedUp.*", 20))
    print("== 4. first install ever, then the first start")
    adb("uninstall", PKG); install(A.new); setprefs(); print("  state:", status(), "|", oat()); sh("logcat -c"); print(sh(f"am start -W -n {PKG}/{A.activity}"))
    print("  SpeedUp says:", waitlog(r"SpeedUp.*", 60)); print(waitlog(r".*speed: .*", 20)); print("  state:", status(), "|", oat())
else:
    print("== 3. an app asking Android to compile it (what SpeedUp does on Android 10)")
    uid = sh(f"stat -c %u /data/data/{PKG}"); print("  ", sh(f"su {uid} /system/bin/cmd package compile -m speed -f {PKG} 2>&1 | tail -3"))
print("== 5. the same new version, other compile states, twice round")
for r in range(A.rounds):
    for f in (["verify", "speed", "speed-profile"] if r % 2 == 0 else ["speed-profile", "speed", "verify"]):
        if f == "speed-profile" and API <= 33:
            sh(f"cmd package compile --reset {PKG}")
            uid = sh(f"stat -c %u /data/data/{PKG}"); p = f"/data/misc/profiles/cur/0/{PKG}/primary.prof"
            sh(f"cd /data/local/tmp && rm -rf pp && mkdir pp && cd pp && unzip -o ../n.dm >/dev/null && cp primary.prof {p}; chown {uid}:{uid} {p}")
        t = time.time(); o = sh(f"cmd package compile -m {f} -f {PKG} 2>&1 | tail -1"); print(f"  compile {f}: {o} {time.time()-t:.1f} s")
        measure(f"round {r+1}: {f}")
print("\n| state | Android says | files | start to screen, warm ms | start to screen, cold cache ms | CPU in 6 s ms | memory MB | n |\n|" + " - |" * 8)
for r in rows: print("| " + " | ".join(str(x) for x in r) + " |")
