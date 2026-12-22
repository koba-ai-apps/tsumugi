/* 着信の小窓。鳴った時に Python が起こす（画面の右下）。「出る」で音を始め、終わったら終了文を出して自分で閉じる（短い文は 2.5 秒・長い案内は 6 秒）。
   形（0.3.0）: 上に状態の帯・中央に回線のピルと名前・上の段「出る」・下の段「切る」。「切る」はいつも下の段（出た後も「出る」の場所へ寄せない）。 */
(function () {
  "use strict";
  var $ = function (id) { return document.getElementById(id); };
  var st = "idle", name = "", app = "", away = false, base = 0, timerId = 0, closeId = 0, talk = null;

  var link = CB.connect("ring", {
    json: function (m) { if (m.t === "state") onState(m); else if (m.t === "status") onStatus(m); },
    binary: function (b) { if (talk && st === "active") talk.play(b); },
    close: function () { if (!done(st)) finish("切れました"); }
  });

  function onStatus(m) {
    // 受け手の判定（トレイの印と同じ）。帯の読み上げ・マウスを乗せた時の一言に使う。帯の強さは通話の様子（state）で決める
    $("band").title = m.hint || "";
  }

  // 帯を描く（level＝calm|muted|ring|talk|warn|bad）。読み上げの名前は「状態: <ピル>、<一言>」。
  // clock（通話の経過 " 01:24"）は見せるだけ＝aria-hidden の別の字へ入れ、読み上げの名前と帯（role=status）の読み上げには入れない（毎秒読み上げさせない）
  function band(level, pill, msg, clock) {
    $("band").setAttribute("data-level", level);
    var p = $("bandPill");
    p.textContent = pill;
    if (clock) {
      var c = document.createElement("span");
      c.className = "clock";
      c.setAttribute("aria-hidden", "true");
      c.textContent = clock;
      p.appendChild(c);
    }
    $("bandMsg").textContent = msg;
    $("band").setAttribute("aria-label", "状態: " + pill + (msg ? "、" + msg : ""));
  }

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
    var ending = st === "rejecting" || st === "hanging";
    $("btns").classList.remove("gone");
    $("apptag").classList.remove("gone");
    $("apptag").textContent = app === "line" ? "LINE 通話" : "電話";
    $("name").textContent = name;
    $("name").title = name;   // 長くて …（末尾を省略）になった時に全部が読める
    $("name").className = "name";
    // 上の段（出る）は鳴っている間だけ。出た後は場所を空けたまま（visibility）。下の段（切る）はいつも同じ場所
    $("answer").classList.toggle("gone", st !== "ringing");
    $("answer").disabled = st !== "ringing";
    $("cut").classList.remove("gone");
    $("cut").disabled = ending;
    $("cut").classList.toggle("talk", st === "answering" || talking);
    clearInterval(timerId);
    if (ending) band("muted", "切っています", "");
    else if (st === "ringing") band("ring", "着信中", "接続先の電話から");
    else if (away) band("warn", "つなぎ直しています", "");
    else if (st === "answering") band("talk", "接続中", "接続先の電話");
    else {
      tick();
      timerId = setInterval(tick, 500);
    }
  }

  function tick() {
    var t = " " + CB.mmss((Date.now() - base) / 1000);
    var c = $("band").getAttribute("data-level") === "talk" ? $("bandPill").querySelector(".clock") : null;
    if (c) c.textContent = t;   // 秒だけ替わる時は見える字だけ（帯の読み上げは替えない）
    else band("talk", "通話中", "接続先の電話", t);
  }

  function finish(text) {
    st = "closed";
    clearInterval(timerId);
    if (talk) { talk.stop(); talk = null; }
    band("muted", "通話終了", "");
    $("apptag").classList.add("gone");   // 場所は空けたまま（見えないだけ）
    $("name").textContent = text;
    $("name").removeAttribute("title");
    $("name").className = "msg";
    $("answer").classList.add("gone");
    $("cut").classList.add("gone");
    $("btns").classList.add("gone");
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
