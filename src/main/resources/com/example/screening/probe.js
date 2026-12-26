'use strict';
// No capture permissions, remote peer, playback or IP logging. Never infer NAT type from one sample.
(async()=>{
    const flags=new Set();
    let pc;
    try {
        const {ice,policy}=await StageLink.config();
        pc=new RTCPeerConnection({iceServers:ice,iceTransportPolicy:policy});
        pc.createDataChannel('check');
        const done=new Promise(resolve=>{
            pc.onicecandidate=({candidate:c})=>{
                if (!c) { resolve(); return; }
                if (c.type==='host') flags.add('host');
                if (c.type==='srflx') flags.add('mapped');
                if ((c.address||'').includes(':') && c.type!=='relay') flags.add('ipv6');
                if (c.type==='relay') {
                    flags.add('relay');
                    if (c.relayProtocol==='tls') flags.add('tls');
                    else if (c.relayProtocol==='tcp') flags.add('tcp');
                }
            };
        });
        await pc.setLocalDescription(await pc.createOffer());
        await Promise.race([done,StageLink.wait(2000)]);
    } catch { flags.add('failed'); }
    finally { pc?.close(); }
    await StageLink.send('probe','',[...flags].join(','));
})().catch(()=>{});
