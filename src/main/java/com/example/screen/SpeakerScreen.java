package com.example.screen;

import com.example.audio.SoundProfile;
import com.example.audio.SpeakerChannelMode;
import com.example.audio.SpeakerType;
import com.example.block.SpeakerBlockEntity;
import com.example.network.SaveSettingsPacket;
import com.example.screen.console.ConsoleTheme;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

/**
 * 音响设备 GUI — 与控制台统一的 ConsoleTheme 参数面板。
 */
public class SpeakerScreen extends HandledScreen<SpeakerScreenHandler> {

    private static final int GUI_WIDTH = 280;
    private static final int GUI_HEIGHT = 248;
    private static final int GUI_HEIGHT_COMPACT = 220;

    private static final int COLOR_PANEL = ConsoleTheme.PANEL;
    private static final int COLOR_PANEL_ALT = ConsoleTheme.BG_ELEVATED;
    private static final int COLOR_BORDER = ConsoleTheme.BORDER;
    private static final int COLOR_TEXT = ConsoleTheme.TEXT;
    private static final int COLOR_TEXT_DIM = ConsoleTheme.TEXT_DIM;
    private static final int COLOR_OK = ConsoleTheme.ACCENT;

    private int unmuted=100;
    private String pending;
    private long commitAt;
    private int currentVolume = 100;
    private int currentRange = 32;
    private int currentDelay = 0;
    private SoundProfile currentProfile = SoundProfile.FULL;
    private SpeakerChannelMode currentChannelMode = SpeakerChannelMode.BOTH;

    private SliderWidget volumeSlider;
    private SliderWidget rangeSlider;
    private SliderWidget delaySlider;
    private ButtonWidget profileButton;
    private ButtonWidget channelModeButton;

    private String statusText = "";
    private int statusTicks = 0;
    private boolean syncedFromHandler = false;

    private int lastSentVolume = Integer.MIN_VALUE;
    private int lastSentRange = Integer.MIN_VALUE;
    private int lastSentDelay = Integer.MIN_VALUE;
    private SoundProfile lastSentProfile = null;
    private SpeakerChannelMode lastSentChannelMode = null;

    public SpeakerScreen(SpeakerScreenHandler handler, PlayerInventory inventory, Text title) {
        super(handler, inventory, title);
        this.backgroundWidth = GUI_WIDTH;
        this.backgroundHeight = GUI_HEIGHT;

        if (handler.hasSpeaker()) {
            this.currentVolume = handler.getVolume();
            this.currentRange = handler.getRange();
            this.currentDelay = handler.getDelay();
            this.currentProfile = sanitizeProfileForType(handler.getSpeakerType(), handler.getSoundProfile());
            this.currentChannelMode = handler.getChannelMode();
        }
    }

    @Override
    protected void init() {

        SpeakerType screenType = handler.getSpeakerType();
        boolean lineArray = isLineArrayType(screenType);

        if (handler.hasSpeaker()) {
            currentVolume = handler.getVolume();
            currentRange = handler.getRange();
            currentDelay = handler.getDelay();
            currentProfile = sanitizeProfileForType(handler.getSpeakerType(), handler.getSoundProfile());
            currentChannelMode = handler.getChannelMode();
            if (!syncedFromHandler) {
                rememberLastSentState();
                syncedFromHandler = true;
            }
        }

        int guiW = Math.max(228, Math.min(GUI_WIDTH, width - 8));
        int targetGuiHeight = lineArray ? GUI_HEIGHT : GUI_HEIGHT_COMPACT;
        int minGuiHeight = lineArray ? 222 : 198;
        int guiH = Math.max(minGuiHeight, Math.min(targetGuiHeight, height - 8));
        this.backgroundWidth = guiW;
        this.backgroundHeight = guiH;
        super.init();
        clearChildren();

        int left = (width - guiW) / 2;
        int top = (height - guiH) / 2;

        int sliderX = left + 12;
        int sliderW = guiW - 24;

        volumeSlider = new SliderWidget(sliderX, top + 64, sliderW, 16,
                Text.literal("音量: " + currentVolume + "%"), currentVolume / 100.0) {
            @Override
            protected void updateMessage() {
                currentVolume = (int) Math.round(value * 100);
                setMessage(Text.literal("音量: " + currentVolume + "%"));
            }

            @Override
            protected void applyValue() {
                previewSettings("音量已更新");
            }
        };
        addDrawableChild(volumeSlider);

        rangeSlider = new SliderWidget(sliderX, top + 88, sliderW, 16,
                Text.literal("覆盖范围: " + currentRange + "格"), (currentRange - 8) / 56.0) {
            @Override
            protected void updateMessage() {
                currentRange = 8 + (int) Math.round(value * 56);
                setMessage(Text.literal("覆盖范围: " + currentRange + "格"));
            }

            @Override
            protected void applyValue() {
                previewSettings("覆盖范围已更新");
            }
        };
        addDrawableChild(rangeSlider);

        delaySlider = new SliderWidget(sliderX, top + 112, sliderW, 16,
                Text.literal("延迟: " + currentDelay + "ms"), currentDelay / 500.0) {
            @Override
            protected void updateMessage() {
                currentDelay = (int) Math.round(value * 500);
                setMessage(Text.literal("延迟: " + currentDelay + "ms"));
            }

            @Override
            protected void applyValue() {
                previewSettings("延迟已更新");
            }
        };
        addDrawableChild(delaySlider);

        var owner=handler.owner();
        var jump=addDrawableChild(ButtonWidget.builder(Text.literal("所属控制台 >"),b->{
            flushSettings();
            if(handler.owner()!=null) com.example.network.OpenRemoteConsolePacket.from(handler.owner(),handler.getSpeaker().getPos());
        }).position(left+guiW-99,top+33).size(86,18).build());
        jump.active=owner!=null;
        int modeButtonW = 66;
        int modeButtonGap = 6;
        int profileButtonW = Math.max(80, sliderW - modeButtonW - modeButtonGap);
        int actionRowY = top + guiH - 66;
        int footerRowY = top + guiH - 44;

        profileButton = ButtonWidget.builder(Text.literal("音色: " + getProfileLabel(currentProfile)), b -> {
            currentProfile = nextProfile(currentProfile, handler.getSpeakerType());
            b.setMessage(Text.literal("音色: " + getProfileLabel(currentProfile)));
            applySettings("音色已切换: " + getProfileLabel(currentProfile));
        }).position(sliderX, actionRowY).size(profileButtonW, 18).build();
        addDrawableChild(profileButton);

        channelModeButton = ButtonWidget.builder(Text.literal("声道: " + getChannelModeLabel(currentChannelMode)), b -> {
            currentChannelMode = nextChannelMode(currentChannelMode);
            b.setMessage(Text.literal("声道: " + getChannelModeLabel(currentChannelMode)));
            applySettings("声道已切换: " + getChannelModeLabel(currentChannelMode));
        }).position(sliderX + profileButtonW + modeButtonGap, actionRowY).size(modeButtonW, 18).build();
        addDrawableChild(channelModeButton);

        addDrawableChild(ButtonWidget.builder(Text.literal("恢复默认"), b -> {
            handler.resetToDefaults();
            if (handler.hasSpeaker()) {
                currentVolume = handler.getVolume();
                currentRange = handler.getRange();
                currentDelay = handler.getDelay();
                currentProfile = sanitizeProfileForType(handler.getSpeakerType(), handler.getSoundProfile());
                currentChannelMode = handler.getChannelMode();
            }
            init();
            applySettings("已恢复默认");
        }).position(sliderX, footerRowY).size(57, 18).build());

        int doneW = 48;
        int middle=(sliderW-57-doneW-12)/2;
        addDrawableChild(ButtonWidget.builder(Text.literal(currentVolume==0 ? "恢复" : "静音"),b->{
            if (currentVolume>0) {unmuted=currentVolume;currentVolume=0;} else currentVolume=unmuted;
            applySettings(currentVolume==0 ? "已静音" : "已恢复音量");
            if(handler.hasSpeaker()) handler.getSpeaker().setVolume(currentVolume);
            init();
        }).position(sliderX+61,footerRowY).size(middle,18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("试音"),b->{
            if(!handler.hasSpeaker() || client.world==null) return;
            var p=handler.getSpeaker().getPos();
            client.world.playSound(p.getX()+.5,p.getY()+.5,p.getZ()+.5,
                    net.minecraft.sound.SoundEvents.BLOCK_NOTE_BLOCK_PLING.value(),
                    net.minecraft.sound.SoundCategory.BLOCKS,currentVolume/100f,1f,false);
            statusText=currentVolume==0 ? "音箱已静音" : "本机定位试音";statusTicks=30;
        }).position(sliderX+65+middle,footerRowY).size(middle,18).build());
        addDrawableChild(ButtonWidget.builder(Text.literal("完成"), b -> close())
                .position(left + guiW - doneW - 12, footerRowY).size(doneW, 18).build());

    }

    @Override
    public void handledScreenTick() {
        super.handledScreenTick();
        if(pending!=null && System.currentTimeMillis()>=commitAt) flushSettings();

        if (!syncedFromHandler && handler.hasSpeaker()) {
            currentVolume = handler.getVolume();
            currentRange = handler.getRange();
            currentDelay = handler.getDelay();
            currentProfile = sanitizeProfileForType(handler.getSpeakerType(), handler.getSoundProfile());
            currentChannelMode = handler.getChannelMode();
            rememberLastSentState();
            syncedFromHandler = true;
            init();
            return;
        }

        if (statusTicks > 0) {
            statusTicks--;
        }
    }

    @Override
    protected void drawBackground(DrawContext ctx, float delta, int mouseX, int mouseY) {
        int guiW = Math.max(228, Math.min(GUI_WIDTH, width - 8));
        SpeakerType type = handler.getSpeakerType();
        boolean lineArray = isLineArrayType(type);
        int targetGuiHeight = lineArray ? GUI_HEIGHT : GUI_HEIGHT_COMPACT;
        int minGuiHeight = lineArray ? 222 : 198;
        int guiH = Math.max(minGuiHeight, Math.min(targetGuiHeight, height - 8));

        int left = (width - guiW) / 2;
        int top = (height - guiH) / 2;

        int typeColor = getTypeColor(type);

        ConsoleTheme.fillScrim(ctx, width, height);
        ConsoleTheme.window(ctx, left, top, guiW, guiH);

        // 顶部类型区
        ctx.fill(left + 8, top + 8, left + guiW - 8, top + 58, COLOR_PANEL);
        ctx.drawBorder(left + 8, top + 8, guiW - 16, 50, typeColor);

        String title = getTypeIcon(type) + " " + type.getDisplayName() + " 音响";
        ctx.drawText(textRenderer, Text.literal(title), left + 14, top + 13, COLOR_TEXT, false);
        ctx.drawText(textRenderer,
                Text.literal(ellipsize(type.getDescription(), guiW - 120)),
                left + 14, top + 26, COLOR_TEXT_DIM, false);

        String connectedText = handler.isAutoConnected() ? "已连接" : "未连接";
        int connectedColor = handler.isAutoConnected() ? COLOR_OK : 0xFFF59E0B;
        ctx.drawText(textRenderer, Text.literal("状态: " + connectedText), left + guiW - 86, top + 13,
                connectedColor, false);

        String consoleText = "控制台: 未配对";
        if (handler.hasSpeaker() && handler.getSpeaker().getConsolePos() != null) {
            consoleText = "控制台: " + handler.getSpeaker().getConsolePos().toShortString();
        }
        ctx.drawText(textRenderer, Text.literal(ellipsize(consoleText, guiW - 119)),
                left + 14, top + 40, COLOR_TEXT_DIM, false);

        int panelBottom = top + guiH - 24;
        int panelHeight = guiH - 82;
        int feedbackTop = top + guiH - 22;
        int feedbackBottom = feedbackTop + 16;
        int feedbackTextY = feedbackTop + 3;

        // 参数区
        ctx.fill(left + 8, top + 58, left + guiW - 8, panelBottom, 0, COLOR_PANEL_ALT);
        ctx.drawBorder(left + 8, top + 58, guiW - 16, panelHeight, COLOR_BORDER);

        // 实时反馈区
        ctx.fill(left + 8, feedbackTop, left + guiW - 8, feedbackBottom, 0, COLOR_PANEL);
        ctx.drawBorder(left + 8, feedbackTop, guiW - 16, 16, COLOR_BORDER);

        if(statusTicks<=0) drawRealtimeFeedback(ctx, left + 20, feedbackTextY, guiW - 32);

        if (statusTicks > 0) {
            ctx.drawText(textRenderer, Text.literal(ellipsize(statusText,guiW-28)), left + 14, feedbackTextY, COLOR_OK, false);
        }
    }

    private void drawRealtimeFeedback(DrawContext ctx, int x, int y, int width) {
        int barW = Math.max(24, Math.min(38, width / 6));
        int gap = 8;

        drawMiniBar(ctx, x, y, barW, currentVolume / 100.0f, 0xFF38BDF8, "V");
        drawMiniBar(ctx, x + barW + gap, y, barW, (currentRange - 8) / 56.0f, 0xFF4ADE80, "R");
        drawMiniBar(ctx, x + (barW + gap) * 2, y, barW, currentDelay / 500.0f, 0xFFFBBF24, "D");
        int infoOffset = 3;

        String profileHint = getProfileHint(currentProfile);
        ctx.drawText(textRenderer, Text.literal(profileHint + " · " + getChannelModeLabel(currentChannelMode)),
                x + (barW + gap) * infoOffset + 2, y, COLOR_TEXT, false);
    }

    private void drawMiniBar(DrawContext ctx, int x, int y, int width, float value, int color, String label) {
        int h = 9;
        int fill = (int) (Math.max(0.0f, Math.min(1.0f, value)) * width);
        ctx.fill(x, y, x + width, y + h, 0, 0xFF3F3F46);
        ctx.fill(x, y, x + fill, y + h, 0, color);
        ctx.drawBorder(x, y, width, h, COLOR_BORDER);
        ctx.drawText(textRenderer, Text.literal(label), x - 8, y + 1, COLOR_TEXT_DIM, false);
    }

    @Override
    protected void drawForeground(DrawContext ctx, int mouseX, int mouseY) {
        // This panel has no player inventory.
    }

    private void previewSettings(String message) {
        pending=message;
        commitAt=System.currentTimeMillis()+120;
    }

    private void flushSettings() { if (pending!=null) applySettings(pending); }

    @Override public boolean mouseReleased(double x,double y,int button) {
        boolean consumed=super.mouseReleased(x,y,button);
        flushSettings();
        return consumed;
    }

    @Override public void close() { flushSettings(); super.close(); }

    private void applySettings(String msg) {
        pending=null;
        if (!handler.hasSpeaker()) {
            statusText = "音箱未同步，稍后重试";
            statusTicks = 30;
            return;
        }

        if (currentVolume == lastSentVolume
                && currentRange == lastSentRange
                && currentDelay == lastSentDelay
                && currentProfile == lastSentProfile
                && currentChannelMode == lastSentChannelMode) {
            statusText = "参数未变化";
            statusTicks = 20;
            return;
        }

        SpeakerBlockEntity speaker = handler.getSpeaker();
        BlockPos pos = speaker.getPos();
        SaveSettingsPacket.send(pos, currentVolume, currentRange, currentDelay, currentProfile, currentChannelMode);
        rememberLastSentState();

        statusText = msg;
        statusTicks = 30;
    }

    private void rememberLastSentState() {
        lastSentVolume = currentVolume;
        lastSentRange = currentRange;
        lastSentDelay = currentDelay;
        lastSentProfile = currentProfile;
        lastSentChannelMode = currentChannelMode;
    }

    private String getChannelModeLabel(SpeakerChannelMode mode) {
        SpeakerChannelMode safeMode = mode != null ? mode : SpeakerChannelMode.BOTH;
        return safeMode.getDisplayName();
    }

    private SpeakerChannelMode nextChannelMode(SpeakerChannelMode current) {
        SpeakerChannelMode[] values = SpeakerChannelMode.values();
        int start = current != null ? current.ordinal() : 0;
        return values[(start + 1) % values.length];
    }

    private String getProfileLabel(SoundProfile profile) {
        return switch (profile) {
            case FULL -> "完整";
            case BASS_HEAVY -> "低音增强";
            case TREBLE -> "高音增强";
            case DIAMOND_TWEETER_BW -> "钻石高音";
            case VOCAL -> "人声突出";
            case AMBIENT -> "空间氛围";
            case DEVIALET_BASS -> "下潜增强";
        };
    }

    private String getProfileHint(SoundProfile profile) {
        return switch (profile) {
            case FULL -> "平衡";
            case BASS_HEAVY -> "紧实冲击";
            case TREBLE -> "明亮";
            case DIAMOND_TWEETER_BW -> "钻石";
            case VOCAL -> "清晰";
            case AMBIENT -> "空间";
            case DEVIALET_BASS -> "深潜压迫";
        };
    }

    private SoundProfile nextProfile(SoundProfile current, SpeakerType type) {
        SoundProfile[] values = SoundProfile.values();
        int start = current != null ? current.ordinal() : 0;
        SpeakerType safeType = type != null ? type : SpeakerType.TWEETER;

        for (int i = 1; i <= values.length; i++) {
            SoundProfile candidate = values[(start + i) % values.length];
            if (safeType.supportsProfile(candidate)) {
                return candidate;
            }
        }

        return safeType.getDefaultProfile();
    }

    private SoundProfile sanitizeProfileForType(SpeakerType type, SoundProfile profile) {
        SpeakerType safeType = type != null ? type : SpeakerType.TWEETER;
        return safeType.sanitizeProfile(profile);
    }

    private String getTypeIcon(SpeakerType type) {
        return switch (type) {
            case TWEETER -> "[TW]";
            case SUBWOOFER -> "[SUB]";
            case SURROUND -> "[SR]";
            case LINE_ARRAY -> "[LA]";
        };
    }

    private int getTypeColor(SpeakerType type) {
        return switch (type) {
            case TWEETER -> 0xFF60A5FA;
            case SUBWOOFER -> 0xFFF97316;
            case SURROUND -> 0xFF34D399;
            case LINE_ARRAY -> 0xFF22C55E;
        };
    }

    private boolean isLineArrayType(SpeakerType type) {
        return type == SpeakerType.LINE_ARRAY;
    }

    private String ellipsize(String text, int maxPixelWidth) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (textRenderer.getWidth(text) <= maxPixelWidth) {
            return text;
        }
        String ellipsis = "...";
        int limit = Math.max(0, maxPixelWidth - textRenderer.getWidth(ellipsis));
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (textRenderer.getWidth(builder.toString() + c) > limit) {
                break;
            }
            builder.append(c);
        }
        return builder + ellipsis;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
