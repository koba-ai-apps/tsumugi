"""本物の頁 ↔ 受け手 ↔ にせの電話 の試験（playwright の chromium・入っていなければ Edge＝channel="msedge"）。
にせのマイク（--use-file-for-fake-audio-capture の 440Hz）が電話へ無音でない枠で届く／電話が送った音で頁の再生側が動く、を見る。
写しは CALLBRIDGE_SHOTS（無ければ一時の置き場の shots/）に撮る（小窓と本体の窓・明と暗・幅 380 と 900）。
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
        p = self.page("ring", 380, 168)
        p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
        self.shot(p, "ring-light-ringing")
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
        self.shot(p, "ring-light-active")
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
        self.shot(p, "ring-light-ended")
        self.assertEqual(self.errors, [])
        ph.close()

    def test_ring_shots(self):
        for scheme in ("light", "dark"):
            ph = self.hello()
            ph.send({"t": "ring", "call": "c-" + scheme, "name": "とても長い名前の取引先の担当者さん（会社の代表番号）"})
            self.assertTrue(wait_for(lambda: self.srv.call is not None))
            p = self.page("ring", 380, 168, scheme)
            p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
            box1 = p.locator("#answer").bounding_box()
            self.shot(p, "ring-%s-ringing-long" % scheme)
            p.click("#answer")
            self.assertEqual(ph.json(), {"t": "answer"})
            ph.send({"t": "active", "call": "c-" + scheme})
            p.wait_for_function("window.cbRing.state() === 'active'")
            p.wait_for_timeout(1200)
            self.shot(p, "ring-%s-active" % scheme)
            box2 = p.locator("#cut").bounding_box()
            self.assertLessEqual(box2["x"] + box2["width"], 380)
            self.assertLessEqual(box1["x"] + box1["width"], 380)
            ph.close()
            p.wait_for_function("window.cbRing.state() === 'closed'")
            self.assertEqual(p.inner_text("#name"), "切れました")
            self.shot(p, "ring-%s-lost" % scheme)
            self.srv.call = None

    def test_main_shots(self):
        self.srv.devices.add("TEL-A")
        self.srv.devices.add("ほかの人の TEL-B")
        for scheme in ("light", "dark"):
            for w, h in ((380, 720), (560, 690), (900, 720)):   # 560x690＝本物の窓（560x720）の中身の大きさの目安
                p = self.page("main", w, h, scheme)
                p.wait_for_selector("#list li")
                p.wait_for_function("document.getElementById('foot').textContent.indexOf('待っている口') >= 0")
                self.shot(p, "main-%s-%d" % (scheme, w))
                p.click("#add")
                p.wait_for_selector("#pair:not([hidden]) svg")
                self.shot(p, "main-%s-%d-pair" % (scheme, w))
                # 外す（2回押し・0.4 秒より早い2回目は数えない）
                b = p.locator("#list li .remove").first
                b.click()
                self.assertEqual(b.inner_text(), "もう一度押すと外す")
                b.click()
                self.assertEqual(self.srv.devices.count(), 2)
                self.shot(p, "main-%s-%d-armed" % (scheme, w))
                p.wait_for_timeout(3200)
                self.assertEqual(b.inner_text(), "外す")
                # 足した知らせ（下に重ねる札）
                code = self.srv.pair["code"]
                ph = Phone(self.srv.port, self.srv.fp)
                ph.send({"t": "pair", "v": 1, "code": code, "name": "試しの電話"})
                self.assertEqual(ph.json()["t"], "paired")
                ph.close()
                p.wait_for_selector(".kit-note.on")
                p.wait_for_timeout(300)
                self.shot(p, "main-%s-%d-paired" % (scheme, w))
                # 試しに足した物は外して元へ
                dev = [d for d in self.srv.devices.public() if d["name"] == "試しの電話"][0]["id"]
                self.srv.devices.remove(dev)
                self.assertEqual(self.errors, [])

    def test_main_history_does_not_push_phones(self):
        """履歴が 100 件でも、電話を足している最中でも、［電話を足す］と QR は見えて押せる（頁全体は送らない・履歴の中だけ送る）。"""
        self.srv.devices.add("TEL-A")
        for i in range(cb.HIST_MAX):
            self.srv.history.add("山田さん", "TEL-A", ("me", "missed", "other", "rejected-other")[i % 4], 75)
        for scheme in ("light", "dark"):
            p = self.page("main", 560, 690, scheme)
            p.wait_for_selector("#hist li")
            self.assertEqual(p.locator("#hist li").count(), cb.HIST_MAX)
            self.shot(p, "main-%s-history" % scheme)
            p.click("#add")
            p.wait_for_selector("#pair:not([hidden]) svg")
            self.shot(p, "main-%s-history-pair" % scheme)
            for sel in ("#add", "#pair .qr", "#pairStop"):
                box = p.locator(sel).bounding_box()
                self.assertTrue(box and box["y"] >= 0 and box["y"] + box["height"] <= 690, sel)
                top = p.evaluate("(s) => { const b = document.querySelector(s).getBoundingClientRect();"
                                 " const e = document.elementFromPoint(b.x + b.width / 2, b.y + b.height / 2);"
                                 " return !!e && (e === document.querySelector(s) || document.querySelector(s).contains(e)); }", sel)
                self.assertTrue(top, sel + " が履歴に隠れている")
            self.assertLessEqual(p.evaluate("document.documentElement.scrollHeight"), 690)
            self.assertIn("ほかの端末で断った", p.inner_text("#hist"))
            self.assertEqual(self.errors, [])

    def test_main_mic_test(self):
        p = self.page("main", 560, 720)
        p.click("#mic")
        p.wait_for_function("parseFloat(document.getElementById('level').style.width) > 5", timeout=5000)
        p.click("#beep")
        self.shot(p, "main-light-mic")
        p.click("#mic")
        self.assertEqual(p.inner_text("#mic"), "マイクとスピーカーを試す")
        self.assertEqual(self.errors, [])

    def test_tray_menu_asks_page(self):
        """トレイのメニュー「電話を足す」「マイクとスピーカーを試す」→ 開いている本体の窓・これから開く窓が動く。名前と印は brand.json から。"""
        self.srv.ask_page("pair")   # 窓が開く前に頼んだ分は、繋がった時に届く
        p = self.page("main", 560, 690)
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
        p = self.page("ring", 380, 200, init=self.RING_PROBE)
        p.wait_for_function("window.cbRing && window.cbRing.state() === 'ringing'")
        # 鳴っている間: 上段（.meta）と釦の列は見えている
        self.assertTrue(p.is_visible("#meta"))
        self.assertTrue(p.is_visible("#btns"))
        ph.send({"t": "ended", "call": "c-" + why, "why": why})
        p.wait_for_function("window.cbRing.state() === 'closed'")
        self.assertEqual(p.inner_text("#name"), expect_text)
        return p, ph

    def test_ring_closes_long_notice_after_6s(self):
        """長い案内（f7ring・18 字）は 6 秒・終わった後は上段と釦の列を畳んで文を全文で出す。"""
        p, ph = self.ring_page_ended("f7ring", "ビデオ通話です。回線の電話で出てください")
        self.assertEqual(p.evaluate("window.__closeDelays"), [6000])
        self.assertFalse(p.is_visible("#meta"))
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
        self.assertLessEqual(v["h"], 200 - 20)   # 窓（高さ 200）の中に収まる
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
        """［出る］は緑（--good）・［切る］は赤枠赤文字で地はカード色（実際に描かれた色）。"""
        ph = self.hello()
        ph.send({"t": "ring", "call": "c-col", "name": "試し 太郎"})
        self.assertTrue(wait_for(lambda: self.srv.call is not None))
        p2 = self.page("ring", 380, 200)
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
        ph.close()


if __name__ == "__main__":
    unittest.main()
