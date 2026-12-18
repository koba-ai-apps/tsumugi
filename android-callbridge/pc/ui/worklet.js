/* 話す時の音の係（AudioWorklet・16kHz）。
   取る側: マイクの音を 320 標本（20ms）ずつ Int16 にして頁へ（頁が WebSocket の binary で Python へ）。
   鳴らす側: Python から届いた Int16 を揺れの緩衝に溜めて鳴らす（狙い 60ms＝960 標本まで溜めてから鳴らし始める・
   200ms＝3200 標本を越えたら古い方を捨てて狙いまで詰める・空なら無音にして溜め直す）。 */
var FRAME = 320, TARGET = 960, MAX = 3200, SIZE = 16000;

class Bridge extends AudioWorkletProcessor {
  constructor() {
    super();
    this.cap = new Int16Array(FRAME);
    this.capN = 0;
    this.q = new Float32Array(SIZE);
    this.qr = 0; this.qw = 0; this.qn = 0;
    this.primed = false;
    this.st = { played: 0, under: 0, drop: 0, peakIn: 0, peakOut: 0, buffered: 0, frames: 0 };
    this.tick = 0;
    this.port.onmessage = (e) => { if (e.data instanceof ArrayBuffer) this.push(new Int16Array(e.data)); };
  }

  push(s) {
    for (let i = 0; i < s.length; i++) {
      if (this.qn === SIZE) { this.qr = (this.qr + 1) % SIZE; this.qn--; this.st.drop++; }
      this.q[this.qw] = s[i] / 32768;
      this.qw = (this.qw + 1) % SIZE;
      this.qn++;
    }
    if (this.qn > MAX) {
      const cut = this.qn - TARGET;
      this.qr = (this.qr + cut) % SIZE;
      this.qn -= cut;
      this.st.drop += cut;
    }
  }

  process(inputs, outputs) {
    const inp = inputs[0] && inputs[0][0];
    if (inp) {
      for (let i = 0; i < inp.length; i++) {
        let v = inp[i];
        v = v > 1 ? 1 : v < -1 ? -1 : v;
        const a = Math.abs(v);
        if (a > this.st.peakIn) this.st.peakIn = a;
        this.cap[this.capN++] = Math.round(v * 32767);
        if (this.capN === FRAME) {
          this.port.postMessage(this.cap.buffer, [this.cap.buffer]);
          this.cap = new Int16Array(FRAME);
          this.capN = 0;
          this.st.frames++;
        }
      }
    }
    const out = outputs[0];
    const ch = out[0];
    if (!this.primed && this.qn >= TARGET) this.primed = true;
    for (let i = 0; i < ch.length; i++) {
      if (this.primed && this.qn > 0) {
        const v = this.q[this.qr];
        this.qr = (this.qr + 1) % SIZE;
        this.qn--;
        ch[i] = v;
        this.st.played++;
        const a = Math.abs(v);
        if (a > this.st.peakOut) this.st.peakOut = a;
      } else {
        ch[i] = 0;
      }
    }
    if (this.primed && this.qn === 0) { this.primed = false; this.st.under++; }
    for (let c = 1; c < out.length; c++) out[c].set(ch);
    if (++this.tick % 32 === 0) {   // 0.25 秒ごとに様子を頁へ（試験と記録の目安）
      this.st.buffered = this.qn;
      this.port.postMessage(Object.assign({}, this.st));
    }
    return true;
  }
}

registerProcessor("cb-bridge", Bridge);
