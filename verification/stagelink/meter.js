// The render quantum need not divide the 960-sample transport frame.
class Meter extends AudioWorkletProcessor {
    constructor() {
        super();
        this.samples = new Float32Array(960);
        this.offset = 0;
        this.blocks = 0;
    }
    process(inputs) {
        const src = inputs[0][0];
        if (!src || this.blocks >= 150) return true;
        if (!this.blocks && !this.offset && !src.some(v => Math.abs(v) > 0.02)) return true;
        for (let start = 0; start < src.length && this.blocks < 150;) {
            const count = Math.min(src.length - start, 960 - this.offset);
            this.samples.set(src.subarray(start, start + count), this.offset);
            this.offset += count;
            start += count;
            if (this.offset === 960) {
                this.port.postMessage(this.samples.buffer, [this.samples.buffer]);
                this.samples = new Float32Array(960);
                this.offset = 0;
                this.blocks++;
            }
        }
        return true;
    }
}
registerProcessor('meter', Meter);
