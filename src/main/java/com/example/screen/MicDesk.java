package com.example.screen;

import com.example.audio.soundfield.MicDucking;
import com.example.stagelink.StageClient;
import static com.example.screen.ConsoleSurface.*;

/** Four receiver strips and an explicitly local input section. */
final class MicDesk {
    private int confirm=-1;
    private long refresh,lastSend;
    private int moving=-1,preview;
    private final int[] restore={100,100,100,100};
    void reset() {confirm=-1;refresh=0;}

    void draw(MusicConsoleScreen d,int x,int y,int w,int h) {
        var mic=StageClient.microphone();
        if(mic==null) return;
        long now=System.currentTimeMillis();
        if(now-refresh>1500) { mic.monitor(d.pos()); refresh=now; }
        int step=Math.min(32,h/7),bh=Math.min(22,step-2);
        if(confirm>=0) {
            d.box(x,y,w,h,INK);
            d.label(confirm==4 ? "接收本台人声" : confirm==5 ? "持续开麦" : "接入话筒  /  CH "+(confirm+1),x+10,y+9,w-20,GOLD);
            d.label("StageLink 直连可能向同服听众或发言人暴露 IP。",x+10,y+step+6,w-20,TYPE);
            d.label(confirm==4 ? "只接收，不使用你的录音设备。" : confirm==5 ?
                    "开启后持续发送，切出游戏即关闭自由麦。" : "退出控制台后按住 V 发言，松开即停。",x+10,y+2*step+6,w-20,TYPE);
            d.label("建议戴耳机，避免外放串入话筒。",x+10,y+3*step+6,w-20,DIM);
            d.btn(x+9,y+5*step,(w-24)/2,bh,"取消",0,()->confirm=-1);
            d.btn(x+w/2+2,y+5*step,(w-24)/2,bh,confirm==5 ? "确认开麦" : "本次允许",MINT,()->{
                if(confirm==4) mic.listen(d.pos());
                else if(confirm==5) mic.latch();
                else mic.arm(d.pos(),confirm);
                confirm=-1;
            });
            return;
        }
        int right=x+w;
        int room = w - (mic.mixer ? 152 : 72);
        d.label(mic.status(),x,y+(bh-8)/2,room,mic.live()?MINT:TYPE);
        if (d.over(x,y,room,bh)) d.hint=mic.status();
        if (mic.mixer) {
            var title = switch (mic.ducking) {
                case SPEECH -> "闪避 · 主持";
                case SINGING -> "闪避 · 演唱";
                case OFF -> "闪避 · 关";
            };
            d.btn(right-149,y,75,bh,title,mic.ducking==MicDucking.OFF?0:GOLD,mic::nextDucking);
            if(d.over(right-149,y,75,bh)) d.hint="人声响起时压低本台伴奏  ·  主持 −8 dB / 演唱 −3 dB / 关";
        }
        d.btn(right-70,y,70,bh,mic.listening()?"停止接收":"接收本台",mic.listening()?MINT:0,()->{
            if(mic.listening()) mic.listen(null); else confirm=4;
        });
        y+=step;
        int label=Math.min(118,w/3),fw=w-label-98;
        for(int i=0;i<4;i++) {
            int n=i,tx=x+label,top=y,cy=y+bh/2;
            d.box(x,y,w,bh,PANEL);
            d.fill(x,y,3,bh,mic.names[i].isEmpty()?LINE:MINT);
            d.label("0"+(i+1)+"   "+(mic.names[i].isEmpty()?"空闲":mic.names[i]),x+7,cy-4,label-9,TYPE);
            if(d.drag==null) moving=-1;
            int value=moving==i?preview:mic.gains[i];
            d.fill(tx,cy-3,fw,2,LINE);
            d.fill(tx,cy-3,fw*mic.levels[i]/100,2,mic.levels[i]>85?GOLD:MINT);
            d.fill(tx,cy+2,fw,1,MUTE);
            d.fill(tx+(fw-4)*value/100,cy,4,6,mic.mixer?GOLD:MUTE);
            if(mic.mixer) {
                d.hit(tx,top,fw,bh,()->{
                    moving=n;
                    d.drag=()->{
                        preview=Math.clamp(Math.round((d.mx-tx)*100f/(fw-1)),0,100);
                        long time=System.currentTimeMillis();
                        if(time-lastSend>90) {mic.fader(n,preview);lastSend=time;}
                    };
                    d.drag.run();
                    d.release=()->{mic.fader(n,preview);moving=-1;};
                });
                d.hit(tx+fw+2,top,34,bh,()->{
                    if(value>0) restore[n]=value;
                    mic.fader(n,value==0?restore[n]:0);
                });
            }
            d.label(value==0?"静音":value+"%",tx+fw+4,cy-4,32,value==0?RED:DIM);
            d.btn(right-59,y,59,bh,"接入",0,mic.armed() || !mic.receiver || !mic.names[n].isEmpty()?null:()->confirm=n);
            y+=step;
        }
        int split=w/3;
        d.btn(x,y,split-2,bh,mic.device(),0,mic.live()?null:mic::nextDevice);
        d.btn(x+split,y,split-2,bh,"输入 "+mic.trim()+"%",0,mic::nextGain);
        d.btn(x+split*2,y,w-split*2,bh,mic.threshold()==0?"噪声门关":"门限 −"+mic.threshold()+" dB",0,mic::nextGate);
        y+=step;
        if(mic.armed()) {
            d.btn(x,y,74,bh,"断开话筒",RED,mic::off);
            d.btn(x+78,y,78,bh,mic.free()?"关自由麦":"自由麦",mic.free()?GOLD:0,()->{
                if(mic.free()) mic.latch(); else confirm=5;
            });
        }
        int pad=mic.armed()?162:0;
        int size=Math.min(99,w-pad);
        String profile=switch(mic.cleanup()) {
            case 1 -> "人声降噪";
            case 2 -> "降噪 + 消回声";
            default -> "原声演唱";
        };
        d.btn(right-size,y,size,bh,profile,mic.cleanup()>0?LILAC:0,mic.live()?null:mic::nextCleanup);
        if (d.over(right-size,y,size,bh)) d.hint=mic.live() ? "停止发言后可切换" :
                "外放时可消减游戏音箱回声，仍建议戴耳机";
        if (w-pad-size>26)
            d.label(!mic.receiver?"请紧贴控制台放置接收机":!mic.mixer?"紧贴控制台放调音台可调推子":"拖推子调音量  ·  点数值静音",
                    x+pad,y+(bh-8)/2,w-pad-size-4,mic.receiver?DIM:GOLD);
    }
}
