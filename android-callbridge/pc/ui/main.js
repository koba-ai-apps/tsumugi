/* 本体の窓: 繋いだ電話の一覧（外すは2回押し）・電話を足す（QR と残り時間）・マイクとスピーカーの試し・版と口。 */
(function () {
  "use strict";
  var $ = function (id) { return document.getElementById(id); };
  var link = null, pairEnd = 0, pairTimer = 0, retry = 0;

  function start() {
    link = CB.connect("main", {
      json: onMsg,
      open: function () { retry = 0; },
      close: function () {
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
      ["版 " + m.version, "この PC " + m.pc, "待っている口 " + m.port].forEach(function (s) {
        var e = document.createElement("span");
        e.textContent = s;
        f.appendChild(e);
      });
    } else if (m.t === "devices") {
      drawList(m.list || []);
    } else if (m.t === "history") {
      drawHist(m.list || []);
    } else if (m.t === "pair") {
      showPair(m.svg, m.left);
    } else if (m.t === "pair-off") {
      hidePair();
      Kit.note(m.why === "no-host" ? "この PC に許可したネットワーク（同じ Wi-Fi・Tailscale）の住所がありません" : "時間が切れました。もう一度「電話を足す」を押してください");
    } else if (m.t === "paired") {
      hidePair();
      Kit.note(m.name + " を足しました");
    } else if (m.t === "do") {
      // トレイのメニューから: 電話を足す／マイクとスピーカーを試す（もう出ている・試している時は何もしない）
      if (m.what === "pair" && $("pair").hidden) link.send({ t: "pair-start" });
      if (m.what === "mic" && !test) $("mic").click();
    }
  }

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
      var a = document.createElement("span");
      a.className = "added num";
      a.textContent = d.added ? d.added.replace(/-/g, "/") + " に足した" : "";
      who.appendChild(n);
      who.appendChild(a);
      var b = document.createElement("button");
      b.type = "button";
      b.className = "small quiet remove";
      b.textContent = "外す";
      Kit.twoPress(b, "もう一度押すと外す", function () {
        link.send({ t: "remove", id: d.id });
        Kit.note(d.name + " を外しました");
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
    list.forEach(function (h) {
      var li = document.createElement("li");
      var who = document.createElement("div");
      who.className = "who";
      var n = document.createElement("span");
      n.className = "pname";
      n.textContent = h.who || "着信";
      var a = document.createElement("span");
      a.className = "added num";
      var d = new Date(h.at * 1000);
      a.textContent = (d.getMonth() + 1) + "/" + d.getDate() + " " + ("0" + d.getHours()).slice(-2) + ":" + ("0" + d.getMinutes()).slice(-2)
        + (h.line ? "・" + h.line : "");
      who.appendChild(n);
      who.appendChild(a);
      var r = document.createElement("span");
      r.className = "right" + (h.k === "missed" ? " missed" : "");
      r.textContent = histRight(h.k, h.s || 0);
      li.appendChild(who);
      li.appendChild(r);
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
          var db = 20 * Math.log10(Math.sqrt(s / buf.length) + 1e-6);   // -60dB〜0dB を棒の 0〜100% に
          $("level").style.width = Math.max(0, Math.min(100, (db + 60) / 60 * 100)) + "%";
          test.raf = requestAnimationFrame(loop);
        })();
        $("hint").textContent = "話すと棒が伸びます。「試しの音」で音が出るか聞いてください";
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
