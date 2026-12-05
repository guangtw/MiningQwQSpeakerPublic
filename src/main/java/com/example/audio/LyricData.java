package com.example.audio;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 歌词数据（LRC / 可选翻译行）。
 * <p>
 * 解析逻辑对齐 Mineradio 的 LRC 时间戳规则，输出供巨幕 HTML 舞台使用。
 */
public final class LyricData {
    public final String songId;
    public final String title;
    public final String artist;
    public final List<Line> lines;
    public final boolean hasTranslation;

    public LyricData(String songId, String title, String artist, List<Line> lines, boolean hasTranslation) {
        this.songId = songId != null ? songId : "";
        this.title = title != null && !title.isBlank() ? title : "未知歌曲";
        this.artist = artist != null && !artist.isBlank() ? artist : "";
        this.lines = lines != null ? List.copyOf(lines) : List.of();
        this.hasTranslation = hasTranslation;
    }

    public boolean isEmpty() {
        return lines.isEmpty();
    }

    public static LyricData empty(String songId, String title, String artist) {
        return new LyricData(songId, title, artist, List.of(), false);
    }

    public static final class Line {
        /** 行起始时间（秒） */
        public final double timeSec;
        public final String text;
        public final String translation;

        public Line(double timeSec, String text, String translation) {
            this.timeSec = Math.max(0.0, timeSec);
            this.text = text != null ? text.trim() : "";
            this.translation = translation != null ? translation.trim() : "";
        }
    }

    /**
     * 解析 LRC 文本为行列表（按时间排序；同时间多标签展开）。
     */
    public static List<Line> parseLrc(String lrcText) {
        if (lrcText == null || lrcText.isBlank()) {
            return List.of();
        }
        List<Line> out = new ArrayList<>();
        for (String row : lrcText.split("\\n")) {
            appendRow(row, out);
        }
        out.sort((a, b) -> Double.compare(a.timeSec, b.timeSec));
        return dedupeAdjacent(out);
    }

    /**
     * 将翻译 LRC 按时间对齐到主歌词行（±1.2s 容差）。
     */
    public static List<Line> attachTranslations(List<Line> primary, String tlyricText) {
        if (primary == null || primary.isEmpty()) {
            return List.of();
        }
        List<Line> translations = parseLrc(tlyricText);
        if (translations.isEmpty()) {
            return primary;
        }
        List<Line> merged = new ArrayList<>(primary.size());
        int ti = 0;
        for (Line line : primary) {
            String tr = "";
            while (ti < translations.size() && translations.get(ti).timeSec < line.timeSec - 1.2) {
                ti++;
            }
            int best = -1;
            double bestDelta = 1.25;
            for (int j = ti; j < translations.size(); j++) {
                double d = Math.abs(translations.get(j).timeSec - line.timeSec);
                if (d > 1.25) {
                    if (translations.get(j).timeSec > line.timeSec + 1.25) {
                        break;
                    }
                    continue;
                }
                if (d < bestDelta) {
                    bestDelta = d;
                    best = j;
                }
            }
            if (best >= 0) {
                tr = translations.get(best).text;
            }
            merged.add(new Line(line.timeSec, line.text, tr));
        }
        return merged;
    }

    public static LyricData fromLrc(String songId, String title, String artist, String lrc, String tlyric) {
        List<Line> primary = parseLrc(lrc);
        if (primary.isEmpty()) {
            return empty(songId, title, artist);
        }
        List<Line> withTr = attachTranslations(primary, tlyric);
        boolean hasTr = false;
        for (Line line : withTr) {
            if (line.translation != null && !line.translation.isBlank()) {
                hasTr = true;
                break;
            }
        }
        return new LyricData(songId, title, artist, withTr, hasTr);
    }

    private static void appendRow(String row, List<Line> output) {
        List<Double> starts = new ArrayList<>();
        int opening = -1;
        int textStart = 0;
        for (int i = 0; i < row.length(); i++) {
            char ch = row.charAt(i);
            if (ch == '[') {
                opening = i;
            } else if (ch == ']' && opening >= 0) {
                // Longest valid timestamp body is mm:ss.fff.
                if (i - opening <= 10) {
                    double time = timestamp(row.substring(opening + 1, i));
                    if (time >= 0) {
                        starts.add(time);
                        textStart = i + 1;
                    }
                }
                opening = -1;
            }
        }
        if (starts.isEmpty()) {
            return;
        }
        String text = row.substring(textStart).trim();
        if (!isMetaOnly(text) && !isCreditOrEmpty(text)) {
            for (double time : starts) {
                output.add(new Line(time, text, ""));
            }
        }
    }

    private static double timestamp(String tag) {
        int colon = tag.indexOf(':');
        if (colon < 1 || colon > 2) {
            return -1;
        }
        int endSeconds = colon + 1;
        while (endSeconds < tag.length() && tag.charAt(endSeconds) != '.' && tag.charAt(endSeconds) != ':') {
            endSeconds++;
        }
        int minutes = decimal(tag, 0, colon, 2);
        int seconds = decimal(tag, colon + 1, endSeconds, 2);
        if (minutes < 0 || seconds < 0) {
            return -1;
        }
        int wholeSeconds = minutes * 60 + seconds;
        if (endSeconds == tag.length()) {
            return wholeSeconds;
        }
        int digits = tag.length() - endSeconds - 1;
        int fraction = decimal(tag, endSeconds + 1, tag.length(), 3);
        if (fraction < 0) {
            return -1;
        }
        int scale = switch (digits) {
            case 1 -> 100;
            case 2 -> 10;
            default -> 1;
        };
        return wholeSeconds + fraction * scale / 1000.0;
    }

    private static int decimal(String text, int start, int end, int maxDigits) {
        if (start == end || end - start > maxDigits) {
            return -1;
        }
        int value = 0;
        for (int i = start; i < end; i++) {
            char digit = text.charAt(i);
            if (digit < '0' || digit > '9') {
                return -1;
            }
            value = value * 10 + digit - '0';
        }
        return value;
    }

    private static boolean isMetaOnly(String text) {
        String t = text.toLowerCase(Locale.ROOT);
        return t.startsWith("ti:") || t.startsWith("ar:") || t.startsWith("al:")
                || t.startsWith("by:") || t.startsWith("offset:");
    }

    private static boolean isCreditOrEmpty(String text) {
        String t = text.trim();
        if (t.isEmpty()) {
            return true;
        }
        // 过滤纯作词/作曲/编曲水印行（可选宽松）
        String lower = t.toLowerCase(Locale.ROOT);
        return lower.equals("纯音乐，请欣赏") || lower.equals("此歌曲为没有填词的纯音乐，请您欣赏");
    }

    private static List<Line> dedupeAdjacent(List<Line> lines) {
        if (lines.isEmpty()) {
            return lines;
        }
        List<Line> out = new ArrayList<>(lines.size());
        Line prev = null;
        for (Line line : lines) {
            if (prev != null
                    && Math.abs(prev.timeSec - line.timeSec) < 0.001
                    && prev.text.equals(line.text)) {
                continue;
            }
            out.add(line);
            prev = line;
        }
        return out;
    }

    public List<Line> linesView() {
        return Collections.unmodifiableList(lines);
    }
}
