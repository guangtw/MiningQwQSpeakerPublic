package com.example.screen;

import com.example.stagelink.StageClient;
import static com.example.screen.ConsoleSurface.*;

/** The host must explicitly request a local picker. Selecting this tab shares nothing. */
final class ScreeningDesk {
    private int capacity=8;
    private boolean confirm;

    void reset() { confirm=false; }

    void draw(MusicConsoleScreen d,int x,int y,int w,int height) {
        var show = StageClient.screening();
        if (show == null) { d.label("请先进入支持 StageLink 的世界",x,y+4,w,DIM); return; }
        int step = Math.max(17, Math.min(30,height/5));
        int h = Math.min(22,step-2);
        var desk = d.pos();
        var info = show.describe(desk);
        boolean owner = show.hosting(desk);
        d.label(info.isEmpty() ? owner ? "放映准备" : "将画面投到本台巨幕" : info,x,y+4,w,GOLD);
        d.label(show.status(),x,y+step+4,w,TYPE);
        int row=y+step*2;
        if (owner || !info.isEmpty()) {
            boolean here=show.watching(desk);
            int half=(w-3)/2;
            if(owner) d.btn(x,row,half,h,"结束放映",RED,show::stop);
            else d.btn(x,row,half,h,here ? "离开观看" : "加入观看",MINT,()->{
                if(here) show.leave(); else show.watch(desk);
            });
            if(here && show.audioOnly()) d.btn(x+half+3,row,half,h,"选画质观看",LILAC,()->show.watch(desk));
            else if(here) d.btn(x+half+3,row,half,h,show.saving()?"恢复画面":show.hasSound()?"只听声音":"暂停画面",LILAC,show::toggleSaving);
            else if(!info.isEmpty() && owner) d.btn(x+half+3,row,half,h,"本机观看",MINT,()->show.watch(desk));
            d.box(x,row+step+3,w,4,LINE);
            int px=here ? show.level()*w/100 : 0;
            if(px>0) d.box(x,row+step+3,px,4,MINT);
            if(height>=5*step) d.label("观众可用 /stagelink watch 选择画质",x,row+2*step+3,w,DIM);
            return;
        }
        int relay=show.relayCapacity();
        if (capacity>8 && capacity!=relay) { capacity=8; confirm=false; }
        if (confirm) {
            d.label("在本机浏览器中选择来源，确认后才发送。",x,row+3,w,TYPE);
            d.label(capacity>8?"音画将发往服主转播服务。仅分享获授权内容。":"直连可能互见 IP。请只放映获授权的内容。",x,row+step+3,w,GOLD);
            d.btn(x,row+2*step,w-53,h,"打开放映页",MINT,()->{ confirm=false; show.host(desk,capacity); });
            d.btn(x+w-50,row+2*step,50,h,"取消",0,()->confirm=false);
            return;
        }
        d.label("观众上限",x,row+4,54,DIM);
        String[] options = relay>8 ? new String[]{"2","4","6","8",relay+" 人"} : new String[]{"2 人","4 人","6 人","8 人"};
        d.segments(x+56,row,w-56,h,options,capacity>8 ? 4 : capacity/2-1,LILAC,i->capacity=i==4?relay:2*i+2);
        String budget = capacity>8 ? "服主转播  ·  720p 单路上行约 1.6 Mbps" :
                "好友直连  ·  720p 上行约 "+(capacity*16/10.0)+" Mbps";
        d.label(budget,x,row+step+4,w,DIM);
        d.btn(x,row+step*2,w,h,"选择放映来源",MINT,()->confirm=true);
    }
}
