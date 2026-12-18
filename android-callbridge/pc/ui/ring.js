/* 着信の小窓。鳴った時に Python が起こす（画面の右下）。「出る」で音を始め、終わったら終了文を出して自分で閉じる（短い文は 2.5 秒・長い案内は 6 秒）。 */
(function () {
  "use strict";
  var $ = function (id) { return document.getElementById(id); };
  var st = "idle", name = "", app = "", away = false, base = 0, timerId = 0, closeId = 0, talk = null;

  var link = CB.connect("ring", {
    json: function (m) { if (m.t === "state") onState(m); },
    binary: function (b) { if (talk && st === "active") talk.play(b); },
    close: function () { if (!done(st)) finish("切れました"); }
  });

  function done(s) { return s === "ended" || s === "taken" || s === "lost" || s === "closed"; }

  function endText(m) {
    if (m.st === "lost") return "切れました";
    if (m.st === "taken") return m.by === "phone" ? "電話機で出ました" : m.by === "pc" ? "ほかの PC が出ました" : "終わりました";
    // 0.5.14: 切る釦の無い通話アプリ（Telegram）＝この PC の音だけ切った（PROTOCOL.md の ended f7cut）
    if (m.st === "ended" && m.why === "f7cut") return "この PC の音は切りました（回線の電話の通話は回線の電話で切ってください）";
    // 0.5.16: 出た後にビデオ通話と分かった＝取り次ぎを止めて回線の電話へ戻した（PROTOCOL.md の ended f7video）
    if (m.st === "ended" && m.why === "f7video") return "ビデオ通話です。回線の電話で続けてください（カメラは通話が終わるまで止めています）";
    // 0.5.18: ［応答］を押す前にビデオ通話と分かった＝出ずに取り次ぎを止めた（回線の電話では鳴ったまま・PROTOCOL.md の ended f7ring）
    if (m.st === "ended" && m.why === "f7ring") return "ビデオ通話です。回線の電話で出てください";
    return "終わりました";
  }

  function onState(m) {
    if (m.st === "idle") {
      if (st === "idle") finish("着信はありません");
      return;
    }
    if (done(m.st)) { finish(endText(m)); return; }
    clearTimeout(closeId);
    st = m.st;
    name = m.name || "着信";
    app = m.app === "line" ? "line" : "";
    away = m.away === true;   // 線が切れて電話からの繋ぎ直しを待っている（0.5.4）
    if (st === "active" && typeof m.secs === "number") base = Date.now() - m.secs * 1000;
    draw();
  }

  function draw() {
    var talking = st === "active" || st === "hanging";
    $("meta").hidden = false;
    $("btns").hidden = false;
    $("label").hidden = talking;
    $("apptag").hidden = app !== "line";
    $("name").textContent = name;
    $("name").className = "name";
    $("rest").hidden = !talking;
    $("rest").textContent = away ? "・つなぎ直しています…" : "と通話中";
    $("timer").hidden = !talking;
    $("answer").classList.toggle("gone", false);
    $("answer").classList.toggle("away", st !== "ringing" && st !== "answering");   // 話している間は「切る」が「出る」の場所へ
    $("answer").disabled = st !== "ringing";
    $("cut").classList.toggle("gone", false);
    $("cut").disabled = st === "rejecting" || st === "hanging";
    $("cut").classList.toggle("talk", st === "answering" || talking);
    $("cut").classList.toggle("quiet", !(st === "answering" || talking));
    clearInterval(timerId);
    if (talking) {
      tick();
      timerId = setInterval(tick, 500);
    }
  }

  function tick() { $("timer").textContent = CB.mmss((Date.now() - base) / 1000); }

  function finish(text) {
    st = "closed";
    clearInterval(timerId);
    if (talk) { talk.stop(); talk = null; }
    $("meta").hidden = true;
    $("label").hidden = true;
    $("apptag").hidden = true;
    $("rest").hidden = true;
    $("timer").hidden = true;
    $("name").textContent = text;
    $("name").className = "msg";
    $("answer").classList.add("gone");
    $("cut").classList.add("gone");
    $("btns").hidden = true;
    clearTimeout(closeId);
    // 長い案内（15 文字超＝f7video・f7cut・f7ring 等）は読み切れるよう 6 秒、短い終了文は 2.5 秒
    closeId = setTimeout(function () { window.close(); }, text.length > 14 ? 6000 : 2500);
  }

  $("answer").addEventListener("click", function () {
    if (st !== "ringing") return;
    link.send({ t: "answer" });
    st = "answering";
    draw();
    if (!talk) {
      talk = new CB.Talk(function (buf) { if (st === "active") link.sendBin(buf); }, Kit.note);
    }
  });

  $("cut").addEventListener("click", function () {
    if (st !== "ringing" && st !== "answering" && st !== "active") return;
    link.send({ t: "cut" });
    $("cut").disabled = true;
    $("answer").disabled = true;
  });

  window.cbRing = { state: function () { return st; } };   // 試験の目安
})();
