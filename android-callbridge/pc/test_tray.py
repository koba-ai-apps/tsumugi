"""tray.py（通知領域の印）と brand.py（名前と印の出どころ）の試験。Windows の口（Shell）はにせ物に差し替える＝どの OS でも回る。
回し方: <python.exe> -m unittest test_tray（pc/ で）。CALLBRIDGE_SHOTS があれば、印の絵（様子ごと・16/24/32）を PNG でそこに書く。"""
import json
import os
import shutil
import struct
import sys
import tempfile
import types
import unittest
import zlib

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import brand  # noqa: E402
import tray  # noqa: E402

TMP_ROOT = os.environ.get("CALLBRIDGE_TEST_TMP") or tempfile.gettempdir()
APP = "子機"


class FakeShell:
    """Windows の口のにせ物。呼ばれた事を覚え、menu は用意した答えを順に返す。"""

    def __init__(self, add_ok=True, answers=()):
        self.calls = []
        self.add_ok = add_ok
        self.answers = list(answers)
        self.menus = []
        self.clock = None
        self.menu_takes = 0.0
        self.promote = False
        self.promotes = []

    def theme(self):
        return "dark"

    def add(self, icon, tip):
        self.calls.append(("add", icon, tip))
        return self.add_ok

    def modify(self, icon, tip):
        self.calls.append(("modify", icon, tip))
        return True

    def remove(self):
        self.calls.append(("remove",))

    def quit(self):
        self.calls.append(("quit",))

    def balloon(self, title, text):
        self.calls.append(("balloon", title, text))

    def keep_visible(self, tip_head):
        self.promotes.append(("keep_visible", tip_head))   # 印の出し入れ（calls）とは分けて覚える
        return self.promote

    def menu(self, items, timeout_ms=0):
        self.menus.append((items, timeout_ms))
        if self.clock is not None:
            self.clock.t += self.menu_takes
        return self.answers.pop(0) if self.answers else 0

    def of(self, kind):
        return [c for c in self.calls + self.promotes if c[0] == kind]


class Clock:
    def __init__(self):
        self.t = 100.0

    def __call__(self):
        return self.t


class FakeWindows:
    def __init__(self):
        self.calls = []

    def main(self, do=None):
        self.calls.append(("main", do))


class FakeServer:
    def __init__(self, home, phones=1):
        self.home = home
        self.call = None
        self.stopping = False
        self.seen = None
        self.windows = FakeWindows()
        self.devices = types.SimpleNamespace(count=lambda: self.phones)
        self.phones = phones
        self.net = ["172.16.100.4"]
        self.main_open = False
        self.stops = 0
        self.net_ok = True      # 窓の帯も見る「電話から届く網にいるか」（Tray.check_net が入れる）
        self.status_pushes = 0

    def push_status(self):
        self.status_pushes += 1

    def hosts(self):
        return self.net

    def has_ws(self, kind):
        return self.main_open if kind == "main" else False

    def stop(self):
        self.stops += 1
        self.stopping = True


def call(st, name="山田"):
    return types.SimpleNamespace(st=st, name=name)


class ViewTest(unittest.TestCase):
    """様子 → 印の種類と一言。"""

    def v(self, **kw):
        s = {"call": None, "name": "", "phones": 1, "net": True, "seen": None}
        s.update(kw)
        return tray.view(s, APP)

    def test_idle(self):
        self.assertEqual(self.v(), ("idle", "子機・待ち受け中・電話1台"))
        self.assertEqual(self.v(phones=3)[1], "子機・待ち受け中・電話3台")

    def test_seen_in_tip(self):
        t = 1795305600 + 2 * 60   # どの地域の時計でも HH:MM の形で出る
        self.assertEqual(self.v(seen=t)[1], "子機・待ち受け中・電話1台・%s に電話から届いた" % tray.hhmm(t))
        self.assertRegex(tray.hhmm(t), r"^\d\d:\d\d$")

    def test_no_phone_and_offline(self):
        self.assertEqual(self.v(phones=0), ("nophone", "子機・電話をまだ追加していません"))
        k, tip = self.v(net=False)
        self.assertEqual(k, "offline")
        self.assertIn("電話から届きません", tip)
        self.assertEqual(self.v(phones=0, net=False)[0], "nophone")   # 電話が無い方を先に言う

    def test_call_states(self):
        self.assertEqual(self.v(call="ringing", name="山田"), ("ringing", "子機・着信 山田"))
        for st in ("answering", "active", "hanging"):
            self.assertEqual(self.v(call=st, name="山田"), ("active", "子機・通話中 山田"))
        self.assertEqual(self.v(call="rejecting", name="山田")[0], "idle")   # 断った後は待ち受けの印
        self.assertEqual(self.v(call="ringing", phones=0, net=False)[0], "ringing")   # 着信が一番先

    def test_tip_fits_windows_limit(self):
        for kw in ({}, {"phones": 0}, {"net": False}, {"call": "ringing", "name": "あ" * 40}, {"seen": 0, "phones": 99}):
            self.assertLessEqual(len(tray.view(dict({"call": None, "name": "", "phones": 1, "net": True}, **kw), "も" * 20)[1]), 127)

    def test_icon_of(self):
        self.assertEqual([tray.icon_of("ringing", b) for b in (False, True)], ["idle", "talk"])   # 着信は朱と緑が入れ替わる
        self.assertEqual(tray.icon_of("active", False), "talk")
        for k in ("idle", "nophone", "offline"):
            self.assertEqual(tray.icon_of(k, True), k)
        for kind in ("ringing", "active", "idle", "nophone", "offline"):
            for b in (False, True):
                self.assertIn(tray.icon_of(kind, b), brand.STATES)

    def test_menu_words(self):
        self.assertEqual([it and it[1] for it in tray.menu_items()],
                         ["開く", "電話を追加", "マイクとスピーカーを試す", None, "終わる"])
        self.assertEqual(tray.menu_items(armed=True)[-1][1], "もう一度押すと終わる")
        self.assertEqual([it[0] for it in tray.menu_items() if it and it[2]], [tray.ID_OPEN])   # 太字は「開く」だけ


class TrayBase(unittest.TestCase):
    def setUp(self):
        self.home = tempfile.mkdtemp(prefix="cbtray-", dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, self.home, True)
        self.srv = FakeServer(self.home)
        self.shell = FakeShell()
        self.clock = Clock()
        self.shell.clock = self.clock
        self.logs = []
        self.tray = tray.Tray(self.srv, self.shell, APP, self.logs.append, clock=self.clock, net_thread=False)


class TrayIconTest(TrayBase):
    def test_start_adds_once_and_changes_only_when_needed(self):
        self.tray.start()
        self.assertEqual(self.shell.calls, [("add", "idle", "子機・待ち受け中・電話1台")])
        for _ in range(4):
            self.tray.tick()
        self.assertEqual(self.shell.of("modify"), [])   # 変わらなければ触らない
        self.srv.phones = 0
        self.tray.tick()
        self.assertEqual(self.shell.of("modify"), [("modify", "nophone", "子機・電話をまだ追加していません")])

    def test_ringing_blinks_then_talk_then_idle(self):
        self.tray.start()
        self.srv.call = call("ringing")
        for _ in range(4):
            self.tray.tick()
        self.assertEqual([c[1] for c in self.shell.of("modify")], ["talk", "idle", "talk", "idle"])
        self.assertTrue(all(c[2] == "子機・着信 山田" for c in self.shell.of("modify")))
        self.srv.call = call("active")
        n = len(self.shell.calls)
        for _ in range(3):
            self.tray.tick()
        self.assertEqual(self.shell.calls[n:], [("modify", "talk", "子機・通話中 山田")])   # 通話中は緑のまま
        self.srv.call = None
        self.tray.tick()
        self.assertEqual(self.shell.calls[-1], ("modify", "idle", "子機・待ち受け中・電話1台"))

    def test_offline_follows_net_check(self):
        self.srv.net = []
        self.tray.start()
        self.assertEqual(self.shell.calls[0][1], "offline")
        self.srv.net = ["100.64.0.51"]
        self.tray.check_net()
        self.tray.tick()
        self.assertEqual(self.shell.calls[-1][1], "idle")
        self.srv.hosts = lambda: 1 / 0   # 調べられない時は「届く」のまま
        self.tray.check_net()
        self.assertTrue(self.tray.net)

    def test_net_check_feeds_page_band(self):
        """網の判定は受け手にも渡り（窓の帯が同じ判定を見る）、調べるたびに窓へ status を送らせる。"""
        self.srv.net = []
        self.tray.check_net()
        self.assertFalse(self.srv.net_ok)
        self.assertEqual(self.srv.status_pushes, 1)
        self.srv.net = ["100.64.0.51"]
        self.tray.check_net()
        self.assertTrue(self.srv.net_ok)
        self.assertEqual(self.srv.status_pushes, 2)
        self.srv.push_status = lambda: 1 / 0   # 窓へ送れなくても印の判定は続く
        self.tray.check_net()
        self.assertTrue(self.tray.net)
        self.assertTrue(any("窓へ状態を送れませんでした" in l for l in self.logs))

    def test_add_retried_until_taskbar_is_ready(self):
        self.shell.add_ok = False
        self.tray.start()
        self.tray.tick()
        self.assertEqual(len(self.shell.of("add")), 2)
        self.assertEqual(self.shell.of("keep_visible"), [])   # 印が出る前は探さない
        self.shell.add_ok = True
        self.tray.tick()
        self.tray.tick()
        self.assertEqual(len(self.shell.of("add")), 3)

    def test_taskbar_recreated_adds_again(self):
        self.tray.start()
        self.tray.on_taskbar()
        self.assertEqual([c[0] for c in self.shell.calls], ["add", "add"])

    def test_keep_visible_tried_until_found(self):
        self.tray.start()
        self.tray.tick()
        self.tray.tick()
        self.assertEqual(self.shell.of("keep_visible"), [("keep_visible", APP)] * 2)
        self.shell.promote = True
        self.tray.tick()
        self.tray.tick()
        self.assertEqual(len(self.shell.of("keep_visible")), 3)   # 見つかったら探すのをやめる
        t2 = tray.Tray(self.srv, FakeShell(), APP, net_thread=False)
        t2.start()
        for _ in range(tray.Tray.PROMOTE_TICKS + 10):
            t2.tick()
        self.assertEqual(len(t2.shell.of("keep_visible")), tray.Tray.PROMOTE_TICKS)   # 30 秒でやめる

    def test_server_stopped_elsewhere_closes_tray(self):
        self.tray.start()
        self.srv.stopping = True
        self.tray.tick()
        self.tray.tick()
        self.assertEqual([c[0] for c in self.shell.calls], ["add", "remove", "quit"])
        self.assertEqual(self.srv.stops, 0)


class TrayActionTest(TrayBase):
    def test_left_click_opens_window(self):
        self.tray.on_select()
        self.assertEqual(self.srv.windows.calls, [("main", None)])

    def test_menu_actions(self):
        for answer, want in ((tray.ID_OPEN, ("main", None)), (tray.ID_PAIR, ("main", "pair")), (tray.ID_MIC, ("main", "mic"))):
            self.srv.windows.calls.clear()
            self.shell.answers = [answer]
            self.tray.on_context()
            self.assertEqual(self.srv.windows.calls, [want])
        self.srv.windows.calls.clear()
        self.shell.answers = [0]   # 何も選ばずに閉じた
        self.tray.on_context()
        self.assertEqual(self.srv.windows.calls, [])
        self.assertEqual(self.srv.stops, 0)

    def test_quit_needs_second_press(self):
        self.shell.menu_takes = 1.0
        self.shell.answers = [tray.ID_QUIT, tray.ID_QUIT]
        self.tray.on_context()
        self.assertEqual(self.srv.stops, 1)   # 開いている窓は、止まる受け手が自分で閉じる
        self.assertEqual(self.srv.windows.calls, [])
        self.assertEqual([c[0] for c in self.shell.calls], ["remove", "quit"])
        first, second = self.shell.menus
        self.assertEqual((first[0][-1][1], first[1]), ("終わる", 0))
        self.assertEqual(second[0][-1][1], "もう一度押すと終わる")
        self.assertTrue(0 < second[1] <= tray.TWO_PRESS_MS)   # 3 秒で引っ込む

    def test_quit_first_press_alone_does_nothing(self):
        self.shell.menu_takes = 1.0
        self.shell.answers = [tray.ID_QUIT, 0]   # 2回目を押さずに引っ込んだ
        self.tray.on_context()
        self.assertEqual(self.srv.stops, 0)
        self.assertEqual(self.shell.calls, [])

    def test_quit_too_fast_second_press_not_counted(self):
        self.shell.menu_takes = 0.15   # 0.4 秒より早い2回目（ダブルクリック）
        self.shell.answers = [tray.ID_QUIT, tray.ID_QUIT, 0]
        self.tray.on_context()
        self.assertEqual(self.srv.stops, 0)
        self.assertEqual(len(self.shell.menus), 3)   # 構えたメニューを出し直した
        self.shell.menus.clear()
        self.shell.answers = [tray.ID_QUIT] * 6
        self.tray.on_context()   # 0.15 秒おきに押し続ければ、0.4 秒を過ぎた所（3回目・0.45 秒）で終わる
        self.assertEqual(self.srv.stops, 1)
        self.assertEqual(len(self.shell.menus), 4)

    def test_quit_armed_menu_expires(self):
        self.shell.menu_takes = 5.0   # 最初のメニューに 5 秒いても、構えは「終わる」を押してから 3 秒
        self.shell.answers = [tray.ID_QUIT, 0]
        self.tray.on_context()
        self.assertEqual(self.shell.menus[1][1], tray.TWO_PRESS_MS)
        self.assertEqual(self.srv.stops, 0)

    def test_other_item_in_armed_menu_works(self):
        self.shell.menu_takes = 1.0
        self.shell.answers = [tray.ID_QUIT, tray.ID_OPEN]
        self.tray.on_context()
        self.assertEqual(self.srv.stops, 0)
        self.assertEqual(self.srv.windows.calls, [("main", None)])

    def test_quit_survives_failures(self):
        self.srv.stop = lambda: 1 / 0
        self.tray.quit()
        self.assertEqual([c[0] for c in self.shell.calls], ["remove", "quit"])   # 受け手を止め損ねても印は消して輪を抜ける
        self.assertTrue(any("失敗" in s for s in self.logs))
        self.tray.close()   # 2回呼んでも1回だけ
        self.assertEqual(len(self.shell.of("remove")), 1)

    def test_hint_once_when_window_first_closed(self):
        self.tray.start()
        self.tray.tick()
        self.assertEqual(self.shell.of("balloon"), [])
        self.srv.main_open = True
        self.tray.tick()
        self.srv.main_open = False
        self.tray.tick()
        b = self.shell.of("balloon")
        self.assertEqual(len(b), 1)
        self.assertIn("子機 はここで待っています", b[0][1])
        self.srv.main_open = True
        self.tray.tick()
        self.srv.main_open = False
        self.tray.tick()
        self.assertEqual(len(self.shell.of("balloon")), 1)   # 2回目からは出さない（置き場の印で覚える）
        t2 = tray.Tray(self.srv, FakeShell(), APP, net_thread=False)   # 起こし直しても出さない
        self.srv.main_open = True
        t2.tick()
        self.srv.main_open = False
        t2.tick()
        self.assertEqual(t2.shell.of("balloon"), [])


class ShellShapeTest(unittest.TestCase):
    def test_fake_matches_real_shell(self):
        """にせ物と本物の口の形（名前と引数）が同じ＝本物の口を変えたのに、にせ物の試験だけ通る、を防ぐ。"""
        import inspect
        for name in ("theme", "add", "modify", "remove", "quit", "balloon", "keep_visible", "menu"):
            real = inspect.signature(getattr(tray.Shell, name))
            fake = inspect.signature(getattr(FakeShell, name))
            self.assertEqual([(p.name, p.default) for p in real.parameters.values()],
                             [(p.name, p.default) for p in fake.parameters.values()], name)
        for name in ("tick", "on_select", "on_context", "on_taskbar", "start"):   # Shell が呼ぶ Tray の口
            self.assertTrue(callable(getattr(tray.Tray, name)), name)

    def test_wndproc_routes_messages(self):
        """窓の手続き: 印の知らせ → 左クリック・右クリック、刻み、閉じろは無視、Ctrl+C は印を付けて輪を抜ける。Windows の API は呼ばない。"""
        calls = []
        sh = tray.Shell.__new__(tray.Shell)
        sh.log = calls.append
        sh.interrupted = False
        sh.wm_taskbar = 0xC123
        sh.u = types.SimpleNamespace(EndMenu=lambda: calls.append("endmenu"), PostQuitMessage=lambda n: calls.append("postquit"),
                                     DefWindowProcW=lambda *a: calls.append("default") or 7)
        sh.handler = types.SimpleNamespace(on_select=lambda: calls.append("select"), on_context=lambda: calls.append("context"),
                                           tick=lambda: calls.append("tick"), on_taskbar=lambda: calls.append("taskbar"))
        for lp in (tray.NIN_SELECT, tray.NIN_KEYSELECT, tray.WM_CONTEXTMENU, 0x0200, (1 << 16) | tray.NIN_SELECT):
            self.assertEqual(sh._wndproc(1, tray.WM_TRAY, 0, lp), 0)
        self.assertEqual(calls, ["select", "select", "context", "select"])   # マウスが動いただけ（0x200）では何もしない
        calls.clear()
        sh._wndproc(1, tray.WM_TIMER, tray.TIMER_TICK, 0)
        sh._wndproc(1, tray.WM_TIMER, tray.TIMER_MENU, 0)
        sh._wndproc(1, sh.wm_taskbar, 0, 0)
        self.assertEqual(sh._wndproc(1, tray.WM_CLOSE, 0, 0), 0)
        self.assertEqual(calls, ["tick", "endmenu", "taskbar"])   # 閉じろ（WM_CLOSE）では印を消さない
        self.assertEqual(sh._wndproc(1, 0x0084, 0, 0), 7)         # ほかは Windows の既定へ
        calls.clear()
        sh.handler.tick = lambda: 1 / 0
        self.assertEqual(sh._wndproc(1, tray.WM_TIMER, tray.TIMER_TICK, 0), 0)   # 例外は外へ出さず記録に1行
        self.assertTrue(any("ZeroDivisionError" in str(c) for c in calls))

        def ctrl_c():
            raise KeyboardInterrupt
        sh.handler.tick = ctrl_c
        calls.clear()
        self.assertEqual(sh._wndproc(1, tray.WM_TIMER, tray.TIMER_TICK, 0), 0)
        self.assertEqual((sh.interrupted, calls), (True, ["postquit"]))


class GuardTest(unittest.TestCase):
    def test_exits_only_after_server_stopped(self):
        """受け手が止まったのに印の糸が抜けられない時の控え: 止まるまでは何もせず、止まって少し待ってから印を消して終える。"""
        srv = types.SimpleNamespace(stopping=False)
        shell, events = FakeShell(), []

        def sleep(sec):
            events.append(("sleep", sec))
            if len(events) == 3:
                srv.stopping = True
        tray.guard(srv, shell, lambda s: events.append(("log", s)), wait=5.0, exit_=lambda n: events.append(("exit", n)), sleep=sleep)
        self.assertEqual([e[0] for e in events], ["sleep"] * 3 + ["sleep", "log", "exit"])
        self.assertEqual(events[3], ("sleep", 5.0))
        self.assertEqual(shell.calls, [("remove",)])
        shell.remove = lambda: 1 / 0   # 印を消せなくても終える
        srv2, done = types.SimpleNamespace(stopping=True), []
        tray.guard(srv2, shell, lambda s: None, wait=0, exit_=done.append, sleep=lambda s: None)
        self.assertEqual(done, [0])


class FakeReg:
    """winreg のにせ物（通知領域の印ごとの設定）。"""
    HKEY_CURRENT_USER, KEY_READ, KEY_SET_VALUE, REG_DWORD = 1, 1, 2, 4

    def __init__(self, keys):
        self.keys = keys

    class _K:
        def __init__(self, v):
            self.v = v

        def __enter__(self):
            return self

        def __exit__(self, *a):
            return False

    def OpenKey(self, root, name, *a):
        if root == self.HKEY_CURRENT_USER:
            return self._K(self.keys)
        if name not in root.v:
            raise OSError(name)
        return self._K(root.v[name])

    def EnumKey(self, k, i):
        names = list(k.v)
        if i >= len(names):
            raise OSError("no more")
        return names[i]

    def QueryValueEx(self, k, name):
        if name not in k.v:
            raise OSError(name)
        return (k.v[name], 1)

    def SetValueEx(self, k, name, _, kind, value):
        k.v[name] = value


class PromoteTest(unittest.TestCase):
    EXE = "C:/Users/u/AppData/Local/Python/pythoncore-3.14-64/pythonw.exe"
    PATH = r"{F1B32785-6FBA-4FCF-9D55-7B8E7F157091}\Python\pythoncore-3.14-64\pythonw.exe"

    def test_sets_only_own_undecided_icon(self):
        keys = {"1": {"ExecutablePath": self.PATH, "InitialTooltip": "子機・待ち受け中・電話1台"},
                "2": {"ExecutablePath": self.PATH, "InitialTooltip": "手元の受け口"},   # 同じ pythonw の別の印
                "3": {"ExecutablePath": r"{X}\Tailscale\tailscale-ipn.exe"},            # 一言の無い印
                "4": {"ExecutablePath": r"{X}\Other\pythonw.exe", "InitialTooltip": "子機"}}
        self.assertTrue(tray.promote(self.EXE, "子機", FakeReg(keys)))
        self.assertEqual(keys["1"].get("IsPromoted"), 1)
        for k in "234":
            self.assertNotIn("IsPromoted", keys[k])

    def test_user_choice_is_kept(self):
        keys = {"1": {"ExecutablePath": self.PATH, "InitialTooltip": "子機", "IsPromoted": 0}}
        self.assertTrue(tray.promote(self.EXE, "子機", FakeReg(keys)))
        self.assertEqual(keys["1"]["IsPromoted"], 0)   # 利用者が「しまう」にした後は触らない

    def test_not_found(self):
        self.assertFalse(tray.promote(self.EXE, "子機", FakeReg({"9": {"ExecutablePath": "x"}})))


# ---- 名前と印（brand.py）

def px(bgra, size, x, y):
    i = (y * size + x) * 4
    return bgra[i + 2], bgra[i + 1], bgra[i], bgra[i + 3]   # r, g, b, a


def read_png(data):
    assert data[:8] == b"\x89PNG\r\n\x1a\n"
    w, h = struct.unpack(">II", data[16:24])
    i, idat = 8, b""
    while i < len(data):
        n, kind = struct.unpack(">I", data[i:i + 4])[0], data[i + 4:i + 8]
        body = data[i + 8:i + 8 + n]
        assert struct.unpack(">I", data[i + 8 + n:i + 12 + n])[0] == zlib.crc32(kind + body) & 0xFFFFFFFF
        if kind == b"IDAT":
            idat += body
        i += 12 + n
    return w, h, zlib.decompress(idat)


class BrandTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.b = brand.load()
        cls.lt, cls.dk = brand.load_tokens(False), brand.load_tokens(True)

    def test_brand_json(self):
        self.assertTrue(self.b["name"])
        self.assertIsInstance(self.b["old_names"], list)
        self.assertNotIn(self.b["name"], self.b["old_names"])

    def test_tokens_come_from_ud_css(self):
        with open(brand.UD_CSS, encoding="utf-8") as f:
            css = f.read()
        self.assertIn("--accent:%s" % brand.hexc(self.lt["accent"]), css)
        self.assertIn("--accent:%s" % brand.hexc(self.dk["accent"]), css)
        self.assertNotEqual(self.lt["bg"], self.dk["bg"])
        with self.assertRaises(ValueError):
            brand.tokens(":root{--bg:#ffffff;}", False)

    def test_bad_brand_refused(self):
        d = tempfile.mkdtemp(prefix="cbbrand-", dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, d, True)
        p = os.path.join(d, "brand.json")
        good = {"k": "disc", "c": [24, 24], "r": 20, "col": "main"}
        for bad in ({"name": "", "glyph": [good]}, {"name": "a'b", "glyph": [good]}, {"name": "a/b", "glyph": [good]},
                    {"name": "a’b", "glyph": [good]}, {"name": "a‘b", "glyph": [good]}, {"name": " a", "glyph": [good]},
                    {"name": "a.", "glyph": [good]}, {"name": "x" * 21, "glyph": [good]}, {"name": 5, "glyph": [good]},
                    {"name": "子機", "glyph": []}, {"name": "子機", "glyph": [{"k": "star", "col": "main"}]},
                    {"name": "子機", "glyph": [{"k": "disc", "c": [1, 2], "r": 3, "col": "red"}]},
                    {"name": "子機", "glyph": [{"k": "line", "p": [1, 2, 3], "w": 1, "col": "on"}]},
                    {"name": "子機", "glyph": [{"k": "disc", "c": [1, 2], "r": "7", "col": "main"}]},     # 字の数は通さない
                    {"name": "子機", "glyph": [{"k": "disc", "c": ["1", 2], "r": 7, "col": "main"}]},
                    {"name": "子機", "glyph": [{"k": "rrect", "b": [1, 2, 3, 4], "rot": "9", "col": "main"}]},
                    {"name": "子機", "glyph": [{"k": "disc", "c": [1, 2], "r": True, "col": "main"}]},
                    {"name": "子機", "glyph": ["disc"]},
                    {"name": "子機", "glyph": [good], "old_names": "電話つなぎ"},                           # 並びでない
                    {"name": "子機", "glyph": [good], "old_names": ["..\\..\\x"]},                          # 外の道に届く名前
                    {"name": "子機", "glyph": [good], "old_names": [3]},
                    {"name": "子機", "glyph": [good], "yomi": 3},
                    [good], "x", None):
            with open(p, "w", encoding="utf-8") as f:
                json.dump(bad, f)
            with self.assertRaises(ValueError, msg=bad):
                brand.load(p)
        with open(p, "w", encoding="utf-8") as f:
            json.dump({"name": "Tsumugi", "yomi": "バトン", "old_names": ["電話つなぎ"], "glyph": [good]}, f)
        self.assertEqual(brand.load(p)["old_names"], ["電話つなぎ"])
        with open(p, "w", encoding="utf-8") as f:   # name_en（英語の電話に出す名前）は名前と同じ決まり
            json.dump({"name": "子機", "name_en": "Ko", "glyph": [good]}, f)
        self.assertEqual(brand.load(p)["name_en"], "Ko")
        with open(p, "w", encoding="utf-8") as f:
            json.dump({"name": "子機", "name_en": "a/b", "glyph": [good]}, f)
        with self.assertRaises(ValueError):
            brand.load(p)

    def test_states_look_different(self):
        tr = brand.tray_marks(self.b["glyph"])
        for tk in (self.lt, self.dk):
            imgs = {st: brand.render(brand.layers(tr, st, tk), 16) for st in brand.STATES}
            self.assertEqual(len(set(imgs.values())), len(brand.STATES))
            for img in imgs.values():
                self.assertEqual(len(img), 16 * 16 * 4)
                self.assertGreater(sum(1 for i in range(3, len(img), 4) if img[i] > 200), 30)   # 潰れて消えていない
        with self.assertRaises(ValueError):
            brand.layers(tr, "ring", self.lt)

    def test_state_colors(self):
        full = [{"k": "rrect", "b": [0, 0, 48, 48], "col": "main"}]
        for st, role in (("idle", "accent"), ("talk", "good"), ("nophone", "muted"), ("offline", "muted")):
            img = brand.render(brand.layers(full, st, self.dk), 16)
            self.assertEqual(px(img, 16, 2, 2), self.dk[role] + (255,), st)
        img = brand.render(brand.layers(full, "nophone", self.dk), 48)
        self.assertEqual(px(img, 48, 30, 30)[:3], self.dk["accent"])       # 右下の朱の丸
        self.assertEqual(px(img, 48, 36, 36)[:3], self.dk["on-accent"])    # その中の「＋」
        img = brand.render(brand.layers(full, "offline", self.dk), 48)
        self.assertEqual(px(img, 48, 24, 24)[:3], self.dk["muted"])        # 本体は灰のまま（斜めの線は無い）
        self.assertEqual(px(img, 48, 30, 36)[:3], self.dk["bad"])          # 右下の赤い丸（「＋」と同じ置き場）
        self.assertEqual(px(img, 48, 36, 36)[:3], self.dk["on-accent"])    # その中の「×」の交点
        self.assertEqual(px(img, 48, 33, 33)[:3], self.dk["on-accent"])    # 「×」の斜めの線
        for tk in (self.lt, self.dk):   # 明るい・暗いタスクバーのどちらでも、赤い丸は同じ置き場・「＋」の朱とは別の色
            img = brand.render(brand.layers(full, "offline", tk), 48)
            self.assertEqual(px(img, 48, 30, 36)[:3], tk["bad"])
            self.assertNotEqual(tk["bad"], tk["accent"])

    def test_shapes(self):
        f = brand.shape({"k": "arc", "c": [24, 24], "r": 10, "w": 4, "a": [0, 90]})
        self.assertTrue(f(24 + 7.07, 24 + 7.07) and f(34, 24) and f(24, 34))
        self.assertFalse(f(24 - 7.07, 24 - 7.07) or f(24, 24) or f(14, 24))
        f = brand.shape({"k": "arc", "c": [24, 24], "r": 10, "w": 4, "a": [170, 190]})   # 180 度をまたぐ
        self.assertTrue(f(14, 24))
        f = brand.shape({"k": "rrect", "b": [10, 20, 28, 8], "r": 2, "rot": 90})
        self.assertTrue(f(24, 12) and f(24, 36))
        self.assertFalse(f(12, 24) or f(36, 24))
        f = brand.shape({"k": "rrect", "b": [10, 10, 20, 20], "r": 8})
        self.assertFalse(f(10.5, 10.5))   # 角は丸い
        self.assertTrue(f(13, 13) and f(10.5, 20))
        f = brand.shape({"k": "poly", "pts": [0, 0, 10, 0, 0, 10]})
        self.assertTrue(f(2, 2))
        self.assertFalse(f(8, 8))
        f = brand.shape({"k": "line", "p": [10, 10, 20, 10], "w": 4})
        self.assertTrue(f(8.5, 10) and f(15, 11.9))
        self.assertFalse(f(15, 12.5))

    def test_home_icon_is_disc_with_swapped_small_glyph(self):
        hm = brand.home_marks(self.b["glyph"])
        self.assertEqual(hm[0], {"k": "disc", "c": [24, 24], "r": 22, "col": "main"})
        self.assertEqual([m["col"] for m in hm[1:]], ["on" if m["col"] == "main" else "main" for m in self.b["glyph"]])
        img = brand.render(brand.layers(hm, "idle", self.lt), 48)
        self.assertEqual(px(img, 48, 0, 0)[3], 0)              # 角は透ける
        self.assertEqual(px(img, 48, 24, 3)[:3], self.lt["accent"])
        m = brand.scaled({"k": "line", "p": [0, 24, 48, 24], "w": 4, "col": "on"}, 0.5)
        self.assertEqual((m["p"], m["w"]), ([12, 24, 36, 24], 2))
        m = brand.scaled({"k": "rrect", "b": [4, 4, 40, 40], "r": 8, "rot": 30, "col": "on"}, 0.5)
        self.assertEqual((m["b"], m["r"], m["rot"]), ([14, 14, 20, 20], 4, 30))

    def test_svg_and_android_from_same_parts(self):
        hm = brand.layers(brand.home_marks(self.b["glyph"]), "idle", self.lt)
        s = brand.svg(hm)
        self.assertTrue(s.startswith('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 48 48">'))
        self.assertEqual(s.count("<path"), len(hm))
        self.assertNotIn("<script", s)
        x = brand.android_vector(hm, "試し")
        self.assertEqual(x.count("<path"), len(hm))
        self.assertIn('android:fillColor="%s"' % brand.hexc(self.lt["accent"]).upper(), x)
        import xml.dom.minidom
        xml.dom.minidom.parseString(x.encode("utf-8"))
        xml.dom.minidom.parseString(s.encode("utf-8"))
        d, w = brand._path({"k": "arc", "c": [24, 24], "r": 10, "w": 4, "a": [0, 270]})
        self.assertEqual((d, w), ("M34,24A10,10 0 1 1 24,14", 4))

    def test_android_res_matches_brand_json(self):
        """回線の電話のアプリの名前と印（res/）が brand.json から書き出した物のまま（手で直していない・書き出し忘れていない）。"""
        for rel, text in brand.android_files().items():
            with open(os.path.join(brand.ROOT, "res", *rel.split("/")), encoding="utf-8") as f:
                self.assertEqual(f.read(), text, "python pc/brand.py android で書き出す: " + rel)
        files = brand.android_files()
        self.assertIn(">%s</string>" % self.b["name"], files["values-ja/brand.xml"])   # 日本語の電話は name
        self.assertIn(">%s</string>" % (self.b.get("name_en") or self.b["name"]), files["values/brand.xml"])   # 英語の電話は name_en（無ければ name）

    def test_glyph_is_igeta_weave(self):
        """印は井桁の織り（縦糸2本・横糸2本）。糸の上下は、下の糸に入れる切れ目（on）と、上の糸の重ね直し（main）で表す。"""
        g = self.b["glyph"]
        self.assertEqual([m["k"] for m in g], ["rrect"] * 12)
        self.assertEqual([m["col"] for m in g], ["main"] * 4 + ["on", "main"] * 4)
        self.assertFalse(any(m.get("rot") for m in g))
        img = brand.render(brand.layers(g, "idle", self.lt), 48, 1)     # 升目1つ＝1 px
        acc, onc = self.lt["accent"], self.lt["on-accent"]
        for x, y, want in ((16, 16, acc),       # 左の縦糸が上の横糸の上（糸の中）
                           (11, 16, onc),       # その左右の切れ目
                           (32, 16, acc),       # 右の縦糸の上を、上の横糸が通る（糸の中）
                           (32, 11, onc),       # その上下の切れ目
                           (16, 32, acc), (16, 26, onc),
                           (32, 32, acc), (27, 32, onc),
                           (24, 8, None), (8, 24, None), (24, 24, None)):   # 糸の間は空き
            got = px(img, 48, x, y)
            if want is None:
                self.assertEqual(got[3], 0, (x, y))
            else:
                self.assertEqual(got[:3] + (got[3],), want + (255,), (x, y))

    def test_icon_files_for_tsumugi(self):
        """ui/ の印と前景の画像（tools/make_icon.py が書く）が、決まりの寸で置いてある。"""
        d = os.path.join(brand.HERE, "ui")
        with open(os.path.join(d, "baton-icon.png"), "rb") as f:
            self.assertEqual(read_png(f.read())[:2], (512, 512))
        with open(os.path.join(brand.ROOT, "res", "drawable-xxhdpi", "ic_launcher_fg_washi.png"), "rb") as f:
            self.assertEqual(read_png(f.read())[:2], (324, 324))
        with open(os.path.join(d, "tsumugi.ico"), "rb") as f:
            ico = f.read()
        self.assertEqual(struct.unpack("<HHH", ico[:6]), (0, 1, 7))
        self.assertEqual([ico[6 + 16 * i] for i in range(7)], [16, 24, 32, 48, 64, 128, 0])   # 256 は表で 0

    def test_icon_resource_ico_png(self):
        img = brand.render(brand.layers(brand.tray_marks(self.b["glyph"]), "idle", self.dk), 16)
        res = brand.icon_resource(16, img)
        self.assertEqual(struct.unpack("<IiiHH", res[:16]), (40, 16, 32, 1, 32))
        self.assertEqual(len(res), 40 + 16 * 16 * 4 + 16 * 4)
        self.assertEqual(res[40:40 + 64], img[15 * 64:16 * 64])   # 下の行から
        ico = brand.ico([(16, img), (32, brand.render(brand.layers(brand.tray_marks(self.b["glyph"]), "idle", self.dk), 32))])
        self.assertEqual(struct.unpack("<HHH", ico[:6]), (0, 1, 2))
        w, h, _, _, planes, bpp, n, off = struct.unpack("<BBBBHHII", ico[6:22])
        self.assertEqual((w, h, planes, bpp, off, n), (16, 16, 1, 32, 6 + 32, len(res)))
        self.assertEqual(ico[off:off + n], res)
        w, h, raw = read_png(brand.png(16, img))
        self.assertEqual((w, h, len(raw)), (16, 16, 16 * (1 + 64)))
        self.assertEqual(tuple(raw[1 + 8 * 4:1 + 8 * 4 + 4]), px(img, 16, 8, 0))

    def test_pick_keeps_old_name(self):
        d = tempfile.mkdtemp(prefix="cbpick-", dir=TMP_ROOT)
        self.addCleanup(shutil.rmtree, d, True)
        cands, bj = os.path.join(d, "c.json"), os.path.join(d, "brand.json")
        g = [{"k": "disc", "c": [24, 24], "r": 20, "col": "main"}]
        with open(cands, "w", encoding="utf-8") as f:
            json.dump([{"name": "子機", "why": "", "glyph": g}, {"name": "取次", "why": "", "glyph": g}], f)
        with open(bj, "w", encoding="utf-8") as f:
            f.write(brand.dumps({"name": "電話つなぎ", "old_names": [], "glyph": g}))
        b = brand.pick("a", cands, bj)
        self.assertEqual((b["name"], b["old_names"]), ("子機", ["電話つなぎ"]))
        b = brand.pick("B", cands, bj)
        self.assertEqual((b["name"], b["old_names"]), ("取次", ["電話つなぎ", "子機"]))
        b = brand.pick("A", cands, bj)
        self.assertEqual((b["name"], b["old_names"]), ("子機", ["電話つなぎ", "取次"]))   # 今の名前は old に入れない
        for bad in ("C", "", "AB", "1"):
            with self.assertRaises(ValueError):
                brand.pick(bad, cands, bj)

    # 0.5.11: 名前の案（brand-candidates.json）は公開用の写しに載せない＝無ければ飛ばす
    @unittest.skipUnless(os.path.isfile(os.path.join(brand.ROOT, "brand-candidates.json")), "名前の案が無い（公開用の写し）")
    def test_candidates_are_valid(self):
        with open(os.path.join(brand.ROOT, "brand-candidates.json"), encoding="utf-8") as f:
            cands = json.load(f)
        self.assertEqual(len(cands), 3)
        for c in cands:
            brand.check_glyph(c["glyph"])
            self.assertTrue(c["name"] and c["why"])
        self.assertIn("<section>", brand.sheet(cands[:1]))

    def test_dump_shots(self):
        """目で見る用: 様子ごとの印を PNG に書く（CALLBRIDGE_SHOTS がある時だけ）。"""
        out = os.environ.get("CALLBRIDGE_SHOTS")
        if not out:
            self.skipTest("CALLBRIDGE_SHOTS が無い")
        os.makedirs(out, exist_ok=True)
        tr = brand.tray_marks(self.b["glyph"])
        for theme, tk in (("light", self.lt), ("dark", self.dk)):
            for st in brand.STATES:
                for size in (16, 24, 32):
                    with open(os.path.join(out, "tray-%s-%s-%d.png" % (theme, st, size)), "wb") as f:
                        f.write(brand.png(size, brand.render(brand.layers(tr, st, tk), size)))


if __name__ == "__main__":
    unittest.main()
