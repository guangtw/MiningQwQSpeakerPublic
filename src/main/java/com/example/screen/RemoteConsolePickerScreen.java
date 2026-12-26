package com.example.screen;

import com.example.network.OpenRemoteConsolePacket;
import com.example.network.RemoteConsoleListPacket;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.List;

/**
 * 遥控器控制台选择界面。
 */
public class RemoteConsolePickerScreen extends Screen {

    private static final int GUI_WIDTH = 430;
    private static final int GUI_HEIGHT = 288;
    private static final int ROW_HEIGHT = 22;
    private int visibleRows;
    private long lastClick;
    private static java.lang.ref.WeakReference<Object> session=new java.lang.ref.WeakReference<>(null);
    private static net.minecraft.util.math.BlockPos pinned,last;

    private static void ensureSession() {
        var world=net.minecraft.client.MinecraftClient.getInstance().world;
        if (world!=session.get()) {last=pinned=null;session=new java.lang.ref.WeakReference<>(world);}
    }
    public static void pin(net.minecraft.util.math.BlockPos pos) { ensureSession();pinned=pos; }
    public static void open(List<RemoteConsoleListPacket.ConsoleEntry> entries) {
        ensureSession();
        if(entries.size()==1) {
            last=entries.getFirst().pos();
            OpenRemoteConsolePacket.send(last);
        } else net.minecraft.client.MinecraftClient.getInstance().setScreen(new RemoteConsolePickerScreen(entries));
    }

    private static final int COLOR_BACKDROP = 0xFF08111C;
    private static final int COLOR_BG = 0xFF0D1B2B;
    private static final int COLOR_PANEL = 0xFF142637;
    private static final int COLOR_SECTION = 0xFF102131;
    private static final int COLOR_BORDER = 0xFF304858;
    private static final int COLOR_TEXT = 0xFFE8E8EE;
    private static final int COLOR_TEXT_DIM = 0xFFACACBA;
    private static final int COLOR_ACCENT = 0xFF79F5CF;
    private static final int COLOR_WARN = 0xFFFBBF24;

    private final List<RemoteConsoleListPacket.ConsoleEntry> consoles;
    private int selectedIndex = -1;
    private int scrollOffset = 0;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    private int listX;
    private int listY;
    private int listW;
    private int listH;

    private ButtonWidget chooseButton;

    public RemoteConsolePickerScreen(List<RemoteConsoleListPacket.ConsoleEntry> consoles) {
        super(Text.literal("遥控器 - 选择控制台"));
        this.consoles = consoles != null ? new ArrayList<>(consoles) : new ArrayList<>();
        this.consoles.sort(java.util.Comparator.comparing(c->!c.pos().equals(pinned)));
        if (!this.consoles.isEmpty()) selectedIndex=0;
        for(int i=0;i<this.consoles.size();i++) if(this.consoles.get(i).pos().equals(last)) selectedIndex=i;
    }

    @Override
    protected void init() {
        panelW = Math.max(230, Math.min(GUI_WIDTH, width - 8));
        panelH = Math.max(125, Math.min(GUI_HEIGHT, height - 8));
        panelX = (width - panelW) / 2;
        panelY = Math.max(4, (height - panelH) / 2);

        int contentX = panelX + 10;
        int contentY = panelY + 24;
        int contentW = panelW - 20;
        int contentH = panelH - 34;

        listX = contentX + 6;
        listY = contentY + 6;
        listW = contentW - 12;
        visibleRows=Math.max(1,(panelH-85)/ROW_HEIGHT);
        listH = ROW_HEIGHT * visibleRows;
        reveal();

        chooseButton = addDrawableChild(ButtonWidget.builder(Text.literal("连接控制台"), b -> openSelectedConsole())
                .position(contentX + 6, panelY + panelH - 34)
                .size(contentW - 99, 20)
                .build());

        addDrawableChild(ButtonWidget.builder(Text.literal("关闭"), b -> close())
                .position(panelX + panelW - 96, panelY + panelH - 34)
                .size(80, 20)
                .build());

        refreshButtons();
    }

    private void drawBase(DrawContext context, int mouseX, int mouseY) {
        context.fill(0, 0, width, height, 0, COLOR_BACKDROP);
        context.fillGradient(panelX, panelY, panelX + panelW, panelY + panelH, COLOR_BG, COLOR_BG);
        context.drawBorder(panelX, panelY, panelW, panelH, COLOR_BORDER);

        String title = "遥控器 - 选择控制台";
        int titleX = panelX + Math.max(8, (panelW - textRenderer.getWidth(title)) / 2);
        context.drawText(textRenderer, Text.literal(title), titleX, panelY + 6, COLOR_TEXT, false);

        String countText = "可用控制台: " + consoles.size();
        int countX = panelX + panelW - textRenderer.getWidth(countText) - 10;
        context.drawText(textRenderer, Text.literal(countText), countX, panelY + 6, COLOR_TEXT_DIM, false);

        int contentX = panelX + 10;
        int contentY = panelY + 24;
        int contentW = panelW - 20;
        int contentH = panelH - 34;
        context.fill(contentX, contentY, contentX + contentW, contentY + contentH, 0, COLOR_PANEL);
        context.drawBorder(contentX, contentY, contentW, contentH, COLOR_BORDER);

        context.fill(listX, listY, listX + listW, listY + listH, 0, COLOR_SECTION);
        context.drawBorder(listX, listY, listW, listH, COLOR_BORDER);

        if (consoles.isEmpty()) {
            context.drawText(textRenderer, Text.literal("当前世界没有已加载控制台"), listX + 8, listY + 8, COLOR_WARN, false);
            return;
        }

        int rows = Math.min(visibleRows, consoles.size() - scrollOffset);
        for (int i = 0; i < rows; i++) {
            int idx = scrollOffset + i;
            RemoteConsoleListPacket.ConsoleEntry entry = consoles.get(idx);
            int rowY = listY + i * ROW_HEIGHT;

            boolean hovered = mouseX >= listX + 1 && mouseX <= listX + listW - 2
                    && mouseY >= rowY + 1 && mouseY <= rowY + ROW_HEIGHT - 1;
            boolean selected = idx == selectedIndex;

            if (selected || hovered) {
                context.fill(listX + 1, rowY + 1, listX + listW - 1, rowY + ROW_HEIGHT - 1,
                        0, selected ? 0xFF2F5E50 : 0xFF2A473D);
            }

            context.drawText(textRenderer, Text.literal(textRenderer.trimToWidth((entry.pos().equals(pinned) ? "★ " : "")+entry.name(),listW-111)), listX + 8, rowY + 6, COLOR_TEXT, false);
            context.drawText(textRenderer, Text.literal(textRenderer.trimToWidth(entry.pos().toShortString(),86)), listX + listW - 94, rowY + 6,
                    COLOR_TEXT_DIM, false);
        }

        if (consoles.size() > visibleRows) {
            int barH = listH - 4;
            int thumbH = Math.max(10, barH * visibleRows / consoles.size());
            int maxScroll = consoles.size() - visibleRows;
            int thumbY = listY + 2 + (barH - thumbH) * scrollOffset / maxScroll;
            int barX = listX + listW - 4;
            context.fill(barX, listY + 2, barX + 2, listY + 2 + barH, 0, 0x66585866);
            context.fill(barX, thumbY, barX + 2, thumbY + thumbH, 0, 0xCCACACBA);
        }

        if (selectedIndex >= 0 && selectedIndex < consoles.size()) {
            context.drawText(textRenderer, Text.literal("状态: 已选择"), contentX + 8, panelY + panelH - 48, COLOR_ACCENT,
                    false);
        } else {
            context.drawText(textRenderer, Text.literal("状态: 未选择"), contentX + 8, panelY + panelH - 48, COLOR_TEXT_DIM,
                    false);
        }
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        drawBase(context, mouseX, mouseY);

        // 与二级控制页保持一致：全自绘，不走 super.render 的默认路径。
        for (Element child : children()) {
            if (child instanceof ClickableWidget widget) {
                widget.render(context, mouseX, mouseY, delta);
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && mouseX >= listX && mouseX <= listX + listW && mouseY >= listY && mouseY <= listY + listH
                && !consoles.isEmpty()) {
            int row = (int) ((mouseY - listY) / ROW_HEIGHT);
            int index = scrollOffset + row;
            if (row >= 0 && row < visibleRows && index >= 0 && index < consoles.size()) {
                long now=System.currentTimeMillis();
                if(index==selectedIndex && now-lastClick<320) {openSelectedConsole();return true;}
                lastClick=now;
                selectedIndex = index;
                refreshButtons();
                return true;
            }
        }

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        int maxScroll = Math.max(0, consoles.size() - visibleRows);
        if (maxScroll <= 0) {
            return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
        }

        if (verticalAmount > 0) {
            scrollOffset = Math.max(0, scrollOffset - 1);
            return true;
        }
        if (verticalAmount < 0) {
            scrollOffset = Math.min(maxScroll, scrollOffset + 1);
            return true;
        }

        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    private void reveal() {
        if(selectedIndex>=0) scrollOffset=Math.clamp(scrollOffset,Math.max(0,selectedIndex-visibleRows+1),selectedIndex);
        scrollOffset=Math.min(scrollOffset,Math.max(0,consoles.size()-visibleRows));
    }

    @Override public boolean keyPressed(int key,int scan,int modifiers) {
        if(!consoles.isEmpty()) {
            if(key==257 || key==335) {openSelectedConsole();return true;}
            if(key==264 || key==265) {
                selectedIndex=Math.clamp(selectedIndex+(key==264 ? 1 : -1),0,consoles.size()-1);
                reveal();refreshButtons();return true;
            }
        }
        return super.keyPressed(key,scan,modifiers);
    }

    private void refreshButtons() {
        if (chooseButton != null) {
            chooseButton.active = selectedIndex >= 0 && selectedIndex < consoles.size();
        }
    }

    private void openSelectedConsole() {
        if (selectedIndex < 0 || selectedIndex >= consoles.size()) {
            return;
        }

        last=consoles.get(selectedIndex).pos();
        OpenRemoteConsolePacket.send(last);
        close();
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
