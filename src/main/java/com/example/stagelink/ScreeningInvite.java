package com.example.stagelink;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

import java.util.function.BiConsumer;

/** Watching a screening never opts somebody into microphone capture or music seeding. */
final class ScreeningInvite extends Screen {
    private final Screening.Notice notice;
    private final BiConsumer<Integer,Boolean> result;
    private int choice;
    private final int[] options;
    private int x, y, w;
    private final boolean recovery;
    private boolean remember, help, tested;
    private boolean responded;

    ScreeningInvite(Screening.Notice notice,int choice,boolean recovery,BiConsumer<Integer,Boolean> result) {
        super(Text.literal(recovery ? "未连上 "+notice.host()+" 的放映" : notice.host()+" 开启了同屏放映"));
        this.recovery = recovery;
        this.notice = notice;
        this.options = notice.options();
        this.choice = notice.choice(recovery ? Math.min(choice,1) : choice);
        this.result = result;
    }

    @Override protected void init() {
        w = Math.min(348,width-16);
        x = (width-w)/2;
        y = Math.max(0,Math.min(height-161,Math.max(65,(height-158)/2)));
        int count = options.length;
        for (int i=0; i<count; i++) {
            int q = options[i];
            int dx = (w-22)*i/count;
            int next = (w-22)*(i+1)/count;
            addDrawableChild(ButtonWidget.builder(Text.literal(
                    new String[]{"仅声音","480p","720p","1080p","1080/60"}[q]),b -> choice=q)
                    .position(x+11+dx,y+36).size(next-dx-2,19).build());
        }
        addDrawableChild(ButtonWidget.builder(Text.literal(recovery ? "重试连接" : "加入观看"),b->finish(choice))
                .position(x+11,y+125).size((w-26)/2,21).build());
        addDrawableChild(ButtonWidget.builder(Text.literal(recovery ? "先退出" : "暂不加入"),b->finish(-1))
                .position(x+15+(w-26)/2,y+125).size((w-26)/2,21).build());
        if (recovery) {
            var net = StageClient.network();
            boolean relay = net != null && !notice.relay() && net.offersRelay() && net.mode()!=3;
            addDrawableChild(ButtonWidget.builder(Text.literal(relay ? "改用服主中继并检测" : "检测当前线路"),b->{
                if (net == null || net.checking()) return;
                if (relay) net.choose(3);
                net.test();
                tested = true;
                help = false;
            }).position(x+11,y+101).size((w-26)*3/5,19).build());
            addDrawableChild(ButtonWidget.builder(Text.literal("组网提示"),b->help=!help)
                    .position(x+15+(w-26)*3/5,y+101).size((w-26)*2/5,19).build());
        } else addDrawableChild(ButtonWidget.builder(rememberText(),b->{
            remember = !remember;
            b.setMessage(rememberText());
        }).position(x+11,y+101).size(w-24,19).build());
    }

    private String hint() {
        if (!recovery) return notice.privacy();
        if (help) return notice.relay() ? "请房主检查转播服务，或重新发起好友直连。" : "可用 EasyTier 等加入房主的虚拟局域网，再重试。";
        var net = StageClient.network();
        if (tested && net != null) return net.result();
        if (notice.relay()) return "转播暂未接通。可请房主检查发布端。";
        if (net != null && net.offersRelay()) return "可单独检测服主中继。新连接将只走中继。";
        return "请检查网络，或请房主在联机设置中开启中继。";
    }

    private String detail() {
        if (!recovery) return "不会开启麦克风。/stagelink unwatch 退出。";
        if (help) return "仅加入可信网络，无须向他人提供账号或密钥。";
        if (notice.sound()) return "带宽不足时可选仅声音。仍需先连通线路。";
        return "本场没有伴音。请先连通线路再重试。";
    }

    private int indexOfChoice() {
        for (int i=0;i<options.length;i++) if (options[i]==choice) return i;
        return 0;
    }

    private Text rememberText() { return Text.literal((remember ? "✓ " : "○ ")+"本次联机记住此房主和画质"); }

    private void finish(int value) {
        if (responded) return;
        responded = true;
        super.close();
        result.accept(value,remember);
    }

    @Override public void close() { finish(-1); }
    @Override public boolean shouldPause() { return false; }

    @Override public void render(DrawContext c,int mouseX,int mouseY,float delta) {
        c.fill(0,0,width,height,0x90070b12);
        c.fill(x,y,x+w,y+157,0xff121925);
        c.fill(x,y,x+w,y+2,0xff79f5cf);
        c.drawText(textRenderer,title,x+12,y+14,0xfff0f4fb,false);
        int count = options.length;
        c.fill(x+11+(w-22)*indexOfChoice()/count,y+56,x+9+(w-22)*(indexOfChoice()+1)/count,y+58,0xff79f5cf);
        c.drawText(textRenderer,Text.literal(Screening.QUALITY[choice]+"  ·  约 "+
                new String[]{"0.02","0.23","0.7","1.2","1.9"}[choice]+" GB / 小时"),x+12,y+64,0xff79f5cf,false);
        c.drawText(textRenderer,Text.literal(hint()),x+12,y+77,0xffa2afc5,false);
        c.drawText(textRenderer,Text.literal(detail()),x+12,y+88,0xffa2afc5,false);
        int index=0;
        for (var child:children()) if (child instanceof ButtonWidget button) {
            int bx=button.getX(), by=button.getY(), bw=button.getWidth(), bh=button.getHeight();
            boolean hot=button.isFocused() || (mouseX>=bx && mouseX<bx+bw && mouseY>=by && mouseY<by+bh);
            boolean primary=index==count, selected=index==indexOfChoice() || (index==count+2 && remember);
            int bg=primary ? (hot ? 0xffa1ffdf : 0xff79f5cf) : selected ? 0xff1b3a39 :
                    hot ? 0xff304057 : 0xff1c2535;
            c.fill(bx,by+1,bx+bw,by+bh-1,bg);
            c.fill(bx+1,by,bx+bw-1,by+bh,bg);
            if (button.isFocused()) c.fill(bx+4,by+bh-2,bx+bw-4,by+bh-1,primary ? 0xff121925 : 0xff79f5cf);
            var label=button.getMessage();
            c.drawText(textRenderer,label,bx+(bw-textRenderer.getWidth(label))/2,by+(bh-8)/2,
                    primary ? 0xff0a1920 : selected ? 0xff79f5cf : 0xfff0f4fb,false);
            index++;
        }
    }
}
