package com.example.screen;

import com.example.block.ShowTimeline;
import com.example.block.ShowTimeline.*;
import com.example.data.WorldSong;
import com.example.stagelink.ShowClient;
import com.example.stagelink.StageClient;
import net.minecraft.client.gui.widget.TextFieldWidget;

import java.util.List;
import java.util.Locale;

import static com.example.screen.ConsoleSurface.*;

/** The four lanes share a playhead. Editing the score and locating a running show are distinct actions. */
final class ShowDesk {
    private static final int[] COLORS={MINT,GOLD,LILAC,0xff88cbff};
    private static final String[] LANES={"音乐","灯光","视频","话筒"};
    private static final Lane[] ORDER=Lane.values();
    private enum Page { TRACKS, PICK, LENGTH }
    private final MusicConsoleScreen d;
    private Page page=Page.TRACKS;
    private Lane lane=Lane.SONG;
    private int cursor, selected=-1, preview=-1, zoom=1, first, length, step=1000;
    private long revision=-1, lastRead;
    private TextFieldWidget filter;
    private List<WorldSong> cached=List.of(), matches=List.of();
    private String query="";
    private Program program=Program.EMPTY;
    private Mode mode=Mode.STOPPED;
    private record MixLabel(String full,String compact,int[] gains) {}
    private final MixLabel[] mixes=new MixLabel[ShowTimeline.LIMIT];
    private final int[] nextOnLane=new int[ShowTimeline.LIMIT];

    // Calculated once per score, including when only the program length changes.
    // Song titles remain dynamic because the operator can rename a library item.
    private void indexTracks() {
        int[] next={program.duration(),program.duration(),program.duration(),program.duration()};
        java.util.Arrays.fill(mixes,null);
        for (int i=program.cues().size()-1;i>=0;i--) {
            var cue=program.cues().get(i);
            int track=cue.lane().ordinal();
            nextOnLane[i]=next[track];
            next[track]=cue.at();
            if (cue.lane()==Lane.MIX)
                mixes[i]=new MixLabel(description(cue),cue.value().replace(',','/'),cue.gains());
        }
    }

    ShowDesk(MusicConsoleScreen screen) { d=screen; }
    void setup() { filter=d.makeField(84); }
    void open() {
        page=Page.TRACKS;
        cancel();
        read();
    }
    void cancel() { preview=-1; }

    private void read() {
        var show=StageClient.show();
        if (show!=null) show.request(d.pos());
        lastRead=System.currentTimeMillis();
    }
    private void command(String command) {
        var show=StageClient.show();
        if (show!=null) show.send(d.pos(),command);
    }
    private boolean edit(long expected,String command) {
        var show=StageClient.show();
        if (show!=null && show.edit(d.pos(),expected,command)) return true;
        d.showStatus("演出已更新，请核对后重试");
        return false;
    }
    private static String time(int ms) {
        int sec=ms/1000;
        return (sec/60<10 ? "0" : "")+sec/60+":"+(sec%60<10 ? "0":"")+sec%60+"."+ms%1000/100;
    }
    private int ink() { return COLORS[lane.ordinal()]; }
    private int clamp(int at) { return Math.clamp(Math.round(at*.01f)*100,0,program.duration()-100); }
    private void back() { page=Page.TRACKS; d.unfocusText(); }
    private void go(int at) {
        cursor=clamp(at);
        selected=-1;
        if (mode!=Mode.STOPPED) command("seek|"+cursor);
    }
    private void play() {
        if (mode==Mode.PLAYING) command("pause");
        else command("play|"+Math.min(cursor,program.duration()-1));
    }
    private void pick() {
        first=0;
        filter.setText("");
        page=Page.PICK;
    }
    private void put(String value) {
        edit(revision,"put|"+cursor+"|"+lane+"|"+value);
        back();
    }
    private String description(Cue cue) {
        return switch (cue.lane()) {
            case LIGHT -> "场景 "+(Integer.parseInt(cue.value())+1);
            case MIX -> cue.value().replace(","," / ");
            case FILM -> switch (cue.value()) {
                case "play" -> "播放";
                case "hold" -> "定格";
                default -> "熄屏";
            };
            case SONG -> cue.value().isEmpty() ? "停止伴奏" : d.showSongName(cue.value());
        };
    }

    boolean key(int key,boolean shift) {
        if (d.drag!=null && preview>=0) {
            if (key==256) d.cancelDrag();
            return true;
        }
        if (page!=Page.TRACKS) {
            if (key==256) { back();return true; }
            return false;
        }
        switch(key) {
            case 32 -> play();
            case 268 -> go(0);
            case 262,263 -> go(cursor+(key==262?1:-1)*(shift ? 5000 : 100));
            case 257,335 -> { if (mode==Mode.STOPPED) pick(); }
            default -> { return false; }
        }
        return true;
    }

    void draw(int x,int y,int w,int h) {
        var show=StageClient.show();
        if (show==null) { d.label("请先连接 StageLink",x,y+4,w,DIM);return; }
        var score=show.score(d.pos());
        if (d.now-lastRead>(score==null ? 800 : 5000)) read();
        if (score==null) { d.label("正在读取本台演出…",x,y+4,w,DIM);return; }
        if (revision!=score.revision()) {
            if (revision>=0 && (page!=Page.TRACKS || preview>=0)) {
                d.cancelDrag();
                back();
                d.showStatus("节目已更新，请重新选择动作");
            }
            program=score.program();
            indexTracks();
            revision=score.revision();
            selected=-1;
            preview=-1;
            cursor=clamp(cursor);
        }
        var nextMode=show.mode(d.pos());
        if (mode!=nextMode && preview>=0) d.cancelDrag();
        mode=nextMode;
        if (mode!=Mode.STOPPED) {
            if (page!=Page.TRACKS) back();
            cursor=show.position(d.pos());
        }
        if (!show.error().isEmpty()) {
            d.label(show.error(),x,y+2,w,RED);
            y+=13;h-=13;
        }
        if (page==Page.LENGTH) { length(x,y,w,h); return; }
        if (page==Page.PICK) { picker(x,y,w,h); return; }

        boolean live=mode!=Mode.STOPPED;
        int bh=h<133 ? 17 : 21;
        int pos=preview>=0 ? preview : cursor;
        d.label(time(pos),x+2,y+(bh-8)/2,59,live ? GOLD : TYPE);
        d.btn(x+61,y,40,bh,mode==Mode.PLAYING ? "暂停" : mode==Mode.PAUSED ? "继续" : "开演",MINT,this::play);
        d.btn(x+104,y,36,bh,live ? "结束" : "归零",live?RED:0,live ? ()->command("stop") : ()->go(0));
        d.btn(x+143,y,36,bh,program.loop() ? "循环":"单次",program.loop()?LILAC:0,live?null:()->edit(revision,"loop"));
        int end=x+w;
        d.btn(end-38,y,38,bh,"×"+zoom,0,()->zoom=zoom>=16?1:zoom*2);
        d.btn(end-109,y,68,bh,time(program.duration()),0,live?null:()->{length=program.duration();page=Page.LENGTH;});
        if (w>368) d.label("总时长",end-144,y+(bh-8)/2,33,DIM);
        if (w>490) d.label(program.cues().size()+" / "+ShowTimeline.LIMIT+" 个动作",x+190,y+(bh-8)/2,w-340,DIM);
        if (d.over(end-109,y,68,bh)) d.hint="修改演出时长";
        if (d.over(end-38,y,38,bh)) d.hint="以光标为中心缩放时间轴";
        int ruler=h>=97 ? 12 : 0;
        int trackY=y+bh+4+ruler;
        int rows=Math.max(10,Math.min(34,(h-2*bh-10-ruler)/4));
        int bottom=trackY+4*rows;
        tracks(x,trackY,w,rows,pos,live,ruler>0);
        int footer=bottom+4;
        if (live) {
            d.btn(x,footer,53,bh,"上一个",0,()->jump(-1));
            d.btn(x+56,footer,53,bh,"下一个",0,()->jump(1));
            d.label(mode==Mode.PLAYING ? "点轨道跳转  ·  空格暂停" : "已暂停  ·  拖动定位",x+119,footer+(bh-8)/2,w-119,GOLD);
        } else {
            int size=w<370 ? 32 : 41;
            d.btn(x,footer,size,bh,"−",0,()->go(cursor-step));
            d.btn(x+size+2,footer,42,bh,step==100 ? "0.1 秒" : step/1000+" 秒",0,
                    ()->step=switch (step) { case 100->1000; case 1000->5000; case 5000->30_000; default->100; });
            d.btn(x+size+46,footer,size,bh,"+",0,()->go(cursor+step));
            var here=program.latest(lane,cursor);
            boolean exists=here!=null && here.at()==cursor;
            // A held marker owns selection until mouse-up. Redrawing the old
            // cursor over a different cue must not steal the drag.
            int index=exists ? program.cues().indexOf(here) : -1;
            if (d.drag==null) selected=index;
            int start=x+size*2+52;
            d.btn(start,footer,Math.min(88,end-start-50),bh,(exists?"更改":"添加")+LANES[lane.ordinal()],ink(),this::pick);
            if (exists) d.danger(end-46,footer,46,"删除","show:"+revision+":"+index,()->edit(revision,"delete|"+index));
            else d.btn(end-46,footer,46,bh,"下一点",0,()->jump(1));
            if (w>417) d.label(exists?description(here):"选轨道，再定时间",start+96,footer+(bh-8)/2,end-start-146,DIM);
        }
        if (y+h-footer-bh>=13) {
            String hint=live ? "演出期间话筒授权始终由本人控制" : "点选轨道  ·  拖动色标改时间  ·  方向键微调";
            if (selected>=0 && selected<program.cues().size() && !live)
                hint=LANES[lane.ordinal()]+"  /  "+description(program.cues().get(selected));
            d.label(hint,x,footer+bh+5,w,DIM);
        }
    }

    private void jump(int sign) {
        int target=sign>0 ? program.duration()-100 : 0;
        for (var c:program.cues()) {
            if (sign>0 && c.at()>cursor+80) { target=c.at();break; }
            if (sign<0 && c.at()<cursor-80) target=c.at();
        }
        go(target);
    }

    private int toTime(int mouseX,int left,int span,int start,int length) {
        return clamp(start+(int)((long)(mouseX-left)*length/span));
    }

    private void tracks(int x,int y,int width,int h,int playhead,boolean live,boolean ruler) {
        int left=x+42, span=width-46;
        int length=Math.max(1000,program.duration()/zoom);
        int start=Math.clamp(cursor-length/2,0,program.duration()-length);
        int height=h*4;
        if (ruler) {
            int marks=span>530 ? 8 : 4;
            for (int i=0;i<=marks;i++) {
                int px=left+span*i/marks;
                String stamp=time(start+length*i/marks);
                if (length>=60_000) stamp=stamp.substring(0,stamp.length()-2);
                d.center(stamp,Math.clamp(px-24,left-20,left+span-44),y-11,47,MUTE);
            }
            d.hit(left-2,y-12,span+6,12,()->{
                selected=-1;
                d.drag=()->preview=toTime(d.mx,left,span,start,length);
                d.drag.run();
                d.release=()->{go(preview);preview=-1;};
            });
        }
        d.box(left-1,y,span+5,height-1,INK);
        for (int i=0;i<4;i++) {
            int rowY=y+i*h;
            Lane row=ORDER[i];
            boolean chosen=lane==row;
            int color=COLORS[i];
            d.btn(x,rowY,38,h-1,LANES[i],chosen ? color : 0,()->{lane=row;selected=-1;});
            if (chosen) d.fill(left,rowY,span,h-1,0x222c4166);
            d.fill(left,rowY+h-1,span,1,LINE);
            if (ruler && d.over(left,rowY,span,h)) {
                d.fill(x-1,y-12,43,11,BASE);
                d.label(time(toTime(d.mx,left,span,start,length)),x,y-11,42,TYPE);
            }
            d.hit(left,rowY,span,h,()->{
                lane=row;
                selected=-1;
                d.drag=()->preview=toTime(d.mx,left,span,start,length);
                d.drag.run();
                d.release=()->{go(preview);preview=-1;};
            });
        }
        for (int i=0;i<=8;i++) d.fill(left+span*i/8,y,1,height,i%2==0 ? LINE : PANEL);
        for (int i=0;i<program.cues().size();i++) {
            var cue=program.cues().get(i);
            if (cue.at()<start || cue.at()>start+length) continue;
            int at=left+(int)((long)(cue.at()-start)*span/length);
            int rowY=y+cue.lane().ordinal()*h;
            boolean hot=d.over(at-4,rowY,10,h);
            int color=COLORS[cue.lane().ordinal()];
            int index=i;
            d.fill(at,rowY+2,4,h-5,hot || selected==index ? TYPE : color);
            int right=left+Math.min(span,(int)((long)(nextOnLane[i]-start)*span/length));
            if (right-at>24) {
                int room=right-at-9;
                var mix=mixes[i];
                String label=mix==null ? description(cue) : mix.full();
                int textWidth=d.tw(label);
                if (mix!=null && textWidth>room) {
                    label=mix.compact();
                    textWidth=d.tw(label);
                    if (textWidth>room) {
                        var gains=mix.gains();
                        int slot=Math.min(8,room/4);
                        for (int ch=0;ch<4;ch++) {
                            int px=at+7+slot*ch, level=Math.round((h-5)*gains[ch]*.01f);
                            d.fill(px,rowY+2,slot-1,h-5,LINE);
                            d.fill(px,rowY+h-3-level,slot-1,level,color);
                        }
                        label="";
                    }
                }
                // Two short labels such as 定格 and 播放 can sit very close
                // together on a scaled display. Keep one pixel at either end.
                int inset=7;
                if (mix==null && textWidth>room && textWidth<=room+3) {
                    inset=5;
                    room+=3;
                }
                d.label(label,at+inset,rowY+(h-8)/2,room,color);
                if (!hot && d.drag==null && d.over(at+6,rowY,right-at-6,h)
                        && textWidth>room) d.hint=description(cue);
            }
            if (hot && ruler) {
                d.fill(left-15,y-12,span+21,11,BASE);
                d.label(time(cue.at())+"   "+description(cue)+(live?"":"   拖动改时间"),left-9,y-11,span+8,color);
            }
            d.hit(at-3,rowY,9,h,()->{
                lane=cue.lane();
                if (live) { go(cue.at());return; }
                int grab=d.mx;
                long expected=revision;
                selected=index;
                preview=cue.at();
                d.drag=()->preview=clamp(cue.at()+(int)((long)(d.mx-grab)*length/span));
                d.release=()->{
                    if (preview>=0 && preview!=cue.at() && selected==index) {
                        if (occupied(cue,preview)) d.showStatus("同一轨道在此处已有动作");
                        else if (edit(expected,"move|"+index+"|"+preview)) cursor=preview;
                    } else if (selected==index) cursor=cue.at();
                    preview=-1;
                };
            });
        }
        if (!live && preview>=0 && selected>=0 && selected<program.cues().size() && ruler) {
            var cue=program.cues().get(selected);
            boolean conflict=occupied(cue,preview);
            int color=conflict ? RED : COLORS[cue.lane().ordinal()];
            d.fill(x-1,y-12,span+47,11,BASE);
            d.label(LANES[cue.lane().ordinal()]+"  "+time(cue.at())+"  →  "+time(preview)
                    +(conflict ? "   已有动作" : "   松开移动  ·  Esc 取消"),x,y-11,width,color);
        }
        int head=left+(int)((long)(playhead-start)*span/length);
        if (head>=left && head<=left+span) {
            d.fill(head,y,1,height,TYPE);
            d.fill(head-2,y-1,5,2,TYPE);
        }
        d.scroll=delta->{ if (d.drag==null) go(cursor+step*delta); };
    }

    private boolean occupied(Cue cue,int at) {
        var existing=program.latest(cue.lane(),at);
        return at!=cue.at() && existing!=null && existing.at()==at;
    }

    private void picker(int x,int y,int w,int h) {
        d.label(LANES[lane.ordinal()]+"   /   "+time(cursor),x,y+5,w-54,ink());
        d.btn(x+w-50,y,50,18,"返回",0,this::back);
        int top=y+23;
        switch(lane) {
            case SONG -> songs(x,top,w,h-23);
            case LIGHT -> {
                d.label("仅切换灯具。灯光页存入的场景可在此调用。",x,top+3,w,DIM);
                for (int i=0;i<4;i++) {
                    int index=i;
                    boolean present=(d.rig().looks() & 1<<i)!=0;
                    d.btn(x+i*w/4,top+21,w/4-3,21,present ? "场景 "+(i+1) : "未保存",
                            present?GOLD:0,present?()->put(""+index):null);
                }
            }
            case FILM -> {
                d.label("在放映页选择本地视频，勾选「跟随演出」。",x,top+2,w,DIM);
                d.label("定格后可继续。熄屏后再次播放会回到片头。",x,top+16,w,DIM);
                int width=w/3;
                d.btn(x,top+33,width-3,21,"播放 / 继续",LILAC,()->put("play"));
                d.btn(x+width,top+33,width-3,21,"定格",0,()->put("hold"));
                d.btn(x+width*2,top+33,width-3,21,"熄屏",0,()->put("out"));
            }
            case MIX -> {
                d.label("记录当前四路推子。可先到话筒页调好各通道。",x,top+3,w,DIM);
                d.label("只调音量，不会开启任何人的麦克风。",x,top+18,w,DIM);
                d.btn(x,top+37,w,20,"记录调音台推子",ink(),()->put(""));
            }
        }
    }

    private void songs(int x,int y,int w,int h) {
        var all=d.showSongs();
        var search=filter.getText().strip().toLowerCase(Locale.ROOT);
        if (all!=cached || !search.equals(query)) {
            cached=all;query=search;first=0;
            matches=search.isEmpty()?all:all.stream().filter(s->
                    (s.name()+" "+s.artist()).toLowerCase(Locale.ROOT).contains(search)).toList();
        }
        d.field(filter,x,y,w-75,18,"搜索世界曲库",false);
        d.btn(x+w-72,y,72,18,"停止伴奏",0,()->put(""));
        if (matches.isEmpty()) { d.label("暂无匹配曲目",x,y+29,w,DIM);return; }
        int rows=Math.max(1,(h-22)/20);
        first=Math.clamp(first,0,Math.max(0,matches.size()-rows));
        d.scroll=delta->first=Math.clamp(first+delta*2,0,Math.max(0,matches.size()-rows));
        d.track(x+w-3,y+22,rows*20,matches.size(),rows,first,n->first=n);
        for (int i=first;i<Math.min(matches.size(),first+rows);i++) {
            var song=matches.get(i);
            int sy=y+22+(i-first)*20;
            if (d.over(x,sy,w-6,20)) d.box(x,sy,w-6,19,PANEL);
            d.label(song.name(),x+4,sy+5,w*3/5-6,TYPE);
            d.label(song.artist(),x+w*3/5,sy+5,w*2/5-38,DIM);
            d.label("选用",x+w-32,sy+5,26,MINT);
            d.hit(x,sy,w-6,19,()->put(song.id()));
        }
    }

    private void length(int x,int y,int w,int h) {
        int n=program.cues().size();
        int min=n==0?1000:Math.max(1000,program.cues().getLast().at()+100);
        d.label("演出时长   "+time(length),x,y+5,w-58,GOLD);
        d.btn(x+w-50,y,50,18,"返回",0,this::back);
        int[] deltas={-60,-10,-1,1,10,60};
        for (int i=0;i<deltas.length;i++) {
            int s=deltas[i];
            d.btn(x+i*w/6,y+24,w/6-2,18,(s>0?"+":"")+s+" 秒",0,
                    ()->length=Math.clamp(length+s*1000,min,ShowTimeline.MAX_MS));
        }
        d.btn(x,y+49,w/2-2,19,"到光标后 1 秒",0,()->length=Math.clamp(cursor+1000,min,ShowTimeline.MAX_MS));
        d.btn(x+w/2,y+49,w/2-1,19,"应用时长",MINT,()->{edit(revision,"length|"+length);back();});
        if (h>88) d.label("最短 "+time(min)+"  ·  最长 6 小时",x,y+76,w,DIM);
    }
}
