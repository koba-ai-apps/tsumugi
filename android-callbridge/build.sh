#!/usr/bin/env bash
# 「つむぎ」（Tsumugi）の APK を Gradle 無しで組み立てる（通信は要らない）。
# アプリの名前と印（res/values/brand.xml・res/values-ja/brand.xml・res/drawable/ic_launcher.xml）は brand.json から python pc/brand.py android で書き出した物。
# 画面の字は res/values/strings.xml（英語）と res/values-ja/strings.xml（日本語）＝手で書く。txtgen.sh が書き方と鍵を確かめ、核の日本語の表（TxtJa）を書く。
#   bash android-callbridge/build.sh [鍵の置き場所]        … 組むのは JDK と android-sdk のある台
# 道具: JAVA_HOME（既定 ~/opt/jdk・JDK 17 以上）・ANDROID_SDK（既定 ~/android-sdk・platforms/android-36 と build-tools/36.0.0）。
# 鍵: 引数か CALLBRIDGE_KEYSTORE（既定 ~/.config/android-callbridge/callbridge.keystore）。無ければ作る。
#     同じ鍵で署名しないと端末の上で「上書きの入れ直し」ができない（新しい版の取り込みも同じ鍵か確かめる）＝作った鍵は消さない。
# 入れる部品（中身をそのまま apk へ）: libs/shizuku-*.jar（Shizuku の係を使う・MIT）・libs/zxing-core-3.5.3.jar（QR を読む・Apache-2.0）。
# 0.5.11: 組む時の既定（許す網・受け手の中継・新しい版の配り口）は defaults.sh が private/defaults.properties から書き出す（公開用の写しには載らない）。
#   private が無い・値が空なら止まる。公開の組み方は CALLBRIDGE_PUBLIC=1（か公開用の写しの中）＝網は同じ Wi-Fi の網・中継なし・更新の係は切。
#   組み終わりに、公開用の写しが崩れていないかの確かめ（私たちのリポジトリだけ）を打つ。駄目でも組み立ては止めず、目立つ知らせを出す。
# できる物: android-callbridge/build/callbridge.apk
set -euo pipefail

# Windows の Git Bash でも組めるよう、住所は C:/… の形（pwd -W）にする＝javac が @sources.txt の中を読めるように
here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
ANDROID_SDK="${ANDROID_SDK:-$HOME/android-sdk}"
PLATFORM="${CALLBRIDGE_PLATFORM:-android-36}"
BUILD_TOOLS="${CALLBRIDGE_BUILD_TOOLS:-36.0.0}"
KEYSTORE="${1:-${CALLBRIDGE_KEYSTORE:-$HOME/.config/android-callbridge/callbridge.keystore}}"
# 端末に入れるための署名だけに使う鍵の合言葉。0.5.11: 私たちの既定は private/sign.properties の key.pass（写しに載せない・
# 中継へ写す defaults.properties とは分ける）・無ければ（公開の組み方）tsumugi-debug（その人がその場で作る鍵の物）。環境の CALLBRIDGE_KEY_PASS が先。
KEY_PASS="${CALLBRIDGE_KEY_PASS:-}"
if [ -z "$KEY_PASS" ] && [ -f "$here/private/sign.properties" ]; then
    KEY_PASS="$(sed -n 's/^[[:space:]]*key\.pass[[:space:]]*=[[:space:]]*//p' "$here/private/sign.properties" | tr -d '\r' | sed 's/[[:space:]]*$//' | tail -1)"
fi
KEY_PASS="${KEY_PASS:-tsumugi-debug}"
KEY_ALIAS=callbridge

MIN_SDK=30      # 受け手の役は Android 11 から。回線の役は 14 以上（通話の音の出し入れに AudioTrack.Builder.setContext）＝画面が役を分ける。
                # 版で分ける呼び出しは recv/Ver.java に集める（Gradle の検査が無い＝新しい部品を古い電話で呼ぶと落ちて初めて分かる）
TARGET_SDK=34
# 版を上げる時はこの2行の既定を書き換える（環境の CALLBRIDGE_VERSION_CODE・CALLBRIDGE_VERSION_NAME で一時に替えてもよい）
VERSION_CODE="${CALLBRIDGE_VERSION_CODE:-33}"
# ★版の名前は「数字.数字」か「数字.数字.数字」だけ（配り口と android-common の Update.java が英字を断る＝0.4b は配れなかった・11/25）
VERSION_NAME="${CALLBRIDGE_VERSION_NAME:-1.0.0}"
# 0.5.9: 試験用に組む（CALLBRIDGE_TEST=1）＝試験の口（回線の居場所・直の口の網）が効く版。版の名前の後ろに -test が付く
# ＝配る台本（android-common/publish-apk.sh）は版の名前を数字だけで読むので、この apk は読めずに断る（試験の版を配らない）。エミュレーターだけで使う。
TEST_BUILD=false
if [ "${CALLBRIDGE_TEST:-}" = 1 ]; then TEST_BUILD=true; VERSION_NAME="$VERSION_NAME-test"; fi
# 0.5.11: 公開の組み方（defaults.sh と同じ見分け）は版の名前の後ろに -public＝配る台本が断る（ほかの利用者の電話へ中継なし・更新の係は切の版を配らない）
if [ "${CALLBRIDGE_PUBLIC:-}" = 1 ] || { [ ! -f "$here/private/defaults.properties" ] && [ -f "$here/../.baton-public-copy" ]; }; then
    VERSION_NAME="$VERSION_NAME-public"
fi
COMMON="$here/../android-common/update/src"   # 新しい版・直してほしい
STYLE="$here/../android-common/style/src"     # 字と色（Tokens・UdFont）・開き方（Kit・Sheet・Press・Note）
ZXING="$here/libs/zxing-core-3.5.3.jar"   # QR を読む（0.5.11: 公開用の写しは libs/ に置く）
for d in "$COMMON" "$STYLE"; do [ -d "$d" ] || { echo "見つからない: $d（android-common も一緒に写す）" >&2; exit 1; }; done
[ -f "$ZXING" ] || { echo "見つからない: $ZXING（libs/ に zxing-core-3.5.3.jar を置く）" >&2; exit 1; }
LIBS=("$here"/libs/shizuku-aidl-13.1.5.jar "$here"/libs/shizuku-api-13.1.5.jar "$here"/libs/shizuku-provider-13.1.5.jar
      "$here"/libs/shizuku-shared-13.1.5.jar "$ZXING")
for f in "${LIBS[@]}"; do [ -f "$f" ] || { echo "見つからない: $f" >&2; exit 1; }; done

jar="$ANDROID_SDK/platforms/$PLATFORM/android.jar"
bt="$ANDROID_SDK/build-tools/$BUILD_TOOLS"
bat=""; [ -e "$bt/d8.bat" ] && bat=".bat"   # Windows の build-tools は d8・apksigner が .bat
D8="$bt/d8$bat"; APKSIGNER="$bt/apksigner$bat"
# core-lambda-stubs.jar＝ラムダ（() -> …）を javac が組むための型だけの部品（build-tools に入っている・d8 が普通のクラスに直す）
for f in "$JAVA_HOME/bin/javac" "$JAVA_HOME/bin/keytool" "$jar" "$bt/aapt2" "$D8" "$bt/zipalign" "$APKSIGNER" "$bt/core-lambda-stubs.jar"; do
    [ -e "$f" ] || { echo "見つからない: $f（JAVA_HOME・ANDROID_SDK を確かめる）" >&2; exit 1; }
done
export JAVA_HOME PATH="$JAVA_HOME/bin:$PATH"
sep=":"; [ -n "$bat" ] && sep=";"
cp="$jar"; for f in "${LIBS[@]}"; do cp="$cp$sep$f"; done

out="$here/build"
rm -rf "$out/res" "$out/res-src" "$out/gen" "$out/classes" "$out/dex" "$out"/*.apk
mkdir -p "$out/res" "$out/gen" "$out/classes" "$out/dex"

echo "== 0/6 組む時の既定（defaults.sh）"
cp -r "$here/res" "$out/res-src"   # network_security_config.xml だけ既定から書いた物に替える（res/ の物は公開の組み方の物）
bash "$here/defaults.sh" "$out/gen" "$out/res-src/xml"
bash "$here/txtgen.sh" "$out/gen"   # 画面の字の書き方・日本語と英語の鍵を確かめ、核の日本語の表（core/TxtJa）を書く

echo "== 1/6 aapt2 compile（res）"
"$bt/aapt2" compile --dir "$out/res-src" -o "$out/res/res.zip"
"$bt/aapt2" compile --dir "$STYLE/../res" -o "$out/res/style.zip"   # 書体 BIZ UDPGothic と OFL（android-common/style/res）

echo "== 2/6 aapt2 link（AndroidManifest・R.java）"
"$bt/aapt2" link -I "$jar" \
    --manifest "$here/AndroidManifest.xml" \
    --min-sdk-version "$MIN_SDK" --target-sdk-version "$TARGET_SDK" \
    --version-code "$VERSION_CODE" --version-name "$VERSION_NAME" \
    --java "$out/gen" \
    -o "$out/unsigned.apk" "$out/res/res.zip" "$out/res/style.zip"

echo "== 3/6 javac"
mkdir -p "$out/gen/io/github/kobaaiapps/tsumugi"
printf '%s\n' "package io.github.kobaaiapps.tsumugi;" "" "/** build.sh が書く（0.5.9）: 試験用に組んだ版か（CALLBRIDGE_TEST=1）。試験の口はこれが true の時だけ効く。 */" \
    "public final class TestBuild {" "    private TestBuild() { }" "" "    public static final boolean ON = $TEST_BUILD;" "}" > "$out/gen/io/github/kobaaiapps/tsumugi/TestBuild.java"
$TEST_BUILD && echo "   （試験用に組む: 版の名前 $VERSION_NAME・配れない）"
find "$here/src" "$COMMON" "$STYLE" "$out/gen" -name '*.java' > "$out/sources.txt"
"$JAVA_HOME/bin/javac" -encoding UTF-8 -source 8 -target 8 -Xlint:-options -Xlint:-deprecation \
    -bootclasspath "$jar$sep$bt/core-lambda-stubs.jar" -classpath "$cp" \
    -d "$out/classes" @"$out/sources.txt"

echo "== 4/6 d8"
"$JAVA_HOME/bin/jar" cf "$out/classes.jar" -C "$out/classes" .
"$D8" --release --min-api "$MIN_SDK" --lib "$jar" --output "$out/dex" "$out/classes.jar" "${LIBS[@]}"
if command -v zip >/dev/null; then
    (cd "$out/dex" && zip -q -X "$out/unsigned.apk" classes.dex)
else   # Git Bash には zip が無い＝JDK の jar で足す（0＝縮めない・M＝MANIFEST を作らない）
    "$JAVA_HOME/bin/jar" uf0M "$out/unsigned.apk" -C "$out/dex" classes.dex
fi

echo "== 5/6 zipalign"
"$bt/zipalign" -f -p 4 "$out/unsigned.apk" "$out/aligned.apk"

echo "== 6/6 apksigner"
if [ ! -f "$KEYSTORE" ]; then
    echo "鍵が無いので作る: $KEYSTORE"
    mkdir -p "$(dirname "$KEYSTORE")"
    chmod 700 "$(dirname "$KEYSTORE")"
    "$JAVA_HOME/bin/keytool" -genkeypair -keystore "$KEYSTORE" -storetype PKCS12 \
        -storepass "$KEY_PASS" -keypass "$KEY_PASS" -alias "$KEY_ALIAS" \
        -keyalg RSA -keysize 2048 -validity 10000 \
        -dname "CN=Tsumugi" >/dev/null
fi
"$APKSIGNER" sign --ks "$KEYSTORE" --ks-pass "pass:$KEY_PASS" --ks-key-alias "$KEY_ALIAS" \
    --min-sdk-version "$MIN_SDK" --out "$out/callbridge.apk" "$out/aligned.apk"
"$APKSIGNER" verify "$out/callbridge.apk"
rm -f "$out/unsigned.apk" "$out/aligned.apk" "$out/callbridge.apk.idsig"

echo "できた: $out/callbridge.apk（$(stat -c %s "$out/callbridge.apk" 2>/dev/null || wc -c < "$out/callbridge.apk" | tr -d ' ') バイト）"

