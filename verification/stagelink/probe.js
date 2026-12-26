'use strict';
const sender = document.body.id === 'a';
const result = {secure: isSecureContext, rtc: !!window.RTCPeerConnection,
    micApi: !!navigator.mediaDevices?.getUserMedia, screenApi: !!navigator.mediaDevices?.getDisplayMedia};
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
async function post(route, body) {
    const response = await fetch(route, {method:'POST', body});
    if (!response.ok) throw Error(route + ' HTTP ' + response.status);
    return response.text();
}
let ended = false;
function finish(error) {
    if (ended) return;
    ended = true;
    if (error) result.failure = String(error).replace(/https?:\S+/g, '[url]').slice(0, 180);
    result.ok = !error;
    post('result', JSON.stringify(result));
}
window.onunhandledrejection = e => finish(e.reason);
window.onerror = message => finish(message);
setTimeout(() => finish('probe timeout'), 55000);
async function waitFor(test, ms = 15000) {
    const until = performance.now() + ms;
    while (!test()) {
        if (performance.now() > until) throw Error('timeout at ' + result.step);
        await sleep(40);
    }
}
async function hash(data) {
    const digest = await crypto.subtle.digest('SHA-256', data);
    return Array.from(new Uint8Array(digest), v => v.toString(16).padStart(2, '0')).join('');
}
async function signal(pc, kind) {
    if ((kind === 'offer') === sender) {
        await pc.setLocalDescription();
        await waitFor(() => pc.iceGatheringState === 'complete', 8000);
        const text = JSON.stringify(pc.localDescription);
        result.signalBytes = new TextEncoder().encode(text).length;
        await post(kind, text);
    } else {
        const until = performance.now() + 23000;
        while (performance.now() < until) {
            const response = await fetch(kind);
            if (response.status === 200) return pc.setRemoteDescription(await response.json());
            await sleep(100);
        }
        throw Error('missing ' + kind);
    }
}
async function transfer(channel) {
    if (sender) {
        const data = await (await fetch('tone.wav')).arrayBuffer();
        result.sha256 = await hash(data);
        result.bytes = data.byteLength;
        channel.onmessage = e => { result.file = e.data === result.sha256; };
        channel.send(JSON.stringify({bytes:result.bytes, sha256:result.sha256}));
        const start = performance.now();
        result.maxQueued = 0;
        for (let offset=0; offset<data.byteLength; offset+=32768) {
            await waitFor(() => channel.bufferedAmount <= 262144);
            channel.send(data.slice(offset, offset+32768));
            result.maxQueued = Math.max(result.maxQueued, channel.bufferedAmount);
        }
        await waitFor(() => result.file);
        result.ackMs = Math.round(performance.now()-start);
    } else {
        await waitFor(() => result.file);
    }
}
function receiver(channel) {
    channel.binaryType = 'arraybuffer';
    let data, expected, size = 0;
    channel.onmessage = async ({data:chunk}) => {
        if (typeof chunk === 'string') {
            expected = JSON.parse(chunk);
            if (data || expected.bytes > 4*1024*1024) throw Error('bad manifest');
            data = new Uint8Array(expected.bytes);
            return;
        }
        data.set(new Uint8Array(chunk), size);
        size += chunk.byteLength;
        if (size === data.length) {
            result.bytes = size;
            result.sha256 = await hash(data);
            if (result.sha256 !== expected.sha256) throw Error('hash mismatch');
            const headers = {'X-File-Hash':result.sha256};
            const broken = data.slice();
            broken[199] ^= 1;
            const rejected = await fetch('received.wav', {method:'POST', headers, body:broken});
            if (rejected.status !== 422) throw Error('corrupt file accepted');
            result.rejectedBadFile = true;
            const saved = await fetch('received.wav', {method:'POST', headers, body:data});
            const written = await saved.text();
            if (written !== result.sha256) throw Error('disk mismatch');
            channel.send(written);
            result.file = true;
        }
    };
}
async function probe() {
    result.step = 'init';
    const pc = new RTCPeerConnection({iceServers:[]});
    pc.onconnectionstatechange = () => { result.connection = pc.connectionState; };
    pc.oniceconnectionstatechange = () => { result.ice = pc.iceConnectionState; };
    const context = new AudioContext({sampleRate:48000});
    result.context = context.state;
    context.onstatechange = () => { result.context = context.state; };
    context.resume();
    await context.audioWorklet.addModule('meter.js');
    const source = context.createOscillator();
    source.frequency.value = sender ? 440 : 660;
    const output = context.createMediaStreamDestination();
    const gain = context.createGain();
    gain.gain.value = 0.2;
    source.connect(gain).connect(output);
    source.start();
    pc.addTrack(output.stream.getAudioTracks()[0], output.stream);
    const canvas = document.createElement('canvas');
    canvas.width = 1280;
    canvas.height = 720;
    const paint = canvas.getContext('2d');
    let frame = 0;
    setInterval(() => {
        paint.fillStyle = (frame++ % 8 < 4) ? 'red' : 'blue';
        paint.fillRect(0,0,1280,720);
        paint.fillStyle = 'white';
        paint.fillRect(frame*12%1200, 0, 80, 720);
    }, 50);
    const videoStream = canvas.captureStream(20);
    const videoTrack = videoStream.getVideoTracks()[0];
    videoTrack.contentHint = 'detail';
    const videoSender = pc.addTrack(videoTrack, videoStream);
    const settings = videoSender.getParameters();
    settings.degradationPreference = 'maintain-resolution';
    await videoSender.setParameters(settings);
    const sample = document.createElement('canvas').getContext('2d', {willReadFrequently:true});
    const meter = new AudioWorkletNode(context, 'meter');
    let pending = Promise.resolve(), backlog = 0;
    result.maxBacklog = 0;
    meter.port.onmessage = e => {
        result.maxBacklog = Math.max(++backlog, result.maxBacklog);
        pending = pending.then(async () => {
            const reply = await post('pcm', e.data);
            [result.blocks, result.pcmSpanMs, result.maxGapMs] = reply.split(',').map(Number);
            backlog--;
        }).catch(finish);
    };
    const mute = context.createGain();
    mute.gain.value = 0;
    meter.connect(mute).connect(context.destination);
    pc.ontrack = ({track}) => {
        const player = document.createElement(track.kind);
        document.body.appendChild(player);
        player.muted = true;
        player.srcObject = new MediaStream([track]);
        player.play();
        if (track.kind === 'audio') {
            context.createMediaStreamSource(player.srcObject).connect(meter);
        } else {
            setInterval(() => {
                if (player.readyState < 2) return;
                sample.drawImage(player, 0,0,1,1);
                const [r,g,b] = sample.getImageData(0,0,1,1).data;
                if (r-b>120) result.red = true;
                if (b-r>120) result.blue = true;
            }, 70);
        }
    };
    let channel;
    if (sender) channel = pc.createDataChannel('file', {ordered:true});
    else pc.ondatachannel = e => { channel = e.channel; receiver(channel); };
    result.h264Advertised = RTCRtpSender.getCapabilities('video').codecs.some(c => c.mimeType.toLowerCase() === 'video/h264');
    result.step = 'offer';
    await signal(pc,'offer');
    result.step = 'answer';
    await signal(pc,'answer');
    result.step = 'open';
    await waitFor(() => channel?.readyState === 'open');
    result.step = 'file';
    await transfer(channel);
    result.step = 'media';
    let fullSizeFrames = 0;
    for (let i=0; i<40; i++) {
        await sleep(350);
        const stats = await pc.getStats();
        for (const entry of stats.values()) {
            if (entry.type === 'transport' && entry.selectedCandidatePairId) {
                const pair = stats.get(entry.selectedCandidatePairId);
                const local = stats.get(pair.localCandidateId);
                result.route = local.candidateType + '/' + local.protocol;
            }
            if (entry.type !== 'inbound-rtp') continue;
            result[entry.kind] = stats.get(entry.codecId)?.mimeType;
            if (entry.kind === 'video') {
                result.frames = entry.framesDecoded;
                result.width = entry.frameWidth;
                result.height = entry.frameHeight;
                result.frameRate = entry.framesPerSecond;
                if (result.width !== 1280 || result.height !== 720) fullSizeFrames = result.frames || 0;
                result.consecutiveFrames = result.frames - fullSizeFrames;
            }
            if (entry.kind === 'audio') result.samples = entry.totalSamplesReceived;
        }
        if (result.blocks === 150 && result.red && result.blue && result.consecutiveFrames >= 40 && result.width === 1280 && result.height === 720 &&
            result.samples >= 48000 && result.audio?.toLowerCase() === 'audio/opus' && result.route) {
            result.step = 'done';
            finish();
            return;
        }
    }
    throw Error('incomplete media');
}
probe().catch(finish);
