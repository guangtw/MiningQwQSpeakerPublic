'use strict';
const StageLink = (() => {
    const wait = ms => new Promise(resolve => setTimeout(resolve, ms));
    const profiles = [
        {width:0, height:0, fps:0, kbps:48, gb:'0.02'},
        {width:854, height:480, fps:15, kbps:450, gb:'0.23'},
        {width:1280, height:720, fps:30, kbps:1500, gb:'0.7'},
        {width:1920, height:1080, fps:30, kbps:2500, gb:'1.2'},
        {width:1920, height:1080, fps:60, kbps:4000, gb:'1.9'}
    ];
    let alive = true;
    const events = new AbortController();
    async function call(path, body, keepalive=false) {
        const response = await fetch(path, {method:body === undefined ? 'GET' : 'POST',
            headers:{'X-StageLink':'1'}, body, keepalive, cache:'no-store', redirect:'error',
            signal:path==='events'?events.signal:AbortSignal.timeout(6500)});
        if (!response.ok) throw Error('bridge');
        return response;
    }
    function send(type, id='', body='') {
        return call('event', JSON.stringify({type,id,body}), type==='end');
    }
    async function poll(receive, lost) {
        try {
            while (alive) {
                const deadline=setTimeout(()=>events.abort(),6500);
                let messages;
                try { messages=await (await call('events')).json(); }
                finally { clearTimeout(deadline); }
                if (!alive) break;
                for (const message of messages) receive(message);
            }
        } catch {
            if (alive) lost();
        }
    }
    // Both peers advertise stereo receive support. Do not change received descriptions.
    function stereo(description) {
        const opus = /^a=rtpmap:(\d+) opus\/48000\/2\r?$/mi.exec(description.sdp);
        if (!opus) return description;
        const sdp = description.sdp.replace(new RegExp('^a=fmtp:'+opus[1]+' ([^\\r\\n]+)','m'),
            (_,fmt) => 'a=fmtp:'+opus[1]+' '+fmt.split(';').filter(p =>
                !/^(sprop-)?stereo=/i.test(p.trim())).concat('stereo=1','sprop-stereo=1').join(';'));
        return {type:description.type,sdp};
    }
    async function renew(pc) {
        const fresh=await (await call('config')).json();
        if (pc.signalingState==='closed') return;
        const previous=pc.getConfiguration();
        // A renewed lease must never lower the privacy level of an existing seat.
        pc.setConfiguration({...previous,iceServers:fresh.ice,
            iceTransportPolicy:previous.iceTransportPolicy==='relay'?'relay':fresh.policy||'all'});
    }
    function gather(pc) {
        if (pc.iceGatheringState==='complete' || pc.signalingState==='closed' || !alive) return;
        return new Promise(resolve=>{
            // SDP is sent once. Publish as soon as the browser has finished
            // gathering, with the same bound for slow or unreachable servers.
            const timeout=setTimeout(done,2400);
            function done() {
                clearTimeout(timeout);
                pc.removeEventListener('icegatheringstatechange',check);
                pc.removeEventListener('signalingstatechange',check);
                events.signal.removeEventListener('abort',done);
                resolve();
            }
            function check() {
                if (pc.iceGatheringState==='complete' || pc.signalingState==='closed' || !alive) done();
            }
            pc.addEventListener('icegatheringstatechange',check);
            pc.addEventListener('signalingstatechange',check);
            events.signal.addEventListener('abort',done,{once:true});
            check();
        });
    }
    async function describe(pc, type, restart=false, viewId) {
        const local=type==='offer'?await pc.createOffer({iceRestart:restart}):await pc.createAnswer();
        await pc.setLocalDescription(stereo(local));
        await gather(pc);
        if (!alive || pc.signalingState === 'closed') return;
        const {sdp}=pc.localDescription;
        // Optional local correlation only. The game server passes raw SDP to
        // the relay and echoes this small per-viewer counter in its answer.
        const encoded = JSON.stringify(viewId?{type,sdp,viewId}:pc.localDescription);
        if (new TextEncoder().encode(encoded).length > 16384) throw Error('oversize');
        return encoded;
    }
    async function publish(pc, id, type, restart=false, viewId) {
        const encoded=await describe(pc,type,restart,viewId);
        if (encoded && alive && pc.signalingState!=='closed') await send(type,id,encoded);
    }
    function accept(pc, body, expected, viewId) {
        const description = JSON.parse(body);
        if (description.type !== expected || typeof description.sdp !== 'string') throw Error('role');
        if (viewId && description.viewId!==undefined && description.viewId!==viewId) return;
        return pc.setRemoteDescription({type:expected,sdp:description.sdp});
    }
    async function route(pc) {
        const stats = await pc.getStats();
        for (const pair of stats.values()) {
            if (pair.type !== 'candidate-pair' || !pair.nominated || pair.state !== 'succeeded') continue;
            const local = stats.get(pair.localCandidateId)?.candidateType;
            const remote = stats.get(pair.remoteCandidateId)?.candidateType;
            const ipv6=(stats.get(pair.remoteCandidateId)?.address||'').includes(':');
            return [local,remote].includes('relay') ? 'relay' : ipv6 ? 'ipv6' :
                local === 'host' && remote === 'host' ? 'host' : 'srflx';
        }
        return '';
    }
    return {profiles, call, send, poll, describe, publish, accept, renew, route, wait,
        config:async () => (await call('config')).json(), close:() => { alive=false; events.abort(); }};
})();
