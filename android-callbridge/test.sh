#!/usr/bin/env bash
# 試験: 核（繋ぎの言葉・音の符号・QR の字・着信の進み方・画面の言葉・TLS の線）と共通の部品（更新・直してほしい・字と色・開き方）。
# javac と java と keytool だけ（Android は要らない）。
#   bash android-callbridge/test.sh
# PC の受け手（pc/）の試験は別: pc/ の中で python -X utf8 -m unittest test_callbridge_pc test_tray（Python の unittest）。両方を通しで見る時は test-both.sh。
set -euo pipefail
here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
c="$here/../android-common"
out="$here/build/test"
rm -rf "$out" && mkdir -p "$out"
# 0.5.11: 組む時の既定（core/Defaults）を build.sh と同じ defaults.sh で書く（私たちのリポジトリは private・公開用の写しは公開の既定）
bash "$here/defaults.sh" "$out/gen" "$out/xml"
bash "$here/test/defaults-check.sh"   # defaults.sh が悪い値で止まるか
# 2026-11-28: 画面の字（res/values-ja・res/values）の書き方と鍵を確かめ、核の日本語の表（TxtJa）と試験用の英語の表（TxtEn）を書く
bash "$here/txtgen.sh" "$out/gen" --en
bash "$here/test/txtgen-check.sh"     # TxtGen が書き方の決まりを破った字で止まるか
"$JAVA_HOME/bin/javac" -encoding UTF-8 -d "$out" "$here"/src/io/github/kobaaiapps/tsumugi/core/*.java "$out/gen/io/github/kobaaiapps/tsumugi/core/Defaults.java" \
    "$out/gen/io/github/kobaaiapps/tsumugi/core/TxtJa.java" "$out/gen/io/github/kobaaiapps/tsumugi/core/TxtEn.java" "$here/test/CoreTest.java" \
    "$here/test/VoipTest.java" \
    "$here/test/io/github/kobaaiapps/tsumugi/core/TestHook.java" "$here/test/io/github/kobaaiapps/tsumugi/core/TxtTest.java" "$here/test/LayoutsTest.java" \
    "$c/update/src/io/github/kobaaiapps/update/Update.java" "$c/update/test/UpdateTest.java" \
    "$c/update/src/io/github/kobaaiapps/update/Feedback.java" "$c/update/test/FeedbackTest.java" \
    "$c/style/src/io/github/kobaaiapps/style/Tokens.java" "$c/style/test/TokensTest.java" \
    "$c/style/src/io/github/kobaaiapps/style/Kit.java" "$c/style/test/KitTest.java" \
    "$c/style/src/io/github/kobaaiapps/style/BandLook.java" "$c/style/test/StatusBandTest.java"
# TLS の線の試験に使う、その場かぎりの証明書（試験の後は build/ ごと消してよい）
"$JAVA_HOME/bin/keytool" -genkeypair -keystore "$out/test.p12" -storetype PKCS12 -storepass testpass -keypass testpass \
    -alias t -keyalg EC -groupname secp256r1 -validity 2 -dname "CN=callbridge test" >/dev/null 2>&1
"$JAVA_HOME/bin/java" -cp "$out" CoreTest "$out/test.p12" testpass
# 受け手の自作の証明書を OpenSSL でも読めるか（中継 relay.py は OpenSSL で握手する）。openssl が無ければ飛ばす
if command -v openssl >/dev/null; then
    "$JAVA_HOME/bin/java" -cp "$out" CoreTest --selfcert "$out/self.der"
    if openssl x509 -inform DER -in "$out/self.der" -noout -subject 2>/dev/null | grep -q 'CN *= *Tsumugi'; then
        echo "ok   証明書: 自作の DER を OpenSSL でも読める"
    else
        echo "NG   証明書: 自作の DER を OpenSSL で読めない"; exit 1
    fi
fi
"$JAVA_HOME/bin/java" -cp "$out" VoipTest   # LINE の通話の取り次ぎの核（設計メモ（非公開））
"$JAVA_HOME/bin/java" -cp "$out" io.github.kobaaiapps.tsumugi.core.TxtTest   # 核の画面の字（字の置き場・英語・印の字・設計メモ（非公開） の 4）
"$JAVA_HOME/bin/java" -cp "$out" LayoutsTest "$here/res/raw/layouts.json"   # 並べ方の表（設計メモ（非公開） の 2）
# 0.5.11: 私たちの既定が 0.5.10 と同じ動きか（private/ は公開用の写しに載らない＝写しでは飛ぶ）
if [ -f "$here/private/PrivateTest.java" ]; then
    "$JAVA_HOME/bin/javac" -encoding UTF-8 -cp "$out" -d "$out" "$here/private/PrivateTest.java"
    "$JAVA_HOME/bin/java" -cp "$out" PrivateTest "$out/xml/network_security_config.xml"
    # PC の受け手と中継が私たちの既定を読んで 0.5.10 と同じ網を許すか（Python 3 がある台だけ）
    PY="${PYTHON:-python3}"
    if "$PY" -c "import sys" > /dev/null 2>&1; then
        (cd "$here/private" && "$PY" -m unittest -q test_private > "$out/private-py.txt" 2>&1) || { cat "$out/private-py.txt"; exit 1; }
        echo "私たちの既定の試験（PC と中継）: $(tail -1 "$out/private-py.txt")"
    else
        echo "飛ばす: 私たちの既定の試験（PC と中継・Python 3 が無い）"
    fi
else
    echo "飛ばす: 私たちの既定の試験（private/ が無い＝公開用の写し）"
fi
"$JAVA_HOME/bin/java" -cp "$out" UpdateTest
"$JAVA_HOME/bin/java" -cp "$out" FeedbackTest
"$JAVA_HOME/bin/java" -cp "$out" TokensTest
"$JAVA_HOME/bin/java" -cp "$out" KitTest
# 2026-12-18（つむぎの画面刷新）: 状態の帯の色の組（全テーマ×明暗×強さで字と地 4.5・枠 3.0・Android に頼らない所だけ）
band_css="$c/../中継サーバー/dashboard/scripts/ui/kit.css"; [ -f "$band_css" ] || band_css="$here/pc/ui/kit.css"; [ -f "$band_css" ] || band_css=""
"$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -cp "$out" StatusBandTest $band_css
# 回線の係（shell/・Android の上でしか動かない）の粗い見張り（監査 2026-11-23 で直した並び）
bash "$here/test/shell-check.sh"
# 2026-11-28: 画面の字の見張り（日本語の直書き・鍵の抜けと余り・引き方・設計メモ（非公開） の 4）
"$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$here/tools/I18nCheck.java" "$here"
