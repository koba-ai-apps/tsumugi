"""つむぎの中継（サーバーに置く小さな取り次ぎの係）。受け手の Android の待ちの線と、回線の電話の呼び出しの線をつなぐ。

Python 3.11 以上の標準の部品だけ。鍵・証明書・登録の表を持たない（覚えるのは今つながっている待ちと、少しの間の数だけ）。
繋ぎの言葉は ../PROTOCOL-relay.md が正（線の頭の1行 A／D／J／W・待ちの握手・knock・素通し・上限・時間切れ）。
  python3 relay.py [--bind 0.0.0.0] [--port 18782] [--allow <CIDR>]... [--ping 300] [--log <ファイル>]
時間切れと上限は Config（環境変数 CALLBRIDGE_RELAY_<名前の大文字> で替えられる・例 CALLBRIDGE_RELAY_JOIN_SEC=10）。
設定の値が変な時は、訳を出して終了コード 2（systemd の係は RestartPreventExitStatus=2 で起こし直さない）。

溜め込まない作り（素通し）: 受けた字はその場で相手の線へ渡す。相手の線の送りが溜まったら（asyncio の pause_writing）
こちらの線を読むのを止める（pause_reading）＝OS の受けの窓が閉じて送り手が止まる。1本で溜まるのは向きごとに 64KiB の数倍まで。
読むのを止めている間も、もう片方の線の閉じはすぐ分かる。止めた線の閉じは見えないので、捌けないまま pipe_send_sec 経ったら切る。
"""
import argparse
import asyncio
import dataclasses
import hashlib
import ipaddress
import json
import logging
import math
import os
import re
import secrets
import signal
import socket
import ssl
import sys
import time

PORT = 18782
T_JSON = 0x4A   # 'J'
# 0.5.11: 通す網＝Tailscale と、組む時の既定の LAN（defaults.properties の lan.nets・公開用の写しには載らない）。
#   読む所: --defaults <ファイル>・無ければ relay.py の隣の defaults.properties（サーバー）・無ければ ../private/defaults.properties（リポジトリ）。
#   どれも無い＝公開用の写しの中（写しの根の印 .baton-public-copy）か --public の時だけ公開の既定＝Tailscale と --allow で足した網だけ
#   （LAN から使うなら --allow <その LAN の CIDR>）。それ以外で無ければ終了コード 2（サーバーへ relay.py だけ写した時に黙って LAN の電話を断らない）。
#   lan.nets は私用の網の中・/16〜/30 だけ（電話側の core/Nets と同じ決まり・"wifi" は LAN 無し）。読めない値は終了コード 2。
TS_NET = ipaddress.IPv4Network("100.64.0.0/10")
PRIVATE_NETS = (ipaddress.IPv4Network("10.0.0.0/8"), ipaddress.IPv4Network("172.16.0.0/12"), ipaddress.IPv4Network("192.168.0.0/16"))
LOOPBACK = ipaddress.IPv4Network("127.0.0.0/8")
HERE = os.path.dirname(os.path.abspath(__file__))
DEFAULTS = (os.path.join(HERE, "defaults.properties"), os.path.join(HERE, "..", "private", "defaults.properties"))
PUBLIC_MARK = os.path.join(HERE, "..", "..", ".baton-public-copy")
NETS = (TS_NET,)
NETS_FROM = "公開の既定（Tailscale と --allow だけ）"


def parse_lan_nets(spec):
    """lan.nets の字 → 網の並び（"wifi"＝無し）。読めなければ ValueError（名前の決まりも core/Nets・defaults.sh と同じ）。"""
    if spec == "wifi":
        return ()
    parts = spec.split(",")
    if not 1 <= len(parts) <= 8:
        raise ValueError("lan.nets は 1〜8 個")
    out = []
    for p in parts:
        cidr, eq, name = p.partition("=")
        if eq and (not 1 <= len(name) <= 16 or any(c in name for c in '="\\')):
            raise ValueError("lan.nets の名前が違う: %r" % p)
        if not re.fullmatch(r"(0|[1-9]\d{0,2})(\.(0|[1-9]\d{0,2})){3}/[1-9]\d?", cidr):
            raise ValueError("lan.nets の形が違う: %r" % p)
        n = ipaddress.IPv4Network(cidr)
        if not 16 <= n.prefixlen <= 30 or not any(n.subnet_of(q) for q in PRIVATE_NETS):
            raise ValueError("lan.nets は私用の網の中・/16〜/30: %r" % p)
        out.append(n)
    return tuple(out)


def use_nets(spec, where="試験"):
    """通す網を替える（Tailscale ＋ lan.nets）。読めなければ ValueError で替えない。"""
    global NETS, NETS_FROM
    NETS = (TS_NET,) + parse_lan_nets(spec)
    NETS_FROM = where


def load_defaults(path=None, public=None):
    """組む時の既定を読む（path が無ければ DEFAULTS の順）。読めない値は ValueError。
    どれも無い時は、public（None＝公開用の写しの印があるか）なら公開の既定・でなければ ValueError（止める）。"""
    global NETS, NETS_FROM
    for p in ((path,) if path else DEFAULTS):
        try:
            with open(p, encoding="utf-8") as f:
                text = f.read()
        except OSError:
            if path:
                raise ValueError("既定のファイルを読めません: %s" % p) from None
            continue
        kv = {}
        for line in text.splitlines():
            if "=" in line and not line.strip().startswith("#"):
                k, v = line.split("=", 1)
                kv[k.strip()] = v.strip()
        spec = kv.get("lan.nets", "")
        if not spec:
            raise ValueError("%s の lan.nets が空" % p)
        use_nets(spec, "既定 %s" % os.path.normpath(p))
        return
    if public is None:
        public = os.path.isfile(PUBLIC_MARK)
    if not public:
        raise ValueError("既定のファイルが無い（%s・サーバーなら relay.py の隣に defaults.properties を置く・公開の既定で起こすなら --public）"
                         % " か ".join(os.path.normpath(p) for p in DEFAULTS))
    NETS, NETS_FROM = (TS_NET,), "公開の既定（Tailscale と --allow だけ）"


def allow_ok(net):
    """--allow で足せる網: 私用の網の中の /16 より狭い物・Tailscale の中・127.0.0.0/8 の中（試験）だけ（外の網を足して緩めない）。"""
    return ((net.prefixlen >= 16 and any(net.subnet_of(q) for q in PRIVATE_NETS))
            or net.subnet_of(TS_NET) or net.subnet_of(LOOPBACK))
ENV_PREFIX = "CALLBRIDGE_RELAY_"
HEX32, HEX64 = r"[0-9a-f]{32}", r"[0-9a-f]{64}"
HEAD_RE = re.compile(r"(A)|([DW]) (%s)|(J) (%s)" % (HEX64, HEX32))
KEEP = 4096     # 少しの間の数（回数・呼ばれた印・記録のまとめ）を覚える上限

log = logging.getLogger("callbridge-relay")


@dataclasses.dataclass
class Config:
    """時間（秒）と上限。既定は PROTOCOL-relay.md の値。試験は縮めて使う。"""
    bind: str = "0.0.0.0"
    port: int = PORT
    allow: tuple = ()               # 既定の3つの網に足す網（試験用）
    ping: float = 300.0             # 合図の間隔
    grace: float = 60.0             # pong の余裕（最後の pong から ping＋grace で切る）
    probe_fresh: float = 75.0       # W の答えの前に生きているか確かめる＝最後の pong がこれより古ければ ping して待つ（2026-11-25）
                                    # 回線の画面は開いている間 30 秒おきに W を投げる（MainActivity PROBE_MS）＝それより十分長く（受け手を毎回起こさない）
    probe_sec: float = 1.2          # その pong を待つ長さ（来なければ NO offline）。聞く側は 2.5 秒（Link.waiting）・3 秒（RecvLink.waiting）で
                                    # 諦める＝往復と次の住所の分を残して短く
    head_sec: float = 5.0           # 頭の1行
    hs_sec: float = 5.0             # 待ちの握手
    appear_sec: float = 3.0         # D の宛先が現れるのを待つ
    join_sec: float = 10.0          # knock の後 J が来るまで
    pipe_max: float = 3 * 3600.0    # 素通しの最長
    pipe_idle: float = 60.0         # 素通しでどちらの向きにも何も流れない長さ
    pipe_send_sec: float = 30.0     # 素通しで相手が読まずに捌けない長さ
    send_sec: float = 10.0          # 待ちの線へ書いて捌けるまで（読まない受け手を切る）
    close_sec: float = 3.0          # 閉じる時に溜まった送りを待つ長さ（過ぎたら切り捨てる）
    called_keep: float = 3600.0     # 「呼ばれた事がある」を fp ごとに覚えておく長さ
    log_every: float = 60.0         # 同じ住所の同じ断りの記録は、この間に1行へまとめる
    head_max: int = 100             # 頭の1行（LF を含む）
    frame_max: int = 4096           # 待ちの線の枠の中身
    wait_max: int = 1024            # 待ち（全体）
    wait_per_ip: int = 64           # 待ち（住所ごと）
    tube_max: int = 1024            # 呼び出し待ち＋素通し（全体の組）
    tube_per_ip: int = 32           # 同じく呼んだ側の住所ごと
    loose_max: int = 256            # 役の決まっていない線（頭の1行・待ちの握手・D の現れ待ち・W）全体
    loose_per_ip: int = 32          # 同じく住所ごと
    knock_per_min: int = 6          # （fp・呼んだ側の住所）ごとの knock（1分）
    knock_per_hour: int = 30        # 同じく（1時間）
    knock_fp_hour: int = 120        # fp 全体の knock（1時間）

    @classmethod
    def from_env(cls, environ=None, **kw):
        """環境変数 CALLBRIDGE_RELAY_<名前> で数の値を替える（kw が先＝引数が勝つ）。読めない値は ValueError。"""
        environ = os.environ if environ is None else environ
        c = cls(**kw)
        for f in dataclasses.fields(cls):
            name = ENV_PREFIX + f.name.upper()
            v = environ.get(name)
            if v is None or f.name in kw or f.name in ("bind", "allow"):
                continue
            try:
                setattr(c, f.name, float(v) if isinstance(getattr(c, f.name), float) else int(v))
            except ValueError:
                raise ValueError("環境変数 %s が数ではありません（%r）" % (name, v)) from None
        return c

    def check(self):
        """値を確かめる。口は 0〜65535・ping は 1 秒以上・ほかの時間は 0.05 秒以上・数の上限は 1 以上（どれも有限）・
        網は IPv4 の CIDR。違えば ValueError。"""
        for f in dataclasses.fields(self):
            v = getattr(self, f.name)
            if f.name == "bind":
                continue
            if f.name == "allow":
                for n in v:
                    try:
                        net = ipaddress.IPv4Network(n, strict=False)
                    except ValueError:
                        raise ValueError("allow の %r が IPv4 の網ではありません" % (n,)) from None
                    if not allow_ok(net):   # 0.5.11: 外の網を足して緩めない
                        raise ValueError("allow の %r は私用の網（/16 より狭い）・Tailscale・127.0.0.0/8 の中だけ" % (n,))
                continue
            if isinstance(v, bool) or not isinstance(v, (int, float)):
                raise ValueError("%s が数ではありません（%r）" % (f.name, v))
            if f.name == "port":
                if not isinstance(v, int) or not 0 <= v <= 65535:
                    raise ValueError("port は 0〜65535 にしてください（今 %r）" % (v,))
                continue
            if f.type is int and not isinstance(v, int):
                raise ValueError("%s は整数にしてください（今 %r）" % (f.name, v))
            low = 1 if f.name == "ping" or f.type is int else 0.05   # 時間（float の欄）は 0.05 秒以上
            if not (math.isfinite(v) and v >= low):
                raise ValueError("%s は %s 以上にしてください（今 %r）" % (f.name, low, v))
        return self


# ---- 住所・頭・枠

def allowed(ip, extra=()):
    """Tailscale・既定の LAN（私たちの組み方は private/defaults.properties の lan.nets）（＋--allow で足した網）の IPv4 だけ通す。"""
    try:
        a = ipaddress.IPv4Address(ip)
    except ValueError:
        return False
    return any(a in n for n in NETS + tuple(extra))


def parse_head(line):
    """頭の1行（LF を除いた字）→ ("A", None)／("D"|"W", fp)／("J", tun)。違えば None。"""
    try:
        s = line.decode("ascii")
    except UnicodeDecodeError:
        return None
    m = HEAD_RE.fullmatch(s)
    if not m:
        return None
    if m.group(1):
        return "A", None
    if m.group(2):
        return m.group(2), m.group(3)
    return "J", m.group(5)


class Bad(Exception):
    """線を切る。"""


def _no_const(x):
    raise Bad("json")


def jload(body):
    """入れ子の無い JSON（値は文字列・整数・true/false だけ）。違えば Bad。"""
    try:
        m = json.loads(body.decode("utf-8"), parse_float=_no_const, parse_constant=_no_const)
    except (ValueError, UnicodeDecodeError):
        raise Bad("json") from None
    if not isinstance(m, dict):
        raise Bad("json")
    for v in m.values():
        if isinstance(v, (bool, str)) or (isinstance(v, int) and len(str(v)) <= 18):
            continue
        raise Bad("json")
    return m


def jframe(m):
    body = json.dumps(m, separators=(",", ":")).encode("utf-8")
    return bytes([T_JSON]) + len(body).to_bytes(2, "big") + body


def fp8(fp):
    return fp[:8] if fp else "-"


def _trim(d, keep):
    """古く入れた物から捨てて keep の 3/4 まで減らす（辞書は入れた順）。"""
    while len(d) > keep * 3 // 4:
        del d[next(iter(d))]


class Rate:
    """knock の数。（fp・呼んだ側の住所）ごとに 1分・1時間、fp 全体で 1時間。now は time.monotonic の値。"""

    def __init__(self, per_min, per_hour, fp_hour, keep=KEEP):
        self.per_min, self.per_hour, self.fp_hour, self.keep = per_min, per_hour, fp_hour, keep
        self.pair, self.fp = {}, {}

    @staticmethod
    def _recent(d, k, now):
        q = d.get(k)
        if q is None:
            return []
        q[:] = [t for t in q if now - t < 3600]
        if not q:
            del d[k]
        return q

    def _pair_full(self, q, now):
        return len(q) >= self.per_hour or sum(1 for t in q if now - t < 60) >= self.per_min

    def ok(self, fp, ip, now):
        if self._pair_full(self._recent(self.pair, (fp, ip), now), now):
            return False
        return len(self._recent(self.fp, fp, now)) < self.fp_hour

    def add(self, fp, ip, now):
        for d, k, full in ((self.pair, (fp, ip), self._pair_full), (self.fp, fp, lambda q, t: len(q) >= self.fp_hour)):
            q = d.pop(k, [])
            q.append(now)
            d[k] = q                     # 後ろへ付け直す＝辞書は最後に足した順
            if len(d) > self.keep:
                self._shrink(d, now, full)

    def _shrink(self, d, now, full):
        """1時間を過ぎた分を捨て、それでも多ければ、今縛っていない組の古い方から捨てる（縛っている組は最後まで残す）。"""
        for kk in list(d):
            self._recent(d, kk, now)
        target = self.keep * 3 // 4
        if len(d) > self.keep:
            for kk in [kk for kk, q in d.items() if not full(q, now)]:
                if len(d) <= target:
                    break
                del d[kk]
        if len(d) > self.keep:
            _trim(d, self.keep)


class Slots:
    """全体と住所ごとの数。take は返す関数か None（満ちている）。返す関数は何度呼んでもよい。"""

    def __init__(self, total, per_ip):
        self.total, self.per_ip = total, per_ip
        self.by_ip = {}
        self.n = 0

    def __len__(self):
        return self.n

    def take(self, ip):
        if self.n >= self.total or self.by_ip.get(ip, 0) >= self.per_ip:
            return None
        self.n += 1
        self.by_ip[ip] = self.by_ip.get(ip, 0) + 1
        held = [True]

        def release():
            if held[0]:
                held[0] = False
                self.n -= 1
                k = self.by_ip[ip] - 1
                if k:
                    self.by_ip[ip] = k
                else:
                    del self.by_ip[ip]
        return release


class Waiter:
    """受け手の待ちの線1本（TLS の中）。"""

    def __init__(self, fp, ip, reader, writer):
        self.fp, self.ip, self.reader, self.writer = fp, ip, reader, writer
        self.t0 = self.last = time.monotonic()
        self.called = False      # この線（か替えた前の線）に knock を送った
        self.closed = False
        self.tasks = ()


class Call:
    """呼び出し待ち1つ（knock の後・J の前）。"""

    def __init__(self, fp, fut):
        self.fp, self.fut = fp, fut


class Pipe:
    """素通し1組の時刻と量。"""

    def __init__(self, loop):
        self.t0 = self.last = time.monotonic()
        self.n = [0, 0]          # 回線→受け手・受け手→回線
        self.wake = loop.create_future()

    def poke(self):
        if not self.wake.done():
            self.wake.set_result(None)


class Line(asyncio.Protocol):
    """暗号なしの線（D・J・W）。素通しの前は受けた字を少し溜め、素通しの後は相手の線へその場で渡す。"""
    HOLD = 65536

    def __init__(self, relay):
        self.relay = relay
        self.t = None
        self.peer = self.pipe = None
        self.i = 0
        self.buf = bytearray()
        self.gone = asyncio.get_running_loop().create_future()
        self.handed = False      # J の線を D の側へ渡した（D の側が閉じる）
        self.piped = False
        self.stuck = None        # 送りが溜まって止まった時刻

    def connection_made(self, t):
        self.t = t
        self.relay.lines.add(self)

    def data_received(self, data):
        p = self.pipe
        if p is None:
            self.buf += data
            if len(self.buf) >= self.HOLD:
                self.t.pause_reading()
            return
        p.last = time.monotonic()
        p.n[self.i] += len(data)
        self.peer.t.write(data)

    def eof_received(self):
        self._end("閉じた")
        return False             # 半分だけ閉じた線は持たない

    def connection_lost(self, exc):
        self.relay.lines.discard(self)
        self._end("切れた")

    def _end(self, why):
        if not self.gone.done():
            self.gone.set_result(why)
        if self.pipe is not None:
            self.pipe.poke()

    def pause_writing(self):
        self.stuck = time.monotonic()
        if self.peer is not None:
            self.peer.t.pause_reading()
        if self.pipe is not None:
            self.pipe.poke()

    def resume_writing(self):
        self.stuck = None
        if self.peer is not None:
            self.peer.t.resume_reading()

    def reply(self, text):
        self.t.write(text.encode("ascii") + b"\n")


# ---- 中継

class Relay:
    def __init__(self, cfg=None):
        self.cfg = (cfg or Config()).check()
        c = self.cfg
        self.nets = tuple(ipaddress.IPv4Network(n, strict=False) for n in c.allow)
        self.waiters = {}        # fp → Waiter
        self.appear = {}         # fp → {Future}（D が現れるのを待っている）
        self.pending = {}        # tun → Call
        self.pipes = set()
        self.lines = set()       # 開いている暗号なしの線
        self.shutting = set()    # 閉じている途中の transport（close_sec で切り捨てる）
        self.loose = Slots(c.loose_max, c.loose_per_ip)
        self.tubes = Slots(c.tube_max, c.tube_per_ip)
        self.rate = Rate(c.knock_per_min, c.knock_per_hour, c.knock_fp_hour)
        self.called = {}         # fp → 最後に呼んだ時刻（古い順）
        self.quiet = {}          # （種類・住所）→ [最後に書いた時刻, まとめた数]
        self.tasks = set()
        self.sock = None
        self.port = None
        self.closing = False
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE   # 鎖や名前は見ない＝握手が通った（鍵の持ち主）事だけを見る
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        self.ctx = ctx

    # -- 起こす・止める

    async def start(self):
        c = self.cfg
        self.sock = socket.create_server((c.bind, c.port), family=socket.AF_INET, backlog=512)
        self.sock.setblocking(False)
        self.port = self.sock.getsockname()[1]
        self._accept_task = asyncio.create_task(self._accept())
        log.info("待ち受けを始めました %s:%d（ping %s 秒）", c.bind, self.port, c.ping)

    async def stop(self):
        self.closing = True
        t = getattr(self, "_accept_task", None)
        if t is not None:     # 受けの待ちを止めてから socket を閉じる（Windows は逆だと取り消しが失敗する）
            t.cancel()
            await asyncio.wait({t}, timeout=3)
        if self.sock is not None:
            self.sock.close()
        for w in list(self.waiters.values()):
            self._drop(w, "止める", abort=True)
        for t in list(self.tasks):
            t.cancel()
        if self.tasks:
            await asyncio.wait(self.tasks, timeout=3)
        for ln in list(self.lines):
            ln.t.abort()
        for tr in list(self.shutting):
            tr.abort()
        self.shutting.clear()
        log.info("止めました")

    async def _accept(self):
        loop = asyncio.get_running_loop()
        while not self.closing:
            try:
                conn, addr = await loop.sock_accept(self.sock)
            except asyncio.CancelledError:
                raise
            except OSError as e:
                if self.closing:
                    break
                self._note("accept", "-", logging.WARNING, "受けられません: %s", e)
                await asyncio.sleep(0.2)
                continue
            t = asyncio.create_task(self._conn(conn, addr[0]))
            self.tasks.add(t)
            t.add_done_callback(self.tasks.discard)

    # -- 閉じる・記録

    def _shut(self, tr, abort=False):
        """線を閉じる。abort＝溜まった送りを捨てて今すぐ。そうでなければ close_sec だけ出し切るのを待ってから捨てる。"""
        if abort:
            self.shutting.discard(tr)
            tr.abort()
            return
        if not tr.is_closing():
            tr.close()
        self.shutting.add(tr)
        asyncio.get_running_loop().call_later(self.cfg.close_sec, self._reap, tr)

    def _reap(self, tr):
        self.shutting.discard(tr)
        tr.abort()               # 閉じ終わっていれば何もしない

    def _note(self, kind, ip, level, msg, *args):
        """同じ住所の同じ断りは log_every の間に1行へまとめる。"""
        now = time.monotonic()
        key = (kind, ip)
        q = self.quiet.get(key)
        if q is not None and now - q[0] < self.cfg.log_every:
            q[1] += 1
            return
        self.quiet.pop(key, None)
        self.quiet[key] = [now, 0]
        if len(self.quiet) > KEEP:
            _trim(self.quiet, KEEP)
        if q is not None and q[1]:
            msg += "（前の記録からほか %d 件）" % q[1]
        log.log(level, msg, *args)

    def _mark_called(self, w):
        w.called = True
        self.called.pop(w.fp, None)
        self.called[w.fp] = time.monotonic()
        if len(self.called) > KEEP:
            _trim(self.called, KEEP)

    def _was_called(self, w, now):
        t = self.called.get(w.fp)
        return w.called or (t is not None and now - t < self.cfg.called_keep)

    # -- 1本の線

    async def _read_head(self, sock):
        """頭の1行を1バイトずつ読む（LF の後ろ＝握手の頭を読み込まない）。長すぎる・途中で閉じた時は None。"""
        loop = asyncio.get_running_loop()
        buf = bytearray()
        while len(buf) < self.cfg.head_max:
            b = await loop.sock_recv(sock, 1)
            if not b:
                return None
            if b == b"\n":
                return bytes(buf)
            buf += b
        return None

    async def _conn(self, sock, ip):
        line = None
        handed = False   # 待ち（A）は _attach が socket を持って閉じる
        release = None
        try:
            if not allowed(ip, self.nets):
                self._note("deny", ip, logging.INFO, "許していない住所 %s", ip)
                return
            release = self.loose.take(ip)
            if release is None:
                self._note("loose", ip, logging.WARNING, "役の決まっていない線が多すぎる 住所 %s", ip)
                return
            sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            try:
                head = await asyncio.wait_for(self._read_head(sock), self.cfg.head_sec)
            except (asyncio.TimeoutError, OSError):
                head = None
            head = parse_head(head) if head is not None else None
            if head is None:
                self._note("head", ip, logging.INFO, "頭の1行が無い・違う 住所 %s", ip)
                return
            kind, arg = head
            if kind == "J":
                release()      # 素通しに入る線は数えない
            if kind == "A":
                handed = True
                await self._attach(sock, ip, release)
                return
            _, line = await asyncio.get_running_loop().connect_accepted_socket(lambda: Line(self), sock)
            handed = True
            if kind == "D":
                await self._dial(arg, ip, line, release)
            elif kind == "J":
                self._join(arg, ip, line)
            else:
                w = self.waiters.get(arg)
                line.reply("OK" if w is not None and await self._alive(w) else "NO offline")
        except asyncio.CancelledError:
            raise
        except Exception:   # 1本の線の失敗で係を止めない
            log.warning("思っていない失敗 住所 %s", ip, exc_info=True)
        finally:
            if release is not None:
                release()
            if line is not None:
                if not line.handed:
                    self._shut(line.t)
            elif not handed:
                sock.close()

    # -- A: 待ち

    async def _attach(self, sock, ip, release):
        c = self.cfg
        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection(sock=sock, ssl=self.ctx, server_hostname="",
                                        ssl_handshake_timeout=c.hs_sec, ssl_shutdown_timeout=c.hs_sec),
                c.hs_sec + 1)
        except (asyncio.TimeoutError, OSError, ssl.SSLError) as e:
            self._note("hs", ip, logging.INFO, "握手できず 住所 %s: %s", ip, e.__class__.__name__)
            sock.close()
            return
        except asyncio.CancelledError:
            sock.close()
            raise
        finally:
            release()          # 握手が済めば役が決まる（待ちの枠で数える）
        w = None
        why = "失敗"
        try:
            der = writer.get_extra_info("ssl_object").getpeercert(binary_form=True)
            if not der:
                log.info("証明書が無い 住所 %s", ip)
                return
            fp = hashlib.sha256(der).hexdigest()
            old = self.waiters.get(fp)
            if not self._make_room(ip, old):
                self._note("wait", ip, logging.WARNING,
                           "待ちの枠が満ちています（全部が呼ばれた事のある待ち）fp %s 住所 %s", fp8(fp), ip)
                return
            w = Waiter(fp, ip, reader, writer)
            if old is not None:
                w.called = old.called
                self._drop(old, "同じ fp が繋ぎ直した")
            self.waiters[fp] = w
            for f in self.appear.pop(fp, ()):
                if not f.done():
                    f.set_result(None)
            log.info("待ち 入り fp %s 住所 %s（%d 本）", fp8(fp), ip, len(self.waiters))
            ping = max(1, math.ceil(c.ping))   # 枠の値は整数だけ（試験で縮めた小数は切り上げて知らせる）
            if not await self._send(w, {"t": "hi", "v": 2, "ping": ping}):
                why = "hi を送れない"
                return
            rt = asyncio.create_task(self._w_read(w))
            pt = asyncio.create_task(self._w_ping(w))
            w.tasks = (rt, pt)
            done, _ = await asyncio.wait(w.tasks, return_when=asyncio.FIRST_COMPLETED)
            for t in done:
                if not t.cancelled() and t.exception() is None:
                    why = t.result()
        finally:
            if w is not None:
                self._drop(w, why)
            else:
                self._shut(writer.transport)

    def _make_room(self, ip, skip):
        """枠が満ちていれば、呼ばれた事の無い待ちの古い方から切る（skip＝替える前の同じ fp の待ちは数えない）。
        空けられなければ False（skip も残す）。"""
        c = self.cfg
        now = time.monotonic()
        while True:
            every = [w for w in self.waiters.values() if w is not skip]
            same = [w for w in every if w.ip == ip]
            if len(same) >= c.wait_per_ip:
                pool = same
            elif len(every) >= c.wait_max:
                pool = every
            else:
                return True
            free = [w for w in pool if not self._was_called(w, now)]
            if not free:
                return False
            self._drop(min(free, key=lambda w: w.t0), "枠を空けるため追い出し")

    def _drop(self, w, why, abort=False):
        if w.closed:
            return
        w.closed = True
        if self.waiters.get(w.fp) is w:
            del self.waiters[w.fp]
        for t in w.tasks:
            if t is not asyncio.current_task():
                t.cancel()
        self._shut(w.writer.transport, abort)
        log.info("待ち 切れ fp %s 住所 %s（%s）", fp8(w.fp), w.ip, why)

    async def _send(self, w, m):
        if w.closed:
            return False
        try:
            w.writer.write(jframe(m))
            await asyncio.wait_for(w.writer.drain(), self.cfg.send_sec)
            return True
        except (asyncio.TimeoutError, OSError, ssl.SSLError, RuntimeError):
            return False

    async def _w_read(self, w):
        """受け手から来る枠: pong・deny だけ。ほかは切る。"""
        r = w.reader
        try:
            while True:
                h = await r.readexactly(3)
                n = int.from_bytes(h[1:3], "big")
                if h[0] != T_JSON or n > self.cfg.frame_max:
                    return "知らない枠"
                m = jload(await r.readexactly(n))
                t = m.get("t")
                if t == "pong":
                    w.last = time.monotonic()
                elif t == "deny" and isinstance(m.get("tun"), str):
                    call = self.pending.get(m["tun"])
                    if call is not None and call.fp == w.fp and not call.fut.done():
                        call.fut.set_result(("deny",))
                else:
                    return "知らない t"
        except asyncio.IncompleteReadError:
            return "閉じた"
        except Bad:
            return "読めない枠"
        except (OSError, ssl.SSLError) as e:
            return e.__class__.__name__

    async def _alive(self, w):
        """W の答えの前に、待ちが本当に生きているか。最後の pong が probe_fresh より古ければ ping を送り probe_sec 待つ。
        来なければ「居ない」と答える（相手が Wi-Fi から消えると閉じる合図が届かず、ping＋grace＝最長 6 分「居る」と答えていた・2026-11-25 実機）。
        待ちは切らない＝眠りで pong が遅れただけの受け手を外さない（本当に消えた線は今までどおり ping＋grace で切れる）。"""
        c = self.cfg
        if w.closed:
            return False
        t = w.last
        if time.monotonic() - t < c.probe_fresh:
            return True
        if not await self._send(w, {"t": "ping"}):
            self._drop(w, "確かめの ping を送れない")
            return False
        end = time.monotonic() + c.probe_sec
        while time.monotonic() < end:
            if w.closed:   # 確かめの間に同じ fp が繋ぎ直した時は、新しい待ちが居れば居る（査読の軽微）
                return self.waiters.get(w.fp) is not None
            if w.last != t:
                return True
            await asyncio.sleep(0.05)
        log.info("確かめ fp %s 住所 %s → pong が来ない（居ないと答えた）", fp8(w.fp), w.ip)
        return False

    async def _w_ping(self, w):
        """間隔ごとに ping。最後の pong（か握手）から ping＋grace を越えたら切る。"""
        c = self.cfg
        next_ping = w.t0 + c.ping
        while True:
            now = time.monotonic()
            dead = w.last + c.ping + c.grace
            if now >= dead:
                return "pong が来ない"
            if now >= next_ping:
                if not await self._send(w, {"t": "ping"}):
                    return "ping を送れない"
                next_ping += c.ping
                continue
            await asyncio.sleep(min(next_ping, dead) - now)

    # -- D: 呼び出し

    async def _find(self, fp):
        """fp の待ち。無ければ appear_sec まで現れるのを待つ。"""
        w = self.waiters.get(fp)
        if w is not None:
            return w
        f = asyncio.get_running_loop().create_future()
        self.appear.setdefault(fp, set()).add(f)
        try:
            await asyncio.wait({f}, timeout=self.cfg.appear_sec)
        finally:
            s = self.appear.get(fp)
            if s is not None:
                s.discard(f)
                if not s:
                    del self.appear[fp]
            f.cancel()
        return self.waiters.get(fp)

    async def _dial(self, fp, ip, d, release):
        c = self.cfg
        w = await self._find(fp)
        release()              # 現れ待ちが済めば役が決まる（この後は呼び出し待ち・素通しの枠で数える）
        if w is None:
            log.info("呼び出し fp %s 住所 %s → 居ない", fp8(fp), ip)
            d.reply("NO offline")
            return
        now = time.monotonic()
        if not self.rate.ok(fp, ip, now):
            self._note("rate", ip, logging.INFO, "呼び出し fp %s 住所 %s → 回数の上限", fp8(fp), ip)
            d.reply("NO rate")
            return
        tube = self.tubes.take(ip)
        if tube is None:
            self._note("tube", ip, logging.WARNING, "呼び出し fp %s 住所 %s → 呼び出し待ち・素通しの枠が満ちた", fp8(fp), ip)
            d.reply("NO full")
            return
        self.rate.add(fp, ip, now)
        tun = secrets.token_hex(16)
        call = Call(fp, asyncio.get_running_loop().create_future())
        self.pending[tun] = call
        try:
            self._mark_called(w)
            ok = await self._send(w, {"t": "knock", "tun": tun})
            cur = self.waiters.get(fp)
            # knock の途中で待ちが替わった＝新しい方へ1回だけ送り直す。knock の drain の間に同じ fp が繋ぎ直した時だけ
            # 起きる（狙って起こせないので試験は無い）
            if cur is not None and cur is not w:
                w = cur
                self._mark_called(w)
                ok = await self._send(w, {"t": "knock", "tun": tun})
            if not ok:
                self._drop(w, "knock を送れない")
                log.info("呼び出し fp %s 住所 %s → knock を送れない", fp8(fp), ip)
                d.reply("NO offline")
                return
            log.info("呼び出し fp %s 住所 %s → knock", fp8(fp), ip)
            await asyncio.wait({call.fut, d.gone}, timeout=c.join_sec, return_when=asyncio.FIRST_COMPLETED)
            if not call.fut.done():
                call.fut.cancel()
                if d.gone.done():
                    log.info("呼び出し fp %s → 呼んだ側が切れた", fp8(fp))
                    return
                log.info("呼び出し fp %s → 入ってこない", fp8(fp))
                d.reply("NO timeout")
                return
            res = call.fut.result()
            if res[0] == "deny":
                log.info("呼び出し fp %s → 受け手が断った", fp8(fp))
                d.reply("NO busy")
                return
            await self._pipe(fp, d, res[1])
        finally:
            self.pending.pop(tun, None)
            if not call.fut.done():
                call.fut.cancel()
            elif not call.fut.cancelled():
                r = call.fut.result()
                if r[0] == "join" and not r[1].piped:   # 素通しに入る前に取り消された
                    self._shut(r[1].t, abort=True)
            tube()

    # -- J: 素通しに入る

    def _join(self, tun, ip, j):
        call = self.pending.pop(tun, None)
        if call is None or call.fut.done():
            log.info("素通し 知らない管 住所 %s", ip)
            j.reply("NO gone")
            return
        j.handed = True          # 線は D の側が流して閉じる
        call.fut.set_result(("join", j))

    async def _pipe(self, fp, d, j):
        """2本の線を両方向にそのまま流す。片方が閉じたら両方閉じる。最長・無通信・捌けないで切る。"""
        c = self.cfg
        loop = asyncio.get_running_loop()
        p = Pipe(loop)
        self.pipes.add(p)
        d.peer, j.peer, d.pipe, j.pipe, d.i, j.i = j, d, p, p, 0, 1
        d.piped = j.piped = True
        why, abort = "止める", True
        try:
            j.reply("OK")
            d.reply("OK")
            for a in (d, j):
                a.t.resume_reading()
            for a in (d, j):         # OK の前に届いていた字（溜めていた分）を渡す
                if a.buf:
                    p.n[a.i] += len(a.buf)
                    a.peer.t.write(bytes(a.buf))
                    a.buf.clear()
            log.info("素通し 始め fp %s", fp8(fp))
            while True:
                if d.gone.done() or j.gone.done():
                    why, abort = "片方が閉じた", False
                    break
                now = time.monotonic()
                stops = [(p.t0 + c.pipe_max, "最長"), (p.last + c.pipe_idle, "何も流れない")]
                stops += [(a.stuck + c.pipe_send_sec, "捌けない") for a in (d, j) if a.stuck is not None]
                at, reason = min(stops)
                if now >= at:
                    why = reason
                    break
                if p.wake.done():
                    p.wake = loop.create_future()
                await asyncio.wait({d.gone, j.gone, p.wake}, timeout=at - now, return_when=asyncio.FIRST_COMPLETED)
        finally:
            self.pipes.discard(p)
            for a in (d, j):
                self._shut(a.t, abort)
                a.peer = a.pipe = None
            log.info("素通し 終わり fp %s（%s）%.0f 秒 回線→受け手 %d バイト・受け手→回線 %d バイト",
                     fp8(fp), why, time.monotonic() - p.t0, p.n[0], p.n[1])


# ---- 起こす

PRIO = {logging.DEBUG: 7, logging.INFO: 6, logging.WARNING: 4, logging.ERROR: 3, logging.CRITICAL: 2}


class JournalFormatter(logging.Formatter):
    """journal へ出す時は頭に <重さ> を付ける（journalctl -p warning で警告だけ拾える）。"""

    def format(self, record):
        return "<%d>%s" % (PRIO.get(record.levelno, 6), super().format(record))


def setup_log(path):
    if path:
        h, f = logging.FileHandler(path, encoding="utf-8"), logging.Formatter("%(asctime)s %(message)s", "%Y-%m-%d %H:%M:%S")
    else:
        h = logging.StreamHandler(sys.stderr)
        cls = JournalFormatter if os.environ.get("JOURNAL_STREAM") else logging.Formatter
        f = cls("%(asctime)s %(message)s", "%Y-%m-%d %H:%M:%S")
    # 記録の時刻はこの機械の時計（今の地域の時刻）
    h.setFormatter(f)
    log.addHandler(h)
    log.setLevel(logging.INFO)


async def serve(cfg):
    relay = Relay(cfg)
    await relay.start()
    stop = asyncio.Event()
    loop = asyncio.get_running_loop()
    for sig in (getattr(signal, "SIGTERM", None), getattr(signal, "SIGINT", None)):
        if sig is None:
            continue
        try:
            loop.add_signal_handler(sig, stop.set)
        except (NotImplementedError, RuntimeError, ValueError):
            pass   # Windows は Ctrl-C が KeyboardInterrupt で来る
    try:
        await stop.wait()
    finally:
        await relay.stop()


def main(argv=None):
    ap = argparse.ArgumentParser(description="つむぎの中継（PROTOCOL-relay.md）")
    ap.add_argument("--bind", default="0.0.0.0")
    ap.add_argument("--port", type=int, default=PORT)
    ap.add_argument("--allow", action="append", default=[], help="既定の網に足す網（試験・公開の既定で LAN から使う時・何回でも）")
    ap.add_argument("--defaults", default=None, help="組む時の既定のファイル（既定: relay.py の隣の defaults.properties か ../private/defaults.properties）")
    ap.add_argument("--public", action="store_true", help="既定のファイルが無い時に公開の既定（Tailscale と --allow だけ）で起きる")
    ap.add_argument("--ping", type=int, default=None, help="合図の間隔（秒・既定 300）")
    ap.add_argument("--log", default=None, help="記録のファイル（無ければ stderr）")
    a = ap.parse_args(argv)
    kw = {"bind": a.bind, "port": a.port, "allow": tuple(a.allow)}
    if a.ping is not None:
        kw["ping"] = a.ping
    try:
        load_defaults(a.defaults, public=True if a.public else None)
        cfg = Config.from_env(**kw).check()
        cfg.allow = tuple(str(ipaddress.IPv4Network(n, strict=False)) for n in cfg.allow)
    except ValueError as e:
        print("relay.py: 設定が変です: %s" % e, file=sys.stderr)
        return 2
    setup_log(a.log)
    log.info("通す網: %s（%s）%s", ",".join(str(n) for n in NETS), NETS_FROM, "・足した網 " + ",".join(cfg.allow) if cfg.allow else "")
    try:
        asyncio.run(serve(cfg))
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    sys.exit(main())
