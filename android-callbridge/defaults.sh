#!/usr/bin/env bash
# 0.5.11: 組む時の既定（許す網・受け手の中継・新しい版の配り口）を書き出す。build.sh・test.sh・test-both.sh・test-relay.sh が呼ぶ。
#   bash android-callbridge/defaults.sh <gen の置き場> [<network_security_config.xml を書く置き場>]
# 書く物: <gen>/io/github/kobaaiapps/tsumugi/core/Defaults.java（core/Nets・recv/Recv・画面が読む定数）と、2つ目の引数があれば
#   その下の network_security_config.xml（http を許すのは配り口の住所だけ・無ければ http は全部断る）。
# どちらの既定か:
#   私たちの組み方＝private/defaults.properties（公開用の写しには載らない）を読む。
#   公開の組み方＝CALLBRIDGE_PUBLIC=1、または private が無く公開用の写しの中（写しの根に .baton-public-copy がある）。
#     網は "wifi"（今繋いでいる Wi-Fi と同じ網＝私用の網の /24・と Tailscale）・中継なし・更新の係は切。
#   どちらでもない（私たちのリポジトリで private が無い）・値が空・形が違う＝終了 1（止める。入れ忘れて組むと受信端末が中継を失う）。
# 値の形（private/defaults.properties の頭書き）: lan.nets＝CIDR[=名前] の「,」区切り（私用の網の中・/16〜/30）か wifi・
#   relay.hosts＝住所の「,」区切り（許す網か Tailscale・6 個まで）か -（無し）・update.hosts＝http://住所:口 の「,」区切りか -（切）。
#   省ける物（無ければ off）: rec.default＝on|off（通話の録音の既定。on でも使う人は ⚙ で切れる）・
#   test.receivers＝on|off（on の時だけ、試験用に組んでいない版でも adb からの試験の受け口が通る＝エミュレーターの通し用。公開の組み方では使わない）。
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
gen="${1:?gen の置き場}"
xmlout="${2:-}"
props="$here/private/defaults.properties"

die() { echo "defaults.sh: $*" >&2; exit 1; }

if [ "${CALLBRIDGE_PUBLIC:-}" = 1 ] || { [ ! -f "$props" ] && [ -f "$here/../.baton-public-copy" ]; }; then
    PUBLIC=true; lan="wifi"; relay="-"; update="-"; rec="off"; testrx="off"
else
    [ -f "$props" ] || die "private/defaults.properties が無い（私たちの組み方の既定・公開の組み方で組むなら CALLBRIDGE_PUBLIC=1）"
    PUBLIC=false
    get() { sed -n "s/^[[:space:]]*$1[[:space:]]*=[[:space:]]*//p" "$props" | tail -1 | tr -d '\r' | sed 's/[[:space:]]*$//'; }
    lan="$(get lan.nets)"; relay="$(get relay.hosts)"; update="$(get update.hosts)"
    rec="$(get rec.default)"; testrx="$(get test.receivers)"   # 省ける（無ければ off）
    : "${rec:=off}" "${testrx:=off}"
    [ "$rec" = on ] || [ "$rec" = off ] || die "rec.default は on か off（$rec）"
    [ "$testrx" = on ] || [ "$testrx" = off ] || die "test.receivers は on か off（$testrx）"
    [ -n "$lan" ] || die "lan.nets が空（private/defaults.properties）"
    [ -n "$relay" ] || die "relay.hosts が空（無しにするなら -）"
    [ -n "$update" ] || die "update.hosts が空（切にするなら -）"
fi

# IPv4 の字を数に（形が違えば空）。0 始まりの桁・256 以上は断る（core/Nets と同じ）。
ip2n() {
    local s="$1" a b c d
    [[ "$s" =~ ^(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})\.(0|[1-9][0-9]{0,2})$ ]] || return 1
    a=${BASH_REMATCH[1]}; b=${BASH_REMATCH[2]}; c=${BASH_REMATCH[3]}; d=${BASH_REMATCH[4]}
    [ "$a" -le 255 ] && [ "$b" -le 255 ] && [ "$c" -le 255 ] && [ "$d" -le 255 ] || return 1
    echo $(( (a << 24) | (b << 16) | (c << 8) | d ))
}
inside() { local n=$1 base=$2 len=$3; [ $(( (n ^ base) >> (32 - len) )) -eq 0 ]; }   # n が base/len の中か
private_net() { local n=$1; inside "$n" $((10 << 24)) 8 || inside "$n" $(((172 << 24) | (16 << 16))) 12 || inside "$n" $(((192 << 24) | (168 << 16))) 16; }
is_ts() { local n; n=$(ip2n "$1") || return 1; inside "$n" $(((100 << 24) | (64 << 16))) 10; }

bases=(); lens=()
if [ "$lan" != wifi ]; then
    IFS=',' read -r -a parts <<< "$lan"
    [ "${#parts[@]}" -ge 1 ] && [ "${#parts[@]}" -le 8 ] || die "lan.nets は 1〜8 個"
    for p in "${parts[@]}"; do
        [[ "$p" =~ ^([0-9.]+)/([0-9]{1,2})(=([^,=\"\\]{1,16}))?$ ]] || die "lan.nets の形が違う: $p（a.b.c.d/n か a.b.c.d/n=名前）"
        b=$(ip2n "${BASH_REMATCH[1]}") || die "lan.nets の住所が違う: $p"
        len=$((10#${BASH_REMATCH[2]}))
        [ "$len" -ge 16 ] && [ "$len" -le 30 ] || die "lan.nets の長さは /16〜/30: $p（/16 より広い網は許さない）"
        [ $(( b & ((1 << (32 - len)) - 1) )) -eq 0 ] || die "lan.nets の住所が網の頭でない: $p"
        private_net "$b" && private_net $(( b | ((1 << (32 - len)) - 1) )) || die "lan.nets は私用の網（10/8・172.16/12・192.168/16）の中だけ: $p"
        bases+=("$b"); lens+=("$len")
    done
fi
lan_ok() {   # 許す網の LAN の住所か（.0・.255 は入れない＝core/Nets.lan と同じ）
    local n; n=$(ip2n "$1") || return 1
    [ $((n & 255)) -ne 0 ] && [ $((n & 255)) -ne 255 ] || return 1
    if [ "$lan" = wifi ]; then private_net "$n"; return; fi
    local i; for i in "${!bases[@]}"; do inside "$n" "${bases[$i]}" "${lens[$i]}" && return 0; done
    return 1
}

jrelay=""; nrelay=0
if [ "$relay" != - ]; then
    IFS=',' read -r -a hs <<< "$relay"
    for h in "${hs[@]}"; do
        lan_ok "$h" || is_ts "$h" || die "relay.hosts に許す網の外の住所: $h"
        jrelay+="${jrelay:+, }\"$h\""; nrelay=$((nrelay + 1))
    done
    [ "$nrelay" -ge 1 ] && [ "$nrelay" -le 6 ] || die "relay.hosts は 1〜6 個"
fi
jupdate=""; domains=()
if [ "$update" != - ]; then
    IFS=',' read -r -a us <<< "$update"
    for u in "${us[@]}"; do
        [[ "$u" =~ ^http://([0-9.]+):([1-9][0-9]{0,4})$ ]] || die "update.hosts の形が違う: $u（http://住所:口）"
        h=${BASH_REMATCH[1]}
        [ "${BASH_REMATCH[2]}" -le 65535 ] || die "update.hosts の口が違う: $u"
        lan_ok "$h" || is_ts "$h" || die "update.hosts に許す網の外の住所: $u"
        jupdate+="${jupdate:+, }\"$u\""; domains+=("$h")
    done
fi

mkdir -p "$gen/io/github/kobaaiapps/tsumugi/core"
{
    echo "package io.github.kobaaiapps.tsumugi.core;"
    echo ""
    echo "/** defaults.sh が書く（0.5.11）: 組む時の既定。私たちの組み方は private/defaults.properties から・公開の組み方は空（網は wifi）。 */"
    echo "public final class Defaults {"
    echo "    private Defaults() { }"
    echo ""
    echo "    public static final boolean PUBLIC = $PUBLIC;"
    echo "    /** 通話の録音の既定（通話を録る・受け手に繋がった通話を録る）。private/defaults.properties の rec.default が on の時だけ true（無い・公開の組み方は false）。 */"
    echo "    public static final boolean REC_DEFAULT = $([ "$rec" = on ] && echo true || echo false);"
    echo "    /** 試験用に組んでいない版でも adb からの試験の受け口（QrTextReceiver・RecvTestReceiver）を通すか。test.receivers が on の時だけ true（無い・公開の組み方は false）。 */"
    echo "    public static final boolean TEST_RECEIVERS = $([ "$testrx" = on ] && echo true || echo false);"
    echo "    public static final String LAN_NETS = \"$lan\";"
    echo "    public static final String[] RELAY_HOSTS = {$jrelay};"
    echo "    public static final String[] UPDATE_HOSTS = {$jupdate};"
    echo "}"
} > "$gen/io/github/kobaaiapps/tsumugi/core/Defaults.java"

if [ -n "$xmlout" ]; then
    mkdir -p "$xmlout"
    {
        echo '<?xml version="1.0" encoding="utf-8"?>'
        echo '<!-- defaults.sh が書く（0.5.11）: http を許すのは配り口（update.hosts）の住所だけ・無ければ http は全部断る。PC・中継へは TLS（証明書の指紋留め） -->'
        echo '<network-security-config>'
        echo '    <base-config cleartextTrafficPermitted="false" />'
        if [ "${#domains[@]}" -gt 0 ]; then
            echo '    <domain-config cleartextTrafficPermitted="true">'
            for d in "${domains[@]}"; do echo "        <domain includeSubdomains=\"false\">$d</domain>"; done
            echo '    </domain-config>'
        fi
        echo '</network-security-config>'
    } > "$xmlout/network_security_config.xml"
fi

if $PUBLIC; then
    echo "   （既定: 公開の組み方＝網は今の Wi-Fi と同じ網と Tailscale・中継なし・更新の係は切）"
else
    echo "   （既定: 私たちの組み方＝private/defaults.properties・中継 $nrelay 個・配り口 ${#domains[@]} 個）"
fi
