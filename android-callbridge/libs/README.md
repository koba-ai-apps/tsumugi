# android-callbridge/libs

Gradle 無しで組むため、Shizuku の係を使う部品（Shizuku-API）の中身をそのまま置く。build.sh が javac の参照と d8 に渡して apk に入れる。

| ファイル | 何 | 元 | sha256 |
|---|---|---|---|
| shizuku-api-13.1.5.jar | Shizuku へ頼む口（`rikka.shizuku.Shizuku`＝許し・UserService を結ぶ） | Maven Central `dev.rikka.shizuku:api:13.1.5` の aar の中の classes.jar（aar の sha1 1f760c56493bdbc01462930e75bb325033b36fe2＝Central の .sha1 と同じ・2026-11-21 取得） | 4315fcd853f487321548be5a997749fe43105fa29aaaa6f6e7a8cdc958a38357 |
| shizuku-provider-13.1.5.jar | Shizuku が binder を渡す口（`rikka.shizuku.ShizukuProvider`＝manifest の provider） | 同 `provider:13.1.5`（aar の sha1 4135b99cae9362fe2f63380230d04a9bcba9be3f） | 35aee86b938cb8d06b315c9d73c30f41ec7cfdc10009a5de83733bc5c4db5051 |
| shizuku-aidl-13.1.5.jar | Shizuku との binder の形（`moe.shizuku.server.*`） | 同 `aidl:13.1.5`（aar の sha1 457504c277d796adea698b80b4e765f98dd0799a） | 584945c98f21b0c4e3ccdb74b51528f89852174c30bb2a4786c43a8ca456e496 |
| shizuku-shared-13.1.5.jar | 決まった名前と番号（`rikka.shizuku.ShizukuApiConstants`） | 同 `shared:13.1.5`（aar の sha1 8c4e73ce466cd27aff10565d2ec49809c258f974） | 8557b8c715d374f8da18e148ca5b971d1c7435e91447e6d4f7664403c7328760 |

- 使い方の決まり: MIT License（Copyright (c) 2021 RikkaW・https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE）。手を入れずにそのまま入れる。
  著作権の表示と許しの文は上の URL の物（アプリの ⚙ →「このアプリ」に「Shizuku の部品（MIT）」と書いてある）。
- aar の manifest が求める物は android-callbridge/AndroidManifest.xml に手で書いてある（`moe.shizuku.manager.permission.API_V23`・
  `moe.shizuku.client.V3_SUPPORT`・provider `rikka.shizuku.ShizukuProvider`）。
- 部品が頼る `androidx.annotation` は注釈だけ（動く時には要らない）＝入れていない。d8 が「見つからない」と言うのはこれ。
- QR を読む ZXing（Apache-2.0）は、このフォルダの `zxing-core-3.5.3.jar` を使う（Maven Central `com.google.zxing:core:3.5.3`・sha256 8d8064c1636fdaef7189dd9055c7d59950a8940a12f2293956446ec3c109fd82）。
  私たちのリポジトリでは別の置き場の同じ物を先に見る（build.sh）が、公開用の写しはこのフォルダの物だけを使う。
- 版を上げる時: Central から aar を取り、.sha1 と照らしてから classes.jar を取り出して置き換え、この表と build.sh の名前を直す。
