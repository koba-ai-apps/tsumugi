/* 写し元: 別アプリの共通部品 kit.js（開き方・閉じ方の共通部品・画面の決まり）。電話つなぎで使う所だけ写した（⚙ の頁は使わない）。
   値は android-common の Kit.java と同じ。元が変わったら写し直す。ブラウザの確認窓・警告窓・入力窓は使わない。
   Kit.note(字)                     … 画面の下に重ねる札（3秒）
   Kit.twoPress(釦, 構えの字, 動き)   … 2回押し（1回目で字が替わり、3秒の内の2回目で動く・0.4 秒より早い2回目は数えない） */
(function () {
  "use strict";
  var K = { NOTE_MS: 3000, TWO_PRESS_MS: 3000, TWO_PRESS_MIN_MS: 400 };
  K.secondOk = function (armedAt) { return Date.now() - armedAt >= K.TWO_PRESS_MIN_MS; };

  var noteEl = null, noteTimer = 0;
  K.note = function (msg) {
    if (!msg) return;
    if (!noteEl || !noteEl.isConnected) {
      noteEl = document.createElement("div");
      noteEl.className = "kit-note";
      noteEl.setAttribute("role", "status");
      noteEl.setAttribute("aria-live", "polite");
      document.body.appendChild(noteEl);
    }
    noteEl.textContent = msg;
    void noteEl.offsetWidth;   // 出し直しの動きを効かせる
    noteEl.classList.add("on");
    clearTimeout(noteTimer);
    noteTimer = setTimeout(function () { noteEl.classList.remove("on"); }, K.NOTE_MS);
  };

  K.twoPress = function (btn, armedText, fn, ms) {
    var label = null, timer = 0, armed = false, armedAt = 0;
    function reset() {
      armed = false;
      clearTimeout(timer);
      btn.classList.remove("kit-armed");
      if (label !== null) btn.textContent = label;
    }
    btn.addEventListener("click", function (e) {
      e.preventDefault();
      if (armed && !K.secondOk(armedAt)) return;
      if (armed) {
        reset();
        fn.call(btn, e);
        return;
      }
      label = btn.textContent;
      armed = true;
      armedAt = Date.now();
      btn.textContent = armedText;
      btn.classList.add("kit-armed");
      timer = setTimeout(reset, ms || K.TWO_PRESS_MS);
    });
    return { reset: reset };
  };

  window.Kit = K;
})();
