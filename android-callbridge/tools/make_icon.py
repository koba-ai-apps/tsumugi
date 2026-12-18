"""つむぎの印（アイコン）＝「井桁（いげた）」の織りを、ほかの自作アプリと同じ手触り（立体・和紙の上）で描き出す。Pillow だけ。

使い方（リポジトリの android-callbridge の下で。Python は Windows ならフルパス）:
  python tools/make_icon.py            3つの画像を書き出す（何度回しても同じ絵＝乱数の種は固定）
  python tools/make_icon.py --sheet 出力.png   上に加えて、見比べる1枚（前景の実寸・.ico の各寸・トレイの3つの様子）も作る

書き出す物（いずれも ../ からの道）:
  res/drawable-xxhdpi/ic_launcher_fg_washi.png  324×324。和紙の色（#f3efe7）を塗った不透明の前景（res/drawable/ic_launcher_bg_washi.xml の上に重なる）。
                                                  絵は真ん中の約5割（適応アイコンの安全域＝真ん中の約66%の内）
  pc/ui/tsumugi.ico                               16・24・32・48・64・128・256 の7つ（ファイル名は昔のまま）。小さい寸（32 未満）は
                                                  影・粒を省いて、その寸で直に描く＝くっきり
  pc/ui/baton-icon.png                          512×512。丸い角の和紙の板に織りを載せた絵（周りは透ける）

絵の意味: 墨（黒）の縦糸2本・朱（赤）の横糸2本の平織り。左の縦糸は上の横糸の上を通り、右の縦糸は下の横糸の上を通る
（ほかの所は横糸が縦糸の上）。48×48 の升目で、糸の幅 8・間 8。印の形の正本は ../brand.json（トレイと vector）。
こちらは「絵の細工」の台本で、形（UNIT の表）は brand.json の glyph と同じにしてある。
手触り: 薄い明るい縁（#EDE6D8）・内側の丸み・上左から光・右下へ落ちる接地の影・細かい粒。
"""
import argparse
import io
import os
import random
import struct
import sys

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)                     # android-callbridge
SEED = 20261218

WASHI = (243, 239, 231)
SUMI = (43, 43, 43)
SHU = (180, 71, 47)
RIM = (237, 230, 216)
SHADOW = (58, 38, 26)
RIM_HALF = 0.3           # 縁の線の太さの半分（升目の単位。元の絵は 0.9＝0.45 だが、ほかのアプリの細い縁に合わせて細くした）

# 糸（名前, 左, 上, 幅, 高さ, 色）。縦糸＝w・横糸＝f
THREADS = (("wL", 12, 5, 8, 38, SUMI), ("wR", 28, 5, 8, 38, SUMI),
           ("fT", 5, 12, 38, 8, SHU), ("fB", 5, 28, 38, 8, SHU))
# 縦糸が横糸の上を通る所（縦糸, 下になる横糸, 縦糸を重ね直す四角 x y w h）
OVER = (("wL", "fT", (12, 10, 8, 12)), ("wR", "fB", (28, 26, 8, 12)))


class Weave:
    """W×W の画面に、(cx, cy)＝升目 (24,24) の位置・u＝升目1つの大きさ（px）で織りを描く。"""

    def __init__(self, w, u, cx, cy, tactile, grain=None):
        self.w, self.u, self.cx, self.cy, self.tactile, self.grain = w, u, cx, cy, tactile, grain

    def px(self, x, axis):
        return (self.cx if axis == 0 else self.cy) + (x - 24) * self.u

    def mask(self, x, y, w, h, r, grow=0.0):
        m = Image.new("L", (self.w, self.w), 0)
        d = ImageDraw.Draw(m)
        box = [self.px(x - grow, 0), self.px(y - grow, 1), self.px(x + w + grow, 0), self.px(y + h + grow, 1)]
        rr = max(0.0, (r + grow) * self.u)
        if rr > 0.5:
            d.rounded_rectangle(box, radius=rr, fill=255)
        else:
            d.rectangle(box, fill=255)
        return m

    def _off(self, f):
        return max(1, int(round(self.u * f)))

    def thread(self, x, y, w, h, col):
        """糸1本の絵（RGB）と、縁まで含めた形（L）。"""
        u = self.u
        outer = self.mask(x, y, w, h, 4, RIM_HALF)
        inner = self.mask(x, y, w, h, 4, -RIM_HALF)
        body = self.mask(x, y, w, h, 4)
        img = Image.new("RGB", (self.w, self.w), col)
        if self.tactile:
            # 全体の明るさ（左上が少し明るく右下が少し暗い）
            v = Image.linear_gradient("L").resize((self.w, self.w))
            hh = v.transpose(Image.Transpose.ROTATE_90)    # 右が暗い向き
            gr = ImageChops.add(v, hh, 2.0)
            img.paste((255, 255, 255), mask=ImageChops.invert(gr).point(lambda a: int(a * 0.07)))
            img.paste((0, 0, 0), mask=gr.point(lambda a: int(a * 0.12)))
            # 内側の丸み（縁へ向かって少し暗く）
            soft = body.filter(ImageFilter.GaussianBlur(u * 0.9))
            edge = ImageChops.multiply(ImageChops.invert(soft), body)
            img.paste((0, 0, 0), mask=edge.point(lambda a: int(a * 0.42)))
            # 上左の縁は明るく・右下の縁は暗く（わずかな盛り上がり）
            k = self._off(0.32)
            blur = ImageFilter.GaussianBlur(max(0.6, u * 0.16))
            hl = ImageChops.subtract(body, ImageChops.offset(body, k, k)).filter(blur)
            sh = ImageChops.subtract(body, ImageChops.offset(body, -k, -k)).filter(blur)
            img.paste((255, 255, 255), mask=ImageChops.multiply(hl, body).point(lambda a: int(a * 0.34)))
            img.paste((0, 0, 0), mask=ImageChops.multiply(sh, body).point(lambda a: int(a * 0.34)))
            if self.grain is not None:
                img = ImageChops.add(img, self.grain, 1.0, -128)
        rim = ImageChops.subtract(outer, inner)
        img.paste(RIM, mask=rim.point(lambda a: int(a * 0.92)))
        return img, outer, body

    def shadow(self, mask, alpha):
        dx, dy = self._off(0.34), self._off(0.55)
        return (ImageChops.offset(mask, dx, dy).filter(ImageFilter.GaussianBlur(self.u * 0.5))
                .point(lambda a: int(a * alpha)))

    def draw(self, canvas):
        tex = {n: self.thread(x, y, w, h, c) + ((x, y, w, h),) for n, x, y, w, h, c in THREADS}
        for names in (("wL", "wR"), ("fT", "fB")):
            for n in names:
                img, outer, body, _ = tex[n]
                if self.tactile:
                    canvas.paste(SHADOW, mask=self.shadow(body, 0.42))
                canvas.paste(img, mask=outer)
        for warp, weft, (px_, py_, pw, ph) in OVER:
            img, outer, body, _ = tex[warp]
            zone = self.mask(px_ - RIM_HALF - 0.1, py_, pw + 2 * RIM_HALF + 0.2, ph, 0)
            if self.tactile:       # 縦糸が横糸に落とす影（横糸の上・交わりの所だけ）
                cast = ImageChops.multiply(ImageChops.multiply(self.shadow(body, 0.55), tex[weft][2]), zone)
                canvas.paste(SHADOW, mask=cast)
            canvas.paste(img, mask=ImageChops.multiply(outer, zone))


def grain_layer(w, out, amp, seed):
    """粒（RGB・平均 128）。出力の寸の細かさで作って w に伸ばす。"""
    rng = random.Random(seed)
    n = Image.frombytes("L", (out, out), rng.randbytes(out * out)).resize((w, w), Image.Resampling.BILINEAR)
    n = n.point(lambda a: 128 + int((a - 128) * amp))
    return Image.merge("RGB", (n, n, n))


def foreground(out=324, ss=4):
    """適応アイコンの前景。和紙の色の不透明な板に、真ん中の約5割へ織り。"""
    w = out * ss
    canvas = Image.new("RGB", (w, w), WASHI)
    u = 4.5 * ss * out / 324.0
    Weave(w, u, out * ss * 0.5, out * ss * (160 / 324.0), True, grain_layer(w, out, 0.07, SEED)).draw(canvas)
    return canvas.resize((out, out), Image.Resampling.LANCZOS)


def tile_icon(size):
    """アイコン1つ（RGBA）。丸い角の和紙の板に織り。32 未満は影・粒を省く（くっきり）。"""
    tactile = size >= 32
    ss = 4 if size >= 128 else 6 if tactile else 10
    w = size * ss
    inset = 0.0 if size <= 24 else (0.035 if size < 128 else 0.05) * size
    rad = 0.22 * (size - 2 * inset)
    tile = Image.new("L", (w, w), 0)
    ImageDraw.Draw(tile).rounded_rectangle([inset * ss, inset * ss, (size - inset) * ss - 1, (size - inset) * ss - 1],
                                           radius=rad * ss, fill=255)
    canvas = Image.new("RGB", (w, w), WASHI)
    if tactile:     # 板にも、上が少し明るい穏やかなぼかし
        v = Image.linear_gradient("L").resize((w, w))
        canvas.paste((255, 255, 255), mask=ImageChops.invert(v).point(lambda a: int(a * 0.10)))
        canvas.paste((120, 100, 70), mask=v.point(lambda a: int(a * 0.06)))
    frac = 0.80 if size <= 24 else 0.74
    u = size * frac / 38.0 * ss
    # 織りの影が板からはみ出さないよう、描いたあとで板の形に切る
    Weave(w, u, w / 2.0, w / 2.0, tactile, grain_layer(w, size, 0.07, SEED + size) if tactile else None).draw(canvas)
    # 板の縁（細い線）
    bw = max(1.0, size * 0.012) * ss
    edge = ImageChops.subtract(tile, tile.filter(ImageFilter.MinFilter(max(3, int(bw) | 1))))
    canvas.paste((205, 196, 178), mask=edge.point(lambda a: int(a * 0.85)))
    rgba = canvas.convert("RGBA")
    rgba.putalpha(tile)
    rgba = rgba.resize((size, size), Image.Resampling.LANCZOS)
    if size >= 128:   # 板の下の接地の影
        sh = Image.new("L", (w, w), 0)
        sh.paste(tile, (0, int(size * 0.012 * ss)))
        sh = sh.filter(ImageFilter.GaussianBlur(size * 0.012 * ss)).point(lambda a: int(a * 0.30))
        base = Image.new("RGBA", (w, w), SHADOW + (0,))
        base.putalpha(sh)
        base = base.resize((size, size), Image.Resampling.LANCZOS)
        rgba = Image.alpha_composite(base, rgba)
    return rgba


def ico_bytes(images):
    """[(寸, RGBA)] → .ico の中身。256 だけ PNG・ほかは 32bit の BMP（標準の作り）。"""
    res = []
    for s, im in images:
        if s >= 256:
            b = io.BytesIO()
            im.save(b, "PNG", optimize=True)
            res.append((s, b.getvalue()))
            continue
        bgra = im.tobytes("raw", "BGRA")
        rows = [bgra[i * s * 4:(i + 1) * s * 4] for i in range(s)]
        mask = bytes(((s + 31) // 32) * 4 * s)
        head = struct.pack("<IiiHHIIiiII", 40, s, s * 2, 1, 32, 0, s * s * 4 + len(mask), 0, 0, 0, 0)
        res.append((s, head + b"".join(reversed(rows)) + mask))
    off = 6 + 16 * len(res)
    out = struct.pack("<HHH", 0, 1, len(res))
    for s, r in res:
        out += struct.pack("<BBBBHHII", s % 256, s % 256, 0, 0, 1, 32, len(r), off)
        off += len(r)
    return out + b"".join(r for _, r in res)


SIZES = (16, 24, 32, 48, 64, 128, 256)


def build():
    """3つの画像を書き出して {道: 画像や寸} を返す。"""
    p_fg = os.path.join(ROOT, "res", "drawable-xxhdpi", "ic_launcher_fg_washi.png")
    p_ico = os.path.join(ROOT, "pc", "ui", "tsumugi.ico")
    p_png = os.path.join(ROOT, "pc", "ui", "baton-icon.png")
    fg = foreground()
    fg.save(p_fg, optimize=True)
    icons = [(s, tile_icon(s)) for s in SIZES]
    with open(p_ico, "wb") as f:
        f.write(ico_bytes(icons))
    big = tile_icon(512)
    big.save(p_png, optimize=True)
    for p in (p_fg, p_ico, p_png):
        print("書いた: %s（%d バイト）" % (p, os.path.getsize(p)))
    return fg, dict(icons), big


def tray_image(brand, glyph, state, size, dark):
    ls = brand.layers(brand.tray_marks(glyph), state, brand.load_tokens(dark))
    return Image.frombuffer("RGBA", (size, size), brand.render(ls, size), "raw", "BGRA", 0, 1)


def jp_font(size):
    """日本語の書体（Windows の標準の所から探す。無ければ Pillow の既定＝日本語は出ない）。"""
    for n in ("BIZ-UDGothicR.ttc", "YuGothM.ttc", "meiryo.ttc", "msgothic.ttc", "NotoSansCJK-Regular.ttc"):
        try:
            return ImageFont.truetype(n, size)
        except OSError:
            pass
    return ImageFont.load_default()


def sheet(path, fg, icons):
    """見比べる1枚: 前景の実寸（和紙の背景の上）・.ico の16/24/32/48・トレイの3つの様子（16と32）。"""
    sys.path.insert(0, os.path.join(ROOT, "pc"))
    import brand
    b = brand.load()
    page = Image.new("RGB", (1000, 840), (250, 248, 243))
    d = ImageDraw.Draw(page)
    d.font = jp_font(14)
    d.text((20, 12), "つむぎ アイコン案（井桁）  前景 324px 1:1 / .ico 16・24・32・48 / トレイ 16・32", fill=(60, 56, 48))
    page.paste(fg, (20, 40))
    d.text((20, 368), "前景 324px（和紙の背景 #f3efe7 の上・実寸）", fill=(90, 84, 72))
    x = 370
    d.text((x, 44), ".ico の各寸（白い下地・暗い下地で実寸と、右に 4倍の拡大）", fill=(90, 84, 72))
    y = 70
    for s in (16, 24, 32, 48):
        for bg, ox in (((255, 255, 255), 0), ((32, 32, 36), 300)):
            d.rectangle([x + ox, y, x + ox + 290, y + 74], fill=bg)
            page.paste(icons[s], (x + ox + 10, y + 12), icons[s])
            big = icons[s].resize((s * 4, s * 4), Image.Resampling.NEAREST) if s <= 16 else icons[s].resize((64, 64), Image.Resampling.NEAREST)
            page.paste(big, (x + ox + 100, y + 5), big)
        d.text((x + 8, y + 78), "%d px" % s, fill=(90, 84, 72))
        y += 92
    # トレイ（暗い・明るいタスクバー）
    d.text((20, 452), "トレイ（暗い／明るいタスクバー・左から 待ち受け・通話中・届かない）16px と 32px（右＝8倍に拡大の 16px）", fill=(90, 84, 72))
    y = 478
    for dark, bar in ((True, (31, 31, 31)), (False, (238, 240, 243))):
        d.rectangle([20, y, 980, y + 150], fill=bar)
        x2 = 40
        for st in ("idle", "talk", "offline"):
            for s in (16, 32):
                im = tray_image(brand, b["glyph"], st, s, dark)
                page.paste(im, (x2, y + 14), im)
                x2 += s + 14
            im = tray_image(brand, b["glyph"], st, 16, dark).resize((128, 128), Image.Resampling.NEAREST)
            page.paste(im, (x2, y + 11), im)
            x2 += 128 + 40
        y += 160
    d.text((20, 806), "トレイは今までどおり『様子の色のシルエット』（待ち受け＝朱・通話中＝緑・届かない＝灰）。糸の上下は白い切れ目で表す。", fill=(90, 84, 72))
    page.save(path)
    print("書いた: %s" % path)


def main(argv):
    ap = argparse.ArgumentParser(description="つむぎのアイコン（井桁）を書き出す")
    ap.add_argument("--sheet", metavar="PNG", help="見比べる1枚も作る")
    a = ap.parse_args(argv)
    fg, icons, _ = build()
    if a.sheet:
        sheet(a.sheet, fg, icons)
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
