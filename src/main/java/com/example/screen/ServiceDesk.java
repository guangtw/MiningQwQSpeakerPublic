package com.example.screen;

import com.example.stagelink.StageClient;
import com.example.stagelink.StageNetwork;
import com.example.stagelink.StageSetup;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

import java.net.URI;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static com.example.screen.ConsoleSurface.*;
import static com.example.stagelink.StageSetup.Slot.*;

/** Native console settings. Secrets have dedicated masked controls and are never populated from disk. */
final class ServiceDesk {
    private static final String[] NAMES={"云端曲库","穿透中继","多人转播"};
    private static final String[] GUIDES={
            "https://developers.cloudflare.com/r2/api/s3/presigned-urls/",
            "https://developers.cloudflare.com/realtime/turn/generate-credentials/",
            "https://mediamtx.org/docs/publish/webrtc-clients"};
    private final TextFieldWidget[] fields=new TextFieldWidget[8];
    private StageSetup.Slot slot=STORAGE;
    private boolean alternate, testing, remove;
    private int page;
    private String status="";
    private CompletableFuture<String> saving;

    void setup(MusicConsoleScreen d) {
        for (int i=0;i<fields.length;i++) {
            fields[i]=d.makeField(i>=6?2048:512);
            if (i>=6) fields[i].setRenderTextProvider((text,start)->Text.literal("*".repeat(text.length())).asOrderedText());
        }
    }

    void clear() {
        for (var f:fields) if (f!=null) f.setText("");
        page=0;
        status="";
        alternate=testing=remove=false;
    }

    private void line(MusicConsoleScreen d,int i,int x,int y,int w,int h,String name,String hint) {
        int label=Math.min(96,w/3);
        d.label(name,x,y+(h-8)/2,label-5,DIM);
        d.field(fields[i],x+label,y,w-label,h,hint,i>=6);
        if (d.over(x,y,label,h)) d.hint=hint;
    }

    private String value(int i) { return fields[i].getText().strip(); }

    private Map<String,String> settings() {
        if (remove) return Map.of();
        return switch(slot) {
            case STORAGE -> Map.of("s3.endpoint",value(0),"s3.bucket",value(1),
                    "s3.region",value(2),"s3.maxObjectMb",value(3),
                    "s3.publicBaseUrl",value(4),"s3.accessKeyId",value(6),"s3.secretAccessKey",value(7));
            case ICE -> alternate ? Map.of("turn.urls",value(0),"turn.secret",value(7))
                    : Map.of("turnTokenId",value(6),"turnApiToken",value(7));
            case RELAY -> alternate ? Map.of("relay.baseUrl",value(0),"relay.capacity",value(1),
                    "relay.bearer",value(7)) : Map.of("relay.baseUrl",value(0),"relay.capacity",value(1),
                    "relay.user",value(2),"relay.password",value(7));
        };
    }

    private void save(MusicConsoleScreen d) {
        d.unfocusText();
        if (!d.isLocalStage() || saving!=null || !StageClient.network().operator()) return;
        saving=StageSetup.update(slot,settings());
        clear();
    }

    private void next(MusicConsoleScreen d,int n) {
        d.unfocusText();
        page=n;
        status="";
    }

    void draw(MusicConsoleScreen d,StageNetwork net,int x,int y,int w,int step,int h,Runnable back) {
        if (saving!=null && saving.isDone()) {
            status=saving.getNow("未能保存");
            saving=null;
        }
        boolean local=d.isLocalStage();
        if (!local && page!=0) clear();
        int title=y+(h-8)/2;
        if (page!=0 && !status.isEmpty()) {
            d.label(status,x,title,w-129,GOLD);
            if (d.over(x,y,w-129,h)) d.hint=status;
        } else d.label((local?"本机服主":"服主检测")+(page==0?"":"   /   "+NAMES[slot.ordinal()]),x,title,w-129,MINT);
        d.btn(x+w-122,y,57,h,"教程 ↗",0,()->openGuide(slot));
        d.btn(x+w-62,y,62,h,page==0?"返回联机":"取消设置",0,()->{
            boolean leave=page==0;
            d.unfocusText();
            clear();
            if (leave) back.run();
        });
        if (page!=0) {
            edit(d,x,y+step,w,step,h);
            return;
        }
        d.segments(x,y+step,w,h,NAMES,slot.ordinal(),MINT,i->{ clear(); slot=StageSetup.Slot.values()[i]; });
        var store=StageClient.storage();
        int cap=StageClient.screening().relayCapacity();
        boolean active=switch (slot) {
            case STORAGE -> store.enabled();
            case ICE -> net.offersRelay();
            case RELAY -> cap>0;
        };
        int row=y+2*step;
        String detail=switch(slot) {
            case STORAGE -> store.enabled()?store.source():"S3 / R2  ·  观众可从曲库下载本地歌";
            case ICE -> net.offersRelay()?net.provider():"TURN  ·  好友之间无法直连时使用";
            case RELAY -> cap>0?"单路上行  ·  最多 "+cap+" 位观众":"MediaMTX  ·  一路上行，多人收看";
        };
        d.box(x,row,w,h,PANEL);
        d.label(active?"已配置":"未配置",x+7,row+(h-8)/2,49,active?MINT:GOLD);
        d.label(detail,x+59,row+(h-8)/2,w-65,TYPE);
        if (d.tw(detail)>w-65 && d.over(x,row,w,h)) d.hint=detail;
        row+=step;
        if (slot==STORAGE) {
            d.label("仅测试 16 字节随机数据，读回后删除。",x,row+4,w-90,DIM);
            d.btn(x+w-88,row,88,h,net.testingStorage()?"检测中…":"测试读写",LILAC,
                    !active || net.testingStorage()?null:()->{testing=true; status=""; net.testStorage();});
        } else if (slot==ICE) {
            d.label("本次联机改用仅中继，测试可用线路。",x,row+4,w-90,DIM);
            d.btn(x+w-88,row,88,h,net.checking()?"检测中…":"仅中继测试",LILAC,
                    !active || net.checking()?null:()->{ testing=true; status=""; net.choose(3); net.test(); });
        } else d.label("在「放映」选择转播并发布，观众可单独切换纯音频。",x,row+4,w,DIM);
        row+=step;
        String line=testing ? (slot==STORAGE?net.storageResult():net.result()) :
                local?"每项独立配置，服务商可能计费。":"专用服请在服务器配置文件中编辑凭据。";
        if (!status.isEmpty()) line=status;
        if (saving!=null) line="正在保存本机设置…";
        d.label(line,x,row+4,w,testing || !status.isEmpty()?TYPE:DIM);
        if (d.tw(line)>w && d.over(x,row,w,h)) d.hint=line;
        row+=step;
        if (local) {
            d.btn(x,row,w-77,h,active?"重新配置此项":"开始配置",MINT,saving==null?()->next(d,1):null);
            d.btn(x+w-72,row,72,h,"关闭此项",0,active && saving==null?()->{remove=true; next(d,3);}:null);
            d.label("保存到本机服务端，所有本机世界共用。",x,row+step+4,w,MUTE);
        } else {
            d.label("config/miningqwq/stagelink-server.properties",x,row+4,w,TYPE);
            d.label("仅服务器管理员持有密钥，客户端只接收临时凭据。",x,row+step+4,w,MUTE);
        }
    }

    private static void openGuide(StageSetup.Slot slot) {
        URI address=URI.create(GUIDES[slot.ordinal()]);
        net.minecraft.util.Util.getOperatingSystem().open(address);
    }

    private void edit(MusicConsoleScreen d,int x,int y,int w,int step,int h) {
        int row=y+step;
        if (page==3) {
            d.label(remove?"关闭并清除此服务的配置":"确认替换此项的完整配置",x,y+4,w,GOLD);
            d.label("本机所有世界共用，文件中以明文保存。",x,row+4,w,TYPE);
            d.label(slot==RELAY?"将结束使用旧配置的放映。好友直连不受影响。":
                    remove?"现有云端文件不会删除，其他服务不变。":
                    slot==STORAGE && !value(4).isEmpty()?"已指定公开读地址，链接可能被转发。":
                    "只向玩家提供所选服务和临时授权。",x,row+step+4,w,DIM);
            d.label("config/miningqwq/stagelink-server.properties",x,row+2*step+4,w,MUTE);
            d.label("请确认地址可信，并留意服务商计费。",x,row+3*step+4,w,DIM);
            d.btn(x,y+5*step,72,h,"返回",0,()->{
                if (remove) clear();
                else next(d,slot==STORAGE?2:1);
            });
            d.btn(x+77,y+5*step,w-77,h,remove?"确认关闭并清除":"保存并启用",remove?GOLD:MINT,()->save(d));
            return;
        }
        if (slot==STORAGE) {
            d.label(page==1?"01   /   连接对象存储":"02   /   桶访问权限",x,y+4,w,MINT);
            if (page==1) {
                line(d,0,x,row,w,h,"服务地址","https://账号.r2.cloudflarestorage.com");
                line(d,1,x,row+step,w,h,"存储桶","仅填写桶名，如 stage-music");
                line(d,2,x,row+2*step,w,h,"区域","R2 留空，其他服务填写区域代码");
                line(d,3,x,row+3*step,w,h,"单曲 MiB","1–128，默认 128");
            } else {
                line(d,6,x,row,w,h,"访问 ID","对象存储 → 管理 API 令牌 → 对象读写");
                line(d,7,x,row+step,w,h,"访问密钥","Secret Access Key，仅保存在本机");
                line(d,4,x,row+2*step,w,h,"公开地址","可选，留空使用临时下载地址");
                d.label("只授予这个桶的权限，测试读写需要删除探针。",x,row+3*step+4,w,DIM);
            }
        } else {
            boolean ice=slot==ICE;
            String[] modes=ice ? new String[]{"Cloudflare TURN","自建 coturn"} : new String[]{"用户名和密码","Bearer 令牌"};
            d.segments(x,y,w,h,modes,alternate?1:0,MINT,i->{
                if ((i==1)!=alternate) { d.unfocusText(); clear(); alternate=i==1; page=1; }
            });
            if (ice) {
                if (alternate) {
                    line(d,0,x,row,w,h,"中继地址","turns:turn.example.org:443?transport=tcp");
                    line(d,7,x,row+step,w,h,"共享密钥","static-auth-secret，至少 16 位");
                } else {
                    line(d,6,x,row,w,h,"令牌 ID","Realtime → TURN → Token ID");
                    line(d,7,x,row+step,w,h,"API 令牌","创建 TURN 密钥时显示的 API Token");
                }
                d.label("玩家只会收到有效期约一小时的临时凭据。",x,row+2*step+4,w,DIM);
                d.label("保存后选择「仅中继测试」验证线路。",x,row+3*step+4,w,MUTE);
            } else {
                line(d,0,x,row,w,h,"服务地址","https://stage.example.org，不含 /whip");
                line(d,1,x,row+step,w,h,"观众上限","9–100，默认 50");
                if (!alternate) line(d,2,x,row+2*step,w,h,"用户名","允许发布和读取的服务账号");
                else d.label("需要支持 WHIP 发布与 WHEP 订阅。",x,row+2*step+4,w,DIM);
                line(d,7,x,row+3*step,w,h,alternate?"访问令牌":"密码",alternate?"只填令牌，不含 Bearer 前缀":"服务账号的密码");
            }
        }
        d.btn(x,y+5*step,72,h,"上一步",0,()->{
            d.unfocusText();
            if (page==1) clear(); else next(d,1);
        });
        d.btn(x+77,y+5*step,w-77,h,page==1 && slot==STORAGE?"下一步 · 访问凭据":"检查设置",MINT,
                ()->{
                    if (page==1 && slot==STORAGE) next(d,2);
                    else if (StageSetup.accepts(slot,settings())) next(d,3);
                    else status=switch(slot) {
                        case STORAGE -> "检查地址、桶名、访问凭据和大小";
                        case ICE -> alternate ? "检查中继地址和至少 16 位密钥" : "检查令牌 ID 和 API 令牌";
                        case RELAY -> "检查服务地址、认证和人数";
                    };
                });
    }
}
