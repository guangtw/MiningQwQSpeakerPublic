package com.example.screen.console;

import com.example.data.WorldSong;
import com.example.audio.NeteaseMusicAPI;
import com.ibm.icu.text.Transliterator;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

public final class ConsoleSongFilter {
    private final Map<WorldSong, SearchIndexEntry> index = new HashMap<>();
    public void clear() { index.clear(); }

    public List<WorldSong> filter(List<WorldSong> songs, String query) {
        var tokens = splitSearchTokens(query);
        if (tokens.isEmpty()) return songs;
        record Match(WorldSong song, int score) {}
        return songs.stream().map(song -> new Match(song, computeSearchScore(
                index.computeIfAbsent(song, s -> buildSearchIndexEntry(s.toSongInfo(), 0)), tokens)))
                .filter(m -> m.score() > 0)
                .sorted(Comparator.comparingInt(Match::score).reversed()).map(Match::song).toList();
    }

    private static final Transliterator HAN_LATIN = Transliterator.getInstance("Han-Latin");
    private static final Pattern PINYIN_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern PINYIN_LETTERS = Pattern.compile("[a-z]+");
    private static final int SEARCH_FUZZY_MIN_TOKEN_LENGTH = 4;
    private static final int SEARCH_FUZZY_MAX_FIELD_SCAN = 72;
    private int computeSearchScore(SearchIndexEntry entry, List<String> tokens) {
        if (entry == null || tokens == null || tokens.isEmpty()) {
            return 0;
        }

        int score = 0;
        for (String token : tokens) {
            int tokenScore = scoreSearchToken(entry, token);
            if (tokenScore <= 0) {
                return 0;
            }
            score += tokenScore;
        }

        if (!entry.nameRaw.isEmpty() && !tokens.isEmpty() && entry.nameRaw.equals(String.join(" ", tokens))) {
            score += 30;
        }
        if (!entry.namePinyinCompact.isEmpty() && !tokens.isEmpty() && entry.namePinyinCompact.equals(String.join("", tokens))) {
            score += 18;
        }
        score += Math.min(20, tokens.size() * 4);
        return score;
    }

    private int scoreSearchToken(SearchIndexEntry entry, String token) {
        if (token == null || token.isEmpty()) {
            return 0;
        }

        int best = 0;
        best = Math.max(best, scoreFieldMatch(entry.nameRaw, token, 180, 150, 120));
        best = Math.max(best, scoreFieldMatch(entry.artistRaw, token, 132, 108, 88));
        best = Math.max(best, scoreFieldMatch(entry.albumRaw, token, 96, 82, 68));
        best = Math.max(best, scoreFieldMatch(entry.sourceRaw, token, 58, 46, 38));
        best = Math.max(best, scoreFieldMatch(entry.songIdRaw, token, 28, 22, 18));
        best = Math.max(best, scoreFieldMatch(entry.rawJoined, token, 64, 52, 44));

        best = Math.max(best, scoreFieldMatch(entry.namePinyinCompact, token, 146, 132, 104));
        best = Math.max(best, scoreFieldMatch(entry.artistPinyinCompact, token, 110, 98, 80));
        best = Math.max(best, scoreFieldMatch(entry.albumPinyinCompact, token, 82, 72, 58));
        best = Math.max(best, scoreFieldMatch(entry.allPinyinCompact, token, 72, 64, 52));

        best = Math.max(best, scoreInitialsMatch(entry.nameInitials, token, 100, 84, 70));
        best = Math.max(best, scoreInitialsMatch(entry.artistInitials, token, 86, 74, 62));
        best = Math.max(best, scoreInitialsMatch(entry.albumInitials, token, 66, 58, 48));
        best = Math.max(best, scoreInitialsMatch(entry.allInitials, token, 58, 52, 44));

        if (token.length() >= SEARCH_FUZZY_MIN_TOKEN_LENGTH) {
            best = Math.max(best, scoreFuzzyFieldMatch(entry.nameRaw, token, 52));
            best = Math.max(best, scoreFuzzyFieldMatch(entry.artistRaw, token, 42));
            best = Math.max(best, scoreFuzzyFieldMatch(entry.namePinyinCompact, token, 48));
            best = Math.max(best, scoreFuzzyFieldMatch(entry.artistPinyinCompact, token, 38));
        }

        return best;
    }

    private int scoreFieldMatch(String field, String token, int exactScore, int prefixScore, int containsScore) {
        if (field == null || field.isEmpty() || token == null || token.isEmpty()) {
            return 0;
        }
        if (field.equals(token)) {
            return exactScore;
        }
        if (field.startsWith(token)) {
            return prefixScore;
        }
        if (field.contains(token)) {
            return containsScore;
        }
        return 0;
    }

    private int scoreInitialsMatch(String initials, String token, int prefixScore, int containsScore, int subsequenceScore) {
        if (initials == null || initials.isEmpty() || token == null || token.isEmpty()) {
            return 0;
        }
        if (initials.startsWith(token)) {
            return prefixScore;
        }
        if (initials.contains(token)) {
            return containsScore;
        }
        if (isSubsequence(token, initials)) {
            return subsequenceScore;
        }
        return 0;
    }

    private boolean isSubsequence(String token, String target) {
        if (token == null || token.isEmpty() || target == null || target.isEmpty()) {
            return false;
        }
        int ti = 0;
        for (int i = 0; i < target.length() && ti < token.length(); i++) {
            if (target.charAt(i) == token.charAt(ti)) {
                ti++;
            }
        }
        return ti == token.length();
    }

    private int scoreFuzzyFieldMatch(String field, String token, int fuzzyScore) {
        if (!isNearMatch(field, token, 1)) {
            return 0;
        }
        return fuzzyScore;
    }

    private boolean isNearMatch(String field, String token, int maxDistance) {
        if (field == null || field.isEmpty() || token == null || token.isEmpty()) {
            return false;
        }
        if (field.contains(token)) {
            return true;
        }

        int tokenLen = token.length();
        if (tokenLen == 0) {
            return false;
        }

        int minLen = Math.max(1, tokenLen - maxDistance);
        int maxLen = tokenLen + maxDistance;
        int checked = 0;
        for (int len = minLen; len <= maxLen; len++) {
            if (len > field.length()) {
                continue;
            }
            for (int start = 0; start + len <= field.length(); start++) {
                String sub = field.substring(start, start + len);
                if (Math.abs(sub.length() - tokenLen) > maxDistance) {
                    continue;
                }
                if (levenshteinDistanceWithin(sub, token, maxDistance)) {
                    return true;
                }
                checked++;
                if (checked >= SEARCH_FUZZY_MAX_FIELD_SCAN) {
                    return false;
                }
            }
        }
        return false;
    }

    private boolean levenshteinDistanceWithin(String a, String b, int maxDistance) {
        if (a == null || b == null) {
            return false;
        }
        int n = a.length();
        int m = b.length();
        if (Math.abs(n - m) > maxDistance) {
            return false;
        }

        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }

        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            int rowMin = curr[0];
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = ca == b.charAt(j - 1) ? 0 : 1;
                curr[j] = Math.min(
                        Math.min(prev[j] + 1, curr[j - 1] + 1),
                        prev[j - 1] + cost);
                if (curr[j] < rowMin) {
                    rowMin = curr[j];
                }
            }
            if (rowMin > maxDistance) {
                return false;
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }

        return prev[m] <= maxDistance;
    }

    private List<String> splitSearchTokens(String query) {
        List<String> tokens = new ArrayList<>();
        String normalized = normalizeSearchQuery(query);
        if (normalized.isEmpty()) {
            return tokens;
        }
        for (String token : normalized.split("\\s+")) {
            if (!token.isEmpty()) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private String normalizeSearchQuery(String text) {
        if (text == null) {
            return "";
        }
        String normalized = text
                .replace('　', ' ')
                .replace('\t', ' ')
                .replace('\n', ' ')
                .replace('\r', ' ')
                .trim()
                .toLowerCase(Locale.ROOT);
        return normalized.replaceAll("\\s+", " ");
    }

    private SearchIndexEntry buildSearchIndexEntry(NeteaseMusicAPI.SongInfo song, int originalIndex) {
        String name = normalizeSearchQuery(song != null ? song.name : "");
        String artist = normalizeSearchQuery(song != null ? song.artist : "");
        String album = normalizeSearchQuery(song != null ? song.album : "");
        String source = normalizeSearchQuery(detectSongSource(song));
        String songId = normalizeSearchQuery(song != null ? song.id : "");

        PinyinProjection namePinyin = buildPinyinProjection(name);
        PinyinProjection artistPinyin = buildPinyinProjection(artist);
        PinyinProjection albumPinyin = buildPinyinProjection(album);

        String rawJoined = normalizeSearchQuery(
                String.join(" ",
                        name,
                        artist,
                        album,
                        source,
                        songId));
        String allPinyinCompact = normalizeSearchQuery(
                String.join(" ",
                        namePinyin.fullCompact(),
                        artistPinyin.fullCompact(),
                        albumPinyin.fullCompact()));
        String allInitials = normalizeSearchQuery(
                String.join(" ",
                        namePinyin.initials(),
                        artistPinyin.initials(),
                        albumPinyin.initials()));

        return new SearchIndexEntry(
                song,
                originalIndex,
                name,
                artist,
                album,
                source,
                songId,
                rawJoined,
                namePinyin.fullCompact(),
                artistPinyin.fullCompact(),
                albumPinyin.fullCompact(),
                allPinyinCompact,
                namePinyin.initials(),
                artistPinyin.initials(),
                albumPinyin.initials(),
                allInitials);
    }

    private PinyinProjection buildPinyinProjection(String text) {
        if (text == null || text.isBlank()) {
            return new PinyinProjection("", "");
        }
        StringBuilder pinyin = new StringBuilder();
        StringBuilder initials = new StringBuilder();
        boolean previousWasSeparator = false;
        Set<Character> seenInitials = new HashSet<>();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) {
                if (!previousWasSeparator) {
                    pinyin.append(' ');
                    previousWasSeparator = true;
                }
                continue;
            }

            String syllable = toPinyinSyllable(c);
            if (!syllable.isEmpty()) {
                if (pinyin.length() > 0 && !previousWasSeparator) {
                    pinyin.append(' ');
                }
                pinyin.append(syllable);
                initials.append(syllable.charAt(0));
                seenInitials.add(syllable.charAt(0));
                previousWasSeparator = false;
                continue;
            }

            if (Character.isLetterOrDigit(c)) {
                char lower = Character.toLowerCase(c);
                pinyin.append(lower);
                if (!seenInitials.contains(lower)) {
                    initials.append(lower);
                }
                previousWasSeparator = false;
            } else {
                if (!previousWasSeparator) {
                    pinyin.append(' ');
                    previousWasSeparator = true;
                }
            }
        }

        String full = normalizeSearchQuery(pinyin.toString());
        String compact = full.replace(" ", "");
        return new PinyinProjection(compact, initials.toString());
    }

    private String toPinyinSyllable(char c) {
        if (!isChineseChar(c)) {
            return "";
        }
        String latin = HAN_LATIN.transliterate(String.valueOf(c)).toLowerCase(Locale.ROOT);
        String decomposed = Normalizer.normalize(latin, Normalizer.Form.NFD).replace("u\u0308", "v");
        String syllable = PINYIN_MARKS.matcher(decomposed).replaceAll("");
        return PINYIN_LETTERS.matcher(syllable).matches() ? syllable : "";
    }

    private boolean isChineseChar(char c) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(c);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS;
    }

    private record PinyinProjection(
            String fullCompact,
            String initials) {
    }

    private static final class SearchIndexEntry {
        private final NeteaseMusicAPI.SongInfo song;
        private final int originalIndex;
        private final String nameRaw;
        private final String artistRaw;
        private final String albumRaw;
        private final String sourceRaw;
        private final String songIdRaw;
        private final String rawJoined;
        private final String namePinyinCompact;
        private final String artistPinyinCompact;
        private final String albumPinyinCompact;
        private final String allPinyinCompact;
        private final String nameInitials;
        private final String artistInitials;
        private final String albumInitials;
        private final String allInitials;

        private SearchIndexEntry(
                NeteaseMusicAPI.SongInfo song,
                int originalIndex,
                String nameRaw,
                String artistRaw,
                String albumRaw,
                String sourceRaw,
                String songIdRaw,
                String rawJoined,
                String namePinyinCompact,
                String artistPinyinCompact,
                String albumPinyinCompact,
                String allPinyinCompact,
                String nameInitials,
                String artistInitials,
                String albumInitials,
                String allInitials) {
            this.song = song;
            this.originalIndex = originalIndex;
            this.nameRaw = nameRaw;
            this.artistRaw = artistRaw;
            this.albumRaw = albumRaw;
            this.sourceRaw = sourceRaw;
            this.songIdRaw = songIdRaw;
            this.rawJoined = rawJoined;
            this.namePinyinCompact = namePinyinCompact;
            this.artistPinyinCompact = artistPinyinCompact;
            this.albumPinyinCompact = albumPinyinCompact;
            this.allPinyinCompact = allPinyinCompact;
            this.nameInitials = nameInitials;
            this.artistInitials = artistInitials;
            this.albumInitials = albumInitials;
            this.allInitials = allInitials;
        }
    }

    private String detectSongSource(NeteaseMusicAPI.SongInfo song) {
        if (song == null) {
            return "未知";
        }

        if (song.id != null) {
            if (song.id.startsWith("local_")) {
                return "本地";
            }
            if (song.id.startsWith("url_")) {
                return "直链";
            }
        }

        String url = song.playUrl;
        if (url == null || url.isBlank()) {
            return "未知";
        }

        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.contains("music.163.com") || lower.contains("music.126.net") || lower.contains("163cn.tv")) {
            return "网易";
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return "网络";
        }

        return "本地";
    }
}
