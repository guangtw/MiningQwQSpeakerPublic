// Exercise the actual clock class with a deterministic, slowly seeking element.
'use strict';
const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const path=require('node:path');
const code=fs.readFileSync(path.resolve(__dirname,'../../src/main/resources/com/example/screening/cue.js'),'utf8');
const StageCueClock=vm.runInNewContext(code+'\nStageCueClock;');
const element=()=>({paused:false, seeking:false, currentTime:0, duration:90});

test('periodic sync never restarts a slow seek, even under persistent drift',()=>{
    const clock=new StageCueClock(), video=element();
    let resume=0, playing=0, count=0;
    for (let now=0; now<=16000; now+=10) {
        if (video.seeking && now>=resume) {
            video.seeking=false;
            clock.seeked(now);
        }
        if (now%1000===0) {
            const target=clock.locate(video,true,now+400,3000,now);
            if (target!==null) {
                assert.ok(!video.seeking);
                if (count) assert.ok(now-resume>=1000);
                video.currentTime=target;
                video.seeking=true;
                count++;
                resume=now+1350;
            }
        }
        if (!video.seeking) {
            playing+=10;
            video.currentTime+=.01;
        }
    }
    assert.equal(count,6);
    assert.ok(playing>=8000);
});

test('a changed origin, a hold and a rewind remain immediate and exact',()=>{
    const clock=new StageCueClock(), video=element();
    assert.equal(clock.locate(video,true,8000,10000,0),8);
    video.currentTime=8;
    video.seeking=true;
    assert.equal(clock.locate(video,true,8800,10000,800),null);
    assert.equal(clock.locate(video,true,2200,16600,800),2.2);
    clock.seeked(1200);
    video.currentTime=2.2;
    video.seeking=false;
    assert.equal(clock.locate(video,false,10000,9000,1300),10);
    assert.equal(clock.locate(video,false,2000,17000,1400),2);
    assert.equal(clock.locate(video,false,0,19000,1500),0);
    assert.equal(clock.locate(video,true,100,18900,1600),.1);
});

test('normal playback keeps its clock and corrections stay inside the file',()=>{
    const clock=new StageCueClock(), video=element();
    assert.equal(clock.locate(video,true,0,5000,0),null);
    video.currentTime=.780;
    assert.equal(clock.locate(video,true,1000,5000,1000),null);
    assert.equal(clock.locate(video,true,1001,5000,1001),1.001);
    clock.seeked(1551);
    assert.equal(clock.locate(video,true,2000,5000,2000),null);
    assert.equal(clock.locate(video,true,3000,5000,3000),3.18);
    clock.seeked(3500);
    assert.equal(clock.locate(video,true,89900,5000,90000),89.96);
    assert.equal(clock.locate(video,true,2000,80000,90010),2);
});
