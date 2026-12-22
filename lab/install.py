#!/usr/bin/env python3
"""Lab: what really happens when the new version is installed over the released one, and at a first install."""
import os, re, subprocess, sys, time
API, PKG, ACT, OLD, NEW = int(sys.argv[1]), *sys.argv[2:6]; PREFS = os.environ.get("PREFS", ""); IME = os.environ.get("IME", "")
def sh(c, t=180):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
def adb(*a):
    if a[0] == "install" and API >= 30: a = (a[0], "--no-incremental", *a[1:])   # an incremental install is never compiled; the app's own updater and the file manager do not use one
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=300); return (r.stdout + r.stderr).strip()
def base(): return os.path.dirname(sh(f"pm path {PKG}").split("\n")[0].replace("package:", ""))
def state():
    out = sh(f"ls -l {base()}/oat/*/ 2>&1"); f = {m[1].replace("base.", ""): int(m[0]) // 1024 for m in re.findall(r"\s(\d+)\s+\d{4}-\d\d-\d\d \d\d:\d\d\s+(\S+)", out)}
    t = sh(f"pm art dump {PKG}") if API >= 34 else sh(f"dumpsys package dexopt | sed -n '/\\[{PKG}\\]/,/^  \\[/p'")
    return " ".join(sorted(set(re.findall(r"\[status=[^\]]*\](?: ?\[reason=[^\]]*\])?", t)))) + " KB " + str(f)
def prefs():
    if not PREFS: return
    name, kv = PREFS.split(":", 1); x = "".join((f'<boolean name="{k}" value="{v}" />' if v in ("true", "false") else f'<string name="{k}">{v}</string>') for k, v in (p.split("=") for p in kv.split(",")))
    open("/tmp/p.xml", "w").write(f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>{x}</map>\n"); adb("push", "/tmp/p.xml", "/data/local/tmp/p.xml"); d = f"/data/data/{PKG}/shared_prefs"; u = sh(f"stat -c %u /data/data/{PKG}")
    sh(f"am force-stop {PKG}; mkdir -p {d}; cp /data/local/tmp/p.xml {d}/{name}.xml; chown -R {u}:{u} {d}; chmod 771 {d}; chmod 660 {d}/{name}.xml; restorecon -R /data/data/{PKG}")
def ime(): 
    if IME: print("  ime:", sh(f"ime enable {IME}; ime set {IME}; settings get secure default_input_method").replace("\n", " | "))
def services(): return sorted(set(re.findall(r"ServiceRecord\{\S+ u0 (\S+?)\}", sh(f"dumpsys activity services {PKG}"))))
def shown(): return "mInputShown=true" in sh("dumpsys input_method | grep -m1 mInputShown=")
def edit(): sh("am start -W -n lab.edit/.Main"); time.sleep(3); return shown()
def watch(sec, t0, until=None):
    last = None; seen = 0; end = None
    while time.time() - t0 < sec:
        p = sh(f"pidof {PKG}"); l = [x for x in sh("logcat -d -v brief -s SpeedUp").split("\n") if "SpeedUp" in x]
        if p != last: print(f"    {time.time()-t0:5.1f} s process {p or 'none'}"); last = p
        for x in l[seen:]: print(f"    {time.time()-t0:5.1f} s {x[:330]}"); end = end or (time.time() if re.search("compiled", x) else None)
        seen = len(l)
        if until and end and time.time() - end > until: break
        time.sleep(0.5)
print("api", API, sh("getprop ro.product.cpu.abi"), "enforce", sh("getenforce"), "| old", os.path.getsize(OLD), "new", os.path.getsize(NEW), "bytes")
sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; settings put secure show_ime_with_hard_keyboard 1; svc wifi disable; svc data disable; settings put system screen_off_timeout 1800000; logcat -b crash -c; logcat -G 8M")
if IME: print("  edit app:", adb("install", "lab-edit.apk").splitlines()[-1])
print("== the released version"); t = time.time(); print("  ", adb("install", "-g", OLD).splitlines()[-1], f"{time.time()-t:.1f} s"); prefs(); time.sleep(3); ime()
print("  ", sh(f"am start -W -n {PKG}/{ACT} | grep -E 'Total|State'")); time.sleep(5); sh("input keyevent HOME"); time.sleep(2); print("  state:", state(), "| services:", services())
if IME: print("  keyboard shows:", edit()); sh("input keyevent HOME"); time.sleep(2)
print("== the new version over it, by hand, nobody touches the device"); sh("logcat -c"); t0 = time.time(); print("  ", adb("install", "-r", "-g", NEW).splitlines()[-1], f"{time.time()-t0:.1f} s"); print("  state at the end of the install:", state())
watch(60 if API <= 33 else 12, t0, 12); print("  state:", state(), "| services:", services(), "| process", sh(f"pidof {PKG}"))
if IME: print("  still the keyboard:", sh("settings get secure default_input_method"), "| shows in another app:", edit()); print("  process now", sh(f"pidof {PKG}")); sh("input swipe 200 900 500 900 250"); time.sleep(1)
print("  open it:", sh(f"am start -W -n {PKG}/{ACT} | grep -E 'Total|State'").replace("\n", " ")); time.sleep(4); print("  running:", bool(sh(f"pidof {PKG}")))
sh("screencap -p /data/local/tmp/s.png"); os.makedirs("shots", exist_ok=True); adb("pull", "/data/local/tmp/s.png", f"shots/{PKG}-{API}.png"); sh("input keyevent HOME")
if API <= 33:
    print("== the same update while the app is opened at once"); adb("uninstall", PKG); adb("install", "-g", OLD); prefs(); time.sleep(3); ime(); sh(f"am start -W -n {PKG}/{ACT}"); time.sleep(3); sh("input keyevent HOME; logcat -c"); t0 = time.time(); print("  ", adb("install", "-r", "-g", NEW).splitlines()[-1]); sh(f"am start -W -n {PKG}/{ACT}")
    p0 = sh(f"pidof {PKG}"); watch(40, t0, 10); p1 = sh(f"pidof {PKG}"); print("  the open app kept its process:", p0 == p1, p0, p1, "| services:", services()); print("  state:", state())
    if not IME and os.environ.get("LEFT"): print("  after it was left with Home:"); sh("input keyevent HOME"); t0 = time.time(); watch(80, t0); print("  next start:", sh(f"am start -W -n {PKG}/{ACT} | grep -E 'Total|State'").replace("\n", " "))
    if IME: print("  after it is closed:"); sh("input keyevent HOME"); t0 = time.time(); watch(30, t0); print("  keyboard shows:", edit())
print("== a first install, then the first start"); adb("uninstall", PKG); print("  ", adb("install", "-g", NEW).splitlines()[-1], "state:", state()); sh("logcat -c"); t0 = time.time(); print("  ", sh(f"am start -W -n {PKG}/{ACT} | grep -E 'Total|State'").replace("\n", " ")); watch(45 if API <= 33 else 8, t0, 8); print("  state:", state())
def texts():
    sh("uiautomator dump /data/local/tmp/u.xml >/dev/null 2>&1"); return re.findall(r'text="([^"]*)"[^>]*?content-desc="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', sh("cat /data/local/tmp/u.xml"))
if PKG == "com.tj.portfolio":     # what the app itself says about its speed: Settings > App speed
    sh(f"am force-stop {PKG}; am start -W -n {PKG}/{ACT}"); time.sleep(4); W_, H_ = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    for t in texts():
        if "ettings" in t[0] + t[1]: sh(f"input tap {(int(t[2])+int(t[4]))//2} {(int(t[3])+int(t[5]))//2}"); break
    else: print("  no Settings button:", [t[0] or t[1] for t in texts()][:40])
    time.sleep(2); said = None
    for _ in range(40):
        l = [t[0] for t in texts() if t[0]]
        if "App speed" in l and l.index("App speed") + 1 < len(l): said = l[l.index("App speed") + 1]; break
        sh(f"input swipe {W_//2} {H_*3//4} {W_//2} {H_//3} 250")
    print("== Settings > App speed says:", said)
if IME:
    sh(f"am start -W -n {PKG}/.DiagnosticsActivity"); time.sleep(2); print("== Diagnostics says:", [t[0] for t in texts() if "speed" in t[0]][:2] or re.findall(r"speed: [^&\n]*", sh("cat /data/local/tmp/u.xml"))[:1])
print("== crashes:", sh("logcat -b crash -d -v brief")[:3000] or "none"); print("== refused by Android:", sh(f"logcat -d -v brief | grep -E 'avc: .*denied' | grep -E 'swoop|tj|vault|ytlite|scorebox|untrusted' | sort | uniq -c | head -12") or "nothing")
