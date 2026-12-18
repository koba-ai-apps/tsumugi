#!/usr/bin/env bash
# 2026-11-28: 画面の字の表を書く tools/TxtGen.java が、aapt2 と食い違う書き方・日本語と英語の食い違いで止まるか（設計メモ（非公開） の 4）。
# 一時の置き場（build/test/txtgen）に小さな strings.xml の組を作って流す。JDK だけ。
set -euo pipefail
here="$(cd "$(dirname "$0")/.." && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
T="$here/build/test/txtgen"
n=0
put() {   # put <values-ja の string の行> <values の string の行>
    rm -rf "$T" && mkdir -p "$T/res/values" "$T/res/values-ja" "$T/gen"
    printf '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n%s\n</resources>\n' "$1" > "$T/res/values-ja/strings.xml"
    printf '<?xml version="1.0" encoding="utf-8"?>\n<resources>\n%s\n</resources>\n' "$2" > "$T/res/values/strings.xml"
}
want() {   # want ok|ng <名前>
    if "$JAVA_HOME/bin/java" -Dfile.encoding=UTF-8 -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 "$here/tools/TxtGen.java" "$T/res" "$T/gen" > "$T/out" 2>&1; then got=ok; else got=ng; fi
    if [ "$got" != "$1" ]; then echo "NG   TxtGen: $2（$1 のはずが $got）"; cat "$T/out"; exit 1; fi
    n=$((n + 1))
}
put '<string name="a">着信 %1$s から %2$d 台</string>' '<string name="a">Call %1$s on %2$d</string>'; want ok "正しい組"
grep -q 'M.put("a"' "$T/gen/io/github/kobaaiapps/tsumugi/core/TxtJa.java" || { echo "NG   TxtGen: TxtJa に鍵が無い"; exit 1; }
put '<string name="a">あ</string>' '<string name="b">b</string>'; want ng "鍵が食い違う"
put '<string name="a">%1$s と %2$s</string>' '<string name="a">%1$s</string>'; want ng "差し込みの数が違う"
put '<string name="a">%1$d 台</string>' '<string name="a">%1$s devices</string>'; want ng "差し込みの型が違う"
put '<string name="a">%s と %s</string>' '<string name="a">%s and %s</string>'; want ng "差し込みが2つで番号なし"
put '<string name="a">あ</string>' "<string name=\"a\">it's</string>"; want ng "逃がしていない '"
put '<string name="a">あ</string>' "<string name=\"a\">it\\'s</string>"; want ok "逃がした '"
put '<string name="a">あ</string>' '<string name="a">"quoted"</string>'; want ng "逃がしていない \""
put '<string name="a">@あ</string>' '<string name="a">@a</string>'; want ng "頭が @"
put '<string name="a"> あ</string>' '<string name="a">a</string>'; want ng "頭に空白"
put '<string name="a">あ  い</string>' '<string name="a">a</string>'; want ng "空白が2つ"
put '<string name="a">100%</string>' '<string name="a">100%</string>'; want ng "差し込みの無い字に %"
put '<string name="a">あ</string>' '<string name="a">日本</string>'; want ng "英語に日本語"
put '<string name="a">あ\t</string>' '<string name="a">a</string>'; want ng "使えない逃がし"
put '<string name="a">あ<b>い</b></string>' '<string name="a">a</string>'; want ng "中に要素"
put '<string name="A">あ</string>' '<string name="A">a</string>'; want ng "鍵の形"
put '<string name="a">%1$d%% 残り</string>' '<string name="a">%1$d%% left</string>'; want ok "差し込みと %%"
put '<string name="a">%1$s と %3$s</string>' '<string name="a">%1$s and %3$s</string>'; want ng "差し込みの番号が飛ぶ"
put '<string name="a">%2$s だけ</string>' '<string name="a">only %2$s</string>'; want ng "差し込みが 2 から"
put '<string name="a">%2$s の %1$s</string>' '<string name="a">%1$s of %2$s</string>'; want ok "番号の順の入れ替え"
put '<string name="a">あ</string>' '<string name="a">a、b</string>'; want ng "英語に全角の読点"
put '<string name="a">あ</string>' '<string name="a">a　b</string>'; want ng "英語に全角の空白"
rm -rf "$T"
echo "ok   TxtGen の書き方の見張り: $n 場面"
