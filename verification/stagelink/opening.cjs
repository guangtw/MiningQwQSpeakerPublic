// Real WebRTC between the shipped host and viewer pages. Only the game bridge and clock are simulated.
// Credentials stay in the Node process. Do not forward SDP, URLs or ICE candidates to stdout.
'use strict';
const {chromium} = require('playwright');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const {once} = require('node:events');
const path = require('node:path');
const {randomUUID} = require('node:crypto');
const {setTimeout: wait} = require('node:timers/promises');

const trace = (...args) => { if (process.env.STAGELINK_TRACE) console.log(...args); };
const root = process.argv[3] || path.resolve(__dirname, '../../src/main/resources/com/example/screening');
const address = process.env.TEST_RELAY;
assert.match(address, /^http:\/\/127\.0\.0\.1:\d+$/);
const auth = 'Basic ' + Buffer.from('stage:' + process.env.TEST_PASSWORD).toString('base64');
delete process.env.TEST_PASSWORD;
delete process.env.TEST_RELAY;
const endpoint = address + '/mq-' + randomUUID() + '/';
const sessions = new Set();
const servers = new Set();

async function exchange(publish, event) {
    const resource = endpoint + (publish ? 'whip' : 'whep');
    const {sdp, viewId} = JSON.parse(event.body);
    if (viewId !== undefined) {
        assert.ok(!publish && /^v[0-9]*$/.test(viewId) && viewId === event.id, 'invalid video subscription');
    }
    const start=Date.now();
    const response = await fetch(resource, {method:'POST', body:sdp, redirect:'error',
        signal:AbortSignal.timeout(6500), headers:{Authorization:auth, 'Content-Type':'application/sdp'}});
    trace('relay',publish?'publish':event.id[0]==='v'?'video':'audio',response.status,Date.now()-start);
    assert.equal(response.status, 201, 'WHIP/WHEP response');
    const location = response.headers.get('location');
    assert.match(location, /^\/mq-[a-f0-9-]+\/wh[ie]p\/[a-f0-9-]+$/);
    sessions.add(address + location);
    const prefix = publish ? '' : event.id[0] + '|';
    return {type:'relay', id:'', body:prefix + JSON.stringify({type:'answer', sdp:await response.text(), viewId})};
}

async function stagePage(browser, host, upstream) {
    const page = await browser.newPage({viewport:{width:960, height:540}});
    const token = '/' + randomUUID() + '/';
    const queue = [];
    const events = {};
    const state = {page, queue, events, posted:0, pcm:0, firstPcm:null, requests:0, problems:[]};
    page.on('pageerror', e => state.problems.push(e.name));
    await page.addInitScript(() => {
        const peers = [];
        window.readTransport = async () => {
            const result = {videoBytes:0, framesReceived:0, framesDecoded:0, keys:0, encodedKeys:0,
                audioSent:0, audioReceived:0, inputEnergy:0, receivedEnergy:0, samplesReceived:0};
            for (const pc of peers) for (const stats of (await pc.getStats()).values()) {
                if (stats.kind === 'audio') {
                    if (stats.type === 'outbound-rtp') result.audioSent += stats.packetsSent || 0;
                    if (stats.type === 'media-source') result.inputEnergy += stats.totalAudioEnergy || 0;
                    if (stats.type === 'inbound-rtp') {
                        result.audioReceived += stats.packetsReceived || 0;
                        result.receivedEnergy += stats.totalAudioEnergy || 0;
                        result.samplesReceived += stats.totalSamplesReceived || 0;
                    }
                }
                if (stats.type === 'outbound-rtp' && stats.kind === 'video')
                    result.encodedKeys += stats.keyFramesEncoded || 0;
                if (stats.type === 'inbound-rtp' && stats.kind === 'video') {
                    result.videoBytes += stats.bytesReceived;
                    result.framesReceived += stats.framesReceived || 0;
                    result.framesDecoded += stats.framesDecoded || 0;
                    result.keys += stats.keyFramesDecoded || 0;
                }
            }
            return result;
        };
        window.RTCPeerConnection = class extends RTCPeerConnection {
            constructor(...args) {
                super(...args);
                peers.push(this);
                const marks=this.marks={};
                this.addEventListener('iceconnectionstatechange',()=>{
                    if (['connected','completed'].includes(this.iceConnectionState)) marks.ice ??= Date.now();
                });
                this.addEventListener('connectionstatechange',()=>{
                    if (this.connectionState==='connected') marks.connected ??= Date.now();
                });
                this.addEventListener('track',e=>{
                    marks.track ??= Date.now();
                    e.track.addEventListener('unmute',()=>{ marks.unmuted ??= Date.now(); });
                });
            }
        };
        window.readPicture=async since=>{
            const pc=peers.findLast(p=>p.signalingState!=='closed' &&
                p.getReceivers().some(r=>r.track.kind==='video'));
            if (!pc) return null;
            const requestedMs=Date.now()-since;
            const stats=await pc.getStats();
            const timesMs=Object.fromEntries(Object.entries(pc.marks).map(([k,t])=>[k,t-since]));
            const result={requestedMs,returnedMs:Date.now()-since,timesMs};
            for (const entry of stats.values()) {
                if (entry.type!=='inbound-rtp' || entry.kind!=='video') continue;
                // No candidate addresses, SDP, source IDs or track labels.
                for (const key of ['packetsReceived','packetsLost','framesReceived','framesDecoded',
                    'framesDropped','keyFramesDecoded','nackCount','pliCount','jitterBufferEmittedCount'])
                    if (Number.isFinite(entry[key])) result[key]=entry[key];
                for (const key of ['totalDecodeTime','jitterBufferDelay','jitterBufferTargetDelay','jitter'])
                    if (Number.isFinite(entry[key])) result[key+'Ms']=Math.round(entry[key]*1000);
            }
            return result;
        };
    });
    if (!host) await page.addInitScript(() => {
        // Observe the actual decoded pixels independently of the application's "connected" event.
        const samples = window.samples = {frames:0, first:null, bands:null, visible:false, lastColour:null};
        const canvas = new OffscreenCanvas(120, 72);
        const ctx = canvas.getContext('2d', {willReadFrequently:true});
        document.addEventListener('DOMContentLoaded', () => {
            const video = document.querySelector('video');
            function frame(_,metadata) {
                const now = Date.now();
                samples.first ??= now;
                samples.frames++;
                if (video.videoWidth) {
                    ctx.drawImage(video, 0, 0, 120, 72);
                    const data = ctx.getImageData(0, 18, 120, 12).data;
                    const counts = [4, 2, 6, 1, 5, 3].map((expected, i) => {
                        let count = 0;
                        for (let row = 0; row < 12; row++) {
                            const p = (row*120 + i*20 + 10)*4;
                            const bits = (data[p]>100?4:0) + (data[p+1]>100?2:0) + (data[p+2]>100?1:0);
                            if (bits === expected) count++;
                        }
                        return count;
                    });
                    samples.visible = Math.min(...counts) >= 6;
                    if (samples.visible) {
                        if (samples.bands===null) {
                            samples.received=Number.isFinite(metadata.receiveTime)
                                ? Math.round(performance.timeOrigin+metadata.receiveTime) : null;
                            samples.decodingMs=Number.isFinite(metadata.processingDuration)
                                ? Math.round(metadata.processingDuration*1000) : null;
                        }
                        samples.bands ??= now;
                        samples.lastColour = now;
                    }
                }
                video.requestVideoFrameCallback(frame);
            }
            video.requestVideoFrameCallback(frame);
        });
    });
    state.offer=async event=>{
        const picture=!host && event.id.startsWith('v');
        if (picture) {
            state.leases=(state.leases||0)+1;
            state.requests=0; // one budget for each WHEP lease
            state.picture={offer:Date.now()};
            state.viewId=event.id;
            state.tagged ||= JSON.parse(event.body).viewId!==undefined;
        }
        const answer=await exchange(host,event);
        if (picture) {
            if (event.id==='v1') {
                // Simulate an old answer crossing pause and resume. The new
                // peer must ignore it even when both arrive in one poll.
                assert.ok(state.oldAnswer);
                queue.push(state.oldAnswer);
                state.injected=true;
            } else state.oldAnswer=answer;
            state.picture.answer=Date.now();
        }
        queue.push(answer);
    };
    // AudioWorklet modules are loaded by a worklet thread. Serve them over a real
    // loopback origin, using the same CSP-independent resource paths as the Java bridge.
    const server = http.createServer(async (req, res) => {
        res.setHeader('Cache-Control', 'no-store');
        if (!req.url.startsWith(token)) return res.writeHead(404).end();
        const file = req.url.slice(token.length);
        try {
            if (!file || ['host.js','cue.js','viewer.js','stereo.js','link.js','screen.css'].includes(file)) {
                const name = file || (host?'host-screening.html':'viewer-screening.html');
                const mime = !file?'text/html':file.endsWith('.js')?'application/javascript':'text/css';
                return res.writeHead(200, {'Content-Type': mime+'; charset=utf-8'}).end(fs.readFileSync(path.join(root,name)));
            }
            if (req.headers['x-stagelink'] !== '1') return res.writeHead(403).end();
            const json = data => res.writeHead(200, {'Content-Type':'application/json'}).end(JSON.stringify(data));
            if (file === 'config') return json({quality:2, ice:[], relay:true, waiting:!host, sound:true});
            if (file === 'events') {
                for (let i=0; !queue.length && !res.destroyed && i<40; i++) await wait(20);
                if (!res.destroyed) json(queue.splice(0));
                return;
            }
            const chunks = [];
            let size = 0;
            for await (const chunk of req) {
                if ((size += chunk.length) > 32768) throw Error('oversize');
                chunks.push(chunk);
            }
            const payload = Buffer.concat(chunks);
            if (file === 'event') {
                const event = JSON.parse(payload);
                events[event.type] ??= Date.now();
                trace(host ? 'host' : 'viewer', event.type, event.body.length);
                if (event.type === 'offer') await state.offer(event);
                if (!host && event.type === 'standby') {
                    assert.ok(!state.standby && event.id==='v1');
                    assert.equal(JSON.parse(event.body).viewId,event.id);
                    state.standby=event;
                }
                if (!host && event.type === 'keyframe') {
                    assert.ok(++state.requests<=3, 'unbounded keyframe requests');
                    upstream.queue.push({type:'keyframe', id:'', body:''});
                }
            } else if (file === 'pcm') {
                assert.equal(payload.length, 3840);
                state.posted++;
                if (payload.some(b => b !== 0)) {
                    state.firstPcm ??= Date.now();
                    state.pcm++;
                }
            } else if (file.startsWith('phase-')) {
                events[file] ??= Date.now();
                const match=/^phase-(video|frame)(?:-(v[1-9][0-9]*))?$/.exec(file);
                if (state.picture && match && (match[2] || 'v')===state.viewId)
                    state.picture[match[1]] ??= Date.now();
            }
            else throw Error('unknown route');
            res.writeHead(204).end();
        } catch (e) {
            if (!page.isClosed()) state.problems.push(e.name);
            res.writeHead(500).end();
        }
    });
    servers.add(server);
    server.listen(0,'127.0.0.1');
    await once(server,'listening');
    await page.goto('http://127.0.0.1:' + server.address().port + token);
    return state;
}

async function until(state, key) {
    for (let i=0; i<300; i++) {
        assert.deepEqual(state.problems, [], 'local bridge failed while waiting for '+key);
        assert.ok(!state.events.failed, 'endpoint failed before ' + key);
        if (state.events[key]) return;
        await wait(30);
    }
    throw Error('timeout waiting for ' + key + ' ('+ Object.keys(state.events).join(',')+')');
}

async function run() {
    const browser = await chromium.launch({executablePath:process.env.STAGELINK_CHROMIUM,
        args:['--autoplay-policy=no-user-gesture-required']});
    try {
        const host = await stagePage(browser, true);
        await host.page.setInputFiles('#picker', process.argv[2]);
        await host.page.locator('video').waitFor({state:'visible'});
        await host.page.check('#follow');
        await host.page.click('#broadcast');
        await until(host,'live');
        const guest = await stagePage(browser,false,host);
        await until(guest,'connected');
        const cue = (command, offset) => host.queue.push({type:'timeline',id:'',body:command+'|'+offset+'|'+Date.now()});
        // An armed operator may wait several seconds before starting a show.
        // Keep the receiver connected for longer than a paused WebRTC refresh cycle.
        await wait(2200);
        const before = await guest.page.evaluate(() => window.samples);
        // Match the production song pre-roll and the zero-position hold, including the repeated sync.
        const privatePackets = guest.pcm;
        const hold = Date.now();
        cue('hold',0);
        await wait(1000);
        cue('hold',0);
        await wait(Math.max(0,hold+1350-Date.now()));
        const onHold = await guest.page.evaluate(() => window.samples);
        const heldClock = await host.page.locator('video').evaluate(v => [v.paused, v.currentTime]);
        const heldAudio = guest.pcm;
        const heldTransport = await guest.page.evaluate(() => window.readTransport());
        const play = Date.now();
        cue('play',0);
        await wait(450);
        const opening = await guest.page.evaluate(() => window.samples);
        await wait(1200);
        const moving = await guest.page.evaluate(() => window.samples);
        // Subscribe in the middle of a GOP. Count from actual connection and from
        // first nonzero PCM. Never use the frame event itself to start the timer.
        const keys = (await host.page.evaluate(() => window.readTransport())).encodedKeys;
        const late = await stagePage(browser,false,host);
        await until(late,'connected');
        await wait(1450);
        const joined = await late.page.evaluate(() => window.samples);
        const upstream = await host.page.evaluate(() => window.readTransport());
        const delta = (t,origin) => t == null || origin == null ? null : t-origin;
        const report = {browser:browser.version(), beforeCue:!!before.bands,
            privatePackets, heldAudio, heldClock, holdMs:play-hold, firstCallbackFromHoldMs:delta(moving.first,hold),
            firstBandsFromHoldMs:delta(moving.bands,hold), bandsOnHold:onHold.visible && onHold.bands<=hold+1350,
            bandsAt450ms:opening.visible && opening.bands<=play+450, frames: moving.frames, audiblePackets:guest.pcm,
            posted:guest.posted, audioReady:!!guest.events['phase-audio'], upstream,
            heldTransport, transport:await guest.page.evaluate(() => window.readTransport()),
            late:{refreshes:late.requests, newUpstreamKeys:upstream.encodedKeys-keys,
                transport:await late.page.evaluate(() => window.readTransport()),
                posted:late.posted, audiblePackets:late.pcm, audioReady:!!late.events['phase-audio'],
                fromConnectionMs:delta(joined.bands,late.events.connected),
                fromAudioMs:delta(joined.bands,late.firstPcm), frames:joined.frames},
            problems: [...guest.problems,...host.problems,...late.problems]};
        console.log(JSON.stringify(report));
        assert.deepEqual(report.problems, []);
        assert.ok(heldClock[0] && heldClock[1] < .035 && heldAudio === 0, 'clock or audio advanced during hold');
        assert.ok(!report.beforeCue && !privatePackets, 'preview leaked before the cue');
        assert.ok(report.bandsOnHold, 'paused audience received no decodable first frame');
        assert.ok(report.bandsAt450ms && moving.frames > opening.frames, 'missing moving video');
        assert.ok(guest.pcm > 0, 'missing opening soundtrack');
        assert.ok(late.pcm > 0, 'missing late soundtrack');
        assert.ok(joined.visible && report.late.fromAudioMs!=null && report.late.fromAudioMs<=450, 'late join missed first picture');
        assert.ok(late.events['phase-frame'] && guest.events['phase-frame'], 'missing compositor observation');
        cue('out',0);
        await wait(1200);
        for (const viewer of [guest,late]) {
            assert.equal(await viewer.page.evaluate(() => window.samples.visible),false,'preview visible after out');
        }
        // A client may switch off its picture while continuing to hear the PA.
        const priorPicture=guest.picture;
        guest.queue.push({type:'video',id:'v1',body:'0'});
        await guest.page.waitForFunction(()=>!document.querySelector('video').srcObject, null, {timeout:2000});
        const privateAfterOut=guest.pcm;
        await wait(400);
        assert.equal(guest.pcm,privateAfterOut,'soundtrack leaked after out');
        cue('play',2500);
        await wait(1200);
        if (guest.pcm<=privateAfterOut) {
            const playing=await host.page.locator('video').evaluate(v=>({paused:v.paused,time:v.currentTime}));
            console.log(JSON.stringify({resumeAudio:{playing,host:await host.page.evaluate(()=>window.readTransport()),
                guest:await guest.page.evaluate(()=>window.readTransport()),posted:guest.posted,nonzero:guest.pcm}}));
        }
        assert.ok(guest.pcm>privateAfterOut, 'closing the video subscription also stopped audio');
        assert.equal(await guest.page.evaluate(()=>!!document.querySelector('video').srcObject),false);
        assert.strictEqual(guest.picture,priorPicture,'new video subscription while saving bandwidth');
        // Observe a genuinely new stream. Neither the last displayed colour nor
        // an already connected audio peer is evidence of a video recovery.
        await guest.page.evaluate(() => {
            Object.assign(window.samples,{frames:0,first:null,bands:null,received:null,decodingMs:null,
                visible:false,lastColour:null});
        });
        const audioBefore=guest.pcm;
        assert.equal(guest.leases,1,'unexpected WHEP lease during pause');
        const prepared=guest.standby;
        const rejoin=Date.now();
        guest.queue.push({type:'video',id:'v1',body:prepared?'claimed':'1'});
        // Issue the request here, in the same turn as the explicit resume.
        // The browser still has only the original 450 ms, including WHEP.
        const pending=prepared && guest.offer(prepared).catch(e=>guest.problems.push(e.name));
        await wait(450);
        const resumed=await guest.page.evaluate(t=>({...window.samples,observedMs:Date.now()-t}),rejoin);
        const stats=guest.page.evaluate(t=>window.readPicture(t),rejoin);
        await wait(1000);
        const afterResume=await guest.page.evaluate(()=>window.samples);
        await pending;
        const recovery={
            newLease:guest.picture!==priorPicture, prepared:!!prepared, leases:guest.leases,
            staleAnswerInjected:guest.injected===true,
            timesMs:Object.fromEntries(Object.entries(guest.picture).map(([k,t])=>[k,t-rejoin])),
            transportSample:await stats, firstBandsReceivedMs:delta(afterResume.received,rejoin),
            firstBandsDecodingMs:afterResume.decodingMs,
            firstBandsMs:delta(afterResume.bands,rejoin), observedMs:resumed.observedMs, framesAtObservation:resumed.frames,
            bandsAt450ms:resumed.visible && resumed.bands!==null && resumed.bands<=rejoin+450,
            frames:afterResume.frames, audioPackets:guest.pcm-audioBefore, refreshes:guest.requests
        };
        console.log(JSON.stringify({recovery}));
        if (guest.tagged) assert.ok(recovery.staleAnswerInjected,'no old answer injected on tagged rejoin');
        assert.equal(recovery.leases,2,'expected exactly one new WHEP lease');
        assert.ok(recovery.newLease && guest.picture.frame && recovery.bandsAt450ms,
            'WHEP resume missed the new decodable picture');
        assert.ok(afterResume.visible && afterResume.frames>resumed.frames && recovery.audioPackets>0,
            'video or audio stalled after resume');
        assert.deepEqual([...guest.problems,...host.problems,...late.problems],[]);
        await host.page.click('#broadcast');
        await until(host,'end');
    } finally {
        await browser.close();
        for (const server of servers) { server.close(); server.closeAllConnections(); }
        await Promise.allSettled([...sessions].map(url => fetch(url, {method:'DELETE', redirect:'error',
            headers:{Authorization:auth}, signal:AbortSignal.timeout(2000)})));
    }
}
run().catch(e => { console.error('Opening probe:',e.name,e.name==='AssertionError' ? e.message.split('\n')[0] : 'check loopback fixture'); process.exitCode=1; });
