package com.example.screen.console;

/**
 * 网易云扫码页的纯布局计算，确保高 GUI 缩放时二维码、状态文字和按钮互不遮挡。
 */
public record NeteaseQrLoginLayout(
        Rect panel,
        Rect qr,
        Rect refreshButton,
        Rect backButton,
        int statusY,
        int hintY,
        int successY) {

    private static final int MAX_QR_SIZE = 160;

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public boolean contains(Rect other) {
            return other != null
                    && other.x >= x
                    && other.y >= y
                    && other.right() <= right()
                    && other.bottom() <= bottom();
        }
    }

    public static NeteaseQrLoginLayout calculate(int screenWidth, int screenHeight, int textureWidth,
            int textureHeight) {
        int safeWidth = Math.max(1, screenWidth);
        int safeHeight = Math.max(1, screenHeight);
        int panelWidth = Math.max(1, Math.min(380, safeWidth - 16));
        int panelHeight = Math.max(1, Math.min(280, safeHeight - 8));
        int panelX = (safeWidth - panelWidth) / 2;
        int panelY = (safeHeight - panelHeight) / 2;
        Rect panel = new Rect(panelX, panelY, panelWidth, panelHeight);

        int buttonY = panel.bottom() - 26;
        int innerX = panelX + 8;
        int innerWidth = Math.max(1, panelWidth - 16);
        int buttonGap = 8;
        int buttonWidth = Math.max(1, (innerWidth - buttonGap) / 2);
        Rect refresh = new Rect(innerX, buttonY, buttonWidth, 20);
        Rect back = new Rect(innerX + buttonWidth + buttonGap, buttonY,
                Math.max(1, innerWidth - buttonWidth - buttonGap), 20);

        int successY = buttonY - 14;
        int hintY = successY - 14;
        int statusY = hintY - 14;
        int qrY = panelY + 42;
        int availableHeight = Math.max(1, statusY - qrY - 6);
        int availableWidth = Math.max(1, panelWidth - 24);
        int qrSize = chooseQrSize(textureWidth, textureHeight,
                Math.min(availableWidth, availableHeight));
        int qrX = panelX + (panelWidth - qrSize) / 2;

        return new NeteaseQrLoginLayout(panel, new Rect(qrX, qrY, qrSize, qrSize),
                refresh, back, statusY, hintY, successY);
    }

    private static int chooseQrSize(int textureWidth, int textureHeight, int available) {
        int cap = Math.max(1, Math.min(MAX_QR_SIZE, available));
        int sourceSize = Math.min(textureWidth, textureHeight);
        if (sourceSize <= 0) {
            return cap;
        }
        if (sourceSize <= cap) {
            return sourceSize;
        }
        for (int divisor = 2; divisor <= 8; divisor++) {
            if (sourceSize % divisor != 0) {
                continue;
            }
            int candidate = sourceSize / divisor;
            if (candidate <= cap && candidate >= 96) {
                return candidate;
            }
        }
        return cap;
    }
}
