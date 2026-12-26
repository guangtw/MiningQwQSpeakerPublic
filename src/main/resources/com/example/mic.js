'use strict';
(async () => {
    const wait = ms => new Promise(resolve => setTimeout(resolve,ms));
    async function request(path,body) {
        const response = await fetch(path,{method:body === undefined ? 'GET' : 'POST',
            headers:{'X-StageLink':'1'},body});
        if (!response.ok) throw Error('bridge');
        return response;
    }
    let done = false;
    function fail() {
        if (done) return;
        done = true;
        request('error','').catch(() => {});
    }
    window.onunhandledrejection = fail;
    window.onerror = fail;
    const {send,size,ice,policy} = await (await request('config')).json();
    const pc = new RTCPeerConnection({iceServers:ice,iceTransportPolicy:policy||'all'});
    let lostAt=0;
    pc.addEventListener('connectionstatechange',()=>{
        if (pc.connectionState!=='disconnected') { lostAt=0; return; }
        lostAt=Date.now();
        setTimeout(()=>{if(lostAt && Date.now()-lostAt>=2000) fail();},2100);
    });
    const state = name => request('state',name).catch(fail);
    state(send ? 'sending' : 'receiving');
    pc.oniceconnectionstatechange = () => state('ice-' + pc.iceConnectionState);
    pc.onconnectionstatechange = () => {
        if (pc.connectionState === 'failed') fail();
    };

    const audio=new AudioContext({sampleRate:48000,latencyHint:'interactive'});
    await audio.audioWorklet.addModule('audio.js');
    await audio.resume();
    const node=new AudioWorkletNode(audio,'stage-audio',{processorOptions:{send},outputChannelCount:[1]});
    if(send) {
        const stream=audio.createMediaStreamDestination();
        node.connect(stream);
        const sender=pc.addTrack(stream.stream.getAudioTracks()[0],stream.stream);
        const params=sender.getParameters();
        if(params.encodings.length) {
            params.encodings[0].maxBitrate=32000;
            await sender.setParameters(params);
        }
        (async()=>{
            while(!done) {
                const data=await (await request('pcm')).arrayBuffer();
                if(data.byteLength) node.port.postMessage(data,[data]);
            }
        })().catch(fail);
    } else {
        let queued=0, pending=Promise.resolve();
        node.port.onmessage=e=>{
            if(queued>=4) return;
            queued++;
            pending=pending.then(()=>request('pcm',e.data)).then(()=>queued--).catch(fail);
        };
        const mute=audio.createGain();
        mute.gain.value=0;
        node.connect(mute).connect(audio.destination);
        pc.ontrack=({track})=>{
            if(track.kind!=='audio') return fail();
            const player=document.createElement('audio');
            player.muted=true;
            document.body.appendChild(player);
            player.srcObject=new MediaStream([track]);
            player.play();
            audio.createMediaStreamSource(player.srcObject).connect(node);
        };
    }
    pc.onconnectionstatechange=()=>{
        if(pc.connectionState==='connected') state('connected');
        if(pc.connectionState==='failed' || pc.connectionState==='closed') fail();
    };
    async function publish() {
        state('gather');
        await pc.setLocalDescription();
        const start = performance.now();
        while (pc.iceGatheringState !== 'complete' && performance.now()-start < 6500) await wait(60);
        await request('signal',JSON.stringify(pc.localDescription));
    }
    async function remote() {
        while (!done) {
            const text = await (await request('signal')).text();
            if (text) {
                const description = JSON.parse(text);
                if (description.type !== (send ? 'answer' : 'offer')) throw Error('role');
                await pc.setRemoteDescription({type:description.type,sdp:description.sdp});
                state('remote');
                return;
            }
            await wait(120);
        }
    }
    if (send) {

        await publish();
        await remote();
    } else {

        await remote();
        await publish();
    }
})();