#!/usr/bin/env bash
# 回線の係（shell/・Android の上でしか動かない）の粗い見張り: 監査 2026-11-23 で直した並びが崩れていないかを、字の並びで見る。
# 動かして確かめる試験は実機・エミュレーター（test/emu）の仕事。ここは javac も要らない（bash と grep と awk だけ）。
#   bash android-callbridge/test/shell-check.sh [BridgeService.java の場所]
set -uo pipefail
here="$(cd "$(dirname "$0")/.." && pwd)"
bs="${1:-$here/src/io/github/kobaaiapps/tsumugi/shell/BridgeService.java}"
rg="${2:-$here/src/io/github/kobaaiapps/tsumugi/shell/RecGuard.java}"
fails=0
ok() { echo "ok   $1"; }
ng() { echo "NG   $1"; fails=$((fails + 1)); }
# 関数の本文（名前の行から、次の「@Override」か「/**」まで）の中で、a の行が b の行より前にあるか
first() { awk -v s="$2" -v p="$3" '!on && index($0, s) { on = 1 } on && index($0, p) { print NR; exit } on && NR > 1 && seen && (/@Override/ || /\/\*\*/) { exit } on { seen = 1 }' "$1"; }

# #1 線が切れた分だけ「そばで続けている」を見る
l=$(grep -n 'public void dropDial(final boolean byLost)' "$bs" | cut -d: -f1)
c=$(first "$bs" 'public void dropDial(final boolean byLost)' 'if (byLost && lostSeen')
[ -n "$l" ] && [ -n "$c" ] && [ $((c - l)) -lt 10 ] && ok "係: 発信だけ切る時、線が切れた分（byLost）の時だけ鍵・音の出口を見る（#1）" \
    || ng "係: dropDial が byLost を見ていない（#1）"

# #2 発信が出てから placed・dialStartMs を立てる
p=$(first "$bs" 'public void dial(final long ticket)' 'Dialer.place(')
n=$(first "$bs" 'public void dial(final long ticket)' 'if (how == null')
t=$(first "$bs" 'public void dial(final long ticket)' 'placed = true;')
d=$(first "$bs" 'public void dial(final long ticket)' 'dialStartMs = ')
[ -n "$p" ] && [ -n "$n" ] && [ -n "$t" ] && [ -n "$d" ] && [ "$t" -gt "$n" ] && [ "$d" -gt "$n" ] && [ "$n" -gt "$p" ] \
    && ok "係: 発信が出てから（how が null でない時だけ）placed と dialStartMs を立てる（#2）" \
    || ng "係: placed・dialStartMs を発信の前（か失敗の確かめの前）に立てている（#2）"

# #3 後始末は、次の着信が係を引き受けていたら戻さない（待たない）
g=$(first "$bs" 'public void guard()' 'guardOwner = this;')
gl=$(grep -n 'public void guard()' "$bs" | head -1 | cut -d: -f1)
w=$(first "$bs" 'public void audioStop()' 'guardOwner == this; k++) ShellEnv.sleep(100)')
r=$(first "$bs" 'public void audioStop()' 'RecGuard.restore()')
o=$(first "$bs" 'public void audioStop()' 'if (guardOwner != this)')
[ -n "$g" ] && [ -n "$gl" ] && [ $((g - gl)) -lt 5 ] && ok "係: guard でこの着信が係を外す役を引き受ける（#3）" || ng "係: guard が guardOwner を立てていない（#3）"
[ -n "$w" ] && [ -n "$o" ] && [ -n "$r" ] && [ "$w" -lt "$o" ] && [ "$o" -lt "$r" ] \
    && ok "係: 後始末は次の着信が引き受けたら待たずに戻さない・引き受けていなければ今まで通り戻す（#3）" \
    || ng "係: 後始末が次の着信を見ずに待って戻している（#3）"
grep -q 'if (held && writeLock()) return "off";' "$rg" && ok "係: 前の着信が外したまま渡した係は、次の着信が off として引き継ぐ（#3）" \
    || ng "係: 引き継いだ係を off と数えない（#3）"

# #7 受け手の見張りの目覚ましは、繋ぎ始めで止まった線を stall で閉じる（close に戻すと backoff に入らない）
if [ $# -eq 0 ]; then
    rs="$here/src/io/github/kobaaiapps/tsumugi/recv/RecvService.java"
    a=$(first "$rs" 'private void onAlarm()' '繋ぎ始めで止まっている＝閉じる')
    [ -n "$a" ] && sed -n "$((a + 1))p" "$rs" | grep -q 'r.stall();' && ok "受け手: 繋ぎ始めで止まった線は stall で閉じる（#7）" \
        || ng "受け手: 繋ぎ始めで止まった線を stall で閉じていない（#7）"
fi

# #5 DUMP で守る4つの受け口は、頭で送り主（shell・root の印）を見る（引数で係の場所を替えた時は見ない）
if [ $# -eq 0 ]; then
    for r in DoneReceiver DialReceiver QrTextReceiver recv/RecvTestReceiver; do
        f="$here/src/io/github/kobaaiapps/tsumugi/$r.java"
        a=$(first "$f" 'public void onReceive(' 'FromShell.ok(i.getFlags())')
        b=$(grep -n 'public void onReceive(' "$f" | head -1 | cut -d: -f1)
        [ -n "$a" ] && [ -n "$b" ] && [ $((a - b)) -eq 1 ] && ok "受け口: ${r##*/} は頭で送り主が shell・root かを見る（#5）" \
            || ng "受け口: ${r##*/} が送り主を見ていない（#5）"
    done
fi

# LINE の取り次ぎ（監査 2026-11-25）: 混ぜ場を外す前に LINE を切る（外してから続くと LINE が回線の電話のマイクで続き、周りの音が相手へ流れる）
if [ $# -eq 0 ]; then
    vc="$here/src/io/github/kobaaiapps/tsumugi/shell/VoipCall.java"
    sh="$here/src/io/github/kobaaiapps/tsumugi/Shell.java"
    ls="$here/src/io/github/kobaaiapps/tsumugi/LineSpy.java"
    a=$(first "$vc" 'public void audioStop()' 'cutBeforeUnbridge();'); b=$(first "$vc" 'public void audioStop()' 'a.stop(')
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] && ok "LINE: 後始末は混ぜ場を外す前に［終了］を押す（L1）" || ng "LINE: 後始末が LINE を切らずに混ぜ場を外す（L1）"
    a=$(first "$bs" 'private String spy(String on)' 'v.offNow();'); b=$(first "$bs" 'private String spy(String on)' 'VoipNotes.clear();')
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] && ok "LINE: ⚙ で切った時は取り次ぎ中の LINE を終えてから控えを消す（L2）" || ng "LINE: ⚙ で切ると控えだけ消す（L2）"
    a=$(first "$sh" 'public void onBinderReceived()' 'if (hold(app))'); b=$(first "$sh" 'public void onBinderReceived()' 'Shizuku.bindUserService(')
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] && ok "LINE: 通話中は版の違う係を結ばない（L3）" || ng "LINE: 通話中でも版の違う係を結ぶ（L3）"
    a=$(first "$ls" 'public void onListenerConnected()' 'if (all == null) return;'); b=$(first "$ls" 'public void onListenerConnected()' 'SENT.clear();')
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] && ok "LINE: 見張りは一覧を読めた時だけ控えを作り直す（L4）" || ng "LINE: 一覧を読めなくても控えを消す（L4）"
    a=$(first "$vc" 'private void watchdog()' 'lastGasp('); b=$(first "$vc" 'private void watchdog()' 'RecGuard.restore(true);')   # 0.5.8: 一本化の間も戻す形
    c=$(grep -n 'v.lastGasp("思わぬ失敗")' "$bs" | cut -d: -f1); d=$(grep -n '思わぬ失敗で終わる' "$bs" | cut -d: -f1)
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] && [ -n "$c" ] && [ -n "$d" ] && [ $((c - d)) -lt 4 ] \
        && ok "LINE: 係が落ちる前（固まった・思わぬ例外）に［終了］を送る（L5）" || ng "LINE: 係が落ちる前に LINE を切らない（L5）"
    # 再検査: ⚙ を切る時は係の答えの後で見張りを止める（先に止めると「消えた」が届かず、切れたのを確かめられない）
    # apply の中は無名の型の @Override を含む＝first ではなく apply の頭から local の定めまでの行で探す
    # 0.5.14: apply は行ごと（id）の形が本体（LINE だけの apply はそれを呼ぶだけ）
    s=$(grep -n 'static void apply(Context ctx, final String id' "$ls" | cut -d: -f1); e=$(grep -n 'private static void local(' "$ls" | cut -d: -f1)
    at() { [ -n "$s" ] && [ -n "$e" ] && awk -v s="$s" -v e="$e" -v p="$1" 'NR > s && NR < e && index($0, p) { print NR; exit }' "$ls"; }
    a=$(at 'if (on) local(c, id, true);'); b=$(at 'Shell.bind(c, 8000'); t=$(at 'Shell.call(b, BridgeService.T_SPY')
    o=$([ -n "$t" ] && awk -v s="$t" 'NR > s && NR < s + 8 && index($0, "if (!on) local(c, id, false);") { print NR; exit }' "$ls")
    [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ] && [ -n "$o" ] && ok "LINE: ⚙ を切る時は係が LINE を切り終えてから見張りを止める（L6）" \
        || ng "LINE: ⚙ を切る時に係の答えより先に見張りを止める（L6）"
    # 3巡目: 落ちる直前に呼ぶ lastGasp は Session の鍵（synchronized）を取らない＝鍵を持ったまま固まった時も落ちられる
    g=$(awk '/void lastGasp\(/ { on = 1 } on && /\/\*\*/ { exit } on' "$vc")
    [ -n "$g" ] && ! printf '%s\n' "$g" | grep -q 'session\.' && ok "LINE: 落ちる直前の［終了］は Session の鍵を取らない（L7）" \
        || ng "LINE: lastGasp が Session の鍵を取る（固まった時に落ちられない）（L7）"
fi

# 0.5.8: 録音の一本化（keep）の間も、係が終わる・思わぬ失敗の時は録音アプリとカメラを戻す（R1）。通話の終わりの後始末は keep に従う（R2）
cg="$here/src/io/github/kobaaiapps/tsumugi/shell/CamGuard.java"
h=$(awk '/setDefaultUncaughtExceptionHandler/ { on = 1 } on && /halt\(1\)/ { print; exit } on' "$bs")
k=$(awk '/addShutdownHook/ { on = 1 } on && /\}\)\);/ { print; exit } on' "$bs")
printf '%s\n' "$h" | grep -q 'RecGuard.restore(true)' && printf '%s\n' "$h" | grep -q 'CamGuard.restore(' \
    && printf '%s\n' "$k" | grep -q 'RecGuard.restore(true)' && printf '%s\n' "$k" | grep -q 'CamGuard.restore(' \
    && ok "係: 思わぬ失敗・終わる時は一本化の間も録音アプリとカメラを戻す（R1）" || ng "係: 思わぬ失敗・終わる時に戻さない（R1）"
vcf="$here/src/io/github/kobaaiapps/tsumugi/shell/VoipCall.java"
[ "$(grep -c 'RecGuard.restore()' "$bs")" -ge 1 ] && grep -q 'r.equals("kept")' "$bs" \
    && [ "$(grep -c 'RecGuard.restore()' "$vcf")" -ge 1 ] && grep -q 'r.equals("kept")' "$vcf" \
    && ok "係: 通話の終わりの後始末（SIM・LINE）は一本化（kept）を見る（R2）" || ng "係: 通話の終わりの後始末が kept を見ていない（R2）"
# 0.5.8 監査1巡目: keep は外せた時だけ（take）立て、戻す時（give）に降ろす（外せていないのに後始末が戻さなくなる道を作らない）（R4）
ra="$here/src/io/github/kobaaiapps/tsumugi/shell/RecAll.java"
body() { awk -v p="$2" 'index($0, p) { on = 1 } on && /^    }/ { print; exit } on' "$1"; }
s=$(body "$ra" 'void set(boolean yes)'); t=$(body "$ra" 'private void take()'); g=$(body "$ra" 'private void give(String why)')
printf '%s\n' "$s" | grep -q 'RecGuard.keep(' && ng "RecAll: set が keep を立てている（R4）" \
    || { printf '%s\n' "$t" | grep -q 'RecGuard.keep(armed)' && printf '%s\n' "$g" | grep -q 'RecGuard.keep(false)' \
    && ok "RecAll: keep は外せた時だけ（take の中）・戻す時（give の中）に降ろす（R4）" || ng "RecAll: keep の上げ下げが take・give の中に無い（R4）"; }
# 0.5.8 監査2巡目: 録音アプリの係を外す・戻す（RecGuard の hold・restore）は見回りの糸だけ＝worker の仕事（close・録り始め）から呼ばない（R6）
c=$(body "$ra" 'private void close(final Rec r')
printf '%s\n' "$c" | grep -qE 'RecGuard\.(hold|restore)|give\(' && ng "RecAll: 閉じる仕事（worker）が録音アプリの係を触る（R6）" \
    || ok "RecAll: 閉じる仕事は録音アプリの係を触らない（fallBack で頼むだけ）（R6）"
# 0.5.8 監査1巡目: カメラの守りは、戻すのに失敗しても「かけている」を降ろす（見回りが戻し直せる）（R5）
r=$(awk '/static String restore\(String why\)/ { on = 1 } on && /^    }/ { print; exit } on' "$cg")
printf '%s\n' "$r" | grep -q 'on = false;' && ok "カメラ: 戻す時はまず「かけている」を降ろす（R5）" || ng "カメラ: 戻せない時に on が残る（R5）"
# カメラの守り: 控えを書いてから ignore（落ちても戻せる）・戻せなければ控えを残す（R3）
if [ -f "$cg" ]; then
    w=$(first "$cg" 'static String take(' 'Keep.write(NOTE'); i=$(first "$cg" 'static String take(' '"ignore");')
    [ -n "$w" ] && [ -n "$i" ] && [ "$w" -lt "$i" ] && ok "カメラ: 元の値を控えてから止める（R3）" || ng "カメラ: 控える前に止めている（R3）"
fi

if [ "$fails" -gt 0 ]; then echo "係の見張り: $fails 件落ちた"; exit 1; fi
echo "係の見張り: 全部通った"
