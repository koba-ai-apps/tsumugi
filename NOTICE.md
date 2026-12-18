# NOTICE

つむぎ（Tsumugi）に入っている、よその部品と決まり（Third-party components）。

| 部品 | 置き場 | 決まり | 元 |
|---|---|---|---|
| Shizuku-API 13.1.5（api・provider・aidl・shared） | `android-callbridge/libs/shizuku-*.jar` | MIT License（Copyright (c) 2021 RikkaW・全文 `licenses/Shizuku-API-MIT.txt`） | https://github.com/RikkaApps/Shizuku-API （Maven Central `dev.rikka.shizuku:*:13.1.5`・sha256 は `android-callbridge/libs/README.md`） |
| ZXing core 3.5.3 | `android-callbridge/libs/zxing-core-3.5.3.jar` | Apache License 2.0（全文 `licenses/Apache-2.0.txt`） | https://github.com/zxing/zxing （Maven Central `com.google.zxing:core:3.5.3`・sha256 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82） |
| QR Code generator library（Project Nayuki） | `android-callbridge/pc/qr.py`（PC の受け手が QR を作る部分。この部品を元に Python で書き直した物） | MIT License（Copyright (c) Project Nayuki・全文 `licenses/Nayuki-QR-MIT.txt`） | https://www.nayuki.io/page/qr-code-generator-library |
| BIZ UDPGothic（Regular・Bold） | `android-common/style/res/font/` | SIL Open Font License 1.1（Copyright 2022 The BIZ UDGothic Project Authors・全文 `android-common/style/res/raw/ofl_bizudpgothic.txt`） | 全文の頭の URL（Google Fonts の BIZ UD の置き場） |

- 和紙の地の絵（`android-callbridge/res/drawable-xxhdpi/washi.jpg`・`android-callbridge/pc/ui/washi.svg`）は、つむぎの作り手が SVG の雑音フィルタ（feTurbulence と光）で描いた物と、
  それを地の色に重ねて写したタイルです（よそから写した絵ではありません）。
- 録音アプリ ShizuCallRecorder（`com.kitsumed.shizucallrecorder`）と並べて使う時のために、つむぎはその名前（パッケージ名・知らせを読む係の名前）を指すだけで、
  そのコードは含みません。LINE（`jp.naver.line.android`）・WhatsApp（`com.whatsapp`・`com.whatsapp.w4b`）・Telegram（`org.telegram.messenger`）も名前を指すだけです。
  Tailscale も、その網の住所（100.64.0.0/10）を扱うだけで、Tailscale のコードは含みません。
- つむぎのアプリのアイコン（`android-callbridge/res/drawable/ic_launcher*.xml`・`android-callbridge/res/drawable-xxhdpi/ic_launcher_fg_washi.png`・`android-callbridge/pc/ui/tsumugi.ico`・`android-callbridge/pc/ui/baton-icon.png`・印の形を書いた `android-callbridge/brand.json`）は、つむぎの作り手が描いたオリジナルの絵です。
- Shizuku の部品が頼る `androidx.annotation` は注釈だけ（動く時には要らない）なので入れていません。

## English
- Shizuku-API 13.1.5 (`android-callbridge/libs/shizuku-*.jar`) — MIT License, Copyright (c) 2021 RikkaW (full text: `licenses/Shizuku-API-MIT.txt`).
- ZXing core 3.5.3 (`android-callbridge/libs/zxing-core-3.5.3.jar`) — Apache License 2.0 (full text: `licenses/Apache-2.0.txt`).
- QR Code generator library by Project Nayuki (`android-callbridge/pc/qr.py` is derived from it, rewritten in Python) — MIT License, Copyright (c) Project Nayuki (full text: `licenses/Nayuki-QR-MIT.txt`). https://www.nayuki.io/page/qr-code-generator-library
- BIZ UDPGothic (`android-common/style/res/font/`) — SIL Open Font License 1.1 (full text in `android-common/style/res/raw/ofl_bizudpgothic.txt`).
- The washi paper texture (`washi.jpg`, `washi.svg`) was drawn by the Tsumugi authors with an SVG noise filter; it is not copied from elsewhere.
- Tsumugi refers to ShizuCallRecorder (`com.kitsumed.shizucallrecorder`), LINE (`jp.naver.line.android`), WhatsApp (`com.whatsapp`, `com.whatsapp.w4b`) and Telegram (`org.telegram.messenger`) by name only; no code from them is included.
  It also only handles Tailscale's address range (100.64.0.0/10); no Tailscale code is included.
- The app icons (`android-callbridge/res/drawable/ic_launcher*.xml`, `android-callbridge/res/drawable-xxhdpi/ic_launcher_fg_washi.png`, `android-callbridge/pc/ui/tsumugi.ico`, `android-callbridge/pc/ui/baton-icon.png` and the glyph in `android-callbridge/brand.json`) are original artwork by the Tsumugi authors.
