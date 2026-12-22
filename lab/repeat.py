#!/usr/bin/env python3
"""Lab: how long until LinkMeter's process and its services are back after an update by hand: the new version against today's code, taking turns on one device."""
import os, re, subprocess, sys, time, statistics
PKG, ACT, OLD, NEW, BASE, N = "com.tj.linkmeter", ".MainActivity", *sys.argv[1:4], int(sys.argv[4])
sys.argv = ["after.py", "29", PKG, ACT, OLD, NEW]; os.environ["ONLY"] = "none"; os.environ["SECS"] = "70"
src = open(os.path.join(os.path.dirname(__file__), "after.py")).read().split('print("api"')[0]; exec(src)
sh("settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; svc wifi disable; svc data disable; settings put system screen_off_timeout 1800000; logcat -b crash -c; logcat -G 8M")
want = ["FastVpn", "FloatingPhoneService", "HeadsetMicService", "SenderService"]; res = {"new": [], "base": []}
for i in range(N):
    for v in (("new", "base") if i % 2 == 0 else ("base", "new")):
        adb("uninstall", PKG); adb("install", "-g", OLD); prefs(); sh(SETUP.replace("PKG", PKG)); opened(); time.sleep(8); sh("input keyevent HOME"); time.sleep(4)
        r = adb("install", "-r", "-g", NEW if v == "new" else BASE).splitlines()[-1]; t0 = time.time(); p = s = None
        while time.time() - t0 < 60 and not (p and s):
            if not p and pid(): p = time.time() - t0
            l = services()
            if not s and all(any(w in x and "(fg)" in x for x in l) for w in want): s = time.time() - t0
            time.sleep(.3)
        time.sleep(22); l = services(); ok = all(any(w in x and "(fg)" in x for x in l) for w in want)
        res[v].append(s or 99); print(f"  {i+1} {v}: {r}, process after {p or 99:.1f} s, all four services after {s or 99:.1f} s, still there 22 s later: {ok}, {odex()} KB", flush=True)
for v in res: print(f"RESULT {v}: median {statistics.median(res[v]):.1f} s, {sorted(round(x, 1) for x in res[v])}")
print("crashes:", sh("logcat -b crash -d -v brief")[:2000] or "none")
