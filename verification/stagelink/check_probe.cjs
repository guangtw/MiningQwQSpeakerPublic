// Exercise the exact JS built by the Java probe in a synthetic page. Never open a network connection.
'use strict';
const fs=require('node:fs');
const vm=require('node:vm');
const assert=require('node:assert/strict');
const filename=process.argv[2];
if (!filename) throw Error('Provide the screen probe exported by verification/ci/check.py');
const probe=new vm.Script(fs.readFileSync(filename,'utf8'));
function scan(href,src,canonical='') {
    const messages=[];
    const media={src,currentSrc:src,paused:false,readyState:4,currentTime:2.5,
        getBoundingClientRect:()=>({left:0,top:0,right:800,bottom:450,width:800,height:450})};
    const page={title:'Test',addEventListener(){},
        querySelectorAll(selector){return selector==='iframe'?[]:[media];},
        querySelector(selector){return selector.startsWith('link') && canonical ? {href:canonical} : null;}};
    const window={innerWidth:800,innerHeight:450,addEventListener(){},HTMLMediaElement:class {},
        getComputedStyle:()=>({display:'block',visibility:'visible',opacity:1})};
    probe.runInNewContext({window,document:page,location:{href},URL,MutationObserver:class{observe(){}},
        console:{info(value){messages.push(value);}}},{timeout:2000});
    assert.match(page.title,/\/\/__MQV__\|[0-9a-f-]{36}\|/);
    assert.match(page.title,/\/\/__MQC__\|[0-9a-f-]{36}\|2\.500\|1/);
    assert.ok(messages.length>0);
    for (const message of messages) {
        assert.match(message,/\/\/__MQV__\|[0-9a-f-]{36}\|/);
        assert.doesNotMatch(message,/https?:|fixture|\/\/__MQP?__\|/);
    }
    return page.title;
}
const watch='https://stage.example/watch?v=123';
const audio='https://stage.example/track.flac';
const title=scan(watch,audio);
assert.ok(title.includes(watch) && title.includes(audio));
for (const raw of [audio+'?X-Amz-Signature=fixture',audio+'#access_token=fixture',
    'https://fixture@stage.example/cue.wav','https://192.168.1.17/fixture.wav',
    'https://m1.music.126.net/fixture.wav',audio+'?next=fixture',
    'https://stage.example/%2574oken/fixture/s.mp3',audio+'?id=%253Ftoken%253Dfixture']) {
    for (const sample of [scan(raw,audio),scan(watch,raw),scan(watch,audio,raw)])
        assert.doesNotMatch(sample,/fixture/);
}
console.log('Screen probe checked public metadata, private query and path rejection, crop, clock and console output');
