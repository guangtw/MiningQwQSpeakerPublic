package com.example.screen;

import com.example.block.LightCue;
import com.example.block.LightCue.Edit;
import com.example.network.LampEditPacket;
import com.example.network.LightOrder;
import com.example.network.StageRigPacket.Lamp;
import net.minecraft.util.math.BlockPos;

import java.util.*;

import static com.example.screen.ConsoleSurface.*;

/** North-up plot, elevation-aware patch list, and a shared selection for all inspector tabs. */
final class LampDesk {
    private static final int[] COLORS={0xffefd1,0xffa14d,0xff454e,0xff78c7,0xb78aff,0x5489ff,0x5ce7ff,0x65fabe};
    private static final String[] GROUP={"散灯","A","B","C","D"};
    private final MusicConsoleScreen d;
    private final LinkedHashSet<BlockPos> picks=new LinkedHashSet<>();
    private List<Lamp> lamps=List.of(), ordered=List.of();
    private final Map<BlockPos,Integer> numbers=new HashMap<>();
    private int slot=-1;
    private static final String[] MOTIONS={"定光","呼吸","扫动","波浪","追逐"};
    private int page, group, scroll, brightness=-1, startX, startY;
    private boolean list, selecting;
    private record Point(int x,int y,Lamp lamp) {}
    private final List<Point> points=new ArrayList<>();

    LampDesk(MusicConsoleScreen desk) { d=desk; }

    boolean pro;
    private final Set<BlockPos> taps=new LinkedHashSet<>();
    private List<Point> layers=List.of();
    private int layerOffset;
    private long white;
    private static final String[] LOOKS={"暖场柔光","抒情呼吸","副歌追逐","赛博波浪","封面联动"};
    private static final int[] SWATCH={0xffdaa1,0x55cbff,0xff6554,0xd361ff,0x65fabe};

    boolean scenes;
    private int spot, height, beatCount;
    private long lastBeat;
    private final long[] intervals=new long[3];

    void switchDeck() { cancel(); scenes=!scenes; }

    private void tap() {
        long t=System.nanoTime()/1_000_000, dt=t-lastBeat;
        lastBeat=t;
        if(dt<240 || dt>1550) beatCount=0;
        if(beatCount>0) intervals[beatCount-1]=dt;
        if(++beatCount==4) {
            var sorted=intervals.clone();
            Arrays.sort(sorted);
            int bpm=Math.clamp(Math.round(60000f/sorted[1]),40,240);
            global(Edit.TEMPO,bpm);
            d.showStatus(bpm+" BPM  ·  每四拍一轮，调整动作周期可解除");
            beatCount=0;
        }
    }

    private void scene(Edit action,int slot) {
        if(action==Edit.STORE && d.rig().truncated()) {d.showStatus("超过 512 灯，无法完整记录场景");return;}
        new LampEditPacket(d.pos(),Set.of(),action,slot).send();
    }

    private void deck(int x,int y,int width,int h) {
        int step=Math.min(46,h/5),cw=Math.clamp(width/6,43,76);
        d.label("记录灯光、巨幕和总音量  ·  调用时灯光与音量渐变 1 秒",x,y+3,width,DIM);
        for(int i=0;i<4;i++) {
            int slot=i,top=y+(i+1)*step,cy=top+(step-18)/2,rx=x+width-cw-5;
            boolean saved=(d.rig().looks()&(1<<i))!=0;
            d.box(x,top,width,step-2,PANEL);
            d.fill(x,top,3,step-2,saved ? 0xff000000|SWATCH[i] : LINE);
            d.label("0"+(i+1)+"   "+(saved ? "已记录" : "空场景"),x+10,cy+5,width-3*cw-20,saved ? TYPE : DIM);
            if(saved) {
                d.btn(rx-2*cw,cy,cw-3,18,"调用",MINT,()->scene(Edit.RECALL,slot));
                d.danger(rx-cw,cy,cw-3,"覆盖","store"+slot,()->scene(Edit.STORE,slot));
                d.danger(rx,cy,cw, "清空","delete"+slot,()->scene(Edit.DELETE,slot));
            } else d.btn(rx,cy,cw,18,"记录",GOLD,()->scene(Edit.STORE,slot));
        }
    }

    private void follow(int x,int y,int w,int step,int bh,LightCue cue) {
        d.segments(x,y,w,bh,new String[]{"全频","低频","中频","高频"},cue.follows()?cue.band():-1,MINT,i->send(Edit.BAND,i));
        y+=step;
        int special=!cue.follows() ? 2 : cue.band()==4 ? 0 : cue.band()==LightCue.VOCAL ? 1 : -1;
        d.segments(x,y,w,bh,new String[]{"踩拍","人声","关闭"},special,MINT,
                i->{ if (i==2) send(Edit.MUSIC,0); else send(Edit.BAND,i+4); });
        y+=step;
        d.segments(x,y,w,bh,new String[]{"灯色","封面主色","对比色"},cue.palette(),LILAC,i->send(Edit.PALETTE,i));
        y+=step;
        int mode=spot!=0 ? spot : cue.aim()>>>24;
        d.segments(x,y,w,bh,new String[]{"手动","定点","追人","追麦"},mode,GOLD,i->{
            spot=i;list=false;layers=List.of();
            if(i==3) { spot=0;send(Edit.AIM,LightCue.PERFORMER); }
            else if(i==0) send(Edit.AIM,0);
            else d.showStatus(i==1 ? "点击左图指定照射点" : "点击左图，跟随距该点最近的玩家（16 格内）");
        });
        y+=step;
        if (mode==3) {
            d.center("跟随本台发言者",x,y+(bh-8)/2,w,GOLD);
            return;
        }
        int offset=spot==0 && cue.aim()!=0 ? LightCue.dy(cue.aim()) : height;
        d.btn(x,y,23,bh,"−",0,()->adjust(cue,offset-1));
        d.btn(x+w-23,y,23,bh,"+",0,()->adjust(cue,offset+1));
        d.center((spot==0 ? "目标高度 " : "点图定位 ")+"Y "+(d.pos().getY()+offset),x+24,y+(bh-8)/2,w-48,spot==0 ? DIM : GOLD);
    }

    private void adjust(LightCue cue,int value) {
        height=Math.clamp(value,-48,48);
        int a=cue.aim();
        if(spot==0 && a!=0) send(Edit.AIM,LightCue.focus(LightCue.dx(a),height,LightCue.dz(a),LightCue.tracking(a)));
    }

    void cancel() {
        spot=0;
        brightness=-1; selecting=false; layers=List.of();
        if (white!=0) { white=0; global(Edit.WHITE,0); }
    }

    void switchMode() { cancel(); scenes=false; pro=!pro; }

    void focus(BlockPos pos) {
        scenes=false;pro=true;page=0;list=false;picks.clear();picks.add(pos);
    }

    private void global(Edit edit,int value) {
        var all=new LinkedHashSet<BlockPos>();
        for(var lamp:lamps) all.add(lamp.pos());
        if (!all.isEmpty()) new LampEditPacket(d.pos(),all,edit,value).send();
    }

    private void quick(int x,int y,int w,int h) {
        int gap=3, col=w/5, bh=Math.clamp(h/6,16,23);
        int card=Math.clamp(h/3,24,65);
        for (int i=0;i<5;i++) {
            int k=i,sx=x+col*i,c=SWATCH[i],cw=col-gap;
            d.box(sx,y,cw,card,d.over(sx,y,cw,card) ? JADE : PANEL);
            d.fill(sx+4,y+3,cw-8,2,0xff000000|c);
            if(card>34) for(int j=0;j<7;j++) {
                double phase=d.stageTime()*3-j*.7;
                int rise=(int)((card-26)*(.55+.4*Math.sin(phase)));
                d.fill(sx+cw/2+(j-3)*6-2,y+card-18-rise,4,rise,0xc0000000|c);
            }
            d.center(LOOKS[i],sx,y+card-14,cw,TYPE);
            d.hit(sx,y,cw,card,()->{
                int rgb=k==4 ? d.coverColor() : 0;
                if (rgb<0) rgb=SWATCH[4];
                global(Edit.PRESET,k<<24|rgb);
                d.showStatus(LOOKS[k]+"  ·  自动分组与排序");
            });
        }
        y+=card+5;
        boolean music=lamps.stream().allMatch(l->l.cue().follows());
        d.btn(x,y,col-gap,bh,"全开",0,()->global(Edit.ON,1));
        boolean dark=lamps.stream().anyMatch(l->l.cue().dark());
        d.btn(x+col,y,col-gap,bh,dark ? "恢复" : "黑场",dark ? GOLD : 0,()->global(Edit.DARK,dark ? 0 : 1));
        d.btn(x+2*col,y,col-gap,bh,"按住白光",white!=0 ? GOLD : 0,()->{
            white=System.currentTimeMillis();global(Edit.WHITE,1);d.release=this::cancel;
        });
        if (white!=0 && System.currentTimeMillis()-white>300) {
            white=System.currentTimeMillis();global(Edit.WHITE,1);
        }
        d.btn(x+3*col,y,col-gap,bh,music ? "随动开" : "音乐随动",music ? MINT : 0,()->global(Edit.MUSIC,music ? 0 : 1));
        if(System.nanoTime()/1_000_000-lastBeat>1550) beatCount=0;
        int bpm=lamps.getFirst().cue().bpm();
        d.btn(x+4*col,y,col-gap,bh,beatCount>0 ? "打拍 "+beatCount+"/4" : bpm==0 ? "打拍 ×4" : bpm+" BPM",beatCount>0 ? GOLD : 0,this::tap);
        y+=bh+5;
        dimmer(x,y,w,bh,lamps,true);
        int left=h-card-2*bh-12;
        if(left>=34) preview(x,y+bh+2,w);
        if(left>=51) d.label("预设会重编全场。连续打四拍定速，封面联动会随换曲更新。",x,y+bh+39,w,DIM);
    }

    private void dimmer(int x,int y,int w,int h,List<Lamp> set,boolean all) {
        int level=brightness<0 ? set.getFirst().cue().level() : brightness;
        boolean mixed=brightness<0 && set.stream().anyMatch(l->l.cue().level()!=level);
        int sx=x+65,span=w-73,cy=y+h/2;
        d.label((all ? "总亮度 " : "亮度 ")+(mixed ? "混合" : level+"%"),x,cy-4,63,DIM);
        d.fill(sx,cy-1,span,3,LINE);
        d.fill(sx,cy-1,span*level/100,3,GOLD);
        d.dot(sx+span*level/100,cy,3,GOLD);
        d.hit(sx-4,y,span+9,h,()->{
            d.drag=()->brightness=Math.clamp((d.mx-sx)*100/span,0,100);
            d.drag.run();
            d.release=()->{
                d.drag.run();
                if(all) global(Edit.LEVEL,brightness); else send(Edit.LEVEL,brightness);
                brightness=-1;
            };
        });
    }

    private void send(Edit action,int value) {
        if (picks.isEmpty()) {d.showStatus("先在图上点选或拖框选灯");return;}
        new LampEditPacket(d.pos(),picks,action,value).send();
    }

    private void select(List<Lamp> subset) {
        picks.clear();
        subset.forEach(l->picks.add(l.pos()));
        scroll=0;
    }

    private void toggle(Lamp l) {
        if (!picks.add(l.pos())) picks.remove(l.pos());
        if (picks.contains(l.pos())) taps.add(l.pos()); else taps.remove(l.pos());
        group=l.cue().group();
    }

    void draw(int x,int y,int end,int bottom,boolean compact) {
        var next=d.rig().lamps();
        if (next!=lamps) {
            lamps=next;
            ordered=lamps.stream().sorted(Comparator.comparingInt(l->l.cue().rank())).toList();
            numbers.clear();
            for (int i=0;i<ordered.size();i++) numbers.put(ordered.get(i).pos(),i+1);
            picks.retainAll(lamps.stream().map(Lamp::pos).toList());
        }
        int width=end-x, h=bottom-y;
        if (scenes) { deck(x,y,width,h); return; }
        if (lamps.isEmpty()) {
            d.box(x,y,width,h,INK);
            d.center("48 格内还没有归属这台控制台的舞台灯",x,y+h/2-11,width,TYPE);
            d.center("把灯挂到桁架、墙面或放在地上，再选演出预设",x,y+h/2+6,width,DIM);
            return;
        }
        if(!pro) {quick(x,y,width,h);return;}
        int pw=Math.min(258,Math.max(150,width*42/100)), px=end-pw, mw=px-x-6;
        int step=Math.clamp(h/6,14,27);
        int bh=Math.min(step-2,21);
        d.segments(px,y,pw,bh,new String[]{"灯色","动作","编序","随动"},page,GOLD,i->{
            spot=0;page=i;scroll=0;layers=List.of();
            if(i==2 && (group==0 || LightOrder.members(lamps,group).isEmpty()))
                group=LightOrder.groups(lamps).stream().filter(g->!LightOrder.members(lamps,g).isEmpty()).findFirst().orElse(0);
        });
        d.btn(x,y,34,bh,list ? "灯位" : "列表",0,()->{spot=0;list=!list;scroll=0;});
        d.btn(x+37,y,30,bh,"全选",0,()->select(lamps));
        d.btn(x+70,y,30,bh,"清空",0,()->{picks.clear();taps.clear();});
        d.label(picks.size()+"/"+lamps.size(),x+104,y+(bh-8)/2,mw-103,MINT);
        int plotY=y+step;
        int band=bottom-step;
        var selected=lamps.stream().filter(l->picks.contains(l.pos())).toList();
        var first=selected.isEmpty() ? LightCue.DEFAULT : selected.getFirst().cue();
        int same=selected.isEmpty() || selected.stream().anyMatch(l->l.cue().group()!=first.group()) ? -1 : first.group();
        d.label("按组选",x,band+(bh-8)/2,36,DIM);
        d.segments(x+36,band,mw-36,bh,GROUP,page==2 ? group : same,LILAC,i->{group=i;select(LightOrder.members(lamps,i));layers=List.of();});
        if (h>=6*step+34) preview(px,bottom-35,pw);
        if (page==2) {
            List<Lamp> members=LightOrder.members(lamps,group);
            if(list) lampList(x,plotY,mw,band-plotY-2,members,true); else plot(x,plotY,mw,band-plotY-2);
            orderPanel(px,plotY,pw,step,bh,members);
            return;
        }
        if (list) lampList(x,plotY,mw,band-plotY-2,lamps,false);
        else plot(x,plotY,mw,band-plotY-2);
        if(selected.isEmpty()) {
            d.box(px,plotY,pw,4*step,INK);
            d.center("请先在左侧点选或框选灯具",px,plotY+step*2-4,pw,DIM);
            return;
        }
        if(page==3) { follow(px,plotY,pw,step,bh,first); return; }
        int sy=plotY;
        if (page==0) {
            int unit=pw/3;
            boolean on=!selected.isEmpty() && selected.stream().allMatch(Lamp::lit);
            boolean off=!selected.isEmpty() && selected.stream().noneMatch(Lamp::lit);
            d.btn(px,sy,unit-2,bh,"开灯",on ? GOLD : 0,()->send(Edit.ON,1));
            d.btn(px+unit,sy,unit-2,bh,"关灯",off ? GOLD : 0,()->send(Edit.OFF,0));
            d.btn(px+unit*2,sy,unit-2,bh,"转向",0,()->send(Edit.ROTATE,0));
            sy+=step;
            for(int i=0;i<COLORS.length;i++) {
                int c=COLORS[i], sx=px+i*pw/8, w=pw/8-3;
                boolean active=!selected.isEmpty() && selected.stream().allMatch(l->l.cue().rgb()==c);
                if (active || d.over(sx,sy,w,bh)) d.box(sx,sy,w,bh,TYPE);
                d.box(sx+2,sy+2,w-4,bh-4,0xff000000|c);
                d.hit(sx,sy,w,bh,()->send(Edit.COLOR,c));
            }
            sy+=step;
            dimmer(px,sy,pw,bh,selected,false);
            sy+=step;
            d.label("编入组",px,sy+(bh-8)/2,36,DIM);
            d.segments(px+36,sy,pw-36,bh,new String[]{"移出","A","B","C","D"},same,LILAC,i->{send(Edit.GROUP,i);group=i;});
            sy+=step;
            int pitch=selected.getFirst().pitch();
            d.label("俯仰",px,sy+(bh-8)/2,27,DIM);
            var angles=List.of(15,23,40,60);
            d.segments(px+27,sy,pw-27,bh,new String[]{"15°","23°","40°","60°"},
                    selected.stream().allMatch(l->l.pitch()==pitch) ? angles.indexOf(pitch) : -1,
                    MINT,i->send(Edit.TILT,angles.get(i)));
        } else {
            boolean sequence=selected.stream().allMatch(l->l.cue().sequence()!=0);
            boolean single=selected.stream().allMatch(l->l.cue().sequence()==0);
            boolean mixed=selected.stream().anyMatch(l->l.cue().sequence()!=first.sequence());
            boolean period=selected.stream().allMatch(l->l.cue().bpm()==0 && l.cue().seconds()==first.seconds());
            boolean tapped=first.bpm()!=0 && selected.stream().allMatch(l->l.cue().bpm()==first.bpm());
            d.segments(px,sy,pw,bh,new String[]{"单一动效",mixed ? "四段 · 混合" : "四段循环"},
                    sequence ? 1 : single ? 0 : -1,MINT,i->{
                slot=0;
                if (i==1) send(Edit.LOOP,1); else if(!single) send(Edit.MOTION,first.motion());
            });
            sy+=step;
            if(sequence) {
                if(slot<0) slot=0;
                String[] labels=new String[4];
                for(int i=0;i<4;i++) {
                    int index=i;
                    boolean sameStep=selected.stream().allMatch(l->l.cue().step(index)==first.step(index));
                    labels[i]=(i+1)+" "+(sameStep ? MOTIONS[first.step(i)] : "混合");
                }
                d.segments(px,sy,pw,bh,labels,slot,LILAC,i->slot=i);
                sy+=step;
                d.segments(px,sy,pw,bh,MOTIONS,mixed ? -1 : first.step(slot),GOLD,i->send(Edit.STEP,slot*5+i));
            } else if (single) {
                int active=selected.stream().allMatch(l->l.cue().motion()==first.motion()) ? first.motion() : -1;
                d.segments(px,sy,pw,bh,new String[]{"定光","呼吸","扫动"},active,GOLD,i->send(Edit.MOTION,i));
                sy+=step;
                d.segments(px,sy,pw,bh,new String[]{"波浪","追逐"},active-3,GOLD,i->send(Edit.MOTION,i+3));
            } else {
                d.center("混合模式，先选择动效类型",px,sy+step/2,pw,DIM);
                sy+=step;
            }
            sy+=step;
            d.label(tapped ? ""+first.bpm() : period ? "周期" : "混合",px,sy+(bh-8)/2,27,DIM);
            var times=List.of(2,4,6,12);
            d.segments(px+27,sy,pw-27,bh,new String[]{"2s","4s","6s","12s"},period ? times.indexOf(first.seconds()) : -1,LILAC,
                    i->send(Edit.PERIOD,times.get(i)));
            sy+=step;
            boolean enabled=selected.stream().allMatch(l->l.cue().follows());
            d.btn(px,sy,pw-2,bh,enabled ? "音乐随动  开" : "音乐随动",enabled ? MINT : 0,
                    ()->send(Edit.MUSIC,enabled ? 0 : 1));
        }
    }

    private void preview(int x,int y,int w) {
        d.box(x,y,w-2,32,INK);
        int n=Math.min(ordered.size(),(w-20)/4);
        for (int i=0;i<n;i++) {
            Lamp l=ordered.get(i*ordered.size()/n);
            int gain=l.lit() ? (int)(d.lightFrame(l.cue()).gain()*16) : 0;
            int sx=x+7+i*(w-14)/n;
            int width=Math.max(1,(w-14)/n-2);
            d.fill(sx,y+7,width,18,PANEL);
            d.fill(sx,y+23-gain,width,gain,0xff000000|d.lightFrame(l.cue()).rgb());
            if (picks.contains(l.pos())) d.fill(sx,y+26,width,1,MINT);
            if (d.over(sx,y,width,32)) d.hint=describe(l);
            d.hit(sx,y,width,32,()->toggle(l));
        }
    }

    private void plot(int x,int y,int w,int h) {
        d.box(x,y,w,h,INK);
        int cx=x+w/2,cy=y+h/2;
        for(int i=10;i<w-4;i+=12) for (int j=9;j<h-4;j+=12) d.fill(x+i,y+j,1,1,LINE);
        d.label("N",x+6,y+5,10,MUTE);
        int minX=Integer.MAX_VALUE,maxX=Integer.MIN_VALUE,minZ=minX,maxZ=maxX;
        var anchors=new ArrayList<>(d.rig().boxes());
        anchors.addAll(d.rig().displays());
        anchors.add(d.pos());
        if (d.viewer().getSquaredDistance(d.pos())<=64*64) anchors.add(d.viewer());
        for(var lamp:lamps) anchors.add(lamp.pos());
        for (var p:anchors) {
            minX=Math.min(minX,p.getX());maxX=Math.max(maxX,p.getX());
            minZ=Math.min(minZ,p.getZ());maxZ=Math.max(maxZ,p.getZ());
        }
        double scale=Math.min((w-30.0)/Math.max(1,maxX-minX),(h-38.0)/Math.max(1,maxZ-minZ));
        double ox=(minX+maxX)*.5,oz=(minZ+maxZ)*.5;
        java.util.function.ToIntFunction<BlockPos> sx=p->cx+(int)((p.getX()-ox)*scale);
        java.util.function.ToIntFunction<BlockPos> sy=p->cy+(int)((p.getZ()-oz)*scale);
        for(var p:d.rig().boxes()) d.dot(sx.applyAsInt(p),sy.applyAsInt(p),2,0x9989adff);
        for(var p:d.rig().displays()) d.fill(sx.applyAsInt(p)-7,sy.applyAsInt(p)-1,14,3,0xa7d9b6ff);
        d.fill(sx.applyAsInt(d.pos())-3,sy.applyAsInt(d.pos())-3,7,7,0xc8ffcc73);
        int vx=Math.clamp(sx.applyAsInt(d.viewer()),x+10,x+w-10), vy=Math.clamp(sy.applyAsInt(d.viewer()),y+10,y+h-10);
        double yaw=Math.toRadians(d.yaw());
        for(int k=0;k<=7;k++) d.dot(vx-(int)(k*Math.sin(yaw)),vy+(int)(k*Math.cos(yaw)),(8-k)/3,0xbb79f5cf);
        if(page==2) for(int i=1;i<ordered.size();i++) {
            var a=ordered.get(i-1).pos();var b=ordered.get(i).pos();
            int ax=sx.applyAsInt(a),ay=sy.applyAsInt(a),dx=sx.applyAsInt(b)-ax,dy=sy.applyAsInt(b)-ay;
            int steps=Math.max(Math.abs(dx),Math.abs(dy));
            for(int j=0;j<steps;j+=2) d.fill(ax+j*dx/steps,ay+j*dy/steps,2,1,0x92ffca76);
        }
        points.clear();
        Map<Long,Integer> stacks=new HashMap<>();
        for(var l:lamps) stacks.merge(l.pos().withY(0).asLong(),1,Integer::sum);
        for (var l:lamps) {
            int px=cx+(int)((l.pos().getX()-(minX+maxX)*.5)*scale);
            int py=cy+(int)((l.pos().getZ()-(minZ+maxZ)*.5)*scale);
            points.add(new Point(px,py,l));
            boolean marked=picks.contains(l.pos());
            int color=0xff000000|d.lightFrame(l.cue()).rgb();
            int dx=l.facing().getOffsetX(), dz=l.facing().getOffsetZ();
            var frame=d.lightFrame(l.cue());
            double angle=Math.toRadians(frame.pan());
            int a=l.cue().aim();
            if(a!=0) angle=Math.atan2(d.pos().getX()+LightCue.dx(a)-l.pos().getX(),
                    d.pos().getZ()+LightCue.dz(a)-l.pos().getZ())-Math.atan2(dx,dz);
            if (l.lit()) for (int t=4;t<13;t++) {
                int tx=px+(int)((dx*Math.cos(angle)+dz*Math.sin(angle))*t);
                int ty=py+(int)((dz*Math.cos(angle)-dx*Math.sin(angle))*t);
                d.dot(tx,ty,t/4,(color&0xffffff)|((int)((14-t)*11*frame.gain())<<24));
            }
            if (marked) d.dot(px,py,7,MINT);
            d.dot(px,py,6,INK);
            d.dot(px,py,4,l.lit() ? (color&0xffffff) | (int)(255*frame.gain())<<24 : MUTE);
            int stack=stacks.get(l.pos().withY(0).asLong());
            if(stack>1) d.label("×"+stack,px+4,py-10,22,TYPE);
            if ((scale>=20 && l.cue().group()>0) || page==2) {
                String tag=GROUP[l.cue().group()];
                if (scale>=23 || page==2) tag+=" "+numbers.get(l.pos());
                d.center(tag,px-12,py+9,24,LILAC);
            }
            if (!l.lit()) d.dot(px,py,3,INK);
            d.fill(px+dx*5-1,py+dz*5-1,2,2,TYPE);
            if (d.over(px-7,py-7,15,15)) d.hint=describe(l);
        }
        if(spot!=0 && !picks.isEmpty()) {
            if(d.over(x,y,w,h)) {
                d.fill(d.mx-5,d.my,11,1,GOLD);
                d.fill(d.mx,d.my-5,1,11,GOLD);
            }
            d.hit(x,y,w,h,()->{
                int tx=Math.clamp(Math.round(ox+(d.mx-cx)/scale)-d.pos().getX(),-48,48);
                int tz=Math.clamp(Math.round(oz+(d.my-cy)/scale)-d.pos().getZ(),-48,48);
                send(Edit.AIM,LightCue.focus(tx,height,tz,spot==2));
                spot=0;
            });
            return;
        }
        d.hit(x,y,w,h,()->{
            if(!layers.isEmpty()) {layers=List.of();return;}
            selecting=true;
            startX=d.mx;startY=d.my;
            d.release=()->{
                selecting=false;
                if (Math.abs(startX-d.mx)+Math.abs(startY-d.my)<5) {
                    var near=points.stream().filter(p->Math.hypot(p.x-d.mx,p.y-d.my)<=8).toList();
                    if (near.size()>1) {
                        layers=near.stream().sorted(Comparator.comparingInt((Point p)->p.lamp.pos().getY()).reversed()).toList();
                        layerOffset=0;
                    }
                    else if (near.size()==1) toggle(near.getFirst().lamp);
                    else if(!d.additive) {picks.clear();taps.clear();}
                } else {
                    if (!d.additive) picks.clear();
                    for (var p:points) if (inside(p)) picks.add(p.lamp.pos());
                }
            };
        });
        if (!layers.isEmpty()) {
            int rows=Math.min(layers.size(),Math.max(1,(h-4)/17));
            int left=Math.clamp(startX-31,x,x+w-64), top=Math.clamp(startY-9,y,y+h-rows*17-4);
            d.box(left,top,64,rows*17+4,PANEL);
            d.scroll=delta->layerOffset=Math.clamp(layerOffset+delta,0,layers.size()-rows);
            for (int i=0;i<rows;i++) {
                var l=layers.get(i+layerOffset).lamp;
                d.btn(left+2,top+2+i*17,60,16,"Y="+l.pos().getY(),picks.contains(l.pos()) ? MINT : 0,
                        ()->{toggle(l);layers=List.of();});
            }
        }
        if (selecting && d.release!=null) {
            int ex=Math.clamp(d.mx,x,x+w),ey=Math.clamp(d.my,y,y+h);
            int a=Math.min(ex,startX),b=Math.min(ey,startY),sw=Math.abs(ex-startX),sh=Math.abs(ey-startY);
            d.fill(a,b,sw,sh,0x4279f5cf);
            d.fill(a,b,sw,1,MINT);d.fill(a,b+sh,sw,1,MINT);
            d.fill(a,b,1,sh,MINT);d.fill(a+sw,b,1,sh,MINT);
        }
    }

    private boolean inside(Point p) {
        return p.x>=Math.min(startX,d.mx) && p.x<=Math.max(startX,d.mx)
                && p.y>=Math.min(startY,d.my) && p.y<=Math.max(startY,d.my);
    }

    private String describe(Lamp l) {
        var p=l.pos();
        return GROUP[l.cue().group()]+" #"+numbers.get(p)+"  "+p.getX()+" / "+p.getY()+" / "+p.getZ()+"  "+l.cue().level()+"%";
    }

    private void lampList(int x,int y,int w,int h,List<Lamp> items,boolean order) {
        int count=h/19, max=Math.max(0,items.size()-count);
        scroll=Math.clamp(scroll,0,max);
        d.scroll=n->scroll=Math.clamp(scroll+n,0,max);
        d.track(x+w-3,y,h,items.size(),count,scroll,n->scroll=n);
        if (items.isEmpty()) d.center("组内暂无灯具",x,y+h/2-4,w,DIM);
        for(int i=scroll;i<Math.min(items.size(),scroll+count);i++,y+=19) {
            var l=items.get(i);
            int index=i;
            d.box(x,y,w-6,18,picks.contains(l.pos()) ? JADE : PANEL);
            d.dot(x+8,y+9,3,l.lit() ? 0xff000000|l.cue().rgb() : MUTE);
            String text=order && w<230 ? (i+1)+"  "+l.pos().getX()+","+l.pos().getY()+","+l.pos().getZ()
                    : (order ? (i+1)+"   " : "")+describe(l);
            d.label(text,x+16,y+5,w-(order ? 69 : 25),TYPE);
            d.hit(x,y,w-6,18,()->toggle(l));
            if (d.over(x,y,w-6,18)) d.hint=describe(l);
            if (order) {
                d.btn(x+w-48,y,19,18,"↑",0,i>0 ? ()->move(items,index,-1) : null);
                d.btn(x+w-27,y,19,18,"↓",0,i<items.size()-1 ? ()->move(items,index,1) : null);
            }
        }
    }

    private void move(List<Lamp> lamps,int index,int delta) {
        var copy=new ArrayList<>(lamps);
        Collections.swap(copy,index,index+delta);
        order(copy,3);
    }

    private void order(List<Lamp> members,int method) {
        if (members.isEmpty()) return;
        var positions=new LinkedHashSet<BlockPos>();
        if (method==5) for (var p:taps) if (members.stream().anyMatch(l->l.pos().equals(p))) positions.add(p);
        for (var l:members) positions.add(l.pos());
        new LampEditPacket(d.pos(),positions,Edit.ORDER,method==5 ? 3 : method).send();
    }

    private void orderPanel(int x,int y,int w,int step,int bh,List<Lamp> members) {
        var groups=LightOrder.groups(lamps);
        int active=members.isEmpty() ? -1 : members.getFirst().cue().ordering();
        String banner=groups.stream().map(i->GROUP[i]).collect(java.util.stream.Collectors.joining(" > "));
        d.label(banner,x,y+(bh-8)/2,w-51,GOLD);
        d.btn(x+w-49,y,47,bh,"自动",0,()->groupOrder(LightOrder.automaticGroups(lamps)));
        if (d.over(x+w-49,y,47,bh)) d.hint="按各组中心沿舞台长边排序";
        y+=step;
        int i=groups.indexOf(group);
        d.btn(x,y,w/2-2,bh,"组提前",0,i>0 ? ()->{Collections.swap(groups,i,i-1);groupOrder(groups);} : null);
        d.btn(x+w/2,y,w/2-2,bh,"组延后",0,i>=0 && i<3 ? ()->{Collections.swap(groups,i,i+1);groupOrder(groups);} : null);
        y+=step;
        d.segments(x,y,w,bh,new String[]{"智能","横排","纵排","中心"},active==4 ? 0 : active==3 || active<0 ? -1 : active+1,LILAC,n->order(members,n==0 ? 4 : n-1));
        if (d.over(x,y,w/4,bh)) d.hint="从西北侧开始，每次接最近的下一盏";
        y+=step;
        d.btn(x,y,w-2,bh,"按点选顺序排列",active==3 ? MINT : 0,members.stream().anyMatch(l->taps.contains(l.pos())) ? ()->order(members,5) : null);
        if (step>=20) d.label("切到列表可逐盏微调顺序",x,y+step,w,DIM);
    }

    private void groupOrder(List<Integer> groups) {
        int packed=LightOrder.encode(groups);
        var all=new HashSet<BlockPos>();
        for (var l:lamps) all.add(l.pos());
        new LampEditPacket(d.pos(),all,Edit.GROUP_ORDER,packed).send();
    }
}
