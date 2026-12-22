#!/usr/bin/env python3
"""Lab: what happens in the minutes after an update by hand: the process, its services, the machine code. Prints every change with its time."""
import os, re, subprocess, sys, time
API, PKG, ACT, OLD, NEW = int(sys.argv[1]), *sys.argv[2:6]
PREFS, SETUP, SECS, TAG = os.environ.get("PREFS", ""), os.environ.get("SETUP", ""), int(os.environ.get("SECS", "70")), os.environ.get("TAG", "SpeedUp")
ONLY = os.environ.get("ONLY", "")
def sh(c, t=180):
    r = subprocess.run(["adb", "shell", c], capture_output=True, text=True, timeout=t); return (r.stdout + r.stderr).replace("\r", "").strip()
def adb(*a):
    if a[0] == "install" and API >= 30: a = (a[0], "--no-incremental", *a[1:])
    r = subprocess.run(["adb", *a], capture_output=True, text=True, timeout=400); return (r.stdout + r.stderr).strip()
def base(): return os.path.dirname(sh(f"pm path {PKG}").split("\n")[0].replace("package:", ""))
def odex(): return sum(int(x) for x in re.findall(r"\s(\d+)\s+\d{4}-\d\d-\d\d \d\d:\d\d\s+base\.odex", sh(f"ls -l {base()}/oat/*/ 2>/dev/null"))) // 1024
def state():
    t = sh(f"pm art dump {PKG}") if API >= 34 else sh(f"dumpsys package dexopt | sed -n '/\\[{PKG}\\]/,/^  \\[/p'")
    return " ".join(sorted(set(re.findall(r"\[status=[^\]]*\](?: ?\[reason=[^\]]*\])?", t))))
def pid(): return sh(f"pidof {PKG}").split(" ")[0]
def services():
    t = sh(f"dumpsys activity services {PKG}"); out = []
    for b in re.split(r"\n\s*\* ServiceRecord", t)[1:]:
        n = re.search(r"u0 (\S+?)\}", b); out.append((n[1] if n else "?").split("/")[-1] + ("(fg)" if "isForeground=true" in b else ""))
    return sorted(out)
def mapped(): 
    p = pid(); return (sh(f"grep -c 'base.odex' /proc/{p}/maps") if p else "-") + " odex maps of process " + (p or "none")
def prefs():
    if not PREFS: return
    name, kv = PREFS.split(":", 1); x = "".join((f'<boolean name="{k}" value="{v}" />' if v in ("true", "false") else f'<string name="{k}">{v}</string>') for k, v in (p.split("=") for p in kv.split(",")))
    open("/tmp/p.xml", "w").write(f"<?xml version='1.0' encoding='utf-8' standalone='yes' ?>\n<map>{x}</map>\n"); adb("push", "/tmp/p.xml", "/data/local/tmp/p.xml"); d = f"/data/data/{PKG}/shared_prefs"; u = sh(f"stat -c %u /data/data/{PKG}")
    sh(f"am force-stop {PKG}; mkdir -p {d}; cp /data/local/tmp/p.xml {d}/{name}.xml; chown -R {u}:{u} {d}; chmod 771 {d}; chmod 660 {d}/{name}.xml; restorecon -R /data/data/{PKG}")
def watch(sec, t0):
    last = {}; seen = 0
    while time.time() - t0 < sec:
        now = dict(process=pid() or "none", services=services(), odexKB=odex())
        for k, v in now.items():
            if last.get(k) != v: print(f"    {time.time()-t0:5.1f} s {k}: {v}")
        last = now
        l = [x for x in sh(f"logcat -d -v brief -s {TAG}").split("\n") if TAG in x]
        for x in l[seen:]: print(f"    {time.time()-t0:5.1f} s {x[:330]}")
        seen = len(l); time.sleep(1.2)
def shot(n): sh("screencap -p /data/local/tmp/s.png"); os.makedirs("shots", exist_ok=True); adb("pull", "/data/local/tmp/s.png", f"shots/{PKG}-{API}-{n}.png")
def opened(): return sh(f"am start -W -n {PKG}/{ACT} | grep -E 'Total|State'").replace("\n", " ")
print("api", API, sh("getprop ro.product.cpu.abi"), "enforce", sh("getenforce"), "| old", os.path.getsize(OLD), "new", os.path.getsize(NEW), "bytes")
sh("settings put global window_animation_scale 0; settings put global transition_animation_scale 0; settings put global animator_duration_scale 0; settings put global package_verifier_enable 0; settings put global hide_error_dialogs 1; svc wifi disable; svc data disable; settings put system screen_off_timeout 1800000; logcat -b crash -c; logcat -G 8M")
def fresh_old():
    adb("uninstall", PKG); r = adb("install", "-g", OLD).splitlines()[-1]; prefs()
    if SETUP: print("   setup:", sh(SETUP.replace("PKG", PKG))[:300])
    o = opened(); time.sleep(9); sh("input keyevent HOME"); time.sleep(5); print("  released version:", r, "|", o, "| process", pid(), "| services", services())
if ONLY != "first":
    print("== update by hand, nobody touches the device"); fresh_old(); sh("logcat -c"); t0 = time.time()
    print("  ", adb("install", "-r", "-g", NEW).splitlines()[-1], f"{time.time()-t0:.1f} s, state at the end of the install:", state()); watch(SECS, t0)
    print("  after", SECS, "s:", state(), "|", mapped()); p0 = pid()
    print("  open it:", opened()); time.sleep(6); shot("open"); print("  same process:", p0 == pid(), "| services:", services(), "|", mapped()); sh("input keyevent HOME"); time.sleep(3)
    p0 = pid(); sh(f"kill -9 {p0}"); t0 = time.time(); print("  Android ends the process (kill):"); watch(14, t0); print("  open it:", opened()); time.sleep(4); print("  ", mapped(), "| services:", services()); sh("input keyevent HOME")
    if API <= 33:
        print("== the same update, the app is opened at once"); fresh_old(); sh("logcat -c"); t0 = time.time(); print("  ", adb("install", "-r", "-g", NEW).splitlines()[-1]); print("  open it:", opened()); p0 = pid(); watch(min(SECS, 60), t0)
        print("  the open app kept its process:", p0 == pid(), "|", state(), "| resumed:", sh("dumpsys activity activities | grep -m1 mResumedActivity"))
print("== a first install, then the first start"); adb("uninstall", PKG); print("  ", adb("install", "-g", NEW).splitlines()[-1], state()); sh("logcat -c"); t0 = time.time(); print("  ", opened()); watch(min(SECS, 60), t0); print("  ", state()); shot("first")
print("== crashes:", sh("logcat -b crash -d -v brief")[:3000] or "none"); print("== refused by Android:", sh("logcat -d -v brief | grep -E 'avc: .*denied' | grep -E 'tj|kestrel|untrusted' | cut -c1-220 | sort | uniq -c | head -8") or "nothing")
