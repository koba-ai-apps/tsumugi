# つむぎ（Tsumugi）

[日本語](#日本語) ・ [English](#english)

<img src="docs/tsumugi-ringing.png" alt="スマホにかかってきた電話が、別のスマホと PC で同時に鳴っている見本の画面">

親機にかかってきた電話が、受信端末（左）と PC（右）で同時に鳴っている所 ／ An incoming call ringing on a handset (left) and a PC (right) at the same time

<img src="docs/tsumugi-talking.png" alt="受信端末で出て話している見本の画面。PC は待ち受けに戻っている">

受信端末で出て話している所。PC は待ち受けに戻り、履歴に残ります ／ Answered on the handset; the PC goes back to standby and logs the call

（見本の画面です。名前と番号は架空です ／ Sample screens with made-up names and numbers）

## 日本語

つむぎは、Android の電話（**親機**）にかかってきた着信を、同じ Wi-Fi や Tailscale の中にある **PC** や **別の Android（受信端末）** でも鳴らし、
そこで出て話せるようにするアプリです。最初に出た1台がつながり、ほかは鳴り止みます。PC と受信端末を合わせて、画面では「接続先」と呼びます。

### 特徴
- **親機が手元に無くても出られる**: 家や職場の PC（Windows）や、別の Android で出て話せます。
- **作り手のサーバーを通らない**: 声は同じネットワーク（Wi-Fi・Tailscale）の中だけを通ります。Android の受信端末を使う時だけ、自分で動かす小さな中継が要ります。
- **受信端末からも電話をかけられる**: 許した受信端末からは、親機の回線で発信できます（既定は切）。
- **通話の録音**: 親機で話した通話も、接続先で出た通話も録音できます（既定は切・使う人の責任で＝下の「録音」）。
- **MediaTek の Android も親機にできます**（1.1.2 から）。
- **LINE・WhatsApp・Telegram の着信の取り次ぎ**（テスト段階・既定は切）。
- 無料・広告なし・MIT ライセンス。

### 使い方
1. 親機にする Android（Android 14 以上）に [Shizuku](https://shizuku.rikka.app/) を入れて、起こしておきます。
2. [Releases](https://github.com/koba-ai-apps/tsumugi/releases/latest) から `tsumugi-<版>.apk` をダウンロードし、親機に入れます。受信端末にする Android（Android 11 以上）にも同じ apk を入れます。
3. 親機でつむぎを開き、「この端末の役割」を「親機（回線）」にして、初期設定の手順（Shizuku の権限・電話の権限）を上から進めます。
4. PC で受ける時は、下の「PC の受け手の入れ方」で PC の受け手を入れ、PC に出た QR を親機の ⚙ ›「接続先」›「＋ QR で追加」で読み取ります。
5. 受信端末で受ける時は、中継を用意してから（下の「要る物」）、受信端末に出た QR を同じように読み取ります。

### 名前の由来
「つむぎ」は、糸を紡ぐ「紡ぎ」と、その糸で織る絹織物「紬（つむぎ）」から取りました。離れた所にある電話と PC・別の電話を、一本の糸を紡いでつなぐように、着信を受け渡すアプリという意味です。
アイコンは、縦糸と横糸を交互にくぐらせた平織りの「井桁（いげた）」です。墨の縦糸が回線の電話、朱の横糸が受け手で、糸が交わる所が「つながって話せる」所を表しています。

### 中身
- 回線の電話のアプリ … `android-callbridge/`（`src/`・Gradle を使わない `build.sh`）
- PC の受け手（Windows） … `android-callbridge/pc/`（画面は日本語だけ）
- 中継 … `android-callbridge/relay/`（Android の受信端末を使う時に要る・回線の電話が外に居る時も。PC の受け手だけなら要らない）
- 繋ぎの決まり … `android-callbridge/PROTOCOL.md`・`PROTOCOL-relay.md`・`PROTOCOL-dial.md`

### 要る物
- **回線の電話（親機）**: Android 14 以上と [Shizuku](https://shizuku.rikka.app/)（通話の音の出し入れ・応答を Shizuku の shell の権限で行う＝下の「Shizuku の権限でする事」）。
- **受信端末**: Android 11 以上。受信端末は中継（`relay/relay.py`）へ線を1本つないで待つ（足した後は同じ網で直に待つ形も選べる）。
  足すには中継が要る＝受信端末の ⚙ ›「この端末で受信」›「中継サーバーアドレス」に中継の住所を入れてから「＋ 親機を追加」。
  親機の側からは ⚙ ›「接続先」›「＋ QR で追加」で、受信端末や PC に出た QR を読みます。
- **PC の受け手**: Windows と Python 3.11 以上（`pc/`・ブラウザの窓で鳴る）。入れ方は下の「PC の受け手の入れ方」。
- **中継**（受信端末を使う時）: Python 3.11 以上が常に動く機械（Linux など）。`python3 relay.py --public --allow <その LAN の CIDR>`
  （`--public`＝既定のファイル無しで起こす・この写しの中から起こす時は要らない）。
- **組む**: JDK 17 以上と Android SDK（`platforms/android-36`・`build-tools/36.0.0`）。環境の `JAVA_HOME`・`ANDROID_SDK` で場所を渡す。

### 作り方
```bash
bash android-callbridge/test.sh        # 核の試験（javac・java・keytool だけ）
bash android-callbridge/build.sh       # → android-callbridge/build/callbridge.apk（署名の鍵は無ければその場で作る）
```
この写しの `build.sh` は **公開の組み方**で組みます:
- 許す網は、電話が今繋いでいる Wi-Fi と同じ網（私用の網の /24）と Tailscale だけ。外の網からは受けません。
  Tailscale は **100.64.0.0/10 の住所**をそのまま Tailscale とみなします。この範囲（CGNAT）はほかの VPN・携帯会社の網も使うことがあるので、
  そういう網に繋いでいる時は、同じ範囲の別の機械からも繋がれる前提で使ってください（繋ぐ時は証明書の指紋と合言葉で相手を確かめます）。
- 中継の既定は無し（受信端末の ⚙ ›「この端末で受信」›「中継サーバーアドレス」で入れる）。新しい版の確かめ・「直してほしい」の送り先も無し（更新の係は切）。
- 録音の既定は切。試験用の受け口（adb から叩く物）は、試験用に組んだ版（`CALLBRIDGE_TEST=1`）でしか動きません。

自分のネットワーク・中継を既定にして組みたい時は `android-callbridge/private/defaults.properties` を作ります（形は `android-callbridge/defaults.sh` の頭書き。
許す網は私用の網の中・/16〜/30 だけ）。書ける物は `lan.nets`・`relay.hosts`・`update.hosts`（と、省ける `rec.default`・`test.receivers`）です。
- **`update.hosts` は公開の組み方では `-`（切）にしてください。** 配り口のサーバーを自分で用意していない限り、更新の係は使いません。
- **録音の既定は `rec.default=on` と書いた時だけ入**です。このファイルを作っただけでは切のままです（`rec.default` を省くと切）。
- `test.receivers=on` は、試験用に組んでいない版でも adb からの試験の受け口を通します（エミュレーターの通し用）。**配る版には書かないでください。**

PC の受け手と中継も同じファイルを読みます（中継は `relay.py` の隣の `defaults.properties` か `--defaults`）。
中継をこのファイル無しで LAN から使う時は `python3 relay.py --public --allow <その LAN の CIDR>`（足せるのは私用の網の /16 より狭い網と Tailscale だけ）。

**署名の鍵の注意**: `build.sh` は鍵が無ければその場で作ります。そのときの合言葉（既定は `tsumugi-debug`）はこの写しを見た誰でも知っているので、
**試し用の鍵です。配る apk の署名には使わないでください**。配る時は自分の鍵を作り、`CALLBRIDGE_KEYSTORE`（鍵の場所）と `CALLBRIDGE_KEY_PASS`（合言葉）で渡します。

### PC の受け手の入れ方（Windows）
**この写しのフォルダ全体を一緒に置いてください**（`pc/` だけを写すと、名前と印の元の `../brand.json`・既定の `../private/defaults.properties`・公開版かを見分ける写しの根の印のファイル `.baton-public-copy`（消さないでください）を相対の道で読めず、公開の既定になりません）。
1. **Python 3.11 以上**を入れる（[python.org](https://www.python.org/)）。`pc/install.bat` は
   `%LOCALAPPDATA%\Python\pythoncore-*-64` の Python を先に探し、無ければ `py -3`、それも無ければ PATH の `python` を使います。
2. **openssl** を用意する。Git for Windows（`mingw64/bin/openssl.exe`）が一番簡単です。入れていなければ、PATH に通った openssl でも構いません
   （証明書を作る時に1回だけ呼びます。無いと「openssl が見つかりません」と出て起きません）。
3. `android-callbridge/pc/install.bat` をダブルクリックします（か、`pc` の中で `python callbridge_pc.py install`）。
   証明書を作り、ログオンで起こす設定（現在のユーザーの `Run`）・デスクトップの近道・受け手の起動までします。
4. **Windows ファイアウォールの規則を2つ足します**（`callbridge Tailscale`・`callbridge LAN`＝口 18780・この受け手の Python だけ・Tailscale と同じ LAN からの接続だけ）。
   足すには**管理者の許可**（UAC の窓）が1回要ります。許可しない／規則を足したくない時は `python callbridge_pc.py install --keep-firewall`（防火壁に触りません。電話から届かないので、規則は自分で足してください）。
   **LAN からの接続を受ける規則は、Windows がそのネットワークを「プライベート」としている時だけ効きます。** 今の Wi-Fi・有線が「パブリック」になっていると LAN の電話からは届きません
   （Windows の設定 › ネットワークとインターネット › 今の接続 › ネットワーク プロファイルを「プライベート」に）。Tailscale 経由の規則は種類を問いません。
5. 通知領域の印を右クリックして「電話を足す」を押し、出た QR を親機のつむぎの ⚙ ›「接続先」›「＋ QR で追加」で読みます。外す時は `python callbridge_pc.py uninstall`。

### 録音
録音は**使う人の責任**で行ってください。国・地域によっては、通話を録音する前に相手の同意が要ります。

- **公開版の既定は切**です（⚙ ›「録音とテスト」で「接続先での通話を つむぎ で録音」「親機での通話も つむぎ で録音」を入れた時だけ録音します）。
  自分で `private/defaults.properties` を作って組む時も、`rec.default=on` と書かない限り切のままです。
- 保存先は電話の `/sdcard/Recordings/Calls/` です。**ファイル名に相手の名前と番号が入ります**（例: 日付_時刻_アプリ_名前_番号_in.ogg）。
- そこは共有の保存領域なので、**音声ファイルを読む許可（メディア・ストレージ）を持つほかのアプリからも見える**ことがあります。
  気になる時は録音を切のままにするか、保存先のファイルを自分で消してください。

### Shizuku の権限でする事
回線の電話（親機）のアプリは、Shizuku が渡す adb の shell と同じ権限の「係」を起こして、次の事をします。ほかの事はしません。
- **最初の下ごしらえ**: `pm grant` で自分に権限（電話の状態・通話履歴・連絡先・カメラ・通話に応答・通知）を付けます。Xiaomi 系の「自動起動」を許し（`appops`）、電池の最適化から外します（`dumpsys deviceidle whitelist`）。
- **着信への応答と通話の音の出し入れ**: 受け手で出た通話の音を、親機の通話へ混ぜて渡します。
- **他のアプリの着信の転送を入れた時だけ**: LINE・WhatsApp・Telegram の通話の知らせを読む許可の入り切り（`cmd notification allow_listener`／`disallow_listener`）。
- **ビデオ通話と分かった時**: 通話アプリがカメラを使えないよう、通話が終わるまで止めます（`cmd appops set --uid <アプリ> CAMERA ignore`。終わったら元に戻します）。親機の映像が相手に映らないようにする守りです。
- **録音アプリとの取り合いを避ける**: 通話録音アプリ（ShizuCallRecorder）が入っていれば、つむぎが録る間だけ、その「知らせを読む係」を外し、終わったら必ず戻します。
- **受信端末からの発信（接続先ごとに許した時だけ・既定は切）**: 許した接続先から頼まれた時に、親機の回線で電話をかけ（`placeCall`、だめなら `am start -a android.intent.action.CALL`）、終わったら切ります（`input keyevent 6`）。親機の回線の通話料がかかります。
- **様子を読む**: 通話の様子（`dumpsys telecom`）と、知らせを読む許可の設定（`settings get secure enabled_notification_listeners`）を読みます。
- **ビデオ通話の見張り（他のアプリの着信の転送の間だけ）**: カメラを開いたアプリを知るため、`logcat -s CameraService:I` の行を読みます。
- **記録**: `/sdcard/Documents/callbridge/log.txt` に動きの記録を書きます（番号・相手の名前は書きません。機種の名前は入ります）。

### LINE・WhatsApp・Telegram の通話の取り次ぎ（テスト段階）
LINE・WhatsApp・Telegram の音声通話を受け手へ取り次ぐ機能があります（⚙ ›「録音とテスト」の「LINE の着信も転送（テスト）」「WhatsApp の着信も転送（テスト）」「Telegram の着信も転送（テスト）」・**どれも既定は切**）。
- 他のアプリの通知を読み、通話の音を取り出して回すため、**それぞれのサービスの利用規約に触れうる使い方**です。アカウントに制限がかかるなどの不利益があっても責任は負えません。**自己責任で入れてください。**
- どれもまだ試している段階で、動かない・途中で切れることがあります。
- 入れる時は、そのアプリごとに最初の1回だけ確認の窓が出ます（「理解してオンにする」を押した後にだけ入ります）。

### 関係
つむぎは Shizuku・LINE・WhatsApp・Telegram・Tailscale・ShizuCallRecorder の作者・会社とは関係ありません。名前は相手のアプリ・サービスを指すために使っているだけです。よその部品と決まりは `NOTICE.md`。
ライセンスは `LICENSE`（MIT）。

## English

Tsumugi rings calls that come in on an Android phone (the **base phone**) on a **PC** or **another Android phone (a handset)** on the same network (same Wi-Fi or Tailscale),
so you can answer and talk there. The first device to answer gets the call; the others stop ringing. PCs and handsets together are called "devices" on screen.

### Features
- **Answer without the base phone in hand**: pick up on a Windows PC or another Android phone at home or at work.
- **No developer server**: call audio stays inside your own network (Wi-Fi, Tailscale). Android handsets need a small relay that you run yourself.
- **Call out from a handset**: allowed handsets can place calls on the base phone's line (off by default).
- **Call recording**: calls on the base phone and calls answered on a device (off by default; your responsibility — see "Recording").
- **MediaTek phones can be the base phone** (since 1.1.2).
- **LINE, WhatsApp and Telegram call forwarding** (test stage, off by default).
- Free, no ads, MIT license.

### Getting started
1. On the Android phone that will be the base phone (Android 14+), install and start [Shizuku](https://shizuku.rikka.app/).
2. Download `tsumugi-<version>.apk` from [Releases](https://github.com/koba-ai-apps/tsumugi/releases/latest) and install it on the base phone. Install the same apk on handsets (Android 11+).
3. Open Tsumugi on the base phone, set the device role to the base phone, and follow the setup steps from the top (Shizuku permission, phone permissions).
4. To answer on a PC, install the PC receiver ("Installing the PC receiver" below) and scan the QR code it shows with ⚙ › Devices › + Add with QR on the base phone.
5. To answer on a handset, set up a relay first ("Requirements" below), then scan the QR code shown on the handset the same way.

### About the name
"Tsumugi" comes from the Japanese *tsumugi* (紡ぎ), spinning thread, and *tsumugi* (紬), a traditional silk woven from that thread. Like spinning a single thread between them, the app passes your calls between a phone and your PC or another phone.
The icon is an *igeta* (井桁) plain weave: two black warp threads (the line phone) and two vermilion weft threads (the receivers) passing over and under each other; where the threads cross is where you are connected and can talk.

### What's inside
- Line phone app … `android-callbridge/` (`src/`, Gradle-free `build.sh`)
- PC receiver (Windows) … `android-callbridge/pc/` (its window is Japanese only)
- Relay … `android-callbridge/relay/` (required for Android receivers, and when the line phone is away from the network; not needed for PC receivers only)
- Wire protocols … `android-callbridge/PROTOCOL.md`, `PROTOCOL-relay.md`, `PROTOCOL-dial.md` (Japanese)

### Requirements
- **Line phone (base phone)**: Android 14 or later and [Shizuku](https://shizuku.rikka.app/) (call audio and answering run with Shizuku's shell privileges; see "What it does with Shizuku's privileges").
- **Android receiver (handset)**: Android 11 or later. It waits on one connection to the relay (`relay/relay.py`), or directly on the same network.
  To add one you need a relay: on the handset open ⚙ › Answer on this device › Relay addresses, enter the relay's address, then tap "+ Add to a base phone".
  From the base phone, use ⚙ › Devices › + Add with QR and scan the QR code shown by a handset or the PC receiver.
- **PC receiver**: Windows and Python 3.11+ (`pc/`, rings in a browser window). See "Installing the PC receiver" below. The PC receiver's window and tray menu are in Japanese only.
- **Relay** (for Android receivers): an always-on machine with Python 3.11+ (Linux etc.).
- **Build**: JDK 17+ and the Android SDK (`platforms/android-36`, `build-tools/36.0.0`), located via `JAVA_HOME` and `ANDROID_SDK`.

### Build
```bash
bash android-callbridge/test.sh        # core tests (javac, java, keytool only)
bash android-callbridge/build.sh       # -> android-callbridge/build/callbridge.apk (creates a signing key if none)
```
In this copy, `build.sh` uses the **public defaults**:
- Only peers on the same network as the phone's current Wi-Fi (a private /24) and Tailscale are allowed. Nothing from outside networks.
  Any address in **100.64.0.0/10 is treated as Tailscale**. That range (CGNAT) is also used by other VPNs and by some mobile carriers,
  so on such networks assume that other machines in the same range can reach the port (peers are still verified by certificate fingerprint and a pairing secret).
- No default relay (set it on the handset under ⚙ › Answer on this device › Relay addresses). No update check and no feedback endpoint (the updater is off).
- Recording is off by default. The adb test receivers only work in a test build (`CALLBRIDGE_TEST=1`).

To build with your own network and relay as defaults, create `android-callbridge/private/defaults.properties` (format: the header of
`android-callbridge/defaults.sh`; allowed networks must be private ranges, /16 to /30). Keys: `lan.nets`, `relay.hosts`, `update.hosts` (and the optional `rec.default`, `test.receivers`).
- **Set `update.hosts` to `-` (off) in a public build.** The updater is only useful if you run your own distribution server.
- **Recording defaults to on only if you write `rec.default=on`.** Creating the file alone leaves it off (a missing `rec.default` means off).
- `test.receivers=on` lets the adb test receivers work in non-test builds (for emulator test runs). **Do not put it in a build you distribute.**

The PC receiver and the relay read the same file
(the relay reads `defaults.properties` next to `relay.py`, or `--defaults`). To use the relay from a LAN without that file: `python3 relay.py --public --allow <LAN CIDR>`
(`--public` starts with the public defaults when there is no defaults file; `--allow` accepts only private
networks narrower than /16, Tailscale and 127.0.0.0/8). If you run the relay under systemd with `relay/tsumugi-relay.service` and have no defaults file,
the unit already starts it with `--public`; add `--allow <LAN CIDR>` to `ExecStart` to use it from a LAN. Android receivers need a relay to be added: set the relay address on the handset first.

**About the signing key**: if no key exists, `build.sh` creates one on the spot. Its passphrase (default `tsumugi-debug`) is known to everyone who reads this repository,
so it is a **test key — do not use it to sign an APK you distribute**. Create your own key and pass it with `CALLBRIDGE_KEYSTORE` (key location) and `CALLBRIDGE_KEY_PASS` (passphrase).

### Installing the PC receiver (Windows)
**Keep the whole repository together** — do not copy only `pc/` (it reads `../brand.json`, `../private/defaults.properties` and the marker file `.baton-public-copy` at the repository root by relative paths — the marker is what selects the public defaults, so do not delete it).
1. Install **Python 3.11+** ([python.org](https://www.python.org/)). `pc/install.bat` looks for a Python under `%LOCALAPPDATA%\Python\pythoncore-*-64` first,
   then `py -3`, then `python` on PATH.
2. Have **openssl** available. Git for Windows (`mingw64/bin/openssl.exe`) is the easiest; any openssl on PATH also works
   (it is called once to create the certificate; without it the receiver does not start).
3. Double-click `android-callbridge/pc/install.bat` (or run `python callbridge_pc.py install` inside `pc`).
   It creates a certificate, adds a start-at-sign-in entry (current user's `Run` key) and a desktop shortcut, and starts the receiver.
4. It **adds two Windows Firewall rules** (`callbridge Tailscale` and `callbridge LAN`: port 18780, this receiver's Python only, connections from Tailscale and the same LAN only).
   This needs **administrator approval** (a UAC prompt) once. To skip it, run `python callbridge_pc.py install --keep-firewall` (the firewall is left alone; phones cannot reach the PC until you add equivalent rules yourself).
   **The LAN rule only applies when Windows has the network set to "Private".** If your Wi-Fi or Ethernet is "Public", phones on the LAN cannot reach the PC
   (Windows Settings › Network & internet › your connection › Network profile type › Private). The Tailscale rule works with any profile.
5. Right-click the tray icon, choose "電話を足す" ("Add a phone", the menu is Japanese) and scan the QR code on the base phone with ⚙ › Devices › + Add with QR. To remove: `python callbridge_pc.py uninstall`.

### Recording
Recording calls is **your responsibility**. In many countries and regions you need the other party's consent before recording a call.

- Recording is **off by default in the public build** (it records only after you turn on "<app> records calls answered on a device" / "<app> also records calls on the base phone" under ⚙ › Recording and tests).
  If you build with your own `private/defaults.properties`, it stays off unless you write `rec.default=on`.
- Files are saved on the phone in `/sdcard/Recordings/Calls/`. **File names contain the other party's name and number** (e.g. date_time_app_name_number_in.ogg).
- This is shared storage, so **other apps that have permission to read audio files (media/storage) may be able to see them**.
  If that matters, leave recording off or delete the files yourself.

### What it does with Shizuku's privileges
The line phone app starts a helper that runs with the same privileges as adb's shell (handed over by Shizuku). It does the following and nothing else:
- **First-time setup**: `pm grant` of its own permissions (phone state, call log, contacts, camera, answer calls, notifications); allows the "autostart" setting on Xiaomi-family phones (`appops`); exempts the app from battery optimization (`dumpsys deviceidle whitelist`).
- **Answering and call audio**: answers the call and moves call audio between the phone and the device that answered.
- **Only when you turn on call forwarding for another app**: toggles that app's call-notification listening permission (`cmd notification allow_listener` / `disallow_listener`) for LINE, WhatsApp and Telegram.
- **During a video call**: stops the call app's camera until the call ends (`cmd appops set --uid <app> CAMERA ignore`, restored afterwards) so the base phone's camera is not shown to the other party.
- **Recorder app guard**: if the call recorder app ShizuCallRecorder is installed, its notification listener is switched off only while Tsumugi records a call and always switched back on afterwards, so they do not fight over the call audio.
- **Calling out from a receiver (only for receivers you allowed; off by default)**: when an allowed receiver asks, places a call on the base phone's line (`placeCall`, or `am start -a android.intent.action.CALL`) and hangs it up afterwards (`input keyevent 6`). Your carrier's call charges apply.
- **Reading state**: reads the call state (`dumpsys telecom`) and the notification-listener setting (`settings get secure enabled_notification_listeners`).
- **Video-call watch (only while forwarding another app's call)**: reads `logcat -s CameraService:I` lines to see which app opened the camera.
- **Log**: writes a log to `/sdcard/Documents/callbridge/log.txt` (no phone numbers or contact names; the device model name is included).

### LINE, WhatsApp and Telegram call forwarding (test stage)
Tsumugi can forward voice calls of LINE, WhatsApp and Telegram to receivers (⚙ › Recording and tests: "Pass on LINE calls too (test)", "Pass on WhatsApp calls too (test)", "Pass on Telegram calls too (test)"; **all off by default**).
- It reads the other app's notifications and captures call audio, which **may conflict with each service's terms of use**. If your account is restricted because of this, we cannot take responsibility. **Turn it on at your own risk.**
- These are still in testing and may fail or drop calls.
- The first time you turn each one on, a confirmation dialog appears; it only turns on after you tap "I understand, turn on".

### Affiliation
Tsumugi is not affiliated with the authors or companies of Shizuku, LINE, WhatsApp, Telegram, Tailscale or ShizuCallRecorder; their names are used only to refer to those apps and services.
Third-party components and their licenses: `NOTICE.md`. License: `LICENSE` (MIT).

Most comments and screen text in the source are in Japanese.
