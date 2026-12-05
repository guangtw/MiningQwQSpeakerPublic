package com.example.screen;

import com.example.audio.NeteaseAudioSourceConfig;
import com.example.audio.NeteaseSourceMode;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import org.lwjgl.glfw.GLFW;

/**
 * 网易云音源方案切换界面：远程 API（匿名）与账号桥接（Cookie）共存。
 */
public class NeteaseSourceSettingsScreen extends Screen {
    private final Screen parent;

    private NeteaseSourceMode mode;
    private String preferredQuality;
    private boolean rejectTrial;

    private TextFieldWidget apiBaseField;
    private TextFieldWidget cookieField;
    private ButtonWidget modeBtn;
    private ButtonWidget qualityBtn;
    private ButtonWidget trialBtn;
    private ButtonWidget saveBtn;
    private ButtonWidget reloadBtn;
    private ButtonWidget qrLoginBtn;
    private ButtonWidget backBtn;

    private String statusMessage = "";
    private int statusColor = 0xFFB8B8C7;

    public NeteaseSourceSettingsScreen(Screen parent) {
        super(Text.translatable("screen.miningqwq.netease_source"));
        this.parent = parent;
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get().copy();
        this.mode = config.getMode();
        this.preferredQuality = config.getPreferredQuality();
        this.rejectTrial = config.isRejectTrialInAccountMode();
    }

    @Override
    protected void init() {
        int panelW = Math.min(420, width - 24);
        int panelX = (width - panelW) / 2;
        int y = height / 2 - 108;
        int fieldW = panelW - 24;
        int fieldX = panelX + 12;

        apiBaseField = new TextFieldWidget(textRenderer, fieldX, y, fieldW, 18, Text.literal("API"));
        apiBaseField.setMaxLength(256);
        apiBaseField.setText(NeteaseAudioSourceConfig.get().getApiBaseUrl());
        apiBaseField.setPlaceholder(Text.literal("API 根地址，如 http://127.0.0.1:3000"));
        addDrawableChild(apiBaseField);

        y += 28;
        modeBtn = ButtonWidget.builder(modeButtonText(), b -> cycleMode())
                .position(fieldX, y)
                .size(fieldW, 20)
                .build();
        addDrawableChild(modeBtn);

        y += 24;
        qualityBtn = ButtonWidget.builder(qualityButtonText(), b -> cycleQuality())
                .position(fieldX, y)
                .size(fieldW, 20)
                .build();
        addDrawableChild(qualityBtn);

        y += 24;
        trialBtn = ButtonWidget.builder(trialButtonText(), b -> {
            rejectTrial = !rejectTrial;
            trialBtn.setMessage(trialButtonText());
        }).position(fieldX, y)
                .size(fieldW, 20)
                .build();
        addDrawableChild(trialBtn);

        y += 28;
        cookieField = new TextFieldWidget(textRenderer, fieldX, y, fieldW, 18, Text.literal("Cookie"));
        cookieField.setMaxLength(8192);
        // 不在 UI 明文回显完整 cookie，避免录屏泄露；有值时显示占位提示
        String existing = NeteaseAudioSourceConfig.get().getCookie();
        if (existing != null && !existing.isBlank()) {
            cookieField.setText("");
            cookieField.setPlaceholder(Text.literal("已保存 Cookie（留空=不修改，输入新值覆盖）"));
        } else {
            cookieField.setText("");
            cookieField.setPlaceholder(Text.literal("粘贴 MUSIC_U=... 或完整 Cookie（仅账号桥接）"));
        }
        addDrawableChild(cookieField);

        y += 32;
        qrLoginBtn = ButtonWidget.builder(Text.literal("网易扫码登录（不经中转）"), b -> openQrLogin())
                .position(fieldX, y)
                .size(fieldW, 20)
                .build();
        addDrawableChild(qrLoginBtn);

        y += 26;
        int btnW = (fieldW - 12) / 3;
        saveBtn = ButtonWidget.builder(Text.literal("保存并应用"), b -> save())
                .position(fieldX, y)
                .size(btnW, 20)
                .build();
        addDrawableChild(saveBtn);

        reloadBtn = ButtonWidget.builder(Text.literal("重新加载"), b -> reloadFromDisk())
                .position(fieldX + btnW + 6, y)
                .size(btnW, 20)
                .build();
        addDrawableChild(reloadBtn);

        backBtn = ButtonWidget.builder(Text.literal("返回"), b -> close())
                .position(fieldX + (btnW + 6) * 2, y)
                .size(btnW, 20)
                .build();
        addDrawableChild(backBtn);

        setInitialFocus(apiBaseField);
        refreshModeDependentState();
    }

    private void openQrLogin() {
        // 网易账号直连扫码：不依赖中转 API，仅写模式与当前中转地址（中转地址仅路径 A 使用）
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get().copy();
        if (apiBaseField != null) {
            config.setApiBaseUrl(apiBaseField.getText());
        }
        config.setMode(NeteaseSourceMode.ACCOUNT_BRIDGE);
        NeteaseAudioSourceConfig.save(config);
        if (client != null) {
            client.setScreen(new NeteaseQrLoginScreen(this));
        }
    }

    private void cycleMode() {
        mode = mode.next();
        modeBtn.setMessage(modeButtonText());
        refreshModeDependentState();
        if (mode == NeteaseSourceMode.ACCOUNT_BRIDGE) {
            setStatus("网易账号直连路径：扫码登录后 Cookie 只发网易，不经过中转", 0xFFB8D4FF);
        } else {
            setStatus("远程中转路径：使用下方 API 地址，永不带 Cookie", 0xFFB8D4FF);
        }
    }

    private void cycleQuality() {
        String[] order = {"sky", "jymaster", "hires", "lossless", "exhigh", "standard"};
        int idx = 0;
        for (int i = 0; i < order.length; i++) {
            if (order[i].equalsIgnoreCase(preferredQuality)) {
                idx = i;
                break;
            }
        }
        preferredQuality = order[(idx + 1) % order.length];
        qualityBtn.setMessage(qualityButtonText());
    }

    private void refreshModeDependentState() {
        boolean account = mode == NeteaseSourceMode.ACCOUNT_BRIDGE;
        // 中转地址只影响远程路径；网易账号直连不读它做取链
        apiBaseField.active = !account;
        cookieField.active = account;
        qualityBtn.active = account;
        trialBtn.active = account;
        if (qrLoginBtn != null) {
            qrLoginBtn.active = true; // 扫码始终走网易账号直连
        }
    }

    private Text modeButtonText() {
        return Text.literal("方案: " + mode.getDisplayName() + "  [点击切换]");
    }

    private Text qualityButtonText() {
        return Text.literal("首选音质: " + NeteaseAudioSourceConfig.qualityDisplayName(preferredQuality));
    }

    private Text trialButtonText() {
        return Text.literal("账号模式跳过试听: " + (rejectTrial ? "是" : "否"));
    }

    private void save() {
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get().copy();
        config.setMode(mode);
        config.setApiBaseUrl(apiBaseField.getText());
        config.setPreferredQuality(preferredQuality);
        config.setRejectTrialInAccountMode(rejectTrial);

        String cookieInput = cookieField.getText() != null ? cookieField.getText().trim() : "";
        if (!cookieInput.isEmpty()) {
            config.setCookie(cookieInput);
        }
        // 留空且当前为账号模式且原本无 cookie：允许清空需特殊操作——双击清空用 "clear"
        if ("clear".equalsIgnoreCase(cookieInput) || "清除".equals(cookieInput)) {
            config.setCookie("");
        }

        if (config.isAccountBridge()) {
            if (!config.hasCookie()) {
                setStatus("已保存网易账号直连。请点「扫码登录」获取 Cookie", 0xFFFFC107);
            } else {
                setStatus("已保存网易账号直连: " + config.summarizeForUi(), 0xFF8BC34A);
            }
        } else {
            setStatus("已保存中转路径: " + config.summarizeForUi(), 0xFF8BC34A);
        }

        NeteaseAudioSourceConfig.save(config);
        cookieField.setText("");
        if (config.hasCookie()) {
            cookieField.setPlaceholder(Text.literal("已保存 Cookie（留空=不修改，输入 clear 清除）"));
        } else {
            cookieField.setPlaceholder(Text.literal("推荐扫码登录；或粘贴 MUSIC_U=..."));
        }
        refreshModeDependentState();
    }

    private void reloadFromDisk() {
        NeteaseAudioSourceConfig.reload();
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        mode = config.getMode();
        preferredQuality = config.getPreferredQuality();
        rejectTrial = config.isRejectTrialInAccountMode();
        apiBaseField.setText(config.getApiBaseUrl());
        cookieField.setText("");
        modeBtn.setMessage(modeButtonText());
        qualityBtn.setMessage(qualityButtonText());
        trialBtn.setMessage(trialButtonText());
        refreshModeDependentState();
        setStatus("已从磁盘重新加载", 0xFFB8D4FF);
    }

    private void setStatus(String message, int color) {
        this.statusMessage = message != null ? message : "";
        this.statusColor = color;
    }

    @Override
    public void close() {
        if (client != null) {
            client.setScreen(parent);
        }
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) {
            close();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        renderBackground(context, mouseX, mouseY, delta);

        int panelW = Math.min(440, width - 16);
        int panelH = 276;
        int panelX = (width - panelW) / 2;
        int panelY = height / 2 - 130;

        context.fill(panelX, panelY, panelX + panelW, panelY + panelH, 0xE018181E);
        context.drawBorder(panelX, panelY, panelW, panelH, 0xFF5A5A66);

        context.drawCenteredTextWithShadow(textRenderer, title, width / 2, panelY + 8, 0xFFE8E8EE);
        context.drawCenteredTextWithShadow(textRenderer,
                Text.literal("两套方案可随时切换 · 配置写入 config/miningqwq/netease_source_public.json"),
                width / 2, panelY + 22, 0xFF8FA0B5);

        String hint = mode == NeteaseSourceMode.ACCOUNT_BRIDGE
                ? "路径B 网易账号直连：模组内 eapi/weapi → 网易；扫码即可，无需配置中转。"
                : "路径A 远程中转：只访问下方 API；匿名 standard，不带 Cookie。";
        context.drawCenteredTextWithShadow(textRenderer, Text.literal(hint), width / 2, panelY + 36, 0xFFB8B8C7);

        if (statusMessage != null && !statusMessage.isBlank()) {
            context.drawCenteredTextWithShadow(textRenderer, Text.literal(statusMessage),
                    width / 2, panelY + panelH - 16, statusColor);
        }

        super.render(context, mouseX, mouseY, delta);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }
}
