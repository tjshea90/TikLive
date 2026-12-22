#!/usr/bin/env python3
"""Lab: the Launcher as home app with its lock-screen helper on, updated by hand; then a restart of the device."""
import os, re, subprocess, sys, time
OLD, NEW = sys.argv[1:3]; PKG = "com.tj.launcher"; A11Y = f"{PKG}/{PKG}.TjAccessibilityService"
def sh(c, t=180):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
def adb(*a):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=400); return (r.stdout + r.stderr).strip()
def base(): return os.path.dirname(sh(f"pm path {PKG}").split("\n")[0].replace("package:", ""))
def odex(): return sum(int(x) for x in re.findall(r"\s(\d+)\s+\d{4}-\d\d-\d\d \d\d:\d\d\s+base\.odex", sh(f"ls -l {base()}/oat/*/ 2>/dev/null"))) // 1024
def state(): return " ".join(sorted(set(re.findall(r"\[status=[^\]]*\](?: ?\[reason=[^\]]*\])?", sh(f"dumpsys package dexopt | sed -n '/\\[{PKG}\\]/,/^  \\[/p'")))))
def pid(): return sh(f"pidof {PKG}").split(" ")[0]
def helper(): return "connected" if "TjAccessibilityService" in sh("dumpsys accessibility | sed -n '/Bound services/,/Enabled services/p'") else "NOT connected"
def front(): return (re.search(r"u0 (\S+)", sh("dumpsys activity activities | grep -m1 mResumedActivity")) or [0, "?"])[1]
def maps(): return sh(f"grep -c base.odex /proc/{pid()}/maps")
def pss(): return int((re.search(r"TOTAL\s+(\d+)", sh(f"dumpsys meminfo {PKG}")) or [0, 0])[1]) // 1024
def watch(sec, t0):
    last = {}; seen = 0
    while time.time() - t0 < sec:
        now = dict(process=pid() or "none", helper=helper(), front=front(), odexKB=odex())
        for k, v in now.items():
            if last.get(k) != v: print(f"    {time.time()-t0:5.1f} s {k}: {v}")
        last = now; l = [x for x in sh("logcat -d -v brief -s TjSpeedUp").split("\n") if "TjSpeedUp" in x]
        for x in l[seen:]: print(f"    {time.time()-t0:5.1f} s {x[:330]}")
        seen = len(l); time.sleep(1.5)
def keyguard(): return "KeyguardShowing=true" in sh("dumpsys activity activities | grep -m1 KeyguardShowing | tr -d ' '") or "isKeyguardShowing=true" in sh("dumpsys window | grep -m1 isKeyguardShowing | tr -d ' '") or "true" in sh("dumpsys window policy | grep -m1 -E '^ *showing='")
def unlock():
    sh("input keyevent 224; input keyevent 82"); time.sleep(2); sh("input text 1234; input keyevent 66"); time.sleep(4)
def lock_cycle(n):
    sh("input keyevent 223"); time.sleep(7); a = helper(); off = keyguard(); sh("input keyevent 224"); time.sleep(3); on = keyguard(); shot(f"lock{n}")
    unlock()
    print(f"  lock and unlock {n}: locked with the screen off {off}, lock screen when it comes on {on}, afterwards {keyguard()}; helper {a}/{helper()}, front {front()}, process {pid()}"); shot(f"home{n}")
def shot(n): sh("screencap -p /data/local/tmp/s.png"); os.makedirs("shots", exist_ok=True); adb("pull", "/data/local/tmp/s.png", f"shots/launcher-{n}.png")
def setup():
    for p in ("WRITE_SECURE_SETTINGS", "DUMP", "PACKAGE_USAGE_STATS", "READ_LOGS"): sh(f"pm grant {PKG} android.permission.{p}")
    print("  home:", sh(f"cmd package set-home-activity {PKG}/{PKG}.RouterActivity"), "|", sh(f"settings put secure enabled_accessibility_services {A11Y}; settings put secure accessibility_enabled 1; settings get secure enabled_accessibility_services"))
def crash(): return sh("logcat -b crash -d -v brief")[:2500] or "none"
print("api", sh("getprop ro.build.version.sdk"), "enforce", sh("getenforce"), "| old", os.path.getsize(OLD), "new", os.path.getsize(NEW))
sh("settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; svc wifi disable; svc data disable; settings put system screen_off_timeout 1800000; logcat -b crash -c; logcat -G 8M; locksettings set-disabled false 2>/dev/null; locksettings set-pin 1234")
print("== released version"); print("  ", adb("install", "-g", OLD).splitlines()[-1]); setup(); sh("input keyevent HOME"); time.sleep(14); print("  process", pid(), "helper", helper(), "front", front(), state(), odex(), "KB, PSS", pss(), "MB"); lock_cycle(1)
print("== update by hand"); sh("logcat -c"); t0 = time.time(); print("  ", adb("install", "-r", "-g", NEW).splitlines()[-1], state()); sh("input keyevent HOME"); time.sleep(6); p0 = pid(); lock_cycle(2); watch(70, t0); sh("input keyevent 223"); print("  screen off and locked from here on"); watch(130, t0); print("  still locked:", keyguard()); unlock(); print("  unlocked with the PIN:", not keyguard(), "front", front(), "helper", helper()); watch(150, t0)
print("  the process of the first seconds still runs:", p0 == pid(), p0, pid(), "|", state(), "| PSS", pss(), "MB,", maps(), "odex maps"); lock_cycle(3)
sh(f"am start -n {PKG}/{PKG}.ControlActivity"); time.sleep(6)
for _ in range(14):
    try: sh("uiautomator dump /data/local/tmp/u.xml > /dev/null 2>&1", 40)
    except subprocess.TimeoutExpired: print("  (screen text not read)"); break
    m = re.search(r'Compiled ahead of time[^"]*', sh("cat /data/local/tmp/u.xml"))
    if m: print("  Launcher control says:", m[0][-260:]); break
    sh("input swipe 540 1500 540 300 150"); time.sleep(1)
else: print("  Launcher control: line not found; on the screen:", re.findall(r'text="([^"]{3,60})', sh("cat /data/local/tmp/u.xml"))[:12]); shot("control")
print("  its own note:", sh(f"cat /data/data/{PKG}/shared_prefs/speedup.xml | grep -E 'said|tries'")); sh("input keyevent HOME"); print("  crashes:", crash())
print("== restart of the device"); adb("reboot"); time.sleep(20); adb("wait-for-device")
for _ in range(60):
    if sh("getprop sys.boot_completed") == "1": break
    time.sleep(3)
adb("root"); time.sleep(4); adb("wait-for-device"); t0 = time.time(); sh("svc wifi disable; svc data disable; "); unlock(); sh("input keyevent HOME"); watch(110, t0)
print("  process", pid(), maps(), "odex maps (compiled code in use) |", state(), odex(), "KB | PSS", pss(), "MB | helper", helper()); lock_cycle(4); print("  crashes:", crash())
sh("screencap -p /data/local/tmp/s.png"); os.makedirs("shots", exist_ok=True); adb("pull", "/data/local/tmp/s.png", "shots/launcher-29.png")
