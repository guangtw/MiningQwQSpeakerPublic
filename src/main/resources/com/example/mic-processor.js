'use strict';
class StageAudio extends AudioWorkletProcessor {
    constructor({processorOptions:{send}}) {
        super();
        this.send=send;
        this.samples=new Int16Array(960);
        this.offset=0;
        this.queue=[];
        this.port.onmessage=e=>{
            if(this.queue.length>=4) { this.queue.shift(); this.offset=0; }
            this.queue.push(new Int16Array(e.data));
        };
    }
    process(inputs,outputs) {
        const output=outputs[0][0], input=inputs[0][0];
        for(let i=0;i<output.length;i++) {
            if(this.send) {
                if(!this.queue.length) break;
                output[i]=this.queue[0][this.offset++]/32768;
                if(this.offset===960) {this.offset=0;this.queue.shift();}
            } else if(input) {
                this.samples[this.offset++]=Math.max(-32768,Math.min(32767,input[i]*32768));
                if(this.offset===960) {
                    this.port.postMessage(this.samples.buffer,[this.samples.buffer]);
                    this.samples=new Int16Array(960);
                    this.offset=0;
                }
            }
        }
        return true;
    }
}
registerProcessor('stage-audio',StageAudio);
