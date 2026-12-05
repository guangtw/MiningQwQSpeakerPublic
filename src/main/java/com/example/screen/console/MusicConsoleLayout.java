package com.example.screen.console;

/** Pure adaptive layout calculation, kept separate from Minecraft rendering. */
public record MusicConsoleLayout(
        int windowWidth,
        int windowHeight,
        int sidebarWidth,
        int playerBarHeight,
        int playerTop,
        int contentBottom,
        int queueDrawerWidth,
        boolean compact) {

    public static MusicConsoleLayout calculate(int viewportWidth, int viewportHeight, boolean queueOpen) {
        int windowWidth = Math.max(400, Math.min(ConsoleTheme.WINDOW_W, viewportWidth - 8));
        int windowHeight = Math.max(260, Math.min(ConsoleTheme.WINDOW_H, viewportHeight - 8));
        boolean compact = windowWidth < 660 || windowHeight < 390;
        int sidebarWidth = compact ? 56 : ConsoleTheme.SIDEBAR_W;
        int playerBarHeight = compact ? 52 : 60;
        int playerTop = windowHeight - playerBarHeight;
        int contentBottom = playerTop - 6;
        int queueDrawerWidth = queueOpen && !compact ? 210 : 0;
        return new MusicConsoleLayout(windowWidth, windowHeight, sidebarWidth, playerBarHeight,
                playerTop, contentBottom, queueDrawerWidth, compact);
    }
}
