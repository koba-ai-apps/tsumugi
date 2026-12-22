/* 本体の窓: 上の状態の帯（status で描く）・接続先の電話の一覧（削除は2回押し）・電話を追加（QR と残り時間）・最近の通話・マイクとスピーカーの試し・バージョンとポート。 */
(function () {
  "use strict";
  var $ = function (id) { return document.getElementById(id); };
  var link = null, pairEnd = 0, pairTimer = 0, retry = 0;
  var app = document.body.getAttribute("data-app") || "", connected = false, status = null;

  function start() {
    link = CB.connect("main", {
      json: onMsg,
      open: function () { retry = 0; connected = true; drawBand(); },
      close: function () {
        connected = false;
        drawBand();   // 帯は「<名前>と切断」（受け手が起き直したら status が来て戻る）
        hidePair();
        retry = Math.min(retry + 1, 5);
        setTimeout(start, 1000 * retry);   // 受け手が起き直すのを待って繋ぎ直す（帯は出さない）
      }
    });
  }

  function onMsg(m) {
    if (m.t === "hello") {
      var f = $("foot");
      f.textContent = "";
      ["バージョン " + m.version, "この PC " + m.pc, "ポート " + m.port].forEach(function (s) {
        var e = document.createElement("span");
        e.textContent = s;
        f.appendChild(e);
      });
    } else if (m.t === "status") {
      status = m;
      drawBand();
    } else if (m.t === "devices") {
      drawList(m.list || []);
    } else if (m.t === "history") {
      drawHist(m.list || []);
    } else if (m.t === "pair") {
      showPair(m.svg, m.left);
    } else if (m.t === "pair-off") {
      hidePair();
      Kit.note(m.why === "no-host" ? "この PC に許可したネットワーク（同じ Wi-Fi・Tailscale）のアドレスがありません" : "時間が切れました。もう一度「電話を追加」を押してください");
    } else if (m.t === "paired") {
      hidePair();
      Kit.note(m.name + " を追加しました");
    } else if (m.t === "do") {
      // トレイのメニューから: 電話を追加／マイクとスピーカーを試す（もう出ている・試している時は何もしない）
      if (m.what === "pair" && $("pair").hidden) link.send({ t: "pair-start" });
      if (m.what === "mic" && !test) $("mic").click();
    }
  }

  // ---- 状態の帯（Android と同じ強さ: calm＝待ち受け中・muted＝確認中・ring/talk＝着信・通話中・warn＝注意・bad＝異常）。
  // 届くまでは「接続を確認中」・WebSocket が切れたら「<名前>と切断」。押せるのは電話が 0 台の時だけ（押すと電話を追加）
  function bandOf() {
    if (!connected) return ["bad", app + "と切断", "自動で再接続します", false];
    if (!status) return ["muted", "接続を確認中", "", false];
    var k = status.kind;
    if (k === "ringing") return ["ring", "着信中", "着信ウィンドウで出られます", false];
    if (k === "active") return ["talk", "通話中", "ウィンドウで操作できます", false];
    if (k === "nophone") return ["bad", "電話なし", "「電話を追加」から接続してください", true];
    if (k === "offline") return ["warn", "ネットワーク外", "電話から届きません", false];
    return ["calm", "待ち受け中", "電話 " + status.phones + " 台と接続中", false];
  }

  function drawBand() {
    var b = bandOf(), el = $("band");
    el.setAttribute("data-level", b[0]);
    $("bandPill").textContent = b[1];
    $("bandMsg").textContent = b[2];
    $("bandGo").hidden = !b[3];
    el.setAttribute("aria-label", "状態: " + b[1] + (b[2] ? "、" + b[2] : ""));
    if (status && status.hint) el.title = status.hint; else el.removeAttribute("title");
    if (b[3]) { el.setAttribute("role", "button"); el.tabIndex = 0; } else { el.setAttribute("role", "status"); el.removeAttribute("tabindex"); }
  }

  function bandPress() {
    if ($("band").getAttribute("role") === "button" && $("pair").hidden) link.send({ t: "pair-start" });
  }
  $("band").addEventListener("click", bandPress);
  $("band").addEventListener("keydown", function (e) { if (e.key === "Enter" || e.key === " ") { e.preventDefault(); bandPress(); } });

  function drawList(list) {
    var ul = $("list");
    ul.textContent = "";
    list.forEach(function (d) {
      var li = document.createElement("li");
      var who = document.createElement("div");
      who.className = "who";
      var n = document.createElement("span");
      n.className = "pname";
      n.textContent = d.name;
      n.title = d.name;   // 長くて …（末尾を省略）になった時に全部が読める
      var a = document.createElement("span");
      a.className = "added num";
      a.textContent = d.added ? d.added.replace(/-/g, "/") + " に追加" : "";
      who.appendChild(n);
      who.appendChild(a);
      var b = document.createElement("button");
      b.type = "button";
      b.className = "quiet remove";
      b.textContent = "削除";
      b.setAttribute("aria-label", d.name + " を削除");
      Kit.twoPress(b, "もう一度押すと削除", function () {
        link.send({ t: "remove", id: d.id });
        Kit.note(d.name + " を削除しました");
      });
      li.appendChild(who);
      li.appendChild(b);
      ul.appendChild(li);
    });
    $("empty").hidden = list.length > 0;
  }

  // 履歴の右の字（Android の Words.historyRight と同じ言葉）。どこかで出た着信は回線の電話のつむぎが録る
  function histRight(k, s) {
    var dur = s >= 60 ? Math.floor(s / 60) + "分" + (s % 60) + "秒" : s + "秒";
    var t = { me: "この PC で出た" + (s > 0 ? "・" + dur : ""), other: "ほかの端末で出た", phone: "回線の電話で出た", rejected: "この PC で断った",
      "rejected-other": "ほかの端末で断った" }[k] || "出られなかった";
    return k === "me" || k === "other" || k === "phone" ? t + "・録音あり" : t;
  }

  function drawHist(list) {
    var ul = $("hist");
    ul.textContent = "";
    var today = new Date().toDateString();
    list.forEach(function (h) {
      var missed = h.k === "missed";
      var li = document.createElement("li");
      var badge = document.createElement("span");
      badge.className = "badge" + (missed ? " missed" : (h.k === "me" || h.k === "other" || h.k === "phone") ? " ok" : "");
      badge.setAttribute("aria-hidden", "true");
      badge.textContent = (missed || h.k === "rejected" || h.k === "rejected-other") ? "×" : "↙";
      var rows = document.createElement("div");
      rows.className = "rows";
      var l1 = document.createElement("div");
      l1.className = "l1";
      var n = document.createElement("span");
      n.className = "pname";
      n.textContent = h.who || "着信";
      n.title = n.textContent;
      var t = document.createElement("span");
      t.className = "time num";
      var d = new Date(h.at * 1000);
      var hm = ("0" + d.getHours()).slice(-2) + ":" + ("0" + d.getMinutes()).slice(-2);
      t.textContent = d.toDateString() === today ? hm : (d.getMonth() + 1) + "/" + d.getDate() + " " + hm;
      l1.appendChild(n);
      l1.appendChild(t);
      var l2 = document.createElement("div");
      l2.className = "l2";
      var r = document.createElement("span");
      r.className = "res" + (missed ? " missed" : "");
      r.textContent = histRight(h.k, h.s || 0);
      var ln = document.createElement("span");
      ln.className = "line";
      ln.textContent = h.line || "";
      ln.title = ln.textContent;
      l2.appendChild(r);
      l2.appendChild(ln);
      rows.appendChild(l1);
      rows.appendChild(l2);
      li.appendChild(badge);
      li.appendChild(rows);
      ul.appendChild(li);
    });
    $("histEmpty").hidden = list.length > 0;
  }

  function showPair(svg, left) {
    $("qr").innerHTML = svg;
    $("pair").hidden = false;
    $("add").disabled = true;
    pairEnd = Date.now() + left * 1000;
    clearInterval(pairTimer);
    tickPair();
    pairTimer = setInterval(tickPair, 500);
  }

  function tickPair() {
    $("left").textContent = "残り " + CB.mmss((pairEnd - Date.now()) / 1000);
  }

  function hidePair() {
    clearInterval(pairTimer);
    $("pair").hidden = true;
    $("qr").textContent = "";
    $("add").disabled = false;
  }

  $("add").addEventListener("click", function () { link.send({ t: "pair-start" }); });
  $("pairStop").addEventListener("click", function () { link.send({ t: "pair-stop" }); hidePair(); });

  // ---- マイクとスピーカーの試し（マイクの許しをここで1回もらう＝着信の小窓では聞かれない）
  var test = null;
  $("mic").addEventListener("click", function () {
    if (test) { stopTest(); return; }
    var ctx = new AudioContext();
    ctx.resume();
    test = { ctx: ctx };
    navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } })
      .then(function (stream) {
        if (!test || test.ctx !== ctx) { stream.getTracks().forEach(function (t) { t.stop(); }); return; }
        test.stream = stream;
        var an = ctx.createAnalyser();
        an.fftSize = 1024;
        ctx.createMediaStreamSource(stream).connect(an);
        var buf = new Float32Array(an.fftSize);
        (function loop() {
          if (!test || test.ctx !== ctx) return;
          an.getFloatTimeDomainData(buf);
          var s = 0;
          for (var i = 0; i < buf.length; i++) s += buf[i] * buf[i];
          var db = 20 * Math.log10(Math.sqrt(s / buf.length) + 1e-6);   // -60dB〜0dB をメーターの 0〜100% に
          $("level").style.width = Math.max(0, Math.min(100, (db + 60) / 60 * 100)) + "%";
          test.raf = requestAnimationFrame(loop);
        })();
        $("hint").textContent = "話すとメーターが動きます。「試しの音」で音が出るか聞いてください";
      }, function () {
        $("hint").textContent = "マイクが使えません（Windows の設定 › プライバシー › マイク を見てください）";
      });
    $("mic").textContent = "試しを止める";
    $("beep").disabled = false;
  });

  function stopTest() {
    if (test.raf) cancelAnimationFrame(test.raf);
    if (test.stream) test.stream.getTracks().forEach(function (t) { t.stop(); });
    try { test.ctx.close(); } catch (x) { /* 閉じ済み */ }
    test = null;
    $("level").style.width = "0";
    $("mic").textContent = "マイクとスピーカーを試す";
    $("beep").disabled = true;
    $("hint").textContent = "";
  }

  $("beep").addEventListener("click", function () {
    if (!test) return;
    var ctx = test.ctx, t = ctx.currentTime;
    [0, 0.35].forEach(function (d, i) {
      var o = ctx.createOscillator(), g = ctx.createGain();
      o.frequency.value = i ? 880 : 660;
      g.gain.setValueAtTime(0, t + d);
      g.gain.linearRampToValueAtTime(0.25, t + d + 0.02);
      g.gain.linearRampToValueAtTime(0, t + d + 0.28);
      o.connect(g).connect(ctx.destination);
      o.start(t + d);
      o.stop(t + d + 0.3);
    });
  });

  document.addEventListener("visibilitychange", function () { if (document.hidden && test) stopTest(); });

  start();
})();
