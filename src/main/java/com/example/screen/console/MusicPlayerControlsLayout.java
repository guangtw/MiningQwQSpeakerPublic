package com.example.screen.console;

/** Pure geometry for the persistent player's visible controls and hit targets. */
public record MusicPlayerControlsLayout(
        Rect favorite,
        Rect previous,
        Rect playPause,
        Rect next,
        Rect mode, Rect volume, Rect queue,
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
            return px >= x && px < right() && py >= y && py < bottom();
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
        int center = left + windowWidth / 2;
        int y = playerY + (playerHeight + 4) / 2;
        int size = compact ? 20 : 26;
        int play = compact ? 28 : 34;
        int side = play / 2 + 4;
        return new MusicPlayerControlsLayout(
                new Rect(center - side - 2*size - 4, y-size/2, size, size),
                new Rect(center - side - size, y-size/2, size, size),
                new Rect(center - play/2, y-play/2, play, play),
                new Rect(center + side, y-size/2, size, size),
                new Rect(right - 3*size - 10, y-size/2, size, size),
                new Rect(right - 2*size - 8, y-size/2, size, size),
                new Rect(right - size - 6, y-size/2, size, size),
                new Rect(left + 4, playerY - 6, windowWidth - 8, 12));
    }
}
