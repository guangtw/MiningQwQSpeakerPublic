package com.example.screen.console;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class NeteaseAccountPresentationTest {
    @Test
    public void accountLineExplainsEveryLoginState() {
        assertEquals("账号: 未使用（远程中转）",
                NeteaseAccountPresentation.accountLine(false, false, ""));
        assertEquals("账号: 未登录 · 扫码后可请求完整音质",
                NeteaseAccountPresentation.accountLine(true, false, ""));
        assertEquals("账号: 已登录 · 资料同步中",
                NeteaseAccountPresentation.accountLine(true, true, ""));
        assertEquals("账号: 广田五 · VIP",
                NeteaseAccountPresentation.accountLine(true, true, "广田五 · VIP"));
    }

    @Test
    public void unknownQualityExplainsWhetherLoginCanBeTheCause() {
        assertEquals("Hi-Res/无损",
                NeteaseAccountPresentation.qualityLabel("Hi-Res/无损", true, true));
        assertEquals("未知（未登录或回退链接）",
                NeteaseAccountPresentation.qualityLabel("未知", true, false));
        assertEquals("未知（本次链路未上报）",
                NeteaseAccountPresentation.qualityLabel("未知", true, true));
    }
}
