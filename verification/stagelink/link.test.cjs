'use strict';
const {test}=require('node:test');
const assert=require('node:assert/strict');
const {getEventListeners}=require('node:events');
const fs=require('node:fs');
const path=require('node:path');
const vm=require('node:vm');
const code=fs.readFileSync(path.resolve(__dirname,'../../src/main/resources/com/example/screening/link.js'),'utf8');

async function offer(complete=false,restart=true) {
    const posts=[], timers=new Map();
    const link=vm.runInNewContext(code+'\nStageLink;',{
        AbortController,AbortSignal,TextEncoder,
        setTimeout(fn,time) { timers.set(fn,time); return fn; },
        clearTimeout(fn) { timers.delete(fn); },
        async fetch(path,opts) {
            assert.equal(path,'event');
            posts.push(JSON.parse(opts.body));
            return {ok:true};
        }
    });
    const pc=Object.assign(new EventTarget(),{
        signalingState:'stable',iceGatheringState:complete?'complete':'new',
        async createOffer({iceRestart}) {
            assert.equal(iceRestart,restart);
            return {type:'offer',sdp:'v=0\r\n'};
        },
        async setLocalDescription(desc) { this.localDescription=desc; }
    });
    const published=link.publish(pc,'v','offer',restart);
    await new Promise(resolve=>setImmediate(resolve));
    function clean() {
        for (const type of ['icegatheringstatechange','signalingstatechange'])
            assert.equal(getEventListeners(pc,type).length,0);
        assert.equal(timers.size,0);
    }
    return {pc,posts,timers,published,link,clean};
}

test('use the final SDP once, without an extra polling interval',async()=>{
    const {pc,posts,timers,published,clean}=await offer();
    assert.deepEqual([...timers.values()],[2400]);
    pc.iceGatheringState='gathering';
    pc.dispatchEvent(new Event('icegatheringstatechange'));
    assert.equal(posts.length,0);
    pc.localDescription.sdp+='a=end-of-candidates\r\n';
    pc.iceGatheringState='complete';
    pc.dispatchEvent(new Event('icegatheringstatechange'));
    pc.dispatchEvent(new Event('icegatheringstatechange'));
    await published;
    clean();
    assert.equal(posts.length,1);
    assert.deepEqual(JSON.parse(posts[0].body),pc.localDescription);
});

test('stop waiting immediately on either a peer close or a bridge shutdown',async()=>{
    for (const bridge of [false,true]) {
        const {pc,posts,published,link,clean}=await offer();
        if (bridge) link.close();
        else {
            pc.signalingState='closed';
            pc.dispatchEvent(new Event('signalingstatechange'));
        }
        await published;
        clean();
        assert.equal(posts.length,0);
    }
});

test('preparing an SDP description cannot send it',async()=>{
    const {pc,posts,published,link,clean}=await offer(true,false);
    await published;
    assert.equal(posts.length,1);
    const local=await link.describe(pc,'offer',false,'v1');
    assert.deepEqual(JSON.parse(local),{type:'offer',sdp:pc.localDescription.sdp,viewId:'v1'});
    assert.equal(posts.length,1);
    clean();
});

test('only the current WHEP answer can bind, including a legacy broker without tags',async()=>{
    const {pc,posts,published,link,clean}=await offer(true);
    await published;
    await link.publish(pc,'v2','offer',true,'v2');
    const fresh=JSON.parse(posts[1].body);
    assert.deepEqual(fresh,{type:'offer',sdp:pc.localDescription.sdp,viewId:'v2'});
    assert.equal(posts[1].id,'v2');
    const accepted=[];
    pc.setRemoteDescription=async description=>accepted.push(description);
    for (const viewId of ['v','v1','v12','v2',undefined]) {
        const body=JSON.stringify({viewId,type:'answer',sdp:'v=0\r\n'});
        await link.accept(pc,body,'answer','v2');
    }
    assert.equal(accepted.length,2);
    assert.ok(accepted.every(d=>d.viewId===undefined && d.type==='answer'));
    clean();
});

test('retain the existing ICE timeout and the already complete path',async()=>{
    for (const complete of [true,false]) {
        const {posts,published,timers,clean}=await offer(complete);
        if (!complete) {
            assert.deepEqual([...timers.values()],[2400]);
            [...timers.keys()][0]();
        }
        await published;
        clean();
        assert.equal(posts.length,1);
    }
});
