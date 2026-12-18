/* 頁と受け手（Python）の間の WebSocket と、話す時の音（AudioWorklet）。言葉は README の「頁と Python の間」。 */
(function () {
  "use strict";
  var K = new URLSearchParams(location.search).get("k") || "";

  function connect(kind, on) {
    var ws = new WebSocket("ws://" + location.host + "/ws?k=" + encodeURIComponent(K) + "&w=" + kind);
    ws.binaryType = "arraybuffer";
    ws.onmessage = function (e) {
      if (typeof e.data === "string") {
        var m;
        try { m = JSON.parse(e.data); } catch (x) { return; }
        if (on.json) on.json(m);
      } else if (on.binary) {
        on.binary(e.data);
      }
    };
    ws.onopen = function () { if (on.open) on.open(); };
    ws.onclose = function () { if (on.close) on.close(); };
    return {
      ws: ws,
      send: function (m) { if (ws.readyState === 1) ws.send(JSON.stringify(m)); },
      sendBin: function (b) { if (ws.readyState === 1 && ws.bufferedAmount < 64000) ws.send(b); }
    };
  }

  // 話す時の音: 16kHz の AudioContext・AudioWorklet で 20ms（320 標本）の Int16 を出し入れする。
  // 呼ぶのは利用者が押した時（「出る」）＝AudioContext を resume できる。onFrame(ArrayBuffer) にマイクの枠が来る。
  function Talk(onFrame, onNote) {
    var self = this;
    self.stats = null;
    self.ctx = new AudioContext({ sampleRate: 16000, latencyHint: "interactive" });
    self.ctx.resume();
    self.ready = self.ctx.audioWorklet.addModule("worklet.js?k=" + encodeURIComponent(K)).then(function () {
      self.node = new AudioWorkletNode(self.ctx, "cb-bridge", { numberOfInputs: 1, numberOfOutputs: 1, outputChannelCount: [1] });
      self.node.connect(self.ctx.destination);
      self.node.port.onmessage = function (e) {
        if (e.data instanceof ArrayBuffer) onFrame(e.data);
        else { self.stats = e.data; window.cbStats = e.data; }
      };
      return navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } })
        .then(function (stream) {
          self.stream = stream;
          self.ctx.createMediaStreamSource(stream).connect(self.node);
        }, function () { onNote("マイクが使えません（相手にこちらの声は届きません）"); });
    }, function () { onNote("音を出せません"); });
  }
  Talk.prototype.play = function (buf) {
    if (this.node) this.node.port.postMessage(buf, [buf]);
  };
  Talk.prototype.stop = function () {
    if (this.stream) this.stream.getTracks().forEach(function (t) { t.stop(); });
    try { this.ctx.close(); } catch (x) { /* 閉じ済み */ }
  };

  function mmss(s) {
    s = Math.max(0, Math.floor(s));
    var h = Math.floor(s / 3600), m = Math.floor(s / 60) % 60, x = s % 60;
    return (h ? h + ":" + (m < 10 ? "0" : "") : "") + m + ":" + (x < 10 ? "0" : "") + x;
  }

  window.CB = { K: K, connect: connect, Talk: Talk, mmss: mmss };
})();
