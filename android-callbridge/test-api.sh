#!/usr/bin/env bash
# 版の見張り: 組んだ classes の中で、最低の版（build.sh の MIN_SDK＝30・Android 11）より新しい Android の部品を呼んでいる所を探す。
# Gradle の lint の代わりの粗い見張り（Gradle を使わないので「新しい部品を古い電話で呼ぶと落ちて初めて分かる」を、組んだ後に止める）。
#   bash android-callbridge/build.sh && bash android-callbridge/test-api.sh      … 組むのと同じ台（JDK と android-sdk）
# 許すのは2か所だけ: recv/Ver.java（版で分ける呼び出しを集めた所＝中は if (SDK >= N) で分けてある）と
# shell/（回線の役＝Android 14 以上で Shizuku の係の中でしか動かさない）。それ以外に出たら終了 1。
# 見るのは javap -c -p の Methodref・InterfaceMethodref・Fieldref と型の参照（定数の String・int は組む時に埋め込まれるので見ない）。
set -euo pipefail
here="$(cd "$(dirname "$0")" && { pwd -W 2>/dev/null || pwd; })"
JAVA_HOME="${JAVA_HOME:-$HOME/opt/jdk}"
ANDROID_SDK="${ANDROID_SDK:-$HOME/android-sdk}"
PLATFORM="${CALLBRIDGE_PLATFORM:-android-36}"
MIN=$(sed -n 's/^MIN_SDK=\([0-9]*\).*/\1/p' "$here/build.sh")
api="$ANDROID_SDK/platforms/$PLATFORM/data/api-versions.xml"
classes="$here/build/classes"
[ -f "$api" ] || { echo "見つからない: $api" >&2; exit 1; }
[ -d "$classes" ] || { echo "先に build.sh で組む（$classes が無い）" >&2; exit 1; }
find "$classes" -name '*.class' -print0 | xargs -0 "$JAVA_HOME/bin/javap" -c -p > "$here/build/api-javap.txt"
python3 - "$api" "$MIN" "$here/build/api-javap.txt" <<'PY'
import re
import sys
import xml.etree.ElementTree as ET

api, mn, dump = sys.argv[1], int(sys.argv[2]), sys.argv[3]
cls, mem = {}, {}
for c in ET.parse(api).getroot().iter("class"):
    name = c.get("name")
    since = int(c.get("since", "1"))
    cls[name] = since
    for m in c:
        if m.tag in ("method", "field"):
            mem[(name, m.get("name"))] = int(m.get("since", str(since)))

ALLOW = ("io.github.kobaaiapps.tsumugi.recv.Ver", "io.github.kobaaiapps.tsumugi.shell.")
ref = re.compile(r"// (Method|InterfaceMethod|Field|class) ([\w/$]+)(?:\.([\w<>$]+):(\S+))?")
head = re.compile(r"(?:public |final |abstract |private |protected |static )*(?:class|interface) ([\w.$]+)")
cur, hits = None, set()
for line in open(dump, encoding="utf-8", errors="replace"):
    m = head.match(line)
    if m:
        cur = m.group(1)
        continue
    r = ref.search(line)
    if not r:
        continue
    kind, owner, name, desc = r.groups()
    if not owner.startswith("android/") or owner not in cls:
        continue
    since, what = cls[owner], owner
    if name:
        key = name if kind == "Field" else name + desc
        s2 = mem.get((owner, key))
        if s2 is None:   # 親の型で決まっている物（継いだ部品）は見ない＝粗い見張り
            continue
        since, what = max(since, s2), owner + "." + key
    if since > mn:
        hits.add((cur, what, since))

bad = 0
for c, w, s in sorted(hits):
    ok = c.startswith(ALLOW)
    bad += 0 if ok else 1
    print("%s  %-50s %s（%d）" % ("許す" if ok else "NG  ", c, w, s))
print("版の見張り: 最低の版 %d より新しい呼び出し %d 件（許す所の外 %d 件）" % (mn, len(hits), bad))
sys.exit(1 if bad else 0)
PY
