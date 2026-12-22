"""本物の頁 ↔ 受け手 ↔ にせの電話 の試験（playwright の chromium・入っていなければ Edge＝channel="msedge"）。
にせのマイク（--use-file-for-fake-audio-capture の 440Hz）が電話へ無音でない枠で届く／電話が送った音で頁の再生側が動く、を見る。
写しは CALLBRIDGE_SHOTS（無ければ一時の置き場の shots/）に撮る（小窓と本体の窓・明と暗・幅 380・560・900）。
窓の大きさ: 本体 560×720・着信の小窓 380×320（外枠）。窓の枠の分（32）を引いた頁の大きさ＝本体 688・小窓 288 で撮り・確かめる。
回し方: <python.exe> -m unittest test_ui_playwright（pc/ で）。"""
import math
import os
import struct
import sys
import tempfile
import time
import unittest
import wave

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import callbridge_pc as cb  # noqa: E402
from test_callbridge_pc import TEST_NETS, TMP_ROOT, FakeSound, FakeWindows, Phone, new_home, wait_for  # noqa: E402

try:
    from playwright.sync_api import sync_playwright
except ImportError:   # pragma: no cover
    sync_playwright = None

SHOTS = os.environ.get("CALLBRIDGE_SHOTS") or os.path.join(TMP_ROOT, "shots")
RING_W, RING_H = 380, 288   # 着信の小窓 380×320 の頁の分
MAIN_H = 688                # 本体の窓 560×720 の頁の分

# 画面の決まり の機械の確かめ（見えている物だけ）: 字のはみ出し（切れて見えない）・ボタンの高さ 44 未満・重なり・画面外・旧和語（aria・title も）。
# 頁の中を送る所（.body・.list）の中の縦の外れは画面外に数えない（送れば見える）。
INSPECT = r"""
(function () {
  var vw = innerWidth, vh = innerHeight, out = {cut: [], small: [], overlap: [], off: [], words: []};
  var OLD = /札|板|釦|頁|窓|繋|足す|足し|外す|版|待っている口|圏外|合言葉|棒|控え|住所|叩く|鍵盤/;
  function vis(e) { var r = e.getBoundingClientRect(), c = getComputedStyle(e);
    return r.width > 0 && r.height > 0 && c.visibility !== "hidden" && c.display !== "none"; }
  // 親の overflow で隠れている部分は数えない（履歴を中で送る所）。見えている分だけを返す（無ければ null）
  function shown(e) {
    var r = e.getBoundingClientRect(), L = r.left, T = r.top, R = r.right, B = r.bottom;
    for (var p = e.parentElement; p && p !== document.documentElement; p = p.parentElement) {
      var c = getComputedStyle(p);
      if (c.overflowX !== "visible" || c.overflowY !== "visible") {
        var q = p.getBoundingClientRect();
        L = Math.max(L, q.left); T = Math.max(T, q.top); R = Math.min(R, q.right); B = Math.min(B, q.bottom);
      }
    }
    return R - L > 0.5 && B - T > 0.5 ? {left: L, top: T, right: R, bottom: B} : null;
  }
  function d(e) { return e.tagName.toLowerCase() + (e.id ? "#" + e.id : "") + (e.className && e.className.baseVal === undefined ? "." + String(e.className).trim().replace(/\s+/g, ".") : "") + "「" + (e.textContent || "").trim().slice(0, 16) + "」"; }
  function scroller(e) { for (var p = e.parentElement; p; p = p.parentElement) { var o = getComputedStyle(p).overflowY; if (o === "auto" || o === "scroll") return p; } return null; }
  function own(e) { return Array.prototype.some.call(e.childNodes, function (n) { return n.nodeType === 3 && n.textContent.trim(); }); }
  var all = Array.prototype.filter.call(document.querySelectorAll("body *"), function (e) { return vis(e) && !e.closest(".kit-note") && shown(e); });
  var sr = document.querySelector(".body > h1");
  all = all.filter(function (e) { return e !== sr; });
  all.forEach(function (e) {
    var c = getComputedStyle(e), r = e.getBoundingClientRect();
    // 切れている字。ただし設計どおりの「…（末尾を省略）」は、全文を title に持っている時だけ許す
    if (own(e) && c.overflowX !== "visible" && e.scrollWidth > e.clientWidth + 1 && !(c.textOverflow === "ellipsis" && e.title)) out.cut.push(d(e));
    if (e.matches("button, [role=button]") && (r.height < 43.5 || r.width < 43.5)) out.small.push(d(e) + " " + Math.round(r.width) + "x" + Math.round(r.height));
    if (r.left < -0.5 || r.right > vw + 0.5) out.off.push(d(e) + " 横");
    if (!scroller(e) && (r.top < -0.5 || r.bottom > vh + 0.5)) out.off.push(d(e) + " 縦 " + Math.round(r.top) + "〜" + Math.round(r.bottom));
  });
  var leaf = all.filter(function (e) { return own(e) || e.matches("button, .badge, .meter, .qr, .apptag"); });
  for (var i = 0; i < leaf.length; i++) for (var j = i + 1; j < leaf.length; j++) {
    var a = leaf[i], b = leaf[j];
    if (a.contains(b) || b.contains(a)) continue;
    var A = shown(a), B = shown(b);
    var w = Math.min(A.right, B.right) - Math.max(A.left, B.left), h = Math.min(A.bottom, B.bottom) - Math.max(A.top, B.top);
    if (w > 1 && h > 1) out.overlap.push(d(a) + " × " + d(b));
  }
  var texts = [document.title];
  Array.prototype.forEach.call(document.querySelectorAll("body *"), function (e) {
    ["aria-label", "title", "placeholder", "alt"].forEach(function (k) { if (e.getAttribute(k)) texts.push(e.getAttribute(k)); });
    if (own(e)) Array.prototype.forEach.call(e.childNodes, function (n) { if (n.nodeType === 3) texts.push(n.textContent); });
  });
  texts.forEach(function (t) { if (OLD.test(t.replace(/ウィンドウ/g, ""))) out.words.push(t.trim().slice(0, 30)); });
  return out;
})()
"""


def setUpModule():
    cb.use_nets(TEST_NETS)   # 試しの許す網（test_callbridge_pc と同じ）


def tearDownModule():
    cb.load_nets()


def tone_wav(path, f=440, sec=10, rate=48000):
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(rate)
        w.writeframes(b"".join(struct.pack("<h", int(12000 * math.sin(2 * math.pi * f * i / rate))) for i in range(rate * sec)))


@unittest.skipIf(sync_playwright is None, "playwright が無い")
class UiTest(unittest.TestCase):
    maxDiff = None
    @classmethod
    def setUpClass(cls):
        os.makedirs(SHOTS, exist_ok=True)
        cls.wav = os.path.join(tempfile.mkdtemp(prefix="cbwav-", dir=TMP_ROOT), "tone.wav")
        tone_wav(cls.wav)
        cls.pw = sync_playwright().start()
        args = ["--use-fake-device-for-media-stream", "--use-fake-ui-for-media-stream",
                "--use-file-for-fake-audio-capture=" + cls.wav.replace("\\", "/"),
                "--autoplay-policy=no-user-gesture-required"]
        try:
            cls.browser = cls.pw.chromium.launch(args=args)
        except Exception:   # chromium が入っていない時は Edge・Edge も無ければ Chrome（Linux の google-chrome）
            try:
                cls.browser = cls.pw.chromium.launch(channel="msedge", args=args)
            except Exception:
                cls.browser = cls.pw.chromium.launch(channel="chrome", args=args)

    @classmethod
    def tearDownClass(cls):
        cls.browser.close()
        cls.pw.stop()

    def setUp(self):
        self.home = new_home()
        self.srv = cb.Server(base=self.home, port=0, ui_port=0, bind="127.0.0.1", window=False, sound=FakeSound(),
                             windows=FakeWindows(), allow_loopback=True, name="TESTPC",
                             addrs=["172.16.100.4", "100.64.0.51"]).start()
        self.ctxs = []

    def tearDown(self):
        for c in self.ctxs:
            c.close()
        self.srv.stop()

    def page(self, path, w, h, scheme="light", init=None):
        ctx = self.browser.new_context(viewport={"width": w, "height": h}, color_scheme=scheme,
                                       permissions=["microphone"], bypass_csp=True)   # 頁の CSP が試験の式を止めるため
        self.ctxs.append(ctx)
        p = ctx.new_page()
        if init:
            p.add_init_script(init)
        self.errors = []
        p.on("pageerror", lambda e: self.errors.append(str(e)))
        p.goto("http://127.0.0.1:%d/%s?k=%s" % (self.srv.ui_port, path, self.srv.k))
        return p

    def shot(self, p, name):
        p.screenshot(path=os.path.join(SHOTS, name + ".png"))

    def hello(self):
        dev, tok = self.srv.devices.add("回線の電話")
        ph = Phone(self.srv.port, self.srv.fp)
        ph.send({"t": "hello", "v": 1, "dev": dev, "token": tok})
        self.assertEqual(ph.json()["t"], "ok")
        return ph

    def test_call_audio_both_ways(self):
        ph = self.hello()
        ph.send({"t": "ring", "call": "c1", "name": "試し 太郎（携帯）"})   # 鳴ってから小窓が起きる（本物と同じ順）
        self.assertTrue(wait_for(lambda: self.srv.call is not None))
        p = self.page("ring", RING_W, RING_H)
        p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
        p.click("#answer")
        self.assertEqual(ph.json(), {"t": "answer"})
        ph.send({"t": "active", "call": "c1"})
        p.wait_for_function("window.cbRing.state() === 'active'")
        # 頁のマイク → 電話（無音でない枠）
        peak, frames, end = 0, 0, time.monotonic() + 8
        while time.monotonic() < end and not (frames >= 25 and peak > 2000):
            t, b = ph.frame(5)
            if t == cb.T_AUDIO:
                frames += 1
                pcm = struct.unpack("<%dh" % len(b), cb.ulaw_decode(b))
                peak = max(peak, max(abs(x) for x in pcm))
        self.assertGreaterEqual(frames, 25)
        self.assertGreater(peak, 2000, "にせのマイクの音が電話へ届かない（無音）")
        # 電話 → 頁の再生（1 秒の 660Hz）
        for n in range(50):
            pcm = struct.pack("<320h", *[int(10000 * math.sin(2 * math.pi * 660 * (n * 320 + i) / 16000)) for i in range(320)])
            ph.audio(cb.ulaw_encode(pcm))
            time.sleep(0.02)
        p.wait_for_function("window.cbStats && window.cbStats.played > 8000 && window.cbStats.peakOut > 0.1", timeout=5000)
        p.wait_for_timeout(600)
        self.assertFalse(p.is_visible("#answer"))   # 出た後は上の段を空けたまま・「切る」は下の段のまま
        # 切る → hangup → ended → 「終わりました」
        p.click("#cut")
        while True:
            m = ph.json()
            if m["t"] != "pong":
                break
        self.assertEqual(m, {"t": "hangup"})
        ph.send({"t": "ended", "call": "c1", "why": "end"})
        p.wait_for_function("window.cbRing.state() === 'closed'")
        self.assertEqual(p.inner_text("#name"), "終わりました")
        self.assertEqual(self.errors, [])
        ph.close()

    def ring_session(self, scheme, call, name="山田 工務店", **extra):
        """鳴らして小窓（380×320 の頁の分）を開く。(page, phone)。"""
        ph = self.hello()
        ph.send(dict({"t": "ring", "call": call, "name": name}, **extra))
        self.assertTrue(wait_for(lambda: self.srv.call is not None))
        p = self.page("ring", RING_W, RING_H, scheme)
        p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
        return p, ph

    def box(self, p, sel):
        return p.locator(sel).bounding_box()

    def band(self, p):
        return p.evaluate("[document.getElementById('band').dataset.level, document.getElementById('bandPill').textContent.trim(),"
                          " document.getElementById('bandMsg').textContent.trim(), document.getElementById('band').getAttribute('aria-label')]")

    def clean(self, p, label):
        r = p.evaluate(INSPECT)
        self.assertEqual({k: v for k, v in r.items() if v}, {}, label)

    def test_ring_state_table(self):
        """計画 7.3 の表（PC の小窓）: 鳴っている＝帯 RING・「出る」64（上の段）・「切る」48 の枠（下の段）／出た後＝帯 TALK・上の段は空けたまま・
        「切る」は同じ下の段（56・塗り・動かない）／つなぎ直し＝帯 WARN／終わりの文＝帯 MUTED。「と通話中」の字は無い。"""
        for scheme in ("light", "dark"):
            p, ph = self.ring_session(scheme, "t-" + scheme)
            lv, pill, msg, aria = self.band(p)
            self.assertEqual((lv, pill, msg), ("ring", "着信中", "接続先の電話から"))
            self.assertEqual(aria, "状態: 着信中、接続先の電話から")
            self.assertEqual(p.inner_text("#apptag"), "電話")
            ans, cut, tag, name = self.box(p, "#answer"), self.box(p, "#cut"), self.box(p, "#apptag"), self.box(p, "#name")
            self.assertEqual((round(ans["height"]), round(ans["width"])), (64, RING_W - 32))
            self.assertEqual((round(cut["height"]), round(cut["width"])), (48, RING_W - 32))
            self.assertGreaterEqual(cut["y"] - (ans["y"] + ans["height"]), 16)   # 上の段と下の段の間は 16 以上
            self.assertLess(ans["y"], cut["y"])
            self.assertLessEqual(cut["y"] + cut["height"], RING_H)
            self.assertEqual(p.get_attribute("#cut", "class").split(), ["cut"])
            self.clean(p, "ring " + scheme)
            self.shot(p, "ring-%s-ringing" % scheme)
            # 出る → 通話中（上の段は空けたまま・「切る」は動かない）
            p.click("#answer")
            self.assertEqual(ph.json(), {"t": "answer"})
            ph.send({"t": "active", "call": "t-" + scheme})
            p.wait_for_function("window.cbRing.state() === 'active'")
            p.wait_for_timeout(700)
            lv, pill, msg, aria = self.band(p)
            self.assertEqual((lv, msg), ("talk", "接続先の電話"))
            self.assertRegex(pill, r"^通話中 \d+:\d\d$")
            self.assertNotIn("と通話中", p.inner_text("#ring"))
            self.assertFalse(p.is_visible("#answer"))
            ans2, cut2, tag2, name2 = self.box(p, "#answer"), self.box(p, "#cut"), self.box(p, "#apptag"), self.box(p, "#name")
            self.assertEqual(ans2, ans)   # 場所は空けたまま（出る の場所へ「切る」は来ない）
            self.assertEqual((cut2["x"], cut2["width"], cut2["y"] + cut2["height"]), (cut["x"], cut["width"], cut["y"] + cut["height"]))   # 下の段の下端は同じ
            self.assertEqual(round(cut2["height"]), 56)
            self.assertGreaterEqual(cut2["y"] - (ans2["y"] + ans2["height"]), 16)
            self.assertEqual((tag2, name2), (tag, name))   # 回線のピルと名前も動かない
            self.assertIn("talk", p.get_attribute("#cut", "class").split())
            self.clean(p, "talk " + scheme)
            self.shot(p, "ring-%s-active" % scheme)
            # 線が切れて電話からの繋ぎ直しを待つ（ring に back を付けた着信で）
            ph.close()
            p.wait_for_function("window.cbRing.state() === 'closed'")   # back 無しの着信は切れた＝「切れました」
            self.assertEqual(p.inner_text("#name"), "切れました")
            self.assertEqual(self.band(p)[:3], ["muted", "通話終了", ""])
            self.assertFalse(p.is_visible("#btns"))
            self.clean(p, "lost " + scheme)
            self.shot(p, "ring-%s-lost" % scheme)
            self.srv.call = None

    def test_ring_line_away_ended_shots(self):
        for scheme in ("light", "dark"):
            # LINE の通話（回線のピルが「LINE 通話」）
            p, ph = self.ring_session(scheme, "l-" + scheme, "LINE・山田 太郎", app="line", back=60)
            self.assertEqual(p.inner_text("#apptag"), "LINE 通話")
            tag = self.box(p, "#apptag")
            self.shot(p, "ring-%s-line" % scheme)
            p.click("#answer")
            self.assertEqual(ph.json(), {"t": "answer"})
            ph.send({"t": "active", "call": "l-" + scheme})
            p.wait_for_function("window.cbRing.state() === 'active'")
            cut = self.box(p, "#cut")
            # つなぎ直し中（線が切れた・電話からの繋ぎ直しを待つ）＝帯 WARN・ボタンは通話中と同じ
            ph.close()
            p.wait_for_function("document.getElementById('bandPill').textContent.indexOf('つなぎ直し') >= 0")
            self.assertEqual(self.band(p)[:2], ["warn", "つなぎ直しています"])
            self.assertEqual(self.box(p, "#cut"), cut)
            self.assertEqual(self.box(p, "#apptag"), tag)
            self.assertFalse(p.is_visible("#answer"))
            self.clean(p, "away " + scheme)
            self.shot(p, "ring-%s-away" % scheme)
            # 戻らない＝終わり（終わりの文・帯 MUTED・上下の段は空けたまま）
            self.srv.call = None
            p2, ph2 = self.ring_session(scheme, "e-" + scheme, "山田 工務店")
            ph2.send({"t": "ended", "call": "e-" + scheme, "why": "end"})
            p2.wait_for_function("window.cbRing.state() === 'closed'")
            self.assertEqual(self.band(p2)[:3], ["muted", "通話終了", ""])
            self.assertEqual(p2.inner_text("#name"), "終わりました")
            self.assertEqual(self.box(p2, "#btns")["height"], 64 + 16 + 56 + 16)   # 場所は空けたまま
            self.clean(p2, "ended " + scheme)
            self.shot(p2, "ring-%s-ended" % scheme)
            ph2.close()
            self.srv.call = None

    def test_ring_status_message_sets_band_hint(self):
        """小窓も status を受ける（マウスを乗せた時の一言）。帯の強さは通話の様子で決まる。"""
        p, ph = self.ring_session("light", "s1")
        p.wait_for_function("document.getElementById('band').title.indexOf('着信') >= 0")
        self.assertEqual(self.band(p)[0], "ring")
        ph.close()

    def test_ring_shots(self):
        for scheme in ("light", "dark"):
            ph = self.hello()
            ph.send({"t": "ring", "call": "c-" + scheme, "name": "とても長い名前の取引先の担当者さん（会社の代表番号）"})
            self.assertTrue(wait_for(lambda: self.srv.call is not None))
            p = self.page("ring", RING_W, RING_H, scheme)
            p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
            box1 = p.locator("#answer").bounding_box()
            self.assertEqual(p.evaluate("(function () { var e = document.getElementById('name'); return e.scrollWidth > e.clientWidth; })()"), True)   # 長い名前は …（1 行で切る）
            self.assertLessEqual(p.evaluate("document.getElementById('name').getBoundingClientRect().height"), 30)
            self.shot(p, "ring-%s-ringing-long" % scheme)
            p.click("#answer")
            self.assertEqual(ph.json(), {"t": "answer"})
            ph.send({"t": "active", "call": "c-" + scheme})
            p.wait_for_function("window.cbRing.state() === 'active'")
            p.wait_for_timeout(1200)
            self.shot(p, "ring-%s-active-long" % scheme)
            box2 = p.locator("#cut").bounding_box()
            self.assertLessEqual(box2["x"] + box2["width"], 380)
            self.assertLessEqual(box1["x"] + box1["width"], 380)
            ph.close()
            p.wait_for_function("window.cbRing.state() === 'closed'")
            self.assertEqual(p.inner_text("#name"), "切れました")
            self.srv.call = None

    def put_history(self, n=None):
        """履歴を入れて、開いている窓へも送る。n 無し＝見本の 6 件（出た・出られなかった・ほかの端末・断った）。"""
        rows = [("山田 工務店", "TEL-A", "missed", 0), ("佐藤 電設", "TEL-A", "me", 77), ("田中 花子", "ほかの人の TEL-B", "other", 0),
                ("090-1234-5678", "TEL-A", "rejected", 0), ("鈴木 商店", "TEL-A", "phone", 0), ("高橋 鉄工所", "TEL-A", "rejected-other", 0)]
        for i in range(n or len(rows)):
            self.srv.history.add(*rows[i % len(rows)])
        self.srv.push({"t": "history", "list": self.srv.history.public()})

    def push_devices(self):
        self.srv.push({"t": "devices", "list": self.srv.devices.public()})

    def test_main_shots(self):
        """本体の窓（日常は 560×720・幅 700 以上は 2 列）を 380・560・900 × 明暗で撮り、状態ごとに 画面の決まり の確かめを通す。"""
        for scheme in ("light", "dark"):
            for w in (380, 560, 900):
                for d in list(self.srv.devices.public()):
                    self.srv.devices.remove(d["id"])
                self.srv.history.items = []
                tag = "main-%s-%d" % (scheme, w)
                p = self.page("main", w, MAIN_H, scheme)
                p.wait_for_function("document.getElementById('foot').textContent.indexOf('ポート') >= 0")
                # 電話なし＝帯 BAD（押すと電話を追加）
                p.wait_for_function("document.getElementById('bandPill').textContent === '電話なし'")
                self.assertEqual(self.band(p)[0], "bad")
                self.assertEqual(p.get_attribute("#band", "role"), "button")
                self.assertTrue(p.is_visible("#empty"))
                self.shot(p, tag + "-nophone")
                self.clean(p, tag + " nophone")
                # 電話 2 台＝帯 CALM「待ち受け中」＋「電話 2 台と接続中」
                self.srv.devices.add("TEL-A")
                self.srv.devices.add("ほかの人の TEL-B")
                self.push_devices()
                p.wait_for_selector("#list li")
                p.wait_for_function("document.getElementById('bandPill').textContent === '待ち受け中'")
                self.assertEqual(self.band(p), ["calm", "待ち受け中", "電話 2 台と接続中", "状態: 待ち受け中、電話 2 台と接続中"])
                self.assertEqual(p.get_attribute("#band", "role"), "status")
                self.assertFalse(p.is_visible("#bandGo"))
                self.assertIn("バージョン " + cb.VERSION, p.inner_text("#foot"))
                self.shot(p, tag + "-phones")
                self.clean(p, tag + " phones")
                # 電話を追加（QR と残り時間）
                p.click("#add")
                p.wait_for_selector("#pair:not([hidden]) svg")
                self.shot(p, tag + "-pair")
                self.clean(p, tag + " pair")
                p.click("#pairStop")
                # 削除（2回押し・0.4 秒より早い2回目は数えない）
                b = p.locator("#list li .remove").first
                self.assertEqual(b.inner_text(), "削除")
                b.click()
                self.assertEqual(b.inner_text(), "もう一度押すと削除")
                b.click()
                self.assertEqual(self.srv.devices.count(), 2)
                self.shot(p, tag + "-armed")
                self.assertEqual(p.evaluate("(function () { var b = document.querySelector('#list .remove'); return b.scrollWidth <= b.clientWidth + 1; })()"), True)
                p.wait_for_timeout(3200)
                self.assertEqual(b.inner_text(), "削除")
                # 追加した知らせ（下に重ねる札）
                p.click("#add")
                p.wait_for_selector("#pair:not([hidden]) svg")
                code = self.srv.pair["code"]
                ph = Phone(self.srv.port, self.srv.fp)
                ph.send({"t": "pair", "v": 1, "code": code, "name": "試しの電話"})
                self.assertEqual(ph.json()["t"], "paired")
                ph.close()
                p.wait_for_selector(".kit-note.on")
                p.wait_for_timeout(300)
                self.assertIn("追加しました", p.inner_text(".kit-note"))
                self.shot(p, tag + "-paired")
                p.wait_for_function("!document.querySelector('.kit-note.on')", timeout=5000)
                p.wait_for_timeout(300)
                dev = [d for d in self.srv.devices.public() if d["name"] == "試しの電話"][0]["id"]
                self.srv.devices.remove(dev)
                self.push_devices()
                p.wait_for_function("document.querySelectorAll('#list li').length === 2")
                # 履歴あり（Android と同じ行: 丸バッジ・名前と時刻・結果と回線）
                self.put_history()
                p.wait_for_selector("#hist li")
                self.assertEqual(p.locator("#hist li").count(), 6)
                self.assertEqual(p.locator("#hist li .badge").first.inner_text(), "×")
                self.assertEqual(p.locator("#hist li .res.missed").first.inner_text(), "出られなかった")
                self.assertIn("この PC で出た・1分17秒", p.inner_text("#hist"))
                self.shot(p, tag + "-history")
                self.clean(p, tag + " history")
                self.assertEqual(self.errors, [])

    def test_main_band_levels(self):
        """帯の強さ: 確認中（MUTED）・待ち受け中（CALM）・電話なし（BAD）・ネットワーク外（WARN）・着信（RING）・通話中（TALK）・切断（BAD）。"""
        p = self.page("main", 560, MAIN_H, init="window.WebSocket = function () { this.readyState = 0; this.send = function () {}; };")
        self.assertEqual(self.band(p)[:3], ["muted", "接続を確認中", ""])   # 受け手から何も来ていない間
        self.clean(p, "確認中")
        self.shot(p, "main-light-560-checking")
        p.close()
        self.srv.devices.add("TEL-A")
        p = self.page("main", 560, MAIN_H)
        p.wait_for_function("document.getElementById('bandPill').textContent === '待ち受け中'")
        self.assertEqual(self.band(p)[:3], ["calm", "待ち受け中", "電話 1 台と接続中"])
        # ネットワーク外（トレイが調べた結果）
        self.srv.net_ok = False
        self.srv.push_status()
        p.wait_for_function("document.getElementById('bandPill').textContent === 'ネットワーク外'")
        self.assertEqual(self.band(p)[:3], ["warn", "ネットワーク外", "電話から届きません"])
        self.assertIn("電話から届きません", p.get_attribute("#band", "title"))
        self.clean(p, "ネットワーク外")
        self.shot(p, "main-light-560-offline")
        self.srv.net_ok = True
        self.srv.push_status()
        p.wait_for_function("document.getElementById('bandPill').textContent === '待ち受け中'")
        # 着信 → 通話中
        ph = self.hello()
        ph.send({"t": "ring", "call": "b1", "name": "山田 工務店"})
        p.wait_for_function("document.getElementById('bandPill').textContent === '着信中'")
        self.assertEqual(self.band(p)[0], "ring")
        self.clean(p, "着信中")
        self.shot(p, "main-light-560-ringing")
        self.srv.call.st = "active"   # 話している間（本物は小窓の「出る」で替わる）
        self.srv.push(self.srv.state_msg())
        p.wait_for_function("document.getElementById('bandPill').textContent === '通話中'")
        self.assertEqual(self.band(p)[0], "talk")
        self.shot(p, "main-light-560-talking")
        self.srv.call = None
        self.srv.push(self.srv.state_msg())
        p.wait_for_function("document.getElementById('bandPill').textContent === '待ち受け中'")
        ph.close()
        # 線が切れたら BAD「<名前>と切断」（つながり直せば戻る）
        for w in list(self.srv.ws):
            cb.hard_close(w.sock)
        p.wait_for_function("document.getElementById('bandPill').textContent.indexOf('と切断') > 0", timeout=3000)
        self.assertEqual(self.band(p)[0], "bad")
        self.assertEqual(self.band(p)[1], cb.APP + "と切断")
        self.assertEqual(self.band(p)[2], "自動で再接続します")
        self.clean(p, "切断")
        self.shot(p, "main-light-560-disconnected")
        p.wait_for_function("document.getElementById('bandPill').textContent === '待ち受け中'", timeout=5000)
        self.assertEqual(self.errors, [])

    def test_main_band_nophone_press_starts_pairing(self):
        p = self.page("main", 560, MAIN_H)
        p.wait_for_function("document.getElementById('bandPill').textContent === '電話なし'")
        self.assertTrue(p.is_visible("#bandGo"))
        p.click("#band")
        p.wait_for_selector("#pair:not([hidden]) svg")
        self.assertIsNotNone(self.srv.pair)
        self.assertEqual(self.errors, [])

    def test_main_layout_columns_and_history_scroll(self):
        """幅 700 未満は縦に積む（接続先の電話・最近の通話・マイクとスピーカー・バージョン）・700 以上は 2 列（左 260）。
        履歴が 100 件でも頁全体は送らず（履歴の中だけ送る）、［電話を追加］・QR・［やめる］は見えて押せる。"""
        self.srv.devices.add("TEL-A")
        self.put_history(cb.HIST_MAX)
        for scheme in ("light", "dark"):
            for w, cols in ((380, 1), (560, 1), (699, 1), (700, 2), (900, 2)):
                p = self.page("main", w, MAIN_H, scheme)
                p.wait_for_selector("#hist li")
                self.assertEqual(p.locator("#hist li").count(), cb.HIST_MAX)
                b = {k: p.locator(s).bounding_box() for k, s in (("ph", ".phones"), ("hi", ".hist"), ("te", ".test"), ("fo", "#foot"))}
                if cols == 1:   # 縦に積む: 接続先の電話 → 最近の通話 → マイクとスピーカー → バージョン
                    self.assertEqual(b["ph"]["x"], b["hi"]["x"])
                    self.assertLess(b["ph"]["y"], b["hi"]["y"])
                    self.assertLess(b["hi"]["y"], b["te"]["y"])
                    self.assertLess(b["te"]["y"], b["fo"]["y"])
                else:           # 2 列: 左 260（電話・マイク・バージョン）・右が最近の通話
                    self.assertEqual(round(b["ph"]["width"]), 260)
                    self.assertEqual(round(b["te"]["width"]), 260)
                    self.assertGreater(b["hi"]["x"], b["ph"]["x"] + 260)
                    self.assertLess(b["ph"]["y"], b["te"]["y"])
                    self.assertEqual(round(b["hi"]["y"]), round(b["ph"]["y"]))
                    self.assertLessEqual(b["hi"]["y"] + b["hi"]["height"], MAIN_H)   # 右の列は窓の高さに収まる（履歴の中だけ送る）
                    self.assertEqual(p.evaluate("(function () { var e = document.querySelector('.body'); return e.scrollHeight <= e.clientHeight + 1; })()"), True)
                self.assertEqual(p.evaluate("(function () { var e = document.querySelector('#hist'); return e.scrollHeight > e.clientHeight; })()"), True)
                self.assertGreaterEqual(b["hi"]["height"], 160)
                self.assertLessEqual(p.evaluate("document.documentElement.scrollHeight"), MAIN_H)
                if scheme == "light" or w in (380, 900):
                    self.shot(p, "main-%s-%d-history100" % (scheme, w))
                p.click("#add")
                p.wait_for_selector("#pair:not([hidden]) svg")
                for sel in ("#add", "#pair .qr", "#pairStop"):
                    box = p.locator(sel).bounding_box()
                    self.assertTrue(box and box["y"] >= 0 and box["y"] + box["height"] <= MAIN_H and box["x"] + box["width"] <= w, "%s %d" % (sel, w))
                    top = p.evaluate("(s) => { const b = document.querySelector(s).getBoundingClientRect();"
                                     " const e = document.elementFromPoint(b.x + b.width / 2, b.y + b.height / 2);"
                                     " return !!e && (e === document.querySelector(s) || document.querySelector(s).contains(e)); }", sel)
                    self.assertTrue(top, sel + " が履歴に隠れている")
                self.assertEqual({k: v for k, v in p.evaluate(INSPECT).items() if v}, {}, "history100 pair %d" % w)
                self.assertIn("ほかの端末で断った", p.inner_text("#hist"))
                self.assertEqual(self.errors, [])
                p.close()

    def test_main_mic_test(self):
        p = self.page("main", 560, MAIN_H)
        p.click("#mic")
        p.wait_for_function("parseFloat(document.getElementById('level').style.width) > 5", timeout=5000)
        p.click("#beep")
        self.shot(p, "main-light-mic")
        self.clean(p, "mic")
        p.click("#mic")
        self.assertEqual(p.inner_text("#mic"), "マイクとスピーカーを試す")
        self.assertEqual(self.errors, [])

    def test_tray_menu_asks_page(self):
        """トレイのメニュー「電話を追加」「マイクとスピーカーを試す」→ 開いている本体の窓・これから開く窓が動く。名前と印は brand.json から。"""
        self.srv.ask_page("pair")   # 窓が開く前に頼んだ分は、繋がった時に届く
        p = self.page("main", 560, MAIN_H)
        p.wait_for_selector("#pair:not([hidden]) svg")
        self.assertEqual(p.title(), cb.APP)
        self.assertEqual(p.inner_text("h1"), cb.APP)
        self.assertIn("電話の「%s」で読み取ってください" % cb.APP, p.inner_text("#pair .help"))
        self.assertIn("icon.svg?k=", p.get_attribute("link[rel=icon]", "href"))
        code = self.srv.pair["code"]
        self.srv.ask_page("pair")   # もう QR が出ている時は出し直さない（合言葉を替えない）
        p.wait_for_timeout(400)
        self.assertEqual(self.srv.pair["code"], code)
        self.srv.ask_page("mic")
        p.wait_for_function("parseFloat(document.getElementById('level').style.width) > 5", timeout=5000)
        self.assertEqual(p.inner_text("#mic"), "試しを止める")
        self.srv.ask_page("mic")    # 試している最中にもう一度頼んでも止めない
        p.wait_for_timeout(400)
        self.assertEqual(p.inner_text("#mic"), "試しを止める")
        self.shot(p, "main-light-tray-menu")
        self.assertEqual(self.errors, [])

    # ---- 着信の小窓（ring.html・ring.js・app.css）の動き: 0.5.19 の直しを消すと落ちる

    # window.close を控えに替え（本当には閉じない）、window.close を呼ぶ setTimeout の待ち ms と、閉じた時刻を記録する
    RING_PROBE = """
    (function () {
      var st = window.setTimeout;
      window.__closeDelays = [];
      window.__closedAt = 0;
      window.close = function () { window.__closedAt = Date.now(); };
      window.setTimeout = function (fn, ms) {
        if (typeof fn === "function" && String(fn).indexOf("window.close") >= 0) {
          window.__closeDelays.push(ms);
          window.__closeSetAt = Date.now();
        }
        return st.apply(window, arguments);
      };
    })();
    """

    def ring_page_ended(self, why, expect_text):
        """鳴らして小窓を開き、電話から ended（why）を送って終わった所まで進める。"""
        ph = self.hello()
        ph.send({"t": "ring", "call": "c-" + why, "name": "試し 太郎"})
        self.assertTrue(wait_for(lambda: self.srv.call is not None))
        p = self.page("ring", RING_W, RING_H, init=self.RING_PROBE)
        p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
        # 鳴っている間: 回線のピルとボタンの列は見えている
        self.assertTrue(p.is_visible("#apptag"))
        self.assertTrue(p.is_visible("#btns"))
        ph.send({"t": "ended", "call": "c-" + why, "why": why})
        p.wait_for_function("window.cbRing.state() === 'closed'")
        self.assertEqual(p.inner_text("#name"), expect_text)
        return p, ph

    def test_ring_closes_long_notice_after_6s(self):
        """長い案内（f7ring・18 字）は 6 秒・終わった後は上段と釦の列を畳んで文を全文で出す。"""
        p, ph = self.ring_page_ended("f7ring", "ビデオ通話です。回線の電話で出てください")
        self.assertEqual(p.evaluate("window.__closeDelays"), [6000])
        self.assertFalse(p.is_visible("#apptag"))
        self.assertFalse(p.is_visible("#btns"))
        p.wait_for_timeout(5000)
        self.assertEqual(p.evaluate("window.__closedAt"), 0, "6 秒より前に閉じた")
        p.wait_for_function("window.__closedAt > 0", timeout=3000)
        waited = p.evaluate("window.__closedAt - window.__closeSetAt")
        self.assertGreaterEqual(waited, 5900)
        self.assertEqual(self.errors, [])
        ph.close()

    def test_ring_long_notice_wraps_whole_text(self):
        """f7video の長い案内（37 字）は 1 行で切れず（…にならず）折り返して全文を出す。"""
        text = "ビデオ通話です。回線の電話で続けてください（カメラは通話が終わるまで止めています）"
        p, ph = self.ring_page_ended("f7video", text)
        v = p.evaluate("""(function () { var e = document.getElementById("name"), c = getComputedStyle(e);
            return {ws: c.whiteSpace, sw: e.scrollWidth, cw: e.clientWidth, h: e.getBoundingClientRect().height,
                    lh: parseFloat(c.lineHeight)}; })()""")
        self.assertEqual(v["ws"], "normal")
        self.assertLessEqual(v["sw"], v["cw"])
        self.assertGreater(v["h"], v["lh"] * 1.5, "2 行以上に折り返していない")
        self.assertLessEqual(v["h"], RING_H - 44 - 140)   # 帯とボタンの段を除いた真ん中に収まる
        self.assertEqual(p.evaluate("(function () { var e = document.getElementById('name').getBoundingClientRect(); return e.top >= 44 && e.bottom <= %d; })()" % (RING_H - 140)), True)
        self.assertEqual(p.evaluate("window.__closeDelays"), [6000])
        ph.close()

    def test_ring_closes_short_notice_after_2_5s(self):
        """短い終了文（6 字）は 2.5 秒で閉じる（長い案内の 6 秒にならない）。"""
        p, ph = self.ring_page_ended("end", "終わりました")
        self.assertEqual(p.evaluate("window.__closeDelays"), [2500])
        p.wait_for_timeout(2000)
        self.assertEqual(p.evaluate("window.__closedAt"), 0, "2.5 秒より前に閉じた")
        p.wait_for_function("window.__closedAt > 0", timeout=3000)
        waited = p.evaluate("window.__closedAt - window.__closeSetAt")
        self.assertGreaterEqual(waited, 2400)
        self.assertLess(waited, 4000)
        ph.close()

    def test_ring_button_colors(self):
        """［出る］は緑（--good）・鳴っている間の［切る］は赤枠赤文字で地はカード色・通話中の［切る］は赤の塗り（実際に描かれた色）。"""
        ph = self.hello()
        ph.send({"t": "ring", "call": "c-col", "name": "試し 太郎"})
        self.assertTrue(wait_for(lambda: self.srv.call is not None))
        p2 = self.page("ring", RING_W, RING_H)
        p2.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
        probe = """
        (function () {
          var r = document.documentElement, d = document.createElement("i");
          document.body.appendChild(d);
          function res(prop, v) { d.style[prop] = "var(" + v + ")"; return getComputedStyle(d)[prop]; }
          var a = getComputedStyle(document.getElementById("answer")), c = getComputedStyle(document.getElementById("cut"));
          var out = {
            ansBg: a.backgroundColor, ansBorder: a.borderTopColor, good: res("backgroundColor", "--good"),
            cutBg: c.backgroundColor, cutBorder: c.borderTopColor, cutText: c.color,
            card: res("backgroundColor", "--card"), bad: res("color", "--bad-text")
          };
          d.remove();
          return out;
        })()
        """
        v = p2.evaluate(probe)
        self.assertEqual(v["ansBg"], v["good"])
        self.assertEqual(v["ansBorder"], v["good"])
        self.assertEqual(v["cutBorder"], v["bad"])
        self.assertEqual(v["cutText"], v["bad"])
        self.assertEqual(v["cutBg"], v["card"])
        p2.click("#answer")   # 出た後の［切る］は赤の塗り（白い字）・同じ下の段
        self.assertEqual(ph.json(), {"t": "answer"})
        ph.send({"t": "active", "call": "c-col"})
        p2.wait_for_function("window.cbRing.state() === 'active'")
        v2 = p2.evaluate(probe.replace('res("color", "--bad-text")', 'res("backgroundColor", "--bad")'))
        self.assertEqual(v2["cutBg"], v2["bad"])
        self.assertEqual(v2["cutBorder"], v2["bad"])
        ph.close()


if __name__ == "__main__":
    unittest.main()
