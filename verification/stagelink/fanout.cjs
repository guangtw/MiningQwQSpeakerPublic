// Transport-only scaling probe. One synthetic tab, N pairs of WebRTC receivers.
// No game or real users. Do not present this as a test of 100 rendered Minecraft clients.
'use strict';
const {chromium}=require('playwright');
const assert=require('node:assert/strict');
const path=require('node:path');
const address=process.env.TEST_RELAY;
assert.match(address,/^http:\/\/127\.0\.0\.1:\d+$/);
const count=Number(process.argv[2]);
assert.ok(Number.isInteger(count) && count>=1 && count<=100);
const auth='Basic '+Buffer.from('stage:'+process.env.TEST_PASSWORD).toString('base64');
delete process.env.TEST_PASSWORD;
delete process.env.TEST_RELAY;
const endpoint=address+'/mq-123abc/';
const leases=[];
async function exchange(role,sdp) {
    const url=endpoint+(role==='p'?'whip':'whep');
    const r=await fetch(url,{method:'POST',body:sdp,redirect:'error',
        signal:AbortSignal.timeout(7000),headers:{Authorization:auth,'Content-Type':'application/sdp'}});
    assert.equal(r.status,201);
    const location=r.headers.get('location');
    assert.match(location,/^\/mq-123abc\/wh[ie]p\/[a-f0-9-]+$/);
    leases.push(address+location);
    return r.text();
}
async function run(){
    const browser=await chromium.launch({executablePath:process.env.STAGELINK_CHROMIUM,args:['--autoplay-policy=no-user-gesture-required']});
    try {
        const page=await browser.newPage();
        await page.exposeFunction('exchange',exchange);
        await page.addScriptTag({path:path.join(__dirname,'../../src/main/resources/com/example/screening/link.js')});
        const summary=await page.evaluate(async n=>{
            const canvas=document.createElement('canvas');
            canvas.width=1280; canvas.height=720;
            const pen=canvas.getContext('2d');
            let step=0;
            function draw() {
                pen.fillStyle='#142334'; pen.fillRect(0,0,1280,720);
                for (let i=0;i<72;i++) {
                    pen.fillStyle='hsl('+i*5+' 80% 55%)';
                    pen.fillRect((step*7+i*21)%1280,i*10,200,10);
                }
                step++;
            }
            draw();
            setInterval(draw,34);
            const ctx=new AudioContext({sampleRate:48000}), sink=ctx.createMediaStreamDestination();
            const tone=ctx.createOscillator(); tone.connect(sink); tone.start();
            const media=canvas.captureStream(30);
            media.addTrack(sink.stream.getAudioTracks()[0]);
            const peers=[];
            async function open(role) {
                const pc=new RTCPeerConnection();
                peers.push(pc);
                if (role==='p') {
                    for(const track of media.getTracks())
                        pc.addTransceiver(track,{direction:'sendonly',streams:[media]});
                } else pc.addTransceiver(role==='a'?'audio':'video',{direction:'recvonly'});
                await pc.setLocalDescription(await pc.createOffer());
                for(let i=0;pc.iceGatheringState!=='complete' && i<60;i++) await StageLink.wait(30);
                const sdp=await window.exchange(role,pc.localDescription.sdp);
                await pc.setRemoteDescription({type:'answer',sdp});
                if(role==='p') for(const sender of pc.getSenders()){
                    const options=sender.getParameters();
                    options.encodings[0].maxBitrate=sender.track.kind==='video'?1500000:96000;
                    await sender.setParameters(options);
                }
                for(let i=0;pc.connectionState!=='connected' && i<100;i++) await StageLink.wait(50);
                if(pc.connectionState!=='connected') throw Error('Connect failed '+role);
            }
            await open('p');
            await StageLink.wait(600);
            for(let i=0;i<n;i+=8)
                await Promise.all(Array.from({length:Math.min(8,n-i)},()=>Promise.all([open('a'),open('v')])));
            async function readings() {
                return Promise.all(peers.slice(1).map(async pc=>{
                    for(const stat of (await pc.getStats()).values())
                        if(stat.type==='inbound-rtp') return [stat.kind,stat.bytesReceived,stat.packetsReceived];
                    return ['',0,0];
                }));
            }
            await StageLink.wait(900);
            const first=await readings(), start=performance.now();
            await StageLink.wait(3000);
            const last=await readings();
            const elapsedMs=Math.round(performance.now()-start);
            let video=0,audio=0,bytes=0,packets=0;
            for(let i=0;i<last.length;i++){
                const [kind,total,k]=last[i];
                if(peers[i+1].connectionState!=='connected' || total<=first[i][1] || k<=first[i][2]) continue;
                if(kind==='video') video++;
                if(kind==='audio') audio++;
                bytes+=total-first[i][1];
                packets+=k-first[i][2];
            }
            for (const pc of peers) pc.close();
            await ctx.close();
            return {viewers:n,upstream:1,video,audio,elapsedMs,bytes,packets};
        },count);
        console.log(JSON.stringify(summary));
        assert.equal(summary.audio,count);
        assert.equal(summary.video,count);
    } finally {
        await browser.close();
        for(let i=0;i<leases.length;i+=12)
            await Promise.allSettled(leases.slice(i,i+12).map(url=>fetch(url,{method:'DELETE',redirect:'error',
                headers:{Authorization:auth},signal:AbortSignal.timeout(1500)})));
    }
}
run().catch(e=>{console.error(e.message);process.exitCode=1;});
