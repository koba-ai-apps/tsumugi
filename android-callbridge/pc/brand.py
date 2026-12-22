"""このアプリの名前と印（アイコン）の出どころ。正本は ../brand.json の1か所（名前・印の形）。Python の標準の部品だけ。
PC の受け手（窓の題・トレイの印・デスクトップの近道）はここから読み、回線の電話のアプリの名前と印（res/）はここから書き出す。
brand.json: name＝表示する名前／yomi＝読み（要る所だけ）／name_en＝英語の電話に出す名前（無ければ name）／old_names＝前の名前（PC の古い近道を消すのに使う）／glyph＝印の絵。
  python brand.py pick <A|B|C>    ../brand-candidates.json の案を brand.json に入れ、下の android まで済ませる
  python brand.py android         ../res/values/brand.xml・../res/values-ja/brand.xml と ../res/drawable/ic_launcher.xml を brand.json から書き出す
                                  （画面の字の strings.xml は手で書く置き場＝ここでは書かない・2026-11-28 英語の切り替え）
  python brand.py check           書き出した物が brand.json と合っているか（合わなければ 1 で終わる＝試験が見る）
  python brand.py sheet <出力.html> [案の JSON]   名前と印の案を並べた1枚（HTML）を作る
印の形（brand.json の glyph）は 48×48 の升目いっぱいに描いた絵＝部品の並び（下から上へ重ねる）。
トレイの印はこの絵そのまま、回線の電話のホームと窓の印は「地の色の丸＋小さくして色を入れ替えた絵」（ほかの自作アプリと同じ形）:
  disc（丸）c=[x,y] r／line（端の丸い線）p=[x0,y0,x1,y1] w／arc（円の一部の線・時計の3時が0度・下向きが正）c r w a=[a0,a1]／
  rrect（角丸の四角）b=[左,上,幅,高さ] r rot（真ん中を軸に回す度）／poly（多角形）pts=[x,y,...]
色は役の名前: main＝様子で替わる色（待ち受け＝朱・通話＝緑・届かない＝灰）／on＝その上に載せる色。値は ui/ud.css の変数から取る。
"""
import base64
import json
import math
import os
import re
import struct
import sys
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
BRAND_JSON = os.path.join(ROOT, "brand.json")
UD_CSS = os.path.join(HERE, "ui", "ud.css")
BOX = 48.0
STATES = ("idle", "talk", "nophone", "offline")


def load(path=BRAND_JSON):
    with open(path, encoding="utf-8") as f:
        b = json.load(f)
    if not isinstance(b, dict):
        raise ValueError("brand.json の形が変です")
    if not name_ok(b.get("name")):
        raise ValueError("brand.json の name が変です")
    check_glyph(b.get("glyph"))
    old = b.setdefault("old_names", [])
    if not isinstance(old, list) or not all(name_ok(n) for n in old):
        raise ValueError("brand.json の old_names が変です")   # デスクトップの「<名前>.lnk」を消すのに使う
    if "yomi" in b and not isinstance(b["yomi"], str):
        raise ValueError("brand.json の yomi が変です")
    if "name_en" in b and not name_ok(b["name_en"]):
        raise ValueError("brand.json の name_en が変です")   # 英語の電話に出す名前（無ければ name と同じ）
    return b


# 名前はファイル名（近道）・HTML・PowerShell の単一引用符（Unicode の ‘ ’ ‚ ‛ も引用符として働く）の中に入る
BAD_NAME = re.compile(r"[\\/:*?\"<>|'‘’‚‛`$;&\r\n\x00-\x1f]")


def name_ok(name):
    return (isinstance(name, str) and bool(name.strip()) and len(name) <= 20 and not BAD_NAME.search(name)
            and name == name.strip() and not name.endswith("."))


def _nums(m, key, n=None):
    """部品の数の並び。数（int・float）でなければ ValueError（文字の "7" は float() を通るが、後の計算で落ちる）。"""
    v = m[key]
    if not isinstance(v, list) or (n is not None and len(v) != n):
        raise ValueError(key)
    for x in v:
        _num(x)
    return v


def _num(x):
    if isinstance(x, bool) or not isinstance(x, (int, float)) or x != x or abs(x) > 1000:
        raise ValueError("数ではない")
    return x


def check_glyph(g):
    if not isinstance(g, list) or not g:
        raise ValueError("brand.json の glyph がありません")
    for m in g:
        shape(m)
        if m.get("col") not in ("main", "on"):
            raise ValueError("brand.json の glyph の col は main か on")


HOME_SCALE = 0.62


def scaled(m, s, cx=24.0, cy=24.0):
    """部品を (cx, cy) を軸に s 倍する。"""
    def f(x, y):
        return [round(cx + (x - cx) * s, 2), round(cy + (y - cy) * s, 2)]
    o = dict(m)
    k = m["k"]
    if k in ("disc", "arc"):
        o["c"], o["r"] = f(*m["c"]), round(m["r"] * s, 2)
    if k == "line":
        o["p"] = f(m["p"][0], m["p"][1]) + f(m["p"][2], m["p"][3])
    if k in ("line", "arc"):
        o["w"] = round(m["w"] * s, 2)
    if k == "rrect":
        o["b"] = f(m["b"][0], m["b"][1]) + [round(m["b"][2] * s, 2), round(m["b"][3] * s, 2)]
        o["r"] = round(m.get("r", 0) * s, 2)
    if k == "poly":
        o["pts"] = [v for i in range(0, len(m["pts"]), 2) for v in f(m["pts"][i], m["pts"][i + 1])]
    return o


def tray_marks(glyph):
    """トレイの印＝絵そのまま。"""
    return list(glyph)


def home_marks(glyph):
    """回線の電話のホーム・窓・近道の印＝地の色の丸に、小さくして色を入れ替えた絵。"""
    return [{"k": "disc", "c": [24, 24], "r": 22, "col": "main"}] + [
        dict(scaled(m, HOME_SCALE), col="on" if m["col"] == "main" else "main") for m in glyph]


# ---- 色（ui/ud.css の変数）

def tokens(css, dark):
    """ud.css の変数（明るい方が1つ目・暗い方が2つ目のまとまり）→ {名前: (r, g, b)}。"""
    blocks = re.findall(r"\{([^{}]*--bg:[^{}]*)\}", css)
    if len(blocks) < 2:
        raise ValueError("ud.css に色のまとまりがありません")
    out = {}
    for name, v in re.findall(r"--([a-z-]+):\s*#([0-9a-fA-F]{6})\s*;", blocks[1 if dark else 0]):
        out[name] = (int(v[0:2], 16), int(v[2:4], 16), int(v[4:6], 16))
    for need in ("bg", "muted", "accent", "on-accent", "good"):
        if need not in out:
            raise ValueError("ud.css に --%s がありません" % need)
    return out


def load_tokens(dark, path=UD_CSS):
    with open(path, encoding="utf-8") as f:
        return tokens(f.read(), dark)


def hexc(c):
    return "#%02x%02x%02x" % tuple(c)


# ---- 形（点が中かどうかを返す関数）

def _disc(cx, cy, r):
    r2 = r * r
    return lambda x, y: (x - cx) ** 2 + (y - cy) ** 2 <= r2


def _capsule(x0, y0, x1, y1, w):
    dx, dy = x1 - x0, y1 - y0
    n2 = dx * dx + dy * dy or 1e-9
    r2 = (w / 2) ** 2

    def f(x, y):
        t = max(0.0, min(1.0, ((x - x0) * dx + (y - y0) * dy) / n2))
        return (x - x0 - t * dx) ** 2 + (y - y0 - t * dy) ** 2 <= r2
    return f


def arc_ends(cx, cy, r, a0, a1):
    return [(cx + r * math.cos(math.radians(a)), cy + r * math.sin(math.radians(a))) for a in (a0, a1)]


def _arc(cx, cy, r, w, a0, a1):
    lo, hi = (r - w / 2) ** 2, (r + w / 2) ** 2
    ends = [_disc(ex, ey, w / 2) for ex, ey in arc_ends(cx, cy, r, a0, a1)]

    def f(x, y):
        d2 = (x - cx) ** 2 + (y - cy) ** 2
        if lo <= d2 <= hi:
            a = math.degrees(math.atan2(y - cy, x - cx))
            if any(a0 <= a + k <= a1 for k in (-360, 0, 360)):
                return True
        return ends[0](x, y) or ends[1](x, y)
    return f


def _rrect(left, top, w, h, r, rot):
    cx, cy, hw, hh = left + w / 2, top + h / 2, w / 2, h / 2
    r = min(r, hw, hh)
    c, s = math.cos(math.radians(-rot)), math.sin(math.radians(-rot))

    def f(x, y):
        u, v = (x - cx) * c - (y - cy) * s, (x - cx) * s + (y - cy) * c
        qx, qy = abs(u) - (hw - r), abs(v) - (hh - r)
        if qx <= 0 or qy <= 0:
            return qx <= r and qy <= r
        return qx * qx + qy * qy <= r * r
    return f


def _poly(pts):
    p = [(pts[i], pts[i + 1]) for i in range(0, len(pts), 2)]

    def f(x, y):
        inside = False
        for (x0, y0), (x1, y1) in zip(p, p[1:] + p[:1]):
            if (y0 > y) != (y1 > y) and x < x0 + (y - y0) * (x1 - x0) / (y1 - y0):
                inside = not inside
        return inside
    return f


def shape(m):
    """部品1つ → 点が中かを返す関数（升目は 48×48）。形の決まりに合わなければ ValueError。"""
    try:
        k = m["k"]
        if k == "disc":
            cx, cy = _nums(m, "c", 2)
            return _disc(cx, cy, _num(m["r"]))
        if k == "line":
            x0, y0, x1, y1 = _nums(m, "p", 4)
            return _capsule(x0, y0, x1, y1, _num(m["w"]))
        if k == "arc":
            (cx, cy), (a0, a1) = _nums(m, "c", 2), _nums(m, "a", 2)
            return _arc(cx, cy, _num(m["r"]), _num(m["w"]), a0, a1)
        if k == "rrect":
            left, top, w, h = _nums(m, "b", 4)
            return _rrect(left, top, w, h, _num(m.get("r", 0)), _num(m.get("rot", 0)))
        if k == "poly" and len(m["pts"]) >= 6 and len(m["pts"]) % 2 == 0:
            return _poly(_nums(m, "pts"))
    except (KeyError, IndexError, TypeError, ValueError, AttributeError):
        pass
    raise ValueError("印の部品が読めません: %r" % (m,))


# ---- 様子ごとの重ね方

PLUS = [{"k": "disc", "c": [36, 36], "r": 12.5, "col": "badge"},
        {"k": "line", "p": [29.5, 36, 42.5, 36], "w": 4.2, "col": "badge-on"},
        {"k": "line", "p": [36, 29.5, 36, 42.5], "w": 4.2, "col": "badge-on"}]
CROSS = [{"k": "disc", "c": [36, 36], "r": 12.5, "col": "bad"},
         {"k": "line", "p": [31.2, 31.2, 40.8, 40.8], "w": 4.2, "col": "badge-on"},
         {"k": "line", "p": [31.2, 40.8, 40.8, 31.2], "w": 4.2, "col": "badge-on"}]


def layers(icon, state, tk):
    """印の部品の並び＋様子 → 下から上へ重ねる [(部品, (r, g, b))]。
    idle＝朱／talk＝緑／nophone＝灰に朱の「＋」のバッジ（電話をまだ追加していない）／offline＝灰に赤い「×」のバッジ（電話から届かない）。"""
    if state not in STATES:
        raise ValueError(state)
    main = {"idle": tk["accent"], "talk": tk["good"]}.get(state, tk["muted"])
    on = tk["on-accent"] if state in ("idle", "talk") else tk["bg"]
    col = {"main": main, "on": on, "badge": tk["accent"], "badge-on": tk["on-accent"], "bad": tk.get("bad", tk["accent"])}
    extra = PLUS if state == "nophone" else CROSS if state == "offline" else []
    return [(m, col[m["col"]]) for m in list(icon) + extra]


def render(ls, size, ss=4):
    """重ねた部品 → 上の行から並べた BGRA（素の透け・size×size）。縁は ss×ss の細かさでなめらかにする。"""
    fs = [(shape(m), c) for m, c in reversed(ls)]
    out = bytearray(size * size * 4)
    step = BOX / (size * ss)
    n = ss * ss
    for py in range(size):
        for px in range(size):
            r = g = b = a = 0
            for sy in range(ss):
                y = (py * ss + sy + 0.5) * step
                for sx in range(ss):
                    x = (px * ss + sx + 0.5) * step
                    for f, c in fs:
                        if f(x, y):
                            r += c[0]
                            g += c[1]
                            b += c[2]
                            a += 1
                            break
            if a:
                i = (py * size + px) * 4
                out[i:i + 4] = bytes(((b + a // 2) // a, (g + a // 2) // a, (r + a // 2) // a, (255 * a + n // 2) // n))
    return bytes(out)


# ---- 出す形（Windows の印・.ico・PNG・SVG・Android の vector）

def icon_resource(size, bgra):
    """CreateIconFromResourceEx・.ico の1枚（BITMAPINFOHEADER＋下の行からの色＋透けの面）。"""
    rows = [bgra[i * size * 4:(i + 1) * size * 4] for i in range(size)]
    mask = bytes(((size + 31) // 32) * 4 * size)
    head = struct.pack("<IiiHHIIiiII", 40, size, size * 2, 1, 32, 0, size * size * 4 + len(mask), 0, 0, 0, 0)
    return head + b"".join(reversed(rows)) + mask


def ico(images):
    """[(size, bgra)] → .ico の中身（デスクトップの近道の印）。"""
    res = [(s, icon_resource(s, px)) for s, px in images]
    off = 6 + 16 * len(res)
    out = struct.pack("<HHH", 0, 1, len(res))
    for s, r in res:
        out += struct.pack("<BBBBHHII", s % 256, s % 256, 0, 0, 1, 32, len(r), off)
        off += len(r)
    return out + b"".join(r for _, r in res)


def png(size, bgra):
    raw = bytearray()
    for y in range(size):
        raw.append(0)
        row = bgra[y * size * 4:(y + 1) * size * 4]
        for i in range(0, len(row), 4):
            raw += bytes((row[i + 2], row[i + 1], row[i], row[i + 3]))

    def chunk(kind, data):
        return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(bytes(raw), 9)) + chunk(b"IEND", b""))


def _n(v):
    return ("%.2f" % v).rstrip("0").rstrip(".")


def _path(m):
    """部品 → (SVG・Android の path の d, 線の太さ（塗りなら None）)。rrect は回していない形（回しは呼ぶ側）。"""
    k = m["k"]
    if k == "disc":
        (cx, cy), r = m["c"], m["r"]
        return "M%s,%sa%s,%s 0 1 1 %s,0a%s,%s 0 1 1 %s,0z" % (_n(cx - r), _n(cy), _n(r), _n(r), _n(2 * r), _n(r), _n(r), _n(-2 * r)), None
    if k == "line":
        return "M%s,%sL%s,%s" % tuple(_n(v) for v in m["p"]), m["w"]
    if k == "arc":
        (x0, y0), (x1, y1) = arc_ends(m["c"][0], m["c"][1], m["r"], m["a"][0], m["a"][1])
        big = 1 if m["a"][1] - m["a"][0] > 180 else 0
        return "M%s,%sA%s,%s 0 %d 1 %s,%s" % (_n(x0), _n(y0), _n(m["r"]), _n(m["r"]), big, _n(x1), _n(y1)), m["w"]
    if k == "rrect":
        left, top, w, h = m["b"]
        r = min(m.get("r", 0), w / 2, h / 2)
        a = "a%s,%s 0 0 1 " % (_n(r), _n(r))
        return ("M%s,%sh%s%s%s,%sv%s%s%s,%sh%s%s%s,%sv%s%s%s,%sz" % (
            _n(left + r), _n(top), _n(w - 2 * r), a, _n(r), _n(r), _n(h - 2 * r), a, _n(-r), _n(r), _n(-(w - 2 * r)), a,
            _n(-r), _n(-r), _n(-(h - 2 * r)), a, _n(r), _n(-r))), None
    pts = m["pts"]
    return "M" + "L".join("%s,%s" % (_n(pts[i]), _n(pts[i + 1])) for i in range(0, len(pts), 2)) + "z", None


def _pivot(m):
    left, top, w, h = m["b"]
    return m.get("rot", 0), left + w / 2, top + h / 2


def svg(ls, size=None):
    out = ['<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48"%s>' % (' width="%d" height="%d"' % (size, size) if size else "")]
    for m, c in ls:
        d, w = _path(m)
        tf = ""
        if m["k"] == "rrect" and m.get("rot"):
            tf = ' transform="rotate(%s %s %s)"' % tuple(_n(v) for v in _pivot(m))
        if w is None:
            out.append('<path d="%s" fill="%s"%s/>' % (d, hexc(c), tf))
        else:
            out.append('<path d="%s" fill="none" stroke="%s" stroke-width="%s" stroke-linecap="round"/>' % (d, hexc(c), _n(w)))
    return "".join(out) + "</svg>"


def android_vector(ls, note):
    out = ['<?xml version="1.0" encoding="utf-8"?>', "<!-- %s -->" % note,
           '<vector xmlns:android="http://schemas.android.com/apk/res/android"',
           '    android:width="48dp" android:height="48dp"', '    android:viewportWidth="48" android:viewportHeight="48">']
    for m, c in ls:
        d, w = _path(m)
        col = hexc(c).upper()
        if w is None:
            p = '<path android:fillColor="%s" android:pathData="%s" />' % (col, d)
        else:
            p = ('<path android:strokeColor="%s" android:strokeWidth="%s" android:strokeLineCap="round" android:pathData="%s" />'
                 % (col, _n(w), d))
        if m["k"] == "rrect" and m.get("rot"):
            p = '<group android:rotation="%s" android:pivotX="%s" android:pivotY="%s">%s</group>' % (
                tuple(_n(v) for v in _pivot(m)) + (p,))
        out.append("    " + p)
    return "\n".join(out) + "\n</vector>\n"


def android_files(b=None):
    """回線の電話のアプリの名前と印 → {res の中の道: 中身}。名前は英語の電話（values）が name_en（無ければ name）・日本語の電話（values-ja）が name。"""
    b = b or load()

    def strings(n):
        n = n.replace("&", "&amp;").replace("<", "&lt;")
        return ('<?xml version="1.0" encoding="utf-8"?>\n<!-- pc/brand.py が ../brand.json から書き出す（手で直さない） -->\n'
                '<resources>\n    <string name="app_name">%s</string>\n</resources>\n' % n)
    icon = android_vector(layers(home_marks(b["glyph"]), "idle", load_tokens(False)),
                          "%s の印。pc/brand.py が ../brand.json から書き出す（手で直さない）" % b["name"])
    return {"values/brand.xml": strings(b.get("name_en") or b["name"]), "values-ja/brand.xml": strings(b["name"]),
            "drawable/ic_launcher.xml": icon}


# ---- 案を並べた1枚

def _uri(size, ls):
    return "data:image/png;base64," + base64.b64encode(png(size, render(ls, size))).decode("ascii")


def sheet(cands):
    """名前と印の案 [{name, why, glyph}] → 見比べる1枚（HTML）。トレイは本物と同じ描き方（16・24・32 の点の絵）。"""
    lt, dk = load_tokens(False), load_tokens(True)
    rows = []
    for i, c in enumerate(cands):
        check_glyph(c["glyph"])
        tr, hm = tray_marks(c["glyph"]), home_marks(c["glyph"])
        tray = ""
        for label, tk, bar in (("暗いタスクバー", dk, "#1f1f1f"), ("明るいタスクバー", lt, "#eef0f3")):
            cells = "".join('<img src="%s" width="%d" height="%d">' % (_uri(s, layers(tr, "idle", tk)), s, s)
                            for s in (16, 24, 32))
            big = '<img class="big" src="%s" width="96" height="96">' % _uri(16, layers(tr, "idle", tk))
            tray += '<div class="bar" style="background:%s;color:%s"><span>%s</span>%s%s</div>' % (
                bar, "#ddd" if tk is dk else "#333", label, cells, big)
        states = "".join('<figure><img src="%s" width="32" height="32"><figcaption>%s</figcaption></figure>' % (
            _uri(32, layers(tr, st, dk)), cap)
            for st, cap in (("idle", "待ち受け"), ("talk", "通話中"), ("nophone", "電話なし"), ("offline", "届かない")))
        home = "".join('<div class="home" style="background:%s"><div class="app">%s<span style="color:%s">%s</span></div></div>' % (
            bg, svg(layers(hm, "idle", lt), 60), fg, c["name"])
            for bg, fg in (("linear-gradient(160deg,#2b3350,#111522)", "#fff"), ("linear-gradient(160deg,#f4efe6,#d9d2c3)", "#222")))
        rows.append('<section><h2><b>%s</b>案　<span class="name">%s</span></h2><p>%s</p><div class="cols">'
                    '<div><h3>PC のトレイ（16・24・32 の実寸と、16 の拡大）</h3>%s<h3>様子ごと（32）</h3><div class="bar states" '
                    'style="background:#1f1f1f;color:#ddd">%s</div></div><div><h3>回線の電話のホーム</h3><div class="homes">%s</div>'
                    '<h3>大きく（左＝ホームと窓・右＝トレイ）</h3>%s</div></div></section>' % (
                        "ABC"[i] if i < 3 else str(i + 1), c["name"], c.get("why", ""), tray, states, home,
                        svg(layers(hm, "idle", lt), 120) + " " + svg(layers(tr, "idle", lt), 120)))
    return ('<!doctype html><html lang="ja"><meta charset="utf-8"><title>名前と印の案</title><style>'
            'body{margin:0;padding:22px 26px;background:#f3efe7;color:#222226;font-family:"BIZ UDPGothic","Yu Gothic UI",sans-serif}'
            'h1{font-size:22px;margin:0 0 14px}section{background:#fbf8f2;border:1px solid #d8d0c0;border-radius:14px;'
            'padding:14px 18px;margin-bottom:14px}h2{margin:0;font-size:17px;font-weight:400}h2 b{color:#a8402a}'
            '.name{font-size:30px;font-weight:700;margin-left:6px}p{margin:4px 0 10px;font-size:15px;color:#5c574d}'
            'h3{font-size:13px;color:#5c574d;margin:10px 0 4px;font-weight:400}.cols{display:flex;gap:28px}'
            '.bar{display:flex;align-items:center;gap:14px;padding:8px 14px;border-radius:8px;margin-bottom:6px;font-size:13px}'
            '.bar span{width:8.5em}.bar img{image-rendering:pixelated}.big{margin-left:10px}'
            'figure{margin:0 8px 0 0;text-align:center}figcaption{font-size:12px;margin-top:2px}'
            '.homes{display:flex;gap:10px}.home{width:150px;height:130px;border-radius:14px;display:flex;align-items:center;'
            'justify-content:center}.app{display:flex;flex-direction:column;align-items:center;gap:6px;font-size:13px}'
            '</style><h1>通話を取り次ぐアプリ ― 名前と印の案</h1>' + "".join(rows) + "</html>")


def dumps(b):
    """brand.json の形（部品は1行に1つ）。"""
    g = b["glyph"]
    return "\n".join(
        ["{", ' "name": %s,' % json.dumps(b["name"], ensure_ascii=False)]
        + ([' "yomi": %s,' % json.dumps(b["yomi"], ensure_ascii=False)] if b.get("yomi") else [])
        + ([' "name_en": %s,' % json.dumps(b["name_en"], ensure_ascii=False)] if b.get("name_en") else [])
        + [' "old_names": %s,' % json.dumps(b.get("old_names", []), ensure_ascii=False), ' "glyph": [']
        + ["  " + json.dumps(m, ensure_ascii=False) + ("," if i < len(g) - 1 else "") for i, m in enumerate(g)]
        + [" ]", "}"]) + "\n"


def pick(letter, cands_path=None, brand_path=BRAND_JSON):
    """案（brand-candidates.json の A・B・C）を brand.json に入れる。前の名前は old_names に残す（PC の近道の掃除に使う）。"""
    with open(cands_path or os.path.join(ROOT, "brand-candidates.json"), encoding="utf-8") as f:
        cands = json.load(f)
    i = "ABCDEFGH".find(letter.upper()) if len(letter) == 1 else -1
    if i < 0 or i >= len(cands):
        raise ValueError("案は %s のどれか" % "・".join("ABCDEFGH"[:len(cands)]))
    try:
        with open(brand_path, encoding="utf-8") as f:
            cur = json.load(f)
    except (OSError, ValueError):
        cur = {}
    new = cands[i]
    old = [n for n in list(cur.get("old_names", [])) + [cur.get("name")] if isinstance(n, str) and n and n != new["name"]]
    b = {"name": new["name"], "yomi": new.get("yomi"), "name_en": new.get("name_en"), "old_names": list(dict.fromkeys(old)), "glyph": new["glyph"]}
    check_glyph(b["glyph"])
    with open(brand_path, "w", encoding="utf-8", newline="\n") as f:
        f.write(dumps(b))
    return load(brand_path)


def main(argv):
    cmd = argv[0] if argv else ""
    if cmd == "pick" and len(argv) == 2:
        try:
            b = pick(argv[1])
        except (OSError, ValueError) as e:
            print("替えられませんでした: %s" % e)
            return 1
        print("brand.json を「%s」にした（前の名前: %s）" % (b["name"], "・".join(b["old_names"]) or "なし"))
        cmd = "android"
    if cmd in ("android", "check"):
        bad = 0
        for rel, text in android_files().items():
            p = os.path.join(ROOT, "res", *rel.split("/"))
            if cmd == "android":
                with open(p, "w", encoding="utf-8", newline="\n") as f:
                    f.write(text)
                print("書いた: %s" % p)
            else:
                try:
                    with open(p, encoding="utf-8") as f:
                        same = f.read() == text
                except OSError:
                    same = False
                if not same:
                    bad += 1
                    print("brand.json と合っていません（python pc/brand.py android で書き出す）: %s" % p)
        return 1 if bad else 0
    if cmd == "sheet" and len(argv) >= 2:
        if len(argv) >= 3:
            with open(argv[2], encoding="utf-8") as f:
                cands = json.load(f)
        else:
            cands = [load()]
        with open(argv[1], "w", encoding="utf-8") as f:
            f.write(sheet(cands))
        return 0
    print(__doc__)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
