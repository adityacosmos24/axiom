"""Replay live_data.py sessions on a connected (virtual) phone and score the live timer and turn calls: live_phone.py DIR SPEED CASE..."""
import json, re, subprocess, sys
import numpy as np
from evaluate_core import BIN

ADB = "/opt/homebrew/share/android-commandlinetools/platform-tools/adb"
D, SPEED, CASES = sys.argv[1], sys.argv[2], sys.argv[3:]
LAP = re.compile(r"RESULT Lap\(number=(\d+), start=[\d.]+, time=([\d.]+), sectors=\[([^\]]*)\], good=(\w+), gps=\[([^\]]*)\], exact=(\w+)\)")


def adb(*a): return subprocess.run([ADB, *a], capture_output=True, text=True).stdout


def replay(case):
    for ext in ("trk", "json"):
        adb("push", f"{D}/{case}.{ext}", f"/data/local/tmp/live.{ext}"); adb("shell", "run-as", "app.axiom", "cp", f"/data/local/tmp/live.{ext}", f"files/live.{ext}")
    adb("logcat", "-c")
    # test name quoted: the phone's shell reads # as a comment
    out = adb("shell", f"am instrument -w -e class 'app.tracklap.PhoneTest#liveLapsAreRefinedByTheEngine' -e rec live.trk -e map live.json -e speed {SPEED} "
                       "app.axiom.test/androidx.test.runner.AndroidJUnitRunner")
    log = adb("logcat", "-d", "-s", "LiveTimer"); used = re.findall(r"used (\w+)(?: shift [^i]*)? in (\d+) ms", log)
    laps = [(float(m[1]), [float(x) for x in m[2].split(",")], m[3] == "true", [float(x) for x in m[4].split(",")], m[5] == "true") for m in LAP.findall(log)]
    return laps, used, "OK (1 test)" in out, log


def calls(case, log):
    """How long before each corner the words ended, by the engine's after-session solution. Target 1.6 s."""
    off = re.search(r"REPLAY engine offset ([\d.eE+-]+)", log)
    said = [(int(n), float(t), text) for n, t, text in re.findall(r"call (\d+) at ([\d.]+)(?: s=\S+ rate=\S+)?(?: solved=\S+ eta=\S+)?: (.+)", log)]
    if not off or not said: return None
    j = json.loads(subprocess.run([BIN, f"{D}/{case}.trk", f"{D}/{case}.json"], capture_output=True, text=True, check=True).stdout)
    t, d = np.array(j["trace"]["t"]), np.maximum.accumulate(j["trace"]["distance"]); starts = {c["number"]: c["start"] for c in j["corners"]}
    xy = np.array(json.load(open(f"{D}/{case}.json"))["centre"]); length = np.sum(np.hypot(*(np.roll(xy, -1, 0) - xy).T))
    ready = []
    for n, tp, text in said:
        te = tp - float(off[1]); dn = np.interp(te, t, d); k = np.ceil((dn - starts[n]) / length); reach = np.interp(k * length + starts[n], d, t)
        ready.append(reach - te - (0.35 * len(text.replace(",", "").split()) + 0.2))
    chained = {c["number"] % len(starts) + 1 for c in j["corners"] if ", into " in c["call"]}
    want = sum(1 for c in j["calls"] if c["corner"] not in chained)   # the engine's own after-session calls, for the same drive
    return len(said), want, np.array(ready)


for case in CASES:
    truth = np.loadtxt(f"{D}/{case}.txt", ndmin=2); laps, used, ok, log = replay(case); eng, gps, sec = [], [], []
    for time, sectors, good, gsec, exact in laps:
        i = np.argmin(np.abs(truth[:, 0] - time)); t = truth[i]
        if abs(t[0] - time) > 1 or not good: continue
        eng.append(1000 * abs(time - t[0])); gps.append(1000 * abs(sum(gsec) - t[0])); sec += [1000 * abs(a - b) for a, b in zip(sectors, t[1:])]
    ms = [int(m) for _, m in used]; c = calls(case, log)
    turn = f"  calls {c[0]}/{c[1]} ready s mean {c[2].mean():.2f} sd {c[2].std():.2f} min {c[2].min():.2f} max {c[2].max():.2f}" if c else "  calls none"
    print(f"{case:22s} test {'ok' if ok else 'FAILED'}  laps {len(eng)}/{len(truth)}  spoken lap ms mean {np.mean(eng):6.1f} max {np.max(eng):6.1f}  GPS-only ms mean {np.mean(gps):6.1f}  "
          f"sector ms {np.mean(sec):5.1f}  refined {sum(u == 'true' for u, _ in used)}/{len(used)}  engine ms max {max(ms) if ms else 0}" + turn, flush=True)
