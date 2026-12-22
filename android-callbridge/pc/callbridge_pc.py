"""android-callbridge の PC の受け手。回線の電話に来た電話をこの PC で鳴らし、PC のマイクとスピーカーで話す。

Python の標準の部品だけ（証明書づくりだけ Git for Windows の openssl.exe を1回呼ぶ）。繋ぎの言葉は ../PROTOCOL.md が正。
アプリの名前と印（アイコン）は ../brand.json の1か所（読むのは brand.py）。
  serve      電話を待つ（0.0.0.0:18780・TLS）＋窓の口（127.0.0.1:18781・HTTP と WebSocket）。通知領域（タスクトレイ）に印を出して
             居続け（tray.py）、鳴ったら小窓を出して鳴らす。もう動いていれば、その本体の窓を開いて終わる（二重に起きない）
  open       動いている受け手に本体の窓（接続先の電話の一覧・電話を追加・マイクの試し）を出させる（動いていなければ起こす）
  status     動いているか・口・電話の数（札は出さない）
  restart    動いている受け手を止めて起こし直す（版を上げた後・管理者の許しは要らない）
  install    ログオンで起こす・デスクトップの近道・防火壁の規則2本・受け手を起こす（--dry-run はするだけ出す・
             --keep-firewall は防火壁に触らない＝版や名前を替えた後の入れ直し・管理者の許しは要らない）
  uninstall  上の逆（置き場の電話・証明書は残す）
  ulaw-table -32768〜32767 の μ-law の符号を 1 行 1 個の 16 進で出す（電話側の Pcm.java と突き合わせる）
置き場: %LOCALAPPDATA%/tsumugi/（試験は環境変数 CALLBRIDGE_HOME）。
"""
import argparse
import array
import base64
import ctypes
import hashlib
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import select
import socket
import ssl
import struct
import subprocess
import sys
import threading
import time
import urllib.parse
import urllib.request
import wave

HERE = os.path.dirname(os.path.abspath(__file__))
UI_DIR = os.path.join(HERE, "ui")
sys.path.insert(0, HERE)
import brand  # noqa: E402
import qr  # noqa: E402


def load_brand():
    """名前と印（../brand.json）。読めない時も受け手は起きる（名前は元の物・印は丸だけ・訳は serve が記録に書く）。"""
    try:
        return brand.load()
    except Exception as e:   # noqa: BLE001 — 名前と印のために受け手が起きないのは困る
        return {"name": "電話つなぎ", "old_names": [], "glyph": [{"k": "disc", "c": [24, 24], "r": 20, "col": "main"}],
                "error": "%s: %s" % (type(e).__name__, str(e)[:120])}


BRAND = load_brand()
APP = BRAND["name"]
# 頁のファイル（ui/*.html）に書いてある名前。置き字（__APP__ 等）にしない＝リポジトリが新しくなった後も動いたままの
# 古い受け手（0.1・この字を替えずに出す）が、窓の題「電話つなぎ ― 着信」で着信の小窓を探して手前に出せるように
PAGE_NAME = "電話つなぎ"
VERSION = "0.3.1"   # 0.3.1（12/22）: 新しい版を自分で見つけて起こし直す（CodeWatch）
PORT = 18780
UI_PORT = 18781
PROTO = 1
T_JSON, T_AUDIO = 0x4A, 0x41   # 'J'・'A'
MAX_JSON, MAX_AUDIO = 4096, 1920
LIMITS = {T_JSON: MAX_JSON, T_AUDIO: MAX_AUDIO}
# 0.5.11: 許す網（電話側の core/Nets と同じ決まり）。範囲は組む時の既定＝../private/defaults.properties の lan.nets（公開用の写しには載らない）。
#   無ければ公開の既定 "wifi"＝この PC の私用の網（10/8・172.16/12・192.168/16）の住所と同じ /24 の相手だけ・と Tailscale。
#   範囲は私用の網の中・/16〜/30 だけ（違えば LAN 無し＝Tailscale だけ＝一番狭い側）。
TS_NET = ipaddress.IPv4Network("100.64.0.0/10")
PRIVATE_NETS = (ipaddress.IPv4Network("10.0.0.0/8"), ipaddress.IPv4Network("172.16.0.0/12"), ipaddress.IPv4Network("192.168.0.0/16"))
DEFAULTS_PATH = os.path.join(HERE, "..", "private", "defaults.properties")
PUBLIC_MARK = os.path.join(HERE, "..", "..", ".baton-public-copy")   # 公開用の写しの根の印（写しを作る台本が置く）


def read_defaults(path=DEFAULTS_PATH):
    """private/defaults.properties の「鍵=値」（無ければ None・あるのに読めない＝字の形が違う等は {}＝LAN 無しに倒す）。"""
    try:
        with open(path, encoding="utf-8") as f:
            text = f.read()
    except FileNotFoundError:
        return None
    except (OSError, UnicodeDecodeError):
        return {}
    out = {}
    for line in text.splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def parse_lan_nets(spec):
    """lan.nets の字 → (wifi か, 範囲の並び)。読めなければ ValueError（defaults.sh・core/Nets と同じ決まり）。"""
    if spec == "wifi":
        return True, ()
    parts = spec.split(",")
    if not 1 <= len(parts) <= 8:
        raise ValueError("lan.nets は 1〜8 個")
    out = []
    for p in parts:
        cidr, eq, name = p.partition("=")
        if eq and (not 1 <= len(name) <= 16 or any(c in name for c in '="\\')):
            raise ValueError("lan.nets の名前が違う: %s" % p)
        if not re.fullmatch(r"(0|[1-9]\d{0,2})(\.(0|[1-9]\d{0,2})){3}/[1-9]\d?", cidr):
            raise ValueError("lan.nets の形が違う: %s" % p)
        n = ipaddress.IPv4Network(cidr)   # 網の頭でなければ ValueError
        if not 16 <= n.prefixlen <= 30 or not any(n.subnet_of(q) for q in PRIVATE_NETS):
            raise ValueError("lan.nets は私用の網の中・/16〜/30: %s" % p)
        out.append(n)
    return False, tuple(out)


def use_nets(spec):
    """許す網を替える（起動の時・試験）。読めない字なら ValueError で替えない。"""
    global LAN_WIFI, LAN_NETS, NETS, ROUTE_PROBES
    wifi, lans = parse_lan_nets(spec)
    LAN_WIFI, LAN_NETS = wifi, lans
    NETS = lans + (TS_NET,)   # LAN を先・Tailscale を後（QR の住所の並びもこの順）
    # この PC の住所を知る道（UDP の connect は何も送らない）: 範囲ごとに頭＋1・wifi は既定の道（説明用の住所 192.0.2.1 へ出る口）。最後は Tailscale
    ROUTE_PROBES = tuple(str(n.network_address + 1) for n in lans) + (("192.0.2.1",) if wifi else ()) + ("100.100.100.100",)


def load_nets(path=DEFAULTS_PATH):
    """組む時の既定を読む。ファイルが無い時は公開用の写しの中（印がある）なら公開の既定 wifi・でなければ LAN 無し（defaults.sh と同じ見分け）。
    あるのに lan.nets が空か読めなければ LAN 無し＝Tailscale だけ（一番狭い側）。使った字を返す（LAN 無しは ""）。"""
    global LAN_WIFI, LAN_NETS, NETS, ROUTE_PROBES
    d = read_defaults(path)
    spec = ("wifi" if os.path.isfile(PUBLIC_MARK) else "") if d is None else d.get("lan.nets", "")
    try:
        use_nets(spec)
    except ValueError:
        LAN_WIFI, LAN_NETS, NETS, ROUTE_PROBES = False, (), (TS_NET,), ("100.100.100.100",)
        spec = ""
    return spec


LAN_WIFI, LAN_NETS, NETS, ROUTE_PROBES = False, (), (TS_NET,), ("100.100.100.100",)
LAN_SPEC = load_nets()
NAME_SEC = 5.0          # 名乗りまでの長さ
PREAUTH_MAX = 16        # 名乗り前の線の数（全体）
PREAUTH_PER_IP = 3      # 名乗り前の線の数（住所ごと＝1台で埋められない）
UI_MAX = 32             # 窓の口の同時の線
# 着信の状態ごとの締め切り（秒）。answering＝電話側の応答の順番待ち最大 30 秒＋応答の待ち 10 秒＋余裕
CALL_LIMITS = {"ringing": 180.0, "answering": 45.0, "rejecting": 10.0, "hanging": 10.0}
# 断りの締め出しはしない（札 256bit・合言葉 128bit＝当て推量は通らない。締め出すと網の中の誰かが本物の電話を締め出せる）＝記録に残すだけ
PAIR_SEC = 300.0
DEAD_SEC = 15.0
BACK_MAX_SEC = 120       # ring の back（繋ぎ直しを待つ秒）の上限（0.5.4）
BACK_SLACK_SEC = 20.0    # 電話の待ちに足す余裕（電話が切れたと気づくのは最大 DEAD_SEC 遅い）
RING_TITLE = APP + " ― 着信"
MAIN_TITLE = APP
BROWSER_CLASS = "Chrome_WidgetWin_1"   # Edge・Chrome の窓の種類（題名が同じだけの他のアプリの窓を閉じない）
RUN_KEY = r"Software\Microsoft\Windows\CurrentVersion\Run"
RUN_NAME = "tsumugi"
RULE_TS, RULE_LAN = "callbridge Tailscale", "callbridge LAN"
SHORTCUT = APP + ".lnk"
HEX16, HEX32, HEX64 = re.compile(r"[0-9a-f]{16}"), re.compile(r"[0-9a-f]{32}"), re.compile(r"[0-9a-f]{64}")


def say(s):
    """pythonw では stdout が無い。"""
    if sys.stdout is not None:
        print(s, flush=True)


def local_time(t=None, fmt="%Y-%m-%d %H:%M:%S"):
    """この PC の時計（今の地域の時刻）の字。"""
    return time.strftime(fmt, time.localtime(time.time() if t is None else t))


# ---- 置き場

def home():
    base = os.environ.get("CALLBRIDGE_HOME")
    if base:
        return base
    local = os.environ.get("LOCALAPPDATA") or os.path.join(os.path.expanduser("~"), "AppData", "Local")
    return os.path.join(local, "tsumugi")


def run(cmd, timeout=30, input=None, env=None):
    try:
        p = subprocess.run(cmd, capture_output=True, text=True, timeout=timeout, input=input, encoding="utf-8",
                           errors="replace", creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0), env=env)
        return p.returncode, (p.stdout or "") + (p.stderr or "")
    except (OSError, subprocess.SubprocessError) as e:
        return -1, str(e)


def restrict(path, runner=run):
    """本人だけ読める形に（Windows の icacls・受け継ぐ許しを外して自分だけ）。失敗は返すだけ。"""
    if os.name != "nt":
        try:
            os.chmod(path, 0o600)
            return True
        except OSError:
            return False
    user = os.environ.get("USERNAME", "")
    if not user:
        return False
    rc, _ = runner(["icacls", path, "/inheritance:r", "/grant:r", "%s:F" % user], timeout=15)
    return rc == 0


class Log:
    """置き場の callbridge.log（番号・名前・札・合言葉は書かない＝呼ぶ側が書かない・ここは時刻を付けて足すだけ）。"""

    def __init__(self, path, echo=False):
        self.path, self.echo = path, echo
        self.lock = threading.Lock()

    def __call__(self, msg):
        line = "%s %s" % (local_time(), msg)
        with self.lock:
            try:
                if os.path.isfile(self.path) and os.path.getsize(self.path) > 512 * 1024:
                    os.replace(self.path, self.path + ".1")
                with open(self.path, "a", encoding="utf-8") as f:
                    f.write(line + "\n")
            except OSError:
                pass
        if self.echo:
            say(line)


# ---- μ-law（Pcm.java と同じ値）

BIAS, CLIP = 0x84, 32635


def ulaw1(s):
    sign = 0
    if s < 0:
        s = -s
        sign = 0x80
    if s > CLIP:
        s = CLIP
    s += BIAS
    exp, mask = 7, 0x4000
    while (s & mask) == 0 and exp > 0:
        exp -= 1
        mask >>= 1
    man = (s >> (exp + 3)) & 0x0F
    return ~(sign | (exp << 4) | man) & 0xFF


def _unulaw1(i):
    u = ~i & 0xFF
    t = (((u & 0x0F) << 3) + BIAS) << ((u & 0x70) >> 4)
    return BIAS - t if u & 0x80 else t - BIAS


ENC = bytes(ulaw1(v - 65536 if v >= 32768 else v) for v in range(65536))   # 添え字＝16bit の値の下 16 ビット
DEC = [_unulaw1(i) for i in range(256)]
_DEC2 = [struct.pack("<h", v) for v in DEC]


def ulaw_encode(pcm_le):
    """Int16（小さい方が先）→ μ-law。"""
    a = array.array("H")
    a.frombytes(pcm_le[:len(pcm_le) - len(pcm_le) % 2])
    if sys.byteorder != "little":
        a.byteswap()
    return bytes(map(ENC.__getitem__, a))


def ulaw_decode(u):
    """μ-law → Int16（小さい方が先）。"""
    return b"".join(map(_DEC2.__getitem__, u))


# ---- 枠と JSON

class Bad(Exception):
    """線を切る。"""


def pack(t, body):
    lim = LIMITS.get(t)
    if lim is None or len(body) > lim:
        raise Bad("frame")
    return bytes([t]) + struct.pack(">H", len(body)) + body


class Frames:
    """受けた字の並びから枠を切り出す（途中で切れても溜めて待つ）。知らない種別・上限越えは Bad。"""

    def __init__(self):
        self.buf = bytearray()

    def feed(self, data):
        self.buf += data
        out = []
        while len(self.buf) >= 3:
            t, n = self.buf[0], (self.buf[1] << 8) | self.buf[2]
            lim = LIMITS.get(t)
            if lim is None or n > lim:
                raise Bad("frame")
            if len(self.buf) < 3 + n:
                break
            out.append((t, bytes(self.buf[3:3 + n])))
            del self.buf[:3 + n]
        return out


def _no_const(x):
    raise Bad("json")


def jload(body):
    """入れ子の無い JSON（値は文字列・整数・true/false だけ）。違えば Bad。"""
    if len(body) > MAX_JSON:
        raise Bad("json")
    try:
        m = json.loads(body.decode("utf-8"), parse_float=_no_const, parse_constant=_no_const)
    except (ValueError, UnicodeDecodeError):
        raise Bad("json") from None
    if not isinstance(m, dict):
        raise Bad("json")
    for v in m.values():
        if isinstance(v, bool) or isinstance(v, str):
            continue
        if isinstance(v, int) and len(str(v)) <= 18:
            continue
        raise Bad("json")
    return m


def jdump(m):
    return json.dumps(m, ensure_ascii=False, separators=(",", ":")).encode("utf-8")


def jframe(m):
    return pack(T_JSON, jdump(m))


def clean_name(s, n=40):
    """画面に出す名前（制御の字を抜いて丸める）。"""
    if not isinstance(s, str):
        return ""
    s = "".join(c for c in s if c.isprintable()).strip()
    return s[:n]


# ---- 0.5.13（2(b)・PROTOCOL-dial.md「段C」）: 回線の電話の連絡先を名前で引く・札でかける（言葉だけ・画面は後）
# Java の core/BookWire と同じ形。PC が送るのは名前の字（find）と札（ref）とアプリ名（表の線の印）だけ。番号は回線の電話から来ない。

BOOK_Q_MAX = 20
BOOK_HITS_MAX = 8
BOOK_WHY = ("deny", "rate", "form", "fail")
# 取り次ぐ通話アプリの表の線の印（Java の core/VoipApps と同じ並び）
VOIP_APP_IDS = ("line", "whatsapp", "wabiz", "telegram", "messenger")
_REF = re.compile(r"[0-9a-f]{32}")


def book_find(q, n):
    """find を作る（q＝名前の字・前後の空白を除き BOOK_Q_MAX 字まで・n＝1〜999999）。
    名前の字が無い・数字か + が1つでもある（番号で持ち主を当てる口にしない＝Java の BookWire.query と同じ）・空なら None。"""
    if not isinstance(q, str) or any(c.isdecimal() or c in "+＋" for c in q):
        return None
    q = clean_name(q, BOOK_Q_MAX).strip()   # 切った後の空白も除く（Java の Line.clean と同じ）
    if not q or not any(c.isalpha() for c in q):
        return None
    if not isinstance(n, int) or isinstance(n, bool) or not 1 <= n <= 999999:
        return None
    return {"t": "find", "q": q, "n": n}


def book_hits(m):
    """found を読む: [(名前, 札)…]（BOOK_HITS_MAX まで・札の形の違う物は捨てる）と訳（deny・rate・form・fail・無ければ ""）。"""
    if not isinstance(m, dict) or m.get("t") != "found":
        return [], ""
    k = m.get("k", 0)
    if not isinstance(k, int) or isinstance(k, bool):
        k = 0
    out = []
    for i in range(max(0, min(BOOK_HITS_MAX, k))):
        r = m.get("r%d" % i)
        if isinstance(r, str) and _REF.fullmatch(r):
            out.append((clean_name(m.get("w%d" % i, "")).strip(), r))
    why = m.get("why", "")
    return out, why if why in BOOK_WHY else ""


def book_dial(call, ref, app="", name=""):
    """札でかける dial（番号を入れない）。call＝16 進 1〜32 桁・ref＝found の札・app＝表の線の印か ""（SIM）。形が違えば None。"""
    if not isinstance(call, str) or not re.fullmatch(r"[0-9a-f]{1,32}", call):
        return None
    if not isinstance(ref, str) or not _REF.fullmatch(ref):
        return None
    if app and app not in VOIP_APP_IDS:
        return None
    m = {"t": "dial", "call": call, "ref": ref}
    if app:
        m["app"] = app
    n = clean_name(name)
    if n:
        m["name"] = n
    return m


# ---- 網

def _v4(ip):
    try:
        return ipaddress.IPv4Address(ip)
    except ValueError:
        return None


def _private(a):
    return any(a in n for n in PRIVATE_NETS)


_OWN = {"t": 0.0, "lan": ()}


def own_lans():
    """この PC の私用の網の住所（wifi の時に相手と同じ /24 かを見る・10 秒は覚えておく）。"""
    now = time.monotonic()
    if now - _OWN["t"] > 10.0 or not _OWN["t"]:
        _OWN["lan"] = tuple(a for a in (_v4(x) for x in local_ipv4()) if a is not None and _private(a) and not a.is_loopback)
        _OWN["t"] = now
    return _OWN["lan"]


def allowed_peer(ip, own=None):
    """繋いできた相手を受けてよいか。範囲の決まり＝範囲か Tailscale（0.5.10 と同じ）・wifi＝Tailscale か、この PC の私用の網の住所と同じ /24。
    own＝この PC の住所の並び（試験が渡す・無ければ own_lans）。"""
    a = _v4(ip)
    if a is None:
        return False
    if not LAN_WIFI:
        return any(a in n for n in NETS)
    if a in TS_NET:
        return True
    if not _private(a):
        return False
    mine = own_lans() if own is None else tuple(x for x in (_v4(o) for o in own) if x is not None)
    return any(_private(o) and a in ipaddress.IPv4Network("%s/24" % o, strict=False) for o in mine)


def qr_host_ok(h):
    """電話側の Pc.allowedHost と同じ（許す LAN か Tailscale・LAN の .0・.255 は入れない）。この PC の住所を QR に載せてよいか。"""
    a = _v4(h)
    if a is None or str(a) != h:
        return False
    if a in TS_NET:
        return True
    if not (_private(a) if LAN_WIFI else any(a in n for n in LAN_NETS)):
        return False
    return int(h.rsplit(".", 1)[1]) not in (0, 255)


def route_addr(target):
    """target へ出る時のこの PC の住所（UDP の connect は何も送らない）。分からなければ None。"""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((target, 9))
        a = s.getsockname()[0]
        return a if a and a != "0.0.0.0" else None
    except OSError:
        return None
    finally:
        s.close()


def local_ipv4():
    """この PC の IPv4。getaddrinfo（Linux は 127.0.1.1 しか返さないことがある）に、
    許可した LAN と Tailscale へ出る時の住所（route_addr）を足す。重複は除く。"""
    out = []
    try:
        out = [a[4][0] for a in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET)]
    except OSError:
        pass
    out += [a for a in (route_addr(t) for t in ROUTE_PROBES) if a]
    return list(dict.fromkeys(out))


def qr_hosts(addrs):
    """この PC の住所のうち許す網に入る物（LAN を先・Tailscale を後・6 個まで）。"""
    out = []
    for net in (PRIVATE_NETS + (TS_NET,) if LAN_WIFI else NETS):
        for a in addrs:
            if a not in out and qr_host_ok(a) and ipaddress.IPv4Address(a) in net:
                out.append(a)
    return out[:6]


def pc_name(raw=None):
    n = re.sub(r"[^A-Za-z0-9_.\- ]", "", raw if raw is not None else os.environ.get("COMPUTERNAME", "") or socket.gethostname())
    n = n[:32]
    return n if n.strip() else "PC"


def qr_text(name, hosts, port, fp, code):
    return "KCB1|n=%s|h=%s|p=%d|f=%s|c=%s" % (name, ",".join(hosts), port, fp, code)


def qr_svg(text):
    m = qr.encode(text)
    n = len(m)
    w = n + 8
    d = "".join("M%d %dh1v1h-1z" % (x + 4, y + 4) for y in range(n) for x in range(n) if m[y][x])
    return ('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d" shape-rendering="crispEdges">'
            '<rect width="%d" height="%d" fill="#fff"/><path d="%s" fill="#000"/></svg>') % (w, w, w, w, d)


# ---- 証明書

def cert_paths(base=None):
    b = base or home()
    return os.path.join(b, "cert.pem"), os.path.join(b, "cert-key.pem")


def openssl_candidates():
    """openssl の探す順: Git for Windows の mingw64（全員の入れ方・本人だけの入れ方）→ PATH → Git の MSYS 版（usr/bin）。"""
    import shutil
    out = []
    for env, sub in (("ProgramFiles", "Git/mingw64/bin"), ("LOCALAPPDATA", "Programs/Git/mingw64/bin")):
        if os.environ.get(env):
            out.append(os.path.join(os.environ[env], sub, "openssl.exe"))
    out.append(shutil.which("openssl"))
    if os.environ.get("ProgramFiles"):
        out.append(os.path.join(os.environ["ProgramFiles"], "Git/usr/bin/openssl.exe"))
    return [p for p in out if p]


def openssl_path():
    return next((p for p in openssl_candidates() if os.path.isfile(p)), None)


def is_msys(exe):
    """Git の MSYS 版の openssl（引数の / を道に書き換える＝MSYS_NO_PATHCONV=1 が要る）。"""
    p = exe.replace("\\", "/").lower()
    return os.name == "nt" and "/usr/bin/" in p


def ensure_cert(base=None, runner=run, openssl=None, log=None):
    """証明書が無ければ作る（EC P-256・10年）。指紋（DER の SHA-256）を返す。両方ある時は絶対に作り直さない。
    片方だけ無い時は作り直す＝指紋が変わるので電話の足し直しが要る（記録に書く）。"""
    cert, key = cert_paths(base)
    have = [os.path.isfile(cert), os.path.isfile(key)]
    if not all(have):
        exe = openssl or openssl_path()
        if not exe:
            raise SystemExit("openssl が見つかりません（Git for Windows の mingw64/bin/openssl.exe）")
        os.makedirs(os.path.dirname(cert), exist_ok=True)
        cmd = [exe, "req", "-x509", "-newkey", "ec", "-pkeyopt", "ec_paramgen_curve:prime256v1", "-nodes",
               "-keyout", key, "-out", cert, "-days", "3650", "-subj", "/CN=tsumugi"]
        if is_msys(exe):
            rc, out = runner(cmd, timeout=60, env=dict(os.environ, MSYS_NO_PATHCONV="1"))
        else:
            rc, out = runner(cmd, timeout=60)
        if rc != 0 or not os.path.isfile(cert) or not os.path.isfile(key):
            raise SystemExit("証明書を作れませんでした: %s" % out.strip()[:300])
        restrict(key, runner)
        if log is not None:
            log("証明書を作り直しました＝電話の足し直しが要ります" if any(have) else "証明書を作りました")
    return cert_fp(cert)


def cert_fp(cert):
    with open(cert, encoding="ascii") as f:
        return hashlib.sha256(ssl.PEM_cert_to_DER_cert(f.read())).hexdigest()


# ---- 繋いだ電話（札の SHA-256 だけ覚える）

class DevicesUnreadable(Exception):
    """devices.json を開けない（一時的な許しの失敗など）＝退避も上書きもせず、受け手は起きない。"""


class Devices:
    def __init__(self, path, log=None, readonly=False, tries=3, wait=0.5):
        """readonly＝status 等の読むだけの命令（書き換え・退避を絶対にしない・読めなければ空に見えるだけ）。"""
        self.path = path
        self.lock = threading.Lock()
        self.readonly = readonly
        self.items = []
        raw = None
        for i in range(tries):
            try:
                with open(path, "rb") as f:
                    data = f.read()
                break
            except FileNotFoundError:
                return
            except OSError as e:   # 読めなかった（中身は壊れていないかもしれない）＝少し待って読み直す
                if i + 1 >= tries:
                    if readonly:
                        return
                    if log is not None:
                        log("devices.json を読めませんでした（%s）＝起きずに終わります（ファイルはそのまま）" % type(e).__name__)
                    raise DevicesUnreadable(str(e)) from None
                time.sleep(wait)
        try:
            raw = json.loads(data.decode("utf-8"))
            if not isinstance(raw, list):
                raise ValueError("not a list")
        except ValueError as e:   # 中身が壊れている時だけ退避する（UnicodeDecodeError・JSON の誤りも ValueError）
            if readonly:
                return
            bad = "%s.bad-%s" % (path, local_time(fmt="%Y%m%d-%H%M%S"))
            try:
                os.replace(path, bad)
                moved = "・%s へ退避" % os.path.basename(bad)
            except OSError:
                moved = "・退避できませんでした"
            if log is not None:
                log("devices.json が壊れていました（%s）%s＝電話の一覧は空で始めます" % (type(e).__name__, moved))
            return
        for d in raw:
            if (isinstance(d, dict) and HEX16.fullmatch(str(d.get("id", ""))) and HEX64.fullmatch(str(d.get("sha", "")))
                    and isinstance(d.get("name"), str)):
                self.items.append({"id": d["id"], "name": clean_name(d["name"]) or "電話",
                                   "sha": d["sha"], "added": str(d.get("added", ""))[:10]})

    def _save(self):
        if self.readonly:
            raise RuntimeError("読むだけの devices は書かない")
        tmp = self.path + ".tmp"
        with open(tmp, "w", encoding="utf-8") as f:
            json.dump(self.items, f, ensure_ascii=False, indent=1)
        os.replace(tmp, self.path)

    def public(self):
        with self.lock:
            return [{"id": d["id"], "name": d["name"], "added": d["added"]} for d in self.items]

    def count(self):
        with self.lock:
            return len(self.items)

    def add(self, name):
        dev, token = secrets.token_hex(8), secrets.token_hex(32)
        with self.lock:
            self.items.append({"id": dev, "name": clean_name(name) or "電話",
                               "sha": hashlib.sha256(token.encode("ascii")).hexdigest(), "added": local_time(fmt="%Y-%m-%d")})
            self._save()
        return dev, token

    def check(self, dev, token):
        """合えばその電話（dict）・違えば None。"""
        if not isinstance(dev, str) or not isinstance(token, str) or not HEX64.fullmatch(token):
            return None
        want = hashlib.sha256(token.encode("ascii")).hexdigest().encode("ascii")
        with self.lock:
            hit = next((d for d in self.items if d["id"] == dev), None)
        if hit is None:
            hmac.compare_digest(want, want)   # 無い時も同じくらいの手間
            return None
        return hit if hmac.compare_digest(want, hit["sha"].encode("ascii")) else None

    def remove(self, dev):
        with self.lock:
            n = len(self.items)
            self.items = [d for d in self.items if d["id"] != dev]
            if len(self.items) != n:
                self._save()
                return True
        return False


# ---- 鳴る音（winsound・ブラウザが起きなくても鳴る）

HIST_MAX = 100
HIST_KEEP = 30 * 24 * 3600


def hist_kind(st, why, talked, cut_here=False):
    """着信の終わり方から（Android の core/History.kind と同じ決まり）。me・other・phone・missed・rejected・rejected-other
    （ended rejected は断った端末以外にも届く＝この PC で［切る］を押した時だけ rejected）。
    0.5.16: 出た直後に回線の電話へ戻した（ended f7video・ビデオ通話）着信は、話していなくても回線の電話で出た（phone）。
    0.5.18: ［応答］を押す前にビデオ通話と分かった（ended f7ring）も同じ（回線の電話で鳴ったまま＝回線の電話の人が出る）。"""
    if talked:
        return "me"
    if st == "ended" and why in ("f7video", "f7ring"):
        return "phone"
    if st == "taken":
        return {"pc": "other", "phone": "phone"}.get(why, "missed")
    if st == "ended" and why == "rejected":
        return "rejected" if cut_here else "rejected-other"
    return "missed"


class History:
    """この PC が受けた着信の履歴（history.json・新しい順に HIST_MAX 件・HIST_KEEP 秒より古い物は落とす）。
    1件＝{at（UNIX 秒）, who（PC の窓と同じ名前＝番号そのものは来ない）, line（電話の名前）, k, s（話した秒）}。中継・電話には何も送らない。"""

    def __init__(self, path, log=None, now=time.time):
        self.path, self.now = path, now
        self.lock = threading.Lock()
        self.items = []
        try:
            with open(path, "rb") as f:
                raw = json.loads(f.read().decode("utf-8"))
            if isinstance(raw, list):
                self.items = [h for h in raw if isinstance(h, dict) and isinstance(h.get("k"), str)
                              and isinstance(h.get("at"), (int, float))]
        except FileNotFoundError:
            pass
        except (OSError, ValueError) as e:   # 読めない・壊れている＝空で始める（履歴は無くても困らない）
            if log is not None:
                log("history.json を読めませんでした（%s）＝履歴は空で始めます" % type(e).__name__)

    def add(self, who, line, k, secs):
        now = self.now()
        e = {"at": int(now), "who": clean_name(who) or "着信", "line": clean_name(line), "k": k, "s": max(0, int(secs))}
        with self.lock:
            self.items = [e] + [h for h in self.items if now - h["at"] <= HIST_KEEP][:HIST_MAX - 1]
            try:
                tmp = self.path + ".tmp"
                with open(tmp, "w", encoding="utf-8") as f:
                    json.dump(self.items, f, ensure_ascii=False)
                os.replace(tmp, self.path)
            except OSError:
                pass   # 書けなくても今の一覧は窓に出る
            return list(self.items)

    def public(self):
        with self.lock:
            return list(self.items)


def make_ring_wav(path):
    """短い呼び出しの音（二つの高さを細かく替える 0.9 秒＋0.6 秒の間・16kHz）。"""
    rate = 16000
    frames = bytearray()
    for i in range(int(rate * 1.5)):
        t = i / rate
        if t < 0.9:
            f = 880 if int(t / 0.05) % 2 == 0 else 1100
            env = min(1.0, t / 0.01, (0.9 - t) / 0.02)
            v = int(9000 * env * math.sin(2 * math.pi * f * t))
        else:
            v = 0
        frames += struct.pack("<h", v)
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(bytes(frames))


class Sound:
    def __init__(self, base, log):
        self.path = os.path.join(base, "ring.wav")
        self.log = log
        self.on = False

    def start(self):
        try:
            import winsound
            if not os.path.isfile(self.path):
                make_ring_wav(self.path)
            winsound.PlaySound(self.path, winsound.SND_FILENAME | winsound.SND_ASYNC | winsound.SND_LOOP | winsound.SND_NODEFAULT)
            self.on = True
        except (ImportError, RuntimeError, OSError) as e:
            self.log("音を鳴らせませんでした: %s" % type(e).__name__)

    def stop(self):
        if not self.on:
            return
        self.on = False
        try:
            import winsound
            winsound.PlaySound(None, 0)
        except (ImportError, RuntimeError, OSError):
            pass


class NoSound:
    def start(self):
        pass

    def stop(self):
        pass


# ---- 窓（Edge か Chrome の --app の小窓）

def browser_path():
    try:
        import winreg
    except ImportError:
        return None
    for exe in ("msedge.exe", "chrome.exe"):
        for root in (winreg.HKEY_CURRENT_USER, winreg.HKEY_LOCAL_MACHINE):
            try:
                with winreg.OpenKey(root, "Software\\Microsoft\\Windows\\CurrentVersion\\App Paths\\" + exe) as k:
                    p = os.path.expandvars(winreg.QueryValueEx(k, "")[0]).strip('"')
                if os.path.isfile(p):
                    return p
            except OSError:
                continue
    # App Paths に無い時の控え: Edge の決まった置き場（環境変数から組む）
    for env in ("ProgramFiles(x86)", "ProgramFiles"):
        if os.environ.get(env):
            p = os.path.join(os.environ[env], "Microsoft", "Edge", "Application", "msedge.exe")
            if os.path.isfile(p):
                return p
    return None


def work_area():
    """画面の作業の範囲（taskbar を除く）。(左, 上, 右, 下)。"""
    try:
        class RECT(ctypes.Structure):
            _fields_ = [("l", ctypes.c_long), ("t", ctypes.c_long), ("r", ctypes.c_long), ("b", ctypes.c_long)]
        r = RECT()
        if ctypes.windll.user32.SystemParametersInfoW(0x30, 0, ctypes.byref(r), 0):
            return r.l, r.t, r.r, r.b
    except (AttributeError, OSError):
        pass
    return 0, 0, 1280, 720


def pick_window(titles, title):
    """窓の題の並び [(窓, 題)] から、題がちょうど title の窓を選ぶ（--app の小窓の題は頁の題そのまま）。
    「title - …」は拾わない＝名前がよくある言葉（つむぎ）だと、普通のブラウザの「つむぎ - 検索 - Edge」のような窓に当たる。"""
    for h, t in titles:
        if t == title:
            return h
    return None


def find_window(title):
    """題名がちょうど title の見えている窓。無ければ None。"""
    try:
        u = ctypes.windll.user32
    except AttributeError:
        return None
    titles = []
    proc = ctypes.WINFUNCTYPE(ctypes.c_bool, ctypes.c_void_p, ctypes.c_void_p)

    def cb(hwnd, _):
        if u.IsWindowVisible(hwnd):
            n = u.GetWindowTextLengthW(hwnd)
            if n:
                b = ctypes.create_unicode_buffer(n + 1)
                u.GetWindowTextW(hwnd, b, n + 1)
                titles.append((hwnd, b.value))
        return True

    u.EnumWindows(proc(cb), 0)
    return pick_window(titles, title)


class Windows:
    def __init__(self, server):
        self.s = server
        self.lock = threading.Lock()
        self.launched = {}
        self._end_timer = None

    def _launch(self, path, w, h, x, y):
        exe = browser_path()
        if not exe:
            self.s.log("Edge も Chrome も見つかりません（窓は出ません・音だけ）")
            return False
        url = "http://127.0.0.1:%d/%s?k=%s" % (self.s.ui_port, path, self.s.k)
        args = [exe, "--app=" + url, "--user-data-dir=" + os.path.join(self.s.home, "browser"), "--no-first-run",
                "--no-default-browser-check", "--autoplay-policy=no-user-gesture-required",
                "--disable-background-timer-throttling", "--disable-renderer-backgrounding",
                "--disable-features=CalculateNativeWinOcclusion", "--window-size=%d,%d" % (w, h),
                "--window-position=%d,%d" % (x, y)]
        try:
            subprocess.Popen(args, close_fds=True)
            return True
        except OSError as e:
            self.s.log("窓を起こせませんでした: %s" % type(e).__name__)
            return False

    def _wait(self, title, fn, sec=20.0):
        def go():
            end = time.monotonic() + sec
            while time.monotonic() < end:
                h = find_window(title)
                if h:
                    try:
                        fn(h)
                    except (AttributeError, OSError) as e:
                        self.s.log("窓を前に出せませんでした: %s" % type(e).__name__)
                    return
                time.sleep(0.1)
            self.s.log("窓が見つかりませんでした（%s）" % title)
        threading.Thread(target=go, daemon=True).start()

    @staticmethod
    def _topmost(h):
        # HWND_TOPMOST・SWP_NOMOVE|SWP_NOSIZE|SWP_NOACTIVATE|SWP_SHOWWINDOW＝打っている字の行き先を奪わない
        ctypes.windll.user32.SetWindowPos(ctypes.c_void_p(h), ctypes.c_void_p(-1), 0, 0, 0, 0, 0x0002 | 0x0001 | 0x0010 | 0x0040)

    @staticmethod
    def _front(h):
        u = ctypes.windll.user32
        if u.IsIconic(ctypes.c_void_p(h)):
            u.ShowWindow(ctypes.c_void_p(h), 9)
        u.SetForegroundWindow(ctypes.c_void_p(h))

    def _recent(self, kind):
        with self.lock:
            if time.monotonic() - self.launched.get(kind, -99) < 6:
                return True
            self.launched[kind] = time.monotonic()
            return False

    def ring(self):
        with self.lock:
            if self._end_timer is not None:
                self._end_timer.cancel()
                self._end_timer = None
        if not self.s.has_ws("ring") and not self._recent("ring"):
            l, t, r, b = work_area()
            w, h = 380, 320   # 帯・回線のピル・名前・「出る」64・「切る」56 が収まる高さ（画面の刷新 0.3.0）
            self._launch("ring", w, h, r - w - 16, b - h - 16)
        self._wait(RING_TITLE, self._topmost)

    def main(self, do=None):
        """本体の窓を出す（開いていれば手前へ）。do＝開いた窓にさせる事（pair＝電話を追加・mic＝マイクとスピーカーを試す）。"""
        if do:
            self.s.ask_page(do)
        if not self.s.has_ws("main") and not self._recent("main"):
            l, t, r, b = work_area()
            w, h = 560, 720
            self._launch("main", w, h, max(l, l + (r - l - w) // 2), max(t, t + (b - t - h) // 2))
        self._wait(MAIN_TITLE, self._front)

    def open_handles(self):
        """今つながっている本体の窓・着信の小窓（受け手が止まる時に閉じる分）。止める前に呼ぶ。
        拾うのは、その頁が今つながっていて・題がちょうど同じで・Edge か Chrome の窓だけ（ほかの窓を巻き込まない）。"""
        u = ctypes.windll.user32
        out = []
        for kind, title in (("main", MAIN_TITLE), ("ring", RING_TITLE)):
            h = find_window(title) if self.s.has_ws(kind) else None
            if not h:
                continue
            b = ctypes.create_unicode_buffer(64)
            u.GetClassNameW(ctypes.c_void_p(h), b, 64)
            if b.value == BROWSER_CLASS:
                out.append(h)
        return out

    @staticmethod
    def close_handles(handles):
        """止まった後に窓を閉じる（残すと、古い札で繋ぎ直しを試し続ける窓だけが残る）。
        電話の線を閉じた後に呼ぶ＝通話中の小窓を閉じても「切る」は電話へ行かない（電話機で続けられる）。"""
        for h in handles:
            ctypes.windll.user32.PostMessageW(ctypes.c_void_p(h), 0x0010, 0, 0)

    def after_end(self):
        """頁が window.close() できなかった時の控え: 少し後にまだ着信が無ければ小窓を閉じる。"""
        def go():
            if self.s.call is None:
                h = find_window(RING_TITLE)
                if h:
                    ctypes.windll.user32.PostMessageW(ctypes.c_void_p(h), 0x0010, 0, 0)
        t = threading.Timer(7.5, go)
        t.daemon = True
        with self.lock:
            if self._end_timer is not None:
                self._end_timer.cancel()
            self._end_timer = t
        t.start()


class NoWindows:
    def ring(self):
        pass

    def main(self, do=None):
        pass

    def after_end(self):
        pass

    def open_handles(self):
        return []

    def close_handles(self, handles):
        pass


# ---- 1回の着信

class Call:
    def __init__(self, link, call_id, name, app="", back=0):
        self.link, self.id, self.name = link, call_id, name
        self.app = app          # 着信のアプリの印（ring の app・"line" だけ知っている・11/25）
        self.back = back        # 繋ぎ直しを待つ秒（ring の back・0.5.4・0＝待たない）
        self.away = False       # 話している間に線が切れて、電話からの繋ぎ直しを待っている
        self.away_at = 0.0
        self.ending = False     # 待ちが切れて終えるところ（もう繋ぎ直しを受けない）
        self._st = "ringing"    # ringing → answering → active → done（rejecting・hanging は切るを押した後）
        self.at = time.monotonic()   # 今の状態になった時（締め切りの見張りが見る）
        self.since = 0.0
        self.ws = None          # 出た頁

    @property
    def st(self):
        return self._st

    @st.setter
    def st(self, v):
        self._st = v
        self.at = time.monotonic()


# ---- 電話との1本の線（読む・書くは1本の糸＝TLS を2本の糸から触らない）

class PhoneLink:
    def __init__(self, server, sock, dev, ip, frames):
        self.s, self.sock, self.dev, self.ip, self.frames = server, sock, dev, ip, frames
        self.out = []
        self.olock = threading.Lock()
        self.closing = False
        self.call = None

    def send_json(self, m):
        with self.olock:
            self.out.append(jframe(m))

    AUDIO_MAX, AUDIO_KEEP = 50, 25

    def send_audio(self, u):
        with self.olock:
            for i in range(0, len(u), MAX_AUDIO):
                self.out.append(pack(T_AUDIO, u[i:i + MAX_AUDIO]))
            n = sum(1 for f in self.out if f[0] == T_AUDIO)
            if n > self.AUDIO_MAX:
                # 1 秒ぶん溜まった（相手が詰まっている）＝古い音の枠だけ捨てる。制御（J）の枠は必ず残す
                drop = n - self.AUDIO_KEEP
                kept = []
                for f in self.out:
                    if drop and f[0] == T_AUDIO:
                        drop -= 1
                        continue
                    kept.append(f)
                self.out = kept

    def finish(self):
        """書く物を出してから閉じる。"""
        self.closing = True

    def _flush(self):
        with self.olock:
            out, self.out = self.out, []
        if out:
            self.sock.settimeout(5)
            self.sock.sendall(b"".join(out))

    def run(self, pending=()):
        why = "end"
        last = time.monotonic()
        try:
            for t, b in pending:
                self._on(t, b)
            while True:
                self._flush()
                if self.closing:
                    break
                if self.sock.pending() == 0:
                    r, _, _ = select.select([self.sock], [], [], 0.01)
                else:
                    r = True
                if r:
                    self.sock.settimeout(0.05)
                    try:
                        data = self.sock.recv(65536)
                    except (socket.timeout, ssl.SSLWantReadError):
                        data = None
                    if data == b"":
                        why = "closed"
                        break
                    if data:
                        last = time.monotonic()
                        for t, b in self.frames.feed(data):
                            self._on(t, b)
                if time.monotonic() - last > self.s.dead_sec:
                    why = "silent"
                    break
        except Bad as e:
            why = "bad-" + str(e)
        except (OSError, ssl.SSLError) as e:
            why = type(e).__name__
        finally:
            try:
                self.sock.close()
            except OSError:
                pass
            self.s.link_gone(self, why)

    def _on(self, t, body):
        if t == T_AUDIO:
            c = self.call
            if c is not None and c.st == "active":
                self._safe(self.s.audio_from_phone, c, body)
            return
        m = jload(body)   # 読めない JSON（Bad）は線を切る
        k = m.get("t")
        if k in ("ping", "probe"):
            self.send_json({"t": "pong"})
        elif k == "ring":
            self._safe(self.s.on_ring, self, m)
        elif k in ("taken", "active", "ended"):
            self._safe(self.s.on_call_msg, self, k, m)

    def _safe(self, fn, *a):
        """頁・窓の側のどんな失敗でも電話の線は落とさない（記録に1行）。"""
        try:
            fn(*a)
        except Exception as e:   # noqa: BLE001
            self.s.log("頁の側で失敗しました（%s: %s）" % (type(e).__name__, str(e)[:120]))


# ---- 頁との WebSocket（手書き・RFC 6455 の要る所だけ）

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
WS_MAX = 65536


def ws_accept(key):
    return base64.b64encode(hashlib.sha1((key + WS_GUID).encode("ascii")).digest()).decode("ascii")


def ws_pack(op, payload, mask=None):
    """枠を作る（頁へは mask 無し・試験の客は mask あり）。"""
    n = len(payload)
    head = bytes([0x80 | op])
    mbit = 0x80 if mask is not None else 0
    if n < 126:
        head += bytes([mbit | n])
    elif n < 65536:
        head += bytes([mbit | 126]) + struct.pack(">H", n)
    else:
        head += bytes([mbit | 127]) + struct.pack(">Q", n)
    if mask is not None:
        head += mask
        payload = bytes(b ^ mask[i % 4] for i, b in enumerate(payload))
    return head + payload


def recv_exact(sock, n):
    b = bytearray()
    while len(b) < n:
        d = sock.recv(n - len(b))
        if not d:
            raise EOFError
        b += d
    return bytes(b)


def ws_read(sock, need_mask=True):
    """1枠読む → (op, 中身)。続きの枠・長すぎ・mask の無い枠（頁から）は Bad。"""
    h = recv_exact(sock, 2)
    fin, op, masked, n = h[0] & 0x80, h[0] & 0x0F, h[1] & 0x80, h[1] & 0x7F
    if h[0] & 0x70 or not fin or op not in (1, 2, 8, 9, 10):
        raise Bad("ws")
    if bool(masked) != need_mask:
        raise Bad("ws")
    if n == 126:
        n = struct.unpack(">H", recv_exact(sock, 2))[0]
    elif n == 127:
        n = struct.unpack(">Q", recv_exact(sock, 8))[0]
    if n > WS_MAX or (op >= 8 and n > 125):
        raise Bad("ws")
    mask = recv_exact(sock, 4) if masked else None
    p = recv_exact(sock, n)
    if mask:
        p = bytes(b ^ mask[i % 4] for i, b in enumerate(p))
    return op, p


class WsClient:
    """頁1枚との線。送りは頁ごとの糸＋上限つきの列＝頁が詰まっても、積む側（電話の線の糸など）は待たない。
    あふれたら音（binary）の古い方から捨てる・制御（JSON 等）が積めなければその頁の線を閉じる。"""
    AUDIO_MAX = 25      # 音は 0.5 秒ぶんまで
    CTRL_MAX = 64       # 制御はこれだけ溜まったら頁が死んでいると見る

    def __init__(self, sock, kind):
        self.sock, self.kind = sock, kind
        self.cv = threading.Condition()
        self.q = []          # [(op, 枠の字)]
        self.audio = 0       # 列の中の音の枠の数（列を空にする所では必ず 0 に戻す）
        self.busy = False    # 送りの糸が1枠を送っている最中
        self.open = True
        self.dropped = 0
        threading.Thread(target=self._pump, daemon=True).start()

    def send(self, op, payload):
        with self.cv:
            if not self.open:
                return
            if op == 2:
                if self.audio >= self.AUDIO_MAX:
                    i = next((i for i, (o, _) in enumerate(self.q) if o == 2), None)
                    if i is not None:
                        del self.q[i]
                        self.audio -= 1
                        self.dropped += 1
                self.audio += 1
            elif len(self.q) - self.audio >= self.CTRL_MAX:
                self._empty()
                hard_close(self.sock)   # 読む糸も起きて頁は消える
                return
            self.q.append((op, ws_pack(op, payload)))
            self.cv.notify_all()

    def _empty(self):
        """列を空にして閉じた形に（self.cv を持って呼ぶ）。"""
        self.open = False
        self.q = []
        self.audio = 0
        self.cv.notify_all()

    def _pump(self):
        while True:
            with self.cv:
                while self.open and not self.q:
                    self.cv.wait()
                if not self.q:
                    return
                op, f = self.q.pop(0)
                if op == 2:
                    self.audio -= 1
                self.busy = True
            try:
                self.sock.sendall(f)   # 待つのはこの糸だけ
            except OSError:
                with self.cv:
                    self.busy = False
                    self._empty()
                hard_close(self.sock)
                return
            with self.cv:
                self.busy = False
                self.cv.notify_all()

    def send_json(self, m):
        self.send(1, json.dumps(m, ensure_ascii=False).encode("utf-8"))

    def drain(self, sec=0.3):
        """列が流れ切るのを sec まで待つ（閉じる枠の返事を送ってから閉じる時）。"""
        end = time.monotonic() + sec
        with self.cv:
            while self.open and (self.q or self.busy):
                left = end - time.monotonic()
                if left <= 0:
                    return False
                self.cv.wait(left)
        return True

    def close(self):
        with self.cv:
            self._empty()
        hard_close(self.sock)


class Prefixed:
    """先に読んでしまった字を先に返す recv。"""

    def __init__(self, sock, head):
        self.sock, self.head = sock, head

    def recv(self, n):
        if self.head:
            b, self.head = self.head[:n], self.head[n:]
            return b
        return self.sock.recv(n)


def hard_close(s):
    """shutdown してから close。Linux は別の糸が recv・accept で待っている fd を close しても、その糸は起きず
    線も閉じない（Windows は起きる）＝shutdown で起こす。listen の口の shutdown は Windows では断られるので飛ばす。"""
    try:
        s.shutdown(socket.SHUT_RDWR)
    except OSError:
        pass
    try:
        s.close()
    except OSError:
        pass


# ---- 受け手

MIME = {".html": "text/html; charset=utf-8", ".css": "text/css; charset=utf-8", ".js": "text/javascript; charset=utf-8",
        ".svg": "image/svg+xml"}
PAGES = {"/ring": "ring.html", "/main": "main.html"}


def home_layers():
    """窓・近道の印（朱の丸に白い絵・明るい方の色）。"""
    return brand.layers(brand.home_marks(BRAND["glyph"]), "idle", brand.load_tokens(False))


def page_icon_svg():
    return brand.svg(home_layers())


def shortcut_ico():
    """デスクトップの近道の印（.ico の中身）。B2 立体アイコン（ui/tsumugi.ico）があればそちらを使い、無ければ brand.json から組む。"""
    p = os.path.join(HERE, "ui", "tsumugi.ico")
    if os.path.isfile(p):
        try:
            with open(p, "rb") as f:
                return f.read()
        except OSError:
            pass
    ls = home_layers()
    return brand.ico([(s, brand.render(ls, s, ss)) for s, ss in ((16, 4), (24, 4), (32, 4), (48, 4), (64, 4), (128, 2))])


class Server:
    def __init__(self, base=None, port=PORT, ui_port=UI_PORT, bind="0.0.0.0", window=True, sound=None, windows=None,
                 allow_loopback=False, log=None, name_sec=NAME_SEC, dead_sec=DEAD_SEC, pair_sec=PAIR_SEC,
                 preauth_max=PREAUTH_MAX, preauth_per_ip=PREAUTH_PER_IP, ui_max=UI_MAX, name=None, addrs=None):
        self.home = base or home()
        os.makedirs(self.home, exist_ok=True)
        self.port, self.ui_port, self.bind = port, ui_port, bind
        self.log = log or Log(os.path.join(self.home, "callbridge.log"))
        self.allow_loopback = allow_loopback
        self.name_sec, self.dead_sec, self.pair_sec = name_sec, dead_sec, pair_sec
        self.preauth_max, self.preauth_per_ip, self.ui_max = preauth_max, preauth_per_ip, ui_max
        self.name = name or pc_name()
        self.addrs = addrs
        self.sound = sound or (Sound(self.home, self.log) if window else NoSound())
        self.windows = windows or (Windows(self) if window else NoWindows())
        self.devices = Devices(os.path.join(self.home, "devices.json"), self.log)
        self.history = History(os.path.join(self.home, "history.json"), self.log)
        self.k = secrets.token_urlsafe(32)
        self.lock = threading.RLock()
        self.preauth = 0
        self.preauth_by = {}     # 住所 → 名乗り前の線の数
        self.ui_conns = 0
        self.ui_head_sec = 5.0
        self.limits = dict(CALL_LIMITS)
        self.watch_tick = 0.5
        self.refusals = {}       # 住所 → (数, 最後に書いた時)＝記録を溢れさせない
        self.call = None
        self.links = set()
        self.ws = set()
        self.pair = None
        self.todo = None         # 本体の窓にさせる事（何を, いつ頼んだか）＝窓が繋がった時に渡す
        self.seen = None         # 電話から最後に届いた時（名乗りが通った時・UNIX 秒）＝トレイの一言に出す
        self.net_ok = True       # 電話から届く網にこの PC がいるか（トレイの印が 15 秒ごとに調べて入れる・窓の帯もこれを見る）
        self._status = None      # 窓へ最後に送った status（変わった時だけ送り直す）
        self.drops = {}
        self.stopping = False
        self.socks = []
        self.fp = None
        self.ctx = None

    # -- 起こす・止める

    @staticmethod
    def _listen(host, port):
        s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        try:
            if hasattr(socket, "SO_EXCLUSIVEADDRUSE"):
                s.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)   # SO_REUSEADDR は付けない＝口を横取りされない
            s.bind((host, port))
            s.listen(32)
        except OSError:
            s.close()
            raise
        return s

    def start(self):
        self.fp = ensure_cert(self.home, log=self.log)
        cert, key = cert_paths(self.home)
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_2
        ctx.load_cert_chain(cert, key)
        self.ctx = ctx
        ls = self._listen(self.bind, self.port)
        try:
            us = self._listen("127.0.0.1", self.ui_port)
        except OSError:
            ls.close()
            raise
        self.socks = [ls, us]
        if self.port == 0:
            self.port = ls.getsockname()[1]
        if self.ui_port == 0:
            self.ui_port = us.getsockname()[1]
        p = os.path.join(self.home, "ui.json")
        with open(p, "w", encoding="utf-8") as f:
            json.dump({"pid": os.getpid(), "port": self.port, "ui_port": self.ui_port, "k": self.k, "version": VERSION}, f)
        if not restrict(p):
            self.log("ui.json を本人だけの形にできませんでした")
        self.log("待ち始めました（版 %s・口 %d・画面の口 %d・電話 %d 台）" % (VERSION, self.port, self.ui_port, self.devices.count()))
        if self.allow_loopback:
            self.log("試験用: 127.0.0.1 からの線も受けます")
        for fn, s in ((self._accept_phone, ls), (self._accept_ui, us)):
            threading.Thread(target=fn, args=(s,), daemon=True).start()
        threading.Thread(target=self._watch, daemon=True).start()
        return self

    def _watch(self):
        """着信の状態ごとの締め切りの見張り（1か所）。電話から ended・taken が来ないまま止まっても、次の着信を busy にしない。"""
        while not self.stopping:
            time.sleep(self.watch_tick)
            c = self.call
            if c is None:
                continue
            if c.away:
                with self.lock:   # 鍵の中で確かめ直す（同じ時に繋ぎ直しが線を替えたら終えない・再検査の軽微C）
                    late = c.away and self.call is c and time.monotonic() - c.away_at > c.back + BACK_SLACK_SEC
                    if late:
                        c.ending = True   # この後の resume では差し替えない（_phone が見る）
                    link = c.link
                if late:
                    self.log("電話が繋ぎ直しで戻りませんでした")
                    link.finish()
                    self._quiet(self.end_call, c, "lost")
                continue
            limit = self.limits.get(c.st)
            if limit is not None and time.monotonic() - c.at > limit:
                self.log("締め切りを過ぎました（%s・%g 秒）" % (c.st, limit))
                c.link.finish()
                try:
                    self.end_call(c, "ended", why="timeout")
                except Exception as e:   # noqa: BLE001 — 見張りの糸は止めない
                    self.log("締め切りの後始末で失敗しました（%s）" % type(e).__name__)
                    with self.lock:
                        if self.call is c:
                            self.call = None

    def stop(self):
        self.stopping = True
        try:
            wins = self.windows.open_handles()   # 頁がつながっている内に拾う（閉じるのは線を閉じた後）
        except Exception:   # noqa: BLE001 — 窓の側の失敗で止まり損ねない
            wins = []
        for s in self.socks:
            hard_close(s)
        with self.lock:
            links, wss = list(self.links), list(self.ws)
        for l in links:
            l.finish()
        for w in wss:
            w.close()
        self.sound.stop()
        if wins:
            self._quiet(self.windows.close_handles, wins)
        p = os.path.join(self.home, "ui.json")
        try:
            with open(p, encoding="utf-8") as f:
                mine = json.load(f).get("k") == self.k
            if mine:   # 開いたままでは Windows は消せない＝閉じてから
                os.remove(p)
        except (OSError, ValueError, AttributeError):
            pass
        self.log("止まりました")

    # -- 電話の口

    def peer_ok(self, ip):
        return allowed_peer(ip) or (self.allow_loopback and ip == "127.0.0.1")

    def addr_ok(self, peer, local):
        """相手の住所と、受けた側（この PC）の住所の両方が許す網の内（--allow-loopback の時は 127.0.0.1 同士も）。
        0.5.11: 公開の既定（wifi）は電話の Nets.peerOk と同じ＝受けた口の住所と同じ /24 の私用の網の相手・Tailscale は Tailscale の口だけ。"""
        if LAN_WIFI and not (self.allow_loopback and peer == "127.0.0.1" and local == "127.0.0.1"):
            pa, la = _v4(peer), _v4(local)
            if pa is None or la is None:
                return False
            if pa in TS_NET or la in TS_NET:
                return pa in TS_NET and la in TS_NET
            return qr_host_ok(local) and _private(pa) and pa in ipaddress.IPv4Network("%s/24" % la, strict=False)
        return self.peer_ok(peer) and self.peer_ok(local)

    @staticmethod
    def peer_of(addr):
        """相手の住所（試験で差し替える所）。"""
        return addr[0]

    def _drop(self, why):
        """名乗り前に切った訳を数え、1分に1回だけ記録に書く。"""
        with self.lock:
            n, at = self.drops.get(why, (0, 0.0))
            n += 1
            if time.monotonic() - at > 60:
                self.log("名乗り前に切りました（%s・%d 回）" % (why, n))
                self.drops[why] = (0, time.monotonic())
            else:
                self.drops[why] = (n, at)

    def _refused(self, ip, why):
        """断りは締め出さず記録に残すだけ。同じ住所の断りは1分に1行＋数。"""
        with self.lock:
            now = time.monotonic()
            if len(self.refusals) > 256:   # 古い住所を捨てる（溜めすぎない）
                self.refusals = {a: v for a, v in self.refusals.items() if now - v[1] < 60}
            n, at = self.refusals.get(ip, (0, -999.0))
            n += 1
            if now - at >= 60:
                self.log("断りました（%s・%s・この1分で %d 回）" % (ip, why, n))
                self.refusals[ip] = (0, now)
            else:
                self.refusals[ip] = (n, at)

    def _preauth_release(self, ip):
        with self.lock:
            self.preauth -= 1
            n = self.preauth_by.get(ip, 1) - 1
            if n <= 0:
                self.preauth_by.pop(ip, None)
            else:
                self.preauth_by[ip] = n

    def _accept_phone(self, ls):
        while not self.stopping:
            try:
                conn, addr = ls.accept()
            except OSError:
                if self.stopping:
                    return
                time.sleep(0.05)
                continue
            ip = self.peer_of(addr)
            try:
                local = conn.getsockname()[0]
            except OSError:
                local = ""
            if not self.addr_ok(ip, local):
                conn.close()
                self._drop("網の外")
                continue
            with self.lock:
                full = self.preauth >= self.preauth_max or self.preauth_by.get(ip, 0) >= self.preauth_per_ip
                if not full:
                    self.preauth += 1
                    self.preauth_by[ip] = self.preauth_by.get(ip, 0) + 1
            if full:
                conn.close()
                self._drop("名乗り前が多い")
                continue
            threading.Thread(target=self._phone, args=(conn, ip), daemon=True).start()

    def _phone(self, conn, ip):
        sock = conn
        named = False
        try:
            end = time.monotonic() + self.name_sec

            def left():
                r = end - time.monotonic()
                if r <= 0:
                    raise socket.timeout()
                return r
            conn.settimeout(left())
            sock = self.ctx.wrap_socket(conn, server_side=True, do_handshake_on_connect=False)
            sock.settimeout(left())
            sock.do_handshake()
            frames = Frames()
            got = []
            while not got:
                sock.settimeout(left())
                d = sock.recv(8192)
                if not d:
                    return
                got = frames.feed(d)
            t, body = got[0]
            if t != T_JSON:
                raise Bad("first")
            m = jload(body)
            kind = m.get("t")
            if kind not in ("hello", "pair"):
                raise Bad("first")
            v = m.get("v")
            if isinstance(v, bool) or v != PROTO:
                return self._refuse(sock, ip, "version")
            if kind == "pair":
                return self._pair(sock, ip, m)
            dev = self.devices.check(m.get("dev"), m.get("token"))
            if dev is None:
                return self._refuse(sock, ip, "token")
            resume = m.get("resume") or None   # 空の resume は無しと同じ（Java の受け手と揃える）
            c = None
            if resume is not None:
                # 繋ぎ直し（0.5.4）: 今の着信がその電話の同じ着信（繋ぎ直しを扱う・話している）の時だけ。この PC がまだ線切れに
                # 気づいていない時（電話が先に気づいた＝古い線は FIN が届かず 15 秒生きて見える）も通し、古い線は捨てる（査読 致命1）
                with self.lock:
                    c = self.call
                    if (c is None or c.st != "active" or c.back <= 0 or c.ending or not isinstance(resume, str)
                            or resume != c.id or c.link.dev != dev["id"]):
                        c = None
                if c is None:
                    return self._refuse(sock, ip, "gone")
            sock.settimeout(5)
            sock.sendall(jframe({"t": "ok", "pc": self.name, "cap": "back"}))
            named = True
            self.seen = time.time()
            link = PhoneLink(self, sock, dev["id"], ip, frames)
            self._preauth_release(ip)
            old = None
            with self.lock:
                self.links.add(link)
                if c is not None:
                    if self.call is c and c.st == "active" and not c.ending:
                        old = c.link
                        c.away, c.link, link.call = False, link, c
                    else:
                        c = None
            if resume is not None:
                if c is None:
                    link.finish()   # 名乗りの間に待ちが終わった
                else:
                    if old is not None and old is not link:
                        old.finish()   # まだ生きて見えていた前の線（link_gone は c.link でないので待ちにしない）
                    self.log("電話が繋ぎ直しで戻りました")
                    self.push(self.state_msg())
            link.run(got[1:])
        except Bad:
            self._refused(ip, "読めない名乗り")
        except (socket.timeout, TimeoutError):
            self._drop("名乗りが遅い")
        except (OSError, ssl.SSLError, EOFError):
            pass
        finally:
            if not named:
                self._preauth_release(ip)
                try:
                    sock.close()
                except OSError:
                    pass

    def _refuse(self, sock, ip, why):
        self._refused(ip, why)
        try:
            sock.settimeout(2)
            sock.sendall(jframe({"t": "no", "why": why}))
        except OSError:
            pass

    def _pair(self, sock, ip, m):
        code = m.get("code")
        with self.lock:
            p = self.pair
            ok = (p is not None and time.monotonic() < p["until"] and isinstance(code, str)
                  and hmac.compare_digest(code.encode("utf-8"), p["code"].encode("ascii")))
            if ok:
                self.pair = None
        if not ok:
            return self._refuse(sock, ip, "code")
        dev, token = self.devices.add(m.get("name"))
        sock.settimeout(5)
        sock.sendall(jframe({"t": "paired", "dev": dev, "token": token, "pc": self.name}))
        self.seen = time.time()
        self.log("電話を足しました（%s）" % dev)
        name = next((d["name"] for d in self.devices.public() if d["id"] == dev), "電話")
        if p["ws"] is not None:
            p["ws"].send_json({"t": "paired", "name": name})
        self.push({"t": "devices", "list": self.devices.public()})

    def link_gone(self, link, why):
        with self.lock:
            self.links.discard(link)
            c = link.call
            if c is not None and c.link is not link:
                c = None   # 繋ぎ直しで替わった前の線
            wait = c is not None and c.st == "active" and c.back > 0 and not link.closing
            if wait:
                c.away, c.away_at = True, time.monotonic()
        if c is not None and c.st != "done":
            self.log("電話との線が切れました（%s）" % why)
            if wait:
                self.log("電話からの繋ぎ直しを待ちます（%d 秒）" % c.back)
                self.push(self.state_msg())
                return
            self.end_call(c, "lost")

    # -- 着信

    def state_msg(self):
        c = self.call
        if c is None:
            return {"t": "state", "st": "idle"}
        m = {"t": "state", "st": c.st, "name": c.name}
        if c.app:
            m["app"] = c.app
        if c.away:
            m["away"] = True
        if c.st == "active":
            m["secs"] = int(time.monotonic() - c.since)
        return m

    def on_ring(self, link, m):
        name = clean_name(m.get("name")) or "着信"
        with self.lock:
            if link.call is not None:
                return
            if self.call is not None:
                busy = True
            else:
                busy = False
                # app: 足すだけの欄（古い電話は送らない・知らない値は読み飛ばす＝PROTOCOL.md）
                back = m.get("back")
                back = min(back, BACK_MAX_SEC) if isinstance(back, int) and not isinstance(back, bool) and back > 0 else 0
                c = Call(link, str(m.get("call", ""))[:64], name, "line" if m.get("app") == "line" else "", back)
                self.call = link.call = c
        if busy:
            link.send_json({"t": "no", "why": "busy"})
            link.finish()
            self.log("着信を断りました（busy・電話 %s）" % link.dev)
            return
        self.log("鳴りました（電話 %s）" % link.dev)
        self._quiet(self.sound.start)
        self.push(self.state_msg())
        self._quiet(self.windows.ring)

    def on_call_msg(self, link, kind, m):
        c = link.call
        if c is None or c.st == "done":
            return
        if "call" in m and str(m.get("call")) != c.id:
            return
        if kind == "active":
            with self.lock:
                if c.st != "answering":   # 出るを押した後だけ（切るを押した後の active で話すに戻らない）
                    return
                c.st, c.since = "active", time.monotonic()
            self._quiet(self.sound.stop)
            self.log("話し始めました")
            self.push(self.state_msg())
        elif kind == "taken":
            link.finish()   # 先に（頁の側で何が起きても線は閉じる）
            by = m.get("by") if m.get("by") in ("pc", "phone", "end") else "end"
            self.end_call(c, "taken", by=by)
        else:
            link.finish()
            why = clean_name(m.get("why"), 24) or "end"
            self.end_call(c, "ended", why=why)

    def end_call(self, c, st, **kw):
        with self.lock:
            if c.st == "done":
                return
            cut_here = c.st == "rejecting"   # この PC で［切る］を押して断った
            c.st = "done"
            if self.call is c:
                self.call = None
        self._quiet(self.sound.stop)
        self.log("終わりました（%s%s）" % (st, "".join("・%s" % v for v in kw.values())))
        m = {"t": "state", "st": st, "name": c.name}
        m.update(kw)
        self.push(m)
        talked = c.since > 0
        k = hist_kind(st, kw.get("by", kw.get("why", "")), talked, cut_here)
        line = next((d["name"] for d in self.devices.public() if d["id"] == c.link.dev), "")
        self._quiet(lambda: self.push({"t": "history", "list": self.history.add(
            c.name, line, k, time.monotonic() - c.since if talked else 0)}))
        self._quiet(self.windows.after_end)

    def _quiet(self, fn, *a):
        """頁・窓・音の側の失敗は記録に1行で済ませる（電話の線の筋を止めない）。"""
        try:
            fn(*a)
        except Exception as e:   # noqa: BLE001
            self.log("頁・窓の側で失敗しました（%s: %s）" % (type(e).__name__, str(e)[:120]))

    def audio_from_phone(self, c, u):
        ws = c.ws
        if ws is not None and self.call is c:
            self._quiet(ws.send, 2, ulaw_decode(u))

    # -- 頁から

    def has_ws(self, kind):
        with self.lock:
            return any(w.kind == kind and w.open for w in self.ws)

    def push(self, m):
        with self.lock:
            wss = list(self.ws)
        for w in wss:
            self._quiet(w.send_json, m)
        if m.get("t") in ("state", "devices"):
            self._quiet(self.push_status)   # 着信の様子・電話の数が変わった＝窓の帯も変わるかもしれない

    def status_msg(self):
        """窓の帯の材料。判定はトレイの印と同じ（tray.view）＝印と帯がずれない。
        {t:"status", kind: ringing|active|nophone|offline|idle, hint: 印に乗せる一言, phones: 電話の数, net: 電話から届く網にいるか}"""
        import tray   # 遅らせて読む（tray は ctypes を使うだけで、この中身は呼ばない）
        c = self.call
        s = {"call": c.st if c is not None else None, "name": c.name if c is not None else "",
             "phones": self.devices.count(), "net": self.net_ok, "seen": self.seen}
        kind, hint = tray.view(s, APP)
        return {"t": "status", "kind": kind, "hint": hint, "phones": s["phones"], "net": s["net"]}

    def push_status(self):
        """status を、前に送った物と変わっていれば全部の窓へ送る（頁がつながった直後は _ws が直に送る）。"""
        m = self.status_msg()
        with self.lock:
            if m == self._status:
                return
            self._status = m
            wss = list(self.ws)
        for w in wss:
            self._quiet(w.send_json, m)

    TODO_SEC = 30.0   # 頼んでからこの間に本体の窓が繋がらなければ捨てる（後から開いた窓が勝手に動かない）

    def ask_page(self, what):
        """本体の窓にさせる事を頼む（トレイのメニュー）。開いていればすぐ、まだなら窓が繋がった時に渡す。"""
        if what not in ("pair", "mic"):
            return
        with self.lock:
            self.todo = (what, time.monotonic())
        self._todo_flush()

    def _todo_flush(self):
        with self.lock:
            t = self.todo
            page = next((w for w in self.ws if w.kind == "main" and w.open), None)
            if t is None or page is None:
                return
            self.todo = None
        if time.monotonic() - t[1] <= self.TODO_SEC:
            self._quiet(page.send_json, {"t": "do", "what": t[0]})

    def ui_msg(self, ws, m):
        k = m.get("t")
        if k == "answer":
            with self.lock:
                c = self.call
                if c is None or c.st != "ringing":
                    return
                c.st, c.ws = "answering", ws
            self.sound.stop()
            c.link.send_json({"t": "answer"})
            self.log("出ました")
            self.push(self.state_msg())
        elif k == "cut":
            self._cut(ws)
        elif k == "pair-start" and ws.kind == "main":
            self.pair_start(ws)
        elif k == "pair-stop":
            self.pair_stop(ws)
        elif k == "remove" and ws.kind == "main" and isinstance(m.get("id"), str):
            if self.devices.remove(m["id"]):
                self.log("電話を外しました（%s）" % m["id"])
                with self.lock:
                    gone = [l for l in self.links if l.dev == m["id"]]
                for l in gone:   # 外した電話が今つながっていれば、その線も切る
                    l.finish()
            self.push({"t": "devices", "list": self.devices.public()})

    def _cut(self, ws):
        with self.lock:
            c = self.call
            if c is None:
                return
            away = c.away
            if away:
                what = None
            elif c.st == "ringing":
                c.st, what = "rejecting", "reject"
            elif c.st in ("answering", "active"):
                c.st, what = "hanging", "hangup"
            else:
                return
            if c.ws is None:
                c.ws = ws
        if away:
            # 線の無い間の［切る］＝この PC は終える（電話は繋ぎ直しに来ても gone で断られて LINE を切る）
            self.log("切りました（繋ぎ直しの待ちの間）")
            self.end_call(c, "ended", why="end")
            return
        self.sound.stop()
        c.link.send_json({"t": what})
        self.log("切りました（%s）" % what)
        self.push(self.state_msg())

    def ui_audio(self, ws, data):
        c = self.call
        if c is None or c.st != "active" or c.away or c.ws is not ws or len(data) > 4 * MAX_AUDIO:
            return
        c.link.send_audio(ulaw_encode(data))

    def ws_gone(self, ws):
        with self.lock:
            self.ws.discard(ws)
            c = self.call
            talking = c is not None and c.ws is ws and c.st in ("answering", "active")
            ringing_alone = c is not None and c.st == "ringing" and not any(w.kind == "ring" for w in self.ws)
        if talking and not self.stopping:
            self._cut(ws)   # 話している小窓を閉じた＝切る（つむぎを終える時は切らない＝電話との線が切れるだけ・監査 2026-11-23 #6）
        elif ringing_alone and ws.kind == "ring":
            self.sound.stop()   # 鳴っている小窓を閉じた＝音だけ止める（電話はまだ出られる）
        self.pair_stop(ws)

    # -- 連携

    def hosts(self):
        return qr_hosts(self.addrs if self.addrs is not None else local_ipv4())

    def pair_start(self, ws):
        hosts = self.hosts()
        if not hosts:
            ws.send_json({"t": "pair-off", "why": "no-host"})
            return
        code = secrets.token_hex(16)
        with self.lock:
            self.pair = {"code": code, "until": time.monotonic() + self.pair_sec, "ws": ws}
        text = qr_text(self.name, hosts, self.port, self.fp, code)
        # text＝QR の字そのもの（svg と同じ中身・カメラの代わりに字で渡す試しに使う）
        ws.send_json({"t": "pair", "svg": qr_svg(text), "text": text, "left": int(self.pair_sec)})
        t = threading.Timer(self.pair_sec, self._pair_expire, args=(code,))
        t.daemon = True
        t.start()

    def _pair_expire(self, code):
        with self.lock:
            p = self.pair
            if p is None or p["code"] != code:
                return
            self.pair = None
        if p["ws"] is not None:
            p["ws"].send_json({"t": "pair-off", "why": "time"})

    def pair_stop(self, ws):
        with self.lock:
            if self.pair is not None and self.pair["ws"] is ws:
                self.pair = None

    # -- 窓の口（127.0.0.1）

    def _accept_ui(self, us):
        while not self.stopping:
            try:
                conn, _ = us.accept()
            except OSError:
                if self.stopping:
                    return
                time.sleep(0.05)
                continue
            with self.lock:
                full = self.ui_conns >= self.ui_max
                if not full:
                    self.ui_conns += 1
            if full:
                hard_close(conn)
                self._drop("窓の口が多い")
                continue
            threading.Thread(target=self._http_counted, args=(conn,), daemon=True).start()

    def _http_counted(self, conn):
        try:
            self._http(conn)
        finally:
            with self.lock:
                self.ui_conns -= 1

    def _resp(self, conn, code, body=b"", ctype="text/plain; charset=utf-8"):
        reason = {200: "OK", 400: "Bad Request", 403: "Forbidden", 404: "Not Found"}.get(code, "")
        head = ("HTTP/1.1 %d %s\r\nContent-Type: %s\r\nContent-Length: %d\r\nCache-Control: no-store\r\n"
                "X-Content-Type-Options: nosniff\r\nContent-Security-Policy: default-src 'self'; img-src 'self' data:; "
                "connect-src 'self' ws://127.0.0.1:%d\r\nConnection: close\r\n\r\n") % (code, reason, ctype, len(body), self.ui_port)
        try:
            conn.sendall(head.encode("ascii") + body)
        except OSError:
            pass

    def _http(self, conn):
        keep = False
        try:
            end = time.monotonic() + self.ui_head_sec   # 頭ぜんぶで 5 秒（recv 1回ごとではない）
            buf = b""
            while b"\r\n\r\n" not in buf:
                left = end - time.monotonic()
                if left <= 0:
                    return
                conn.settimeout(left)
                d = conn.recv(4096)
                if not d:
                    return
                buf += d
                if len(buf) > 8192:
                    return self._resp(conn, 400)
            head, _, rest = buf.partition(b"\r\n\r\n")
            lines = head.decode("latin-1").split("\r\n")
            parts = lines[0].split(" ")
            if len(parts) != 3:
                return self._resp(conn, 400)
            method, target = parts[0], parts[1]
            hd = {}
            for l in lines[1:]:
                a, _, b = l.partition(":")
                hd[a.strip().lower()] = b.strip()
            base = "127.0.0.1:%d" % self.ui_port
            origin = "http://" + base
            u = urllib.parse.urlsplit(target)
            q = urllib.parse.parse_qs(u.query)
            k = (q.get("k") or [""])[0]
            is_ws = hd.get("upgrade", "").lower() == "websocket"
            if (hd.get("host") != base or not hmac.compare_digest(k.encode("utf-8"), self.k.encode("ascii"))
                    or ("origin" in hd and hd["origin"] != origin)
                    or ((method == "POST" or is_ws) and hd.get("origin") != origin)):
                return self._resp(conn, 403, b"forbidden")
            path = u.path
            if method == "GET" and path == "/ws" and is_ws:
                keep = True
                return self._ws(conn, hd, (q.get("w") or [""])[0], rest)
            if method == "POST":
                n = int(hd.get("content-length", "0") or 0)
                if n > 1024:
                    return self._resp(conn, 400)
                while len(rest) < n:
                    d = conn.recv(n - len(rest))
                    if not d:
                        break
                    rest += d
                if path == "/open":
                    self._resp(conn, 200, b"ok")
                    self.windows.main()
                    return
                if path == "/quit":
                    self._resp(conn, 200, b"ok")
                    threading.Thread(target=self.stop, daemon=True).start()
                    return
                return self._resp(conn, 404)
            if method != "GET":
                return self._resp(conn, 400)
            if path == "/status":
                with self.lock:
                    c = self.call
                body = jdump({"version": VERSION, "port": self.port, "ui_port": self.ui_port,
                              "devices": self.devices.count(), "call": c.st if c else "idle"})
                return self._resp(conn, 200, body, "application/json")
            if path == "/icon.svg":   # 窓の印（Edge の小窓はこれをタスクバーと題の帯に出す）
                return self._resp(conn, 200, page_icon_svg().encode("utf-8"), MIME[".svg"])
            name = PAGES.get(path) or path.lstrip("/")
            if not re.fullmatch(r"[a-z0-9_-]+\.(html|css|js|svg)", name) or not os.path.isfile(os.path.join(UI_DIR, name)):
                return self._resp(conn, 404)
            with open(os.path.join(UI_DIR, name), "rb") as f:
                body = f.read()
            body = body.replace(b"__K__", self.k.encode("ascii")).replace(b"__VERSION__", VERSION.encode("ascii"))
            if name.endswith(".html"):   # 頁に書いてある元の名前を、今の名前（brand.json）に替える
                body = body.replace(PAGE_NAME.encode("utf-8"), APP.encode("utf-8"))
            return self._resp(conn, 200, body, MIME[os.path.splitext(name)[1]])
        except (OSError, ValueError, UnicodeError):
            pass
        finally:
            if not keep:
                try:
                    conn.close()
                except OSError:
                    pass

    def _ws(self, conn, hd, kind, rest=b""):
        key = hd.get("sec-websocket-key", "")
        if kind not in ("ring", "main") or hd.get("sec-websocket-version") != "13" or len(key) != 24:
            self._resp(conn, 400)
            conn.close()
            return
        conn.sendall(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                      "Sec-WebSocket-Accept: %s\r\n\r\n" % ws_accept(key)).encode("ascii"))
        conn.settimeout(None)
        reader = Prefixed(conn, rest)   # 頭と一緒に届いた枠を捨てない
        ws = WsClient(conn, kind)
        with self.lock:
            self.ws.add(ws)
        ws.send_json({"t": "hello", "version": VERSION, "pc": os.environ.get("COMPUTERNAME", "") or self.name,
                      "port": self.port})
        ws.send_json(self.state_msg())
        def _send_status():   # 帯の材料（頁がつないだ直後と、変わった時に送る）。組み立てに失敗しても頁の続きを止めない
            m = self.status_msg()
            ws.send_json(m)
            with self.lock:
                self._status = m
        self._quiet(_send_status)
        if kind == "main":
            ws.send_json({"t": "devices", "list": self.devices.public()})
            ws.send_json({"t": "history", "list": self.history.public()})
            self._todo_flush()
        try:
            while not self.stopping:
                op, p = ws_read(reader)
                if op == 8:
                    ws.send(8, b"")
                    ws.drain(0.3)   # 閉じる枠の返事が出てから閉じる
                    break
                if op == 9:
                    ws.send(10, p)
                elif op == 1:
                    try:
                        m = json.loads(p.decode("utf-8"))
                    except (ValueError, UnicodeDecodeError):
                        break
                    if isinstance(m, dict):
                        self.ui_msg(ws, m)
                elif op == 2:
                    self.ui_audio(ws, p)
        except (Bad, EOFError, OSError):
            pass
        finally:
            ws.close()
            self.ws_gone(ws)


# ---- 命令

def ui_info(base=None):
    try:
        with open(os.path.join(base or home(), "ui.json"), encoding="utf-8") as f:
            d = json.load(f)
        return d if isinstance(d, dict) and isinstance(d.get("k"), str) and isinstance(d.get("ui_port"), int) else None
    except (OSError, ValueError):
        return None


def ui_call(info, method, path, timeout=3):
    """動いている受け手へ（Host・Origin・k を付ける）。→ 中身。届かなければ OSError。"""
    port = info["ui_port"]
    url = "http://127.0.0.1:%d%s?k=%s" % (port, path, urllib.parse.quote(info["k"]))
    req = urllib.request.Request(url, method=method, data=b"" if method == "POST" else None,
                                 headers={"Origin": "http://127.0.0.1:%d" % port})
    opener = urllib.request.build_opener(urllib.request.ProxyHandler({}))
    with opener.open(req, timeout=timeout) as r:
        return r.read()


def pythonw_path():
    d = os.path.dirname(os.path.abspath(sys.executable))
    return os.path.join(d, "pythonw.exe")


def session_id():
    """この処理が入っている Windows のセッション。0＝画面の無い裏（ssh・サービス・予定作業の裏）。分からなければ None。"""
    try:
        sid = ctypes.c_ulong()
        if ctypes.windll.kernel32.ProcessIdToSessionId(os.getpid(), ctypes.byref(sid)):
            return sid.value
    except (AttributeError, OSError):
        pass
    return None


NO_SCREEN = ("画面の無い裏（ssh・裏の処理）からは受け手を起こせません＝窓も印も出ない所で起きてしまいます。"
             "その PC の画面のある所（サインインした中）で実行してください")


def no_screen(sid=None):
    return (session_id() if sid is None else sid) == 0


def spawn_serve():
    spawn_cmd("serve")


def running(base=None):
    info = ui_info(base)
    if not info:
        return None
    try:
        return json.loads(ui_call(info, "GET", "/status").decode("utf-8"))
    except (OSError, ValueError):
        return None


def port_busy(port):
    """127.0.0.1 のその口で誰かが待っているか。"""
    s = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    s.settimeout(0.5)
    try:
        s.connect(("127.0.0.1", port))
        return True
    except OSError:
        return False
    finally:
        s.close()


IN_CALL = "着信・通話の最中なので、止めません（終わってからもう一度）"


def in_call(base=None):
    """動いている受け手が着信・通話の最中か（起こし直しで電話を切らないため）。"""
    st = running(base)
    return bool(st) and st.get("call", "idle") != "idle"


def stop_running(base=None, wait=10.0):
    """動いている受け手を止め、口が空くまで待つ（すぐ次を起こすと、口が空く前で「もう動いている」と取り違える）。
    動いていなかった・止まった＝True／待っても口が空かない＝False。"""
    info = ui_info(base)
    if not info or running(base) is None:
        return True
    try:
        ui_call(info, "POST", "/quit")
    except OSError:
        pass
    end = time.monotonic() + wait
    while time.monotonic() < end:
        if not port_busy(info["ui_port"]):
            return True
        time.sleep(0.2)
    return False


def open_running(port, base=None, wait=5.0):
    """同じ口でもう動いている受け手があれば、その本体の窓を開かせる（2つ目は起きない）。開かせられたら True。"""
    try:
        ctypes.windll.user32.AllowSetForegroundWindow(-1)   # 受け手が本体の窓を前に出せるように
    except (AttributeError, OSError):
        pass
    end = time.monotonic() + wait
    while True:
        info = ui_info(base)   # 1つ目が起きかけ（ui.json を書く前）のこともある＝少し待って見直す
        if info and info.get("port") == port:
            try:
                ui_call(info, "POST", "/open")
                return True
            except OSError:
                pass
        if time.monotonic() >= end:
            return False
        time.sleep(0.3)


def box(text):
    if sys.stdout is not None:
        say(text)
        return
    if no_screen():   # 画面の無い所で窓を出すと、誰にも見えないまま止まり続ける＝記録に書く
        Log(os.path.join(home(), "callbridge.log"))(text)
        return
    try:
        ctypes.windll.user32.MessageBoxW(None, text, APP, 0x30 | 0x40000)
    except (AttributeError, OSError):
        pass


def cmd_open():
    try:
        ctypes.windll.user32.AllowSetForegroundWindow(-1)   # 受け手が本体の窓を前に出せるように（押したのはこちら）
    except (AttributeError, OSError):
        pass
    started = False
    end = time.monotonic() + 12
    while time.monotonic() < end:
        info = ui_info()
        if info:
            try:
                ui_call(info, "POST", "/open")
                return 0
            except OSError:
                pass
        if not started:
            if no_screen():
                box(NO_SCREEN)
                return 1
            spawn_serve()
            started = True
        time.sleep(0.5)
    box("%sの受け手を起こせませんでした。もう一度押してください。" % APP)
    return 1


def cmd_restart(out=say):
    """止めて起こし直す（版を上げた後）。ログオンで起こす設定・近道・防火壁には触らない＝管理者の許しは要らない。"""
    if no_screen():   # 止める前に断る（止めてから起こせないと、受け手が居なくなる）
        out(NO_SCREEN)
        return 1
    if in_call():
        out(IN_CALL)
        return 1
    if not stop_running():
        out("前の受け手が止まりませんでした（口が空かない）")
        return 1
    spawn_serve()
    end = time.monotonic() + 15
    while time.monotonic() < end:
        st = running()
        if st:
            out("起こし直しました（版 %s・電話の口 %d・繋いだ電話 %d 台）" % (st.get("version"), st.get("port"), st.get("devices", 0)))
            return 0
        time.sleep(0.5)
    out("起こし直せませんでした（記録: %s）" % os.path.join(home(), "callbridge.log"))
    return 1


def cmd_status():
    st = running()
    n = Devices(os.path.join(home(), "devices.json"), readonly=True, tries=1).count()   # 読むだけ（退避・書き換えをしない）
    if st:
        say("動いています（版 %s・電話の口 %d・画面の口 %d・繋いだ電話 %d 台・%s）" % (
            st.get("version"), st.get("port"), st.get("ui_port"), st.get("devices", n),
            "着信なし" if st.get("call") == "idle" else "着信あり"))
        return 0
    say("動いていません（繋いだ電話 %d 台・置き場 %s）" % (n, home()))
    return 1


def code_stamp(d=None):
    """受け手の中身（この置き場の .py・試験を除く）と名前の表 brand.json の指紋。頁（html・js）は開くたびに読むので見ない。
    読めない物が1つでもあれば None（ほかの処理がつかんでいる・取り込みの途中＝次に見直す）。"""
    d = d or HERE
    h = hashlib.sha256()
    try:
        names = sorted(n for n in os.listdir(d) if n.endswith(".py") and not n.startswith("test_"))
        for p in [os.path.join(d, n) for n in names] + [os.path.join(d, "..", "brand.json")]:
            with open(p, "rb") as f:
                h.update(os.path.basename(p).encode("utf-8") + b"\0" + f.read() + b"\0")
    except OSError:
        return None
    return h.hexdigest()


def code_loads(d=None, runner=run):
    """新しい中身を別の処理で実際に読み込めるか（字の誤り・部品の食い違い・壊れた brand.json）。
    今の受け手を止める前に試す＝起きられない版に替えて受け手が居なくなるのを防ぐ。"""
    code = ("import sys; sys.path.insert(0, sys.argv[1]); import callbridge_pc as c, tray; "
            "sys.exit(1 if 'error' in c.BRAND else 0)")
    return runner([sys.executable, "-B", "-c", code, d or HERE], timeout=60)[0] == 0


class CodeWatch:
    """2026-12-22: PC は止まっているのが普通＝版を上げても待たない。リポジトリが新しくなったら（自動の取り込み）、
    受け手が自分で気づき、着信・通話の無い時に起こし直す（restart を別の処理で打つ＝今の受け手を止めて新しい版で起こす）。
    restart が断られた（すれ違いで着信した）時は、この受け手が生きたまま＝次に見た時にまた打つ。"""

    def __init__(self, log, stamp=code_stamp, loads=code_loads, busy=in_call, spawn=None, stopping=lambda: False,
                 settle=lambda: time.sleep(10)):
        self.log, self.stamp, self.loads, self.busy = log, stamp, loads, busy
        self.spawn = spawn or (lambda: spawn_cmd("restart"))
        self.stopping, self.settle = stopping, settle
        self.start = stamp()
        self.bad = None   # 読み込めなかった中身（記録に書くのは1回だけ・試すのは毎回）

    def check(self):
        """1回見る。起こし直しを打ったら True。"""
        now = self.stamp()
        if self.start is None:   # 起きた時に読めなかった＝今の物を元にする
            self.start = now
        if now is None or now == self.start:
            return False
        self.settle()
        if self.stamp() != now or self.busy():
            return False   # 取り込みの途中・電話の最中＝次に見た時
        if not self.loads():
            if self.bad != now:
                self.log("新しい版を読み込めません＝起こし直さず今の版で動き続けます")
            self.bad = now
            return False
        if self.stopping() or self.busy():
            return False
        self.log("新しい版を見つけました＝起こし直します")
        self.spawn()
        return True


def spawn_cmd(cmd):
    flags = getattr(subprocess, "DETACHED_PROCESS", 0) | getattr(subprocess, "CREATE_NEW_PROCESS_GROUP", 0)
    exe = pythonw_path() if os.path.isfile(pythonw_path()) else sys.executable
    subprocess.Popen([exe, os.path.abspath(__file__), cmd], close_fds=True, creationflags=flags,
                     stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)


CODE_WATCH_SEC = int(os.environ.get("CALLBRIDGE_CODE_WATCH_SEC") or 300)   # 試しで短くする時だけ環境変数


def watch_code(s, log, every=CODE_WATCH_SEC):
    w = CodeWatch(log, stopping=lambda: s.stopping)
    while not s.stopping:
        time.sleep(every)
        try:
            w.check()
        except Exception as e:   # noqa: BLE001 — 1回の失敗で見張りをやめない
            log("新しい版を確かめられませんでした（%s）" % type(e).__name__)


def cmd_serve(a):
    os.makedirs(home(), exist_ok=True)
    log = Log(os.path.join(home(), "callbridge.log"), echo=sys.stdout is not None)
    try:
        s = Server(port=a.port, ui_port=a.ui_port, bind=a.bind, window=not a.no_window, allow_loopback=a.allow_loopback, log=log)
        s.start()
    except ssl.SSLError as e:   # OSError より先（証明書と鍵の組が合わない等）
        msg = "証明書が壊れています（cert.pem と cert-key.pem を消して起こし直すと作り直します＝電話の足し直しが要ります）"
        say(msg + ": %s" % e)
        log(msg + "（%s）" % str(e)[:120])
        return 1
    except DevicesUnreadable:
        say("devices.json を読めませんでした（起きずに終わります）")
        return 1   # 記録は Devices が書いた
    except OSError as e:
        if not a.no_window and open_running(a.port):   # 二重に起きない＝1つ目の本体の窓を開いて終わる
            say("もう動いています（本体の窓を開きました）")
            return 0
        say("口を開けませんでした（もう動いているかも）: %s" % e)
        log("口を開けませんでした: %s" % type(e).__name__)
        return 1
    except SystemExit as e:   # 証明書を作れない等
        say("起きられませんでした: %s" % e)
        log("起きられませんでした: %s" % str(e)[:200])
        return 1
    except Exception as e:   # noqa: BLE001 — pythonw は例外を見せない＝記録に1行
        say("起きられませんでした: %s" % e)
        log("起きられませんでした（%s: %s）" % (type(e).__name__, str(e)[:200]))
        return 1
    if "error" in BRAND:
        log("brand.json を読めませんでした（%s）＝名前は元のまま・印は丸だけで動きます" % BRAND["error"])
    # 0.5.11: どの網を許して起きたか（私たちの既定 private/defaults.properties か公開の既定か）
    log("許す網: %s" % ("LAN 無し（private/defaults.properties が無いか lan.nets が読めない）＝Tailscale だけ" if not LAN_SPEC
                       else "この PC と同じ Wi-Fi の網（公開の既定）と Tailscale" if LAN_WIFI else "%s と Tailscale" % fw_lan()))
    if os.name == "nt" and not a.no_window:   # 新しい版を見つけたら自分で起こし直す（画面のある受け手だけ・試験の受け手は見ない）
        threading.Thread(target=watch_code, args=(s, log), daemon=True).start()
    try:
        if os.name == "nt" and not a.no_window and not getattr(a, "no_tray", False):
            try:
                import tray
                tray.run(s, log, os.path.abspath(sys.executable), BRAND)   # 印を出して居続ける（受け手が止まるまで戻らない）
            except Exception as e:   # noqa: BLE001 — 印を出せなくても電話は受ける
                log("通知領域の印を出せませんでした（%s: %s）＝印なしで動きます" % (type(e).__name__, str(e)[:120]))
        while not s.stopping:
            time.sleep(0.5)
    except KeyboardInterrupt:
        pass
    if not s.stopping:
        s.stop()
    return 0


def cmd_ulaw_table():
    sys.stdout.write("".join("%02x\n" % ENC[v & 0xFFFF] for v in range(-32768, 32768)))
    return 0


# ---- 入れる・外す

PATH_OK = re.compile(r"[A-Za-z]:[\\/][^'‘’‚‛\"`$;&|<>\r\n]*pythonw\.exe", re.I)


def _replace_rule(name, new_args):
    """新しい物を仮の名前で入れてから古い物を消し、名前を替える（途中で落ちても古い規則は残る）。setup_pc.py と同じ形。"""
    tmp = name + " (new)"
    return [
        "Remove-NetFirewallRule -DisplayName '%s' -ErrorAction SilentlyContinue" % tmp,
        "New-NetFirewallRule -DisplayName '%s' %s | Out-Null" % (tmp, new_args),
        "Remove-NetFirewallRule -DisplayName '%s' -ErrorAction SilentlyContinue" % name,
        "Set-NetFirewallRule -DisplayName '%s' -NewDisplayName '%s'" % (tmp, name),
    ]


def fw_lan():
    """防火壁の LAN の規則の相手（範囲の決まり＝範囲を「,」で・wifi＝LocalSubnet＝この PC の網・LAN 無し＝説明用の住所だけ＝誰も来ない）。"""
    if LAN_WIFI:
        return "LocalSubnet"
    return ",".join(str(n) for n in LAN_NETS) or "192.0.2.0/32"


def firewall_script(pythonw, port=PORT):
    """防火壁の PowerShell。pythonw の道は単一引用符で包む（記号の入った道は断る）。"""
    if not PATH_OK.fullmatch(pythonw):
        raise SystemExit("pythonw の道が変です: %s" % pythonw)
    prog = pythonw.replace("/", "\\")
    ts_args = ("-Direction Inbound -Protocol TCP -LocalPort %d -RemoteAddress 100.64.0.0/10 -InterfaceAlias Tailscale "
               "-Program '%s' -Action Allow -Profile Any" % (port, prog))
    lines = ["$ErrorActionPreference = 'Stop'",
             "if (Get-NetAdapter -Name 'Tailscale' -ErrorAction SilentlyContinue) {"]
    lines += ["  " + l for l in _replace_rule(RULE_TS, ts_args)]
    lines += ["} else { 'skip-ts' }"]
    lan = fw_lan()
    lan_args = ("-Direction Inbound -Protocol TCP -LocalPort %d -RemoteAddress %s -Profile Private -Program '%s' -Action Allow"
                % (port, lan, prog))
    lines += _replace_rule(RULE_LAN, lan_args)
    lines.append("Get-NetFirewallRule -DisplayName 'callbridge*' | ForEach-Object { 'rule:' + $_.DisplayName }")
    return "\n".join(lines)


def firewall_remove_script():
    return "\n".join("Remove-NetFirewallRule -DisplayName '%s' -ErrorAction SilentlyContinue" % n
                     for n in (RULE_TS, RULE_LAN, RULE_TS + " (new)", RULE_LAN + " (new)")) + "\n'removed'"


# 4つ目は住所の状態。切れた Wi-Fi の口には前の網の住所が Deprecated で残り、網の種類（接続の設定）が無い
# ＝それを数えると「不明」と誤って出る（2026-12-18 に起きた）。口の名前は日本語もある＝出力は UTF-8 にする。
PS_NET = ("$ErrorActionPreference='SilentlyContinue';[Console]::OutputEncoding=[Text.Encoding]::UTF8;"
          "Get-NetIPAddress -AddressFamily IPv4 | ForEach-Object {"
          "$p=Get-NetConnectionProfile -InterfaceIndex $_.InterfaceIndex|Select-Object -First 1;"
          "'{0}|{1}|{2}|{3}' -f $_.IPAddress,$_.InterfaceAlias,$p.NetworkCategory,$_.AddressState }")


def powershell(script, runner=run, timeout=60):
    return runner(["powershell", "-NoProfile", "-NonInteractive", "-ExecutionPolicy", "Bypass", "-Command", script],
                  timeout=timeout)


def net_warnings(runner=run):
    """LAN の住所を持つ網の種類が Private でなければ「LAN からは届かない」。"""
    rc, out = powershell(PS_NET, runner)
    if rc != 0:
        return ["網の種類を調べられませんでした"]
    warn = []
    for line in out.splitlines():
        p = line.strip().split("|")
        if len(p) == 4 and p[3] in ("Preferred", ""):   # 使っている住所だけ（Deprecated・Tentative 等は外す）
            p = p[:3]
        if len(p) == 3 and qr_host_ok(p[0]) and _v4(p[0]) not in TS_NET and p[2] != "Private":
            warn.append("★ %s（%s）の網が Private でない（%s）＝LAN からは届かない（Tailscale からは届く）" % (p[1], p[0], p[2] or "不明"))
    return warn


def is_admin():
    try:
        return bool(ctypes.windll.shell32.IsUserAnAdmin())
    except (AttributeError, OSError):
        return False


def desktop_dir():
    """デスクトップ（OneDrive に移した PC も＝レジストリの User Shell Folders → Shell Folders）。"""
    try:
        import winreg
        for sub in ("User Shell Folders", "Shell Folders"):
            try:
                with winreg.OpenKey(winreg.HKEY_CURRENT_USER, "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\" + sub) as k:
                    d = os.path.expandvars(winreg.QueryValueEx(k, "Desktop")[0])
                if os.path.isdir(d):
                    return d
            except OSError:
                continue
    except ImportError:
        pass
    return os.path.join(os.path.expanduser("~"), "Desktop")


def run_value(pythonw):
    return '"%s" "%s" serve' % (pythonw, os.path.abspath(__file__))


BAD_PS_CHARS = re.compile(r"['‘’‚‛\"`$;&|<>\r\n]")


def ps_path(p):
    """PowerShell の単一引用符に入れる道。引用符（Unicode の ‘ ’ ‚ ‛ も）・記号の入った道は断る（防火壁の PATH_OK と同じ禁止字）。"""
    if not p or BAD_PS_CHARS.search(p):
        raise SystemExit("道に使えない字があります: %s" % p)
    return p


def shortcut_script(lnk, pythonw, ico=None):
    me = ps_path(os.path.abspath(__file__))
    icon = "$s.IconLocation = '%s'; " % ps_path(ico) if ico else ""
    return ("$s = (New-Object -ComObject WScript.Shell).CreateShortcut('%s'); $s.TargetPath = '%s'; $s.Arguments = '%s'; "
            "$s.WorkingDirectory = '%s'; $s.Description = '%s（接続先の電話・電話を追加・マイクの試し）'; %s$s.Save()") % (
        ps_path(lnk), ps_path(pythonw), '"%s" open' % me, ps_path(HERE), APP, icon)


def write_shortcut_ico():
    """近道の印を置き場に書く。書けなければ None（近道は pythonw の印のまま）。"""
    p = os.path.join(home(), "app.ico")
    try:
        os.makedirs(home(), exist_ok=True)
        with open(p, "wb") as f:
            f.write(shortcut_ico())
        return p
    except (OSError, ValueError):
        return None


def old_shortcuts():
    """名前を替える前の近道（brand.json の old_names）。"""
    return [os.path.join(desktop_dir(), n + ".lnk") for n in BRAND.get("old_names", []) if n != APP]


def elevate_script(args):
    """管理者で自分を上げ直す PowerShell（UAC の窓が出る）。終わりの値を返す。args は決まった字（install --firewall-only 等）だけ。"""
    if not re.fullmatch(r"[a-z\- ]+", args):
        raise SystemExit("引数が変です: %s" % args)
    arglist = '"%s" %s' % (ps_path(os.path.abspath(__file__)), args)
    return ("$p = Start-Process -FilePath '%s' -ArgumentList '%s' -Verb RunAs -Wait -PassThru; exit $p.ExitCode"
            % (ps_path(os.path.abspath(sys.executable)), arglist))


def describe_firewall(out):
    rules = [l.strip()[5:] for l in (out or "").splitlines() if l.strip().startswith("rule:")]
    note = "（Tailscale の口が無い＝Tailscale の規則は入れない）" if "skip-ts" in (out or "") else ""
    return "・".join(rules or ["規則なし"]) + note


def cmd_install(a, runner=run, out=say):
    pyw = pythonw_path()
    lnk = os.path.join(desktop_dir(), SHORTCUT)
    fw = firewall_script(pyw)
    if a.firewall_only:
        if not is_admin():
            out("管理者の権限がありません")
            return 1
        rc, o = powershell(fw, runner)
        out("防火壁: " + (describe_firewall(o) if rc == 0 else "入れられませんでした: " + o.strip()[:300]))
        return 0 if rc == 0 else 1
    out("%sの受け手を入れます（版 %s・PC %s・置き場 %s）" % (APP, VERSION, pc_name(), home()))
    out("1. 証明書: %s" % ("あり" if os.path.isfile(cert_paths()[0]) else "作る（EC P-256・10年）"))
    out("2. ログオンで起こす: HKCU\\%s の %s = %s（通知領域に印を出して居続ける）" % (RUN_KEY, RUN_NAME, run_value(pyw)))
    out("3. デスクトップに「%s」: %s（pythonw で open）" % (APP, lnk))
    for old in old_shortcuts():
        if os.path.isfile(old):
            out("   前の名前の近道を消す: %s" % old)
    keep_fw = getattr(a, "keep_firewall", False)
    if keep_fw:
        out("4. 防火壁の規則はそのまま（--keep-firewall＝版を上げる時・管理者の許しは要らない）")
    else:
        out("4. 防火壁の規則2本（口 %d・pythonw だけ・%s）%s" % (
            PORT, "Tailscale 100.64.0.0/10・LAN %s（Private の網だけ）" % fw_lan(),
            "" if is_admin() else "＝管理者の許しの窓が1回出ます"))
    out("5. 受け手を起こす（動いていれば起こし直す）")
    for w in net_warnings(runner):
        out(w)
    if a.dry_run:
        out("--dry-run: 何も変えません。防火壁の PowerShell:\n" + fw)
        return 0
    if not os.path.isfile(pyw):
        out("pythonw がありません: %s" % pyw)
        return 1
    if no_screen():
        out(NO_SCREEN)
        return 1
    if in_call():
        out(IN_CALL)
        return 1
    ensure_cert()
    import winreg
    with winreg.CreateKey(winreg.HKEY_CURRENT_USER, RUN_KEY) as k:
        winreg.SetValueEx(k, RUN_NAME, 0, winreg.REG_SZ, run_value(pyw))
    out("2. 済み")
    rc, o = powershell(shortcut_script(lnk, pyw, write_shortcut_ico()), runner)
    out("3. 済み" if rc == 0 else "3. 置けませんでした: " + o.strip()[:200])
    for old in old_shortcuts() if rc == 0 else []:   # 新しい近道を置けた時だけ、前の名前の近道を消す
        try:
            os.remove(old)
        except OSError:
            pass
    if keep_fw:
        pass
    elif is_admin():
        rc, o = powershell(fw, runner)
        out("4. " + (describe_firewall(o) if rc == 0 else "入れられませんでした: " + o.strip()[:300]))
    else:
        rc, o = powershell(elevate_script("install --firewall-only"), runner, timeout=300)
        out("4. 済み（管理者で入れた）" if rc == 0 else "4. 防火壁を入れられませんでした（許しが無い）＝LAN と Tailscale から届きません")
    if in_call():   # 管理者の許しの窓を待っている間に電話が来たかもしれない＝止める直前にもう一度見る
        out("5. " + IN_CALL + "＝終わってから restart")
        return 1
    if not stop_running():
        out("5. 前の受け手が止まりませんでした（口が空かない）＝サインインし直すと新しい版で起きます")
        return 1
    spawn_serve()
    out("5. 起こしました。通知領域の印（右クリック）かデスクトップの「%s」から電話を追加してください" % APP)
    return 0


def cmd_uninstall(a, runner=run, out=say):
    lnk = os.path.join(desktop_dir(), SHORTCUT)
    if a.firewall_only:
        if not is_admin():
            out("管理者の権限がありません")
            return 1
        rc, o = powershell(firewall_remove_script(), runner)
        return 0 if rc == 0 else 1
    out("%sの受け手を外します（置き場 %s の電話の一覧・証明書は残す）" % (APP, home()))
    out("1. 受け手を止める・2. HKCU\\%s の %s を消す・3. %s を消す・4. 防火壁の %s・%s を消す%s" % (
        RUN_KEY, RUN_NAME, lnk, RULE_TS, RULE_LAN, "" if is_admin() else "（管理者の許しの窓が1回出ます）"))
    if a.dry_run:
        out("--dry-run: 何も変えません")
        return 0
    stop_running()
    import winreg
    try:
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, RUN_KEY, 0, winreg.KEY_SET_VALUE) as k:
            winreg.DeleteValue(k, RUN_NAME)
    except OSError:
        pass
    for p in [lnk] + old_shortcuts():
        try:
            os.remove(p)
        except OSError:
            pass
    if is_admin():
        rc, _ = powershell(firewall_remove_script(), runner)
    else:
        rc, _ = powershell(elevate_script("uninstall --firewall-only"), runner, timeout=300)
    out("外しました" + ("" if rc == 0 else "（防火壁の規則は消せませんでした）"))
    return 0


def main(argv=None):
    ap = argparse.ArgumentParser(description="%s の PC の受け手" % APP)
    sub = ap.add_subparsers(dest="cmd", required=True)
    s = sub.add_parser("serve", help="電話を待つ（通知領域に印を出して居続ける）")
    s.add_argument("--port", type=int, default=PORT)
    s.add_argument("--ui-port", type=int, default=UI_PORT)
    s.add_argument("--no-window", action="store_true", help="試験用: 窓も音も印も出さない")
    s.add_argument("--no-tray", action="store_true", help="通知領域の印を出さない")
    s.add_argument("--allow-loopback", action="store_true", help="試験用: 127.0.0.1 からの線も受ける")
    s.add_argument("--bind", default="0.0.0.0", help="試験用: 待つ住所（既定 0.0.0.0）")
    sub.add_parser("open", help="本体の窓を出す")
    sub.add_parser("status", help="動いているか")
    sub.add_parser("restart", help="止めて起こし直す")
    for n in ("install", "uninstall"):
        p = sub.add_parser(n)
        p.add_argument("--dry-run", action="store_true")
        p.add_argument("--firewall-only", action="store_true")
        if n == "install":
            p.add_argument("--keep-firewall", action="store_true", help="防火壁に触らない（版を上げる時・管理者の許しは要らない）")
    sub.add_parser("ulaw-table", help="μ-law の符号の表")
    a = ap.parse_args(argv)
    if a.cmd == "serve":
        return cmd_serve(a)
    if a.cmd == "open":
        return cmd_open()
    if a.cmd == "status":
        return cmd_status()
    if a.cmd == "restart":
        return cmd_restart()
    if a.cmd == "install":
        return cmd_install(a)
    if a.cmd == "uninstall":
        return cmd_uninstall(a)
    return cmd_ulaw_table()


if __name__ == "__main__":
    try:
        sys.exit(main())
    except SystemExit:
        raise
    except BaseException as e:   # pythonw は例外を見せない＝記録に1行
        try:
            os.makedirs(home(), exist_ok=True)
            Log(os.path.join(home(), "callbridge.log"))("止まりました（%s: %s）" % (type(e).__name__, str(e)[:200]))
        finally:
            raise
