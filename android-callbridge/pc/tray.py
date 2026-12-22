"""PC の受け手の、通知領域（タスクトレイ）の印。Python の標準の部品だけ（ctypes・winreg）。callbridge_pc.py の serve が起こす。
  view・Tray … 受け手の様子 → 印と一言／押した時・メニュー → 動き。Windows の API には触らない（試験は Shell を差し替える）
  Shell      … 本物の Windows の口（隠し窓・Shell_NotifyIconW・メニュー・メッセージの輪）。run を呼んだ糸だけで使う
印の絵と名前は brand.py（正本 ../brand.json）。様子ごとの印:
  idle＝朱（待ち受け中）／talk＝緑（通話中）／着信＝朱と緑が 0.5 秒ごとに入れ替わる／
  nophone＝灰に朱の「＋」のバッジ（電話をまだ追加していない）／offline＝灰に赤い「×」のバッジ（電話から届く網にいない）
"""
import ctypes
import os
import threading
import time

import brand

ID_OPEN, ID_PAIR, ID_MIC, ID_QUIT = 1, 2, 3, 4
QUIT_TEXT, QUIT_ARMED = "終わる", "もう一度押すと終わる"
TWO_PRESS_MS, TWO_PRESS_MIN_MS = 3000, 400   # ui/kit.js の 2回押しと同じ
HINT_TITLE = "%s はここで待っています"
HINT_TEXT = "窓を閉じても、電話が来ればこの PC で鳴ります。印を押すと窓が開き、右クリックで終われます。"
# 右クリックのメニュー（番号・言葉・太字か）。None は区切りの線。項目を足す時はここに足し、Tray.command に動きを書く
MENU = [(ID_OPEN, "開く", True), (ID_PAIR, "電話を追加", False), (ID_MIC, "マイクとスピーカーを試す", False), None,
        (ID_QUIT, QUIT_TEXT, False)]


# ---- 様子 → 印と一言

def hhmm(t):
    return time.strftime("%H:%M", time.localtime(t))


def view(s, app):
    """受け手の様子 → (印の種類, マウスを乗せた時の一言)。様子の項目が増えても、ここ1か所で印と一言に直す。
    s＝{call: 着信の状態（無ければ None）, name: 相手の名前, phones: 繋いだ電話の数,
        net: 電話から届く網にこの PC がいるか, seen: 電話から最後に届いた時（無ければ None）}。
    印の種類＝ringing・active・nophone・offline・idle。"""
    who = (" " + s["name"]) if s.get("name") else ""
    call = s.get("call")
    if call == "ringing":
        return "ringing", (app + "・着信" + who)[:120]
    if call in ("answering", "active", "hanging"):
        return "active", (app + "・通話中" + who)[:120]
    if s.get("phones", 0) <= 0:
        return "nophone", app + "・電話をまだ追加していません"
    if not s.get("net", True):
        return "offline", app + "・電話から届きません（同じ Wi-Fi にも Tailscale にもいません）"
    tip = "%s・待ち受け中・電話%d台" % (app, s["phones"])
    if s.get("seen"):
        tip += "・%s に電話から届いた" % hhmm(s["seen"])
    return "idle", tip


def icon_of(kind, blink):
    """印の種類 → 絵（brand.STATES のどれか）。着信は朱と緑が入れ替わる。"""
    if kind == "ringing":
        return "talk" if blink else "idle"
    return {"active": "talk"}.get(kind, kind)


def menu_items(armed=False):
    return [it if it is None or it[0] != ID_QUIT or not armed else (ID_QUIT, QUIT_ARMED, False) for it in MENU]


class Tray:
    """印の動き。shell＝Windows の口（本物は Shell・試験はにせ物）、server＝受け手（callbridge_pc.Server）。"""
    NET_SEC = 15.0
    PROMOTE_TICKS = 60      # 「常に出す」の設定を探すのは、印を出してから 30 秒まで

    def __init__(self, server, shell, app, log=None, clock=time.monotonic, net_thread=True):
        self.server, self.shell, self.app, self.clock = server, shell, app, clock
        self.log = log or (lambda s: None)
        self.added = False
        self.last = None
        self.blink = False
        self.net = True
        self.closed = False
        self.net_thread = net_thread
        self.promote_left = self.PROMOTE_TICKS
        self.main_was_open = False
        self.hint_path = os.path.join(server.home, "tray-hint")

    # -- 様子

    def check_net(self):
        try:
            self.net = bool(self.server.hosts())
        except Exception:   # noqa: BLE001 — 調べられない時は「届く」のまま
            self.net = True
        self.server.net_ok = self.net   # 窓の帯も同じ判定を見る（変わっていれば受け手が窓へ status を送る）
        push = getattr(self.server, "push_status", None)
        if push is not None:
            try:
                push()
            except Exception as e:   # noqa: BLE001 — 窓へ送れなくても印の判定は続ける
                self.log("窓へ状態を送れませんでした（%s）" % type(e).__name__)

    def _net_loop(self):
        while not self.closed and not self.server.stopping:
            time.sleep(self.NET_SEC)
            self.check_net()

    def snapshot(self):
        c = self.server.call
        return {"call": c.st if c is not None else None, "name": c.name if c is not None else "",
                "phones": self.server.devices.count(), "net": self.net, "seen": getattr(self.server, "seen", None)}

    def refresh(self):
        kind, tip = view(self.snapshot(), self.app)
        icon = icon_of(kind, self.blink)
        key = (icon, tip, self.shell.theme())
        if not self.added:
            self.added = bool(self.shell.add(icon, tip))   # ログオン直後は通知領域がまだ無いことがある＝次の刻みでやり直す
            if self.added:
                self.last = key
        elif key != self.last and self.shell.modify(icon, tip):
            self.last = key

    # -- Shell から呼ばれる

    def start(self):
        self.check_net()
        if self.net_thread:
            threading.Thread(target=self._net_loop, daemon=True).start()
        self.refresh()

    def tick(self):
        """0.5 秒ごと。"""
        if self.closed:
            return
        if self.server.stopping:   # 受け手が外から止められた（uninstall・restart）
            self.close()
            return
        self.blink = not self.blink
        self.refresh()
        self._hint()
        if self.added and self.promote_left > 0:
            self.promote_left -= 1
            if self.shell.keep_visible(self.app):
                self.promote_left = 0

    def on_taskbar(self):
        """通知領域が作り直された（Explorer の起こし直し）＝印を出し直す。"""
        self.added = False
        self.refresh()

    def on_select(self):
        """左クリック＝窓を開く（開いていれば手前へ）。"""
        self.server.windows.main()

    def on_context(self):
        """右クリック＝メニュー。"""
        self.command(self.shell.menu(menu_items()))

    def command(self, cmd):
        if cmd == ID_OPEN:
            self.server.windows.main()
        elif cmd == ID_PAIR:
            self.server.windows.main("pair")
        elif cmd == ID_MIC:
            self.server.windows.main("mic")
        elif cmd == ID_QUIT:
            self._confirm_quit()

    def _confirm_quit(self):
        """「終わる」は2回押し: メニューを「もう一度押すと終わる」に替えて出し直す（3 秒で引っ込む・0.4 秒より早い2回目は数えない）。"""
        t0 = self.clock()
        while True:
            left = TWO_PRESS_MS - int((self.clock() - t0) * 1000)
            if left <= 0:
                return
            cmd = self.shell.menu(menu_items(armed=True), timeout_ms=left)
            if cmd != ID_QUIT:
                self.command(cmd)   # 引っ込んだ（0）か、ほかの物を選んだ
                return
            if (self.clock() - t0) * 1000 >= TWO_PRESS_MIN_MS:
                self.quit()
                return

    def quit(self):
        self.log("印の「終わる」で止まります")
        try:
            self.server.stop()   # 開いている窓も受け手が閉じる
        except Exception as e:   # noqa: BLE001 — 失敗しても印は消して終わる
            self.log("終わる途中で失敗しました（%s）" % type(e).__name__)
        self.close()

    def close(self):
        if self.closed:
            return
        self.closed = True
        self.shell.remove()
        self.shell.quit()

    def _hint(self):
        """本体の窓を初めて閉じた時に1回だけ「ここで待っています」と知らせる（窓を閉じると消えたように見えるため）。"""
        is_open = bool(self.server.has_ws("main"))
        was, self.main_was_open = self.main_was_open, is_open
        if not was or is_open or self.server.stopping or os.path.exists(self.hint_path):
            return
        try:
            with open(self.hint_path, "w", encoding="utf-8") as f:
                f.write("shown\n")
        except OSError:
            return   # 印を残せないなら出さない（毎回出さない）
        self.shell.balloon(HINT_TITLE % self.app, HINT_TEXT)


# ---- 「常に出す」（Windows 11 は新しい印を「隠れているインジケーター」の中に入れる）

NOTIFY_KEY = r"Control Panel\NotifyIconSettings"


def promote(exe, tip_head, reg=None):
    """この受け手の印の設定を探し、まだ決められていなければ「常に出す」にする。見つかれば True。
    利用者が設定の画面で入り切りした後（IsPromoted がある）は触らない。"""
    if reg is None:
        import winreg as reg
    tail = "\\".join(os.path.abspath(exe).replace("/", "\\").split("\\")[-2:]).lower()
    found = False
    try:
        with reg.OpenKey(reg.HKEY_CURRENT_USER, NOTIFY_KEY) as root:
            i = 0
            while True:
                try:
                    name = reg.EnumKey(root, i)
                except OSError:
                    break
                i += 1
                try:
                    with reg.OpenKey(root, name, 0, reg.KEY_READ | reg.KEY_SET_VALUE) as k:
                        path = str(reg.QueryValueEx(k, "ExecutablePath")[0]).lower()
                        tip = str(reg.QueryValueEx(k, "InitialTooltip")[0])
                        if not path.endswith(tail) or not tip.startswith(tip_head):
                            continue
                        found = True
                        try:
                            reg.QueryValueEx(k, "IsPromoted")
                        except OSError:
                            reg.SetValueEx(k, "IsPromoted", 0, reg.REG_DWORD, 1)
                except OSError:
                    continue
    except OSError:
        return False
    return found


def taskbar_dark():
    """タスクバーが暗い色か（Windows の「Windows モード」）。分からなければ暗い。"""
    try:
        import winreg
        with winreg.OpenKey(winreg.HKEY_CURRENT_USER, r"Software\Microsoft\Windows\CurrentVersion\Themes\Personalize") as k:
            return int(winreg.QueryValueEx(k, "SystemUsesLightTheme")[0]) == 0
    except (ImportError, OSError, ValueError):
        return True


# ---- 本物の Windows の口

WM_DESTROY, WM_CLOSE, WM_TIMER, WM_CONTEXTMENU, WM_NULL = 0x0002, 0x0010, 0x0113, 0x007B, 0x0000
WM_TRAY = 0x8000 + 1          # WM_APP + 1
NIN_SELECT, NIN_KEYSELECT = 0x0400, 0x0401
NIM_ADD, NIM_MODIFY, NIM_DELETE, NIM_SETVERSION = 0, 1, 2, 4
NIF_MESSAGE, NIF_ICON, NIF_TIP, NIF_INFO, NIF_SHOWTIP = 0x01, 0x02, 0x04, 0x10, 0x80
NIIF_USER = 0x04
TIMER_TICK, TIMER_MENU = 1, 2
WINDOW_CLASS = "tsumugi-tray"


class Shell:
    def __init__(self, exe, glyph, title, log=None, tick_ms=500):
        from ctypes import wintypes as w
        self.exe, self.glyph, self.title, self.tick_ms = exe, glyph, title, tick_ms
        self.log = log or (lambda s: None)
        self.w = w
        self.handler = None
        self.hwnd = None
        self.icons = {}
        self.size = 16
        self.menu_at = None
        self.interrupted = False
        u = self.u = ctypes.WinDLL("user32", use_last_error=True)
        s = self.s = ctypes.WinDLL("shell32", use_last_error=True)
        k = ctypes.WinDLL("kernel32", use_last_error=True)
        lres = ctypes.c_ssize_t
        self.WNDPROC = ctypes.WINFUNCTYPE(lres, w.HWND, w.UINT, w.WPARAM, w.LPARAM)

        class WNDCLASSW(ctypes.Structure):
            _fields_ = [("style", w.UINT), ("lpfnWndProc", self.WNDPROC), ("cbClsExtra", ctypes.c_int),
                        ("cbWndExtra", ctypes.c_int), ("hInstance", w.HINSTANCE), ("hIcon", w.HICON), ("hCursor", w.HANDLE),
                        ("hbrBackground", w.HBRUSH), ("lpszMenuName", w.LPCWSTR), ("lpszClassName", w.LPCWSTR)]

        class GUID(ctypes.Structure):
            _fields_ = [("d1", w.DWORD), ("d2", w.WORD), ("d3", w.WORD), ("d4", ctypes.c_ubyte * 8)]

        class NOTIFYICONDATAW(ctypes.Structure):
            _fields_ = [("cbSize", w.DWORD), ("hWnd", w.HWND), ("uID", w.UINT), ("uFlags", w.UINT),
                        ("uCallbackMessage", w.UINT), ("hIcon", w.HICON), ("szTip", w.WCHAR * 128), ("dwState", w.DWORD),
                        ("dwStateMask", w.DWORD), ("szInfo", w.WCHAR * 256), ("uVersion", w.UINT),
                        ("szInfoTitle", w.WCHAR * 64), ("dwInfoFlags", w.DWORD), ("guidItem", GUID),
                        ("hBalloonIcon", w.HICON)]
        self.WNDCLASSW, self.NID = WNDCLASSW, NOTIFYICONDATAW
        for fn, res, args in (
                (u.DefWindowProcW, lres, [w.HWND, w.UINT, w.WPARAM, w.LPARAM]),
                (u.RegisterClassW, w.ATOM, [ctypes.POINTER(WNDCLASSW)]),
                (u.UnregisterClassW, w.BOOL, [w.LPCWSTR, w.HINSTANCE]),
                (u.CreateWindowExW, w.HWND, [w.DWORD, w.LPCWSTR, w.LPCWSTR, w.DWORD, ctypes.c_int, ctypes.c_int, ctypes.c_int,
                                             ctypes.c_int, w.HWND, w.HMENU, w.HINSTANCE, w.LPVOID]),
                (u.DestroyWindow, w.BOOL, [w.HWND]),
                (u.GetMessageW, ctypes.c_int, [ctypes.POINTER(w.MSG), w.HWND, w.UINT, w.UINT]),
                (u.TranslateMessage, w.BOOL, [ctypes.POINTER(w.MSG)]),
                (u.DispatchMessageW, lres, [ctypes.POINTER(w.MSG)]),
                (u.PostQuitMessage, None, [ctypes.c_int]),
                (u.PostMessageW, w.BOOL, [w.HWND, w.UINT, w.WPARAM, w.LPARAM]),
                (u.RegisterWindowMessageW, w.UINT, [w.LPCWSTR]),
                (u.SetTimer, ctypes.c_size_t, [w.HWND, ctypes.c_size_t, w.UINT, ctypes.c_void_p]),
                (u.KillTimer, w.BOOL, [w.HWND, ctypes.c_size_t]),
                (u.CreatePopupMenu, w.HMENU, []),
                (u.AppendMenuW, w.BOOL, [w.HMENU, w.UINT, ctypes.c_size_t, w.LPCWSTR]),
                (u.SetMenuDefaultItem, w.BOOL, [w.HMENU, w.UINT, w.UINT]),
                (u.DestroyMenu, w.BOOL, [w.HMENU]),
                (u.TrackPopupMenu, ctypes.c_int, [w.HMENU, w.UINT, ctypes.c_int, ctypes.c_int, ctypes.c_int, w.HWND,
                                                  ctypes.c_void_p]),
                (u.EndMenu, w.BOOL, []),
                (u.SetForegroundWindow, w.BOOL, [w.HWND]),
                (u.GetCursorPos, w.BOOL, [ctypes.POINTER(w.POINT)]),
                (u.CreateIconFromResourceEx, w.HICON, [ctypes.c_char_p, w.DWORD, w.BOOL, w.DWORD, ctypes.c_int, ctypes.c_int,
                                                       w.UINT]),
                (u.DestroyIcon, w.BOOL, [w.HICON]),
                (u.GetSystemMetrics, ctypes.c_int, [ctypes.c_int]),
                (s.Shell_NotifyIconW, w.BOOL, [w.DWORD, ctypes.POINTER(NOTIFYICONDATAW)]),
                (k.GetModuleHandleW, w.HMODULE, [w.LPCWSTR])):
            fn.restype, fn.argtypes = res, args
        self.hinst = k.GetModuleHandleW(None)
        self.wm_taskbar = u.RegisterWindowMessageW("TaskbarCreated")
        self._proc = self.WNDPROC(self._wndproc)   # 捨てられないように持っておく

    # -- 隠し窓とメッセージの輪

    def open(self, handler):
        self.handler = handler
        wc = self.WNDCLASSW()
        wc.lpfnWndProc, wc.hInstance, wc.lpszClassName = self._proc, self.hinst, WINDOW_CLASS
        self.u.UnregisterClassW(WINDOW_CLASS, self.hinst)   # 前の Shell の登録が残っていれば外す（古い呼び戻しを指したままにしない）
        self.u.RegisterClassW(ctypes.byref(wc))
        # 普通の隠し窓（メッセージ専用の窓には「通知領域が作り直された」の知らせが届かない）
        self.hwnd = self.u.CreateWindowExW(0, WINDOW_CLASS, self.title, 0, 0, 0, 0, 0, None, None, self.hinst, None)
        if not self.hwnd:
            raise OSError("印の窓を作れませんでした（%d）" % ctypes.get_last_error())
        self.size = self._small_icon_px()
        self.u.SetTimer(self.hwnd, TIMER_TICK, self.tick_ms, None)

    def loop(self):
        msg = self.w.MSG()
        while self.u.GetMessageW(ctypes.byref(msg), None, 0, 0) > 0:
            self.u.TranslateMessage(ctypes.byref(msg))
            self.u.DispatchMessageW(ctypes.byref(msg))

    def quit(self):
        self.u.EndMenu()   # メニューを開いたままなら引っ込める（開いていなければ何もしない）
        self.u.PostQuitMessage(0)

    def _wndproc(self, hwnd, msg, wp, lp):
        try:
            if msg == WM_TRAY:
                ev = lp & 0xFFFF
                if ev in (NIN_SELECT, NIN_KEYSELECT):
                    self.handler.on_select()
                elif ev == WM_CONTEXTMENU:
                    self.handler.on_context()
                return 0
            if msg == WM_TIMER:
                if wp == TIMER_MENU:
                    self.u.EndMenu()   # 「もう一度押すと終わる」を引っ込める
                elif wp == TIMER_TICK:
                    self.handler.tick()
                return 0
            if msg == self.wm_taskbar:
                self.handler.on_taskbar()
                return 0
            if msg == WM_CLOSE:
                return 0   # 外から「閉じろ」と言われても印は消さない（終わるのはメニューの「終わる」か受け手の停止）
            if msg == WM_DESTROY:
                self.u.PostQuitMessage(0)
                return 0
        except KeyboardInterrupt:
            self.interrupted = True   # Ctrl+C（コンソールで動かしている時）＝run が受け手ごと止めさせる
            self.u.PostQuitMessage(0)
            return 0
        except Exception as e:   # noqa: BLE001 — 窓の手続きから例外を外へ出さない（記録に1行）
            self.log("印の側で失敗しました（%s: %s）" % (type(e).__name__, str(e)[:120]))
            return 0
        return self.u.DefWindowProcW(hwnd, msg, wp, lp)

    # -- 印

    def _small_icon_px(self):
        """通知領域の印の大きさ（画面の拡大率込み）。プロセス全体の DPI の扱いは変えない
        （変えると着信の小窓の置き場所の計算が狂う）＝この糸だけ一時的に切り替えて聞く。"""
        old = None
        try:
            f = self.u.SetThreadDpiAwarenessContext
            f.restype, f.argtypes = ctypes.c_void_p, [ctypes.c_void_p]
            old = f(ctypes.c_void_p(-2))   # DPI_AWARENESS_CONTEXT_SYSTEM_AWARE
        except AttributeError:
            pass
        n = self.u.GetSystemMetrics(49)    # SM_CXSMICON
        if old:
            self.u.SetThreadDpiAwarenessContext(ctypes.c_void_p(old))
        return max(16, min(64, n or 16))

    def theme(self):
        return "dark" if taskbar_dark() else "light"

    def _hicon(self, icon):
        key = (icon, self.theme(), self.size)
        if key not in self.icons:
            ls = brand.layers(brand.tray_marks(self.glyph), icon, brand.load_tokens(key[1] == "dark"))
            res = brand.icon_resource(self.size, brand.render(ls, self.size))
            h = self.u.CreateIconFromResourceEx(res, len(res), True, 0x00030000, self.size, self.size, 0)
            if not h:
                raise OSError("印の絵を作れませんでした（%d）" % ctypes.get_last_error())
            self.icons[key] = h
        return self.icons[key]

    def _nid(self, flags=0):
        d = self.NID()
        d.cbSize, d.hWnd, d.uID, d.uFlags = ctypes.sizeof(d), self.hwnd, 1, flags
        return d

    def _set(self, how, icon, tip):
        d = self._nid(NIF_MESSAGE | NIF_ICON | NIF_TIP | NIF_SHOWTIP)
        d.uCallbackMessage, d.hIcon, d.szTip = WM_TRAY, self._hicon(icon), tip[:127]
        return bool(self.s.Shell_NotifyIconW(how, ctypes.byref(d)))

    def add(self, icon, tip):
        # 足せたのに失敗が返ることがある（ログオン直後）＝「もうある」なら直しが通る。それも通らなければ次の刻みでやり直す
        if not self._set(NIM_ADD, icon, tip) and not self._set(NIM_MODIFY, icon, tip):
            return False
        d = self._nid()
        d.uVersion = 4   # NOTIFYICON_VERSION_4（左クリック＝NIN_SELECT・右クリック＝WM_CONTEXTMENU）
        self.s.Shell_NotifyIconW(NIM_SETVERSION, ctypes.byref(d))
        return True

    def modify(self, icon, tip):
        return self._set(NIM_MODIFY, icon, tip)

    def remove(self):
        if self.hwnd:
            self.s.Shell_NotifyIconW(NIM_DELETE, ctypes.byref(self._nid()))

    def balloon(self, title, text):
        d = self._nid(NIF_INFO)
        d.szInfoTitle, d.szInfo, d.dwInfoFlags = title[:63], text[:255], NIIF_USER
        self.s.Shell_NotifyIconW(NIM_MODIFY, ctypes.byref(d))

    def keep_visible(self, tip_head):
        return promote(self.exe, tip_head)

    def menu(self, items, timeout_ms=0):
        """メニューを出して、選ばれた番号を返す（何も選ばなければ 0）。timeout_ms を過ぎたら引っ込める。
        出し直し（timeout_ms あり）は前と同じ場所に出す。"""
        if timeout_ms and self.menu_at:
            x, y = self.menu_at
        else:
            pt = self.w.POINT()
            self.u.GetCursorPos(ctypes.byref(pt))
            x, y = self.menu_at = (pt.x, pt.y)
        h = self.u.CreatePopupMenu()
        try:
            for it in items:
                if it is None:
                    self.u.AppendMenuW(h, 0x0800, 0, None)   # 区切りの線
                    continue
                self.u.AppendMenuW(h, 0, it[0], it[1])
                if it[2]:
                    self.u.SetMenuDefaultItem(h, it[0], 0)
            self.u.SetForegroundWindow(self.hwnd)   # これが無いと、外を押してもメニューが消えない
            if timeout_ms:
                self.u.SetTimer(self.hwnd, TIMER_MENU, timeout_ms, None)
            # TPM_RIGHTBUTTON | TPM_NONOTIFY | TPM_RETURNCMD
            cmd = self.u.TrackPopupMenu(h, 0x0002 | 0x0080 | 0x0100, x, y, 0, self.hwnd, None)
            self.u.PostMessageW(self.hwnd, WM_NULL, 0, 0)
            return int(cmd)
        finally:
            if timeout_ms:
                self.u.KillTimer(self.hwnd, TIMER_MENU)
            self.u.DestroyMenu(h)

    def close(self):
        for h in self.icons.values():
            self.u.DestroyIcon(h)
        self.icons = {}
        if self.hwnd:
            self.u.DestroyWindow(self.hwnd)
            self.hwnd = None
            self.u.UnregisterClassW(WINDOW_CLASS, self.hinst)


def guard(server, shell, log, wait=5.0, exit_=os._exit, sleep=time.sleep):
    """受け手が止まったのに印の糸が輪を抜けられない時の控え（メニューを開いたままの時など）。
    止まってから wait 秒たっても処理が残っていれば、印を消して処理ごと終える＝起こし直しの後に古い印が残らない。"""
    while not server.stopping:
        sleep(0.5)
    sleep(wait)
    log("印の側が終われなかったので、処理ごと終えます")
    try:
        shell.remove()
    except Exception:   # noqa: BLE001
        pass
    exit_(0)


def run(server, log, exe, b):
    """印を出して、受け手が止まるまでメッセージの輪を回す（serve の主の糸）。b＝brand.load() の中身。"""
    shell = Shell(exe, b["glyph"], b["name"], log)
    tray = Tray(server, shell, b["name"], log)
    shell.open(tray)
    threading.Thread(target=guard, args=(server, shell, log), daemon=True).start()
    try:
        tray.start()
        shell.loop()
    finally:
        shell.remove()
        shell.close()
    if shell.interrupted:
        raise KeyboardInterrupt   # serve が受け手ごと止める
