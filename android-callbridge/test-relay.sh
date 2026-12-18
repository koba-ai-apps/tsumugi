#!/usr/bin/env bash
# 通しの試験: 回線の核（Java の Link）⇔ 本物の中継（Python の relay/relay.py）⇔ 受け手の核（Java の RelayClient・RecvLink・RecvSession）を、
# 1台の中で本物の TLS で繋ぐ（test-both.sh の仲間・PROTOCOL-relay.md）。
#   待ち（A・握手で宛先を覚える）→ W が OK → QR 版2で連携 → 札で名乗る → ring・answer・active・音の行き来・ended
#   → 違う札は断られる → 待っていない受け手は NO offline → 中継の ping に pong で待ちの線が続く
# 要る物: javac・java（JAVA_HOME・既定 ~/opt/jdk）と Python 3（PYTHON・既定 python3）。
#   bash android-callbridge/test-relay.sh
# 中継は 127.0.0.1 の空いている口に試験用の形（--bind 127.0.0.1 --allow 127.0.0.0/8 --ping 2）で起こし、終わったら止める。
# 中継は同じ宛先への呼び出しを 1 分に 6 回までにする＝この試験は knock を 4 回しか使わない（続けて2回流すなら 1 分あける）。
set -euo pipefail
here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
PYTHON="${PYTHON:-python3}"
out="$here/build/relay"
[ -f "$here/relay/relay.py" ] || { echo "NG   中継（relay/relay.py）が無い"; exit 1; }
rm -rf "$out" && mkdir -p "$out/cls"
bash "$here/defaults.sh" "$out/gen" > /dev/null   # 0.5.11: 組む時の既定（core/Defaults）
bash "$here/txtgen.sh" "$out/gen" > /dev/null    # 画面の字の日本語の表（core/TxtJa）
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$out/cls" "$here"/src/io/github/kobaaiapps/tsumugi/core/*.java "$out/gen/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    "$out/gen/io/github/kobaaiapps/tsumugi/core/TxtJa.java" "$here/test/CoreTest.java" \
    "$here/test/io/github/kobaaiapps/tsumugi/core/TestHook.java"
port="$("$PYTHON" -c "import socket
a=socket.socket(); a.bind(('127.0.0.1',0)); print(a.getsockname()[1])")"
"$PYTHON" "$here/relay/relay.py" --bind 127.0.0.1 --port "$port" --allow 127.0.0.0/8 --ping 2 > "$out/relay.log" 2>&1 &
srv=$!
cleanup() { kill "$srv" 2>/dev/null; wait 2>/dev/null || true; }
trap cleanup EXIT
up=""
for i in $(seq 1 50); do
    if "$PYTHON" -c "import socket,sys; s=socket.create_connection(('127.0.0.1',$port),0.5); s.close()" 2>/dev/null; then up=1; break; fi
    kill -0 "$srv" 2>/dev/null || break
    sleep 0.2
done
[ -n "$up" ] || { echo "NG   中継が起きない"; cat "$out/relay.log"; exit 1; }
set +e
"$JAVA_HOME/bin/java" -cp "$out/cls" CoreTest --relay "$port" 2>&1 | tr -d '\r' | tee "$out/java.txt"
rc=${PIPESTATUS[0]}
set -e
if [ "$rc" -ne 0 ]; then echo; echo "--- 中継の記録"; cat "$out/relay.log"; exit 1; fi
