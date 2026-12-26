'use strict';
(async () => {
    const link=StageLink;
    const peers=new Map();
    let ctx, node, ended=false, announced=false, rendered, picture='v', spare;
    const video=document.getElementById('screen');
    // Chromium needs a playing sink to pull incoming WebRTC audio on some
    // backends. Give WHEP its own muted sink, kept alive across video re-joins.
    // Only the worklet may feed the stage speakers.
    const soundtrack=new Audio();
    soundtrack.muted=true;
    const phase=(name,lease)=>link.call('phase-'+name+(lease && lease!=='v'?'-'+lease:'')).catch(()=>{});
    const media=new MediaStream();
    function releaseSpare() {
        if (spare) spare.close();
        spare=undefined;
    }
    function close() {
        if (ended) return;
        ended=true;
        link.close();
        releaseSpare();
        for (const peer of peers.values()) peer.close();
        peers.clear();
        if (ctx) ctx.close().catch(()=>{});
        soundtrack.pause();
        soundtrack.srcObject=null;
        video.srcObject=null;
    }
    function fail() {
        if (ended) return;
        phase('failed');
        link.send('failed').catch(()=>{});
        close();
    }
    window.addEventListener('pagehide',close);
    window.addEventListener('unhandledrejection',fail);
    try {
        let config=await link.config();
        while (!ended && config.pending) config=await link.config();
        if (ended) return;
        const {quality,policy,waiting,relay,sound:hasAudio}=config;
        async function ready() {
            if (ended || announced) return;
            announced=true;
            await link.send('connected');
            const route=relay?'relay':await link.route(peers.get('direct'));
            if (route) await link.send('route','',route);
        }
        let pending=Promise.resolve(), count=0;
        async function sound(stream) {
            ctx=new AudioContext({sampleRate:48000,latencyHint:'interactive'});
            await ctx.audioWorklet.addModule('stereo.js');
            if (ended) return;
            await ctx.resume();
            if (ended) return;
            phase('audio');
            node=new AudioWorkletNode(ctx,'stage-soundtrack',{channelCount:2,channelCountMode:'explicit'});
            const zero=ctx.createGain();
            zero.gain.value=0;
            node.connect(zero).connect(ctx.destination);
            node.port.onmessage=e=>{
                if (ended || count>=4) return;
                if (quality===0 && !announced) ready();
                count++;
                pending=pending.then(()=>link.call('pcm',e.data)).then(()=>count--).catch(fail);
            };
            ctx.createMediaStreamSource(stream).connect(node);
        }
        function acceptTrack(pc,key,{track},lease) {
            if (track.kind==='video' && quality===0) return fail();
            if (relay && track.kind!==(key==='v'?'video':'audio')) return fail();
            if (track.kind==='audio' && (ctx || !hasAudio)) return fail();
            if (media.getTracks().some(t=>t.kind===track.kind)) return fail();
            phase(track.kind==='video'?'video':'sound',lease);
            if (track.kind==='audio') {
                const stream=new MediaStream([track]);
                sound(stream).catch(fail);
                if (relay) {
                    soundtrack.srcObject=stream;
                    soundtrack.play().catch(e=>{ if (!ended && e.name!=='AbortError') fail(); });
                    return;
                }
            }
            media.addTrack(track);
            if (video.srcObject !== media) video.srcObject=media;
            if (track.kind==='video') {
                const frame=()=>{
                    if (ended || peers.get(key)!==pc || rendered===pc || !video.videoWidth) return;
                    rendered=pc;
                    phase('frame',lease);
                    ready().catch(fail);
                };
                if (video.requestVideoFrameCallback) video.requestVideoFrameCallback(frame);
                else video.onplaying=frame;
            }
            video.play().catch(e=>{ if (peers.get(key)===pc && e.name!=='AbortError') fail(); });
        };
        // A rapid toggle otherwise waits for a full ICE gather before we can
        // even request video. Only prepare local sockets, never a transceiver,
        // offer, remote STUN/TURN request or WHEP session while paused.
        function localOnly(settings) {
            return settings.ice?.length===0 && settings.policy!=='relay' && policy!=='relay';
        }
        function prepareLocal() {
            if (ended || !localOnly(config)) return;
            try {
                const local=new RTCPeerConnection({iceServers:[],iceCandidatePoolSize:1});
                spare=local;
                setTimeout(()=>{ if (spare===local) releaseSpare(); },3000);
            } catch { /* No pooling support. Gather normally on resume. */ }
        }
        function peer(key,lease,settings=config) {
            const pc=key==='v' && spare && localOnly(settings)?spare:
                new RTCPeerConnection({iceServers:settings.ice,
                    iceTransportPolicy:policy==='relay'?'relay':settings.policy||'all'});
            if (key==='v') {
                if (pc===spare) spare=undefined;
                else releaseSpare();
            }
            peers.set(key,pc);
            let lostAt=0, requested=false;
            pc.ontrack=event=>{
                if (peers.get(key)===pc) acceptTrack(pc,key,event,lease);
            };
            pc.onconnectionstatechange=()=>{
                if (ended || peers.get(key)!==pc) return;
                if (pc.connectionState==='failed' && (relay || !announced)) { fail(); return; }
                if (pc.connectionState==='connected') {
                    lostAt=0;
                    phase('connected');
                    // A late WHEP subscriber can receive only inter frames for seconds.
                    // Request a fresh keyframe after DTLS, not when the offer is created.
                    if (key==='v' && !requested) {
                        requested=true;
                        const refresh=()=>{
                            if (!ended && peers.get(key)===pc && pc.connectionState==='connected' && rendered!==pc)
                                link.send('keyframe',lease).catch(()=>{});
                        };
                        refresh();
                        setTimeout(refresh,900);
                        setTimeout(refresh,2100);
                    }
                    if (waiting && [...peers.values()].every(p=>p.connectionState==='connected')) ready();
                }
                if (!lostAt && ['disconnected','failed'].includes(pc.connectionState)) {
                    const stamp=lostAt=Date.now();
                    const stalled=()=>!ended && peers.get(key)===pc && lostAt===stamp;
                    setTimeout(()=>{
                        if (!stalled()) return;
                        if (relay) fail();
                        else link.send('restart').catch(fail);
                    },2000);
                    if (!relay) setTimeout(()=>{ if (stalled()) fail(); },10000);
                }
            };
            return pc;
        }
        async function subscribe(key,renew=false) {
            if (ended || peers.has(key)) return;
            const lease=key==='v'?picture:undefined;
            let settings=config;
            if (renew) {
                try { settings=await link.config(); }
                catch (error) { if (!ended && picture===lease) throw error; return; }
            }
            if (ended || peers.has(key) || key==='v' && picture!==lease) return;
            const pc=peer(key,lease,settings);
            pc.addTransceiver(key==='v'?'video':'audio',{direction:'recvonly'});
            try { await link.publish(pc,lease||key,'offer',false,lease); }
            catch (e) { if (peers.get(key)===pc) throw e; }
        }
        function pausePicture() {
            const old=peers.get('v');
            peers.delete('v');
            picture=undefined;
            rendered=undefined;
            for (const track of media.getVideoTracks()) { media.removeTrack(track); track.stop(); }
            video.srcObject=null;
            old?.close();
            if (old) prepareLocal();
        }
        async function receive({type,id,body}) {
            if (relay) {
                if (type==='video') {
                    if (body==='0') pausePicture();
                    else if (quality>0 && !peers.has('v')) {
                        picture=/^v[1-9][0-9]{0,9}$/.test(id)?id:'v';
                        await subscribe('v',true);
                    }
                } else if (type==='relay') {
                    const key=body[0], pc=peers.get(key);
                    if (!pc || body[1]!=='|') return;
                    try { await link.accept(pc,body.slice(2),'answer',key==='v'?picture:undefined); }
                    catch (e) {
                        // A canceled WHEP answer must never tear down the independent PA.
                        if (peers.get(key)===pc) throw e;
                    }
                }
                return;
            }
            if (type!=='offer') return;
            phase('offer');
            const existing=peers.get('direct');
            if (existing && existing.signalingState!=='stable') return;
            const pc=existing || peer('direct');
            if (existing) await link.renew(pc);
            await link.accept(pc,body,'offer');
            await link.publish(pc,id,'answer');
            phase('answer');
        }
        link.poll(message=>receive(message).catch(fail),close);
        if (relay) {
            // Begin video negotiation first. Both subscriptions remain concurrent:
            // a slow decoder must never gate the soundtrack or audio-only seats.
            if (quality>0) subscribe('v').catch(fail);
            if (hasAudio) subscribe('a').catch(fail);
        }
    } catch { fail(); }
})();
