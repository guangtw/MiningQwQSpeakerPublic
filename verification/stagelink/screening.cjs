// Operator-side probe for the throwaway world. Browser receives only the generated clip.
'use strict';
const {chromium}=require('playwright');
const fs=require('node:fs'), path=require('node:path'), assert=require('node:assert/strict');
const [dir, proof, mode]=process.argv.slice(2);
const tab=mode==='tab', title='StageLinkFixture-'+require('node:crypto').randomUUID();
const clock=ms=>new Promise(resolve=>setTimeout(resolve,ms));
async function run(){
    const url=fs.readFileSync(path.join(dir,'host.url'),'utf8').trim();
    if (!/^http:\/\/127\.0\.0\.1:\d+\/[0-9a-f]{64}\/$/.test(url)) throw Error('invalid test origin');
    const browser=await chromium.launch({executablePath:process.env.STAGELINK_CHROMIUM,...(tab ? {channel:process.env.STAGELINK_CHROMIUM?undefined:'chrome',ignoreDefaultArgs:['--mute-audio']}:{}),
        args:['--autoplay-policy=no-user-gesture-required',...(tab?['--auto-select-tab-capture-source-by-title='+title]:[])]});
    const problems=[];
    const revoke=fs.existsSync(path.join(dir,'revokeRelay'));
    try {
        const context=await browser.newContext({viewport:{width:1280,height:800}});
        const host=await context.newPage();
        const trace=process.env.STAGELINK_TRACE && mode==='show';
        if (trace) await host.addInitScript(()=>{
            const connections=[];
            window.RTCPeerConnection=class extends RTCPeerConnection {
                constructor(...args) { super(...args); connections.push(this); }
            };
            // Only in the synthetic trace run. An accepted setParameters
            // dictionary is not evidence that a browser emitted a keyframe.
            // Inspect counts without recording stream or candidate metadata.
            const refresh=[];
            const set=RTCRtpSender.prototype.setParameters;
            RTCRtpSender.prototype.setParameters=function(...args) {
                const result=set.apply(this,args);
                if (args[1]?.encodingOptions?.some(x=>x.keyFrame)) {
                    const start=Date.now();
                    const sample=async()=>{
                        const stats=await this.getStats();
                        for (const s of stats.values()) {
                            if (s.type==='outbound-rtp' && s.kind==='video' && refresh.length<100)
                                refresh.push({start,after:Date.now()-start,frames:s.framesEncoded,
                                    keys:s.keyFramesEncoded,pli:s.pliCount});
                        }
                        if (Date.now()-start<650 && this.track)
                            setTimeout(()=>sample().catch(()=>{}),70);
                    };
                    sample().catch(()=>{});
                }
                return result;
            };
            window.takeRefresh=()=>refresh.splice(0);
            const metrics={seeks:0, waiting:0, seekMs:0};
            let lastSeek=0;
            document.addEventListener('DOMContentLoaded',()=>{
                const v=document.getElementById('video');
                v.addEventListener('seeking',()=>{ metrics.seeks++;lastSeek=performance.now(); });
                v.addEventListener('seeked',()=>{ if (lastSeek) metrics.seekMs+=performance.now()-lastSeek; lastSeek=0; });
                v.addEventListener('waiting',()=>metrics.waiting++);
            });
            window.qaStats=async()=>{
                let audioEnergy=0, duration=0, frames=0, encodedAudio=0;
                for (const pc of connections) for (const stat of (await pc.getStats()).values()) {
                    if (stat.type==='media-source' && stat.kind==='audio') {
                        audioEnergy+=stat.totalAudioEnergy||0;
                        duration+=stat.totalSamplesDuration||0;
                    }
                    if (stat.type==='outbound-rtp' && stat.kind==='video') frames+=stat.framesEncoded||0;
                    if (stat.type==='outbound-rtp' && stat.kind==='audio') encodedAudio+=stat.packetsSent||0;
                }
                const video=document.getElementById('video');
                return {...metrics,seekMs:Math.round(metrics.seekMs),frames,encodedAudio,
                    seeking:video.seeking,ready:video.readyState,drops:video.getVideoPlaybackQuality().droppedVideoFrames,
                    energy:Math.round(audioEnergy*100000),audioMs:Math.round(duration*1000)};
            };
        });
        const reconnect=fs.existsSync(path.join(dir,'reconnect'));
        if(reconnect) {
            await host.route('**/event',async route=>{
                const e=route.request().postDataJSON();
                const loss=path.join(dir,'offerLost');
                if(e.type==='offer' && fs.existsSync(path.join(dir,'stall')) && !fs.existsSync(loss)) {
                    fs.writeFileSync(loss,'');
                    return route.fulfill({status:204});
                }
                return route.continue();
            });
            // Compare only inside the isolated browser. Never export SDP, addresses or ICE credentials.
            await host.addInitScript(()=>{
                window.renewed=false;
                window.RTCPeerConnection=class extends RTCPeerConnection {
                    constructor(...args) {
                        super(...args);
                        let first;
                        const inspect=()=>{
                            if(this.signalingState!=='stable'||this.connectionState!=='connected') return;
                            const ids=[this.currentLocalDescription,this.currentRemoteDescription]
                                .map(d=>d?.sdp.match(/^a=ice-ufrag:(.+)$/m)?.[1]);
                            if(!ids.every(Boolean)) return;
                            if(!first) first=ids;
                            else if(ids.every((id,i)=>first[i]!==id)) window.renewed=true;
                        };
                        this.addEventListener('signalingstatechange',inspect);
                        this.addEventListener('connectionstatechange',inspect);
                    }
                };
            });
        }
        host.on('pageerror',e=>problems.push(e.name));
        host.on('console',m=>{
            if (m.type()!=='error') return;
            // Removing the server closes the outstanding localhost long poll.
            // No other endpoint, browser error or normal shutdown is exempt.
            if (revoke && fs.existsSync(path.join(dir,'removingRelay')) &&
                m.location().url===url+'events' &&
                /net::ERR_(EMPTY_RESPONSE|CONNECTION_REFUSED|CONNECTION_RESET)$/.test(m.text())) return;
            problems.push('consoleError');
        });
        host.on('request',r=>{
            if (!r.url().endsWith('/event')) return;
            const e=JSON.parse(r.postData()); console.log('Host event',e.type,e.body.length);
        });
        let latestCue;
        host.on('response',async r=>{
            if (!r.url().endsWith('/events')) return;
            try {
                for (const e of await r.json()) {
                    console.log('Received',e.type,e.body.length);
                    if (trace && e.type==='keyframe' && fs.existsSync(path.join(dir,'soundOnly')))
                        console.log('Fixture upstream after resume',Math.round(Date.now()-fs.statSync(path.join(dir,'soundOnly')).mtimeMs));
                    if (trace && e.type==='timeline') {
                        const [action,offset,stamp]=e.body.split('|');
                        latestCue={play:action==='play',offset:Number(offset),stamp:Number(stamp)};
                    }
                }
            } catch {}
        });
        const noAccess=await host.request.get(url+'config');
        assert.equal(noAccess.status(),403);
        const crossSite=await host.request.post(url+'event',{headers:{'X-StageLink':'1','Origin':'https://example.invalid'},data:'{}'});
        assert.equal(crossSite.status(),403);
        await host.goto(url,{waitUntil:'domcontentloaded'});
        assert.equal(await host.title(),'同屏放映 · StageLink');
        if(tab) {
            // Only this isolated, uniquely titled tab is eligible. It starts muted.
            const fixture=await context.newPage(), page=path.join(dir,'source.html');
            fs.writeFileSync(page,'<!DOCTYPE html><title>'+title+'</title><style>body{margin:0;background:black}video{width:100vw;height:100vh}</style><video autoplay muted loop src="test.webm"></video>');
            await fixture.goto(require('node:url').pathToFileURL(page).href);
            await fixture.waitForFunction(()=>document.querySelector('video').currentTime>.3);
            await host.bringToFront();
            await host.click('#display');
            await host.waitForFunction(()=>document.querySelector('#video').srcObject?.getAudioTracks().length);
            const suppressed=await host.evaluate(()=>document.querySelector('#video').srcObject.getAudioTracks()[0].getSettings().suppressLocalAudioPlayback);
            assert.equal(suppressed,true);
            await fixture.evaluate(()=>{document.querySelector('video').muted=false;});
        } else await host.setInputFiles('#picker',path.join(dir,'test.webm'));
        await host.locator('video').waitFor({state:'visible'});
        if(mode==='show') await host.check('#follow');
        await host.click('#broadcast');
        await host.waitForFunction(()=>document.getElementById('state').textContent==='放映中');
        fs.writeFileSync(path.join(dir,'live'),'');
        let shot=false, lastStats=0;
        const start=Date.now();
        while(!fs.existsSync(path.join(dir,'stop')) && !fs.existsSync(path.join(dir,mode==='show'?'showDone':'audioSeat'))){
            if(mode==='show') {
                const [t,held]=await host.locator('video').evaluate(v=>[v.currentTime,v.paused]);
                if (trace && Date.now()-lastStats>950) {
                    lastStats=Date.now();
                    const resumed=path.join(dir,'soundOnly');
                    const origin=fs.existsSync(resumed)?fs.statSync(resumed).mtimeMs:start;
                    for (const {start:requested,...counts} of await host.evaluate(()=>window.takeRefresh()))
                        console.log('Fixture encoder',JSON.stringify({requestMs:Math.round(requested-origin),
                            relativeTo:origin===start?'live':'resume',...counts}));
                    const lag=latestCue?.play ? latestCue.offset+lastStats-latestCue.stamp-Math.round(t*1000) : null;
                    console.log('Fixture metrics',JSON.stringify({elapsed:lastStats-start,time:Math.round(t*1000),
                        held,lag,...await host.evaluate(()=>window.qaStats())}));
                }
                function check(name,ok) {
                    if(ok && !fs.existsSync(path.join(dir,name))) {
                        console.log(name,t,held); fs.writeFileSync(path.join(dir,name),'');
                    }
                }
                check('videoSeek',held && Math.abs(t-10)<.08);
                check('videoRewind',held && Math.abs(t-2)<.08 && fs.existsSync(path.join(dir,'videoSeek')));
                check('videoContinue',!held && t>2.5 && fs.existsSync(path.join(dir,'videoRewind')));
            }
            if (reconnect && !fs.existsSync(path.join(dir,'renewed')) && await host.evaluate(()=>window.renewed)) {
                fs.writeFileSync(path.join(dir,'renewed'),'');
            }
            if (!shot && fs.existsSync(path.join(dir,'projected'))) {
                await host.screenshot({path:proof});
                shot=true;
            }
            await clock(100);
        }
        if (fs.existsSync(path.join(dir,'stop'))) return;
        if (!revoke) await host.click('#broadcast');
        await host.waitForFunction(()=>document.getElementById('state').textContent==='已结束');
        if (revoke) {
            assert.ok(fs.existsSync(path.join(dir,'removingRelay')));
            assert.equal(await host.locator('video').evaluate(v=>v.paused && !v.srcObject && !v.hasAttribute('src')),true);
            assert.ok(await host.locator('#broadcast').isDisabled());
        }
        assert.deepEqual(problems,[]);
        fs.writeFileSync(path.join(dir,'pageDone'),'');
    } finally {
        await browser.close();
    }
}
// Never include the ephemeral URL or SDP in logs.
run().catch(e=>{ console.error('Screening probe failed',e.name,e.message.replace(/http:\/\/127\S+/g,'[local]'));process.exitCode=1; });
