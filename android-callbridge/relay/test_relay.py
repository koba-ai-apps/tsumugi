"""relay.py の試験（中継を 127.0.0.1 の空いている口に起こし、試験の中の小さな受け手と回線で通す）。
回し方: <python> -m unittest test_relay（relay/ で）。証明書は openssl コマンドで試験の時に作る（無ければその試験は飛ばす）。
一時の置き場は relay/build/（終わったら消す）。住所ごとの上限は 127.0.0.2 から繋いで確かめる（Windows・Linux とも届く）。
中継を通す試験は、終わりに「中継が掴んでいる物（待ち・線・枠・タスク）が空」を確かめる。"""
import asyncio
import contextlib
import gc
import hashlib
import io
import logging
import os
import secrets
import shutil
import signal
import socket
import ssl
import subprocess
import sys
import tempfile
import threading
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import relay as rl  # noqa: E402

rl.log.addHandler(logging.NullHandler())   # 試験の間は中継の記録を出さない（assertLogs では見られる）

BUILD = os.path.join(HERE, "build")
RELAY = os.path.join(HERE, "relay.py")
OTHER = "127.0.0.2"     # 別の住所の役
TMP_ROOT = os.environ.get("CALLBRIDGE_TEST_TMP") or tempfile.gettempdir()
_CERTS = {}


def find_openssl():
    """PATH → Git for Windows の mingw64 → MSYS 版（usr/bin）。"""
    out = [shutil.which("openssl")]
    for env, sub in (("ProgramFiles", "Git/mingw64/bin"), ("LOCALAPPDATA", "Programs/Git/mingw64/bin"),
                     ("ProgramFiles", "Git/usr/bin")):
        if os.environ.get(env):
            out.append(os.path.join(os.environ[env], sub, "openssl.exe"))
    return next((p for p in out if p and os.path.isfile(p)), None)


OPENSSL = find_openssl()
need_openssl = unittest.skipUnless(OPENSSL, "openssl が無い")


def cert(name):
    """自己署名の EC P-256 の証明書と鍵（名前ごとに1回だけ作る）→ (証明書, 鍵, fp)。"""
    if name not in _CERTS:
        os.makedirs(BUILD, exist_ok=True)
        c, k = os.path.join(BUILD, name + ".pem"), os.path.join(BUILD, name + "-key.pem")
        subprocess.run([OPENSSL, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
                        "-keyout", k, "-out", c, "-days", "2", "-subj", "/CN=tsumugi-test-" + name],
                       env=dict(os.environ, MSYS_NO_PATHCONV="1"), capture_output=True, check=True, timeout=60)
        with open(c, encoding="ascii") as f:
            der = ssl.PEM_cert_to_DER_cert(f.read())
        _CERTS[name] = (c, k, hashlib.sha256(der).hexdigest())
    return _CERTS[name]


# 試しの通す網（私たちの本物の範囲での 0.5.10 との一致は ../private/test_private.py が見る）。網を使う試験の前に入れ、後で戻す
TEST_NETS = "172.16.10.0/24,172.16.100.0/24"
_NETS_BEFORE = []


def setUpModule():
    _NETS_BEFORE.append((rl.NETS, rl.NETS_FROM))
    rl.use_nets(TEST_NETS)


def tearDownModule():
    shutil.rmtree(BUILD, ignore_errors=True)
    if _NETS_BEFORE:
        rl.NETS, rl.NETS_FROM = _NETS_BEFORE.pop()


# ---- 中継を別の糸で動かす

class Running:
    def __init__(self, **kw):
        kw.setdefault("allow", ("127.0.0.0/8",))
        kw.setdefault("close_sec", 0.5)
        self.relay = rl.Relay(rl.Config(bind="127.0.0.1", port=0, **kw))
        self.ready = threading.Event()
        self.th = threading.Thread(target=self._run, daemon=True)
        self.th.start()
        if not self.ready.wait(5):
            raise RuntimeError("中継が起きない")
        self.port = self.relay.port

    def _run(self):
        self.loop = asyncio.new_event_loop()
        self.loop.run_until_complete(self.relay.start())
        self.ready.set()
        self.loop.run_forever()
        self.loop.close()

    def on_loop(self, fn):
        async def c():
            return fn()
        return asyncio.run_coroutine_threadsafe(c(), self.loop).result(5)

    def held(self):
        """中継が掴んでいる物（空なら {}）。開いた線は、この中継の loop の transport で socket が開いている物。"""
        rel = self.relay

        def f():
            out = {k: n for k, n in (("待ち", len(rel.waiters)), ("現れ待ち", len(rel.appear)),
                                     ("呼び出し待ち", len(rel.pending)), ("役の決まっていない線", len(rel.loose)),
                                     ("組", len(rel.tubes)), ("素通し", len(rel.pipes)),
                                     ("暗号なしの線", len(rel.lines)), ("タスク", len(rel.tasks))) if n}
            socks = [o for o in gc.get_objects() if isinstance(o, asyncio.BaseTransport)
                     and getattr(o, "_loop", None) is self.loop and getattr(o, "_sock", None) is not None
                     and o._sock.fileno() != -1]
            if socks:
                out["開いた線"] = len(socks)
            return out
        return self.on_loop(f)

    def stop(self):
        if not self.th.is_alive():
            return
        async def go():
            await self.relay.stop()
            await asyncio.sleep(0.1)
        asyncio.run_coroutine_threadsafe(go(), self.loop).result(10)
        self.loop.call_soon_threadsafe(self.loop.stop)
        self.th.join(10)


# ---- 試験の中の回線と受け手

def conn(port, src=None):
    s = socket.create_connection(("127.0.0.1", port), timeout=5, source_address=(src, 0) if src else None)
    s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
    return s


def read_line(s):
    """1行（LF まで・1バイトずつ＝後ろの素通しの字を読み込まない）。閉じたら None。"""
    buf = b""
    while not buf.endswith(b"\n"):
        try:
            b = s.recv(1)
        except OSError:
            return None
        if not b:
            return None
        buf += b
    return buf[:-1].decode("ascii")


def ask(port, text, src=None):
    s = conn(port, src)
    try:
        s.sendall(text.encode("ascii") + b"\n")
        return read_line(s)
    finally:
        s.close()


def recv_exact(s, n):
    buf = b""
    while len(buf) < n:
        b = s.recv(n - len(buf))
        if not b:
            raise EOFError
        buf += b
    return buf


def until_closed(s, timeout=3.0):
    """閉じられるまで読む → (閉じたか, 読めた字)。読み終えたら待ちの長さを 5 秒に戻す。"""
    s.settimeout(timeout)
    data = b""
    try:
        while True:
            b = s.recv(65536)
            if not b:
                return True, data
            data += b
    except (socket.timeout, TimeoutError):
        return False, data
    except (OSError, ssl.SSLError):
        return True, data
    finally:
        try:
            s.settimeout(5)
        except OSError:
            pass


def flood(s, seconds=5.0):
    """相手が読まない線へ、送れなくなるまで送る →（送れた量, 中継に切られたか）。
    送れない状態が 0.1 秒続いたら終わる。Linux は送りの溜めが大きく（自動で伸びる）満ちるのに時間がかかるので、
    その間に中継の pipe_send_sec が来て切られる事がある＝それも終わりとして扱う。"""
    s.setblocking(False)
    sent, misses, end, chunk = 0, 0, time.monotonic() + seconds, b"x" * 65536
    try:
        while misses < 5 and time.monotonic() < end:
            try:
                sent += s.send(chunk)
                misses = 0
            except BlockingIOError:
                misses += 1
                time.sleep(0.02)
    except OSError:
        return sent, True
    s.settimeout(5)
    return sent, False


class Receiver:
    """待ちの線（A）で TLS の受ける側になる受け手。"""

    def __init__(self, port, name, expect_hi=True, tls12=False, src=None):
        c, k, self.fp = cert(name)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        if tls12:
            ctx.maximum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_cert_chain(c, k)
        raw = conn(port, src)
        raw.sendall(b"A\n")
        self.s = ctx.wrap_socket(raw, server_side=True)
        self.hi = self.frame() if expect_hi else None

    def frame(self, timeout=3.0):
        self.s.settimeout(timeout)
        h = recv_exact(self.s, 3)
        assert h[0] == rl.T_JSON, h
        return rl.jload(recv_exact(self.s, int.from_bytes(h[1:3], "big")))

    def send(self, m):
        self.s.sendall(rl.jframe(m))

    def close(self):
        try:
            self.s.close()
        except OSError:
            pass


class 中継の外側(unittest.TestCase):
    """中継を起こさずに見る所（住所・頭・回数・設定・記録）。"""

    def test_許す住所は3つの網だけ(self):
        for ip in ("100.64.0.1", "100.127.255.254", "172.16.10.5", "172.16.100.4"):
            self.assertTrue(rl.allowed(ip), ip)
        for ip in ("100.128.0.1", "100.63.255.255", "172.16.11.1", "192.168.1.5", "10.0.0.1", "8.8.8.8", "127.0.0.1", "::1",
                   "x", ""):
            self.assertFalse(rl.allowed(ip), ip)
        import ipaddress
        self.assertTrue(rl.allowed("127.0.0.1", (ipaddress.IPv4Network("127.0.0.0/8"),)))

    def test_通す網の字(self):
        self.addCleanup(self.restore, rl.NETS, rl.NETS_FROM)
        rl.use_nets("wifi")   # 中継の wifi＝LAN 無し（Tailscale と --allow だけ）
        self.assertEqual(rl.NETS, (rl.TS_NET,))
        self.assertFalse(rl.allowed("172.16.10.5"))
        self.assertTrue(rl.allowed("100.64.0.1"))
        rl.use_nets(TEST_NETS)
        before = (rl.NETS, rl.NETS_FROM)
        for bad in ("192.0.2.0/24", "8.8.8.0/24", "100.64.0.0/24", "172.16.0.0/15", "172.16.10.0/31", "172.16.10.1/24", "",
                    ",".join("172.16.%d.0/24" % i for i in range(9))):
            with self.assertRaises(ValueError, msg=bad):
                rl.use_nets(bad, "変")
            self.assertEqual((rl.NETS, rl.NETS_FROM), before, bad)

    @staticmethod
    def restore(nets, where):
        rl.NETS, rl.NETS_FROM = nets, where

    def test_組む時の既定のファイル(self):
        self.addCleanup(self.restore, rl.NETS, rl.NETS_FROM)
        d = tempfile.mkdtemp(prefix="rldef-", dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, d, True)

        def write(name, text):
            p = os.path.join(d, name)
            with open(p, "w", encoding="utf-8") as f:
                f.write(text)
            return p
        ok = write("ok.properties", "# lan.nets=10.0.0.0/24\nlan.nets = 172.16.20.0/24=試しC,172.16.21.0/24\nrelay.hosts=x\n")
        rl.load_defaults(ok)
        self.assertEqual([str(n) for n in rl.NETS], ["100.64.0.0/10", "172.16.20.0/24", "172.16.21.0/24"])
        self.assertIn("既定", rl.NETS_FROM)
        before = (rl.NETS, rl.NETS_FROM)
        for text in ("lan.nets=\n", "relay.hosts=x\n", "lan.nets=8.8.8.0/24\n"):   # 空・無い・読めない＝止める（終了コード 2）
            with self.assertRaises(ValueError, msg=text):
                rl.load_defaults(write("bad.properties", text))
            self.assertEqual((rl.NETS, rl.NETS_FROM), before, text)
        with self.assertRaises(ValueError):   # 名指しのファイルが無い
            rl.load_defaults(os.path.join(d, "無い.properties"))
        old = rl.DEFAULTS
        self.addCleanup(setattr, rl, "DEFAULTS", old)
        rl.DEFAULTS = (os.path.join(d, "無い1.properties"), ok)   # 名指し無し＝順に探す（隣が無ければ次）
        rl.load_defaults()
        self.assertEqual(len(rl.NETS), 3)
        rl.DEFAULTS = (os.path.join(d, "無い1.properties"), os.path.join(d, "無い2.properties"))
        old_mark = rl.PUBLIC_MARK
        self.addCleanup(setattr, rl, "PUBLIC_MARK", old_mark)
        rl.PUBLIC_MARK = os.path.join(d, "印が無い")
        before = (rl.NETS, rl.NETS_FROM)
        with self.assertRaises(ValueError):   # 0.5.11: どれも無く・写しの印も --public も無い＝止める（中継サーバーへ relay.py だけ写した時）
            rl.load_defaults()
        self.assertEqual((rl.NETS, rl.NETS_FROM), before)
        rl.load_defaults(public=True)   # --public＝公開の既定（Tailscale と --allow だけ）
        self.assertEqual(rl.NETS, (rl.TS_NET,))
        self.assertIn("公開の既定", rl.NETS_FROM)
        self.assertFalse(rl.allowed("172.16.20.5"))
        rl.use_nets("172.16.20.0/24")
        rl.PUBLIC_MARK = write(".baton-public-copy", "印")   # 公開用の写しの中＝印があれば公開の既定
        rl.load_defaults()
        self.assertEqual(rl.NETS, (rl.TS_NET,))
        for text in ("lan.nets=172.16.20.0/24=\n", "lan.nets=172.16.20.0/24=a=b\n", 'lan.nets=172.16.20.0/24=a"b\n',
                     "lan.nets=172.16.20.0/24=%s\n" % ("名" * 17)):   # 名前も core/Nets と同じ決まり
            with self.assertRaises(ValueError, msg=text):
                rl.load_defaults(write("bad.properties", text))

    def test_足す網は外の網を断る(self):
        # 0.5.11: --allow で外の網・広い私用の網を足して緩めない（試験の 127.0.0.0/8・私用の /16 より狭い網・Tailscale の中は足せる）
        for n in ("0.0.0.0/0", "8.8.8.0/24", "10.0.0.0/8", "192.168.0.0/15", "172.16.0.0/12", "100.0.0.0/8", "192.0.2.0/24"):
            with self.assertRaises(ValueError, msg=n):
                rl.Config(allow=(n,)).check()
        for n in ("127.0.0.0/8", "172.16.20.0/24", "192.168.0.0/16", "10.1.2.3/32", "100.64.0.0/10", "100.64.0.0/24"):
            rl.Config(allow=(n,)).check()
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            rc = rl.main(["--allow", "0.0.0.0/0", "--bind", "127.0.0.1", "--port", "0"])
        self.assertEqual(rc, 2)
        self.assertIn("allow", err.getvalue())

    def test_既定のファイルが無ければ終了コード2(self):
        self.addCleanup(self.restore, rl.NETS, rl.NETS_FROM)
        before = (rl.NETS, rl.NETS_FROM)
        err = io.StringIO()
        with contextlib.redirect_stderr(err):
            rc = rl.main(["--defaults", os.path.join(TMP_ROOT, "rl-無い-%s.properties" % secrets.token_hex(4)),
                          "--bind", "127.0.0.1", "--port", "0"])
        self.assertEqual(rc, 2)
        self.assertIn("既定のファイルを読めません", err.getvalue())
        self.assertEqual((rl.NETS, rl.NETS_FROM), before)

    def test_頭の1行(self):
        fp, tun = "a" * 64, "0f" * 16
        self.assertEqual(rl.parse_head(b"A"), ("A", None))
        self.assertEqual(rl.parse_head(("D " + fp).encode()), ("D", fp))
        self.assertEqual(rl.parse_head(("W " + fp).encode()), ("W", fp))
        self.assertEqual(rl.parse_head(("J " + tun).encode()), ("J", tun))
        for bad in (b"", b"A ", b"a", b"X", b"D " + b"A" * 64, b"D " + b"a" * 63, b"J " + b"a" * 64, b"W  " + b"a" * 64,
                    b"D " + b"a" * 64 + b"\r", b"\xff"):
            self.assertIsNone(rl.parse_head(bad), bad)

    def test_回数は_fpと住所の組ごとに1分6回と1時間30回(self):
        r, fp = rl.Rate(6, 30, 120), "f" * 64
        for i in range(6):
            self.assertTrue(r.ok(fp, "10.0.0.1", 1000.0 + i))
            r.add(fp, "10.0.0.1", 1000.0 + i)
        self.assertFalse(r.ok(fp, "10.0.0.1", 1010.0))
        self.assertTrue(r.ok(fp, "10.0.0.2", 1010.0))     # 別の住所は別に数える
        self.assertTrue(r.ok("e" * 64, "10.0.0.1", 1010.0))   # ほかの fp も別
        self.assertTrue(r.ok(fp, "10.0.0.1", 1061.0))
        r, t = rl.Rate(6, 30, 120), 0.0
        for i in range(30):
            t = 100.0 + i * 61.0 / 5          # 1分に5回
            self.assertTrue(r.ok(fp, "10.0.0.1", t), i)
            r.add(fp, "10.0.0.1", t)
        self.assertFalse(r.ok(fp, "10.0.0.1", t + 120))
        self.assertTrue(r.ok(fp, "10.0.0.1", 100.0 + 3601))

    def test_回数は_fp全体で1時間120回(self):
        r, fp = rl.Rate(6, 30, 120), "f" * 64
        for i in range(120):
            ip, t = "10.0.0.%d" % (i % 5), i * 25.0     # 5台が 24 回ずつ（組ごとの縛りには届かない）
            self.assertTrue(r.ok(fp, ip, t), i)
            r.add(fp, ip, t)
        self.assertFalse(r.ok(fp, "10.0.0.9", 3000.0))   # 初めての住所でも fp 全体で止まる
        self.assertTrue(r.ok(fp, "10.0.0.9", 3600.5))    # 一番古い1回が1時間を過ぎた

    def test_縛りに掛かっている組はほかの組を大量に足しても縛られたまま(self):
        r, v = rl.Rate(6, 30, 120), "f" * 64
        for i in range(6):
            r.add(v, "172.16.10.50", 100.0 + i)
        self.assertFalse(r.ok(v, "172.16.10.50", 110.0))
        for i in range(4200):                            # 覚えの上限 4096 を越えさせる
            r.add("%064x" % i, "172.16.10.66", 110.0 + i * 0.01)
        self.assertFalse(r.ok(v, "172.16.10.50", 122.0))
        self.assertLessEqual(len(r.pair), 4096)

    def test_回数の覚えは増え続けない(self):
        r = rl.Rate(6, 30, 120, keep=100)
        for i in range(1000):
            r.add("%064x" % i, "10.0.0.1", float(i))
        self.assertLessEqual(len(r.pair), 100)
        self.assertLessEqual(len(r.fp), 100)

    def test_設定は環境変数で替えられる(self):
        env = {"CALLBRIDGE_RELAY_JOIN_SEC": "2.5", "CALLBRIDGE_RELAY_WAIT_MAX": "7", "CALLBRIDGE_RELAY_PING": "9",
               "CALLBRIDGE_RELAY_LOOSE_PER_IP": "4", "CALLBRIDGE_RELAY_TUBE_PER_IP": "3"}
        c = rl.Config.from_env(env, ping=10.0)
        self.assertEqual((c.join_sec, c.wait_max, c.ping, c.head_sec), (2.5, 7, 10.0, 5.0))
        self.assertEqual((c.loose_max, c.loose_per_ip, c.tube_max, c.tube_per_ip), (256, 4, 1024, 3))
        self.assertEqual(rl.Config.from_env(env).ping, 9.0)

    def test_設定の変な値は断る(self):
        for kw in ({"join_sec": 0}, {"pipe_idle": -1.0}, {"tube_max": 0}, {"pipe_max": float("nan")},
                   {"grace": float("inf")}, {"port": 70000}, {"allow": ("300.1.1.1/8",)}, {"wait_max": "9"},
                   {"ping": 0.5}, {"join_sec": 0.04}, {"wait_max": 2.5}):
            with self.assertRaises(ValueError, msg=kw):
                rl.Config(**kw).check()
        with self.assertRaises(ValueError):
            rl.Config.from_env({"CALLBRIDGE_RELAY_TUBE_MAX": "abc"})
        self.assertIsNotNone(rl.Config(port=0, ping=1, join_sec=0.05, wait_max=1).check())   # 下限ちょうどは通す
        self.assertEqual(rl.Config().tube_max, 1024)

    def test_同じ住所の同じ断りは1行にまとめる(self):
        r = rl.Relay(rl.Config(log_every=60))
        with self.assertLogs(rl.log, "INFO") as cm:
            for _ in range(3):
                r._note("deny", "10.0.0.1", logging.INFO, "許していない住所 %s", "10.0.0.1")
            r._note("deny", "10.0.0.2", logging.INFO, "許していない住所 %s", "10.0.0.2")
            r.quiet[("deny", "10.0.0.1")][0] -= 61      # 1分経った事にする
            r._note("deny", "10.0.0.1", logging.WARNING, "許していない住所 %s", "10.0.0.1")
        self.assertEqual(len(cm.records), 3)
        self.assertIn("ほか 2 件", cm.records[2].getMessage())
        self.assertEqual(cm.records[2].levelno, logging.WARNING)

    def test_journalへは重さを頭に付ける(self):
        f = rl.JournalFormatter("%(message)s")
        rec = logging.LogRecord("x", logging.WARNING, "", 0, "warn", (), None)
        self.assertEqual(f.format(rec), "<4>warn")

    def test_読まない受け手はsend_secで切る(self):
        class Stuck:
            def write(self, b):
                pass

            async def drain(self):
                await asyncio.sleep(30)

        async def go():
            r = rl.Relay(rl.Config(send_sec=0.2, ping=1, grace=60))
            w = rl.Waiter("a" * 64, "127.0.0.1", None, Stuck())
            t0 = time.monotonic()
            why = await asyncio.wait_for(r._w_ping(w), 4)
            return why, time.monotonic() - t0
        why, dt = asyncio.run(go())
        self.assertEqual(why, "ping を送れない")
        self.assertLess(dt, 2.0)                      # 最初の ping（1 秒）＋捌けない 0.2 秒


@need_openssl
class 中継(unittest.TestCase):

    def start(self, **kw):
        r = Running(**kw)
        self.addCleanup(r.stop)
        self.addCleanup(self.assert_empty, r)   # 後で足した後始末（線を閉じる）が先に走り、その後で確かめる
        self.run_ = r
        return r.port

    def assert_empty(self, r, timeout=5.0):
        end = time.monotonic() + timeout
        while True:
            h = r.held()
            if not h:
                return
            if time.monotonic() > end:
                self.fail("中継が掴んだまま: %r" % h)
            time.sleep(0.1)

    def wait_until(self, fn, timeout=3.0):
        end = time.monotonic() + timeout
        while not fn():
            if time.monotonic() > end:
                self.fail("待っても成り立たない")
            time.sleep(0.05)

    def keep(self, s):
        self.addCleanup(s.close)
        return s

    def recv(self, port, name, **kw):
        r = Receiver(port, name, **kw)
        self.addCleanup(r.close)
        return r

    def dial(self, port, fp, src=None):
        s = self.keep(conn(port, src))
        s.sendall(("D %s\n" % fp).encode("ascii"))
        return s

    def join(self, port, tun):
        s = self.keep(conn(port))
        s.sendall(("J %s\n" % tun).encode("ascii"))
        return read_line(s), s

    def knock(self, port, rc, fp=None, src=None):
        d = self.dial(port, fp or rc.fp, src)
        k = rc.frame()
        self.assertEqual(k["t"], "knock")
        self.assertRegex(k["tun"], r"^[0-9a-f]{32}$")
        return d, k["tun"]

    def call_and_deny(self, port, rc, src=None):
        d, tun = self.knock(port, rc, src=src)
        rc.send({"t": "deny", "tun": tun})
        self.assertEqual(read_line(d), "NO busy")

    def joined(self, port, rc):
        d, tun = self.knock(port, rc)
        r, j = self.join(port, tun)
        self.assertEqual(r, "OK")
        self.assertEqual(read_line(d), "OK")
        return d, j, tun

    def no_frame(self, rc, timeout=0.4):
        with self.assertRaises((socket.timeout, TimeoutError)):
            rc.frame(timeout=timeout)

    def idle(self, port, n, src=None):
        """頭の1行を送らない線を n 本（受けられた順が開いた順になるよう少し空ける）。"""
        out = []
        for _ in range(n):
            out.append(self.keep(conn(port, src)))
            time.sleep(0.1)
        return out

    def assert_cut(self, s):
        """何も返されずに切られる（頭の1行を待つ 5 秒より前に）。"""
        try:
            s.sendall(("W %s\n" % ("a" * 64)).encode())
        except OSError:
            pass
        closed, data = until_closed(s, timeout=2)
        self.assertTrue(closed)
        self.assertEqual(data, b"")

    # -- 待ち・聞くだけ

    def test_待つとWがOK_待っていないfpはoffline(self):
        port = self.start()
        a = self.recv(port, "A")
        self.assertEqual(a.hi, {"t": "hi", "v": 2, "ping": 300})
        self.assertEqual(ask(port, "W " + a.fp), "OK")
        self.assertEqual(ask(port, "W " + cert("B")[2]), "NO offline")

    # -- 呼び出し・素通し

    def test_呼び出して素通し_両方向にそのまま流れ_片方を閉じると両方閉じる(self):
        port = self.start()
        a = self.recv(port, "A")
        d, j, tun = self.joined(port, a)
        blob = bytes(range(256)) * 300
        d.sendall(blob)
        self.assertEqual(recv_exact(j, len(blob)), blob)
        j.sendall(b"\x00ok\xff")
        self.assertEqual(recv_exact(d, 4), b"\x00ok\xff")
        d.close()
        self.assertEqual(until_closed(j), (True, b""))
        self.assertEqual(ask(port, "J " + tun), "NO gone")    # 使った後の管
        self.assertEqual(ask(port, "W " + a.fp), "OK")         # 待ちの線はそのまま

    def test_素通しの中にTLSをもう一段張って通る(self):
        port = self.start()
        a = self.recv(port, "A")
        d, j, _ = self.joined(port, a)
        c, k, fp = cert("A")
        got = {}

        def side():
            sctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
            sctx.load_cert_chain(c, k)
            t = sctx.wrap_socket(j, server_side=True)
            got["in"] = recv_exact(t, 5)
            t.sendall(b"world")
            t.close()

        th = threading.Thread(target=side, daemon=True)
        th.start()
        cctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        cctx.check_hostname = False
        cctx.verify_mode = ssl.CERT_NONE
        t = cctx.wrap_socket(d)
        self.addCleanup(t.close)
        self.assertEqual(hashlib.sha256(t.getpeercert(binary_form=True)).hexdigest(), fp)   # 指紋留め
        t.sendall(b"hello")
        self.assertEqual(recv_exact(t, 5), b"world")
        th.join(5)
        self.assertEqual(got["in"], b"hello")
        self.assertTrue(until_closed(t)[0])

    def test_Jが来ないとtimeout_その管はもう無い(self):
        port = self.start(join_sec=0.4)
        a = self.recv(port, "A")
        d, tun = self.knock(port, a)
        self.assertEqual(read_line(d), "NO timeout")
        self.assertEqual(ask(port, "J " + tun), "NO gone")

    def test_受け手が断るとbusy(self):
        port = self.start()
        a = self.recv(port, "A")
        self.call_and_deny(port, a)
        self.assertEqual(ask(port, "W " + a.fp), "OK")

    def test_よその待ちからのdenyは無視する(self):
        port = self.start()
        a, b = self.recv(port, "A"), self.recv(port, "B")
        d, tun = self.knock(port, a)
        b.send({"t": "deny", "tun": tun})
        self.assertEqual(until_closed(d, 0.4), (False, b""))   # 答えはまだ来ない
        self.assertEqual(ask(port, "W " + b.fp), "OK")         # B の線も切らない
        a.send({"t": "deny", "tun": tun})
        self.assertEqual(read_line(d), "NO busy")

    def test_知らない管はgone(self):
        port = self.start()
        self.assertEqual(ask(port, "J " + secrets.token_hex(16)), "NO gone")

    def test_同じ管の二重のJは片方だけOK(self):
        port = self.start()
        a = self.recv(port, "A")
        d, tun = self.knock(port, a)
        s1, s2 = self.keep(conn(port)), self.keep(conn(port))
        s1.sendall(("J %s\n" % tun).encode())
        s2.sendall(("J %s\n" % tun).encode())
        self.assertEqual(sorted([read_line(s1), read_line(s2)]), ["NO gone", "OK"])
        self.assertEqual(read_line(d), "OK")

    def test_居ない宛先は待ってからoffline(self):
        port = self.start(appear_sec=0.3)
        t0 = time.monotonic()
        d = self.dial(port, cert("B")[2])
        self.assertEqual(read_line(d), "NO offline")
        self.assertGreaterEqual(time.monotonic() - t0, 0.25)

    def test_呼んだ後に現れた受け手へknockが行く(self):
        port = self.start(appear_sec=3)
        d = self.dial(port, cert("A")[2])
        time.sleep(0.3)
        a = self.recv(port, "A")
        k = a.frame()
        self.assertEqual(k["t"], "knock")
        a.send({"t": "deny", "tun": k["tun"]})
        self.assertEqual(read_line(d), "NO busy")

    def test_同じ証明書で繋ぎ直すと古い待ちが切れ新しい方へknock(self):
        port = self.start()
        a1 = self.recv(port, "A")
        a2 = self.recv(port, "A")
        self.assertTrue(until_closed(a1.s)[0])
        d, tun = self.knock(port, a2)
        a2.send({"t": "deny", "tun": tun})
        self.assertEqual(read_line(d), "NO busy")

    def test_付け替えで枠を空けられなければ古い待ちを残す(self):
        port = self.start(wait_per_ip=1)
        a = self.recv(port, "A")
        b = self.recv(port, "B", src=OTHER)
        self.call_and_deny(port, b)                            # B は呼ばれた事がある＝追い出せない
        a2 = self.recv(port, "A", src=OTHER, expect_hi=False)  # A を別の住所から付け替えようとする
        self.assertTrue(until_closed(a2.s)[0])                 # 新しい方が切れる
        self.assertEqual(until_closed(a.s, 0.3), (False, b""))   # 古い方は残る
        self.assertEqual(ask(port, "W " + a.fp), "OK")

    # -- 握手（他人の fp を名乗れない）

    def test_自分の鍵のfpしか名乗れない(self):
        # 待ちの宛先は、受け手が握手で出した証明書の fp。証明書 A を出して鍵 B で署名する相手を落とすのは
        # TLS 1.3 の CertificateVerify（OpenSSL が中継の側で必ず確かめる）に頼っている。
        # そういう壊れた相手は標準の部品では作れない（load_cert_chain が組ませない）ので、そこは試していない。
        port = self.start()
        b = self.recv(port, "B")
        self.assertEqual(ask(port, "W " + b.fp), "OK")
        self.assertEqual(ask(port, "W " + cert("A")[2]), "NO offline")

    def test_TLS12では待ちに入れない(self):
        port = self.start()
        with self.assertRaises((ssl.SSLError, OSError)):
            Receiver(port, "A", tls12=True)
        self.assertEqual(ask(port, "W " + cert("A")[2]), "NO offline")

    def test_握手の途中で黙る相手は切れて枠が返る(self):
        port = self.start(hs_sec=0.3)
        s = self.keep(conn(port))
        s.sendall(b"A\n")
        t0 = time.monotonic()
        self.assertTrue(until_closed(s, 3)[0])                 # 中継の ClientHello は読み捨てる
        self.assertLess(time.monotonic() - t0, 2.5)
        self.wait_until(lambda: self.run_.held().get("役の決まっていない線", 0) == 0)

    # -- 上限

    def test_呼び出しは組ごとに1分6回まで_次はrateで受け手を起こさない(self):
        port = self.start()
        a = self.recv(port, "A")
        for _ in range(6):
            self.call_and_deny(port, a)
        d = self.dial(port, a.fp)
        self.assertEqual(read_line(d), "NO rate")
        self.no_frame(a)
        self.call_and_deny(port, a, src=OTHER)                 # 別の住所の回線は使い切られていない

    def test_枠が満ちたら呼ばれていない古い待ちから追い出す(self):
        port = self.start(wait_max=3)
        ra = self.recv(port, "A")
        time.sleep(0.05)
        rb = self.recv(port, "B")
        time.sleep(0.05)
        rc = self.recv(port, "C")
        self.call_and_deny(port, ra)                # A は呼ばれた事がある＝一番古くても残る
        rd = self.recv(port, "D")
        self.assertTrue(until_closed(rb.s)[0])      # B（呼ばれていない一番古い）が切れる
        for r, want in ((ra, "OK"), (rb, "NO offline"), (rc, "OK"), (rd, "OK")):
            self.assertEqual(ask(port, "W " + r.fp), want)
        self.call_and_deny(port, rc)
        self.call_and_deny(port, rd)
        re_ = self.recv(port, "E", expect_hi=False)  # 全部が呼ばれた事のある待ち＝新しい線を切る
        self.assertTrue(until_closed(re_.s)[0])
        self.assertEqual(ask(port, "W " + re_.fp), "NO offline")
        for r in (ra, rc, rd):
            self.assertEqual(ask(port, "W " + r.fp), "OK")

    def test_呼ばれた事は切れて繋ぎ直しても覚えている(self):
        port = self.start(wait_max=2)
        ra = self.recv(port, "A")
        self.call_and_deny(port, ra)
        ra.close()
        self.wait_until(lambda: ask(port, "W " + ra.fp) == "NO offline")
        ra2 = self.recv(port, "A")                  # 繋ぎ直した本物（新しい線）
        time.sleep(0.05)
        rb = self.recv(port, "B")
        self.recv(port, "C")                        # 満ちた＝古い A ではなく呼ばれていない B が出る
        self.assertTrue(until_closed(rb.s)[0])
        self.assertEqual(until_closed(ra2.s, 0.3), (False, b""))
        self.assertEqual(ask(port, "W " + ra.fp), "OK")

    def test_住所ごとの待ちの枠(self):
        port = self.start(wait_per_ip=2)
        ra = self.recv(port, "A")
        time.sleep(0.05)
        rb = self.recv(port, "B")
        rc = self.recv(port, "C")
        self.assertTrue(until_closed(ra.s)[0])
        self.assertEqual([ask(port, "W " + r.fp) for r in (ra, rb, rc)], ["NO offline", "OK", "OK"])
        rd = self.recv(port, "D", src=OTHER)        # 別の住所は別に数える
        self.assertEqual([ask(port, "W " + r.fp) for r in (rb, rc, rd)], ["OK", "OK", "OK"])

    def test_呼び出し待ちと素通しの全体の枠が満ちるとfull(self):
        port = self.start(tube_max=1)
        a, b = self.recv(port, "A"), self.recv(port, "B")
        d1, tun = self.knock(port, a)
        d2 = self.dial(port, b.fp, src=OTHER)
        self.assertEqual(read_line(d2), "NO full")
        self.no_frame(b)
        a.send({"t": "deny", "tun": tun})
        self.assertEqual(read_line(d1), "NO busy")

    def test_素通しも呼んだ側の住所ごとの枠に数える(self):
        port = self.start(tube_per_ip=1)
        a = self.recv(port, "A")
        d, j, _ = self.joined(port, a)
        d2 = self.dial(port, a.fp)
        self.assertEqual(read_line(d2), "NO full")
        self.call_and_deny(port, a, src=OTHER)      # 別の住所はまだ呼べる
        d.sendall(b"still")
        self.assertEqual(recv_exact(j, 5), b"still")

    def test_役の決まっていない線は住所ごとの上限を越えると何も返さずに切る(self):
        port = self.start(loose_per_ip=2)
        held = self.idle(port, 2)
        self.assert_cut(self.idle(port, 1)[0])
        self.assertEqual(ask(port, "W " + "a" * 64, src=OTHER), "NO offline")   # 別の住所は通る
        for s in held:                                 # 先の2本は切られていない
            self.assertEqual(until_closed(s, timeout=0.3), (False, b""))
            s.close()
        time.sleep(0.3)                                # 閉じた線は数から外れる
        self.assertEqual(ask(port, "W " + "a" * 64), "NO offline")

    def test_役の決まっていない線は全体の上限を越えると切る(self):
        port = self.start(loose_max=2)
        self.idle(port, 2)
        self.assert_cut(self.idle(port, 1, src=OTHER)[0])

    def test_待ちと素通しに入った線は数えない(self):
        port = self.start(loose_per_ip=2)
        a = self.recv(port, "A")                       # 待ち1本
        d, j, _ = self.joined(port, a)                 # 素通し2本（D と J）
        held = self.idle(port, 2)                      # まだ2本取れる
        for s in held:
            self.assertEqual(until_closed(s, timeout=0.3), (False, b""))
        self.assert_cut(self.idle(port, 1)[0])
        d.sendall(b"still")                            # 素通しはそのまま
        self.assertEqual(recv_exact(j, 5), b"still")
        for s in held:
            s.close()
        time.sleep(0.3)
        self.assertEqual(ask(port, "W " + a.fp), "OK")

    # -- 素通しを切る

    def test_無通信の素通しは切れる(self):
        port = self.start(pipe_idle=0.5)
        a = self.recv(port, "A")
        d, j, _ = self.joined(port, a)
        for i in range(5):                             # 流れている間は切れない（合わせて 0.8 秒）
            if i:
                time.sleep(0.2)
            d.sendall(b".")
            self.assertEqual(recv_exact(j, 1), b".")
        t0 = time.monotonic()
        self.assertEqual(until_closed(d, 3), (True, b""))
        self.assertGreaterEqual(time.monotonic() - t0, 0.35)
        self.assertTrue(until_closed(j)[0])

    def test_素通しの最長で切れる(self):
        port = self.start(pipe_max=0.6)
        a = self.recv(port, "A")
        d, j, _ = self.joined(port, a)
        t0 = time.monotonic()
        self.assertEqual(until_closed(d, 3), (True, b""))
        self.assertLess(time.monotonic() - t0, 2.0)
        self.assertTrue(until_closed(j)[0])

    def test_読まない相手へ送り続けて閉じても捌けない長さで片付く(self):
        port = self.start(pipe_send_sec=0.5)
        a = self.recv(port, "A")
        d, j, _ = self.joined(port, a)
        t0 = time.monotonic()
        sent, cut = flood(d)                           # j は読まない＝中継は d を読むのを止める
        self.assertGreater(sent, 0)
        if not cut:                                    # 送りが満ちる前に 0.5 秒が来て中継が切っていれば、それでもよい
            d.close()
        self.wait_until(lambda: not self.run_.held().get("素通し"), 3)
        dt = time.monotonic() - t0
        self.assertGreaterEqual(dt, 0.45)              # 早すぎない（詰まってから 0.5 秒）
        self.assertLess(dt, 3.0)
        self.assertTrue(until_closed(j, 5)[0])

    def test_読まない相手が閉じたら止まっている向きがあってもすぐ片付く(self):
        port = self.start(pipe_send_sec=30)
        a = self.recv(port, "A")
        d, j, _ = self.joined(port, a)
        sent, cut = flood(d)                           # d→j の向きが詰まっている
        self.assertGreater(sent, 0)
        self.assertFalse(cut)                          # 30 秒の内は切らない
        j.close()                                      # 読まないまま閉じる
        t0 = time.monotonic()
        self.wait_until(lambda: not self.run_.held().get("素通し"), 3)
        self.assertLess(time.monotonic() - t0, 2.5)
        self.assertTrue(until_closed(d, 3)[0])

    def test_呼んだ側が先に切れたら呼び出し待ちを片付ける(self):
        port = self.start()
        a = self.recv(port, "A")
        d, tun = self.knock(port, a)
        d.close()
        self.wait_until(lambda: not self.run_.held().get("呼び出し待ち"), 2)   # 10 秒の時間切れを待たない
        self.assertEqual(ask(port, "J " + tun), "NO gone")

    def test_止めると待ち_素通し_呼び出し待ちの線が全部閉じる(self):
        r = Running()
        self.addCleanup(r.stop)
        a = self.recv(r.port, "A")
        d, j, _ = self.joined(r.port, a)
        d2, _ = self.knock(r.port, a)
        loose = self.idle(r.port, 1)[0]
        h = r.held()
        for k in ("待ち", "素通し", "呼び出し待ち", "役の決まっていない線"):
            self.assertIn(k, h)
        r.stop()
        for s in (d, j, d2, a.s, loose):
            self.assertTrue(until_closed(s, 2)[0], s)
        rel = r.relay
        self.assertEqual((rel.waiters, rel.pending, rel.pipes, rel.lines, rel.tasks, len(rel.loose), len(rel.tubes)),
                         ({}, {}, set(), set(), set(), 0, 0))

    # -- 切る

    def test_許していない住所は何も読まずに切る(self):
        port = self.start(allow=())
        s = self.keep(conn(port))
        try:
            s.sendall(("W %s\n" % ("a" * 64)).encode())
        except OSError:
            pass
        self.assertEqual(until_closed(s), (True, b""))

    def test_頭の1行が来ない_知らない頭は切る(self):
        port = self.start(head_sec=0.3)
        for send in (b"", b"HELLO\n", ("W " + "A" * 64 + "\n").encode(), b"A \n"):
            s = self.keep(conn(port))
            try:
                s.sendall(send)
            except OSError:
                pass
            self.assertEqual(until_closed(s), (True, b""), send)

    def test_長すぎる行は時間切れを待たずに切る(self):
        port = self.start(head_sec=5)
        s = self.keep(conn(port))
        t0 = time.monotonic()
        s.sendall(b"D " + b"a" * 200)
        self.assertEqual(until_closed(s, 3), (True, b""))
        self.assertLess(time.monotonic() - t0, 1.5)

    def test_待ちの線の知らない枠は切る(self):
        port = self.start()
        a = self.recv(port, "A")
        a.s.sendall(b"A\x00\x01x")
        self.assertTrue(until_closed(a.s)[0])
        self.assertEqual(ask(port, "W " + a.fp), "NO offline")

    def test_待ちの線の4096を越える枠は切る(self):
        port = self.start()
        a = self.recv(port, "A")
        a.s.sendall(bytes([rl.T_JSON]) + (4097).to_bytes(2, "big") + b"x" * 4097)
        self.assertTrue(until_closed(a.s)[0])
        self.assertEqual(ask(port, "W " + a.fp), "NO offline")

    def test_Wは古い待ちへpingして確かめ_pongが無ければ居ないと答えるが切らない(self):
        port = self.start(probe_fresh=1.0, probe_sec=0.5)
        good = self.recv(port, "A")
        bad = self.recv(port, "B")

        def answer():
            try:
                while True:
                    if good.frame(timeout=5)["t"] == "ping":
                        good.send({"t": "pong"})
            except (OSError, EOFError, ssl.SSLError, AssertionError):
                pass

        threading.Thread(target=answer, daemon=True).start()
        self.assertEqual(ask(port, "W " + bad.fp), "OK")   # 握手の直後は確かめない
        time.sleep(1.2)
        self.assertEqual(ask(port, "W " + good.fp), "OK")   # ping に pong が返る
        t0 = time.monotonic()
        self.assertEqual(ask(port, "W " + bad.fp), "NO offline")   # pong が来ない
        self.assertLess(time.monotonic() - t0, 1.5)
        self.assertEqual(bad.frame()["t"], "ping")          # 確かめの ping が届いている
        bad.send({"t": "pong"})                             # 遅れて返せば、また居ると答える（切っていない）
        time.sleep(0.1)
        self.assertEqual(ask(port, "W " + bad.fp), "OK")

    def test_pongを返さない待ちは切れる(self):
        port = self.start(ping=1, grace=0.3)        # 合図の間隔の下限は 1 秒
        good = self.recv(port, "A")
        bad = self.recv(port, "B")
        self.assertEqual(good.hi["ping"], 1)

        def answer():
            try:
                while True:
                    if good.frame(timeout=5)["t"] == "ping":
                        good.send({"t": "pong"})
            except (OSError, EOFError, ssl.SSLError, AssertionError):
                pass

        threading.Thread(target=answer, daemon=True).start()
        self.assertEqual(bad.frame()["t"], "ping")    # 1 秒後
        time.sleep(0.9)                               # 1.3 秒で bad は切れ、good は 2 回目の pong を返している
        self.assertEqual(ask(port, "W " + bad.fp), "NO offline")
        self.assertEqual(ask(port, "W " + good.fp), "OK")
        self.assertTrue(until_closed(bad.s)[0])


class 起こして止める(unittest.TestCase):

    def run_relay(self, args=(), env=None):
        p = subprocess.run([sys.executable, RELAY, "--bind", "127.0.0.1", "--port", "0", *args],
                           env=dict(os.environ, PYTHONIOENCODING="utf-8", **(env or {})),
                           capture_output=True, text=True, encoding="utf-8", timeout=30)
        return p.returncode, p.stderr

    def test_設定の変な値は終了コード2(self):
        for args, env, word in (((), {"CALLBRIDGE_RELAY_JOIN_SEC": "0"}, "join_sec"),
                                ((), {"CALLBRIDGE_RELAY_TUBE_MAX": "abc"}, "CALLBRIDGE_RELAY_TUBE_MAX"),
                                ((), {"CALLBRIDGE_RELAY_PIPE_IDLE": "nan"}, "pipe_idle"),
                                (("--ping", "0"), None, "ping"),
                                (("--allow", "300.1.1.1/8"), None, "allow")):
            rc, err = self.run_relay(args, env)
            self.assertEqual(rc, 2, (args, env, err))
            self.assertIn(word, err)

    def test_引数で起き_止められる(self):
        os.makedirs(BUILD, exist_ok=True)
        logf = os.path.join(BUILD, "run.log")
        if os.path.exists(logf):
            os.remove(logf)
        p = subprocess.Popen([sys.executable, RELAY, "--bind", "127.0.0.1", "--port", "0",
                              "--allow", "127.0.0.0/8", "--ping", "60", "--log", logf])
        try:
            text, t0 = "", time.monotonic()
            while "待ち受けを始めました" not in text and time.monotonic() - t0 < 10:
                time.sleep(0.1)
                if os.path.exists(logf):
                    with open(logf, encoding="utf-8") as f:
                        text = f.read()
            self.assertIn("待ち受けを始めました 127.0.0.1:", text)
            self.assertIn("ping 60 秒", text)
            if os.name == "nt":
                return      # Windows は SIGTERM を送れない（Ctrl-C は KeyboardInterrupt で止まる）
            p.send_signal(signal.SIGTERM)
            self.assertEqual(p.wait(10), 0)
            with open(logf, encoding="utf-8") as f:
                self.assertIn("止めました", f.read())
        finally:
            if p.poll() is None:
                p.kill()
                p.wait(10)


if __name__ == "__main__":
    unittest.main()
