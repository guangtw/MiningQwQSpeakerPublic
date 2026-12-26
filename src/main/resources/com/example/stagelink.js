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
    let channel;
    function attach(dc) {
        if (channel || dc.label !== 'asset') return fail();
        channel = dc;
        dc.binaryType = 'arraybuffer';
        dc.onerror = fail;
        dc.onclose = fail;
        let accepted = 0, expected = 0, offset = 0, busy = false;
        const buffer = new Uint8Array(262144);
        let pending = Promise.resolve();
        dc.onmessage = event => {
            if (send) {
                if (event.data === 'ok' && accepted === size) {
                    done = true;
                    request('done','');
                } else if (event.data === 'next' && !busy) {
                    busy = true;
                    pending = pending.then(async () => {
                        if (accepted >= size) throw Error('end');
                        const block = await (await request('chunk')).arrayBuffer();
                        accepted += block.byteLength;
                        for (let i=0; i<block.byteLength; i+=32768) {
                            while (dc.bufferedAmount > 262144) await wait(10);
                            dc.send(block.slice(i,i+32768));
                        }
                        busy = false;
                    }).catch(fail);
                } else fail();
                return;
            }
            if (busy) return fail();
            if (typeof event.data === 'string') {
                if (expected || !/^[1-9]\d{0,8}$/.test(event.data)) return fail();
                expected = Number(event.data);
                busy = true;
                request('size',event.data).then(() => { busy = false; dc.send('next'); }).catch(fail);
                return;
            }
            const chunk = new Uint8Array(event.data);
            if (!chunk.length || chunk.length > 32768 || accepted+chunk.length > expected ||
                offset+chunk.length > buffer.length) return fail();
            buffer.set(chunk,offset);
            offset += chunk.length;
            accepted += chunk.length;
            if (offset === buffer.length || accepted === expected) {
                const block = buffer.slice(0,offset);
                busy = true;
                const last = accepted === expected;
                offset = 0;
                pending = pending.then(async () => {
                    await request('chunk',block);
                    if (last) {
                        await request('done','');
                        done = true;
                        dc.send('ok');
                    } else { busy = false; dc.send('next'); }
                }).catch(fail);
            }
        };
        dc.onopen = () => {
            state('open');
            pc.getStats().then(stats => {
                for (const transport of stats.values()) {
                    if (transport.type !== 'transport' || !transport.selectedCandidatePairId) continue;
                    const pair = stats.get(transport.selectedCandidatePairId);
                    const types = [stats.get(pair.localCandidateId)?.candidateType,
                        stats.get(pair.remoteCandidateId)?.candidateType];
                    const ipv6=(stats.get(pair.remoteCandidateId)?.address||'').includes(':');
                    state(types.includes('relay') ? 'relay' : ipv6 ? 'ipv6' : types.includes('srflx') ? 'srflx' :
                        types.includes('prflx') ? 'prflx' : 'host');
                }
            }).catch(() => {});
            if (send) dc.send(String(size));
        };
    }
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
        attach(pc.createDataChannel('asset',{ordered:true}));
        await publish();
        await remote();
    } else {
        pc.ondatachannel = e => attach(e.channel);
        await remote();
        await publish();
    }
})();