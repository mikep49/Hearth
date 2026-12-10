"""
A stand-in CasaOS server for generating Hearth's Baseline Profile and measuring its startup.

Answers just enough of the CasaOS API for Hearth to sign in and show Home, Apps and Files with
realistic amounts of content. Any user name and password signs in. Python 3 standard library only.

    python baselineprofile/casaos_stand_in.py [port]      (default port 8765)

The emulator reaches it at 10.0.2.2:<port>. For a phone on USB, run `adb reverse tcp:8765 tcp:8765`
and pass `-Pandroid.testInstrumentationRunnerArguments.server=127.0.0.1:8765` to Gradle.
"""

import json
import struct
import sys
import zlib
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import parse_qs, urlparse

APP_NAMES = [
    "Jellyfin", "Nextcloud", "Home Assistant", "Pi-hole", "Plex", "Syncthing", "Immich", "Vaultwarden",
    "Paperless", "qBittorrent", "Radarr", "Sonarr", "Prowlarr", "Grafana", "Uptime Kuma", "Portainer",
    "Gitea", "Navidrome", "Audiobookshelf", "PhotoPrism", "AdGuard Home", "Nginx Proxy Manager", "Duplicati",
    "FreshRSS",
]
FOLDERS = ["Documents", "Downloads", "Media", "Movies", "Music", "Photos", "Backups", "Projects", "Shows"]


def png(rgb):
    """A plain 96x96 PNG in one colour, for app icons."""
    size = 96
    row = b"\x00" + bytes(rgb) * size
    raw = zlib.compress(row * size)

    def chunk(kind, data):
        body = kind + data
        return struct.pack(">I", len(data)) + body + struct.pack(">I", zlib.crc32(body) & 0xFFFFFFFF)

    header = struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", raw) + chunk(b"IEND", b"")


ICONS = {i: png(((i * 53) % 256, (i * 97) % 256, (i * 151) % 256)) for i in range(len(APP_NAMES))}


def ok(data):
    return {"success": 200, "message": "ok", "data": data}


def utilization(tick):
    return ok({
        "cpu": {"percent": 10 + tick % 30, "num": 4, "temperature": 47, "model": "intel"},
        "mem": {"total": 16_000_000_000, "available": 9_000_000_000, "used": 7_000_000_000, "usedPercent": 43.75},
        "net": [{"name": "eth0", "bytesSent": 1_000_000 * tick, "bytesRecv": 4_000_000 * tick, "state": "up", "time": tick}],
        "sys_disk": {"size": 256_000_000_000, "avail": 180_000_000_000, "health": True, "used": 76_000_000_000},
    })


DISKS = ok({
    "disks": [
        {"name": "sdb", "size": 4_000_000_000_000, "model": "WDC WD40EFRX", "health": "true", "temperature": 38,
         "disk_type": "HDD", "path": "/dev/sdb"},
        {"name": "nvme0n1", "size": 1_000_000_000_000, "model": "Samsung 980", "health": "true", "temperature": 41,
         "disk_type": "SSD", "path": "/dev/nvme0n1"},
    ],
    "storage": [
        {"mount_point": "/", "size": "256000000000", "avail": "180000000000", "type": "ext4", "path": "/dev/sda2",
         "drive_name": "System"},
        {"mount_point": "/media/sdb1", "size": 4_000_000_000_000, "avail": 1_500_000_000_000, "type": "ext4",
         "path": "/dev/sdb1", "drive_name": "sdb"},
    ],
    "avail": [],
})


def apps(host):
    out = {}
    for i, name in enumerate(APP_NAMES):
        app_id = name.lower().replace(" ", "-")
        out[app_id] = {
            "status": "exited" if i % 7 == 6 else "running",
            "update_available": i % 5 == 0,
            "store_info": {
                "title": {"en_us": name}, "tagline": {"en_us": f"{name} on your server"},
                "icon": f"http://{host}/icons/{i}.png", "index": "/", "port_map": str(8000 + i), "category": "Media",
            },
            "compose": {"services": {app_id: {"image": f"example/{app_id}:1.{i}"}}},
        }
    return ok(out)


def store(host):
    return ok({
        "installed": [n.lower().replace(" ", "-") for n in APP_NAMES[:8]],
        "list": {
            n.lower().replace(" ", "-"): {
                "title": {"en_us": n}, "tagline": {"en_us": f"{n} on your server"}, "category": "Media",
                "icon": f"http://{host}/icons/{i}.png", "developer": "Example",
            }
            for i, n in enumerate(APP_NAMES)
        },
    })


def folder(path, index, size):
    path = path.rstrip("/") or "/"
    # Folders at the top only, so a folder opened from there starts with its files.
    top = path.count("/") <= 1
    entries = [{"name": f, "path": f"{path}/{f}".replace("//", "/"), "is_dir": True, "size": 0,
                "modified": "2026-11-0%d 10:00:00" % (1 + i % 9)} for i, f in enumerate(FOLDERS if top else [])]
    for i in range(150):
        name = f"file-{i:03}.{['txt', 'pdf', 'mkv', 'mp3', 'zip'][i % 5]}"
        entries.append({"name": name, "path": f"{path}/{name}".replace("//", "/"), "is_dir": False,
                        "size": 1_000_000 * (i + 1), "modified": "2026-10-%02d 12:00:00" % (1 + i % 28)})
    start = (index - 1) * size
    return ok({"content": entries[start:start + size], "total": len(entries), "index": index, "size": size})


class Handler(BaseHTTPRequestHandler):
    tick = 0

    def send_json(self, body, code=200):
        data = json.dumps(body).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        url = urlparse(self.path)
        q = parse_qs(url.query)
        host = self.headers.get("Host", "10.0.2.2:8765")
        p = url.path
        if p.startswith("/icons/"):
            body = ICONS.get(int(p.removeprefix("/icons/").removesuffix(".png")) % len(ICONS))
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)
        elif p == "/v1/sys/utilization":
            Handler.tick += 1
            self.send_json(utilization(Handler.tick))
        elif p == "/v1/disks":
            self.send_json(DISKS)
        elif p == "/v1/disks/usb":
            self.send_json(ok([]))
        elif p == "/v2/app_management/compose":
            self.send_json(apps(host))
        elif p == "/v2/app_management/apps":
            self.send_json(store(host))
        elif p == "/v1/folder":
            self.send_json(folder(q.get("path", ["/DATA"])[0], int(q.get("index", ["1"])[0]),
                                  int(q.get("size", ["100"])[0])))
        elif p == "/v1/sys/version/current":
            self.send_json(ok("0.4.15"))
        elif p == "/v1/sys/version":
            self.send_json(ok({"current_version": "0.4.15"}))
        else:
            self.send_json(ok(None))

    def do_POST(self):
        self.rfile.read(int(self.headers.get("Content-Length", 0)))
        if self.path.startswith("/v1/users/login"):
            self.send_json(ok({"token": {"access_token": "A", "refresh_token": "R", "expires_at": 4102444800},
                               "user": {"username": "alex"}}))
        elif self.path.startswith("/v1/users/refresh"):
            self.send_json(ok({"access_token": "A", "refresh_token": "R", "expires_at": 4102444800}))
        else:
            self.send_json(ok(None))

    do_PUT = do_POST

    def log_message(self, fmt, *args):
        pass


if __name__ == "__main__":
    port = int(sys.argv[1]) if len(sys.argv) > 1 else 8765
    print(f"CasaOS stand-in on port {port}")
    # The emulator's 10.0.2.2 and `adb reverse` both arrive on this computer's loopback, so nothing else can reach it.
    ThreadingHTTPServer(("127.0.0.1", port), Handler).serve_forever()
