#!/usr/bin/env python3
"""Lab: installs the new version alone and reads what the app itself says about its speed."""
import os, re, subprocess, sys, time
API, PKG, ACT, NEW = int(sys.argv[1]), *sys.argv[2:5]; IME = os.environ.get("IME", "")
def sh(c, t=180):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
sh("settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; svc wifi disable; svc data disable")
print(subprocess.run(["adb", "install", *(["--no-incremental"] if API >= 30 else []), "-g", NEW], capture_output=True, text=True).stdout.strip()); sh(f"am start -W -n {PKG}/{ACT}"); time.sleep(20)
def texts():
    sh("uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1"); return re.findall(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', sh("cat /data/local/tmp/u.xml"))
if PKG == "com.tj.portfolio":     # what the app itself says about its speed: Settings > App speed
    sh(f"am force-stop {PKG}; am start -W -n {PKG}/{ACT}"); time.sleep(4); W_, H_ = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    b = [t for t in texts() if "Settings" in (t[0], t[1])]
    if b: t = b[-1]; sh(f"input tap {(int(t[2])+int(t[4]))//2} {(int(t[3])+int(t[5]))//2}")
    else: print("  no Settings button:", [t[0] or t[1] for t in texts()][:40])
    time.sleep(2); said = None
    for _ in range(40):
        l = [t[0] for t in texts() if t[0]]
        if "App speed" in l and l.index("App speed") + 1 < len(l): said = l[l.index("App speed") + 1]; break
        if _ in (0, 20, 39): print("   ", _, l[:12])
        sh(f"input swipe {W_-20} {H_*3//4} {W_-20} {H_//3} 250; sleep 0.5")
    print("== Settings > App speed says:", said)
if IME:
    sh(f"am start -W -n {PKG}/.DiagnosticsActivity"); time.sleep(2); print("== Diagnostics says:", [t[0] for t in texts() if "speed" in t[0]][:2] or re.findall(r"speed: [^&\n]*", sh("cat /data/local/tmp/u.xml"))[:1])
print("== crashes:", sh("logcat -b crash -d -v brief")[:2000] or "none")
