package com.example.screen;

import com.example.screen.console.ConfirmActionGuard;
import com.example.screen.console.MusicPlayerControlsLayout.Rect;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;
import java.util.function.IntConsumer;

/** Immediate-mode controls: each rendered control owns exactly its visible input rectangle. */
abstract class ConsoleSurface extends HandledScreen<MusicConsoleScreenHandler> {
    static final int INK = 0xff0b101b, BASE = 0xff121925, PANEL = 0xff1b2535, HIGH = 0xff2b3950;
    static final int LINE = 0xff303e52, TYPE = 0xfff0f4fb, DIM = 0xffa2afc5, MUTE = 0xff71839d;
    static final int MINT = 0xff79f5cf, JADE = 0xff203f40, GOLD = 0xffffc47c, RED = 0xffff8590;
    static final int LILAC = 0xffb6abff;
    final ConfirmActionGuard guard = new ConfirmActionGuard();
    private record Target(Rect box, Runnable press) {}
    private final List<Target> targets = new ArrayList<>();
    private final List<TextFieldWidget> fields = new ArrayList<>();
    DrawContext canvas;
    int mx, my;
    long now;
    float tick;
    String hint;
    private String notice = "";
    private long expires;
    private TextFieldWidget clickedField;
    private boolean blocked;
    private final ConsoleInput input = new ConsoleInput();
    private int textAnchor;
    boolean additive;
    abstract void resetDrag();

    void cancelDrag() {
        drag=release=null;
        clickedField=null;
        input.shortcut(false);
        resetDrag();
    }

    void searchShortcut(boolean slash, TextFieldWidget field) {
        input.shortcut(slash);
        focus(field);
    }

    Runnable drag, release;
    IntConsumer scroll;

    ConsoleSurface(MusicConsoleScreenHandler handler, PlayerInventory inventory, Text title) {
        super(handler, inventory, title);
    }

    abstract void drawDesk();
    abstract boolean key(int key, boolean shift, boolean ctrl);
    abstract void dismiss();
    abstract void setup();

    @Override protected void init() {
        super.init();
        if (fields.isEmpty()) setup();
        for (var field : fields) addSelectableChild(field);
        unfocusText();
        targets.clear();
        cancelDrag();
    }

    @Override protected void drawBackground(DrawContext ctx, float delta, int mouseX, int mouseY) {}

    @Override public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        canvas = ctx;
        mx = mouseX;
        my = mouseY;
        tick = delta;
        now = System.currentTimeMillis();
        targets.clear();
        for (var field : fields) field.visible = false;
        scroll = null;
        hint = "";
        blocked = false;
        drawDesk();
        if (!hint.isEmpty() && drag == null) {
            int w = Math.min(width-12, tw(hint)+14);
            int x = Math.clamp(mx-w/2, 4, width-w-4);
            int y = my > 26 ? my-23 : my+13;
            box(x,y,w,18,0xff384761);
            box(x+1,y+1,w-2,16,INK);
            label(hint,x+7,y+5,w-12,TYPE);
        }
        canvas = null;
    }

    void modal() {
        blocked = true;
        targets.clear();
        scroll = null;
        hint = "";
        for (var field : fields) field.visible = false;
    }

    void showStatus(String message) {
        notice = message;
        expires = System.currentTimeMillis()+1900;
    }

    boolean showingToast() { return now<expires; }

    void toast(int y) {
        if (now >= expires) return;
        int w = Math.min(width-28,tw(notice)+26), x=(width-w)/2;
        box(x,y,w,20,0xff385a5b);
        box(x+1,y+1,w-2,18,0xff172f34);
        dot(x+9,y+10,2,MINT);
        label(notice,x+16,y+6,w-20,TYPE);
    }

    void fill(int x,int y,int w,int h,int color) {
        if (w>0 && h>0) canvas.fill(x,y,x+w,y+h,color);
    }

    void box(int x,int y,int w,int h,int c) {
        fill(x+2,y,w-4,h,c);
        fill(x+1,y+1,1,h-2,c);
        fill(x+w-2,y+1,1,h-2,c);
        fill(x,y+2,1,h-4,c);
        fill(x+w-1,y+2,1,h-4,c);
    }

    void dot(int x,int y,int radius,int c) {
        for (int i=-radius;i<=radius;i++) {
            int half=(int)Math.sqrt(radius*radius-i*i);
            fill(x-half,y+i,2*half+1,1,c);
        }
    }

    int tw(String text) { return textRenderer.getWidth(text); }

    void label(String text,int x,int y,int w,int c) {
        if (w < 5 || text == null || text.isBlank()) return;
        if (tw(text)>w) text = textRenderer.trimToWidth(text,Math.max(0,w-tw("…")))+"…";
        canvas.drawText(textRenderer, Text.literal(text), x,y,c,false);
    }

    void center(String text,int x,int y,int w,int c) {
        label(text,x+Math.max(0,(w-tw(text))/2),y,w,c);
    }

    boolean over(int x,int y,int w,int h) { return mx>=x && my>=y && mx<x+w && my<y+h; }
    void hit(int x,int y,int w,int h,Runnable action) {
        targets.add(new Target(new Rect(x,y,w,h),action));
    }

    void btn(int x,int y,int w,int h,String text,int accent,Runnable action) {
        boolean hover=over(x,y,w,h);
        int bg = accent==0 ? (hover ? HIGH : PANEL) : (hover ? TYPE : accent);
        if (action==null) bg=BASE;
        box(x,y,w,h,bg);
        center(text,x+2,y+(h-8)/2,w-4,action==null ? MUTE : accent==0 ? TYPE : INK);
        hit(x,y,w,h,action==null ? ()->{} : action);
    }

    void danger(int x,int y,int w,String name,String key,Runnable action) {
        boolean armed=guard.pending(key,now);
        btn(x,y,w,18,armed ? "确认" : name,armed ? RED : 0,()-> {
            if (guard.confirm(key,System.currentTimeMillis())) action.run();
        });
    }

    void segments(int x,int y,int w,int h,String[] names,int active,int accent,IntConsumer choose) {
        for (int i=0;i<names.length;i++) {
            int n=i, left=x+i*w/names.length;
            btn(left,y,x+(i+1)*w/names.length-left-2,h,names[i],active==i ? accent : 0,()->choose.accept(n));
        }
    }

    TextFieldWidget makeField(int length) {
        var field = new TextFieldWidget(textRenderer,0,0,100,15,Text.empty());
        field.setMaxLength(length);
        field.setDrawsBackground(false);
        field.setEditableColor(TYPE);
        fields.add(field);
        return field;
    }

    void field(TextFieldWidget f,int x,int y,int w,int h,String placeholder,boolean secret) {
        boolean active = f.isFocused();
        box(x,y,w,h,active ? MINT : over(x,y,w,h) ? MUTE : LINE);
        box(x+1,y+1,w-2,h-2,INK);
        f.visible=true;
        f.setPosition(x+6,y+(h-8)/2);
        f.setWidth(w-12);
        if (f.getText().isEmpty() && !active) label(placeholder,x+6,y+(h-8)/2,w-12,MUTE);
        f.render(canvas,mx,my,tick);
        hit(x,y,w,h,()-> {
            focus(f);
            clickedField=f;
        });
    }

    void unfocusText() { setFocused(null); }
    void focus(TextFieldWidget field) { setFocused(field); field.setFocused(true); }

    boolean pointer(int x,int y) {
        mx=x;
        my=y;
        clickedField=null;
        input.shortcut(false);
        for (int i=targets.size()-1;i>=0;i--) {
            var target=targets.get(i);
            if (target.box.contains(x,y)) {
                unfocusText();
                target.press.run();
                return true;
            }
        }
        if (blocked) dismiss();
        else unfocusText();
        return true;
    }

    @Override public boolean mouseClicked(double x,double y,int button) {
        if (button!=0) return true;
        additive=hasShiftDown();
        pointer((int)x,(int)y);
        if (clickedField!=null) {
            clickedField.mouseClicked(x,y,button);
            textAnchor=clickedField.getCursor();
        }
        return true;
    }

    @Override public boolean mouseDragged(double x,double y,int button,double dx,double dy) {
        mx=(int)x;
        my=(int)y;
        if (drag!=null) drag.run();
        else if (clickedField!=null && clickedField.visible) {
            clickedField.mouseDragged(x,y,button,dx,dy);
            clickedField.onClick(Math.clamp(x,clickedField.getX(),clickedField.getX()+clickedField.getWidth()),y);
            clickedField.setSelectionEnd(textAnchor);
        }
        return true;
    }

    @Override public boolean mouseReleased(double x,double y,int button) {
        mx=(int)x;
        my=(int)y;
        if (release!=null) release.run();
        else if (clickedField!=null) clickedField.mouseReleased(x,y,button);
        clickedField=null;
        drag=release=null;
        return true;
    }

    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        mx=(int)x;
        my=(int)y;
        if (scroll!=null && dy!=0) scroll.accept(dy>0 ? -1 : 1);
        return true;
    }

    @Override public boolean charTyped(char ch,int mods) {
        return input.consume(ch) || super.charTyped(ch,mods);
    }
    @Override public boolean keyReleased(int code,int scan,int mods) {
        input.shortcut(false);
        return super.keyReleased(code,scan,mods);
    }
    @Override public boolean keyPressed(int code,int scan,int mods) {
        input.shortcut(false);
        if (code==258) {
            var visible=fields.stream().filter(f->f.visible).toList();
            if (!visible.isEmpty()) {
                int index=visible.indexOf(getFocused());
                int next=index<0 ? ((mods&1)==0 ? 0 : visible.size()-1) : index+((mods&1)==0 ? 1 : -1);
                focus(visible.get(Math.floorMod(next,visible.size())));
            }
            return true;
        }
        if (getFocused()==null && client.options.inventoryKey.matchesKey(code,scan)) {
            if (blocked) dismiss(); else close();
            return true;
        }
        if (key(code,(mods&1)!=0,(mods&2)!=0)) return true;
        if (getFocused() instanceof TextFieldWidget field) {
            field.keyPressed(code,scan,mods);
            return true;
        }
        return super.keyPressed(code,scan,mods);
    }
}
