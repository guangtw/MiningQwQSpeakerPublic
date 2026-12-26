package com.example.screen.console;

/** Horizontal navigation leaves the full width available for songs and fixtures. */
public record MusicConsoleLayout(int windowWidth, int windowHeight, int headerHeight,
        int playerBarHeight, int playerTop, int contentBottom, int queueDrawerWidth, boolean compact) {
    public static MusicConsoleLayout calculate(int width, int height, boolean queueOpen) {
        int w = Math.min(720, width - (width < 440 ? 8 : 32));
        int h = Math.min(420, height - (height < 300 ? 8 : 24));
        boolean small = w < 520 || h < 320;
        int bar = small ? 48 : 58;
        int top = h - bar;
        return new MusicConsoleLayout(w, h, small ? 30 : 40, bar, top, top - 7,
                queueOpen ? Math.min(w - 16, 276) : 0, small);
    }
}
