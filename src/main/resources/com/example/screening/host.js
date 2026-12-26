'use strict';
(() => {
    const el=id=>document.getElementById(id);
    const link=StageLink, video=el('video'), quality=el('quality'), action=el('broadcast');
    const controls=[el('display'),el('file'),el('camera-device')];
    const peers=new Map();
    const pending=new Set();
    let config, source, objectURL, input, kind='', active=false, closed=false, busy=false;
    let epoch=0, started=0, following=false, cue='out', refreshOnPlay=false;
    const cueClock=new StageCueClock();
    const follow=el('follow');
    function message(s) {
        el('feedback').hidden=!s;
        el('feedback').textContent=s;
    }
    function clock(sec) {
        const value=Math.max(0,Math.floor(sec || 0));
        return [Math.floor(value/3600),Math.floor(value/60)%60,value%60]
            .map(x=>String(x).padStart(2,'0')).join(':');
    }
    function budget() {
        const profile=link.profiles[quality.value];
        el('rate').textContent=profile.kbps/1000+' Mbps';
        el('budget').textContent=(config?.relay?'服主转播 · 单路上行':'每位观众约 '+profile.gb+' GB / 小时');
    }
    function update() {
        document.body.classList.toggle('live',active);
        el('state').textContent=closed?'已结束':active?'放映中':kind?'预览':'待机';
        el('empty').hidden=!!kind;
        video.hidden=!kind;
        el('discard').hidden=!kind || active;
        el('devices').hidden=kind!=='camera';
        el('transport').hidden=kind!=='file';
        follow.disabled=active || busy || closed;
        el('playback').disabled=el('seek').disabled=following;
        quality.disabled=active || busy || closed;
        el('cameras').disabled=el('inputs').disabled=active || busy || closed;
        controls.forEach((button,i)=>{
            button.disabled=active || busy || closed;
            button.classList.toggle('selected',kind===['display','file','camera'][i]);
        });
        action.disabled=closed || busy;
        action.querySelector('span').textContent=closed?'放映已结束':active?'结束放映':'开始放映';
        action.querySelector('use').setAttribute('href',active?'#square':'#play');
        if (!kind) el('audio').textContent='等待音轨';
        else el('audio').textContent=hasSound()?'立体声伴音':'仅画面';
    }
    function hasSound() {
        return !!source?.getAudioTracks().some(t=>t.readyState==='live') || !!input;
    }
    function stopTracks(s) { s?.getTracks().forEach(t=>t.stop()); }
    function discard() {
        epoch++;
        following=false;
        cue='out';
        follow.checked=false;
        video.loop=false;
        stopTracks(source);
        stopTracks(input);
        input=source=null;
        video.pause();
        video.srcObject=null;
        video.removeAttribute('src');
        video.load();
        if (objectURL) URL.revokeObjectURL(objectURL);
        objectURL=null;
        kind='';
        started=0;
        el('time').textContent='00:00:00';
        el('picker').value='';
        message('');
        update();
    }
    function remove(id,notify) {
        const opened=pending.delete(id);
        const p=peers.get(id);
        if (!p && !opened) return;
        peers.delete(id);
        if (p?.refreshTimer) clearTimeout(p.refreshTimer);
        if (p?.silence) {
            p.silence.stop();
            p.audio.close().catch(()=>{});
        }
        p?.pc.close();
        if (notify && !closed) {
            if (config.relay) { end(); message('转播已断开。请重新开播或改用好友直连。'); }
            else link.send('drop',id,'network').catch(()=>{});
        }
    }
    function end(notify=true) {
        if (closed) return;
        closed=true;
        active=false;
        link.close();
        if (notify) link.send('end').catch(()=>{});
        pending.clear();
        for (const id of peers.keys()) remove(id,false);
        discard();
        message(notify?'画面与音轨已停止。可以关闭此页。':'游戏已断开，采集已停止。');
    }
    function finished() {
        if (active) end();
        else discard();
    }

    function blocked(error) {
        if (error.name==='NotAllowedError' || error.name==='AbortError') return '已取消选择或未授权。';
        if (error.name==='NotFoundError') return '没有可用设备，请先连接摄像设备或启动 OBS 虚拟摄像头。';
        if (error.name==='NotReadableError') return '设备忙或系统未允许采集，请检查系统权限。';
        if (error.name==='NotSupportedError') return '浏览器无法读取这个来源，请更换视频或改选可共享窗口。';
        return '无法预览，请检查来源或使用支持窗口采集的浏览器。';
    }
    function bindEnded(stream,token) {
        for (const t of stream.getVideoTracks()) t.onended=()=>{if (epoch===token) finished();};
    }
    async function devices() {
        const list=await navigator.mediaDevices.enumerateDevices();
        const cameras=el('cameras'),inputs=el('inputs');
        const initial=source.getVideoTracks()[0].getSettings().deviceId;
        cameras.replaceChildren();
        inputs.replaceChildren(new Option('不采集声音',''));
        for (const d of list) {
            if (d.kind==='videoinput') cameras.add(new Option(d.label || '摄像设备',d.deviceId,false,d.deviceId===initial));
            if (d.kind==='audioinput' && d.deviceId) inputs.add(new Option(d.label || '音频输入',d.deviceId));
        }
        if (inputs.length===1) inputs.add(new Option('授权选择音频设备','ask'));
    }
    async function select(type, file) {
        if (active || busy || closed) return;
        discard();
        busy=true;
        const ticket=epoch;
        update();
        let stream;
        try {
            if (type==='file') {
                if (!file || !video.captureStream) throw new DOMException('file','NotSupportedError');
                objectURL=URL.createObjectURL(file);
                video.src=objectURL;
                await video.play();
                video.pause();
                video.currentTime=0;
                stream=video.captureStream();
            } else {
                if (type==='display') {
                    stream=await navigator.mediaDevices.getDisplayMedia({
                        video:{frameRate:{ideal:60}},audio:{suppressLocalAudioPlayback:true,echoCancellation:false,
                            noiseSuppression:false,autoGainControl:false,channelCount:2},
                        selfBrowserSurface:'exclude',systemAudio:'include',surfaceSwitching:'include'
                    });
                } else {
                    stream=await navigator.mediaDevices.getUserMedia({
                        video:{width:{ideal:1920},height:{ideal:1080},frameRate:{ideal:60}},audio:false
                    });
                }
                if (closed || epoch!==ticket) { stopTracks(stream); return; }
                video.srcObject=stream;
                await video.play();
            }
            if (closed || epoch!==ticket) { stopTracks(stream); return; }
            if (!stream.getVideoTracks().length) throw new DOMException('no video','NotSupportedError');
            source=stream;
            kind=type;
            bindEnded(stream,ticket);
            if (type==='camera') await devices();
            if (type==='file') {
                el('seek').max=video.duration;
                el('duration').textContent=clock(video.duration);
            }
            if (!hasSound() && type!=='camera') message('未收到伴音，将仅分享画面。共享标签页时可以勾选共享音频。');
            if (hasSound() && type==='display') message('若本机听到重音，可在游戏中退出本机观看，观众仍能继续收看。');
        } catch (e) {
            stopTracks(stream);
            if (!closed) { discard(); message(blocked(e)); }
        } finally { busy=false; update(); }
    }
    async function changeDevice(videoInput) {
        if (kind!=='camera' || active || busy || closed) return;
        const ticket=epoch;
        const select=el(videoInput?'cameras':'inputs');
        const id=select.value;
        message('');
        if (!videoInput && !id) { stopTracks(input); input=null; update(); return; }
        busy=true;
        update();
        try {
            const device=id==='ask'?{}:{deviceId:{exact:id}};
            const stream=await navigator.mediaDevices.getUserMedia(videoInput?
                {video:device,audio:false}:{video:false,audio:{...device,channelCount:2}});
            if (closed || epoch!==ticket) { stopTracks(stream); return; }
            if (videoInput) {
                stopTracks(source);
                source=stream;
                video.srcObject=stream;
                bindEnded(stream,ticket);
                await video.play();
            } else {
                stopTracks(input);
                input=stream;
                const track=stream.getAudioTracks()[0];
                if (id==='ask') {
                    const list=await navigator.mediaDevices.enumerateDevices();
                    select.replaceChildren(new Option('不采集声音',''));
                    for (const d of list.filter(d=>d.kind==='audioinput' && d.deviceId))
                        select.add(new Option(d.label,d.deviceId,false,d.deviceId===track.getSettings().deviceId));
                }
            }
        } catch(e) {
            select.value=videoInput?source.getVideoTracks()[0]?.getSettings().deviceId || '':
                input?.getAudioTracks()[0]?.getSettings().deviceId || '';
            message(blocked(e));
        } finally { busy=false; update(); }
    }

    async function tune(sender,profile) {
        const params=sender.getParameters();
        if (!params.encodings.length) return;
        const enc=params.encodings[0];
        if (sender.track.kind==='video') {
            const res=sender.track.getSettings();
            enc.scaleResolutionDownBy=Math.max(1,(res.width||video.videoWidth)/profile.width,
                (res.height||video.videoHeight)/profile.height);
            enc.maxBitrate=profile.kbps*1000;
            enc.maxFramerate=profile.fps;
        } else enc.maxBitrate=profile.width?96000:48000;
        await sender.setParameters(params);
    }
    async function setVideo(p,on) {
        p.enabled=on;
        if (!p.sender || !p.ready) return;
        // Detach this sender only. Disabling the shared source track would black out every seat.
        await p.sender.replaceTrack(on?p.track:null);
        if (on) await tune(p.sender,p.profile);
    }
    // Keep the negotiated track, bitrate and audio intact. Older implementations
    // ignore the optional encodingOptions dictionary and retain normal RTCP recovery.
    function refreshPicture() {
        const p=peers.get('upstream');
        if (!config?.relay || !p?.sender || !p.ready || p.refreshTimer || closed) return;
        const send=()=>{
            p.refreshTimer=0;
            p.operations=p.operations.then(async()=>{
                if (closed || peers.get('upstream')!==p || !p.sender.track) return;
                const params=p.sender.getParameters();
                if (!params.encodings.length) return;
                const encodingOptions=params.encodings.map(()=>({keyFrame:true}));
                p.lastRefresh=performance.now();
                await p.sender.setParameters(params,{encodingOptions});
            }).catch(()=>{});
        };
        p.refreshTimer=setTimeout(send,Math.max(0,(p.lastRefresh||0)+300-performance.now()));
    }
    // The host is the sole offerer. Recover on the existing seat, keeping track identities and video preference.
    function restart(id,p) {
        if (closed || config.relay || peers.get(id)!==p || !p.ready || !p.established ||
                p.pc.signalingState!=='stable' || p.restartAt && Date.now()-p.restartAt<7000) return;
        p.restartAt=Date.now();
        p.operations=p.operations.then(async()=>{
            if (peers.get(id)!==p || p.pc.signalingState!=='stable') return;
            await link.renew(p.pc);
            await link.publish(p.pc,id,'offer',true);
        }).catch(()=>remove(id,true));
    }
    async function connect(id,q) {
        if (!active || closed || peers.has(id) || pending.has(id) || peers.size+pending.size>=9) return;
        const profile=link.profiles[Math.min(Number(quality.value),q)];
        if (!profile) return;
        pending.add(id);
        const lease=await link.config();
        if (!pending.has(id) || !active || closed) return;
        const pc=new RTCPeerConnection({iceServers:lease.ice,iceTransportPolicy:lease.policy||"all"});
        const p={pc,profile,enabled:true,ready:false,operations:Promise.resolve()};
        pending.delete(id);
        peers.set(id,p);
        pc.onconnectionstatechange=()=>{
            if (peers.get(id)!==p) return;
            if (pc.connectionState==='connected') { p.lostAt=0; p.established=true; }
            if (!config.relay && p.established && ['disconnected','failed'].includes(pc.connectionState)) {
                if (!p.lostAt) {
                    const stamp=p.lostAt=Date.now();
                    setTimeout(()=>{ if (p.lostAt===stamp) restart(id,p); },2000);
                    setTimeout(()=>{ if (p.lostAt===stamp && peers.get(id)===p) remove(id,true); },10500);
                }
                return;
            }
            if (pc.connectionState==='failed' || pc.connectionState==='closed') { remove(id,true); return; }
            if (!config.relay) return;
            if (pc.connectionState==='connected' && !p.sent) {
                p.sent=true;
                // Let the relay see the initial RTP frames before issuing seat invitations.
                setTimeout(()=>{ if (!closed && peers.get(id)===p) announce().catch(()=>end()); },350);
            }
            if (pc.connectionState==='disconnected')
                setTimeout(()=>{ if (pc.connectionState==='disconnected') remove(id,true); },2200);
        };
        if (config.relay) setTimeout(()=>{ if (!p.sent) remove(id,true); },9000);
        const stream=new MediaStream();
        if (q>0) {
            p.track=source.getVideoTracks()[0];
            stream.addTrack(p.track);
        }
        const sound=(input||source).getAudioTracks()[0];
        if (sound && following && config.relay) {
            // A paused capture emits no audio packets. Keep a silent Opus track alive so WHIP
            // registers both tracks before the first cue, without leaking a preview of the file.
            const ctx=p.audio=new AudioContext({sampleRate:48000,latencyHint:'interactive'});
            const out=ctx.createMediaStreamDestination();
            const zero=p.silence=ctx.createConstantSource();
            zero.offset.value=0;
            zero.connect(out);
            zero.start();
            ctx.createMediaStreamSource(new MediaStream([sound])).connect(out);
            await ctx.resume();
            if (peers.get(id)!==p) return;
            stream.addTrack(out.stream.getAudioTracks()[0]);
        } else if (sound) stream.addTrack(sound);
        if (!stream.getTracks().length) { remove(id,true); message('此来源没有音轨，无法提供仅声音模式。'); return; }
        for (const track of stream.getTracks()) {
            const sender=config.relay ? pc.addTransceiver(track,{direction:'sendonly',streams:[stream]}).sender
                : pc.addTrack(track,stream);
            if (track.kind==='video') p.sender=sender;
        }
        await link.publish(pc,id,'offer');
    }
    // Pausing captureStream() can still transmit the last decoded picture. Gate the
    // actual outgoing tracks, including the one feeding the WHIP audio graph. Never
    // reveal a pre-cue preview or an old frame while a new position is being decoded.
    function applyCue() {
        if (!following || !source) return;
        const visible=cue!=='out';
        const ready=!video.seeking && video.readyState>=2;
        for (const track of source.getVideoTracks()) {
            if (!visible) track.enabled=false;
            else if (ready && (!track.enabled || (refreshOnPlay && !video.paused))) {
                // A frozen picture may have reached the relay before a viewer
                // joined. Give the first moving frame its own refresh, even if
                // the track stayed enabled throughout the hold.
                track.enabled=true;
                if (!video.paused) refreshOnPlay=false;
                refreshPicture();
            }
        }
        for (const track of source.getAudioTracks()) track.enabled=ready && cue==='play';
    }
    video.addEventListener('seeked',()=>{
        if (!video.seeking) cueClock.seeked(performance.now());
        applyCue();
    });
    video.addEventListener('loadeddata',applyCue);
    video.addEventListener('playing',applyCue);
    video.addEventListener('canplay',applyCue);
    // The controller may locate only the file the operator explicitly armed.
    function locate(body) {
        if (!active || !following || kind!=='file' || closed) return;
        const [command,offset,stamp,origin]=body.split('|');
        if (!['play','hold','out'].includes(command) || !Number.isFinite(+stamp) || !Number.isFinite(+offset)) return;
        const play=command==='play';
        const anchor=origin===undefined ? Number(stamp)-Number(offset) : Number(origin);
        if (!Number.isFinite(anchor) || !Number.isFinite(video.duration)) return;
        const time=Number(offset)+(play?Math.max(0,Math.min(2000,Date.now()-Number(stamp))):0);
        const end=Math.max(0,video.duration-.04)*1000;
        const target=Math.min(end,Math.max(0,time));
        if (cue!==command) refreshOnPlay=play;
        cue=command;
        if (cue==='out') applyCue();
        if (!play || time>=end) video.pause();
        const seek=cueClock.locate(video,play,target,anchor,performance.now());
        if (seek!==null) video.currentTime=seek;
        applyCue();
        if (play && video.paused && time<end)
            video.play().catch(e=>{if(e.name!=='AbortError')message(blocked(e));});
        message(command==='out'?'已就绪，等待舞台时间轴。':play?'正在跟随舞台时间轴。':'画面已定格，等待继续。');
    }
    function receive({type,id,body}) {
        if (type==='timeline') { locate(body); return; }
        if (type==='keyframe') { refreshPicture(); return; }
        if (type==='relay' && config.relay) { id='upstream'; type='answer'; }
        if (type==='peer' && !config.relay) { connect(id,Number(body)).catch(()=>remove(id,true)); return; }
        if (type==='drop') { remove(id,false); return; }
        const p=peers.get(id);
        if (!p) return;
        if (type==='restart') { restart(id,p); return; }
        p.operations=p.operations.then(async()=>{
            if (peers.get(id)!==p) return;
            if (type==='answer' && p.pc.signalingState==='have-local-offer') {
                await link.accept(p.pc,body,'answer');
                for (const sender of p.pc.getSenders()) if (sender.track) await tune(sender,p.profile);
                p.ready=true;
                if (!p.enabled) await setVideo(p,false);
            } else if (type==='video') await setVideo(p,body==='1');
        }).catch(()=>remove(id,true));
    }
    async function broadcast() {
        if (active) { end(); return; }
        if (!config || closed || busy) return;
        if (!source) { message('请选择窗口、本地视频或摄像设备。'); el('display').focus(); return; }
        following=kind==='file' && follow.checked;
        if (following) {
            cue='out';
            applyCue();
            video.pause();
            video.currentTime=0;
            // Keep capture tracks alive when a show loops or jumps back from the last frame.
            video.loop=true;
        } else if (kind==='file') {
            try { await video.play(); } catch(e) { message(blocked(e)); return; }
        }
        if (!source || closed || active) return;
        started=Date.now();
        active=true;
        update();
        const screenAudio=kind==='display' && hasSound();
        const silentMonitor=screenAudio && source.getAudioTracks()[0].getSettings().suppressLocalAudioPlayback!==true;
        if (following) message('已就绪，等待舞台时间轴。');
        else if (silentMonitor) message('正在共享系统声音。为避免回授，游戏内本机只显示画面。');
        else if (kind==='camera' && hasSound()) message('请佩戴耳机，避免扬声器声音被再次采集。');
        else message('');
        try {
            await link.send('monitor','',silentMonitor?'0':'1');
            if (config.relay) await connect('upstream',Number(quality.value));
            else await announce();
        } catch { end(); }
    }
    async function announce() {
        await link.send('live','',quality.value+(following?'t':'')+(hasSound()?'':'s'));
    }
    function progress() {
        const seconds=kind==='file'?video.currentTime:started?(Date.now()-started)/1000:0;
        el('time').textContent=clock(seconds);
        if (kind==='file') {
            el('seek').value=video.currentTime;
            el('playback').textContent=video.paused?'播放':'暂停';
        }
        if (active) {
            const connected=[...peers.values()].filter(p=>p.pc.connectionState==='connected');
            const total=connected.reduce((v,p)=>v+(p.sender&&p.enabled?p.profile.kbps:0)+(hasSound()?p.profile.width?96:48:0),0);
            el('budget').textContent=(config.relay ? (connected.length?'服主转播 · 单路 ':'连接转播中 · ') : connected.length+' 路连接 · 预算 ')+(total/1000).toFixed(2)+' Mbps';
        }
    }
    follow.onchange=()=>message(follow.checked?'开始放映后，控制台可播放、定位和暂停此文件。您随时可以结束放映。':'');
    el('display').onclick=()=>select('display');
    el('camera-device').onclick=()=>select('camera');
    el('file').onclick=()=>el('picker').click();
    el('picker').onchange=e=>{ if(e.target.files[0]) select('file',e.target.files[0]); };
    el('discard').onclick=discard;
    el('cameras').onchange=()=>changeDevice(true);
    el('inputs').onchange=()=>changeDevice(false);
    el('playback').onclick=()=>video.paused?video.play().catch(e=>message(blocked(e))):video.pause();
    el('seek').oninput=e=>{ if(kind==='file') video.currentTime=Number(e.target.value); };
    video.onended=()=>{ if (kind==='file' && active) end(); };
    video.ontimeupdate=()=>{
        if (following && !video.paused && video.currentTime>=video.duration-.19) video.pause();
        progress();
    };
    quality.onchange=budget;
    action.onclick=broadcast;
    window.addEventListener('dragover',e=>{
        e.preventDefault();
        if (!active && !closed) document.body.classList.add('dragging');
    });
    window.addEventListener('dragleave',()=>document.body.classList.remove('dragging'));
    window.addEventListener('drop',e=>{
        e.preventDefault();
        document.body.classList.remove('dragging');
        if (e.dataTransfer.files.length) select('file',e.dataTransfer.files[0]);
    });
    window.addEventListener('pagehide',()=>end());
    const interval=setInterval(()=>{
        if (closed) clearInterval(interval);
        else progress();
    },500);
    link.config().then(data=>{
        config=data;
        quality.value=String(data.quality);
        budget();
        link.poll(receive,()=>end(false));
    }).catch(()=>end(false));
})();
