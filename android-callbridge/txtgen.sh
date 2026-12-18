#!/usr/bin/env bash
# 画面の字の表を書く（2026-11-28・設計メモ（非公開） の 4）: res/values-ja/strings.xml（日本語）と res/values/strings.xml（英語）を
# tools/TxtGen.java が読み、書き方の決まり（aapt2 と同じに読める形）と、日本語と英語の鍵・差し込みが同じかを確かめて、
# <gen>/io/github/kobaaiapps/tsumugi/core/TxtJa.java（--en の時は TxtEn.java も＝試験だけ）を書く。駄目なら終了 1（組み立て・試験を止める）。
# build.sh・test.sh・test-both.sh・test-relay.sh が defaults.sh の隣で呼ぶ（core を組む所は全部 TxtJa が要る）。
#   bash android-callbridge/txtgen.sh <gen の置き場> [--en]
set -euo pipefail
here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
"$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$here/tools/TxtGen.java" "$here/res" "${1:?gen の置き場}" ${2:-}
