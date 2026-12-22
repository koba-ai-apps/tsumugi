"""callbridge_pc.py の試験（窓もブラウザも起こさない・口は空いている所＝0 で取る）。
回し方: <python.exe> -m unittest test_callbridge_pc（pc/ で）。一時の置き場は環境変数 CALLBRIDGE_TEST_TMP（無ければ OS の一時フォルダ）。"""
import hashlib
import json
import os
import re
import select
import shutil
import socket
import ssl
import struct
import subprocess
import sys
import tempfile
import threading
import time
import types
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import callbridge_pc as cb  # noqa: E402

TMP_ROOT = os.environ.get("CALLBRIDGE_TEST_TMP") or tempfile.gettempdir()
_CERT = {}
# 試しの許す網（私たちの本物の範囲での 0.5.10 との一致は ../private/test_private.py が見る）。
# 網を使う試験の前に入れ、終わったら組む時の既定へ戻す（替えた試験は addCleanup でこれに戻す）
TEST_NETS = "172.16.10.0/24=試しA,172.16.100.0/24=試しB"


def setUpModule():
    cb.use_nets(TEST_NETS)


def tearDownModule():
    cb.load_nets()


def cert_home():
    """証明書は1回だけ作り、試験ごとの置き場へ写す（openssl を何度も呼ばない）。"""
    if "dir" not in _CERT:
        d = tempfile.mkdtemp(prefix="cbcert-", dir=TMP_ROOT)
        cb.ensure_cert(d)
        _CERT["dir"] = d
    return _CERT["dir"]


def new_home():
    d = tempfile.mkdtemp(prefix="cbhome-", dir=TMP_ROOT)
    for n in ("cert.pem", "cert-key.pem"):
        shutil.copy(os.path.join(cert_home(), n), os.path.join(d, n))
    return d


class FakeSound:
    def __init__(self):
        self.on = False
        self.starts = 0

    def start(self):
        self.on = True
        self.starts += 1

    def stop(self):
        self.on = False


class FakeWindows:
    def __init__(self):
        self.calls = []
        self.dos = []
        self.handles = []   # 今つながっている窓（にせの番号）
        self.closed = []

    def ring(self):
        self.calls.append("ring")

    def main(self, do=None):
        self.calls.append("main")
        self.dos.append(do)

    def after_end(self):
        self.calls.append("after_end")

    def open_handles(self):
        return list(self.handles)

    def close_handles(self, handles):
        self.closed.append(list(handles))


def wait_for(pred, timeout=3.0):
    end = time.monotonic() + timeout
    while time.monotonic() < end:
        if pred():
            return True
        time.sleep(0.01)
    return pred()


# ---- にせの電話（Python の ssl の客）

class Phone:
    def __init__(self, port, fp=None, raw=None):
        raw = raw or socket.create_connection(("127.0.0.1", port), timeout=3)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        try:
            self.s = ctx.wrap_socket(raw)
        except OSError:
            raw.close()
            raise
        self.fr = cb.Frames()
        self.q = []
        if fp is not None:
            got = hashlib.sha256(self.s.getpeercert(binary_form=True)).hexdigest()
            assert got == fp, "証明書の指紋が違う"

    def send(self, m):
        self.s.sendall(cb.jframe(m))

    def send_raw(self, b):
        self.s.sendall(b)

    def audio(self, u):
        self.s.sendall(cb.pack(cb.T_AUDIO, u))

    def frame(self, timeout=3.0):
        end = time.monotonic() + timeout
        while not self.q:
            r = end - time.monotonic()
            if r <= 0:
                raise socket.timeout()
            self.s.settimeout(r)
            d = self.s.recv(65536)
            if not d:
                raise EOFError
            self.q.extend(self.fr.feed(d))
        return self.q.pop(0)

    def json(self, timeout=3.0):
        while True:
            t, b = self.frame(timeout)
            if t == cb.T_JSON:
                return json.loads(b.decode("utf-8"))

    def closed(self, timeout=3.0):
        """線が閉じられたか（来た枠は捨てる）。"""
        try:
            while True:
                self.frame(timeout)
        except (EOFError, ConnectionError, ssl.SSLError):
            return True
        except socket.timeout:
            return False
        except OSError:
            return True

    def close(self):
        try:
            self.s.close()
        except OSError:
            pass


# ---- にせの頁（WebSocket の客）

def http_raw(port, req, timeout=3):
    s = socket.create_connection(("127.0.0.1", port), timeout=timeout)
    s.sendall(req.encode("utf-8"))
    buf = b""
    try:
        while True:
            d = s.recv(65536)
            if not d:
                break
            buf += d
    except socket.timeout:
        pass
    s.close()
    head, _, body = buf.partition(b"\r\n\r\n")
    lines = head.decode("latin-1").split("\r\n")
    code = int(lines[0].split(" ")[1]) if lines and lines[0] else 0
    hd = {l.partition(":")[0].strip().lower(): l.partition(":")[2].strip() for l in lines[1:]}
    return code, hd, body


class Page:
    def __init__(self, ui_port, k, w, host=None, origin="default"):
        self.s = socket.create_connection(("127.0.0.1", ui_port), timeout=3)
        host = host or "127.0.0.1:%d" % ui_port
        req = ("GET /ws?k=%s&w=%s HTTP/1.1\r\nHost: %s\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
               "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n") % (k, w, host)
        if origin == "default":
            origin = "http://127.0.0.1:%d" % ui_port
        if origin:
            req += "Origin: %s\r\n" % origin
        self.s.sendall((req + "\r\n").encode("ascii"))
        buf = b""
        while b"\r\n\r\n" not in buf:
            d = self.s.recv(1)
            if not d:
                break
            buf += d
        self.status = int(buf.split(b" ")[1]) if buf else 0
        self.head = buf.decode("latin-1")
        self.msgs = []
        self.bins = []
        self.lock = threading.Lock()
        self.open = self.status == 101
        self.stopping = False
        self.reader = None
        if self.open:
            self.reader = threading.Thread(target=self._read, daemon=True)
            self.reader.start()

    def _read(self):
        # select で少しずつ待つ＝閉じる時に recv で待ち続けない（Linux は待っている fd を close しても線が閉じない）
        try:
            self.s.settimeout(None)
            while not self.stopping:
                if not select.select([self.s], [], [], 0.05)[0]:
                    continue
                op, p = cb.ws_read(self.s, need_mask=False)
                with self.lock:
                    if op == 1:
                        self.msgs.append(json.loads(p.decode("utf-8")))
                    elif op == 2:
                        self.bins.append(p)
                    elif op == 10:
                        self.msgs.append({"t": "__pong__", "p": p.decode()})
                    elif op == 8:
                        break
        except (EOFError, OSError, cb.Bad):
            pass
        self.open = False

    def send_json(self, m):
        self.s.sendall(cb.ws_pack(1, json.dumps(m).encode("utf-8"), mask=os.urandom(4)))

    def send_bin(self, b):
        self.s.sendall(cb.ws_pack(2, b, mask=os.urandom(4)))

    def wait(self, pred, timeout=3.0):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            with self.lock:
                for m in self.msgs:
                    if pred(m):
                        return m
            time.sleep(0.01)
        raise AssertionError("頁に来なかった: %r" % self.msgs)

    def state(self, st, timeout=3.0):
        return self.wait(lambda m: m.get("t") == "state" and m.get("st") == st, timeout)

    def close(self, rst=False):
        """頁を閉じる。読む糸を止めてから閉じる（Linux では読む糸が recv で待っている fd を close しても線は閉じない）。
        rst=True は SO_LINGER 0 で RST を送って閉じる（ブラウザが落ちた時の形）・既定は FIN。"""
        self.stopping = True
        if self.reader is not None and self.reader is not threading.current_thread():
            self.reader.join(2)
        try:
            if rst:
                self.s.setsockopt(socket.SOL_SOCKET, socket.SO_LINGER, struct.pack("ii", 1, 0))
            else:
                self.s.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        try:
            self.s.close()
        except OSError:
            pass


# ---- μ-law

class UlawTest(unittest.TestCase):
    def test_zero(self):
        self.assertEqual(cb.ENC[0], 0xFF)
        self.assertEqual(cb.ulaw1(0), 0xFF)

    def test_symmetric(self):
        for x in range(1, 32768):
            self.assertEqual(cb.ulaw1(x) ^ cb.ulaw1(-x), 0x80, x)

    def test_round_trip_within_step(self):
        for v in range(-32768, 32768):
            c = cb.ENC[v & 0xFFFF]
            exp = (~c >> 4) & 7
            width = 1 << (exp + 3)
            self.assertLessEqual(abs(cb.DEC[c] - v), width, v)

    def test_decode_table_like_java(self):
        # Pcm.java の UN と同じ式: u=~i・t=((u&0x0F)<<3+BIAS)<<((u&0x70)>>4)・符号は u&0x80
        self.assertEqual(cb.DEC[0xFF], 0)
        self.assertEqual(cb.DEC[0x7F], 0)
        self.assertEqual(cb.DEC[0x00], -32124)
        self.assertEqual(cb.DEC[0x80], 32124)

    def test_bytes_helpers(self):
        pcm = struct.pack("<4h", 0, 1000, -1000, 32767)
        u = cb.ulaw_encode(pcm)
        self.assertEqual(u, bytes([cb.ENC[0], cb.ENC[1000], cb.ENC[-1000 & 0xFFFF], cb.ENC[32767]]))
        back = struct.unpack("<4h", cb.ulaw_decode(u))
        self.assertEqual(back, tuple(cb.DEC[b] for b in u))

    def test_table_command(self):
        p = subprocess.run([sys.executable, os.path.join(HERE, "callbridge_pc.py"), "ulaw-table"], capture_output=True,
                           text=True, timeout=60)
        lines = p.stdout.splitlines()
        self.assertEqual(len(lines), 65536)
        self.assertTrue(all(re.fullmatch(r"[0-9a-f]{2}", l) for l in lines[:10]))
        self.assertEqual(lines[32768], "ff")   # 0
        self.assertEqual(int(lines[0], 16), cb.ulaw1(-32768))


# ---- 枠と JSON

class BookWireTest(unittest.TestCase):
    """0.5.13（段C）: 回線の電話の連絡先を名前で引く・札でかける言葉（Java の core/BookWire と同じ形）。"""

    def test_find(self):
        self.assertEqual(cb.book_find(" 山田 ", 3), {"t": "find", "q": "山田", "n": 3})
        self.assertEqual(cb.book_find("あ" * 30, 1)["q"], "あ" * cb.BOOK_Q_MAX)
        for bad in ("09012345678", "090-1234", "+81 90", "", "   ", "‮", None, 5):
            self.assertIsNone(cb.book_find(bad, 1), bad)   # 数字と記号だけ・空＝番号で持ち主を当てる口にしない
        # 監査1巡目 班A 重要1: 名前の字に数字を混ぜても断る（Java の BookWire.query と同じ）
        for bad in ("あ09012345678", "ａ0901", "九 090", "山田３", "山田٣", "あ+", "x" * 25 + "9"):
            self.assertIsNone(cb.book_find(bad, 1), bad)
        self.assertEqual(cb.book_find("九", 1)["q"], "九")
        self.assertEqual(cb.book_find("a" * 19 + " b", 1)["q"], "a" * 19)   # 切った後の空白も除く（班C 軽微2）
        for n in (0, 1000000, -1, "3", True, None):
            self.assertIsNone(cb.book_find("山田", n), n)

    def test_hits(self):
        good = "c" * 32
        m = {"t": "found", "n": 1, "k": 3, "w0": "山田‮", "r0": good, "w1": "x", "r1": "zz", "w2": "佐藤", "r2": "d" * 32}
        hits, why = cb.book_hits(m)
        self.assertEqual(hits, [("山田", good), ("佐藤", "d" * 32)])   # 形の違う札は捨てる
        self.assertEqual(why, "")
        big = {"t": "found", "n": 1, "k": 99}
        for i in range(20):
            big["w%d" % i], big["r%d" % i] = "人%d" % i, "%032x" % (i + 1)
        self.assertEqual(len(cb.book_hits(big)[0]), cb.BOOK_HITS_MAX)
        self.assertEqual(cb.book_hits({"t": "found", "n": 1, "k": 0, "why": "rate"}), ([], "rate"))
        self.assertEqual(cb.book_hits({"t": "found", "n": 1, "k": 0, "why": "other"}), ([], ""))
        self.assertEqual(cb.book_hits({"t": "dial"}), ([], ""))
        self.assertEqual(cb.book_hits(None), ([], ""))
        self.assertEqual(cb.book_hits({"t": "found", "k": True, "r0": good}), ([], ""))
        # Java の found を線に流した形（入れ子なし）も読める
        wire = cb.jload(cb.jdump(m))
        self.assertEqual(len(cb.book_hits(wire)[0]), 2)

    def test_dial(self):
        ref = "e" * 32
        self.assertEqual(cb.book_dial("ab", ref), {"t": "dial", "call": "ab", "ref": ref})
        self.assertEqual(cb.book_dial("ab", ref, "line", "山田"), {"t": "dial", "call": "ab", "ref": ref, "app": "line", "name": "山田"})
        self.assertNotIn("num", cb.book_dial("ab", ref, "", "山田"))   # 札でかける時は番号の欄を作らない
        for app in ("jp.naver.line.android", "intent://x#Intent;end", "line://call/x", "LINE"):
            self.assertIsNone(cb.book_dial("ab", ref, app), app)   # 5 の守り: 表の印だけ
        self.assertIsNone(cb.book_dial("ab", "zz"))
        self.assertIsNone(cb.book_dial("../x", ref))
        self.assertEqual(cb.VOIP_APP_IDS, ("line", "whatsapp", "wabiz", "telegram", "messenger"))

    def test_app_ids_match_java(self):
        """PC の表の印が Java の core/VoipApps と同じ並びか（班C 軽微8: 片方だけ替えても気づく）。"""
        src = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "src", "io", "github", "kobaaiapps", "tsumugi", "core", "VoipApps.java")
        if not os.path.exists(src):
            self.skipTest("Java の表が無い")
        with open(src, encoding="utf-8") as f:
            ids = tuple(re.findall(r'new App\("([a-z]+)"', f.read()))
        self.assertEqual(ids, cb.VOIP_APP_IDS)


class WireTest(unittest.TestCase):
    def test_pack_limits(self):
        self.assertEqual(cb.pack(cb.T_JSON, b"{}"), b"J\x00\x02{}")
        cb.pack(cb.T_JSON, b"x" * 4096)
        cb.pack(cb.T_AUDIO, b"x" * 1920)
        with self.assertRaises(cb.Bad):
            cb.pack(cb.T_JSON, b"x" * 4097)
        with self.assertRaises(cb.Bad):
            cb.pack(cb.T_AUDIO, b"x" * 1921)
        with self.assertRaises(cb.Bad):
            cb.pack(ord("X"), b"")

    def test_frames_split(self):
        f = cb.Frames()
        whole = cb.jframe({"t": "ping"}) + cb.pack(cb.T_AUDIO, b"\xff" * 320)
        got = []
        for i in range(0, len(whole), 7):
            got += f.feed(whole[i:i + 7])
        self.assertEqual([t for t, _ in got], [cb.T_JSON, cb.T_AUDIO])
        self.assertEqual(len(got[1][1]), 320)

    def test_frames_bad(self):
        with self.assertRaises(cb.Bad):
            cb.Frames().feed(b"X\x00\x00")
        with self.assertRaises(cb.Bad):
            cb.Frames().feed(b"J\x10\x01")
        with self.assertRaises(cb.Bad):
            cb.Frames().feed(b"A\x07\x81")

    def test_json(self):
        self.assertEqual(cb.jload(b'{"t":"hello","v":1,"ok":true}'), {"t": "hello", "v": 1, "ok": True})
        for bad in (b'{"a":{"b":1}}', b'{"a":[1]}', b'{"a":1.5}', b'{"a":null}', b'{"a":NaN}', b'[1]', b'{"a":1234567890123456789}',
                    b'\xff', b'{"a":', b'"x"'):
            with self.assertRaises(cb.Bad, msg=bad):
                cb.jload(bad)
        self.assertEqual(cb.jdump({"t": "ok", "pc": "名前"}), '{"t":"ok","pc":"名前"}'.encode("utf-8"))


# ---- 網と QR の字

def from_qr(text):
    """電話側の Pc.fromQr を写した物（同じ形を読めるか）。"""
    if text is None or len(text) > 400:
        return None
    part = text.strip().split("|")
    if len(part) != 6 or part[0] != "KCB1":
        return None
    v = {}
    for s in part[1:]:
        if len(s) < 3 or s[1] != "=" or s[0] not in "nhpfc":
            return None
        v[s[0]] = s[2:]
    if len(v) != 5 or not re.fullmatch(r"[A-Za-z0-9_.\- ]{1,32}", v["n"]) or not re.fullmatch(r"[0-9a-f]{64}", v["f"]) \
            or not re.fullmatch(r"[0-9a-f]{32}", v["c"]) or not re.fullmatch(r"[1-9][0-9]{3,4}", v["p"]):
        return None
    hosts = v["h"].split(",")
    if not hosts or len(hosts) > 6 or not all(cb.qr_host_ok(h) for h in hosts):
        return None
    return v


class HistoryTest(unittest.TestCase):
    def test_kind(self):
        self.assertEqual(cb.hist_kind("ended", "end", True), "me")
        self.assertEqual(cb.hist_kind("lost", "", True), "me")
        self.assertEqual(cb.hist_kind("taken", "pc", False), "other")
        self.assertEqual(cb.hist_kind("taken", "phone", False), "phone")
        self.assertEqual(cb.hist_kind("taken", "end", False), "missed")
        self.assertEqual(cb.hist_kind("ended", "rejected", False, True), "rejected")
        self.assertEqual(cb.hist_kind("ended", "rejected", False), "rejected-other")
        self.assertEqual(cb.hist_kind("ended", "missed", False), "missed")
        self.assertEqual(cb.hist_kind("lost", "", False), "missed")
        self.assertEqual(cb.hist_kind("ended", "f7video", False), "phone")
        self.assertEqual(cb.hist_kind("ended", "f7video", True), "me")
        self.assertEqual(cb.hist_kind("ended", "f7ring", False), "phone")   # 0.5.18
        self.assertEqual(cb.hist_kind("ended", "f7ring", True), "me")

    def test_trim_and_reload(self):
        d = tempfile.mkdtemp(prefix="cbhist-", dir=TMP_ROOT)
        p = os.path.join(d, "history.json")
        now = [1_800_000_000.0]
        h = cb.History(p, now=lambda: now[0])
        h.add("古い", "回線の電話", "missed", 0)
        now[0] += cb.HIST_KEEP + 1   # 30 日を過ぎた物は次に足した時に落ちる
        for i in range(cb.HIST_MAX + 5):
            h.add("山田さん", "回線の電話", "me", 61.7)
        items = cb.History(p).public()
        self.assertEqual(len(items), cb.HIST_MAX)
        self.assertNotIn("古い", [x["who"] for x in items])
        self.assertEqual((items[0]["k"], items[0]["s"], items[0]["line"]), ("me", 61, "回線の電話"))
        self.assertNotIn("num", items[0])   # 番号は持たない

    def test_broken_file_starts_empty(self):
        d = tempfile.mkdtemp(prefix="cbhist-", dir=TMP_ROOT)
        p = os.path.join(d, "history.json")
        with open(p, "w", encoding="utf-8") as f:
            f.write("{壊れた")
        logs = []
        self.assertEqual(cb.History(p, logs.append).public(), [])
        self.assertTrue(logs)


class NetTest(unittest.TestCase):
    def test_allowed(self):
        for ip in ("100.64.0.1", "100.127.255.254", "172.16.10.22", "172.16.100.4"):
            self.assertTrue(cb.allowed_peer(ip), ip)
        for ip in ("100.63.255.255", "100.128.0.1", "192.168.1.5", "10.0.0.1", "172.16.11.1", "172.17.10.1", "127.0.0.1",
                   "8.8.8.8", "::1", "x"):
            self.assertFalse(cb.allowed_peer(ip), ip)
        self.assertFalse(cb.allowed_peer("192.168.1.5", own=["192.168.1.9"]))   # 範囲の決まりでは own を見ない

    def test_qr_hosts(self):
        got = cb.qr_hosts(["100.64.0.51", "127.0.0.1", "172.16.100.4", "192.168.1.3", "172.16.10.6", "172.16.10.255"])
        self.assertEqual(got, ["172.16.10.6", "172.16.100.4", "100.64.0.51"])
        many = ["172.16.10.%d" % i for i in range(1, 10)]
        self.assertEqual(len(cb.qr_hosts(many)), 6)

    def test_route_probes(self):
        # 範囲ごとに頭＋1・最後は Tailscale（説明用の住所 192.0.2.1 は wifi の時だけ）
        self.assertEqual(cb.ROUTE_PROBES, ("172.16.10.1", "172.16.100.1", "100.100.100.100"))
        self.assertEqual([str(n) for n in cb.NETS], ["172.16.10.0/24", "172.16.100.0/24", "100.64.0.0/10"])
        self.assertEqual(cb.fw_lan(), "172.16.10.0/24,172.16.100.0/24")

    def test_pc_name(self):
        self.assertEqual(cb.pc_name("DESK-PC"), "DESK-PC")
        self.assertEqual(cb.pc_name("試しの事務所"), "PC")
        self.assertEqual(cb.pc_name("A" * 40), "A" * 32)
        self.assertEqual(cb.pc_name("desk_PC.1 x!"), "desk_PC.1 x")

    def test_local_ipv4_adds_route_addrs(self):
        # Linux の getaddrinfo(gethostname()) は 127.0.1.1 しか返さないことがある → 網へ出る時の住所を足す
        old_gai, old_route = cb.socket.getaddrinfo, cb.route_addr
        routes = {"172.16.10.1": None, "172.16.100.1": "172.16.100.4", "100.100.100.100": "100.64.0.51"}
        cb.socket.getaddrinfo = lambda *a, **k: [(2, 1, 6, "", ("127.0.1.1", 0)), (2, 1, 6, "", ("100.64.0.51", 0))]
        cb.route_addr = routes.get
        try:
            got = cb.local_ipv4()
        finally:
            cb.socket.getaddrinfo, cb.route_addr = old_gai, old_route
        self.assertEqual(got, ["127.0.1.1", "100.64.0.51", "172.16.100.4"])   # 失敗（None）は飛ばす・重複は除く
        self.assertEqual(cb.qr_hosts(got), ["172.16.100.4", "100.64.0.51"])

    def test_route_addr_real(self):
        # 本物の UDP の connect（何も送らない）: 住所か None が返り、落ちない
        for t in cb.ROUTE_PROBES:
            a = cb.route_addr(t)
            self.assertTrue(a is None or cb.ipaddress.IPv4Address(a), t)

    def test_qr_text_reads(self):
        t = cb.qr_text(cb.pc_name("DESK-PC"), ["172.16.100.4", "100.64.0.51"], 18778, "a" * 64, "0123456789abcdef" * 2)
        v = from_qr(t)
        self.assertIsNotNone(v, t)
        self.assertEqual(v["h"], "172.16.100.4,100.64.0.51")
        svg = cb.qr_svg(t)
        self.assertTrue(svg.startswith("<svg") and "<path" in svg)


class NetWifiTest(unittest.TestCase):
    """公開の既定 "wifi"（この PC の私用の網の住所と同じ /24 の相手と Tailscale だけ）。"""

    def setUp(self):
        cb.use_nets("wifi")
        self.addCleanup(cb.use_nets, TEST_NETS)

    def test_allowed_peer_same_24_only(self):
        own = ["172.16.5.9", "10.1.2.3", "127.0.0.1", "100.64.0.51"]
        for ip in ("172.16.5.20", "172.16.5.1", "10.1.2.200", "100.64.0.1", "100.127.255.254"):
            self.assertTrue(cb.allowed_peer(ip, own=own), ip)
        for ip in ("172.16.6.20", "172.16.4.255", "10.1.3.1", "192.168.1.5", "8.8.8.8", "127.0.0.2", "100.128.0.1",
                   "100.63.255.255", "::1", "x"):
            self.assertFalse(cb.allowed_peer(ip, own=own), ip)
        # この PC に私用の網の住所が無い（外の住所だけ）なら LAN の相手は誰も来ない・Tailscale は来る
        self.assertFalse(cb.allowed_peer("8.8.8.9", own=["8.8.8.8"]))
        self.assertFalse(cb.allowed_peer("172.16.5.20", own=[]))
        self.assertTrue(cb.allowed_peer("100.64.0.1", own=[]))

    def test_qr_host_ok(self):
        for h in ("10.1.2.3", "172.20.0.5", "192.168.1.5", "100.64.0.51", "100.127.255.254"):
            self.assertTrue(cb.qr_host_ok(h), h)
        for h in ("192.168.1.0", "192.168.1.255", "10.1.2.0", "8.8.8.8", "127.0.0.1", "100.128.0.1", "1.2.3", "x", ""):
            self.assertFalse(cb.qr_host_ok(h), h)

    def test_qr_hosts_private_first(self):
        got = cb.qr_hosts(["100.64.0.51", "8.8.8.8", "192.168.1.3", "10.1.2.3", "192.168.1.255", "172.16.5.9", "127.0.0.1"])
        self.assertEqual(got, ["10.1.2.3", "172.16.5.9", "192.168.1.3", "100.64.0.51"])

    def test_firewall_and_probes(self):
        self.assertEqual(cb.fw_lan(), "LocalSubnet")
        s = cb.firewall_script("C:/Users/x/AppData/Local/Python/pythoncore-3.14-64/pythonw.exe")
        self.assertIn("-RemoteAddress LocalSubnet -Profile Private", s)
        self.assertIn("-RemoteAddress 100.64.0.0/10 -InterfaceAlias Tailscale", s)
        self.assertIn("192.0.2.1", cb.ROUTE_PROBES)
        self.assertEqual(cb.ROUTE_PROBES[-1], "100.100.100.100")
        self.assertEqual(cb.NETS, (cb.TS_NET,))


class NetDefaultsTest(unittest.TestCase):
    """許す網の字と、組む時の既定のファイル（private/defaults.properties の形）。"""

    def setUp(self):
        self.addCleanup(cb.use_nets, TEST_NETS)
        self.dir = tempfile.mkdtemp(prefix="cbdef-", dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, self.dir, True)

    def write(self, text):
        p = os.path.join(self.dir, "defaults.properties")
        with open(p, "w", encoding="utf-8") as f:
            f.write(text)
        return p

    def state(self):
        return cb.LAN_WIFI, cb.LAN_NETS, cb.NETS, cb.ROUTE_PROBES

    def test_use_nets_refuses_and_keeps(self):
        before = self.state()
        for bad in ("192.0.2.0/24", "8.8.8.0/24", "100.64.0.0/24", "172.16.0.0/15", "10.0.0.0/8", "172.16.10.0/31",
                    "172.16.10.1/24", "", "172.16.10.0/24,", " 172.16.10.0/24", "172.16.010.0/24", "wifi,172.16.10.0/24",
                    ",".join("172.16.%d.0/24" % i for i in range(9))):
            with self.assertRaises(ValueError, msg=bad):
                cb.use_nets(bad)
            self.assertEqual(self.state(), before, bad)
        cb.use_nets(",".join("10.0.%d.0/24" % i for i in range(8)))   # 8 個までは受ける
        self.assertEqual(len(cb.LAN_NETS), 8)
        cb.use_nets("192.168.0.0/16=試し,10.9.9.0/30")   # /16 と /30 の端
        self.assertEqual([str(n) for n in cb.LAN_NETS], ["192.168.0.0/16", "10.9.9.0/30"])

    def test_read_defaults(self):
        self.assertIsNone(cb.read_defaults(os.path.join(self.dir, "無い.properties")))
        p = self.write("# 説明=飛ばす\n  # lan.nets=10.0.0.0/24\n\nlan.nets = 172.16.10.0/24=試しA \nkey.pass=a=b\n形の違う行\n")
        self.assertEqual(cb.read_defaults(p), {"lan.nets": "172.16.10.0/24=試しA", "key.pass": "a=b"})

    def test_load_nets(self):
        old_mark = cb.PUBLIC_MARK
        self.addCleanup(setattr, cb, "PUBLIC_MARK", old_mark)
        # 0.5.11: ファイルが無く公開用の写しの印も無い＝LAN 無し（私たちのリポジトリで private を入れ忘れた時に黙って wifi にしない）
        cb.PUBLIC_MARK = os.path.join(self.dir, "印が無い")
        self.assertEqual(cb.load_nets(os.path.join(self.dir, "無い.properties")), "")
        self.assertEqual(self.state(), (False, (), (cb.TS_NET,), ("100.100.100.100",)))
        # ファイルが無く公開用の写しの中（印がある）＝公開の既定 wifi
        cb.PUBLIC_MARK = self.write("印")
        self.assertEqual(cb.load_nets(os.path.join(self.dir, "無い.properties")), "wifi")
        self.assertTrue(cb.LAN_WIFI)
        self.assertEqual(cb.fw_lan(), "LocalSubnet")
        # 字の形が違う（UTF-8 でない）ファイル＝起きないのでなく LAN 無し
        bad = os.path.join(self.dir, "sjis.properties")
        with open(bad, "wb") as f:
            f.write("lan.nets=172.16.20.0/24=試しD\n".encode("cp932"))
        self.assertEqual(cb.read_defaults(bad), {})
        self.assertEqual(cb.load_nets(bad), "")
        self.assertEqual(self.state(), (False, (), (cb.TS_NET,), ("100.100.100.100",)))
        # 名前も core/Nets と同じ決まり（空・= " \・17 字は断る）
        for text in ("lan.nets=172.16.20.0/24=\n", "lan.nets=172.16.20.0/24=a=b\n", 'lan.nets=172.16.20.0/24=a"b\n',
                     "lan.nets=172.16.20.0/24=%s\n" % ("名" * 17)):
            self.assertEqual(cb.load_nets(self.write(text)), "", text)
        # 読めた範囲
        self.assertEqual(cb.load_nets(self.write("lan.nets=172.16.20.0/24=試しC\n")), "172.16.20.0/24=試しC")
        self.assertEqual((cb.LAN_WIFI, [str(n) for n in cb.NETS]), (False, ["172.16.20.0/24", "100.64.0.0/10"]))
        # ファイルはあるのに lan.nets が空・無い・読めない＝LAN 無し＝Tailscale だけ（一番狭い側）
        for text in ("lan.nets=\n", "key.pass=x\n", "lan.nets=8.8.8.0/24\n", "lan.nets=172.16.10.0/15\n"):
            cb.use_nets(TEST_NETS)
            self.assertEqual(cb.load_nets(self.write(text)), "", text)
            self.assertEqual(self.state(), (False, (), (cb.TS_NET,), ("100.100.100.100",)), text)
            self.assertEqual(cb.fw_lan(), "192.0.2.0/32")
            self.assertFalse(cb.allowed_peer("172.16.10.22"))
            self.assertTrue(cb.allowed_peer("100.64.0.1"))


# ---- 受け手（同じ糸の中で起こす）

class ServerBase(unittest.TestCase):
    kw = {}

    def setUp(self):
        self.home = new_home()
        self.sound, self.win = FakeSound(), FakeWindows()
        opts = dict(base=self.home, port=0, ui_port=0, bind="127.0.0.1", window=False, sound=self.sound, windows=self.win,
                    allow_loopback=True, name="TESTPC", addrs=["172.16.100.4", "100.64.0.51"])
        opts.update(self.kw)
        self.srv = cb.Server(**opts).start()
        self.opened = []

    def tearDown(self):
        for o in self.opened:
            o.close()
        self.srv.stop()

    def page(self, w="ring", **kw):
        p = Page(self.srv.ui_port, self.srv.k, w, **kw)
        self.opened.append(p)
        return p

    def phone(self):
        p = Phone(self.srv.port, self.srv.fp)
        self.opened.append(p)
        return p

    def pair(self, name="回線の電話"):
        main = self.page("main")
        main.wait(lambda m: m.get("t") == "devices")
        main.send_json({"t": "pair-start"})
        main.wait(lambda m: m.get("t") == "pair")
        code = self.srv.pair["code"]
        ph = self.phone()
        ph.send({"t": "pair", "v": 1, "code": code, "name": name})
        a = ph.json()
        self.assertEqual(a["t"], "paired")
        return a, main

    def hello(self, dev, token):
        ph = self.phone()
        ph.send({"t": "hello", "v": 1, "dev": dev, "token": token})
        a = ph.json()
        self.assertEqual(a, {"t": "ok", "pc": "TESTPC", "cap": "back"})
        return ph


class PairTest(ServerBase):
    kw = {"pair_sec": 0.6}

    def test_pair_once(self):
        a, main = self.pair("TEL-A")
        self.assertRegex(a["dev"], r"^[0-9a-f]{16}$")
        self.assertRegex(a["token"], r"^[0-9a-f]{64}$")
        self.assertEqual(a["pc"], "TESTPC")
        self.assertEqual(main.wait(lambda m: m.get("t") == "paired")["name"], "TEL-A")
        main.wait(lambda m: m.get("t") == "devices" and len(m["list"]) == 1)
        with open(os.path.join(self.home, "devices.json"), encoding="utf-8") as f:
            raw = f.read()
        self.assertNotIn(a["token"], raw)
        self.assertIn(hashlib.sha256(a["token"].encode()).hexdigest(), raw)
        self.assertIsNone(self.srv.pair)
        # 1回きり: もう同じ合言葉は通らない
        ph = self.phone()
        ph.send({"t": "pair", "v": 1, "code": "0" * 32, "name": "x"})
        self.assertEqual(ph.json(), {"t": "no", "why": "code"})
        # 札で名乗れる
        self.hello(a["dev"], a["token"])

    def test_no_window_no_code(self):
        ph = self.phone()
        ph.send({"t": "pair", "v": 1, "code": "0" * 32, "name": "x"})
        self.assertEqual(ph.json(), {"t": "no", "why": "code"})
        self.assertTrue(ph.closed())

    def test_wrong_code(self):
        main = self.page("main")
        main.send_json({"t": "pair-start"})
        main.wait(lambda m: m.get("t") == "pair")
        ph = self.phone()
        ph.send({"t": "pair", "v": 1, "code": "f" * 32, "name": "x"})
        self.assertEqual(ph.json(), {"t": "no", "why": "code"})
        self.assertIsNotNone(self.srv.pair)   # 違う合言葉では消えない（当たった時だけ）

    def test_expire(self):
        main = self.page("main")
        main.send_json({"t": "pair-start"})
        main.wait(lambda m: m.get("t") == "pair")
        code = self.srv.pair["code"]
        main.wait(lambda m: m.get("t") == "pair-off" and m.get("why") == "time", 3)
        ph = self.phone()
        ph.send({"t": "pair", "v": 1, "code": code, "name": "x"})
        self.assertEqual(ph.json(), {"t": "no", "why": "code"})

    def test_window_closed_kills_code(self):
        main = self.page("main")
        main.send_json({"t": "pair-start"})
        main.wait(lambda m: m.get("t") == "pair")
        code = self.srv.pair["code"]
        main.close()
        self.assertTrue(wait_for(lambda: self.srv.pair is None))
        ph = self.phone()
        ph.send({"t": "pair", "v": 1, "code": code, "name": "x"})
        self.assertEqual(ph.json(), {"t": "no", "why": "code"})

    def test_pair_stop(self):
        main = self.page("main")
        main.send_json({"t": "pair-start"})
        main.wait(lambda m: m.get("t") == "pair")
        main.send_json({"t": "pair-stop"})
        self.assertTrue(wait_for(lambda: self.srv.pair is None))

    def test_qr_in_svg_matches(self):
        main = self.page("main")
        main.send_json({"t": "pair-start"})
        m = main.wait(lambda m: m.get("t") == "pair")
        text = cb.qr_text("TESTPC", ["172.16.100.4", "100.64.0.51"], self.srv.port, self.srv.fp, self.srv.pair["code"])
        self.assertEqual(m["svg"], cb.qr_svg(text))
        self.assertTrue(m["text"].startswith("KCB1|") and from_qr(m["text"]) is not None and m["text"] == text)
        self.assertEqual(m["left"], 0)   # pair_sec=0.6 → 0 秒（整数）


class HelloTest(ServerBase):
    def test_wrong_token_and_dev(self):
        a, _ = self.pair()
        ph = self.phone()
        ph.send({"t": "hello", "v": 1, "dev": a["dev"], "token": "0" * 64})
        self.assertEqual(ph.json(), {"t": "no", "why": "token"})
        self.assertTrue(ph.closed())
        ph = self.phone()
        ph.send({"t": "hello", "v": 1, "dev": "0" * 16, "token": a["token"]})
        self.assertEqual(ph.json(), {"t": "no", "why": "token"})
        ph = self.phone()
        ph.send({"t": "hello", "v": 2, "dev": a["dev"], "token": a["token"]})
        self.assertEqual(ph.json(), {"t": "no", "why": "version"})
        ph = self.phone()
        ph.send({"t": "hello", "v": True, "dev": a["dev"], "token": a["token"]})
        self.assertEqual(ph.json(), {"t": "no", "why": "version"})

    def test_probe_ping(self):
        a, _ = self.pair()
        ph = self.hello(a["dev"], a["token"])
        ph.send({"t": "probe"})
        self.assertEqual(ph.json(), {"t": "pong"})
        ph.send({"t": "ping"})
        self.assertEqual(ph.json(), {"t": "pong"})

    def test_bad_frames_after_hello(self):
        a, _ = self.pair()
        ph = self.hello(a["dev"], a["token"])
        ph.send_raw(b"X\x00\x00")
        self.assertTrue(ph.closed())
        ph = self.hello(a["dev"], a["token"])
        ph.send_raw(cb.pack(cb.T_JSON, b'{"t":[1]}'))
        self.assertTrue(ph.closed())
        ph = self.hello(a["dev"], a["token"])
        ph.send_raw(b"A\x07\x81")
        self.assertTrue(ph.closed())

    def test_first_frame_must_be_name(self):
        ph = self.phone()
        ph.send({"t": "ring", "call": "1", "name": "x"})
        self.assertTrue(ph.closed())
        ph = self.phone()
        ph.audio(b"\xff" * 320)
        self.assertTrue(ph.closed())

    def test_devices_remove(self):
        a, main = self.pair()
        main.send_json({"t": "remove", "id": a["dev"]})
        main.wait(lambda m: m.get("t") == "devices" and m["list"] == [])
        ph = self.phone()
        ph.send({"t": "hello", "v": 1, "dev": a["dev"], "token": a["token"]})
        self.assertEqual(ph.json(), {"t": "no", "why": "token"})


class NetFilterTest(ServerBase):
    kw = {"allow_loopback": False}

    def test_loopback_cut_before_handshake(self):
        raw = socket.create_connection(("127.0.0.1", self.srv.port), timeout=3)
        raw.settimeout(3)
        try:
            self.assertEqual(raw.recv(10), b"")   # 何も来ずに閉じる（握手の前）
        except ConnectionError:
            pass
        raw.close()


    def test_local_address_checked(self):
        # 受けた側（この PC）の住所も3つの網の内か見る
        s = self.srv
        self.assertTrue(s.addr_ok("172.16.10.22", "172.16.10.2"))
        self.assertTrue(s.addr_ok("100.64.0.12", "100.64.0.51"))
        self.assertFalse(s.addr_ok("172.16.10.22", "10.0.0.5"))
        self.assertFalse(s.addr_ok("172.16.10.22", "127.0.0.1"))   # --allow-loopback で無い時
        self.assertFalse(s.addr_ok("8.8.8.8", "172.16.10.2"))
        self.assertFalse(s.addr_ok("192.168.1.5", "172.16.10.2"))   # よその私用の網
        s.allow_loopback = True
        self.assertTrue(s.addr_ok("127.0.0.1", "127.0.0.1"))

    def test_wifi_peer_same_24_as_this_pc(self):
        # 公開の既定 wifi: この PC の私用の網の住所（own_lans）と同じ /24 の相手と Tailscale だけ
        cb.use_nets("wifi")
        self.addCleanup(cb.use_nets, TEST_NETS)
        old = cb.own_lans
        cb.own_lans = lambda: (cb.ipaddress.IPv4Address("172.16.5.9"),)
        self.addCleanup(setattr, cb, "own_lans", old)
        s = self.srv
        self.assertTrue(s.addr_ok("172.16.5.20", "172.16.5.9"))
        self.assertTrue(s.addr_ok("100.64.0.12", "100.64.0.51"))
        self.assertFalse(s.addr_ok("172.16.6.20", "172.16.5.9"))    # 別の /24
        self.assertFalse(s.addr_ok("192.168.1.5", "172.16.5.9"))    # よその私用の網
        self.assertFalse(s.addr_ok("8.8.8.8", "172.16.5.9"))        # 外の網
        self.assertFalse(s.addr_ok("172.16.5.20", "127.0.0.1"))
        # 0.5.11（監査）: この PC がほかの口（VPN・仮の網）に別の私用の住所を持っていても、受けた口の /24 でなければ断る（電話の Nets.peerOk と同じ）
        cb.own_lans = lambda: (cb.ipaddress.IPv4Address("192.168.1.5"), cb.ipaddress.IPv4Address("172.20.0.1"))
        self.assertFalse(s.addr_ok("172.20.0.7", "192.168.1.5"))
        self.assertTrue(s.addr_ok("192.168.1.7", "192.168.1.5"))
        self.assertFalse(s.addr_ok("100.64.0.12", "192.168.1.5"))   # Tailscale の相手は Tailscale の口だけ
        self.assertFalse(s.addr_ok("192.168.1.7", "100.64.0.51"))
        self.assertFalse(s.addr_ok("192.168.1.7", "192.168.1.0"))   # 受けた口が網の頭・終わり（.0・.255）


def raw_from(srv, fakes, ip):
    """試験用: 127.0.0.1 から繋ぎ、受け手には ip から来たように見せる（peer_of の差し替え・出元の口で見分ける）。"""
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.bind(("127.0.0.1", 0))
    fakes[s.getsockname()[1]] = ip
    s.settimeout(3)
    s.connect(("127.0.0.1", srv.port))
    return s


def is_cut(s, within):
    """すぐ（within 秒の内に）切られたか。"""
    s.settimeout(within)
    try:
        return s.recv(10) == b""
    except socket.timeout:
        return False
    except ConnectionError:
        return True


class PreauthTest(ServerBase):
    kw = {"name_sec": 1.0}

    def setUp(self):
        super().setUp()
        self.fakes = {}
        self.srv.peer_of = lambda addr: self.fakes.get(addr[1], addr[0])

    def test_per_address(self):
        a = [raw_from(self.srv, self.fakes, "172.16.10.7") for _ in range(3)]
        self.assertTrue(wait_for(lambda: self.srv.preauth_by.get("172.16.10.7") == 3))
        fourth = raw_from(self.srv, self.fakes, "172.16.10.7")
        self.assertTrue(is_cut(fourth, 0.6))   # 同じ住所の4本目はすぐ切られる（名乗りの時間切れより先）
        # 別の住所からの名乗りは通る
        dev, tok = self.srv.devices.add("回線の電話")
        ph = Phone(self.srv.port, self.srv.fp, raw=raw_from(self.srv, self.fakes, "172.16.10.8"))
        self.opened.append(ph)
        ph.send({"t": "hello", "v": 1, "dev": dev, "token": tok})
        self.assertEqual(ph.json(), {"t": "ok", "pc": "TESTPC", "cap": "back"})
        # 名乗らない線は name_sec で切られ、数も戻る
        for s in a + [fourth]:
            self.assertTrue(is_cut(s, 3))
            s.close()
        self.assertTrue(wait_for(lambda: "172.16.10.7" not in self.srv.preauth_by))

    def test_total(self):
        socks = []
        for i in range(16):
            socks.append(raw_from(self.srv, self.fakes, "172.16.10.%d" % (20 + i // 3)))
        self.assertTrue(wait_for(lambda: self.srv.preauth == 16))
        extra = raw_from(self.srv, self.fakes, "172.16.10.99")
        self.assertTrue(is_cut(extra, 0.6))   # 全体の 16 本を越えた
        for s in socks + [extra]:
            s.close()
        self.assertTrue(wait_for(lambda: self.srv.preauth == 0, 4))


class RefuseTest(ServerBase):
    def test_never_locks_out(self):
        # 何回断られても（網の中の誰かが偽の hello を送り続けても）、その後の本物の hello は通る
        dev, tok = self.srv.devices.add("回線の電話")
        for _ in range(30):
            ph = self.phone()
            ph.send({"t": "hello", "v": 1, "dev": "0" * 16, "token": "0" * 64})
            self.assertEqual(ph.json(), {"t": "no", "why": "token"})
            ph.close()
        ph = self.phone()
        ph.send({"t": "hello", "v": 1, "dev": dev, "token": tok})
        self.assertEqual(ph.json(), {"t": "ok", "pc": "TESTPC", "cap": "back"})
        # 記録は同じ住所なら1分に1行
        with open(os.path.join(self.home, "callbridge.log"), encoding="utf-8") as f:
            self.assertEqual(sum(1 for l in f if "断りました" in l), 1)


class CallTest(ServerBase):
    kw = {"dead_sec": 0.8}

    def ring(self, name="山田さん", call="c1"):
        a, main = self.pair()
        ph = self.hello(a["dev"], a["token"])
        page = self.page("ring")
        page.state("idle")
        ph.send({"t": "ring", "call": call, "name": name})
        m = page.state("ringing")
        self.assertEqual(m["name"], name)
        self.assertTrue(self.sound.on)
        self.assertIn("ring", self.win.calls)
        return a, ph, page

    def talk(self):
        a, ph, page = self.ring()
        page.send_json({"t": "answer"})
        self.assertEqual(ph.json(), {"t": "answer"})
        page.state("answering")
        self.assertFalse(self.sound.on)
        ph.send({"t": "active", "call": "c1"})
        page.state("active")
        return a, ph, page

    def talk_back(self, back=60):
        """ring に back（繋ぎ直しを待つ秒・0.5.4）を付けて出て話す。"""
        a, main = self.pair()
        ph = self.hello(a["dev"], a["token"])
        page = self.page("ring")
        page.state("idle")
        ph.send({"t": "ring", "call": "cb1", "name": "LINE・山田", "app": "line", "back": back})
        page.state("ringing")
        page.send_json({"t": "answer"})
        self.assertEqual(ph.json(), {"t": "answer"})
        page.state("answering")
        ph.send({"t": "active", "call": "cb1"})
        page.state("active")
        return a, ph, page

    def test_resume_back(self):
        """繋ぎ直し（0.5.4）: 話している間に線が切れても待ち（away）、同じ着信の resume で話すに戻る。違う着信の resume は gone。"""
        a, ph, page = self.talk_back()
        ph.close()
        m = page.wait(lambda m: m.get("t") == "state" and m.get("away") is True)
        self.assertEqual(m["st"], "active")
        self.assertIsNotNone(self.srv.call)
        bad = self.phone()
        bad.send({"t": "hello", "v": 1, "dev": a["dev"], "token": a["token"], "resume": "other"})
        self.assertEqual(bad.json(), {"t": "no", "why": "gone"})
        ph2 = self.phone()
        ph2.send({"t": "hello", "v": 1, "dev": a["dev"], "token": a["token"], "cap": "cb out back", "resume": "cb1"})
        self.assertEqual(ph2.json(), {"t": "ok", "pc": "TESTPC", "cap": "back"})
        m = page.wait(lambda m: m.get("t") == "state" and m.get("st") == "active" and "away" not in m)
        ph2.audio(b"\xff" * 320)   # 戻った線の音は頁へ
        ph2.send({"t": "ended", "call": "cb1", "why": "end"})
        page.state("ended")
        self.assertIsNone(self.srv.call)

    def test_resume_before_noticed(self):
        """電話が先に線切れに気づいた（PC には古い線がまだ生きて見える）時の resume も通し、古い線は捨てる（査読 致命1）。"""
        a, ph, page = self.talk_back()
        ph2 = self.phone()
        ph2.send({"t": "hello", "v": 1, "dev": a["dev"], "token": a["token"], "cap": "cb out back", "resume": "cb1"})
        self.assertEqual(ph2.json(), {"t": "ok", "pc": "TESTPC", "cap": "back"})
        self.assertTrue(ph.closed())   # 古い線は PC が閉じる
        wait_for(lambda: self.srv.call is not None and self.srv.call.link.sock is not None and not self.srv.call.away)
        time.sleep(0.3)
        self.assertFalse(self.srv.call.away)   # 古い線の終わりで待ちにならない
        ph2.send({"t": "ended", "call": "cb1", "why": "end"})
        page.state("ended")
        # 空の resume は無しと同じ（普通の名乗り）
        ph3 = self.phone()
        ph3.send({"t": "hello", "v": 1, "dev": a["dev"], "token": a["token"], "resume": ""})
        self.assertEqual(ph3.json(), {"t": "ok", "pc": "TESTPC", "cap": "back"})

    def test_resume_timeout_and_cut(self):
        """繋ぎ直しが来なければ待ちの後に lost・待ちの間の［切る］はその場で終える。back の無い着信（SIM）は今まで通りすぐ lost。"""
        old = cb.BACK_SLACK_SEC
        cb.BACK_SLACK_SEC = 0.0
        try:
            a, ph, page = self.talk_back(back=1)
            ph.close()
            page.wait(lambda m: m.get("t") == "state" and m.get("away") is True)
            page.state("lost", timeout=5)
        finally:
            cb.BACK_SLACK_SEC = old
        a2, ph, page = self.talk_back(back=60)
        ph.close()
        page.wait(lambda m: m.get("t") == "state" and m.get("away") is True)
        page.send_json({"t": "cut"})
        page.state("ended")
        self.assertIsNone(self.srv.call)
        ph2 = self.phone()
        ph2.send({"t": "hello", "v": 1, "dev": a2["dev"], "token": a2["token"], "resume": "cb1"})
        self.assertEqual(ph2.json(), {"t": "no", "why": "gone"})
        # back の無い着信は線が切れたらすぐ終わる
        a3, ph3, page3 = self.talk()
        ph3.close()
        page3.state("lost")

    def test_ring_app_mark(self):
        """LINE の印（11/25）: ring の app=line は頁へ渡す・無い／知らない値は渡さない（足すだけの欄）。"""
        a, main = self.pair()
        for app, want in ((None, None), ("line", "line"), ("whatsapp", None)):
            call = "c-%s" % app
            ph = self.hello(a["dev"], a["token"])
            page = self.page("ring")
            page.state("idle")
            ring = {"t": "ring", "call": call, "name": "LINE・山田"}
            if app:
                ring["app"] = app
            ph.send(ring)
            m = page.state("ringing")
            self.assertEqual(m["name"], "LINE・山田")
            self.assertEqual(m.get("app"), want)
            ph.send({"t": "ended", "call": call, "why": "missed"})
            page.state("ended")

    def test_full_flow(self):
        a, ph, page = self.ring()
        # 話す前の音は捨てる
        page.send_bin(struct.pack("<320h", *([1000] * 320)))
        ph.send({"t": "ping"})
        self.assertEqual(ph.json(), {"t": "pong"})
        self.assertFalse(ph.q)
        page.send_json({"t": "answer"})
        self.assertEqual(ph.json(), {"t": "answer"})
        ph.send({"t": "active", "call": "c1"})
        page.state("active")
        # 頁 → 電話
        pcm = struct.pack("<320h", *[int(8000 * ((i % 40) - 20) / 20) for i in range(320)])
        page.send_bin(pcm)
        t, b = ph.frame()
        self.assertEqual(t, cb.T_AUDIO)
        self.assertEqual(b, cb.ulaw_encode(pcm))
        # 電話 → 頁
        u = bytes((i * 7) & 0xFF for i in range(320))
        ph.audio(u)
        self.assertTrue(wait_for(lambda: page.bins))
        self.assertEqual(page.bins[0], cb.ulaw_decode(u))
        self.assertEqual(len(page.bins[0]), 640)
        # 切る → hangup → ended
        page.send_json({"t": "cut"})
        self.assertEqual(ph.json(), {"t": "hangup"})
        ph.send({"t": "ended", "call": "c1", "why": "end"})
        m = page.state("ended")
        self.assertEqual(m["why"], "end")
        self.assertTrue(ph.closed())
        self.assertIsNone(self.srv.call)
        self.assertIn("after_end", self.win.calls)
        # 履歴: この PC で出た（頁へも届く・ファイルにも残る）
        h = page.wait(lambda m: m.get("t") == "history")["list"][0]
        self.assertEqual((h["k"], h["who"]), ("me", "山田さん"))
        self.assertTrue(h["line"])
        self.assertEqual(cb.History(self.srv.history.path).public()[0]["k"], "me")

    def test_reject(self):
        a, ph, page = self.ring()
        page.send_json({"t": "cut"})
        self.assertEqual(ph.json(), {"t": "reject"})
        self.assertFalse(self.sound.on)
        ph.send({"t": "ended", "call": "c1", "why": "rejected"})
        self.assertEqual(page.state("ended")["why"], "rejected")
        self.assertEqual(page.wait(lambda m: m.get("t") == "history")["list"][0]["k"], "rejected")

    def test_taken(self):
        a, ph, page = self.ring()
        ph.send({"t": "taken", "call": "c1", "by": "phone"})
        self.assertEqual(page.state("taken")["by"], "phone")
        self.assertEqual(page.wait(lambda m: m.get("t") == "history")["list"][0]["k"], "phone")
        self.assertFalse(self.sound.on)
        self.assertTrue(ph.closed())
        self.assertIsNone(self.srv.call)

    def test_busy(self):
        a, ph, page = self.ring()
        ph2 = self.hello(a["dev"], a["token"])
        ph2.send({"t": "ring", "call": "c2", "name": "別の人"})
        self.assertEqual(ph2.json(), {"t": "no", "why": "busy"})
        self.assertTrue(ph2.closed())
        self.assertEqual(self.srv.call.name, "山田さん")

    def test_line_cut_while_talking(self):
        a, ph, page = self.talk()
        ph.close()
        page.state("lost")
        self.assertIsNone(self.srv.call)

    def test_silent_line(self):
        a, ph, page = self.talk()
        t0 = time.monotonic()
        page.state("lost", timeout=3)   # dead_sec=0.8 で切れたと見る
        self.assertGreater(time.monotonic() - t0, 0.5)

    def test_page_closed_while_talking(self):
        for rst in (False, True):   # 普通に閉じる（FIN）・落ちた（RST）
            with self.subTest(rst=rst):
                if rst:
                    self.tearDown()
                    self.setUp()
                a, ph, page = self.talk()
                page.close(rst=rst)
                self.assertEqual(ph.json(), {"t": "hangup"})

    def test_stop_while_talking_keeps_phone_call(self):
        # 話している時につむぎを終えても、電話へ hangup を送らない（線が切れるだけ＝電話は切れない・監査 2026-11-23 #6）
        # 止める途中（stopping が立った後）に話している小窓の線が消えた知らせ（ws_gone）が来る並びを、毎回同じに作る
        a, ph, page = self.talk()
        cuts, real = [], self.srv._cut
        self.srv._cut = lambda ws: (cuts.append(ws), real(ws))
        self.srv.stopping = True
        self.srv.ws_gone(self.srv.call.ws)
        self.assertEqual(cuts, [])   # 止める途中は切らない
        self.srv.stopping = False
        self.srv._cut = real
        self.srv.stop()   # その後の本物の stop でも来ない（線が閉じるだけ）
        seen = []
        try:
            while True:
                t, b = ph.frame(3.0)
                if t == cb.T_JSON:
                    seen.append(json.loads(b.decode("utf-8")))
        except (EOFError, ConnectionError, ssl.SSLError, OSError):
            pass
        self.assertNotIn({"t": "hangup"}, seen)

    def test_ring_window_closed_stops_sound(self):
        for rst in (False, True):
            with self.subTest(rst=rst):
                if rst:
                    self.tearDown()
                    self.setUp()
                a, ph, page = self.ring()
                page.close(rst=rst)
                self.assertTrue(wait_for(lambda: not self.sound.on))
                ph.send({"t": "ping"})   # 電話との線は生きている
                self.assertEqual(ph.json(), {"t": "pong"})
                self.assertEqual(self.srv.call.st, "ringing")   # 電話はまだ出られる

    def test_active_after_cut_stays(self):
        # 切るを押した後（hanging・rejecting）に active が来ても話すに戻らない
        a, ph, page = self.ring()
        page.send_json({"t": "cut"})
        self.assertEqual(ph.json(), {"t": "reject"})
        ph.send({"t": "active", "call": "c1"})
        ph.send({"t": "ping"})
        self.assertEqual(ph.json(), {"t": "pong"})
        self.assertEqual(self.srv.call.st, "rejecting")

    def test_removed_device_line_cut(self):
        a, ph, page = self.ring()
        main = self.page("main")
        main.wait(lambda m: m.get("t") == "devices")
        main.send_json({"t": "remove", "id": a["dev"]})
        self.assertTrue(ph.closed())
        page.state("lost")

    def test_page_queue_closed_mid_audio(self):
        # 音を流している最中に頁の列が閉じても電話の線は生きていて、その後の hangup／ended が正しく流れる
        a, ph, page = self.talk()
        ws = self.srv.call.ws
        u = b"\x10" * 320
        for i in range(120):
            ph.audio(u)
            if i == 40:
                ws.close()   # 頁が落ちた（列を空にする）
        for i in range(60):   # 閉じた後も音を受け続ける（古い音を捨てる所を何度も通る）
            ph.audio(u)
        ph.send({"t": "ping"})
        got = []
        while not ({"t": "pong"} in got and {"t": "hangup"} in got):   # 電話の線は生きている・出た頁が消えた＝切る
            got.append(ph.json())
        self.assertEqual(ws.audio, 0)
        ph.send({"t": "ended", "call": "c1", "why": "end"})
        self.assertTrue(ph.closed())
        self.assertIsNone(self.srv.call)
        with open(os.path.join(self.home, "callbridge.log"), encoding="utf-8") as f:
            self.assertNotIn("StopIteration", f.read())

    def test_page_errors_do_not_kill_phone_line(self):
        a, ph, page = self.ring()
        self.srv.windows.after_end = lambda: 1 / 0   # 窓の側が落ちる
        self.srv.push = lambda m: (_ for _ in ()).throw(RuntimeError("push"))
        ph.send({"t": "taken", "call": "c1", "by": "phone"})
        self.assertTrue(ph.closed())   # 頁の側が落ちても finish まで届く（電話の線は正しく閉じる）
        self.assertIsNone(self.srv.call)

    def test_other_call_id_ignored(self):
        a, ph, page = self.ring()
        ph.send({"t": "ended", "call": "zzz", "why": "end"})
        ph.send({"t": "ping"})
        self.assertEqual(ph.json(), {"t": "pong"})
        self.assertEqual(self.srv.call.st, "ringing")


class DeadlineTest(ServerBase):
    """切る・出るの後に電話から ended・taken が来なくても、締め切りで空き、次の着信は鳴る。"""

    def setUp(self):
        super().setUp()
        self.srv.limits = {"ringing": 30.0, "answering": 0.6, "rejecting": 0.6, "hanging": 0.6}
        self.srv.watch_tick = 0.05

    def ring_once(self, dev, tok, call):
        ph = self.hello(dev, tok)
        ph.send({"t": "ring", "call": call, "name": "x"})
        return ph

    def test_reject_then_silent(self):
        a, main = self.pair()
        ph = self.ring_once(a["dev"], a["token"], "c1")
        main.state("ringing")
        main.send_json({"t": "cut"})
        self.assertEqual(ph.json(), {"t": "reject"})
        # 電話は ended を送らず ping だけ送り続ける
        for _ in range(4):
            ph.send({"t": "ping"})
            time.sleep(0.25)
        m = main.wait(lambda m: m.get("t") == "state" and m.get("st") == "ended" and m.get("why") == "timeout")
        self.assertTrue(ph.closed())
        self.assertIsNone(self.srv.call)
        # 次の ring は鳴る（busy にならない）
        ph2 = self.ring_once(a["dev"], a["token"], "c2")
        ph2.send({"t": "ping"})
        self.assertEqual(ph2.json(), {"t": "pong"})
        self.assertEqual(self.srv.call.st, "ringing")
        self.assertEqual(self.srv.call.id, "c2")

    def test_answer_then_silent(self):
        a, main = self.pair()
        ph = self.ring_once(a["dev"], a["token"], "c1")
        main.state("ringing")
        main.send_json({"t": "answer"})
        self.assertEqual(ph.json(), {"t": "answer"})
        main.wait(lambda m: m.get("t") == "state" and m.get("why") == "timeout", 3)
        self.assertTrue(ph.closed())
        self.assertIsNone(self.srv.call)

    def test_ringing_has_no_short_limit(self):
        self.assertEqual(cb.CALL_LIMITS, {"ringing": 180.0, "answering": 45.0, "rejecting": 10.0, "hanging": 10.0})
        self.assertNotIn("active", cb.CALL_LIMITS)   # 話している間は締め切らない（ping で生きているか見る）


class StalledPageTest(ServerBase):
    """読まない頁が居ても、電話の線の糸は待たない。"""

    def test_stalled_page_does_not_block_phone(self):
        dev, tok = self.srv.devices.add("回線の電話")
        ph = self.phone()
        ph.send({"t": "hello", "v": 1, "dev": dev, "token": tok})
        self.assertEqual(ph.json()["t"], "ok")
        other = self.page("main")   # 読み続けるもう1枚
        other.wait(lambda m: m.get("t") == "devices")
        ph.send({"t": "ring", "call": "c1", "name": "x"})
        other.state("ringing")
        # 読まない頁（受けの箱を小さく・読む糸を持たない）が出る
        st = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        st.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 4096)
        st.settimeout(3)
        st.connect(("127.0.0.1", self.srv.ui_port))
        self.addCleanup(st.close)
        st.sendall(("GET /ws?k=%s&w=ring HTTP/1.1\r\nHost: 127.0.0.1:%d\r\nOrigin: http://127.0.0.1:%d\r\nUpgrade: websocket\r\n"
                    "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
                    % (self.srv.k, self.srv.ui_port, self.srv.ui_port)).encode("ascii"))
        head = b""
        while b"\r\n\r\n" not in head:   # 101 を受けてから枠を送る（頭と一緒に読まれて捨てられないよう）
            head += st.recv(1)
        self.assertIn(b" 101 ", head)
        st.sendall(cb.ws_pack(1, b'{"t":"answer"}', mask=os.urandom(4)))
        self.assertEqual(ph.json(), {"t": "answer"})
        ph.send({"t": "active", "call": "c1"})
        other.state("active")
        # 電話から音を大量に（頁へは 1 枠 640 バイト×12000＝7.7MB・Linux の線の箱が育っても読まない頁は受けきれない）
        blob = cb.pack(cb.T_AUDIO, b"\x10" * 320) * 12000
        sender = threading.Thread(target=ph.s.sendall, args=(blob,), daemon=True)
        sender.start()
        sender.join(20)
        self.assertFalse(sender.is_alive(), "電話の線の糸が頁の遅さで止まった（音を受けきれない）")
        for _ in range(3):   # ping に pong が返り続ける
            t0 = time.monotonic()
            ph.send({"t": "ping"})
            self.assertEqual(ph.json(timeout=3), {"t": "pong"})
            self.assertLess(time.monotonic() - t0, 2)
        ph.send({"t": "ended", "call": "c1", "why": "end"})
        other.state("ended")   # もう1枚の頁へ state が届く
        stalled = [w for w in list(self.srv.ws) if w.kind == "ring"]
        self.assertEqual(len(stalled), 1)
        self.assertGreater(stalled[0].dropped, 0)   # 読まない頁への音は捨てられた（積む側は待たなかった）


class QueueTest(unittest.TestCase):
    def test_phone_link_drops_audio_only(self):
        link = cb.PhoneLink(None, None, "0" * 16, "127.0.0.1", cb.Frames())
        link.send_json({"t": "answer"})
        for _ in range(200):
            link.send_audio(b"\xff" * 320)
        link.send_json({"t": "hangup"})
        for _ in range(200):
            link.send_audio(b"\xff" * 320)
        kinds = [f[0] for f in link.out]
        self.assertEqual([cb.jload(f[3:]) for f in link.out if f[0] == cb.T_JSON], [{"t": "answer"}, {"t": "hangup"}])
        self.assertLessEqual(kinds.count(cb.T_AUDIO), cb.PhoneLink.AUDIO_MAX)

    def test_ws_client_counts_reset(self):
        a, b = socket.socketpair()
        self.addCleanup(b.close)
        w = cb.WsClient(a, "ring")
        with w.cv:
            w.audio = cb.WsClient.AUDIO_MAX   # 数がずれていても（列に音が無くても）落ちない
        w.send(2, b"\x00" * 640)
        w.close()
        self.assertEqual((w.audio, w.q, w.open), (0, [], False))
        w.send(2, b"\x00" * 640)   # 閉じた後に積んでも何もしない
        w.send_json({"t": "x"})
        self.assertEqual((w.audio, w.q), (0, []))

    def test_ws_client_drain(self):
        a, b = socket.socketpair()
        self.addCleanup(b.close)
        w = cb.WsClient(a, "ring")
        w.send(8, b"")
        self.assertTrue(w.drain(1))
        w.close()
        b.settimeout(2)
        self.assertEqual(b.recv(10), b"\x88\x00")   # 閉じる枠の返事は close の前に出ている

    def test_ws_client_closes_when_control_overflows(self):
        a, b = socket.socketpair()
        self.addCleanup(a.close)
        self.addCleanup(b.close)
        a.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4096)
        w = cb.WsClient(a, "main")
        for i in range(5000):   # b は読まない
            w.send(2, b"\x00" * 640)
        self.assertLessEqual(w.audio, cb.WsClient.AUDIO_MAX)
        t0 = time.monotonic()
        for i in range(2000):
            w.send_json({"t": "state", "n": i, "pad": "x" * 500})
            if not w.open:
                break
        self.assertFalse(w.open)   # 制御が積めない＝その頁の線を閉じる
        self.assertLess(time.monotonic() - t0, 2)   # 積む側は待たない


class UiGuardTest(ServerBase):
    def req(self, method="GET", path=None, host=None, origin=None, k=None, extra=""):
        port = self.srv.ui_port
        k = self.srv.k if k is None else k
        path = path or "/ring"
        h = "%s %s?k=%s HTTP/1.1\r\nHost: %s\r\n" % (method, path, k, host or "127.0.0.1:%d" % port)
        if origin:
            h += "Origin: %s\r\n" % origin
        if method == "POST":
            h += "Content-Length: 0\r\n"
        return http_raw(port, h + extra + "\r\n")

    def test_page_ok(self):
        code, hd, body = self.req()
        self.assertEqual(code, 200)
        self.assertEqual(hd["cache-control"], "no-store")
        self.assertIn(self.srv.k.encode(), body)
        self.assertNotIn(b"__K__", body)
        self.assertIn(("<title>%s ― 着信</title>" % cb.APP).encode("utf-8"), body)   # 名前は brand.json から
        self.assertEqual(cb.RING_TITLE, cb.APP + " ― 着信")
        for name in ("main", "app.css", "ud.css", "kit.css", "kit.js", "common.js", "ring.js", "main.js", "worklet.js", "washi.svg"):
            code, hd, body = self.req(path="/" + name)
            self.assertEqual(code, 200, name)
        code, hd, body = self.req(path="/main")
        if cb.APP != cb.PAGE_NAME:
            self.assertNotIn(cb.PAGE_NAME.encode("utf-8"), body)   # 頁の中の元の名前は全部、今の名前に替わる
        self.assertIn(("<h1>%s</h1>" % cb.APP).encode("utf-8"), body)
        self.assertIn(("<title>%s</title>" % cb.APP).encode("utf-8"), body)

    def test_page_files_still_work_with_old_receiver(self):
        """頁のファイルの題は元の名前のまま（置き字にしない）。リポジトリが新しくなった後も動いたままの 0.1 の受け手は、
        頁をそのまま出し、窓の題「電話つなぎ ― 着信」で着信の小窓を探して手前に出す＝題が変わると小窓が裏に隠れる。"""
        for name, title in (("ring.html", "<title>電話つなぎ ― 着信</title>"), ("main.html", "<title>電話つなぎ</title>")):
            with open(os.path.join(cb.UI_DIR, name), encoding="utf-8") as f:
                text = f.read()
            self.assertIn(title, text, name)
            self.assertNotIn("__APP__", text, name)
        self.assertEqual(cb.PAGE_NAME, "電話つなぎ")

    def test_stop_closes_own_windows_after_lines(self):
        ring = self.page("ring")
        ring.wait(lambda m: m.get("t") == "hello")
        self.win.handles = [111, 222]
        seen = []
        self.win.close_handles = lambda hs: seen.append((list(hs), self.srv.has_ws("ring"), len(self.srv.links)))
        self.srv.stop()
        self.assertTrue(wait_for(lambda: not ring.open))
        self.assertEqual(seen, [([111, 222], False, 0)])   # 窓を閉じるのは、頁と電話の線を閉じた後
        self.win.open_handles = lambda: 1 / 0   # 窓の側が失敗しても止まる
        self.srv.stop()

    def test_pick_window(self):
        ws = [(1, "Tsumugi - Google 検索 - 個人 - Microsoft Edge"), (2, "Batons"), (3, "Tsumugi"), (4, "Tsumugi ― 着信")]
        self.assertEqual(cb.pick_window(ws, "Tsumugi"), 3)            # 題がちょうどの窓だけ
        self.assertIsNone(cb.pick_window(ws[:2], "Tsumugi"))          # 普通のブラウザの「Tsumugi - …」は拾わない（手前に出さない・閉じない）
        self.assertEqual(cb.pick_window(ws, "Tsumugi ― 着信"), 4)
        self.assertIsNone(cb.pick_window([], "Tsumugi"))

    def test_wait_ignores_lookalike_until_real_window(self):
        """本体の窓がまだ出来ていない間、題の頭が同じだけの普通のブラウザの窓を手前に出さず、本物が出るまで待つ。"""
        w = cb.Windows(self.srv)
        old = (cb.find_window, cb.pick_window)
        seq = [[(1, "Tsumugi - Google 検索 - 個人 - Microsoft Edge")]] * 3 + [[(1, "Tsumugi - Google 検索"), (9, cb.MAIN_TITLE)]]
        cb.find_window = lambda title: old[1](seq.pop(0) if len(seq) > 1 else seq[0], title)
        got = []
        try:
            w._wait(cb.MAIN_TITLE, got.append, sec=5.0)
            self.assertTrue(wait_for(lambda: got == [9]))
        finally:
            cb.find_window = old[0]

    @unittest.skipUnless(os.name == "nt", "窓の口（ctypes.windll）は Windows だけ")
    def test_windows_open_handles_only_connected_pages(self):
        w = cb.Windows(self.srv)
        old = cb.find_window
        asked = []
        cb.find_window = lambda title: asked.append(title) or None
        try:
            self.assertEqual(w.open_handles(), [])
            self.assertEqual(asked, [])   # 頁がつながっていなければ、窓を探しもしない
            p = self.page("main")
            p.wait(lambda m: m.get("t") == "devices")
            self.assertEqual(w.open_handles(), [])
            self.assertEqual(asked, [cb.MAIN_TITLE])   # つながっている頁の窓だけ探す
        finally:
            cb.find_window = old

    def test_icon(self):
        code, hd, body = self.req(path="/icon.svg")   # 窓の印（brand.json の絵）
        self.assertEqual((code, hd["content-type"]), (200, "image/svg+xml"))
        self.assertTrue(body.startswith(b"<svg ") and body.endswith(b"</svg>"))
        self.assertEqual(self.req(path="/icon.svg", k="x")[0], 403)   # 札が要るのは他と同じ
        for page in ("/ring", "/main"):
            self.assertIn(("icon.svg?k=%s" % self.srv.k).encode(), self.req(path=page)[2])

    def test_guards(self):
        port = self.srv.ui_port
        self.assertEqual(self.req(host="localhost:%d" % port)[0], 403)
        self.assertEqual(self.req(host="127.0.0.1")[0], 403)
        self.assertEqual(self.req(k="")[0], 403)
        self.assertEqual(self.req(k="x" * 43)[0], 403)
        self.assertEqual(self.req(origin="http://evil.example")[0], 403)
        self.assertEqual(self.req("POST", "/open")[0], 403)   # Origin 無しの POST
        self.assertEqual(self.req("POST", "/open", origin="http://127.0.0.1:1")[0], 403)
        self.assertEqual(self.req(path="/../callbridge_pc.py")[0], 404)
        self.assertEqual(self.req(path="/qr.py")[0], 404)
        self.assertNotIn("main", self.win.calls)
        code, _, _ = self.req("POST", "/open", origin="http://127.0.0.1:%d" % port)
        self.assertEqual(code, 200)
        self.assertIn("main", self.win.calls)

    def test_ws_guards(self):
        port = self.srv.ui_port
        self.assertEqual(self.page("ring", origin=None).status, 403)
        self.assertEqual(self.page("ring", origin="http://localhost:%d" % port).status, 403)
        bad = Page(port, "nope", "ring")
        self.opened.append(bad)
        self.assertEqual(bad.status, 403)
        self.assertEqual(self.page("ring", host="localhost:%d" % port).status, 403)
        self.assertEqual(self.page("other").status, 400)
        p = self.page("ring")
        self.assertEqual(p.status, 101)
        self.assertIn("Sec-WebSocket-Accept: s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", p.head)   # RFC 6455 の例の値
        p.wait(lambda m: m.get("t") == "hello")

    def test_ws_frames(self):
        p = self.page("ring")
        p.wait(lambda m: m.get("t") == "hello")
        p.s.sendall(cb.ws_pack(9, b"hi", mask=os.urandom(4)))
        p.wait(lambda m: m.get("t") == "__pong__" and m["p"] == "hi")
        # mask の無い枠は切る
        q = self.page("ring")
        q.wait(lambda m: m.get("t") == "hello")
        q.s.sendall(cb.ws_pack(1, b'{"t":"x"}'))
        self.assertTrue(wait_for(lambda: not q.open))
        # 長すぎる枠は切る
        r = self.page("ring")
        r.wait(lambda m: m.get("t") == "hello")
        r.s.sendall(bytes([0x82, 0x80 | 127]) + struct.pack(">Q", 1 << 20) + os.urandom(4))
        self.assertTrue(wait_for(lambda: not r.open))

    def test_status(self):
        code, hd, body = self.req(path="/status")
        self.assertEqual(code, 200)
        d = json.loads(body)
        self.assertEqual(d["devices"], 0)
        self.assertEqual(d["call"], "idle")
        self.assertNotIn(self.srv.k, body.decode())

    def test_ui_json(self):
        with open(os.path.join(self.home, "ui.json"), encoding="utf-8") as f:
            d = json.load(f)
        self.assertEqual(d["k"], self.srv.k)
        self.assertEqual(d["ui_port"], self.srv.ui_port)
        info = cb.ui_info(self.home)
        st = json.loads(cb.ui_call(info, "GET", "/status").decode())
        self.assertEqual(st["port"], self.srv.port)
        cb.ui_call(info, "POST", "/quit")
        self.assertTrue(wait_for(lambda: not os.path.exists(os.path.join(self.home, "ui.json"))))   # 止まったら消える

    def test_ui_limits(self):
        # 頭は全部で ui_head_sec の内（1 字ずつ送っても延びない）
        self.srv.ui_head_sec = 0.6
        s = socket.create_connection(("127.0.0.1", self.srv.ui_port), timeout=3)
        self.addCleanup(s.close)
        t0 = time.monotonic()
        closed = False
        for ch in b"GET /ring?k=":
            try:
                s.sendall(bytes([ch]))
            except OSError:
                closed = True
                break
            time.sleep(0.1)
        if not closed:
            self.assertTrue(is_cut(s, 3))
        self.assertLess(time.monotonic() - t0, 2.5)
        # 同時の線の上限（越えたらすぐ閉じる）
        self.srv.ui_max = 3
        self.srv.ui_head_sec = 5.0
        hold = [socket.create_connection(("127.0.0.1", self.srv.ui_port), timeout=3) for _ in range(3)]
        for h in hold:
            self.addCleanup(h.close)
        self.assertTrue(wait_for(lambda: self.srv.ui_conns == 3))
        extra = socket.create_connection(("127.0.0.1", self.srv.ui_port), timeout=3)
        self.addCleanup(extra.close)
        self.assertTrue(is_cut(extra, 1))

    def test_ws_frame_sent_with_head(self):
        # 握手の頭と同じ送りで届いた枠も読む
        port = self.srv.ui_port
        s = socket.create_connection(("127.0.0.1", port), timeout=3)
        self.addCleanup(s.close)
        s.sendall(("GET /ws?k=%s&w=ring HTTP/1.1\r\nHost: 127.0.0.1:%d\r\nOrigin: http://127.0.0.1:%d\r\nUpgrade: websocket\r\n"
                   "Connection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
                   % (self.srv.k, port, port)).encode("ascii") + cb.ws_pack(9, b"hi", mask=os.urandom(4)))
        head = b""
        while b"\r\n\r\n" not in head:
            head += s.recv(1)
        got = []
        while (10, b"hi") not in got:
            got.append(cb.ws_read(s, need_mask=False))

    def test_exclusive_port(self):
        other = cb.Server(base=new_home(), port=self.srv.port, ui_port=0, bind="127.0.0.1", window=False,
                          sound=FakeSound(), windows=FakeWindows())
        with self.assertRaises(OSError):
            other.start()


class AskPageTest(ServerBase):
    """トレイのメニュー → 本体の窓への用事（電話を足す・マイクとスピーカーを試す）。"""

    @staticmethod
    def is_do(what):
        return lambda m: m.get("t") == "do" and m.get("what") == what

    def no_do(self, page, sec=0.3):
        time.sleep(sec)
        with page.lock:
            self.assertEqual([m for m in page.msgs if m.get("t") == "do"], [])

    def test_open_page_gets_it_now(self):
        main, ring = self.page("main"), self.page("ring")
        main.wait(lambda m: m.get("t") == "devices")
        self.srv.ask_page("pair")
        main.wait(self.is_do("pair"))
        self.no_do(ring, 0.1)   # 着信の小窓には渡さない
        self.assertIsNone(self.srv.todo)

    def test_waits_for_page_then_once(self):
        self.srv.ask_page("mic")
        ring = self.page("ring")
        ring.wait(lambda m: m.get("t") == "hello")
        self.assertIsNotNone(self.srv.todo)   # 小窓が繋がっても渡さず待つ
        main = self.page("main")
        main.wait(self.is_do("mic"))
        with main.lock:
            kinds = [m.get("t") for m in main.msgs]
        self.assertLess(kinds.index("devices"), kinds.index("do"))   # 一覧の後に届く
        second = self.page("main")
        second.wait(lambda m: m.get("t") == "devices")
        self.no_do(second)   # 1回きり

    def test_expires_and_unknown_ignored(self):
        self.srv.TODO_SEC = 0.05
        self.srv.ask_page("pair")
        time.sleep(0.2)
        main = self.page("main")
        main.wait(lambda m: m.get("t") == "devices")
        self.no_do(main)   # 頼んでから時間が経った用事は捨てる
        self.srv.ask_page("quit")
        self.assertIsNone(self.srv.todo)

    def test_windows_main_passes_do(self):
        w = cb.Windows(self.srv)
        launched, waited = [], []
        w._launch = lambda *a: launched.append(a)
        w._wait = lambda title, fn, sec=20.0: waited.append(title)
        w.main("pair")
        w.main("pair")   # 続けて押しても窓は1つ
        self.assertEqual(len(launched), 1)
        self.assertEqual(launched[0][0], "main")
        self.assertEqual(waited, [cb.MAIN_TITLE] * 2)
        self.assertEqual(self.srv.todo[0], "pair")
        w.main()
        self.assertEqual(self.srv.todo[0], "pair")   # 開くだけでは消さない

    def test_seen_set_when_phone_named(self):
        self.assertIsNone(self.srv.seen)
        a, _ = self.pair()
        self.assertTrue(wait_for(lambda: self.srv.seen is not None))   # 返事を送った後に書く
        t0 = self.srv.seen
        self.assertLess(abs(t0 - time.time()), 5)
        bad = self.phone()
        bad.send({"t": "hello", "v": 1, "dev": a["dev"], "token": "0" * 64})
        self.assertEqual(bad.json()["t"], "no")
        self.assertEqual(self.srv.seen, t0)   # 断った名乗りでは変えない
        time.sleep(0.02)
        self.hello(a["dev"], a["token"])
        self.assertTrue(wait_for(lambda: self.srv.seen > t0))


class StatusTest(ServerBase):
    """窓の帯の材料 status＝{t, kind, hint, phones, net}。中身はトレイの印と同じ判定（tray.view）。
    頁がつないだ直後と、変わった時（電話の数・着信の様子・網）にだけ送る。通話の state は今までどおり。"""

    @staticmethod
    def is_status(**kw):
        return lambda m: m.get("t") == "status" and all(m.get(k) == v for k, v in kw.items())

    def statuses(self, page):
        with page.lock:
            return [m for m in page.msgs if m.get("t") == "status"]

    def test_sent_right_after_connect_with_same_judgement_as_tray(self):
        import tray
        main = self.page("main")
        m = main.wait(self.is_status())
        self.assertEqual(sorted(m), ["hint", "kind", "net", "phones", "t"])
        self.assertEqual((m["kind"], m["phones"], m["net"]), ("nophone", 0, True))
        self.assertEqual((m["kind"], m["hint"]), tray.view({"call": None, "phones": 0, "net": True}, cb.APP))
        # 順は hello → state → status → devices（今までの送りに足しただけ・state は変えない）
        with main.lock:
            order = [x["t"] for x in main.msgs]
        self.assertEqual(order[:4], ["hello", "state", "status", "devices"])
        self.assertEqual(main.wait(lambda x: x.get("t") == "state"), {"t": "state", "st": "idle"})
        ring = self.page("ring")   # 小窓にも送る
        ring.wait(self.is_status(kind="nophone"))

    def test_follows_phones_call_and_net(self):
        main = self.page("main")
        main.wait(self.is_status(kind="nophone"))
        a, pmain = self.pair("TEL-A")
        m = main.wait(self.is_status(kind="idle", phones=1))
        self.assertIn("待ち受け中", m["hint"])
        n = len(self.statuses(main))
        self.srv.push_status()   # 変わっていなければ送り直さない
        time.sleep(0.2)
        self.assertEqual(len(self.statuses(main)), n)
        # 網の外（トレイが調べた結果を受け手へ渡す）
        self.srv.net_ok = False
        self.srv.push_status()
        m = main.wait(self.is_status(kind="offline", net=False))
        self.assertIn("電話から届きません", m["hint"])
        self.srv.net_ok = True
        self.srv.push_status()
        self.assertTrue(wait_for(lambda: self.statuses(main)[-1]["kind"] == "idle"))   # 最後に届いた物が「待ち受け中」へ戻った
        # 着信 → 通話中 → 終わり
        ph = self.hello(a["dev"], a["token"])
        ph.send({"t": "ring", "call": "c1", "name": "山田さん"})
        m = main.wait(self.is_status(kind="ringing"))
        self.assertIn("山田さん", m["hint"])
        main.wait(lambda m: m.get("t") == "state" and m.get("st") == "ringing")   # 通話の state も今までどおり届く
        # 電話を削除（頁から remove）→ 数が減って「電話なし」へ
        ph.send({"t": "ended", "call": "c1", "why": "end"})
        main.wait(self.is_status(kind="idle", phones=1))
        main.send_json({"t": "remove", "id": a["dev"]})
        main.wait(self.is_status(kind="nophone", phones=0))

    def test_status_failure_does_not_stop_ring(self):
        """status の組み立てが例外を出しても、着信の小窓は開き state は送られる（通話の道を止めない）。"""
        a, main = self.pair("TEL-A")
        ph = self.hello(a["dev"], a["token"])
        page = self.page("ring")
        page.state("idle")

        def boom():
            raise RuntimeError("status 失敗")
        self.srv.status_msg = boom
        ph.send({"t": "ring", "call": "c1", "name": "山田さん"})
        page.state("ringing")
        self.assertIn("ring", self.win.calls)   # 小窓が開く
        self.assertTrue(self.sound.on)
        page.send_json({"t": "answer"})
        self.assertEqual(ph.json(), {"t": "answer"})
        page.state("answering")
        ph.send({"t": "active", "call": "c1"})
        page.state("active")
        # 頁がつながる時の status も失敗で止まらない（hello・state・devices は届く）
        main2 = self.page("main")
        main2.wait(lambda m: m.get("t") == "history")

    def test_tray_check_net_pushes_to_page(self):
        import tray
        main = self.page("main")
        main.wait(self.is_status(kind="nophone"))
        self.srv.devices.add("TEL-A")
        self.srv.addrs = []   # 許した網のアドレスが無い＝電話から届かない
        t = tray.Tray(self.srv, types.SimpleNamespace(), cb.APP, net_thread=False)
        t.check_net()
        self.assertFalse(self.srv.net_ok)
        main.wait(self.is_status(kind="offline", phones=1, net=False))


class WindowSizeTest(unittest.TestCase):
    def test_ring_window_is_tall_enough_for_two_button_rows(self):
        """着信の小窓の大きさ（帯・回線のピル・名前・「出る」64・「切る」56 が収まる）。本体の窓は日常の 560×720。"""
        seen = []
        old = cb.work_area
        cb.work_area = lambda: (0, 0, 1920, 1040)
        self.addCleanup(setattr, cb, "work_area", old)
        srv = types.SimpleNamespace(call=None, has_ws=lambda k: False, ask_page=lambda w: None)
        w = cb.Windows(srv)
        w._launch = lambda path, ww, hh, x, y: seen.append((path, ww, hh))
        w._wait = lambda *a, **k: None
        w.ring()
        w.main()
        self.assertEqual(seen, [("ring", 380, 320), ("main", 560, 720)])


class SecondInstanceTest(ServerBase):
    """二重に起きない・止めてから起こす。"""

    def env_home(self):
        old = os.environ.get("CALLBRIDGE_HOME")
        os.environ["CALLBRIDGE_HOME"] = self.home

        def back():
            if old is None:
                os.environ.pop("CALLBRIDGE_HOME", None)
            else:
                os.environ["CALLBRIDGE_HOME"] = old
        self.addCleanup(back)

    def test_open_running(self):
        self.assertTrue(cb.open_running(self.srv.port, self.home, wait=1))
        self.assertEqual(self.win.calls, ["main"])
        t0 = time.monotonic()
        self.assertFalse(cb.open_running(self.srv.port + 1, self.home, wait=0.4))   # 口が違う受け手は開かない
        self.assertFalse(cb.open_running(self.srv.port, new_home(), wait=0.4))      # 動いていない
        self.assertLess(time.monotonic() - t0, 3)
        self.assertEqual(self.win.calls, ["main"])

    def test_second_serve_opens_first_and_ends(self):
        self.env_home()
        a = types.SimpleNamespace(port=self.srv.port, ui_port=0, bind="127.0.0.1", no_window=False, no_tray=True,
                                  allow_loopback=True)
        self.assertEqual(cb.cmd_serve(a), 0)
        self.assertEqual(self.win.calls, ["main"])
        self.assertFalse(self.srv.stopping)
        self.assertEqual(cb.ui_info(self.home)["k"], self.srv.k)   # 1つ目の ui.json を書き換えていない
        a.no_window = True   # 試験用の形（窓なし）では開かせない
        self.assertEqual(cb.cmd_serve(a), 1)
        self.assertEqual(self.win.calls, ["main"])

    def test_stop_running_waits_for_port(self):
        ui = self.srv.ui_port
        self.assertTrue(cb.port_busy(ui))
        self.assertTrue(cb.stop_running(self.home, wait=5))
        self.assertTrue(self.srv.stopping)
        self.assertFalse(cb.port_busy(ui))
        self.assertTrue(cb.stop_running(self.home, wait=1))   # もう動いていない
        self.assertTrue(cb.stop_running(new_home(), wait=1))

    def test_stop_running_reports_stuck(self):
        self.srv.stop = lambda: None   # /quit を受けても止まらない受け手
        self.assertFalse(cb.stop_running(self.home, wait=0.6))
        del self.srv.stop

    def test_restart(self):
        calls, out = [], []
        old = (cb.no_screen, cb.stop_running, cb.spawn_serve, cb.running)
        self.addCleanup(lambda: [setattr(cb, n, f) for n, f in zip(("no_screen", "stop_running", "spawn_serve", "running"), old)])
        cb.spawn_serve = lambda: calls.append("spawn")
        st = {"version": cb.VERSION, "port": 18780, "devices": 2, "call": "active"}
        cb.running = lambda base=None: st
        cb.stop_running = lambda base=None, wait=10.0: calls.append("stop") or True
        cb.no_screen = lambda sid=None: False
        for busy in ("ringing", "answering", "active", "hanging"):   # 着信・通話の最中は止めない（電話を切らない）
            st["call"] = busy
            self.assertEqual(cb.cmd_restart(out.append), 1)
            self.assertIn("最中", out[-1])
        self.assertEqual(calls, [])
        st["call"] = "idle"
        cb.stop_running = lambda base=None, wait=10.0: calls.append("stop") or True
        cb.no_screen = lambda sid=None: True   # 画面の無い裏からは、止める前に断る
        self.assertEqual(cb.cmd_restart(out.append), 1)
        self.assertEqual(calls, [])
        self.assertIn("画面の無い裏", out[-1])
        cb.no_screen = lambda sid=None: False
        self.assertEqual(cb.cmd_restart(out.append), 0)
        self.assertEqual(calls, ["stop", "spawn"])
        self.assertIn("起こし直しました（版 %s" % cb.VERSION, out[-1])
        calls.clear()
        cb.stop_running = lambda base=None, wait=10.0: False   # 前のが止まらない時は起こさない
        self.assertEqual(cb.cmd_restart(out.append), 1)
        self.assertEqual(calls, [])

    def test_no_screen(self):
        self.assertTrue(old_no_screen(0))
        self.assertFalse(old_no_screen(1))
        self.assertFalse(old_no_screen(3))

    def test_in_call(self):
        self.assertFalse(cb.in_call(self.home))        # 動いていて着信なし
        self.assertFalse(cb.in_call(new_home()))       # 動いていない
        self.srv.call = types.SimpleNamespace(st="ringing", name="x", link=None, at=time.monotonic(), ws=None)
        try:
            self.assertTrue(cb.in_call(self.home))
        finally:
            self.srv.call = None


old_no_screen = cb.no_screen


class InstallTest(unittest.TestCase):
    def test_shortcut_icon_and_old_names(self):
        s = cb.shortcut_script("C:/D/Tsumugi.lnk", "C:/P/pythonw.exe", "C:/H/app.ico")
        self.assertIn("$s.IconLocation = 'C:/H/app.ico'; $s.Save()", s)
        self.assertIn("$s.Description = '%s（" % cb.APP, s)
        self.assertNotIn("IconLocation", cb.shortcut_script("C:/D/Tsumugi.lnk", "C:/P/pythonw.exe"))
        with self.assertRaises(SystemExit):
            cb.shortcut_script("C:/D/Tsumugi.lnk", "C:/P/pythonw.exe", "C:/H/a'b.ico")
        # ui/tsumugi.ico（B2 立体アイコン・16〜256 の7つ・256 は表で 0）があればその中身、無ければ brand.json から組んだ6つ
        ico = cb.shortcut_ico()
        p = os.path.join(cb.HERE, "ui", "tsumugi.ico")
        if os.path.isfile(p):
            with open(p, "rb") as f:
                self.assertEqual(ico, f.read())
            self.assertEqual(struct.unpack("<HHH", ico[:6]), (0, 1, 7))
            self.assertEqual([ico[6 + 16 * i] for i in range(7)], [16, 24, 32, 48, 64, 128, 0])
        home = cb.HERE
        try:
            cb.HERE = tempfile.mkdtemp()
            ico = cb.shortcut_ico()
        finally:
            shutil.rmtree(cb.HERE, ignore_errors=True)
            cb.HERE = home
        self.assertEqual(struct.unpack("<HHH", ico[:6]), (0, 1, 6))
        self.assertEqual([ico[6 + 16 * i] for i in range(6)], [16, 24, 32, 48, 64, 128])
        self.assertEqual(cb.SHORTCUT, cb.APP + ".lnk")
        old = cb.BRAND.get("old_names")
        cb.BRAND["old_names"] = ["電話つなぎ", cb.APP]
        try:
            self.assertEqual([os.path.basename(p) for p in cb.old_shortcuts()], ["電話つなぎ.lnk"])   # 今の名前の近道は消さない
        finally:
            cb.BRAND["old_names"] = old

    def test_broken_brand_falls_back(self):
        old = cb.brand.load
        cb.brand.load = lambda: (_ for _ in ()).throw(ValueError("x"))
        try:
            b = cb.load_brand()
        finally:
            cb.brand.load = old
        self.assertEqual(b["name"], "電話つなぎ")
        self.assertIn("ValueError", b["error"])
        cb.brand.check_glyph(b["glyph"])

    def test_code_stamp(self):
        d = tempfile.mkdtemp(dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, d, True)
        pc = os.path.join(d, "pc")
        os.makedirs(pc)

        def put(name, text):
            with open(os.path.join(d, name), "w") as f:
                f.write(text)
        put("pc/a.py", "x = 1")
        self.assertIsNone(cb.code_stamp(pc))             # brand.json が読めない＝分からない（新しい版とは見ない）
        put("brand.json", "{}")
        s0 = cb.code_stamp(pc)
        put("pc/test_a.py", "t = 1")
        self.assertEqual(cb.code_stamp(pc), s0)          # 試験のファイルは見ない
        put("brand.json", "{ }")
        s1 = cb.code_stamp(pc)
        self.assertNotEqual(s1, s0)
        put("pc/a.py", "x = 2")
        self.assertNotEqual(cb.code_stamp(pc), s1)

    def test_code_loads(self):
        self.assertTrue(cb.code_loads())
        d = tempfile.mkdtemp(dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, d, True)
        with open(os.path.join(d, "callbridge_pc.py"), "w") as f:
            f.write("import no_such_part_xyz")           # 字は正しいが部品が無い
        self.assertFalse(cb.code_loads(d))

    def test_code_watch(self):
        st = {"stamp": "A", "busy": False, "loads": True, "stop": False, "settled": None}
        logs, spawned = [], []

        def settle():
            if st["settled"]:
                st["stamp"] = st["settled"]
        w = cb.CodeWatch(logs.append, stamp=lambda: st["stamp"], loads=lambda: st["loads"], busy=lambda: st["busy"],
                         spawn=lambda: spawned.append(st["stamp"]), stopping=lambda: st["stop"], settle=settle)
        self.assertFalse(w.check())                      # 変わっていない
        st["stamp"] = None
        self.assertFalse(w.check())                      # 読めない間は何もしない
        st.update(stamp="B", settled="C")
        self.assertFalse(w.check())                      # 取り込みの途中（待つ間に変わった）
        st.update(settled=None, busy=True)
        self.assertFalse(w.check())                      # 通話中
        st.update(busy=False, stop=True)
        self.assertFalse(w.check())                      # 手で終わる途中
        st.update(stop=False, loads=False)
        self.assertFalse(w.check())
        self.assertFalse(w.check())                      # 読み込めない版（記録は1回だけ）
        self.assertEqual(spawned, [])
        self.assertEqual(sum("読み込めません" in l for l in logs), 1)
        st["loads"] = True
        self.assertTrue(w.check())
        self.assertTrue(w.check())                       # 断られて生き残っていたら次もまた打つ
        self.assertEqual(spawned, ["C", "C"])

    def test_net_warnings_japanese_alias_and_stale_wifi(self):
        def warn(text):
            return cb.net_warnings(runner=lambda cmd, timeout=30, input=None: (0, text))
        # 出力は UTF-8 で受ける（口の名前が日本語でも化けない）・住所の状態も読む
        self.assertIn("[Console]::OutputEncoding=[Text.Encoding]::UTF8", cb.PS_NET)
        self.assertIn("$_.AddressState", cb.PS_NET)
        # 2026-12-18 に起きた形: Wi-Fi の子機が「イーサネット」の名前で Private・切れた Wi-Fi の口に古い住所が Deprecated で残る
        self.assertEqual(warn("172.16.10.101|イーサネット|Private|Preferred\n"
                              "172.16.10.26|Wi-Fi||Deprecated\n"
                              "100.64.0.51|Tailscale|Private|Preferred\n"
                              "169.254.9.91|Wi-Fi 2||Tentative\n"), [])
        # 口の名前が日本語で Public なら、その名前のまま知らせる
        w = warn("172.16.10.101|イーサネット|Public|Preferred\n172.16.10.26|Wi-Fi||Deprecated\n")
        self.assertEqual(len(w), 1)
        self.assertIn("イーサネット（172.16.10.101）", w[0])
        # 使っている住所で網の種類が読めない時は今までどおり「不明」
        self.assertIn("不明", warn("172.16.10.101|イーサネット||Preferred\n")[0])
        # 3つ区切り（前の形）もそのまま読む
        self.assertEqual(len(warn("172.16.10.101|イーサネット|Public\n")), 1)

    @unittest.skipUnless(os.name == "nt", "pythonw.exe の道の形は Windows だけ")
    def test_dry_run(self):
        calls, out = [], []

        def runner(cmd, timeout=30, input=None):
            calls.append(cmd)
            return 0, "172.16.100.4|イーサネット|Public\n100.64.0.51|Tailscale|Public\n127.0.0.1|Loopback|\n"
        a = types.SimpleNamespace(dry_run=True, firewall_only=False)
        old = os.environ.get("CALLBRIDGE_HOME")
        os.environ["CALLBRIDGE_HOME"] = new_home()
        try:
            rc = cb.cmd_install(a, runner=runner, out=out.append)
        finally:
            if old is None:
                os.environ.pop("CALLBRIDGE_HOME")
            else:
                os.environ["CALLBRIDGE_HOME"] = old
        text = "\n".join(out)
        self.assertEqual(rc, 0)
        self.assertIn("--dry-run", text)
        self.assertIn("callbridge Tailscale", text)
        self.assertIn("callbridge LAN", text)
        self.assertIn("LAN からは届かない", text)
        self.assertEqual(sum(1 for l in out if "LAN からは届かない" in l), 1)   # Tailscale の網は数えない
        self.assertIn(cb.RUN_NAME, text)
        # 走らせたのは網の調べ（読むだけ）だけ
        self.assertEqual(len(calls), 1)
        self.assertNotIn("New-NetFirewallRule", " ".join(calls[0]))
        self.assertIn("管理者の許しの窓が1回出ます" if not cb.is_admin() else "4. 防火壁の規則2本", text)
        self.assertIn("デスクトップに「%s」" % cb.APP, text)
        # 版を上げる時の入れ直し（防火壁に触らない）
        out.clear()
        os.environ["CALLBRIDGE_HOME"] = new_home()
        try:
            a = types.SimpleNamespace(dry_run=True, firewall_only=False, keep_firewall=True)
            self.assertEqual(cb.cmd_install(a, runner=runner, out=out.append), 0)
        finally:
            if old is None:
                os.environ.pop("CALLBRIDGE_HOME")
            else:
                os.environ["CALLBRIDGE_HOME"] = old
        self.assertIn("4. 防火壁の規則はそのまま", "\n".join(out))
        self.assertNotIn("管理者の許しの窓", "\n".join(out[:-1]))

    def test_firewall_script(self):
        s = cb.firewall_script("C:/Users/x/AppData/Local/Python/pythoncore-3.14-64/pythonw.exe")
        self.assertIn("-LocalPort 18780", s)
        self.assertIn("-RemoteAddress 100.64.0.0/10 -InterfaceAlias Tailscale", s)
        self.assertIn("-RemoteAddress 172.16.10.0/24,172.16.100.0/24 -Profile Private", s)
        self.assertIn("-Program 'C:\\Users\\x\\AppData\\Local\\Python\\pythoncore-3.14-64\\pythonw.exe'", s)
        for bad in ("C:/x/python.exe", "C:/x'y/pythonw.exe", "C:/x;y/pythonw.exe", "pythonw.exe"):
            with self.assertRaises(SystemExit):
                cb.firewall_script(bad)

    def test_run_value_and_shortcut(self):
        v = cb.run_value("C:/P/pythonw.exe")
        self.assertTrue(v.startswith('"C:/P/pythonw.exe" "') and v.endswith('callbridge_pc.py" serve'))
        s = cb.shortcut_script("C:/D/電話つなぎ.lnk", "C:/P/pythonw.exe")
        self.assertIn("callbridge_pc.py\" open", s)
        e = cb.elevate_script("install --firewall-only")
        self.assertIn("-Verb RunAs", e)
        self.assertIn("install --firewall-only", e)
        # PowerShell に入れる道: 引用符（Unicode の ‘ ’ ‚ ‛ も）・記号は断る
        for bad in ("C:/D/x'y.lnk", "C:/D/x‘y.lnk", "C:/D/x’y.lnk", "C:/D/x‚y.lnk", "C:/D/x‛y.lnk", "C:/D/x$y.lnk",
                    "C:/D/x;y.lnk", 'C:/D/x"y.lnk', "C:/D/x`y.lnk"):
            with self.assertRaises(SystemExit, msg=bad):
                cb.shortcut_script(bad, "C:/P/pythonw.exe")
            with self.assertRaises(SystemExit, msg=bad):
                cb.shortcut_script("C:/D/a.lnk", bad)
        with self.assertRaises(SystemExit):
            cb.elevate_script("install; rm")

    @unittest.skipUnless(os.name == "nt", "cmd.exe は Windows だけ")
    def test_install_bat_picks_newest(self):
        d = tempfile.mkdtemp(prefix="cbbat-", dir=TMP_ROOT)
        for v in ("3.9-64", "3.14-64", "3.10-32", "3.13-64", "3.15-32", "3.16t-64", "3.x-64", "3.17-64-extra", "x-64"):
            os.makedirs(os.path.join(d, "Python", "pythoncore-" + v))
            open(os.path.join(d, "Python", "pythoncore-" + v, "python.exe"), "wb").close()
        os.makedirs(os.path.join(d, "Python", "pythoncore-3.15-64"))   # python.exe の無い物は選ばない
        p = subprocess.run(["cmd", "/c", os.path.join(HERE, "install.bat"), "--which"], capture_output=True, text=True,
                           env=dict(os.environ, LOCALAPPDATA=d), timeout=30)
        self.assertTrue(p.stdout.strip().endswith("pythoncore-3.14-64\\python.exe"), p.stdout)

    def test_install_bat(self):
        with open(os.path.join(HERE, "install.bat"), "rb") as f:
            b = f.read()
        self.assertTrue(all(c < 128 for c in b))
        self.assertNotIn(b"\n", b.replace(b"\r\n", b""))
        self.assertIn(b'cd /d "%~dp0"', b)
        self.assertIn(b"callbridge_pc.py install", b)
        self.assertIn(b"pause", b)


class DevicesTest(unittest.TestCase):
    def test_store(self):
        d = new_home()
        p = os.path.join(d, "devices.json")
        ds = cb.Devices(p)
        dev, tok = ds.add("回線の電話\x00\n")
        self.assertEqual(ds.public()[0]["name"], "回線の電話")
        self.assertIsNotNone(cb.Devices(p).check(dev, tok))
        self.assertIsNone(cb.Devices(p).check(dev, "0" * 64))
        self.assertIsNone(cb.Devices(p).check(dev, tok.upper()))
        self.assertIsNone(cb.Devices(p).check(dev, 5))
        with open(p, "w", encoding="utf-8") as f:
            f.write('[{"id":"zz","name":"x","sha":"1"}, 5]')
        self.assertEqual(cb.Devices(p).count(), 0)

    def test_broken_file_moved_aside(self):
        d = new_home()
        p = os.path.join(d, "devices.json")
        with open(p, "w", encoding="utf-8") as f:
            f.write('[{"id": 壊れた')
        logged = []
        ds = cb.Devices(p, logged.append)
        self.assertEqual(ds.count(), 0)
        self.assertFalse(os.path.exists(p))
        bad = [n for n in os.listdir(d) if n.startswith("devices.json.bad-")]
        self.assertEqual(len(bad), 1)
        with open(os.path.join(d, bad[0]), encoding="utf-8") as f:
            self.assertIn("壊れた", f.read())   # 中身は残る
        self.assertTrue(any("退避" in l for l in logged))
        ds.add("回線の電話")   # 空から始めて書ける
        self.assertEqual(cb.Devices(p).count(), 1)

    def test_unreadable_is_not_moved(self):
        # 開けない（一時的な許しの失敗など）＝退避しない・空で上書きしない・受け手は起きない
        d = new_home()
        p = os.path.join(d, "devices.json")
        os.makedirs(p)   # ディレクトリ＝開くと OSError（Windows は PermissionError・Linux は IsADirectoryError）
        logged = []
        with self.assertRaises(cb.DevicesUnreadable):
            cb.Devices(p, logged.append, wait=0.01)
        self.assertTrue(os.path.isdir(p))
        self.assertEqual([n for n in os.listdir(d) if ".bad-" in n], [])
        self.assertTrue(any("起きずに終わります" in l for l in logged))
        self.assertEqual(cb.Devices(p, readonly=True).count(), 0)   # 読むだけの時は落ちず空に見えるだけ

    def test_readonly_never_moves(self):
        d = new_home()
        p = os.path.join(d, "devices.json")
        with open(p, "w", encoding="utf-8") as f:
            f.write("{壊れ")
        self.assertEqual(cb.Devices(p, readonly=True).count(), 0)
        self.assertTrue(os.path.isfile(p))
        with self.assertRaises(RuntimeError):
            cb.Devices(p, readonly=True).add("x")
        # status も読むだけ
        old = os.environ.get("CALLBRIDGE_HOME")
        os.environ["CALLBRIDGE_HOME"] = d
        try:
            cb.cmd_status()
        finally:
            if old is None:
                os.environ.pop("CALLBRIDGE_HOME")
            else:
                os.environ["CALLBRIDGE_HOME"] = old
        with open(p, encoding="utf-8") as f:
            self.assertEqual(f.read(), "{壊れ")
        self.assertEqual([n for n in os.listdir(d) if ".bad-" in n], [])


class CertTest(unittest.TestCase):
    def test_both_present_never_remade(self):
        d = new_home()
        calls = []
        fp = cb.ensure_cert(d, runner=lambda *a, **k: calls.append(a) or (0, ""))
        self.assertEqual(calls, [])
        self.assertEqual(fp, cb.cert_fp(os.path.join(d, "cert.pem")))

    def test_half_missing_remade_and_logged(self):
        d = new_home()
        old = cb.cert_fp(os.path.join(d, "cert.pem"))
        os.remove(os.path.join(d, "cert-key.pem"))
        logged = []
        fp = cb.ensure_cert(d, log=logged.append)
        self.assertNotEqual(fp, old)
        self.assertEqual(logged, ["証明書を作り直しました＝電話の足し直しが要ります"])

    def test_openssl_order(self):
        old = {k: os.environ.get(k) for k in ("ProgramFiles", "LOCALAPPDATA")}
        os.environ["ProgramFiles"] = "C:/PF"
        os.environ["LOCALAPPDATA"] = "C:/LA"
        try:
            c = [x.replace("\\", "/") for x in cb.openssl_candidates()]
        finally:
            for k, v in old.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v
        self.assertEqual(c[0], "C:/PF/Git/mingw64/bin/openssl.exe")
        self.assertEqual(c[1], "C:/LA/Programs/Git/mingw64/bin/openssl.exe")
        self.assertEqual(c[-1], "C:/PF/Git/usr/bin/openssl.exe")
        self.assertEqual(cb.is_msys("C:/PF/Git/usr/bin/openssl.exe"), os.name == "nt")
        self.assertFalse(cb.is_msys("C:/PF/Git/mingw64/bin/openssl.exe"))

    def test_msys_gets_no_pathconv(self):
        d = tempfile.mkdtemp(prefix="cbmsys-", dir=TMP_ROOT)
        seen = {}

        def runner(cmd, timeout=30, input=None, env=None):
            seen["env"] = env
            return 1, "no"
        with self.assertRaises(SystemExit):
            cb.ensure_cert(d, runner=runner, openssl="C:/PF/Git/usr/bin/openssl.exe")
        if os.name == "nt":
            self.assertEqual(seen["env"]["MSYS_NO_PATHCONV"], "1")
        else:
            self.assertIsNone(seen["env"])


class ServeStartTest(unittest.TestCase):
    def test_start_failure_logged(self):
        d = tempfile.mkdtemp(prefix="cbfail-", dir=TMP_ROOT)
        old = {k: os.environ.get(k) for k in ("CALLBRIDGE_HOME", "PATH", "ProgramFiles", "LOCALAPPDATA")}
        os.environ.update({"CALLBRIDGE_HOME": d, "PATH": d, "ProgramFiles": d, "LOCALAPPDATA": d})   # openssl が見つからない
        try:
            a = types.SimpleNamespace(port=0, ui_port=0, bind="127.0.0.1", no_window=True, allow_loopback=True)
            self.assertEqual(cb.cmd_serve(a), 1)
        finally:
            for k, v in old.items():
                if v is None:
                    os.environ.pop(k, None)
                else:
                    os.environ[k] = v
        with open(os.path.join(d, "callbridge.log"), encoding="utf-8") as f:
            self.assertIn("起きられませんでした", f.read())

    def test_mismatched_cert_logged(self):
        d = new_home()
        other = tempfile.mkdtemp(prefix="cbcert2-", dir=TMP_ROOT)
        cb.ensure_cert(other)
        shutil.copy(os.path.join(other, "cert-key.pem"), os.path.join(d, "cert-key.pem"))   # 組が合わない
        old = os.environ.get("CALLBRIDGE_HOME")
        os.environ["CALLBRIDGE_HOME"] = d
        try:
            a = types.SimpleNamespace(port=0, ui_port=0, bind="127.0.0.1", no_window=True, allow_loopback=True)
            self.assertEqual(cb.cmd_serve(a), 1)
        finally:
            if old is None:
                os.environ.pop("CALLBRIDGE_HOME")
            else:
                os.environ["CALLBRIDGE_HOME"] = old
        with open(os.path.join(d, "callbridge.log"), encoding="utf-8") as f:
            text = f.read()
        self.assertIn("証明書が壊れています", text)
        self.assertNotIn("もう動いているかも", text)


class RingUiTest(unittest.TestCase):
    """after_end の控えタイマー（頁が window.close できなかった時の控え）。
    着信小窓の頁そのものの動き（閉じる秒数・色・畳み方）は test_ui_playwright.py の UiTest.test_ring_*（本物の頁を動かす）。"""

    def _fake_timers(self):
        made = []
        old_timer = cb.threading.Timer

        class T:
            def __init__(self, sec, fn):
                self.sec, self.fn, self.daemon, self.cancelled, self.started = sec, fn, False, False, False
                made.append(self)

            def start(self):
                self.started = True

            def cancel(self):
                self.cancelled = True

        cb.threading.Timer = T
        self.addCleanup(setattr, cb.threading, "Timer", old_timer)
        return made

    def test_after_end_delay_is_7_5_and_past_long_close(self):
        made = self._fake_timers()
        w = cb.Windows(types.SimpleNamespace(call=None))
        w.after_end()
        self.assertEqual(len(made), 1)
        self.assertTrue(made[0].started and made[0].daemon)
        self.assertEqual(made[0].sec, 7.5)   # 頁の長い案内 6 秒（ring.js）より後・変えたら落ちる

    def test_after_end_replaces_pending_timer(self):
        made = self._fake_timers()
        w = cb.Windows(types.SimpleNamespace(call=None))
        w.after_end()
        w.after_end()
        self.assertTrue(made[0].cancelled)
        self.assertFalse(made[1].cancelled)

    def test_new_ring_cancels_end_timer(self):
        made = self._fake_timers()
        srv = types.SimpleNamespace(call=None, has_ws=lambda k: True)
        w = cb.Windows(srv)
        w._wait = lambda *a, **k: None
        w.after_end()
        w.ring()
        self.assertTrue(made[0].cancelled)
        self.assertIsNone(w._end_timer)


if __name__ == "__main__":
    unittest.main()
