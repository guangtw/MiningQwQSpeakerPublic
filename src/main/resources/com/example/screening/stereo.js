'use strict';
class StageSoundtrack extends AudioWorkletProcessor {
    constructor() {
        super();
        this.samples = new Int16Array(1920);
        this.offset = 0;
    }
    process(inputs) {
        const left = inputs[0][0], right = inputs[0][1] || left;
        if (!left) return true;
        for (let i=0; i<left.length; i++) {
            this.samples[this.offset++] = Math.max(-32768,Math.min(32767,left[i]*32768));
            this.samples[this.offset++] = Math.max(-32768,Math.min(32767,right[i]*32768));
            if (this.offset === 1920) {
                this.port.postMessage(this.samples.buffer,[this.samples.buffer]);
                this.samples = new Int16Array(1920);
                this.offset = 0;
            }
        }
        return true;
    }
}
registerProcessor('stage-soundtrack', StageSoundtrack);
