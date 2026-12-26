package com.example.screen;

import com.example.util.LoadedWorldAccess;
import com.example.network.SetWebScreenUrlPacket;
import com.example.screen.console.ConsoleTheme;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import org.lwjgl.glfw.GLFW;

/**
 * 屏幕简控面板（巨幕主路径）。
 * <p>
 * 右键屏幕默认打开本面板：改地址 / 快捷源 / 刷新 / 清空。
 * 复杂网页点击改为次要（需 CONCERT + 潜行交互）。
 */
public class WebDesktopScreen extends Screen {
    private static final String QUICK_TEST_URL = "https://www.bing.com";
    private static final String QUICK_BILIBILI_COMPAT_URL = "https://search.bilibili.com/all?keyword=";

    private final BlockPos targetOriginPos;
    private final String initialUrl;
    private final int clusterW;
    private final int clusterH;
    private final Screen parent;

    private TextFieldWidget urlField;
    private String pending;
    private String statusLine = "就绪";

    public WebDesktopScreen(Screen parent, BlockPos targetOriginPos, String initialUrl, int clusterW, int clusterH) {
        super(Text.literal("屏幕控制"));
        this.parent = parent;
        this.targetOriginPos = targetOriginPos;
        this.initialUrl = initialUrl == null ? "" : initialUrl;
        this.clusterW = Math.max(1, clusterW);
        this.clusterH = Math.max(1, clusterH);
    }

    @Override
    protected void init() {
        int panelWidth = Math.min(420, width - 24);
        int panelX = (width - panelWidth) / 2;
        int panelY = Math.max(2, (height-168)/2);
        int contentW = panelWidth - 24;

        String draft=urlField==null ? initialUrl : urlField.getText();
        urlField = new TextFieldWidget(textRenderer, panelX + 12, panelY + 42, contentW, 18, Text.literal("地址"));
        urlField.setMaxLength(2048);
        urlField.setText(draft);
        urlField.setPlaceholder(Text.literal("https://…  或交给控制台「舞台」页推送"));
        addDrawableChild(urlField);

        int y = panelY + 68;
        int gap = 4;
        int btnW = (contentW - gap * 2) / 3;

        addDrawableChild(ButtonWidget.builder(Text.literal("加载"), b -> {
            submitUrl(urlField.getText(), "已发送加载请求");
        }).position(panelX + 12, y).size(btnW, 18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("必应"), b -> {
            urlField.setText(QUICK_TEST_URL);
            submitUrl(QUICK_TEST_URL, "加载必应");
        }).position(panelX + 12 + btnW + gap, y).size(btnW, 18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("B站搜索"), b -> {
            urlField.setText(QUICK_BILIBILI_COMPAT_URL);
            submitUrl(QUICK_BILIBILI_COMPAT_URL, "B 站搜索");
        }).position(panelX + 12 + (btnW + gap) * 2, y).size(btnW, 18).build());

        y += 22;
        int half = (contentW - gap) / 2;
        addDrawableChild(ButtonWidget.builder(Text.literal("刷新"), b -> {
            String u = urlField.getText() != null ? urlField.getText().trim() : "";
            if (u.isEmpty()) {
                u = initialUrl;
            }
            submitUrl(u, "已请求刷新");
            // 客户端强制重载
            if (client != null && client.world != null
                    && LoadedWorldAccess.getBlockEntity(client.world, targetOriginPos)
                            instanceof com.example.block.WebScreenBlockEntity origin) {
                origin.clientForceReload();
            }
        }).position(panelX + 12, y).size(half, 18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("清空"), b -> {
            urlField.setText("");
            submitUrl("", "已清空（显示占位）");
        }).position(panelX + 12 + half + gap, y).size(half, 18).build());

        y += 22;
        var screen=LoadedWorldAccess.getBlockEntity(client.world,targetOriginPos,com.example.block.WebScreenBlockEntity.class);
        BlockPos owner=screen==null ? null : screen.stageOwner();
        addDrawableChild(ButtonWidget.builder(Text.literal(owner==null ? "切换模式" : "控制台舞台"),b->{
            if (owner==null) SetWebScreenUrlPacket.toggleMode(targetOriginPos);
            else MusicConsoleScreen.openStage(owner,targetOriginPos,false);
        }).position(panelX+12,y).size(btnW,18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("远程操控"),b->{
            String u=ConsoleInput.web(urlField.getText());
            if (u.isEmpty()) {statusLine="请先填写网址";return;}
            client.setScreen(new StagePreviewScreen(this,u,value->{
                urlField.setText(value);submitUrl(value,"确认上屏");
            },owner));
        }).position(panelX+12+btnW+gap,y).size(btnW,18).build());

        addDrawableChild(ButtonWidget.builder(Text.literal("关闭"), b -> close())
                .position(panelX + panelWidth - 84, y)
                .size(72, 18)
                .build());

        setInitialFocus(urlField);
    }

    private void submitUrl(String rawUrl, String status) {
        String url=rawUrl.isBlank() ? "" : ConsoleInput.web(rawUrl);
        if (!rawUrl.isBlank() && url.isEmpty()) {statusLine="网址无效，请检查地址或白名单";return;}
        SetWebScreenUrlPacket.send(targetOriginPos,url);
        statusLine="等待服务器同步";
        pending=url;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ENTER || keyCode == GLFW.GLFW_KEY_KP_ENTER) {
            submitUrl(urlField != null ? urlField.getText() : "", "已发送加载请求");
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void renderBackground(DrawContext context, int mouseX, int mouseY, float delta) {
        ConsoleTheme.fillScrim(context, width, height);

        int panelWidth = Math.min(420, width - 24);
        int panelHeight = 168;
        int panelX = (width - panelWidth) / 2;
        int panelY = Math.max(2, (height-168)/2);

        ConsoleTheme.window(context, panelX, panelY, panelWidth, panelHeight);

        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, panelY + 8, ConsoleTheme.TEXT);
        String cluster = clusterW + "×" + clusterH + "  @ ["
                + targetOriginPos.getX() + "," + targetOriginPos.getY() + "," + targetOriginPos.getZ() + "]";
        context.drawText(textRenderer, Text.literal(cluster), panelX + 12, panelY + 24, ConsoleTheme.TEXT_DIM, false);

        var screen=LoadedWorldAccess.getBlockEntity(client.world,targetOriginPos,com.example.block.WebScreenBlockEntity.class);
        if (screen!=null) {
            if (pending!=null && pending.equals(screen.getUrl())) {
                pending=null;
                statusLine=screen.getUrl().isEmpty() ? "已清空" : "地址已同步";
            }
            String label=(screen.stageOwner()==null ? "独立巨幕" : "控制台 "+screen.stageOwner().toShortString())+
                    (screen.getDisplayMode().allowsInteraction() ? "  ·  演出 · 可操作" : "  ·  影院 · 只看");
            context.drawText(textRenderer,Text.literal(textRenderer.trimToWidth(label,panelWidth-24)),panelX+12,panelY+137,ConsoleTheme.TEXT_DIM,false);
        }
        context.drawText(textRenderer,Text.literal(statusLine),panelX+12,panelY+151,ConsoleTheme.ACCENT,false);
    }

    @Override
    public void close() {
        if (client != null) {
            client.setScreen(parent);
        } else {
            super.close();
        }
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
