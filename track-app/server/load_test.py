"""Race-room load test: RIDERS riders in SESSIONS sessions post live timing every second while WATCHERS screens
poll the live board, for SECONDS. Prints latency percentiles and errors. Usage: load_test.py [URL] (default localhost:8090)."""
import json, statistics, sys, threading, time, urllib.request

URL = sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8090"
RIDERS, SESSIONS, WATCHERS, SECONDS = 60, 6, 12, 30
lat, errors, lock = {"live": [], "board": []}, [], threading.Lock()

def call(method, path, body=None, token=None):
    req = urllib.request.Request(URL + path, method=method, data=json.dumps(body).encode() if body is not None else None, headers={"content-type": "application/json", **({"authorization": f"Bearer {token}"} if token else {})})
    with urllib.request.urlopen(req, timeout=10) as r: return json.loads(r.read() or b"{}")

def account(i, role):
    email = f"load-{role}-{i}@axiom.test"
    try: return call("POST", "/api/auth/register", {"email": email, "password": "load-test-pass", "name": f"Load {i}", "role": role})["token"]
    except Exception: return call("POST", "/api/auth/login", {"email": email, "password": "load-test-pass"})["token"]

owner = account(0, "owner"); track = call("GET", "/api/tracks", token=owner)[0]["id"]
sessions = [call("POST", "/api/sessions", {"trackId": track, "title": f"Load heat {s}"}, owner) for s in range(SESSIONS)]
riders = []
for i in range(RIDERS):
    t = account(i, "rider"); s = sessions[i % SESSIONS]; call("POST", "/api/sessions/join", {"code": s["code"]}, t); riders.append((t, s["id"]))
for s in sessions: call("POST", f"/api/sessions/{s['id']}/start", token=owner)

stop = time.time() + SECONDS
def timed(kind, f):
    a = time.perf_counter()
    try: f()
    except Exception as e:
        with lock: errors.append(f"{kind}: {e}")
        return
    with lock: lat[kind].append((time.perf_counter() - a) * 1000)
def rider(t, sid, k):
    lap = 0
    while time.time() < stop:
        lap += 1; timed("live", lambda: call("POST", f"/api/sessions/{sid}/live", {"lap": lap // 50 + 1, "speed": 18.2, "best": 47.3, "last": 48.1, "laps": [48.1]}, t)); time.sleep(1)
def watcher(sid):
    while time.time() < stop: timed("board", lambda: call("GET", f"/api/sessions/{sid}", token=owner)); time.sleep(1)
threads = [threading.Thread(target=rider, args=(t, s, k)) for k, (t, s) in enumerate(riders)] + [threading.Thread(target=watcher, args=(sessions[w % SESSIONS]["id"],)) for w in range(WATCHERS)]
[t.start() for t in threads]; [t.join() for t in threads]
for s in sessions: call("POST", f"/api/sessions/{s['id']}/end", token=owner)

for k, v in lat.items():
    v.sort(); print(f"{k:6s} requests {len(v):5d}  median {statistics.median(v):6.1f} ms  p95 {v[int(len(v) * .95)]:6.1f} ms  max {v[-1]:6.1f} ms")
print(f"errors {len(errors)}" + (f": {errors[:3]}" if errors else ""))
