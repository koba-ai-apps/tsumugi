#!/usr/bin/env bash
# 通しの試験: 回線の電話の核（Java の Link）と PC の受け手（Python の callbridge_pc.py）を、本物の TLS で繋ぐ。
#   連携（QR の字の合言葉と指紋）→ 札で名乗る → probe に pong → 違う札は断られる → 使った合言葉は2度使えない
# 要る物: javac・java（JAVA_HOME・既定 ~/opt/jdk）と Python 3（PYTHON・既定 python3）と openssl（受け手が証明書を作る）。
#   bash android-callbridge/test-both.sh
#   Windows（Git Bash）: PYTHON="C:/Users/<人>/AppData/Local/Python/pythoncore-3.14-64/python.exe" JAVA_HOME=… bash android-callbridge/test-both.sh
# 受け手は 127.0.0.1 の空いている口に試験用の形（--no-window --allow-loopback --bind 127.0.0.1）で起こし、終わったら止める。
set -euo pipefail
here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
PYTHON="${PYTHON:-python3}"
out="$here/build/both"
rm -rf "$out" && mkdir -p "$out/cls" "$out/home"
bash "$here/defaults.sh" "$out/gen" > /dev/null   # 0.5.11: 組む時の既定（core/Defaults）
bash "$here/txtgen.sh" "$out/gen" > /dev/null    # 画面の字の日本語の表（core/TxtJa）
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$out/cls" "$here"/src/io/github/kobaaiapps/tsumugi/core/*.java "$out/gen/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    "$out/gen/io/github/kobaaiapps/tsumugi/core/TxtJa.java" "$here/test/CoreTest.java" \
    "$here/test/io/github/kobaaiapps/tsumugi/core/TestHook.java"
ports="$("$PYTHON" -c "import socket
a=socket.socket(); a.bind(('127.0.0.1',0)); b=socket.socket(); b.bind(('127.0.0.1',0))
print(a.getsockname()[1], b.getsockname()[1])")"
port="${ports% *}"; ui="${ports#* }"
export CALLBRIDGE_HOME="$out/home"
"$PYTHON" "$here/pc/callbridge_pc.py" serve --no-window --allow-loopback --bind 127.0.0.1 --port "$port" --ui-port "$ui" > "$out/pc.log" 2>&1 &
srv=$!
page=""
cleanup() { [ -n "$page" ] && kill "$page" 2>/dev/null; kill "$srv" 2>/dev/null; wait 2>/dev/null || true; }
trap cleanup EXIT
for i in $(seq 1 50); do [ -f "$out/home/ui.json" ] && break; sleep 0.2; done
[ -f "$out/home/ui.json" ] || { echo "NG   受け手が起きない"; cat "$out/pc.log"; exit 1; }
sleep 30 | "$PYTHON" "$here/test/pair_page.py" "$here/pc" "$out/home" "$ui" > "$out/qr.txt" 2>&1 &
page=$!
for i in $(seq 1 50); do grep -q '^KCB1|' "$out/qr.txt" 2>/dev/null && break; sleep 0.2; done
text="$(grep -m1 '^KCB1|' "$out/qr.txt" || true)"
[ -n "$text" ] || { echo "NG   QR の字が出ない"; cat "$out/qr.txt" "$out/pc.log"; exit 1; }
fp="$(printf '%s' "$text" | sed -n 's/.*|f=\([0-9a-f]\{64\}\)|.*/\1/p')"
code="$(printf '%s' "$text" | sed -n 's/.*|c=\([0-9a-f]\{32\}\).*/\1/p')"
got="$("$JAVA_HOME/bin/java" -cp "$out/cls" CoreTest --pc 127.0.0.1 "$port" "$fp" "$code" 2>&1 | tr -d '\r')"
fails=0
check() { if printf '%s\n' "$got" | grep -qx "$1"; then echo "ok   $2"; else echo "NG   $2（欲しい: $1）"; fails=$((fails + 1)); fi; }
check "paired true" "通し: QR の合言葉と指紋で連携できる"
check "probe pong" "通し: もらった札で名乗り、probe に pong が返る"
check "badtoken refused token" "通し: 違う札は断られる"
check "reuse refused code" "通し: 使った合言葉は2度使えない"
grep -q '^paired ' "$out/qr.txt" && echo "ok   通し: PC の窓に「足しました」が届く" || { echo "NG   通し: PC の窓に知らせが届かない"; fails=$((fails + 1)); }
if [ "$fails" -gt 0 ]; then echo; echo "--- Java の出力"; printf '%s\n' "$got"; echo "--- 受け手の記録"; cat "$out/pc.log"; echo "通しの試験: $fails 件落ちた"; exit 1; fi
echo "通しの試験: 全部通った（5）"
