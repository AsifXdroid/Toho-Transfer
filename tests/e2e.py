#!/usr/bin/env python3
"""Independent e2e check of the helper against SPEC.md.
Usage: e2e.py <helper-binary> [tcp_port] [udp_port]
Starts helper with temp root/data, exercises discovery, pairing, auth,
chunked resumable upload, dedupe, conflict rename, list, range download,
trash/restore, manifest. Prints PASS/FAIL per check; exit 1 on any FAIL.
"""
import hashlib, json, os, socket, ssl, subprocess, sys, tempfile, time
import urllib.request, urllib.error

BIN = os.path.abspath(sys.argv[1])
TCP = int(sys.argv[2]) if len(sys.argv) > 2 else 47821
UDP = int(sys.argv[3]) if len(sys.argv) > 3 else 47822
BASE = f"https://127.0.0.1:{TCP}"
CTX = ssl._create_unverified_context()
results = []

def check(name, cond, extra=""):
    results.append((name, bool(cond)))
    print(f"{'PASS' if cond else 'FAIL'}  {name}  {extra}")

def req(method, path, token=None, body=None, headers=None, raw=False):
    data = None
    h = dict(headers or {})
    if body is not None:
        if isinstance(body, (bytes, bytearray)):
            data = bytes(body)
        else:
            data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    if token: h["Authorization"] = f"Bearer {token}"
    r = urllib.request.Request(BASE + path, data=data, headers=h, method=method)
    try:
        with urllib.request.urlopen(r, context=CTX, timeout=10) as resp:
            b = resp.read()
            return resp.status, (b if raw else json.loads(b or b"{}")), resp.headers
    except urllib.error.HTTPError as e:
        b = e.read()
        try: parsed = b if raw else json.loads(b or b"{}")
        except Exception: parsed = b
        return e.code, parsed, e.headers

tmp = tempfile.mkdtemp(prefix="pt-e2e-")
root, data = os.path.join(tmp, "root"), os.path.join(tmp, "data")
os.makedirs(root); os.makedirs(data)
proc = subprocess.Popen([BIN, "-root", root, "-data", data,
                         "-port", str(TCP), "-udp-port", str(UDP), "-quiet", "-local-port", "47899"],
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
try:
    # wait for server
    ok = False
    for _ in range(50):
        try:
            s, info, _ = req("GET", "/v1/info")
            if s == 200: ok = True; break
        except Exception: time.sleep(0.2)
    check("helper starts, /v1/info", ok, json.dumps(info)[:200] if ok else "")
    check("capabilities advertised", ok and bool(info.get("capabilities")))

    # discovery UDP
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    sock.settimeout(3)
    disc = None
    try:
        sock.sendto(b"PTDISCOVER1", ("127.0.0.1", UDP))
        msg, _ = sock.recvfrom(4096)
        disc = json.loads(msg)
    except Exception as e:
        print("discovery error:", e)
    check("UDP discovery reply", disc and disc.get("port") == TCP and disc.get("tlsFingerprint"),
          json.dumps(disc)[:200] if disc else "")

    # auth required
    s, _, _ = req("GET", "/v1/status")
    check("unauthenticated status rejected (401)", s == 401, f"got {s}")

    # pairing code from data dir
    code = None
    for name in os.listdir(data):
        if "pairing" in name.lower():
            code = open(os.path.join(data, name)).read().strip().split()[-1]
    check("pairing code file present", bool(code), f"files={os.listdir(data)}")
    s, pair, _ = req("POST", "/v1/pair", body={"code": code, "deviceName": "e2e-phone"})
    token = pair.get("token") if isinstance(pair, dict) else None
    check("pairing succeeds", s == 200 and token, f"{s} {str(pair)[:150]}")
    s2, _, _ = req("POST", "/v1/pair", body={"code": code, "deviceName": "second"})
    check("pairing code disabled after first use", s2 in (400, 401, 403, 410), f"got {s2}")

    s, status, _ = req("GET", "/v1/status", token)
    check("status with free space", s == 200 and status.get("freeBytes", 0) > 0, str(status)[:200])

    # chunked upload with resume: 5 MiB file, upload chunk 0+2, re-init, finish
    payload = os.urandom(5 * 1024 * 1024 + 12345)
    sha = hashlib.sha256(payload).hexdigest()
    CH = 2 * 1024 * 1024
    init = {"name": "video1.mp4", "path": "", "size": len(payload),
            "sha256": sha, "modifiedUnix": 1700000000}
    s, up, _ = req("POST", "/v1/uploads", token, init)
    uid, csize = up.get("uploadId"), up.get("chunkSize", CH)
    check("upload init", s in (200, 201) and uid, f"{s} {str(up)[:200]}")
    offsets = list(range(0, len(payload), csize))
    def put_chunk(off):
        chunk = payload[off:off + csize]
        return req("PUT", f"/v1/uploads/{uid}/chunks/{off}", token, chunk,
                   {"X-Chunk-Sha256": hashlib.sha256(chunk).hexdigest(),
                    "Content-Type": "application/octet-stream"})
    for off in offsets[::2]:  # every other chunk first
        s, r, _ = put_chunk(off)
        assert s in (200, 201, 204), (off, s, r)
    s, up2, _ = req("POST", "/v1/uploads", token, init)  # resume re-init
    received = up2.get("receivedOffsets", [])
    check("resume reports received chunks", set(offsets[::2]).issubset(set(received)),
          f"received={received}")
    uid = up2.get("uploadId", uid)
    for off in offsets:
        if off not in received:
            s, r, _ = put_chunk(off); assert s in (200, 201, 204), (off, s, r)
    s, done, _ = req("POST", f"/v1/uploads/{uid}/complete", token, {})
    final = os.path.join(root, "video1.mp4")
    check("upload complete + file on disk identical",
          s == 200 and os.path.exists(final) and
          hashlib.sha256(open(final, "rb").read()).hexdigest() == sha,
          f"{s} {str(done)[:200]}")
    check("mtime preserved", os.path.exists(final) and abs(os.path.getmtime(final) - 1700000000) < 2)

    # duplicate detection: same content, same name
    s, up3, _ = req("POST", "/v1/uploads", token, init)
    check("duplicate detected, no re-upload needed",
          up3.get("duplicate") is True or up3.get("existingPath"), str(up3)[:200])

    # conflict: same name, different content -> rename, never overwrite
    payload2 = b"different-content" * 1000
    init2 = {"name": "video1.mp4", "path": "", "size": len(payload2),
             "sha256": hashlib.sha256(payload2).hexdigest(), "modifiedUnix": 1700000100}
    s, up4, _ = req("POST", "/v1/uploads", token, init2)
    uid4, cs4 = up4.get("uploadId"), up4.get("chunkSize", CH)
    for off in range(0, len(payload2), cs4):
        chunk = payload2[off:off + cs4]
        req("PUT", f"/v1/uploads/{uid4}/chunks/{off}", token, chunk,
            {"X-Chunk-Sha256": hashlib.sha256(chunk).hexdigest()})
    s, done2, _ = req("POST", f"/v1/uploads/{uid4}/complete", token, {})
    names = sorted(os.listdir(root))
    check("conflict renamed, original untouched",
          "video1 (1).mp4" in names and
          hashlib.sha256(open(final, "rb").read()).hexdigest() == sha,
          f"names={names} resp={str(done2)[:150]}")

    # list + search + manifest
    s, lst, _ = req("GET", "/v1/files?path=&sort=name", token)
    entries = lst.get("entries", lst.get("files", [])) if isinstance(lst, dict) else []
    check("list files", s == 200 and len(entries) >= 2, str(lst)[:250])
    s, man, _ = req("GET", "/v1/manifest?hash=1", token)
    check("manifest with hashes", s == 200 and sha in json.dumps(man), str(man)[:250])

    # range download
    s, part, hdrs = req("GET", "/v1/download?path=video1.mp4", token,
                        headers={"Range": "bytes=100-199"}, raw=True)
    check("range download", s == 206 and part == payload[100:200], f"s={s} len={len(part) if isinstance(part,bytes) else part}")

    # path traversal
    s, _, _ = req("GET", "/v1/download?path=../secret", token, raw=True)
    check("path traversal rejected", s in (400, 403, 404), f"got {s}")

    # delete -> trash -> restore
    s, r, _ = req("POST", "/v1/ops", token, {"op": "delete", "path": "video1 (1).mp4"})
    gone = not os.path.exists(os.path.join(root, "video1 (1).mp4"))
    s2, trash, _ = req("GET", "/v1/trash", token)
    check("delete goes to trash", s == 200 and gone and "video1 (1).mp4" in json.dumps(trash),
          f"{s} trash={str(trash)[:200]}")
    # restore using whatever id/path trash listing gives
    titems = trash.get("entries", trash.get("items", [])) if isinstance(trash, dict) else []
    tid = None
    for it in titems:
        if isinstance(it, dict) and "video1 (1)" in json.dumps(it):
            tid = it.get("id") or it.get("path") or it.get("name")
    s, r, _ = req("POST", "/v1/trash/restore", token, {"id": tid, "path": tid})
    check("trash restore", s == 200 and os.path.exists(os.path.join(root, "video1 (1).mp4")),
          f"s={s} id={tid} resp={str(r)[:150]}")

    s, upd, _ = req("GET", "/v1/update/status", token)
    check("self-update disabled/unconfigured", s == 200 and upd.get("enabled") is False, str(upd)[:150])
    # disconnect/unpair: laptop forgets phone, fresh code, re-pair works
    s, r, _ = req("POST", "/v1/unpair", token, {})
    check("unpair accepted", s == 200 and r.get("unpaired") == 1, f"{s} {r}")
    s, _, _ = req("GET", "/v1/status", token)
    check("old token rejected after disconnect", s == 401, f"got {s}")
    newcode = open(os.path.join(data, "pairing-code.txt")).read().strip()
    s, r, _ = req("POST", "/v1/pair", None, {"code": newcode, "deviceName": "E2EPhone2"})
    check("re-pair with fresh code after disconnect", s == 200 and bool(r.get("token")), f"{s}")
    if s == 200:
        s2, _, _ = req("GET", "/v1/status", r["token"])
        check("re-paired token works, no code needed", s2 == 200, f"got {s2}")

finally:
    proc.terminate()
    try: out, _ = proc.communicate(timeout=5)
    except Exception: proc.kill(); out = ""
    print("---- helper output (tail) ----"); print("\n".join(out.splitlines()[-15:]))
    print(f"temp dir kept for inspection: {tmp}")

fails = [n for n, ok in results if not ok]
print(f"\n{len(results) - len(fails)}/{len(results)} checks passed" +
      (f"; FAILURES: {fails}" if fails else ""))
sys.exit(1 if fails else 0)
