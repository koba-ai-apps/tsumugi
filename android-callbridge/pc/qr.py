# つむぎの連携の QR に使う（callbridge_pc.py が呼ぶ）。作りは Project Nayuki の QR Code generator library の考え方（NOTICE.md）。
"""1.65: 手元の連携の QR を作る小さな作り手（外の部品を入れない・pair-qr の窓だけが使う）。
byte mode・誤り訂正 M（15%）・版 1〜20・8 つの mask から規格の減点の一番少ない物。作りは ISO/IEC 18004 の手順のまま
（Nayuki の「QR Code generator library」の考え方＝表は誤り訂正の数とブロックの数の 2 つだけ・残りは式で出す）。
encode(data) → 升の 2 次元の並び（True＝黒）。周りの白い枠（4 升）は描く側で足す。"""

ECC_PER_BLOCK_M = [-1, 10, 16, 26, 18, 24, 16, 18, 22, 22, 26, 30, 22, 22, 24, 24, 28, 28, 26, 26, 26]
BLOCKS_M = [-1, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5, 5, 8, 9, 9, 10, 10, 11, 13, 14, 16]
MAX_VER = 20
FORMAT_M = 0b00   # 誤り訂正 M の書式の 2 ビット


def raw_modules(ver):
    """その版で中身（データ＋誤り訂正）に使える升の数。"""
    r = (16 * ver + 128) * ver + 64
    if ver >= 2:
        n = ver // 7 + 2
        r -= (25 * n - 10) * n - 55
        if ver >= 7:
            r -= 36
    return r


def data_codewords(ver):
    return raw_modules(ver) // 8 - ECC_PER_BLOCK_M[ver] * BLOCKS_M[ver]


def _gf_mul(x, y):
    z = 0
    for i in range(7, -1, -1):
        z = (z << 1) ^ ((z >> 7) * 0x11D)
        z ^= ((y >> i) & 1) * x
    return z & 0xFF


def _rs_divisor(deg):
    res = [0] * (deg - 1) + [1]
    root = 1
    for _ in range(deg):
        for j in range(deg):
            res[j] = _gf_mul(res[j], root)
            if j + 1 < deg:
                res[j] ^= res[j + 1]
        root = _gf_mul(root, 0x02)
    return res


def _rs_remainder(data, div):
    res = [0] * len(div)
    for b in data:
        f = b ^ res.pop(0)
        res.append(0)
        for i, c in enumerate(div):
            res[i] ^= _gf_mul(c, f)
    return res


def _codewords(data, ver):
    """byte mode の符号語（データ＋誤り訂正を規格の順に交互に並べた物）。"""
    bits = []

    def put(v, n):
        bits.extend((v >> i) & 1 for i in range(n - 1, -1, -1))

    put(0b0100, 4)
    put(len(data), 8 if ver <= 9 else 16)
    for b in data:
        put(b, 8)
    cap = data_codewords(ver) * 8
    put(0, min(4, cap - len(bits)))
    put(0, (-len(bits)) % 8)
    pad = 0xEC
    while len(bits) < cap:
        put(pad, 8)
        pad ^= 0xEC ^ 0x11
    cw = [int("".join(map(str, bits[i:i + 8])), 2) for i in range(0, len(bits), 8)]
    nb, ecl = BLOCKS_M[ver], ECC_PER_BLOCK_M[ver]
    raw = raw_modules(ver) // 8
    short_n = nb - raw % nb
    short_len = raw // nb
    div = _rs_divisor(ecl)
    blocks, k = [], 0
    for i in range(nb):
        dl = short_len - ecl + (0 if i < short_n else 1)
        d = cw[k:k + dl]
        k += dl
        blocks.append((d, _rs_remainder(d, div)))
    out = []
    for i in range(short_len - ecl + 1):
        for j, (d, _) in enumerate(blocks):
            if i < len(d):
                out.append(d[i])
    for i in range(ecl):
        for _, e in blocks:
            out.append(e[i])
    return out


def _align_pos(ver):
    if ver == 1:
        return []
    n = ver // 7 + 2
    step = (ver * 8 + n * 3 + 5) // (n * 4 - 4) * 2
    size = ver * 4 + 17
    return [6] + [size - 7 - i * step for i in range(n - 2, -1, -1)]


def _bch_format(mask):
    d = (FORMAT_M << 3) | mask
    r = d
    for _ in range(10):
        r = (r << 1) ^ ((r >> 9) * 0x537)
    return ((d << 10) | r) ^ 0x5412


def _bch_version(ver):
    r = ver
    for _ in range(12):
        r = (r << 1) ^ ((r >> 11) * 0x1F25)
    return (ver << 12) | r


class _Grid:
    def __init__(self, ver):
        self.ver = ver
        self.n = ver * 4 + 17
        self.m = [[False] * self.n for _ in range(self.n)]
        self.fn = [[False] * self.n for _ in range(self.n)]

    def set_fn(self, x, y, dark):
        self.m[y][x] = dark
        self.fn[y][x] = True

    def draw_function(self):
        n = self.n
        for i in range(n):
            self.set_fn(6, i, i % 2 == 0)
            self.set_fn(i, 6, i % 2 == 0)
        for cx, cy in ((3, 3), (n - 4, 3), (3, n - 4)):
            for dy in range(-4, 5):
                for dx in range(-4, 5):
                    x, y = cx + dx, cy + dy
                    if 0 <= x < n and 0 <= y < n:
                        d = max(abs(dx), abs(dy))
                        self.set_fn(x, y, d not in (2, 4))
        al = _align_pos(self.ver)
        for i, a in enumerate(al):
            for j, b in enumerate(al):
                if (i == 0 and j == 0) or (i == 0 and j == len(al) - 1) or (i == len(al) - 1 and j == 0):
                    continue
                for dy in range(-2, 3):
                    for dx in range(-2, 3):
                        self.set_fn(a + dx, b + dy, max(abs(dx), abs(dy)) != 1)
        self.draw_format(0)
        if self.ver >= 7:
            bits = _bch_version(self.ver)
            for i in range(18):
                bit = (bits >> i) & 1 == 1
                a, b = n - 11 + i % 3, i // 3
                self.set_fn(a, b, bit)
                self.set_fn(b, a, bit)

    def draw_format(self, mask):
        bits = _bch_format(mask)
        n = self.n
        g = lambda i: (bits >> i) & 1 == 1  # noqa: E731
        for i in range(6):
            self.set_fn(8, i, g(i))
        self.set_fn(8, 7, g(6))
        self.set_fn(8, 8, g(7))
        self.set_fn(7, 8, g(8))
        for i in range(9, 15):
            self.set_fn(14 - i, 8, g(i))
        for i in range(8):
            self.set_fn(n - 1 - i, 8, g(i))
        for i in range(8, 15):
            self.set_fn(8, n - 15 + i, g(i))
        self.set_fn(8, n - 8, True)

    def draw_data(self, cw):
        n, i = self.n, 0
        total = len(cw) * 8
        right = n - 1
        while right >= 1:
            if right == 6:
                right = 5
            for vert in range(n):
                for j in range(2):
                    x = right - j
                    upward = ((right + 1) & 2) == 0
                    y = n - 1 - vert if upward else vert
                    if not self.fn[y][x] and i < total:
                        self.m[y][x] = (cw[i >> 3] >> (7 - (i & 7))) & 1 == 1
                        i += 1
            right -= 2

    def apply_mask(self, mask):
        f = [lambda x, y: (x + y) % 2 == 0, lambda x, y: y % 2 == 0, lambda x, y: x % 3 == 0,
             lambda x, y: (x + y) % 3 == 0, lambda x, y: (x // 3 + y // 2) % 2 == 0,
             lambda x, y: x * y % 2 + x * y % 3 == 0, lambda x, y: (x * y % 2 + x * y % 3) % 2 == 0,
             lambda x, y: ((x + y) % 2 + x * y % 3) % 2 == 0][mask]
        for y in range(self.n):
            for x in range(self.n):
                if not self.fn[y][x] and f(x, y):
                    self.m[y][x] = not self.m[y][x]

    def penalty(self):
        n, m, s = self.n, self.m, 0
        lines = [row for row in m] + [[m[y][x] for y in range(n)] for x in range(n)]
        for line in lines:
            run, prev = 0, None
            for v in line:
                if v == prev:
                    run += 1
                else:
                    if run >= 5:
                        s += run - 2
                    run, prev = 1, v
            if run >= 5:
                s += run - 2
            # 見つける印に似た並び（1:1:3:1:1 と前後の 4 の白）
            t = "".join("1" if v else "0" for v in line)
            for pat in ("00001011101", "10111010000"):
                s += 40 * sum(1 for i in range(len(t) - 10) if t[i:i + 11] == pat)
        for y in range(n - 1):
            for x in range(n - 1):
                c = m[y][x]
                if c == m[y][x + 1] == m[y + 1][x] == m[y + 1][x + 1]:
                    s += 3
        dark = sum(sum(r) for r in m)
        total = n * n
        k = (abs(dark * 20 - total * 10) + total - 1) // total - 1
        s += max(k, 0) * 10
        return s


def encode(data):
    """bytes（か str＝UTF-8）→ 升の並び（list の list・True＝黒）。入りきらなければ ValueError。"""
    if isinstance(data, str):
        data = data.encode("utf-8")
    for ver in range(1, MAX_VER + 1):
        head = 4 + (8 if ver <= 9 else 16)
        if head + len(data) * 8 <= data_codewords(ver) * 8:
            break
    else:
        raise ValueError("QR に入りきらない（%d バイト）" % len(data))
    cw = _codewords(data, ver)
    best = None
    for mask in range(8):
        g = _Grid(ver)
        g.draw_function()
        g.draw_data(cw)
        g.apply_mask(mask)
        g.draw_format(mask)
        p = g.penalty()
        if best is None or p < best[0]:
            best = (p, g)
    return best[1].m
