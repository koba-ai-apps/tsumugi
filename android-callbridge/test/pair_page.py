"""試験の小道具: 動いている PC の受け手（pc/callbridge_pc.py serve）の本体の窓のふりをして「電話を足す」を押し、QR の字を1行出す。
QR を出している間だけ合言葉が生きるので、標準入力が閉じる（か 120 秒たつ）まで線を開けたまま待つ。
  python pair_page.py <pc のフォルダ> <CALLBRIDGE_HOME> <窓の口>
使う所: ../test-both.sh（回線の電話の核と PC の受け手の通し）・エミュレーターの試し（README「組む・試す・配る」）。
"""
import json
import os
import socket
import sys
import threading
import time

pc_dir, home, ui_port = sys.argv[1], sys.argv[2], int(sys.argv[3])
sys.path.insert(0, pc_dir)
import callbridge_pc as cb  # noqa: E402

k = json.load(open(os.path.join(home, "ui.json"), encoding="utf-8"))["k"]
s = socket.create_connection(("127.0.0.1", ui_port), timeout=5)
s.sendall(("GET /ws?k=%s&w=main HTTP/1.1\r\nHost: 127.0.0.1:%d\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
           "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\nOrigin: http://127.0.0.1:%d\r\n\r\n"
           % (k, ui_port, ui_port)).encode("ascii"))
head = b""
while b"\r\n\r\n" not in head:
    d = s.recv(1)
    if not d:
        break
    head += d
if b" 101 " not in head:
    sys.exit("窓の口に断られた: %r" % head[:60])
s.sendall(cb.ws_pack(1, json.dumps({"t": "pair-start"}).encode("utf-8"), mask=os.urandom(4)))
s.settimeout(None)


def read():
    try:
        while True:
            op, p = cb.ws_read(s, need_mask=False)
            if op != 1:
                continue
            m = json.loads(p.decode("utf-8"))
            if m.get("t") == "pair":
                print(m.get("text", ""), flush=True)
            elif m.get("t") == "pair-off":
                print("pair-off " + str(m.get("why")), flush=True)
            elif m.get("t") == "paired":
                print("paired " + str(m.get("name")), flush=True)
    except Exception:  # noqa: BLE001  線が閉じた
        pass


threading.Thread(target=read, daemon=True).start()
end = time.monotonic() + 120


def stdin_closed():
    try:
        sys.stdin.read()
    except Exception:  # noqa: BLE001
        pass
    os._exit(0)


threading.Thread(target=stdin_closed, daemon=True).start()
while time.monotonic() < end:
    time.sleep(0.2)
