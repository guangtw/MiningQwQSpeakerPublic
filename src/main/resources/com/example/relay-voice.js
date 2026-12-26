'use strict';
// A dedicated loopback page, no capture permissions, peer connection or network endpoints.
(async()=>{
    let closed=false, codec, stamp=0, pending=Promise.resolve(), queued=0;
    function stop(){
        closed=true;
        if (codec && codec.state!=='closed') codec.close();
    }
    function fail(){
        if (closed) return;
        stop();
        request('error','').catch(()=>{});
    }
    window.addEventListener('pagehide',stop);
    window.addEventListener('unhandledrejection',fail);
    async function request(path,body){
        const r=await fetch(path,{method:body===undefined?'GET':'POST',body,
            cache:'no-store',redirect:'error',headers:{'X-StageLink':'1'},signal:AbortSignal.timeout(2500)});
        if(!r.ok) throw Error('local');
        return r;
    }
    function emit(path,bytes){
        if (closed || queued>=5) return;
        queued++;
        pending=pending.then(()=>request(path,bytes)).then(()=>queued--).catch(fail);
    }
    try {
        const {send}=await (await request('config')).json();
        const common={codec:'opus',sampleRate:48000,numberOfChannels:1};
        if(send) {
            const cfg={...common,bitrate:32000,opus:{format:'opus',frameDuration:20000}};
            if(!(await AudioEncoder.isConfigSupported(cfg)).supported) throw Error('encoder');
            codec=new AudioEncoder({error:fail,output:chunk=>{
                if (chunk.byteLength>256 || !chunk.byteLength) return;
                const frame=new Uint8Array(chunk.byteLength);
                chunk.copyTo(frame);
                emit('opus',frame);
            }});
            codec.configure(cfg);
        } else {
            if(!(await AudioDecoder.isConfigSupported(common)).supported) throw Error('decoder');
            codec=new AudioDecoder({error:fail,output:frame=>{
                try {
                    if (frame.numberOfFrames!==960 || frame.numberOfChannels!==1 || frame.sampleRate!==48000) return;
                    const pcm=new Int16Array(960);
                    frame.copyTo(pcm,{planeIndex:0,format:'s16'});
                    emit('pcm',pcm);
                } finally { frame.close(); }
            }});
            codec.configure(common);
        }
        await request('state','connected');
        while(!closed) {
            const data=await (await request(send?'pcm':'opus')).arrayBuffer();
            if(!data.byteLength || closed) continue;
            if(send) {
                if(data.byteLength!==1920 || codec.encodeQueueSize>=4) continue;
                const frame=new AudioData({...common,format:'s16',numberOfFrames:960,timestamp:stamp,data});
                try { codec.encode(frame); } finally { frame.close(); }
            } else {
                if(data.byteLength>256 || codec.decodeQueueSize>=4) continue;
                codec.decode(new EncodedAudioChunk({type:'key',timestamp:stamp,duration:20000,data}));
            }
            stamp+=20000;
        }
    } catch { fail(); }
})();
