#!/usr/bin/env python3
"""Minimal mock of the RomM API, used only to demo RomMSync in the Android emulator.

Implements just the endpoints RomMSync calls, with invented game titles and generated covers.
Run: python3 mock_romm.py 8787   (emulator reaches it at http://10.0.2.2:8787)
"""
import hashlib, json, math, re, struct, sys, time, uuid, zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlparse, parse_qs

TOKEN = "rmm_demo_token"

PLATFORMS = [
    {"id": 1, "slug": "switch", "fs_slug": "switch", "display_name": "Nintendo Switch"},
    {"id": 2, "slug": "3ds", "fs_slug": "3ds", "display_name": "Nintendo 3DS"},
    {"id": 3, "slug": "gba", "fs_slug": "gba", "display_name": "Game Boy Advance"},
    {"id": 4, "slug": "ps2", "fs_slug": "ps2", "display_name": "PlayStation 2"},
    {"id": 5, "slug": "snes", "fs_slug": "snes", "display_name": "Super Nintendo"},
]

# (title, platform_id, file_name, size_bytes, (r,g,b), (r,g,b))
GAMES = [
    ("Star Courier", 1, "Star Courier [0100AAAA00010000].nsp", 24_000_000, (124, 156, 255), (20, 24, 60)),
    ("Lantern Hollow", 1, "Lantern Hollow [0100BBBB00020000].nsp", 18_000_000, (255, 176, 80), (60, 20, 10)),
    ("Tidebreaker", 1, "Tidebreaker [0100CCCC00030000].xci", 30_000_000, (94, 234, 212), (5, 40, 50)),
    ("Pocket Orchard", 2, "Pocket Orchard.3ds", 9_000_000, (134, 239, 172), (10, 50, 20)),
    ("Clockwork Valley", 2, "Clockwork Valley.3ds", 11_000_000, (251, 191, 36), (50, 30, 5)),
    ("Pixel Knights", 3, "Pixel Knights (USA).gba", 4_000_000, (248, 113, 113), (60, 10, 20)),
    ("Neon Drift Advance", 3, "Neon Drift Advance (USA).gba", 6_000_000, (232, 121, 249), (40, 10, 60)),
    ("Moss & Ember", 3, "Moss & Ember (Europe).gba", 3_000_000, (163, 230, 53), (20, 40, 5)),
    ("Skyline Rally", 4, "Skyline Rally (USA) SLUS-21001.iso", 40_000_000, (96, 165, 250), (10, 20, 60)),
    ("Ashen Crown", 4, "Ashen Crown (USA) SLUS-21002.iso", 36_000_000, (203, 213, 225), (30, 30, 40)),
    ("Cartridge Quest", 5, "Cartridge Quest (USA).sfc", 2_000_000, (253, 224, 71), (50, 40, 5)),
    ("Orbit Bakery", 5, "Orbit Bakery (Japan).sfc", 2_500_000, (251, 146, 60), (60, 25, 5)),
]

UPDATED = "2026-12-20T18:30:00+00:00"
DEVICES = {}
SAVES = {}  # id -> dict
UPLOADS = {}
RATE = 6 * 1024 * 1024  # throttle downloads to ~6 MB/s so the transfer queue is visible

def rom_bytes(rom_id, size):
    """Deterministic pseudo-content so md5 is stable."""
    seed = hashlib.sha256(str(rom_id).encode()).digest()
    block = (seed * (65536 // len(seed)))
    reps, rem = divmod(size, len(block))
    return block, reps, rem

def rom_md5(rom_id, size):
    block, reps, rem = rom_bytes(rom_id, size)
    h = hashlib.md5()
    for _ in range(reps):
        h.update(block)
    h.update(block[:rem])
    return h.hexdigest()

def png(w, h, top, bottom, seed):
    rows = []
    for y in range(h):
        t = y / (h - 1)
        row = bytearray([0])
        for x in range(w):
            r, g, b = [int(top[i] * (1 - t) + bottom[i] * t) for i in range(3)]
            # soft circle "emblem"
            dx, dy = x - w / 2, y - h * 0.42
            d = math.hypot(dx, dy)
            if d < w * 0.28:
                k = 0.35 if d > w * 0.24 else 0.18
                r, g, b = [min(255, int(c + (255 - c) * k)) for c in (r, g, b)]
            # diagonal stripes, varied per game
            if ((x + y + seed * 7) // 18) % 9 == 0:
                r, g, b = [min(255, c + 18) for c in (r, g, b)]
            row += bytes((r, g, b))
        rows.append(bytes(row))
    raw = zlib.compress(b"".join(rows), 9)
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + chunk(b"IDAT", raw) + chunk(b"IEND", b"")

COVERS = {}
ROMS = []
for i, (title, pid, fname, size, top, bottom) in enumerate(GAMES, start=1):
    plat = next(p for p in PLATFORMS if p["id"] == pid)
    ROMS.append({
        "id": i, "name": title, "platform_id": pid, "platform_slug": plat["slug"], "platform_fs_slug": plat["fs_slug"],
        "fs_name": fname, "fs_size_bytes": size, "md5_hash": rom_md5(i, size), "sha1_hash": None, "crc_hash": None,
        "path_cover_large": f"/assets/romm/resources/roms/{i}/cover.png", "updated_at": UPDATED,
        "has_multiple_files": False,
        "files": [{"id": 1000 + i, "rom_id": i, "file_name": fname, "file_size_bytes": size, "md5_hash": rom_md5(i, size)}],
    })
    COVERS[i] = png(150, 200, top, bottom, i)

# A server-side save that differs from whatever the device has -> demonstrates the conflict flow.
SERVER_SAVE_BYTES = b"SERVER-SAVE-" + b"\x42" * 8180
SAVES[501] = {
    "id": 501, "rom_id": 6, "file_name": "Pixel Knights (USA).srm", "slot": "default", "emulator": "retroarch-mgba",
    "content_hash": hashlib.md5(SERVER_SAVE_BYTES).hexdigest(), "file_size_bytes": len(SERVER_SAVE_BYTES),
    "updated_at": "2026-12-24T21:05:00+00:00", "device": {"name": "Living-room HTPC"}, "_bytes": SERVER_SAVE_BYTES,
}

def public_save(s):
    return {k: v for k, v in s.items() if not k.startswith("_")}

class H(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        sys.stderr.write("[mock] %s %s\n" % (self.command, self.path))

    def send_json(self, obj, code=200):
        body = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)

    def body(self):
        n = int(self.headers.get("Content-Length") or 0)
        return self.rfile.read(n) if n else b""

    def authed(self):
        if self.headers.get("Authorization") != f"Bearer {TOKEN}":
            self.send_json({"detail": "Unauthorized"}, 401)
            return False
        return True

    def do_GET(self):
        u = urlparse(self.path); q = parse_qs(u.query); p = u.path
        if p == "/api/heartbeat":
            return self.send_json({"SYSTEM": {"VERSION": "4.9.2", "SHOW_SETUP_WIZARD": False}, "SAVE_SYNC": {}})
        m = re.match(r"/assets/romm/resources/roms/(\d+)/cover.png", p)
        if m:
            data = COVERS.get(int(m.group(1)))
            if not data:
                return self.send_json({}, 404)
            self.send_response(200); self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data); return
        if not self.authed():
            return
        if p == "/api/users/me":
            return self.send_json({"id": 1, "username": "demo"})
        if p == "/api/platforms":
            out = [dict(pl, rom_count=sum(1 for r in ROMS if r["platform_id"] == pl["id"])) for pl in PLATFORMS]
            return self.send_json(out)
        if p == "/api/roms":
            items = ROMS
            if "platform_ids" in q:
                ids = {int(x) for x in q["platform_ids"]}; items = [r for r in items if r["platform_id"] in ids]
            if "search_term" in q:
                t = q["search_term"][0].lower(); items = [r for r in items if t in r["fs_name"].lower()]
            off = int(q.get("offset", ["0"])[0]); lim = int(q.get("limit", ["50"])[0])
            return self.send_json({"items": items[off:off + lim], "total": len(items), "limit": lim, "offset": off})
        if p == "/api/roms/by-hash":
            md5 = (q.get("md5_hash") or [None])[0]
            hit = next((r for r in ROMS if md5 and r["md5_hash"] == md5), None)
            return self.send_json(hit) if hit else self.send_json({"detail": "Not found"}, 404)
        m = re.match(r"/api/roms/(\d+)/files/content/.*", p) or re.match(r"/api/roms/(\d+)/content/.*", p)
        if m:
            key = int(m.group(1)); rid = key - 1000 if key > 1000 else key
            rom = next((r for r in ROMS if r["id"] == rid), None)
            if not rom:
                return self.send_json({}, 404)
            return self.stream_rom(rom)
        if p == "/api/saves":
            rid = q.get("rom_id", [None])[0]
            items = [public_save(s) for s in SAVES.values() if rid is None or str(s["rom_id"]) == rid]
            return self.send_json(items)
        m = re.match(r"/api/saves/(\d+)/content", p)
        if m:
            s = SAVES.get(int(m.group(1)))
            if not s:
                return self.send_json({}, 404)
            data = s["_bytes"]
            self.send_response(200); self.send_header("Content-Type", "application/octet-stream")
            self.send_header("Content-Length", str(len(data))); self.end_headers(); self.wfile.write(data); return
        m = re.match(r"/api/saves/(\d+)$", p)
        if m and int(m.group(1)) in SAVES:
            return self.send_json(public_save(SAVES[int(m.group(1))]))
        self.send_json({"detail": "Not found"}, 404)

    def stream_rom(self, rom):
        size = rom["fs_size_bytes"]; block, reps, rem = rom_bytes(rom["id"], size)
        start = 0
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            start = int(rng[6:].split("-")[0] or 0)
        self.send_response(206 if start else 200)
        self.send_header("Content-Type", "application/octet-stream")
        self.send_header("Content-Length", str(size - start))
        if start:
            self.send_header("Content-Range", f"bytes {start}-{size - 1}/{size}")
        self.end_headers()
        full = block * reps + block[:rem] if size <= 64 * 1024 * 1024 else None
        pos = start; chunk = 256 * 1024; t0 = time.time(); sent = 0
        try:
            while pos < size:
                n = min(chunk, size - pos)
                self.wfile.write(full[pos:pos + n]); pos += n; sent += n
                ahead = sent / RATE - (time.time() - t0)
                if ahead > 0:
                    time.sleep(ahead)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def do_POST(self):
        u = urlparse(self.path); q = parse_qs(u.query); p = u.path
        if not self.authed():
            return
        data = self.body()
        if p == "/api/devices":
            did = str(uuid.uuid4()); DEVICES[did] = json.loads(data or b"{}")
            return self.send_json({"device_id": did, "name": DEVICES[did].get("name"), "created_at": UPDATED}, 201)
        if p == "/api/sync/negotiate":
            req = json.loads(data or b"{}"); ops = []
            for rom in req.get("roms", []):
                for s in rom.get("saves", []):
                    server = next((v for v in SAVES.values() if v["rom_id"] == rom["rom_id"] and v["file_name"] == s["file"]), None)
                    if server is None:
                        ops.append({"action": "upload", "rom_id": rom["rom_id"], "file_name": s["file"], "reason": "not on server"})
                    elif server["content_hash"] == s.get("content_hash"):
                        ops.append({"action": "no_op", "rom_id": rom["rom_id"], "file_name": s["file"], "save_id": server["id"]})
                    else:
                        ops.append({"action": "conflict", "rom_id": rom["rom_id"], "file_name": s["file"], "save_id": server["id"],
                                    "server_content_hash": server["content_hash"], "server_updated_at": server["updated_at"],
                                    "reason": "Device and server both changed since the last sync"})
            return self.send_json({"session_id": 77, "operations": ops})
        if re.match(r"/api/sync/sessions/\d+/complete", p):
            return self.send_json({"session": {"id": 77, "status": "completed"}})
        if p == "/api/saves":
            # crude multipart parse: payload between the first blank line and the closing boundary
            boundary = self.headers.get("Content-Type", "").split("boundary=")[-1].encode()
            part = data.split(b"--" + boundary)[1]
            head, _, payload = part.partition(b"\r\n\r\n")
            payload = payload.rsplit(b"\r\n", 1)[0]
            fname = re.search(rb'filename="([^"]+)"', head).group(1).decode()
            sid = max(SAVES) + 1
            SAVES[sid] = {"id": sid, "rom_id": int(q["rom_id"][0]), "file_name": fname, "slot": q.get("slot", ["default"])[0],
                          "emulator": q.get("emulator", [None])[0], "content_hash": hashlib.md5(payload).hexdigest(),
                          "file_size_bytes": len(payload), "updated_at": UPDATED, "_bytes": payload}
            return self.send_json(public_save(SAVES[sid]), 201)
        if re.match(r"/api/saves/\d+/downloaded", p):
            return self.send_json({})
        if p == "/api/roms/upload/start":
            uid = str(uuid.uuid4()); UPLOADS[uid] = {"name": self.headers.get("x-upload-filename"), "bytes": 0}
            return self.send_json({"upload_id": uid}, 201)
        m = re.match(r"/api/roms/upload/([^/]+)/(complete|cancel)", p)
        if m:
            return self.send_json({}, 201)
        self.send_json({"detail": "Not found"}, 404)

    def do_PUT(self):
        if not self.authed():
            return
        data = self.body()
        m = re.match(r"/api/roms/upload/([^/]+)$", urlparse(self.path).path)
        if m and m.group(1) in UPLOADS:
            UPLOADS[m.group(1)]["bytes"] += len(data)
            return self.send_json({"received": UPLOADS[m.group(1)]["bytes"], "total": 0})
        self.send_json({"detail": "Not found"}, 404)

if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8787
    print(f"mock RomM on :{port}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", port), H).serve_forever()
