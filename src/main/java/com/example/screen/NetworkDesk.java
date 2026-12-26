package com.example.screen;

import com.example.stagelink.StageClient;
import com.example.stagelink.StageNetwork;
import static com.example.screen.ConsoleSurface.*;

/** Compact enough for the minimum GUI scale. The selected provider is per connection. */
final class NetworkDesk {
    private int selected;
    private final ServiceDesk services=new ServiceDesk();
    private boolean operatorPage;

    void setup(MusicConsoleScreen d) { services.setup(d); }
    private boolean editing, storagePage, confirming, gamePage;

    void reset() { services.clear(); operatorPage=editing=storagePage=confirming=gamePage=false; }

    void draw(MusicConsoleScreen d,int x,int y,int width,int height,Runnable back) {
        var net=StageClient.network();
        int step=Math.clamp(height/7,18,31);
        int h=Math.min(21,step-2);
        var cloud=StageClient.storage();
        if (operatorPage && net!=null && net.operator()) {
            services.draw(d,net,x,y,width,step,h,()->operatorPage=false);
            return;
        } else if (operatorPage) reset();
        if (gamePage && net!=null) { budget(d,net,x,y,width,step,h); return; }
        if (storagePage && cloud!=null) { storage(d,cloud,x,y,width,step,h); return; }
        if (net!=null && net.operator()) {
            int start=Math.max(x,x+width-223);
            d.label("联机与同屏",x,y+(h-8)/2,start-x-3,MINT);
            d.btn(start,y,x+width-151-start,h,"服主服务",0,()->operatorPage=true);
        } else d.label("联机与同屏",x,y+(h-8)/2,width-151,MINT);
        if (cloud!=null) d.btn(x+width-147,y,73,h,cloud.mode()==2?"云端分享中":"云端曲库",cloud.mode()>0?MINT:LILAC,
                ()->{ storagePage=true; confirming=false; });
        d.btn(x+width-70,y,70,h,"返回设置",0,back);
        if (net==null) { d.label("请进入支持 StageLink 的世界",x,y+step+4,width,DIM); return; }
        int row=y+step;
        d.box(x,row,width,h,PANEL);
        d.box(x,row,2,h,net.success()?MINT:net.checking()?LILAC:GOLD);
        d.label(net.result(),x+8,row+(h-8)/2,width-90,net.success()?MINT:TYPE);
        d.btn(x+width-77,row,77,h,net.checking()?"检测中…":"检测 · 2 秒",LILAC,()->{
            if (!net.checking()) net.test();
        });
        row+=step;
        if (!editing) selected=Math.min(net.mode(),2);
        d.segments(x,row,width,h,new String[]{"好友直连","公网辅助","服主中继"},
                selected,MINT,i->{ selected=i; editing=true; });
        row+=step;
        if (selected==0) {
            d.label("保留本机与组网软件的线路，适合局域网或好友小房。",x,row+4,width,TYPE);
            d.btn(x,row+step,width,h,net.mode()==0?"已使用本机设置":"使用本机设置",MINT,()->select(net,0));
        } else if (selected==1) {
            d.label("允许向 Cloudflare 查询本机公网地址，媒体仍可直连。",x,row+4,width,TYPE);
            d.btn(x,row+step,width,h,net.mode()==1?"已开启公网辅助":"本次联机允许公网查询",MINT,()->select(net,1));
        } else {
            d.label(net.provider(),x,row+4,width,net.offersRelay()?TYPE:GOLD);
            if (net.offersRelay()) {
                String[] labels={"直连优先","仅中继"};
                d.segments(x,row+step,width,h,labels,net.mode()-2,LILAC,i->select(net,i+2));
            } else d.label("可先试公网辅助，或和好友使用同一虚拟局域网。",x,row+step+4,width,DIM);
        }
        row+=step*2;
        String detail=switch(net.mode()) {
            case 1 -> "公网辅助 · 新连接会向 Cloudflare 查询地址";
            case 2 -> net.hasRelay() ? "中继已就绪 · 允许向所选服务发送网络地址" : "正在等待服主中继 · 仍可直连";
            case 3 -> net.hasRelay() ? "仅中继 · 新连接不会直连好友" : "仅中继 · 暂时无法建立新连接";
            default -> "本机设置 · 直连双方可能互见 IP";
        };
        d.label(detail,x,row+4,width,DIM);
        row+=step;
        int cap=StageClient.screening().relayCapacity();
        if (row+12<=y+height) d.label(cap==0 ? "放映 · 最多 8 人直连" :
                "放映 · 服主转播上限 "+cap+" 人",x,row+4,width-96,MUTE);
        if (net.voiceBudget()+net.songBudget()>0)
            d.btn(x+width-91,row,91,h,net.route()==0?"弱网兜底":"游戏中转已开",net.route()==0?0:GOLD,()->gamePage=true);
    }

    private void budget(MusicConsoleScreen d,StageNetwork net,int x,int y,int w,int step,int h) {
        d.label("弱网兜底 · 占用游戏服务器流量",x,y+(h-8)/2,w-80,GOLD);
        d.btn(x+w-70,y,70,h,"返回联机",0,()->gamePage=false);
        int row=y+step;
        d.label(net.songBudget()>0 ? "音乐  ·  每首 ≤ "+net.songMax()+" MiB   全服 "+net.songBudget()+" MiB / 小时" :
                "音乐  ·  服主未启用",x,row+4,w,TYPE);
        d.label(net.voiceBudget()>0 ? "人声  ·  全服 "+net.voiceBudget()+" MiB / 小时   每路约 32 kbps" :
                "人声  ·  服主未启用",x,row+step+4,w,TYPE);
        row+=step*2;
        d.label("双方允许时，游戏服务器可读取中转内容。视频始终除外。",x,row+4,w,GOLD);
        row+=step;
        d.segments(x,row,w,h,new String[]{"关闭","断连时使用","仅游戏中转"},net.route(),GOLD,net::setRoute);
        d.label("仅对已启用的音乐和人声生效。额度不足时停止中转。",x,row+step+4,w,DIM);
        d.label("不会自动开麦或同意共听。每次联机需重新选择。",x,row+2*step+4,w,MUTE);
    }

    private void storage(MusicConsoleScreen d,com.example.stagelink.AssetTransfers cloud,int x,int y,int w,int step,int h) {
        d.label("云端曲库",x,y+(h-8)/2,w-80,MINT);
        d.btn(x+w-70,y,70,h,"返回联机",0,()->storagePage=false);
        int row=y+step;
        if (!cloud.enabled()) {
            d.label("服主未开放云端曲库",x,row+4,w,TYPE);
            d.label("仍可在「发现」里允许好友共听，拖入音乐即可。",x,row+step+4,w,DIM);
            d.label("歌名和播放进度会同步，音乐由已有缓存的好友传送。",x,row+step*2+4,w,DIM);
            return;
        }
        d.label("下载  ·  "+cloud.source(),x,row+4,w,TYPE);
        row+=step;
        if (cloud.canUpload()) d.label("上传  ·  "+cloud.target(),x,row+4,w,TYPE);
        else d.label("只读取当前和下一首歌，下载后校验。",x,row+4,w,DIM);
        row+=step;
        String[] labels=cloud.canUpload() ? new String[]{"关闭","允许下载","下载并分享新歌"} : new String[]{"关闭","允许下载"};
        d.segments(x,row,w,h,labels,confirming?2:cloud.mode(),MINT,i->{
            confirming=i==2 && cloud.mode()!=2;
            if (!confirming) cloud.choose(i);
        });
        row+=step;
        if (confirming) {
            d.label("只上传之后导入的文件。请先确认你有权分享。",x,row+4,w,GOLD);
            d.label(cloud.published()?"此曲库使用公开下载地址，链接可被转发。":"已上传的文件不会随退出自动删除。",x,row+step+4,w,TYPE);
            d.btn(x,row+2*step,w-74,h,"本次联机允许上传",GOLD,()->{ cloud.choose(2); confirming=false; });
            d.btn(x+w-70,row+2*step,70,h,"取消",0,()->confirming=false);
            return;
        }
        d.label(cloud.status(),x,row+4,w,DIM);
        d.label("单曲上限 "+cloud.maxMiB()+" MiB  ·  已下载 "+cloud.downloaded()+
                (cloud.canUpload()?"  ·  已分享 "+cloud.uploaded():""),x,row+step+4,w,DIM);
        d.label(StageClient.enabled()?"联机共听已开启":"在「发现」开启联机共听后才会自动下载",x,row+2*step+4,w,MUTE);
    }

    private void select(StageNetwork net,int mode) { editing=false; net.choose(mode); }
}
