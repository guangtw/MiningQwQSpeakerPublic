'use strict';
const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const path=require('node:path');
const vm=require('node:vm');
const source=fs.readFileSync(path.resolve(__dirname,'../../src/main/resources/com/example/screening/viewer.js'),'utf8');

async function setup(quality,relay=true,grant=null,settings={}) {
    const posts=[], offers=[], audio=[], callbacks=[], timers=[], sockets=[];
    const video={videoWidth:640,srcObject:null,plays:0,async play(){this.plays++;},
        requestVideoFrameCallback(f){callbacks.push(f);}};
    const sink={muted:false,srcObject:null,plays:0,paused:true,
        async play(){assert.ok(this.muted);this.plays++;this.paused=false;},
        pause(){this.paused=true;}};
    class MediaStream {
        constructor(tracks=[]) { this.tracks=tracks; }
        getTracks(){return this.tracks.slice();}
        getVideoTracks(){return this.getTracks().filter(t=>t.kind==='video');}
        addTrack(t){this.tracks.push(t);}
        removeTrack(t){this.tracks=this.tracks.filter(x=>x!==t);}
    }
    class Peer {
        constructor(options){
            this.options=options;
            this.closed=false;this.connectionState='new';this.signalingState='stable';
            sockets.push(this);
        }
        addTransceiver(kind){this.kind=kind;}
        close(){this.closed=true;}
        track(kind) {
            const track={kind,stopped:false,stop(){this.stopped=true;}};
            this.ontrack({track});
            return track;
        }
        connect(){this.connectionState='connected';this.onconnectionstatechange();}
    }
    const wire={connect(){return wire;}};
    class Context {
        audioWorklet={async addModule(){}};
        createGain(){return {...wire,gain:{}};}
        createMediaStreamSource(stream){audio.push(...stream.getTracks());return wire;}
        async resume(){}
        async close(){}
    }
    let port,receive,disconnect;
    const link={
        async config(){
            if (grant) {
                if (!grant.pending) { grant.pending=true; return {pending:true}; }
                await grant.wait;
            }
            return {relay,quality,waiting:true,sound:true,...settings};
        },
        async describe(pc,type,restart,viewId) {
            assert.equal(pc.kind,'video');
            assert.equal(pc.options.iceServers.length,0);
            return JSON.stringify({type,viewId,sdp:'local-only'});
        },
        async send(type,id,body){
            if (type==='standby' || type==='offer') assert.equal(JSON.parse(body).viewId,id);
            posts.push(type);
        }, async call(url){posts.push(url);},
        poll(onEvent,onClose){receive=onEvent;disconnect=onClose;},
        async publish(pc,key){offers.push({pc,key});}, async accept(){}, async route(){return 'host';},
        close(){posts.push('closed');}
    };
    const boot=vm.runInNewContext(source,{StageLink:link,window:{addEventListener(){}},document:{getElementById:()=>video},
        MediaStream, Audio:class {constructor(){return sink;}},
        RTCPeerConnection:Peer, AudioContext:Context,setTimeout(fn){timers.push(fn);},
        AudioWorkletNode:class { constructor(){port=this.port={};} connect(){return wire;} }});
    const turn=()=>new Promise(resolve=>setImmediate(resolve));
    if (grant) {
        await turn();
        assert.ok(grant.pending);
        assert.deepEqual(offers,[]);
        assert.deepEqual(posts,[]);
        assert.deepEqual(audio,[]);
        assert.equal(receive,undefined);
        grant.release();
    }
    await boot;
    const event=async(type,body='',id='seat')=>{receive({type,id,body});await turn();};
    return {video,sink,offers,audio,posts,callbacks,timers,sockets,event,disconnect,turn,
        frame:()=>callbacks.shift()(),pcm:()=>port.onmessage({data:new Uint8Array(3840)})};
}

test('loading the page cannot open a peer, send a signal or start audio before grant',async()=>{
    const grant={};
    grant.wait=new Promise(resolve=>grant.release=resolve);
    const c=await setup(2,true,grant);
    assert.deepEqual(c.offers.map(o=>o.key),['v','a']);
    c.disconnect();
});

test('independent WHEP audio never attaches to or restarts the visible video',async()=>{
    for (const reversed of [true,false]) {
        const c=await setup(2);
        assert.deepEqual(c.offers.map(o=>o.key),['v','a']);
        const [{pc:v},{pc:a}]=c.offers;
        const sound=reversed ? a.track('audio') : null;
        const picture=v.track('video');
        const current=sound || a.track('audio');
        await c.turn();
        assert.deepEqual(c.audio,[current]);
        assert.deepEqual(Array.from(c.sink.srcObject.getTracks()),[current]);
        assert.ok(c.sink.muted && !c.sink.paused);
        assert.deepEqual(Array.from(c.video.srcObject.getTracks()),[picture]);
        assert.equal(c.video.plays,1);
        v.connect();
        assert.ok(!c.posts.includes('connected'));
        a.connect();
        c.frame();
        c.pcm();
        await c.turn();
        c.timers.forEach(f=>f());
        assert.equal(c.posts.filter(x=>x==='keyframe').length,1);
        assert.equal(c.posts.filter(x=>x==='connected').length,1);
        assert.ok(c.posts.includes('phase-frame') && c.posts.includes('pcm'));
        await c.event('video','0');
        assert.ok(picture.stopped && v.closed && !a.closed && !current.stopped);
        assert.ok(!c.sink.paused && c.sink.srcObject.getTracks()[0]===current);
        assert.equal(c.video.srcObject,null);
        await c.event('video','1');
        const replacement=c.offers[2].pc;
        v.track('video');
        const next=replacement.track('video');
        assert.deepEqual(Array.from(c.video.srcObject.getTracks()),[next]);
        c.frame();
        assert.equal(c.posts.filter(x=>x==='phase-frame').length,2);
        assert.equal(c.sink.plays,1);
        c.disconnect();
        assert.ok(a.closed && replacement.closed);
        assert.ok(c.sink.paused && c.sink.srcObject===null);
    }
});

test('audio-only and direct seats keep their original tracks',async()=>{
    const solo=await setup(0);
    assert.deepEqual(solo.offers.map(o=>o.key),['a']);
    const track=solo.offers[0].pc.track('audio');
    await solo.turn();
    solo.pcm();
    await solo.turn();
    assert.deepEqual(solo.audio,[track]);
    assert.ok(solo.sink.muted && !solo.sink.paused && solo.sink.srcObject.getTracks()[0]===track);
    assert.ok(solo.posts.includes('connected') && solo.posts.includes('pcm'));
    assert.equal(solo.callbacks.length,0);
    solo.disconnect();
    const direct=await setup(2,false);
    await direct.event('offer');
    const pc=direct.offers[0].pc;
    pc.track('audio');
    pc.track('video');
    await direct.turn();
    assert.deepEqual(Array.from(direct.video.srcObject.getTracks(),t=>t.kind),['audio','video']);
    assert.equal(direct.sink.plays,0);
    direct.disconnect();
});

test('a late callback cannot claim a replacement picture or use its keyframe budget',async()=>{
    const c=await setup(2);
    const [{pc:first},{pc:audio}]=c.offers;
    const soundtrack=audio.track('audio');
    first.track('video');
    await c.turn();
    await c.event('video','0');
    await c.event('video','1','v1');
    const next=c.offers.at(-1);
    assert.equal(next.key,'v1');
    next.pc.track('video');
    first.connect();
    c.frame();
    assert.ok(!c.posts.includes('phase-frame') && !c.posts.includes('phase-frame-v1'));
    assert.ok(!c.posts.includes('keyframe'));
    next.pc.connect();
    c.frame();
    assert.ok(c.posts.includes('phase-video-v1') && c.posts.includes('phase-frame-v1'));
    assert.equal(c.posts.filter(t=>t==='keyframe').length,1);
    assert.ok(!audio.closed && !soundtrack.stopped && !c.sink.paused);
    c.disconnect();
});

test('a quick resume may reuse a local socket without negotiating while paused',async()=>{
    for (const action of ['resume','expired','close','newRelay']) {
        const settings={ice:[],policy:'all'};
        const c=await setup(2,true,null,settings);
        await c.event('video','0');
        assert.equal(c.offers.length,2);
        const spare=c.sockets[2];
        assert.equal(spare.options.iceServers.length,0);
        assert.equal(spare.options.iceCandidatePoolSize,1);
        assert.equal(spare.kind,undefined);
        if (action==='expired') c.timers.forEach(f=>f());
        if (action==='newRelay') {
            settings.policy='relay';
            settings.ice=[{urls:'turn:relay.invalid'}];
        }
        if (action!=='close') {
            await c.event('video','1','v1');
            const fresh=c.offers[2].pc;
            assert.equal(fresh===spare,action==='resume');
            c.timers.forEach(f=>f());
            assert.ok(!fresh.closed);
            if (action==='newRelay') assert.equal(fresh.options.iceTransportPolicy,'relay');
        }
        c.disconnect();
        assert.ok(c.sockets.every(p=>p.closed));
    }
});

test('no standby STUN or TURN traffic and a renewal cannot lower the original policy',async()=>{
    for (const policy of ['all','relay']) {
        const settings={policy,ice:[{urls:'turn:relay.invalid'}]};
        const c=await setup(2,true,null,settings);
        await c.event('video','0');
        assert.equal(c.sockets.length,2);
        settings.policy='all';
        settings.ice=[{urls:'turn:fresh.invalid'}];
        await c.event('video','1','v1');
        assert.equal(c.offers[2].pc.options.iceTransportPolicy,policy);
        assert.equal(c.offers[2].pc.options.iceServers[0].urls,'turn:fresh.invalid');
        c.disconnect();
    }
});

test('the private description has no outbound offer before resume and is claimed at most once',async()=>{
    for (const action of ['claimed','normal','other','policy','late','exit']) {
        const settings={policy:'all',ice:[]};
        const c=await setup(2,true,null,settings);
        const [{pc:old},{pc:audio}]=c.offers;
        audio.track('audio');
        await c.event('video','0','v1');
        const spare=c.sockets[2];
        assert.ok(old.closed);
        assert.equal(spare.kind,'video');
        assert.equal(c.offers.length,2);
        assert.equal(c.posts.filter(t=>t==='standby').length,1);
        assert.ok(!c.posts.includes('offer'));
        if (action==='policy') settings.policy='relay';
        if (action==='late') c.timers.forEach(f=>f());
        if (action!=='exit') {
            await c.event('video',action==='claimed'||action==='late'?'claimed':'1',action==='other'?'v2':'v1');
            if (action==='policy' || action==='other') {
                assert.ok(spare.closed);
                assert.equal(c.offers[2].pc.options.iceTransportPolicy,settings.policy);
            } else if (action!=='late') {
                assert.equal(c.offers.length,2);
                spare.track('video');
                await c.turn();
                c.frame();
                assert.ok(c.posts.includes('phase-frame-v1'));
            }
            assert.equal(c.posts.filter(t=>t==='offer').length,Number(action==='normal'));
        }
        assert.ok(!audio.closed && !c.sink.paused);
        c.disconnect();
        assert.ok(c.sockets.every(p=>p.closed));
    }
});

test('a wrong or duplicate track terminates the seat without a second audio sink',async()=>{
    for (const kind of ['duplicate','swapped']) {
        const c=await setup(2);
        if (kind==='duplicate') c.offers[1].pc.track('audio');
        c.offers[kind==='duplicate'?1:0].pc.track('audio');
        await c.turn();
        assert.ok(c.posts.includes('failed') && c.posts.includes('closed'));
        assert.equal(c.audio.length,0);
    }
});
