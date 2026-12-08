"""
PhotoBoothPC — ໃຫ້ຄອມ Windows ເປັນບ່ອນເກັບຮູບຈາກແອັບ Photo Booth Sony
ແຂກທີ່ຢູ່ Wi‑Fi ດຽວກັນ ສະແກນ QR ໃນແອັບ ແລ້ວໂຫຼດຮູບຈາກຄອມໄດ້ເລີຍ (ບໍ່ຕ້ອງມີອິນເຕີເນັດ)

ໃຊ້ງານ:  ດັບເບີນຄລິກ PhotoBoothPC.exe  (ຫຼື  python photobooth_pc.py)
ຕົວເລືອກ: --port 8787  --dir "D:\\Photos"  --lang th
ຮູບເກັບທີ່: ຮູບພາບ (Pictures)\\PhotoBooth\\ປີ-ເດືອນ-ວັນ
"""
import argparse
import html
import json
import os
import re
import socket
import sys
import threading
import time
import webbrowser
from datetime import datetime
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from urllib.parse import parse_qs, quote, unquote, urlparse

APP = "PhotoBoothPC"
NAME_RE = re.compile(r"^[A-Za-z0-9_.\-]{1,120}\.jpe?g$", re.I)

TEXT = {
    "lo": dict(title="ຮູບຈາກ Photo Booth", count="{n} ຮູບ", download="⬇ ດາວໂຫຼດຮູບ", all="ເບິ່ງຮູບທັງໝົດ",
               hint="ຖ້າດາວໂຫຼດບໍ່ໄດ້ ໃຫ້ກົດຄ້າງທີ່ຮູບ ແລ້ວເລືອກ ບັນທຶກຮູບ", empty="ຍັງບໍ່ມີຮູບ",
               notfound="ບໍ່ພົບຮູບນີ້", ready="ພ້ອມຮັບຮູບແລ້ວ", folder="ບ່ອນເກັບຮູບ", phone="ໃສ່ທີ່ຢູ່ນີ້ໃນແອັບ (ຕັ້ງຄ່າ → ຄອມພິວເຕີ Windows)",
               got="ໄດ້ຮັບຮູບ", stop="ປິດໜ້າຕ່າງນີ້ເພື່ອຢຸດ"),
    "th": dict(title="รูปจาก Photo Booth", count="{n} รูป", download="⬇ ดาวน์โหลดรูป", all="ดูรูปทั้งหมด",
               hint="ถ้าดาวน์โหลดไม่ได้ ให้กดค้างที่รูป แล้วเลือก บันทึกรูป", empty="ยังไม่มีรูป",
               notfound="ไม่พบรูปนี้", ready="พร้อมรับรูปแล้ว", folder="ที่เก็บรูป", phone="ใส่ที่อยู่นี้ในแอป (ตั้งค่า → คอม Windows)",
               got="ได้รับรูป", stop="ปิดหน้าต่างนี้เพื่อหยุด"),
}

CSS = """body{margin:0;background:#101114;color:#f2f2f2;font-family:'Noto Sans Lao','Phetsarath OT','Leelawadee UI',system-ui,sans-serif}
header{padding:16px 20px;font-size:20px;font-weight:700}main{padding:0 12px 32px;max-width:1400px;margin:auto}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(160px,1fr));gap:8px}
.grid a{display:block;aspect-ratio:1;border-radius:12px;overflow:hidden;background:#222}
.grid img{width:100%;height:100%;object-fit:cover}
.one{display:flex;flex-direction:column;align-items:center;gap:16px}
.one img{max-width:100%;max-height:72vh;border-radius:12px}
.side{width:100%;display:flex;flex-direction:column;align-items:center;gap:12px}
.btn{display:block;width:100%;max-width:420px;box-sizing:border-box;text-align:center;padding:16px;border-radius:14px;background:#3ddc84;color:#06210f;
font-size:19px;font-weight:700;text-decoration:none}.btn.alt{background:#2a2c33;color:#f2f2f2}
.hint{color:#9aa0a6;font-size:14px;text-align:center}
@media(orientation:landscape) and (min-width:800px){.one{flex-direction:row;align-items:flex-start;justify-content:center}
.one img{max-height:86vh;max-width:70%}.side{width:320px}}"""


class Store:
    """ລາຍການຮູບທັງໝົດ (ໃໝ່ສຸດກ່ອນ) ອ່ານຈາກໂຟນເດີຕອນເປີດໂປຣແກຣມ"""

    def __init__(self, root: Path):
        self.root = root
        self.lock = threading.Lock()
        self.items = {}  # id -> Path
        root.mkdir(parents=True, exist_ok=True)
        for p in root.glob("*/*.jp*g"):
            self.items[p.stem] = p

    def day_dir(self) -> Path:
        d = self.root / datetime.now().strftime("%Y-%m-%d")
        (d / ".thumbs").mkdir(parents=True, exist_ok=True)
        return d

    def ids(self):
        with self.lock:
            return [k for k, _ in sorted(self.items.items(), key=lambda kv: kv[1].stat().st_mtime if kv[1].exists() else 0, reverse=True)]

    def get(self, pid):
        with self.lock:
            return self.items.get(pid)

    def thumb(self, pid):
        p = self.get(pid)
        if not p:
            return None
        t = p.parent / ".thumbs" / p.name
        return t if t.exists() else p

    def save(self, name, kind, data: bytes):
        d = self.day_dir()
        stem = Path(name).stem
        with self.lock:
            existing = self.items.get(stem)
        base = existing.parent if existing else d
        if kind == "thumb":
            (base / ".thumbs").mkdir(parents=True, exist_ok=True)
            target = base / ".thumbs" / name
        else:
            target = base / name
        tmp = target.with_suffix(".part")
        tmp.write_bytes(data)
        os.replace(tmp, target)
        if kind != "thumb":
            with self.lock:
                self.items[stem] = target
        return stem


def page(title, body):
    return f"""<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>{html.escape(title)}</title><style>{CSS}</style></head><body>{body}</body></html>"""


def make_handler(store: Store, t: dict):
    class H(BaseHTTPRequestHandler):
        server_version = APP

        def log_message(self, *a):
            pass

        def send(self, code, ctype, body: bytes, extra=None, head=False):
            self.send_response(code)
            self.send_header("Content-Type", ctype)
            self.send_header("Content-Length", str(len(body)))
            for k, v in (extra or {}).items():
                self.send_header(k, v)
            self.end_headers()
            if not head:
                self.wfile.write(body)

        def html(self, s, code=200, head=False):
            self.send(code, "text/html; charset=utf-8", s.encode("utf-8"), {"Cache-Control": "no-cache"}, head)

        def file(self, p: Path, dl=False, head=False):
            if not p or not p.exists():
                return self.notfound()
            extra = {"Cache-Control": "max-age=86400"}
            if dl:
                extra["Content-Disposition"] = f'attachment; filename="{p.name}"'
            self.send_response(200)
            self.send_header("Content-Type", "image/jpeg")
            self.send_header("Content-Length", str(p.stat().st_size))
            for k, v in extra.items():
                self.send_header(k, v)
            self.end_headers()
            if not head:
                with open(p, "rb") as f:
                    while True:
                        b = f.read(256 * 1024)
                        if not b:
                            break
                        self.wfile.write(b)

        def notfound(self):
            self.html(page(t["notfound"], f'<header>{html.escape(t["notfound"])}</header><main><a class="btn alt" href="/">←</a></main>'), 404)

        def do_HEAD(self):
            self.do_GET(head=True)

        def do_GET(self, head=False):
            path = unquote(urlparse(self.path).path)
            seg = path.strip("/").split("/")
            pid = seg[1] if len(seg) > 1 else ""
            if seg[0] == "ping":
                return self.send(200, "application/json", json.dumps({"ok": True, "app": APP, "name": socket.gethostname()}).encode(), head=head)
            if seg[0] == "":
                ids = store.ids()
                items = "".join(f'<a href="/p/{quote(i)}"><img loading="lazy" src="/t/{quote(i)}" alt=""></a>' for i in ids)
                inner = f'<div class="grid">{items}</div>' if ids else f'<p class="hint">{html.escape(t["empty"])}</p>'
                body = f'<header>📷 {html.escape(t["title"])} · {html.escape(t["count"].format(n=len(ids)))}</header><main>{inner}</main>'
                body += "<script>setTimeout(()=>location.reload(),15000)</script>"
                return self.html(page(t["title"], body), head=head)
            if seg[0] == "p" and store.get(pid):
                q = quote(pid)
                body = f"""<header>📷 {html.escape(t["title"])}</header><main><div class="one"><img src="/img/{q}" alt="">
<div class="side"><a class="btn" href="/dl/{q}" download>{html.escape(t["download"])}</a>
<a class="btn alt" href="/">{html.escape(t["all"])}</a><p class="hint">{html.escape(t["hint"])}</p></div></div></main>"""
                return self.html(page(t["title"], body), head=head)
            if seg[0] == "img":
                return self.file(store.get(pid), head=head)
            if seg[0] == "t":
                return self.file(store.thumb(pid), head=head)
            if seg[0] == "dl":
                return self.file(store.get(pid), dl=True, head=head)
            return self.notfound()

        def do_POST(self):
            u = urlparse(self.path)
            if u.path != "/upload":
                return self.send(404, "application/json", b'{"ok":false}')
            q = parse_qs(u.query)
            name = os.path.basename(q.get("name", [""])[0])
            kind = q.get("kind", ["photo"])[0]
            if not NAME_RE.match(name):
                return self.send(400, "application/json", b'{"ok":false,"error":"bad name"}')
            n = int(self.headers.get("Content-Length") or 0)
            if n <= 0 or n > 80 * 1024 * 1024:
                return self.send(400, "application/json", b'{"ok":false,"error":"bad size"}')
            data = b""
            while len(data) < n:
                chunk = self.rfile.read(min(256 * 1024, n - len(data)))
                if not chunk:
                    break
                data += chunk
            if len(data) != n:
                return self.send(400, "application/json", b'{"ok":false,"error":"incomplete"}')
            pid = store.save(name, kind, data)
            ip = self.connection.getsockname()[0]
            port = self.server.server_address[1]
            url = f"http://{ip}:{port}/p/{quote(pid)}"
            if kind != "thumb":
                print(f"  📷 {t['got']}: {name}  ({len(data) / 1e6:.1f} MB)  {datetime.now():%H:%M:%S}")
            self.send(200, "application/json", json.dumps({"ok": True, "url": url, "id": pid}).encode())

    return H


def local_ips():
    ips = set()
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ips.add(info[4][0])
    except OSError:
        pass
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("10.255.255.255", 1))
        ips.add(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    return sorted(i for i in ips if not i.startswith("127."))


def main():
    ap = argparse.ArgumentParser(description=APP)
    ap.add_argument("--port", type=int, default=8787)
    ap.add_argument("--dir", default=str(Path.home() / "Pictures" / "PhotoBooth"))
    ap.add_argument("--lang", default="lo", choices=["lo", "th"])
    ap.add_argument("--no-browser", action="store_true")
    a = ap.parse_args()
    t = TEXT[a.lang]
    if sys.platform == "win32":
        os.system("")  # ເປີດສີ/ຕົວອັກສອນ UTF‑8 ໃນໜ້າຕ່າງ cmd
    try:
        sys.stdout.reconfigure(encoding="utf-8", line_buffering=True)
    except Exception:
        pass
    store = Store(Path(a.dir))
    srv = ThreadingHTTPServer(("0.0.0.0", a.port), make_handler(store, t))
    print("=" * 56)
    print(f"  {APP} — {t['ready']}")
    print(f"  {t['folder']}: {store.root}")
    print(f"  {t['phone']}:")
    for ip in local_ips():
        print(f"     ➜  {ip}")
    print(f"  ({t['stop']})")
    print("=" * 56)
    if not a.no_browser:
        threading.Timer(1.0, lambda: webbrowser.open(f"http://localhost:{a.port}/")).start()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        pass


if __name__ == "__main__":
    main()
