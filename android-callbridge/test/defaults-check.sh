#!/usr/bin/env bash
# 0.5.11: 組む時の既定を書く defaults.sh が、悪い値（広すぎる網・私用でない網・許す網の外の中継や配り口・空の値・private が無い）で止まり、
# 公開の組み方（CALLBRIDGE_PUBLIC=1・公開用の写しの中）では空の既定を書くか。値は試しの物（本物の網・住所ではない）。bash だけ。
#   bash android-callbridge/test/defaults-check.sh      … test.sh が呼ぶ
set -u
src="$(cd "$(dirname "$0")/.." && pwd)"
T=$(mktemp -d "${TMPDIR:-/tmp}/tsumugi-defaults.XXXXXX")
trap 'rm -r "$T"' EXIT
base='lan.nets=172.16.10.0/24=試しA,172.16.100.0/24=試しB
relay.hosts=172.16.10.5,100.64.0.67
update.hosts=http://172.16.10.5:8791,http://100.64.0.67:8791'
n=0; bad=0
try() {   # 期待（ok|ng）・置き換える行（鍵=値）…
    local want=$1 kv k got
    shift
    rm -r "$T/p" 2>/dev/null; mkdir -p "$T/p/private"; cp "$src/defaults.sh" "$T/p/"
    printf '%s\n' "$base" > "$T/p/private/defaults.properties"
    for kv in "$@"; do
        k=${kv%%=*}
        grep -v "^$k=" "$T/p/private/defaults.properties" > "$T/x"; echo "$kv" >> "$T/x"; mv "$T/x" "$T/p/private/defaults.properties"
    done
    if bash "$T/p/defaults.sh" "$T/g" > "$T/out" 2>&1; then got=ok; else got=ng; fi
    n=$((n + 1))
    if [ "$got" = "$want" ]; then echo "ok   既定の書き出し: $want $*"; else echo "NG   既定の書き出し: 欲しい $want・出た $got: $* → $(tail -1 "$T/out")"; bad=$((bad + 1)); fi
}
try ok
try ok  "lan.nets=wifi" "relay.hosts=-" "update.hosts=-"
try ok  "lan.nets=10.1.0.0/16" "relay.hosts=10.1.2.3" "update.hosts=http://10.1.2.3:8791"
try ng  "lan.nets=10.0.0.0/8"
try ng  "lan.nets=10.0.0.0/15"
try ng  "lan.nets=172.16.10.0/31"
try ng  "lan.nets=192.0.2.0/24"
try ng  "lan.nets=172.32.0.0/16"
try ng  "lan.nets=172.16.10.1/24"
try ng  "lan.nets=172.16.010.0/24"
try ng  "lan.nets=172.16.10.0/24=a\"b"
try ng  "lan.nets="
try ng  "relay.hosts="
try ng  "update.hosts="
try ng  "relay.hosts=8.8.8.8"
try ng  "relay.hosts=172.16.11.5"
try ng  "relay.hosts=172.16.10.255"
try ng  "relay.hosts=100.128.0.1"
try ng  "relay.hosts=172.16.10.1,172.16.10.2,172.16.10.3,172.16.10.4,172.16.10.5,172.16.10.6,172.16.10.7"
try ng  "update.hosts=https://172.16.10.5:8791"
try ng  "update.hosts=http://8.8.8.8:8791"
try ng  "update.hosts=http://172.16.10.5:99999"
# 録音の既定（rec.default）・試験の受け口（test.receivers）: 省ける・on か off だけ
try ok  "rec.default=on" "test.receivers=on"
try ok  "rec.default=off" "test.receivers=off"
try ng  "rec.default=yes"
try ok  "rec.default="   # 空は書かないのと同じ（off）
try ng  "test.receivers=1"
# 書いた中身（私たちの組み方の形）
try ok
grep -q 'RELAY_HOSTS = {"172.16.10.5", "100.64.0.67"};' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && grep -q 'PUBLIC = false' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    && echo "ok   既定の書き出し: 中継の住所と組み方を Defaults に書いた" || { echo "NG   既定の書き出し: Defaults の中身が違う"; bad=$((bad + 1)); }
n=$((n + 1))
# 録音の既定と試験の受け口は、私たちの組み方でも書かなければ off（PUBLIC かどうかとは別の決め＝公開の手順で private/ を作っても録音は入にならない）
grep -q 'REC_DEFAULT = false;' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && grep -q 'TEST_RECEIVERS = false;' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    && echo "ok   既定の書き出し: private があっても rec.default・test.receivers を書かなければ録音の既定・試験の受け口は off" || { echo "NG   既定の書き出し: 書かない時に off にならない"; bad=$((bad + 1)); }
n=$((n + 1))
try ok  "rec.default=on" "test.receivers=on"
grep -q 'PUBLIC = false' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && grep -q 'REC_DEFAULT = true;' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && grep -q 'TEST_RECEIVERS = true;' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    && echo "ok   既定の書き出し: rec.default=on・test.receivers=on を Defaults に書いた" || { echo "NG   既定の書き出し: on が Defaults に届かない"; bad=$((bad + 1)); }
n=$((n + 1))
rm -r "$T/p"; mkdir -p "$T/q"; cp "$src/defaults.sh" "$T/q/"
if bash "$T/q/defaults.sh" "$T/g" > "$T/out" 2>&1; then echo "NG   既定の書き出し: private が無いのに通った"; bad=$((bad + 1)); else echo "ok   既定の書き出し: private が無い＝止まる"; fi
n=$((n + 1))
if CALLBRIDGE_PUBLIC=1 bash "$T/q/defaults.sh" "$T/g" "$T/xml" > "$T/out" 2>&1 && grep -q 'PUBLIC = true' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    && grep -q 'RELAY_HOSTS = {};' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && grep -q 'UPDATE_HOSTS = {};' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    && grep -q 'LAN_NETS = "wifi";' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && grep -q 'REC_DEFAULT = false;' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    && grep -q 'TEST_RECEIVERS = false;' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java" && ! grep -q '<domain' "$T/xml/network_security_config.xml"; then
    echo "ok   既定の書き出し: CALLBRIDGE_PUBLIC=1 なら公開の既定（網は wifi・中継なし・配り口なし・http は全部断る）"
else echo "NG   既定の書き出し: 公開の既定にならない"; bad=$((bad + 1)); fi
n=$((n + 1))
mkdir -p "$T/r/android-callbridge"; cp "$src/defaults.sh" "$T/r/android-callbridge/"; : > "$T/r/.baton-public-copy"
if bash "$T/r/android-callbridge/defaults.sh" "$T/g" > "$T/out" 2>&1 && grep -q 'PUBLIC = true' "$T/g/io/github/kobaaiapps/tsumugi/core/Defaults.java"; then
    echo "ok   既定の書き出し: 公開用の写しの中（private が無い）なら公開の既定"
else echo "NG   既定の書き出し: 写しの中で公開の既定にならない"; bad=$((bad + 1)); fi
n=$((n + 1))
echo "既定の書き出しの試験: $([ "$bad" = 0 ] && echo "全部通った（$n）" || echo "$bad 件 NG（$n）")"
[ "$bad" = 0 ]
