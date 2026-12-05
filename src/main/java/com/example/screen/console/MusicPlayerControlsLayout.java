package com.example.screen.console;

/** Pure geometry for the persistent player's visible controls and hit targets. */
public record MusicPlayerControlsLayout(
        Rect favorite,
        Rect previous,
        Rect playPause,
        Rect next,
        Rect queue,
        Rect progress) {

    public record Rect(int x, int y, int width, int height) {
        public int right() {
            return x + width;
        }

        public int bottom() {
            return y + height;
        }

        public int centerX() {
            return x + width / 2;
        }

        public int centerY() {
            return y + height / 2;
        }

        public boolean contains(double px, double py) {
            return px >= x && px <= right() && py >= y && py <= bottom();
        }

        public boolean intersects(Rect other) {
            return x < other.right() && right() > other.x && y < other.bottom() && bottom() > other.y;
        }
    }

    public static MusicPlayerControlsLayout calculate(
            int left,
            int playerY,
            int windowWidth,
            int playerHeight,
            boolean compact) {
        int right = left + windowWidth;
        int art = Math.max(36, playerHeight - 12);
        int metaX = left + 8 + art + 8;
        int metaWidth = compact ? 72 : 130;
        int center = left + windowWidth / 2 + (compact ? 28 : 0);
        int favoriteWidth = compact ? 38 : 58;
        int queueWidth = compact ? 58 : 68;
        int progressWidth = compact
                ? Math.min(140, windowWidth / 3)
                : Math.min(260, windowWidth / 2 - 40);

        return new MusicPlayerControlsLayout(
                new Rect(metaX + metaWidth + 4, playerY + 13, favoriteWidth, 22),
                new Rect(center - 52, playerY + 8, 24, 24),
                new Rect(center - 16, playerY + 4, 32, 32),
                new Rect(center + 28, playerY + 8, 24, 24),
                new Rect(right - queueWidth - 8, playerY + 13, queueWidth, 22),
                new Rect(center - progressWidth / 2, playerY + playerHeight - 7, progressWidth, 4));
    }
}
