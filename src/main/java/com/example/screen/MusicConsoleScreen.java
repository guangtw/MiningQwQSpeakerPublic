package com.example.screen;

import com.ibm.icu.text.Transliterator;
import java.text.Normalizer;
import com.example.audio.AudioPlayer;
import com.example.audio.NeteaseAudioSourceConfig;
import com.example.audio.NeteaseMusicAPI;
import com.example.audio.NeteaseSourceMode;
import com.example.audio.NeteaseAccountProfile;
import com.example.audio.PlaybackQualityState;
import com.example.block.MusicConsoleBlockEntity;
import com.example.client.ConsoleUiMemory;
import com.example.client.ClientPerformanceConfig;
import com.example.client.StageBrowserHub;
import com.example.client.AlbumArtCache;
import com.example.client.StageLyricsPresenter;
import com.example.network.AddSongPacket;
import com.example.network.ConsoleControlPacket;
import com.example.network.ImportNeteasePlaylistPacket;
import com.example.network.RequestSongListPacket;
import com.example.network.WorldLibraryRequestPacket;
import com.example.network.SongListUpdatePacket;
import com.example.network.SetMasterVolumePacket;
import com.example.network.ConsoleQueueCommandPacket;
import com.example.network.ConsoleQueueStatePacket;
import com.example.network.WorldLibraryCommandPacket;
import com.example.network.WorldLibrarySnapshotPacket;
import com.example.audio.queue.PlaybackMode;
import com.example.audio.soundfield.SoundfieldEngine;
import com.example.data.WorldSong;
import com.example.screen.console.ConsoleTheme;
import com.example.screen.console.MusicConsoleLayout;
import com.example.screen.console.MusicPlayerControlsLayout;
import com.example.screen.console.MusicPlayerControlsLayout.Rect;
import com.example.screen.console.MusicPlayerPresentation;
import com.example.screen.console.NeteaseAccountPresentation;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.Element;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.ClickableWidget;
import net.minecraft.client.gui.widget.SliderWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;

import java.io.File;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/**
 * 音乐控制台 UI：左侧导航 + 右侧内容，统一 ConsoleTheme 视觉语言。
 */
public class MusicConsoleScreen extends HandledScreen<MusicConsoleScreenHandler> {

    private enum UiPage {
        PLAY,
        LIBRARY,
        SEARCH,
        IMPORT,
        STAGE,
        SOURCE
    }

    private enum LibrarySubView {
        PLAYLIST_LIST,
        PLAYLIST_SONGS
    }

    /** 歌曲列表用途：曲库本地 / 导入页在线搜索 */
    private enum SongListInteractionMode {
        LIBRARY,
        ONLINE_SEARCH
    }

    private static final Pattern DIRECT_AUDIO_URL_PATTERN = Pattern.compile(
            "^https?://.+\\.(mp3|wav|ogg|flac|aac|m4a|wma)(?:\\?.*)?$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern URL_IN_TEXT_PATTERN = Pattern.compile(
            "(https?://[^\\s]+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NETEASE_SONG_ID_HINT_PATTERN = Pattern.compile(
            "(?:[?&#]id=\\d+|/song/\\d+)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern NETEASE_PLAYLIST_HINT_PATTERN = Pattern.compile(
            "(?:/playlist|/songlist|#/playlist|#/songlist|playlist\\?id=|songlist\\?id=)",
            Pattern.CASE_INSENSITIVE);
    private static final Transliterator HAN_LATIN = Transliterator.getInstance("Han-Latin");
    private static final Pattern PINYIN_MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern PINYIN_LETTERS = Pattern.compile("[a-z]+");
    private static final int SEARCH_FUZZY_MIN_TOKEN_LENGTH = 4;
    private static final int SEARCH_FUZZY_MAX_FIELD_SCAN = 72;

    private static final int IMPORT_INPUT_MAX_LENGTH = 1024;

    private static final int GUI_WIDTH = ConsoleTheme.WINDOW_W;
    private static final int GUI_HEIGHT = ConsoleTheme.WINDOW_H;
    private static final String TIP_LINE_1 = "如有遇到音响不同步或声音奇怪的问题，可点击暂停后等待3秒后播放（如还未解决则切歌后再重放）";
    private static final String TIP_LINE_2 = "点击播放按钮之后延迟一到两秒播放是正常现象";

    // COLOR_* aliases → ConsoleTheme（供逻辑片段与列表组件编译）
    private static final int COLOR_PANEL = ConsoleTheme.PANEL;
    private static final int COLOR_PANEL_ALT = ConsoleTheme.BG_ELEVATED;
    private static final int COLOR_BORDER = ConsoleTheme.BORDER;
    private static final int COLOR_TEXT = ConsoleTheme.TEXT;
    private static final int COLOR_TEXT_DIM = ConsoleTheme.TEXT_DIM;
    private static final int COLOR_ACCENT = ConsoleTheme.ACCENT;
    private static final int COLOR_WARN = ConsoleTheme.WARN;
    private static final int COLOR_ERROR = ConsoleTheme.ERROR;
    private static final int SCROLLBAR_BG = 0x66585866; // 滚动条轨道（半透明灰）
    private static final int SCROLLBAR_THUMB = 0xCCACACBA; // 滚动条滑块（浅灰）

    private TextFieldWidget neteaseField;
    private TextFieldWidget localField;
    private TextFieldWidget renameField;
    private TextFieldWidget songSearchField;
    private SliderWidget volumeSlider;
    private ButtonWidget playLyricsBtn;
    private ButtonWidget performanceModeBtn;
    private ButtonWidget playSelectedBtn;
    private ButtonWidget renameSongBtn;
    private ButtonWidget addToQueueBtn;
    private ButtonWidget favoriteSongBtn;
    private ButtonWidget songSearchBtn;
    private ButtonWidget clearSongSearchBtn;
    private ButtonWidget deleteSongBtn;
    private ButtonWidget switchListModeBtn;
    private ButtonWidget backToPlaylistsBtn;
    private ButtonWidget enterPlaylistBtn;
    private ButtonWidget deletePlaylistBtn;
    private ButtonWidget selectAllBtn;
    private ButtonWidget neteaseImportBtn;
    private ButtonWidget localImportBtn;
    private ButtonWidget navPlayBtn;
    private ButtonWidget navLibraryBtn;
    private ButtonWidget navFavoritesBtn;
    private ButtonWidget navSearchBtn;
    private ButtonWidget navImportBtn;
    private ButtonWidget navStageBtn;
    private ButtonWidget navSourceBtn;
    private ButtonWidget stagePreviewBtn;

    // 舞台页
    private TextFieldWidget stageUrlField;
    private TextFieldWidget stageAudioField;
    private ButtonWidget stagePushBtn;
    private ButtonWidget stageLyricsBtn;
    private ButtonWidget stageTestBtn;
    private ButtonWidget stageBiliBtn;
    private ButtonWidget stageClearBtn;
    private ButtonWidget stageOutputModeBtn;
    private ButtonWidget stageDisplayModeBtn;

    // 导入页 · 在线搜索（随当前音源路径：中转 / 网易账号直连）
    private TextFieldWidget onlineSearchField;
    private ButtonWidget onlineSearchBtn;
    private ButtonWidget onlineSearchClearBtn;
    private ButtonWidget onlineSearchImportBtn;
    private ButtonWidget onlineSearchAddLibBtn;
    private ButtonWidget onlineSearchMoreBtn;
    private SongListWidget onlineSearchListWidget;

    // 音源页（双路径：自定义中转 / 网易账号直连）
    private TextFieldWidget sourceApiField;
    private TextFieldWidget sourceCookieField;
    private ButtonWidget sourceModeBtn;
    private ButtonWidget sourceQualityBtn;
    private ButtonWidget sourceTrialBtn;
    private ButtonWidget sourceQrLoginBtn;
    private ButtonWidget sourceSaveBtn;
    private ButtonWidget sourceReloadBtn;
    private NeteaseSourceMode sourceMode = NeteaseSourceMode.REMOTE_PUBLIC;
    private String sourcePreferredQuality = NeteaseAudioSourceConfig.DEFAULT_QUALITY;
    private boolean sourceRejectTrial = true;
    private String sourceStatusMessage = "";
    private int sourceStatusColor = ConsoleTheme.TEXT_DIM;

    private SongListWidget songListWidget;
    private PlaylistListWidget playlistListWidget;

    /** 曲库全量（所有已导入歌曲），按歌单过滤前的原始数据 */
    private final List<NeteaseMusicAPI.SongInfo> listSongs = new ArrayList<>();
    private final List<NeteaseMusicAPI.SongInfo> queueSongs = new ArrayList<>();
    private final List<SongListUpdatePacket.PlaylistEntry> playlistEntries = new ArrayList<>();
    private final LinkedHashSet<String> selectedSongIds = new LinkedHashSet<>();
    private boolean queueView = false;
    private boolean favoritesOnly = false;
    private LibrarySubView librarySubView = LibrarySubView.PLAYLIST_LIST;
    private String selectedPlaylistId = "";
    private int selectedPlaylistIndex = -1;
    private long lastPlaylistClickMs = 0L;
    private String lastClickedPlaylistId = "";
    private long lastSongClickMs = 0L;
    private String lastClickedSongKey = "";
    private String currentPlaylistId = "";
    private String currentPlaylistName = "";
    private static final String SINGLES_PLAYLIST_ID = "pl_imported_singles";
    private String submittedSongSearchKeyword = "";
    private boolean songSearchSubmitted = false;
    private final List<SearchIndexEntry> activeSearchIndexEntries = new ArrayList<>();
    private final List<NeteaseMusicAPI.SongInfo> activeSearchIndexSourceSnapshot = new ArrayList<>();
    private String activeSearchIndexModeKey = "";
    private boolean activeSearchIndexDirty = true;

    private String statusText = "";
    private int statusTicks = 0;
    private boolean loading = false;
    private CompletableFuture<?> importTask;

    /** 在线搜索结果（导入页），与曲库本地筛选分离 */
    private final List<NeteaseMusicAPI.SongInfo> onlineSearchResults = new ArrayList<>();
    private String onlineSearchKeyword = "";
    private int onlineSearchOffset = 0;
    private int onlineSearchTotal = 0;
    private boolean onlineSearchHasMore = false;
    private boolean onlineSearching = false;
    private CompletableFuture<?> onlineSearchTask;
    private static final int ONLINE_SEARCH_PAGE_SIZE = 20;

    private boolean progressDragging = false;
    private int progressDragMs = -1;
    private int progressBarX = 0;
    private int progressBarY = 0;
    private int progressBarWidth = 0;
    private int progressBarHeight = 0;
    private boolean queueDrawerOpen = false;

    private UiPage currentPage = UiPage.LIBRARY;

    public MusicConsoleScreen(MusicConsoleScreenHandler handler, PlayerInventory inventory, Text title) {
        super(handler, inventory, title);
        this.backgroundWidth = GUI_WIDTH;
        this.backgroundHeight = GUI_HEIGHT;
        // 音乐平台默认落在曲库，打开后立即看到自己的内容。
        this.currentPage = UiPage.LIBRARY;
    }

    @Override
    protected void init() {
        super.init();
        clearChildren();
        syncSongsFromBlockEntity();
        loadSourceConfigState();

        MusicConsoleLayout layout = MusicConsoleLayout.calculate(width, height, queueDrawerOpen);
        int guiW = layout.windowWidth();
        int guiH = layout.windowHeight();
        this.backgroundWidth = guiW;
        this.backgroundHeight = guiH;

        int left = (width - guiW) / 2;
        int top = Math.max(4, (height - guiH) / 2);

        int sideW = layout.sidebarWidth();
        int contentX = left + sideW + ConsoleTheme.PAD;
        int contentY = top + 22;
        int contentW = guiW - sideW - ConsoleTheme.PAD * 2;
        int contentBottom = top + layout.contentBottom();
        int contentH = Math.max(120, contentBottom - contentY);
        int pageX = contentX;
        int pageY = contentY + 2;
        int pageW = contentW;
        int pageH = contentH - 4;
        int pageBottom = contentY + contentH;

        // —— 侧栏导航（平台化：播放/曲库/搜索/导入/舞台/音源）——
        int navX = left + 6;
        int navW = sideW - 12;
        int navH = 18;
        int navGap = 3;
        int navY = top + 32;
        int navI = 0;

        navPlayBtn = ButtonWidget.builder(Text.literal(layout.compact() ? "播放" : "正在播放"),
                        b -> switchPage(UiPage.PLAY))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navPlayBtn);

        navLibraryBtn = ButtonWidget.builder(Text.literal("曲库"), b -> showLibraryPage(false))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navLibraryBtn);

        navFavoritesBtn = ButtonWidget.builder(Text.literal("收藏"), b -> showLibraryPage(true))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navFavoritesBtn);

        navSearchBtn = ButtonWidget.builder(Text.literal("搜索"), b -> switchPage(UiPage.SEARCH))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navSearchBtn);

        navImportBtn = ButtonWidget.builder(Text.literal("导入"), b -> switchPage(UiPage.IMPORT))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navImportBtn);

        navStageBtn = ButtonWidget.builder(Text.literal("舞台"), b -> switchPage(UiPage.STAGE))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navStageBtn);

        navSourceBtn = ButtonWidget.builder(Text.literal("音源"), b -> switchPage(UiPage.SOURCE))
                .position(navX, navY + (navH + navGap) * navI++).size(navW, navH).build();
        addDrawableChild(navSourceBtn);

        // —— 播放页 ——
        int detailsBoxH = 120;
        int volumeBoxY = pageY + detailsBoxH + 6;
        int currentVolume = getMasterVolume();
        volumeSlider = new SliderWidget(pageX + 8, volumeBoxY + 14, pageW - 16, 16,
                Text.literal("全局音量: " + currentVolume + "%"), currentVolume / 100.0) {
            @Override
            protected void updateMessage() {
                int volume = (int) Math.round(value * 100);
                setMessage(Text.literal("全局音量: " + volume + "%"));
            }

            @Override
            protected void applyValue() {
                int volume = (int) Math.round(value * 100);
                setMasterVolume(volume);
                showStatus("音量已更新");
            }
        };
        addDrawableChild(volumeSlider);

        // 音量滑块下方：歌词与本地性能模式并列，开关不写服务器/世界状态。
        int playUtilityW = (pageW - 20) / 2;
        playLyricsBtn = ButtonWidget.builder(Text.literal("一键歌词"), b -> pushCurrentLyricsToStage())
                .position(pageX + 8, volumeBoxY + 34)
                .size(playUtilityW, 18)
                .build();
        addDrawableChild(playLyricsBtn);

        performanceModeBtn = ButtonWidget.builder(performanceModeButtonText(), b -> togglePerformanceMode())
                .position(pageX + 12 + playUtilityW, volumeBoxY + 34)
                .size(playUtilityW, 18)
                .build();
        addDrawableChild(performanceModeBtn);

        // —— 曲库页 ——
        int libraryY = pageY;
        int libraryH = pageH;
        int listPaneX = pageX;
        int listPaneW = Math.max(160, (pageW - 6) * 58 / 100);
        listPaneW = Math.min(listPaneW, pageW - 140);
        int actionPaneX = listPaneX + listPaneW + 6;
        int actionPaneW = Math.max(128, pageW - listPaneW - 6);

        int listInnerX = listPaneX + 4;
        int listInnerY = libraryY + 16;
        int listInnerW = Math.max(70, listPaneW - 8);
        int listInnerH = Math.max(50, libraryH - 20);

        playlistListWidget = new PlaylistListWidget(listInnerX, listInnerY, listInnerW, listInnerH, playlistEntries);
        addDrawableChild(playlistListWidget);

        songListWidget = new SongListWidget(listInnerX, listInnerY, listInnerW, listInnerH, listSongs);
        addDrawableChild(songListWidget);

        int switchListModeBtnW = 104;
        int switchListModeBtnH = 16;
        switchListModeBtn = ButtonWidget.builder(getSwitchListModeButtonText(), b -> toggleListMode())
                .position(listPaneX + listPaneW - switchListModeBtnW - 4, libraryY)
                .size(switchListModeBtnW, switchListModeBtnH)
                .build();
        addDrawableChild(switchListModeBtn);

        backToPlaylistsBtn = ButtonWidget.builder(Text.literal("返回歌单"), b -> switchToPlaylistListView())
                .position(listPaneX + 4, libraryY)
                .size(72, switchListModeBtnH)
                .build();
        addDrawableChild(backToPlaylistsBtn);

        int actionInnerX = actionPaneX + 4;
        int actionInnerW = Math.max(70, actionPaneW - 8);
        int actionBtnH = 16;
        int actionBottomY = libraryY + libraryH - 20;
        int actionY = actionBottomY;
        int renameY = actionY - 20;
        int selectAllY = renameY - 20;
        int addQueueY = selectAllY - 20;
        int searchY = addQueueY - 20;
        int searchBtnSize = 16;
        int searchBtnGap = 2;
        int searchButtonsTotalW = searchBtnSize * 2 + searchBtnGap;
        int searchFieldW = Math.max(60, actionInnerW - searchButtonsTotalW - 4);
        int searchBtnStartX = actionInnerX + searchFieldW + 4;

        renameField = new TextFieldWidget(textRenderer, actionInnerX, renameY, actionInnerW, 16,
                Text.literal(""));
        renameField.setMaxLength(80);
        renameField.setPlaceholder(Text.literal("重命名选中歌曲"));
        addDrawableChild(renameField);

        enterPlaylistBtn = ButtonWidget.builder(Text.literal("启用歌单"), b -> openSelectedPlaylist())
                .position(actionInnerX, libraryY + 24)
                .size(actionInnerW, actionBtnH)
                .build();
        addDrawableChild(enterPlaylistBtn);

        deletePlaylistBtn = ButtonWidget.builder(Text.literal("删除歌单"), b -> deleteSelectedPlaylist())
                .position(actionInnerX, libraryY + 44)
                .size(actionInnerW, actionBtnH)
                .build();
        addDrawableChild(deletePlaylistBtn);

        selectAllBtn = ButtonWidget.builder(Text.literal("全选"), b -> selectAllSongsInCurrentPlaylist())
                .position(actionInnerX, selectAllY)
                .size(actionInnerW, actionBtnH)
                .build();
        addDrawableChild(selectAllBtn);

        int libraryActionHalf = Math.max(34, (actionInnerW - 4) / 2);
        addToQueueBtn = ButtonWidget.builder(Text.literal("加入队列"), b -> handleAddOrClearQueue())
                .position(actionInnerX, addQueueY)
                .size(libraryActionHalf, actionBtnH)
                .build();
        addDrawableChild(addToQueueBtn);

        favoriteSongBtn = ButtonWidget.builder(Text.literal("♡ 收藏"), b -> toggleSelectedFavorite())
                .position(actionInnerX + libraryActionHalf + 4, addQueueY)
                .size(actionInnerW - libraryActionHalf - 4, actionBtnH)
                .build();
        addDrawableChild(favoriteSongBtn);

        songSearchField = new TextFieldWidget(textRenderer, actionInnerX, searchY, searchFieldW, 16,
                Text.literal(""));
        songSearchField.setMaxLength(80);
        songSearchField.setPlaceholder(Text.literal("回车/⌕ 搜索"));
        songSearchField.setText(submittedSongSearchKeyword);
        songSearchField.setCursorToEnd(false);
        addDrawableChild(songSearchField);

        clearSongSearchBtn = ButtonWidget.builder(Text.literal("✕"), b -> clearSongSearch())
                .position(searchBtnStartX, searchY)
                .size(searchBtnSize, searchBtnSize)
                .build();
        addDrawableChild(clearSongSearchBtn);

        songSearchBtn = ButtonWidget.builder(Text.literal("⌕"), b -> submitSongSearch())
                .position(searchBtnStartX + searchBtnSize + searchBtnGap, searchY)
                .size(searchBtnSize, searchBtnSize)
                .build();
        addDrawableChild(songSearchBtn);

        int iconW = 20;
        int actionGap = 4;
        int playBtnW = Math.max(36, (actionInnerW - iconW - actionGap * 2) / 2);
        int renameW = Math.max(36, actionInnerW - iconW - actionGap * 2 - playBtnW);

        playSelectedBtn = ButtonWidget.builder(Text.literal("播放"), b -> handlePlaySelectedSong())
                .position(actionInnerX, actionY)
                .size(playBtnW, actionBtnH)
                .build();
        addDrawableChild(playSelectedBtn);

        renameSongBtn = ButtonWidget.builder(Text.literal("重命名"), b -> handleRenameSelectedSong())
                .position(actionInnerX + playBtnW + actionGap, actionY)
                .size(renameW, actionBtnH)
                .build();
        addDrawableChild(renameSongBtn);

        deleteSongBtn = ButtonWidget.builder(Text.literal("🗑"), b -> handleDeleteSelectedSong())
                .position(actionInnerX + playBtnW + actionGap + renameW + actionGap, actionY)
                .size(iconW, actionBtnH)
                .build();
        addDrawableChild(deleteSongBtn);

        // —— 搜索页（独立，全宽结果）——
        int searchPadX = pageX + 8;
        int searchPadW = pageW - 16;
        int onlineSearchFieldY = pageY + 16;
        int onlineSearchBtnSize = 16;
        int onlineSearchBtnGap = 2;
        int onlineSearchButtonsW = onlineSearchBtnSize * 2 + onlineSearchBtnGap;
        int onlineSearchFieldW = Math.max(80, searchPadW - onlineSearchButtonsW - 4);
        int onlineSearchBtnStartX = searchPadX + onlineSearchFieldW + 4;

        onlineSearchField = new TextFieldWidget(textRenderer, searchPadX, onlineSearchFieldY, onlineSearchFieldW, 16,
                Text.literal(""));
        onlineSearchField.setMaxLength(80);
        onlineSearchField.setPlaceholder(Text.literal("搜索歌曲 / 歌手（当前音源路径）"));
        onlineSearchField.setText(onlineSearchKeyword);
        onlineSearchField.setCursorToEnd(false);
        addDrawableChild(onlineSearchField);

        onlineSearchClearBtn = ButtonWidget.builder(Text.literal("✕"), b -> clearOnlineSearch())
                .position(onlineSearchBtnStartX, onlineSearchFieldY)
                .size(onlineSearchBtnSize, onlineSearchBtnSize)
                .build();
        addDrawableChild(onlineSearchClearBtn);

        onlineSearchBtn = ButtonWidget.builder(Text.literal("⌕"), b -> submitOnlineSearch(false))
                .position(onlineSearchBtnStartX + onlineSearchBtnSize + onlineSearchBtnGap, onlineSearchFieldY)
                .size(onlineSearchBtnSize, onlineSearchBtnSize)
                .build();
        addDrawableChild(onlineSearchBtn);

        int searchListY = onlineSearchFieldY + 20;
        int searchActionH = 18;
        int searchListH = Math.max(80, pageBottom - searchListY - searchActionH - 28);

        onlineSearchListWidget = new SongListWidget(searchPadX, searchListY, searchPadW, searchListH, onlineSearchResults);
        onlineSearchListWidget.setInteractionMode(SongListInteractionMode.ONLINE_SEARCH);
        addDrawableChild(onlineSearchListWidget);

        int searchActionY = searchListY + searchListH + 4;
        int thirdBtnW = Math.max(48, (searchPadW - 8) / 3);
        onlineSearchImportBtn = ButtonWidget.builder(Text.literal("播放"), b -> playOnlineSearchSelection())
                .position(searchPadX, searchActionY).size(thirdBtnW, 16).build();
        addDrawableChild(onlineSearchImportBtn);

        onlineSearchAddLibBtn = ButtonWidget.builder(Text.literal("加入曲库"), b -> importOnlineSearchSelection())
                .position(searchPadX + thirdBtnW + 4, searchActionY).size(thirdBtnW, 16).build();
        addDrawableChild(onlineSearchAddLibBtn);

        onlineSearchMoreBtn = ButtonWidget.builder(Text.literal("加载更多"), b -> submitOnlineSearch(true))
                .position(searchPadX + (thirdBtnW + 4) * 2, searchActionY).size(thirdBtnW, 16).build();
        addDrawableChild(onlineSearchMoreBtn);

        // —— 导入页（仅链接 / 本地，无搜索）——
        int importBtnW = 52;
        int importFieldX = pageX + 8;
        int importButtonX = pageX + pageW - importBtnW - 8;
        int importFieldW = Math.max(70, importButtonX - importFieldX - 6);
        int neteaseBoxY = pageY + 28;
        int localBoxY = neteaseBoxY + 40;

        neteaseField = new TextFieldWidget(textRenderer, importFieldX, neteaseBoxY, importFieldW, 16,
                Text.literal(""));
        neteaseField.setMaxLength(IMPORT_INPUT_MAX_LENGTH);
        neteaseField.setPlaceholder(Text.literal("网易云单曲/歌单链接或分享文案"));
        addDrawableChild(neteaseField);

        neteaseImportBtn = ButtonWidget.builder(Text.literal("导入"), b -> importNetease())
                .position(importButtonX, neteaseBoxY)
                .size(importBtnW, 16)
                .build();
        addDrawableChild(neteaseImportBtn);

        localField = new TextFieldWidget(textRenderer, importFieldX, localBoxY, importFieldW, 16,
                Text.literal(""));
        localField.setMaxLength(IMPORT_INPUT_MAX_LENGTH);
        localField.setPlaceholder(Text.literal("本地文件路径 mp3/wav/flac…"));
        addDrawableChild(localField);

        localImportBtn = ButtonWidget.builder(Text.literal("导入"), b -> importLocal())
                .position(importButtonX, localBoxY)
                .size(importBtnW, 16)
                .build();
        addDrawableChild(localImportBtn);

        // —— 音源页 ——
        int srcX = pageX + 6;
        int srcW = pageW - 12;
        int srcY = pageY + 4;

        sourceApiField = new TextFieldWidget(textRenderer, srcX, srcY, srcW, 16, Text.literal("API"));
        sourceApiField.setMaxLength(256);
        sourceApiField.setText(NeteaseAudioSourceConfig.get().getApiBaseUrl());
        sourceApiField.setPlaceholder(Text.literal("中转 API 根地址，如 http://127.0.0.1:3000"));
        addDrawableChild(sourceApiField);

        srcY += 20;
        sourceModeBtn = ButtonWidget.builder(sourceModeButtonText(), b -> cycleSourceMode())
                .position(srcX, srcY)
                .size(srcW, 18)
                .build();
        addDrawableChild(sourceModeBtn);

        srcY += 22;
        sourceQualityBtn = ButtonWidget.builder(sourceQualityButtonText(), b -> cycleSourceQuality())
                .position(srcX, srcY)
                .size(srcW, 18)
                .build();
        addDrawableChild(sourceQualityBtn);

        srcY += 22;
        sourceTrialBtn = ButtonWidget.builder(sourceTrialButtonText(), b -> {
            sourceRejectTrial = !sourceRejectTrial;
            sourceTrialBtn.setMessage(sourceTrialButtonText());
        }).position(srcX, srcY)
                .size(srcW, 18)
                .build();
        addDrawableChild(sourceTrialBtn);

        srcY += 22;
        sourceCookieField = new TextFieldWidget(textRenderer, srcX, srcY, srcW, 16, Text.literal("Cookie"));
        sourceCookieField.setMaxLength(8192);
        String existingCookie = NeteaseAudioSourceConfig.get().getCookie();
        sourceCookieField.setText("");
        if (existingCookie != null && !existingCookie.isBlank()) {
            sourceCookieField.setPlaceholder(Text.literal("已保存 Cookie（留空=不修改，输入 clear 清除）"));
        } else {
            sourceCookieField.setPlaceholder(Text.literal("粘贴 MUSIC_U=... 或完整 Cookie"));
        }
        addDrawableChild(sourceCookieField);

        srcY += 20;
        sourceQrLoginBtn = ButtonWidget.builder(Text.literal("网易扫码登录（不经中转）"), b -> openSourceQrLogin())
                .position(srcX, srcY)
                .size(srcW, 18)
                .build();
        addDrawableChild(sourceQrLoginBtn);

        srcY += 22;
        int btnW = (srcW - 6) / 2;
        sourceSaveBtn = ButtonWidget.builder(Text.literal("保存并应用"), b -> saveSourceConfig())
                .position(srcX, srcY)
                .size(btnW, 18)
                .build();
        addDrawableChild(sourceSaveBtn);

        sourceReloadBtn = ButtonWidget.builder(Text.literal("重新加载"), b -> reloadSourceConfig())
                .position(srcX + btnW + 6, srcY)
                .size(btnW, 18)
                .build();
        addDrawableChild(sourceReloadBtn);

        // —— 舞台页 ——
        int stX = pageX + 8;
        int stW = pageW - 16;
        int stY = pageY + 18;
        MusicConsoleBlockEntity stageBe = handler.getBlockEntity();

        stageUrlField = new TextFieldWidget(textRenderer, stX, stY, stW, 16, Text.literal("舞台URL"));
        stageUrlField.setMaxLength(2048);
        stageUrlField.setText(stageBe != null ? stageBe.getStageScreenUrl() : "");
        stageUrlField.setPlaceholder(Text.literal("巨幕网址，默认 https://www.bing.com"));
        addDrawableChild(stageUrlField);

        stY += 20;
        stageAudioField = new TextFieldWidget(textRenderer, stX, stY, stW, 16, Text.literal("舞台音频"));
        stageAudioField.setMaxLength(2048);
        stageAudioField.setText(stageBe != null ? stageBe.getStageAudioUrl() : "");
        stageAudioField.setPlaceholder(Text.literal("可选：音频直链（m3u8/mp3）；留空自动探测"));
        addDrawableChild(stageAudioField);

        stY += 22;
        int stBtnW = Math.max(48, (stW - 8) / 3);
        stageTestBtn = ButtonWidget.builder(Text.literal("必应"), b -> {
            if (stageUrlField != null) {
                stageUrlField.setText(StagePreviewScreen.DEFAULT_HOME);
            }
            showStatus("已填入必应首页，点「推送巨幕」或「远程操控」");
        }).position(stX, stY).size(stBtnW, 16).build();
        addDrawableChild(stageTestBtn);

        stageBiliBtn = ButtonWidget.builder(Text.literal("B站视频"), b -> {
            if (stageUrlField != null) {
                // 直接进搜索，比首页卡片墙更适合 OSR 点击
                stageUrlField.setText("https://search.bilibili.com/all?keyword=");
            }
            showStatus("已填入 B 站搜索，补全关键词后推送/远程操控");
        }).position(stX + stBtnW + 4, stY).size(stBtnW, 16).build();
        addDrawableChild(stageBiliBtn);

        stageClearBtn = ButtonWidget.builder(Text.literal("清空"), b -> {
            if (stageUrlField != null) {
                stageUrlField.setText("");
            }
            if (stageAudioField != null) {
                stageAudioField.setText("");
            }
            BlockPos cp = handler.getConsolePos();
            if (cp != null) {
                ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SET_STAGE_SCREEN_URL, "", "");
                ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SET_STAGE_AUDIO_URL, "", "");
                ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SYNC_STAGE_SCREENS);
            }
            showStatus("已清空并推送空地址");
        }).position(stX + (stBtnW + 4) * 2, stY).size(stBtnW, 16).build();
        addDrawableChild(stageClearBtn);

        stY += 20;
        int halfSt = (stW - 4) / 2;
        stageOutputModeBtn = ButtonWidget.builder(stageOutputModeLabel(), b -> {
        }).position(stX, stY).size(halfSt, 16).build();
        stageOutputModeBtn.active = false;
        addDrawableChild(stageOutputModeBtn);

        stageDisplayModeBtn = ButtonWidget.builder(stageDisplayModeLabel(), b -> {
            MusicConsoleBlockEntity be = handler.getBlockEntity();
            ScreenDisplayMode cur = be != null ? be.getScreenDisplayMode() : ScreenDisplayMode.CINEMA;
            ScreenDisplayMode next = cur == ScreenDisplayMode.CINEMA
                    ? ScreenDisplayMode.CONCERT
                    : ScreenDisplayMode.CINEMA;
            BlockPos cp = handler.getConsolePos();
            if (cp != null) {
                ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SET_SCREEN_DISPLAY_MODE, "", next.name());
            }
            if (stageDisplayModeBtn != null) {
                stageDisplayModeBtn.setMessage(Text.literal("显示: " + next.getLabel()));
            }
            showStatus("显示模式: " + next.getLabel());
        }).position(stX + halfSt + 4, stY).size(halfSt, 16).build();
        addDrawableChild(stageDisplayModeBtn);

        stY += 22;
        int halfPush = (stW - 4) / 2;
        stagePreviewBtn = ButtonWidget.builder(Text.literal("远程操控"), b -> openStagePreview())
                .position(stX, stY)
                .size(halfPush, 18)
                .build();
        addDrawableChild(stagePreviewBtn);

        stagePushBtn = ButtonWidget.builder(Text.literal("推送到巨幕"), b -> pushStageToScreens())
                .position(stX + halfPush + 4, stY)
                .size(halfPush, 18)
                .build();
        addDrawableChild(stagePushBtn);

        stY += 22;
        stageLyricsBtn = ButtonWidget.builder(Text.literal("一键歌词"), b -> pushCurrentLyricsToStage())
                .position(stX, stY)
                .size(stW, 18)
                .build();
        addDrawableChild(stageLyricsBtn);

        refreshSourceModeDependentState();
        refreshSongActionButtonsState();
        refreshPageVisibility();

        RequestSongListPacket.send(handler.getConsolePos());
        WorldLibraryRequestPacket.send(handler.getConsolePos());
    }

    private Text stageOutputModeLabel() {
        return Text.literal("音频: 自动切换");
    }

    private Text stageDisplayModeLabel() {
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        ScreenDisplayMode mode = be != null ? be.getScreenDisplayMode() : ScreenDisplayMode.CINEMA;
        return Text.literal("显示: " + mode.getLabel());
    }

    private void pushStageToScreens() {
        BlockPos cp = handler.getConsolePos();
        if (cp == null) {
            showStatus("控制台不可用");
            return;
        }
        String url = stageUrlField != null ? stageUrlField.getText() : "";
        String audio = stageAudioField != null ? stageAudioField.getText() : "";
        ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SET_STAGE_SCREEN_URL, "", url != null ? url : "");
        ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SET_STAGE_AUDIO_URL, "", audio != null ? audio : "");
        ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SYNC_STAGE_SCREENS);
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        int origins = be != null ? be.getManagedScreenOriginCount() : 0;
        int blocks = be != null ? be.getManagedScreenCount() : 0;
        if (origins <= 0) {
            showStatus("附近无屏幕，请放置 WebScreen");
        } else {
            showStatus("已推送 → " + origins + " 巨幕 / " + blocks + " 块");
        }
    }

    /**
     * 一键歌词：服务端开启 mqlyrics 短协议并广播元数据，各客户端本地渲染 HTML。
     * 切歌/暂停由服务端在播放态变化时自动再广播，保持同步。
     */
    private void pushCurrentLyricsToStage() {
        BlockPos cp = handler.getConsolePos();
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        if (cp == null || be == null) {
            showStatus("控制台不可用");
            return;
        }
        StageLyricsPresenter.requestShow(cp, this::showStatus);
        if (stageUrlField != null) {
            stageUrlField.setText(com.example.util.StageLyricsUrls.MARKER_URL);
        }
        ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SHOW_STAGE_LYRICS);
        int origins = be.getManagedScreenOriginCount();
        if (origins <= 0) {
            showStatus("已请求歌词；附近无巨幕，请放置 WebScreen");
        }
    }

    private void openStagePreview() {
        String url = stageUrlField != null ? stageUrlField.getText() : "";
        if (url == null || url.isBlank()) {
            url = StagePreviewScreen.DEFAULT_HOME;
            if (stageUrlField != null) {
                stageUrlField.setText(url);
            }
        }
        if (client != null) {
            client.setScreen(new StagePreviewScreen(this, url, adopted -> {
                if (stageUrlField != null && adopted != null && !adopted.isBlank()) {
                    stageUrlField.setText(adopted);
                    BlockPos cp = handler.getConsolePos();
                    if (cp != null) {
                        ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SET_STAGE_SCREEN_URL, "", adopted);
                        ConsoleControlPacket.send(cp, ConsoleControlPacket.Action.SYNC_STAGE_SCREENS);
                        showStatus("已实时同步舞台页: " + trim(adopted, 28));
                    }
                }
            }, handler.getConsolePos()));
        }
    }

    @Override
    public void handledScreenTick() {
        super.handledScreenTick();

        if (statusTicks > 0) {
            statusTicks--;
        }

        // 官方路径：低频刷新账号资料
        if (currentPage == UiPage.PLAY || currentPage == UiPage.SOURCE) {
            com.example.audio.NeteaseAccountProfile.refreshAsyncIfNeeded(false);
        }

        refreshSongActionButtonsState();
        refreshPageVisibility();
    }

    private void switchPage(UiPage page) {
        if (page == null || currentPage == page) {
            return;
        }

        currentPage = page;
        persistPageMemory();
        if (currentPage != UiPage.PLAY) {
            progressDragging = false;
            progressDragMs = -1;
        }
        if (currentPage == UiPage.LIBRARY) {
            librarySubView = LibrarySubView.PLAYLIST_LIST;
            queueView = false;
        }
        if (currentPage == UiPage.SOURCE) {
            loadSourceConfigState();
            applySourceConfigToWidgets();
            refreshSourceModeDependentState();
        }

        refreshVisibleLists();
        refreshSongActionButtonsState();
        refreshPageVisibility();
        showStatus("已切换到" + getPageLabel(page));
    }

    private void showLibraryPage(boolean favorites) {
        currentPage = UiPage.LIBRARY;
        favoritesOnly = favorites;
        queueView = false;
        if (favorites) {
            librarySubView = LibrarySubView.PLAYLIST_SONGS;
            selectedPlaylistId = "";
        } else {
            librarySubView = LibrarySubView.PLAYLIST_LIST;
        }
        persistPageMemory();
        refreshVisibleLists();
        refreshSongActionButtonsState();
        refreshPageVisibility();
        showStatus(favorites ? "已打开收藏" : "已打开曲库");
    }

    private void persistPageMemory() {
        try {
            BlockPos pos = handler != null ? handler.getConsolePos() : null;
            if (pos != null && currentPage != null) {
                ConsoleUiMemory.savePage(pos, currentPage.name());
            }
        } catch (Throwable ignored) {
        }
    }

    private String getPageLabel(UiPage page) {
        return switch (page) {
            case PLAY -> "播放";
            case LIBRARY -> "曲库";
            case SEARCH -> "搜索";
            case IMPORT -> "导入";
            case STAGE -> "舞台";
            case SOURCE -> "音源";
        };
    }

    private void refreshPageVisibility() {
        boolean playPage = currentPage == UiPage.PLAY;
        boolean searchPage = currentPage == UiPage.SEARCH;
        boolean importPage = currentPage == UiPage.IMPORT;
        boolean stagePage = currentPage == UiPage.STAGE;
        boolean sourcePage = currentPage == UiPage.SOURCE;

        updateNavButtons();

        setWidgetState(volumeSlider, playPage);
        setWidgetState(playLyricsBtn, playPage);
        setWidgetState(performanceModeBtn, playPage);

        setTextFieldState(neteaseField, importPage);
        setWidgetState(neteaseImportBtn, importPage);
        setTextFieldState(localField, importPage);
        setWidgetState(localImportBtn, importPage);

        setTextFieldState(stageUrlField, stagePage);
        setTextFieldState(stageAudioField, stagePage);
        setWidgetState(stagePushBtn, stagePage);
        setWidgetState(stageLyricsBtn, stagePage);
        setWidgetState(stageTestBtn, stagePage);
        setWidgetState(stageBiliBtn, stagePage);
        setWidgetState(stageClearBtn, stagePage);
        setWidgetState(stageOutputModeBtn, stagePage);
        if (stageOutputModeBtn != null) {
            stageOutputModeBtn.active = false;
        }
        setWidgetState(stageDisplayModeBtn, stagePage);
        if (stagePage) {
            if (stageOutputModeBtn != null) {
                stageOutputModeBtn.setMessage(stageOutputModeLabel());
            }
            if (stageDisplayModeBtn != null) {
                stageDisplayModeBtn.setMessage(stageDisplayModeLabel());
            }
            MusicConsoleBlockEntity be = handler.getBlockEntity();
            if (be != null && stageUrlField != null && !stageUrlField.isFocused()) {
                // 避免覆盖用户正在输入
                if (stageUrlField.getText().isEmpty() && !be.getStageScreenUrl().isEmpty()) {
                    stageUrlField.setText(be.getStageScreenUrl());
                }
            }
        }

        setTextFieldState(onlineSearchField, searchPage);
        setWidgetState(onlineSearchBtn, searchPage);
        if (onlineSearchClearBtn != null) {
            boolean hasTyped = onlineSearchField != null && !onlineSearchField.getText().trim().isEmpty();
            onlineSearchClearBtn.visible = searchPage;
            onlineSearchClearBtn.active = searchPage && (hasTyped || !onlineSearchResults.isEmpty());
        }
        boolean hasOnlineSel = onlineSearchListWidget != null
                && onlineSearchListWidget.getSelectedIndex() >= 0
                && onlineSearchListWidget.getSelectedIndex() < onlineSearchResults.size();
        if (onlineSearchImportBtn != null) {
            onlineSearchImportBtn.visible = searchPage;
            onlineSearchImportBtn.active = searchPage && hasOnlineSel && !onlineSearching;
        }
        if (onlineSearchAddLibBtn != null) {
            onlineSearchAddLibBtn.visible = searchPage;
            onlineSearchAddLibBtn.active = searchPage && hasOnlineSel && !onlineSearching;
        }
        if (onlineSearchMoreBtn != null) {
            onlineSearchMoreBtn.visible = searchPage;
            onlineSearchMoreBtn.active = searchPage && onlineSearchHasMore && !onlineSearching
                    && !onlineSearchKeyword.isBlank();
            onlineSearchMoreBtn.setMessage(Text.literal(
                    onlineSearchHasMore
                            ? ("更多 (" + onlineSearchResults.size() + "/" + Math.max(onlineSearchTotal, onlineSearchResults.size()) + ")")
                            : "没有更多"));
        }
        if (onlineSearchListWidget != null) {
            onlineSearchListWidget.visible = searchPage;
            onlineSearchListWidget.active = searchPage;
        }
        setWidgetState(stagePreviewBtn, stagePage);

        setTextFieldState(sourceApiField, sourcePage);
        setTextFieldState(sourceCookieField, sourcePage);
        setWidgetState(sourceModeBtn, sourcePage);
        setWidgetState(sourceQualityBtn, sourcePage);
        setWidgetState(sourceTrialBtn, sourcePage);
        setWidgetState(sourceQrLoginBtn, sourcePage);
        setWidgetState(sourceSaveBtn, sourcePage);
        setWidgetState(sourceReloadBtn, sourcePage);
        if (sourcePage) {
            refreshSourceModeDependentState();
        }
    }

    private void updateNavButtons() {
        if (navPlayBtn != null) {
            navPlayBtn.active = currentPage != UiPage.PLAY;
            MusicConsoleLayout layout = MusicConsoleLayout.calculate(width, height, queueDrawerOpen);
            String label = layout.compact() ? "播放" : "正在播放";
            navPlayBtn.setMessage(Text.literal(label));
        }
        if (navLibraryBtn != null) {
            navLibraryBtn.active = currentPage != UiPage.LIBRARY || favoritesOnly;
            navLibraryBtn.setMessage(Text.literal("曲库"));
        }
        if (navFavoritesBtn != null) {
            navFavoritesBtn.active = currentPage != UiPage.LIBRARY || !favoritesOnly;
            navFavoritesBtn.setMessage(Text.literal(currentPage == UiPage.LIBRARY && favoritesOnly ? "♥ 收藏" : "收藏"));
        }
        if (navSearchBtn != null) {
            navSearchBtn.active = currentPage != UiPage.SEARCH;
            navSearchBtn.setMessage(Text.literal("搜索"));
        }
        if (navImportBtn != null) {
            navImportBtn.active = currentPage != UiPage.IMPORT;
            navImportBtn.setMessage(Text.literal("导入"));
        }
        if (navStageBtn != null) {
            navStageBtn.active = currentPage != UiPage.STAGE;
            navStageBtn.setMessage(Text.literal("舞台"));
        }
        if (navSourceBtn != null) {
            navSourceBtn.active = currentPage != UiPage.SOURCE;
            navSourceBtn.setMessage(Text.literal("音源"));
        }
    }

    private void setWidgetState(ClickableWidget widget, boolean visible) {
        if (widget == null) {
            return;
        }
        widget.visible = visible;
        widget.active = visible;
    }

    private Text performanceModeButtonText() {
        return Text.literal("性能: " + ClientPerformanceConfig.mode().displayName());
    }

    private void togglePerformanceMode() {
        var next = ClientPerformanceConfig.mode().next();
        ClientPerformanceConfig.setMode(next);
        StageBrowserHub.applyPerformanceMode();
        SoundfieldEngine.get().onPerformanceModeChanged();
        if (performanceModeBtn != null) {
            performanceModeBtn.setMessage(performanceModeButtonText());
        }
        showStatus(switch (next) {
            case QUALITY -> "画质模式：完整声场预算与 1080p 巨幕";
            case BALANCED -> "平衡模式：轻度降低追踪开销，保留 5 跳与 1080p";
            case PERFORMANCE -> "性能模式：降低主线程尖峰，保留完整 DSP 与全部音箱";
            case ULTRA -> "超级性能：最低追踪预算与 720p 巨幕，DSP 仍完整";
        });
    }

    private void setTextFieldState(TextFieldWidget field, boolean visible) {
        if (field == null) {
            return;
        }
        field.visible = visible;
        field.setEditable(visible);
        if (!visible && field.isFocused()) {
            field.setFocused(false);
        }
    }

    private void loadSourceConfigState() {
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get();
        sourceMode = config.getMode();
        sourcePreferredQuality = config.getPreferredQuality();
        sourceRejectTrial = config.isRejectTrialInAccountMode();
    }

    private void applySourceConfigToWidgets() {
        if (sourceApiField != null) {
            sourceApiField.setText(NeteaseAudioSourceConfig.get().getApiBaseUrl());
        }
        if (sourceCookieField != null) {
            sourceCookieField.setText("");
            String existing = NeteaseAudioSourceConfig.get().getCookie();
            if (existing != null && !existing.isBlank()) {
                sourceCookieField.setPlaceholder(Text.literal("已保存 Cookie（留空=不修改，输入 clear 清除）"));
            } else {
                sourceCookieField.setPlaceholder(Text.literal("粘贴 MUSIC_U=... 或完整 Cookie"));
            }
        }
        if (sourceModeBtn != null) {
            sourceModeBtn.setMessage(sourceModeButtonText());
        }
        if (sourceQualityBtn != null) {
            sourceQualityBtn.setMessage(sourceQualityButtonText());
        }
        if (sourceTrialBtn != null) {
            sourceTrialBtn.setMessage(sourceTrialButtonText());
        }
    }

    private void cycleSourceMode() {
        sourceMode = sourceMode.next();
        if (sourceModeBtn != null) {
            sourceModeBtn.setMessage(sourceModeButtonText());
        }
        refreshSourceModeDependentState();
        if (sourceMode == NeteaseSourceMode.ACCOUNT_BRIDGE) {
            setSourceStatus("网易账号直连：扫码后 Cookie 只发网易，不经中转", ConsoleTheme.CYAN);
        } else {
            setSourceStatus("远程中转：使用 API 地址，永不带 Cookie", ConsoleTheme.PATH_REMOTE);
        }
    }

    private void cycleSourceQuality() {
        String[] order = {"sky", "jymaster", "hires", "lossless", "exhigh", "standard"};
        int idx = 0;
        for (int i = 0; i < order.length; i++) {
            if (order[i].equalsIgnoreCase(sourcePreferredQuality)) {
                idx = i;
                break;
            }
        }
        sourcePreferredQuality = order[(idx + 1) % order.length];
        if (sourceQualityBtn != null) {
            sourceQualityBtn.setMessage(sourceQualityButtonText());
        }
    }

    private void refreshSourceModeDependentState() {
        boolean account = sourceMode == NeteaseSourceMode.ACCOUNT_BRIDGE;
        boolean sourcePage = currentPage == UiPage.SOURCE;
        if (sourceApiField != null) {
            sourceApiField.visible = sourcePage;
            sourceApiField.active = sourcePage && !account;
            sourceApiField.setEditable(sourcePage && !account);
        }
        if (sourceCookieField != null) {
            sourceCookieField.visible = sourcePage;
            sourceCookieField.active = sourcePage && account;
            sourceCookieField.setEditable(sourcePage && account);
        }
        if (sourceQualityBtn != null) {
            sourceQualityBtn.visible = sourcePage;
            sourceQualityBtn.active = sourcePage && account;
        }
        if (sourceTrialBtn != null) {
            sourceTrialBtn.visible = sourcePage;
            sourceTrialBtn.active = sourcePage && account;
        }
        if (sourceQrLoginBtn != null) {
            sourceQrLoginBtn.visible = sourcePage;
            sourceQrLoginBtn.active = sourcePage;
        }
    }

    private Text sourceModeButtonText() {
        return Text.literal("方案: " + sourceMode.getDisplayName() + "  [切换]");
    }

    private Text sourceQualityButtonText() {
        return Text.literal("音质: " + NeteaseAudioSourceConfig.qualityDisplayName(sourcePreferredQuality));
    }

    private Text sourceTrialButtonText() {
        return Text.literal("跳过试听: " + (sourceRejectTrial ? "是" : "否"));
    }

    private void openSourceQrLogin() {
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get().copy();
        if (sourceApiField != null) {
            config.setApiBaseUrl(sourceApiField.getText());
        }
        config.setMode(NeteaseSourceMode.ACCOUNT_BRIDGE);
        NeteaseAudioSourceConfig.save(config);
        sourceMode = NeteaseSourceMode.ACCOUNT_BRIDGE;
        if (sourceModeBtn != null) {
            sourceModeBtn.setMessage(sourceModeButtonText());
        }
        refreshSourceModeDependentState();
        if (client != null) {
            client.setScreen(new NeteaseQrLoginScreen(this));
        }
    }

    private void saveSourceConfig() {
        NeteaseAudioSourceConfig config = NeteaseAudioSourceConfig.get().copy();
        config.setMode(sourceMode);
        if (sourceApiField != null) {
            config.setApiBaseUrl(sourceApiField.getText());
        }
        config.setPreferredQuality(sourcePreferredQuality);
        config.setRejectTrialInAccountMode(sourceRejectTrial);

        String cookieInput = sourceCookieField != null && sourceCookieField.getText() != null
                ? sourceCookieField.getText().trim()
                : "";
        if (!cookieInput.isEmpty()) {
            if ("clear".equalsIgnoreCase(cookieInput) || "清除".equals(cookieInput)) {
                config.setCookie("");
            } else {
                config.setCookie(cookieInput);
            }
        }

        NeteaseAudioSourceConfig.save(config);
        if (sourceCookieField != null) {
            sourceCookieField.setText("");
            if (config.hasCookie()) {
                sourceCookieField.setPlaceholder(Text.literal("已保存 Cookie（留空=不修改，输入 clear 清除）"));
            } else {
                sourceCookieField.setPlaceholder(Text.literal("推荐扫码登录；或粘贴 MUSIC_U=..."));
            }
        }
        refreshSourceModeDependentState();

        if (config.isAccountBridge()) {
            if (!config.hasCookie()) {
                com.example.audio.NeteaseAccountProfile.clear();
                setSourceStatus("已保存网易账号直连。请扫码获取 Cookie", ConsoleTheme.WARN);
                showStatus("音源已保存（待扫码）");
            } else {
                com.example.audio.NeteaseAccountProfile.refreshAsyncIfNeeded(true);
                String profile = com.example.audio.NeteaseAccountProfile.get().summaryLine();
                String status = "已保存: " + config.summarizeForUi()
                        + (profile.isBlank() ? "" : " · " + profile);
                if (NeteaseAudioSourceConfig.isLastPermissionHardenFailed()) {
                    status += " ⚠权限";
                }
                setSourceStatus(status, ConsoleTheme.ACCENT);
                showStatus("音源已保存（Cookie 已加密）");
            }
        } else {
            com.example.audio.NeteaseAccountProfile.clear();
            setSourceStatus("已保存中转: " + config.summarizeForUi(), ConsoleTheme.ACCENT);
            showStatus("音源已保存");
        }
    }

    private void reloadSourceConfig() {
        NeteaseAudioSourceConfig.reload();
        loadSourceConfigState();
        applySourceConfigToWidgets();
        refreshSourceModeDependentState();
        setSourceStatus("已从磁盘重新加载", ConsoleTheme.CYAN);
        showStatus("音源配置已重载");
    }

    private void setSourceStatus(String message, int color) {
        this.sourceStatusMessage = message != null ? message : "";
        this.sourceStatusColor = color;
    }

    private void drawSectionFrame(DrawContext ctx, int x, int y, int width, int height, String title) {
        ctx.fill(x, y, x + width, y + height, COLOR_PANEL);
        ctx.drawBorder(x, y, width, height, COLOR_BORDER);
        if (title != null && !title.isEmpty()) {
            ctx.drawText(textRenderer, Text.literal(title), x + 6, y + 4, COLOR_TEXT_DIM, false);
        }
    }

    @Override
    protected void drawBackground(DrawContext ctx, float delta, int mouseX, int mouseY) {
        int guiW = this.backgroundWidth;
        int guiH = this.backgroundHeight;

        int left = (width - guiW) / 2;
        int top = Math.max(4, (height - guiH) / 2);

        MusicConsoleLayout layout = MusicConsoleLayout.calculate(width, height, queueDrawerOpen);
        int sideW = layout.sidebarWidth();
        int contentX = left + sideW + ConsoleTheme.PAD;
        int contentY = top + 22;
        int contentW = guiW - sideW - ConsoleTheme.PAD * 2;
        int contentBottom = top + layout.contentBottom();
        int contentH = Math.max(120, contentBottom - contentY);
        int pageX = contentX;
        int pageY = contentY + 2;
        int pageW = contentW;
        int pageH = contentH - 4;
        int pageBottom = contentY + contentH;

        MusicConsoleBlockEntity be = handler.getBlockEntity();

        ConsoleTheme.fillScrim(ctx, width, height);
        ConsoleTheme.window(ctx, left, top, guiW, guiH);

        // 侧栏
        ctx.fill(left, top + 2, left + sideW, top + guiH, ConsoleTheme.SIDEBAR);
        ctx.fill(left + sideW, top + 2, left + sideW + 1, top + guiH, ConsoleTheme.BORDER_SOFT);
        ctx.drawText(textRenderer, Text.literal("控制台"), left + 10, top + 12, COLOR_TEXT_DIM, false);

        // 顶栏标题（内容区）
        String consoleTitle = getConsoleDisplayTitle();
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(consoleTitle, contentW / 2)),
                contentX, top + 8, COLOR_TEXT, false);

        // 内容底
        ctx.fill(contentX - 2, contentY, contentX + contentW + 2, contentY + contentH, COLOR_PANEL_ALT);

        if (currentPage == UiPage.PLAY) {
            int detailsBoxY = pageY;
            int detailsBoxH = 120;
            int volumeBoxY = detailsBoxY + detailsBoxH + 6;
            int volumeBoxH = 56;
            int tipsBoxY = volumeBoxY + volumeBoxH + 6;
            int tipsBoxH = Math.max(28, pageBottom - tipsBoxY - 2);

            drawSectionFrame(ctx, pageX, detailsBoxY, pageW, detailsBoxH, "正在播放");
            drawNowPlayingDetails(ctx, pageX + 8, detailsBoxY + 18, pageW - 16, detailsBoxH - 24, be);

            drawSectionFrame(ctx, pageX, volumeBoxY, pageW, volumeBoxH, "音量");

            if (tipsBoxH >= 28) {
                drawSectionFrame(ctx, pageX, tipsBoxY, pageW, tipsBoxH, "提示");
                int tipsMax = Math.max(12, (pageW - 16) / 6);
                ctx.drawText(textRenderer, Text.literal(trim(TIP_LINE_1, tipsMax)), pageX + 6, tipsBoxY + 16,
                        COLOR_TEXT_DIM, false);
                if (tipsBoxH >= 40) {
                    ctx.drawText(textRenderer, Text.literal(trim(TIP_LINE_2, tipsMax)), pageX + 6, tipsBoxY + 28,
                            COLOR_TEXT_DIM, false);
                }
            }
        } else if (currentPage == UiPage.LIBRARY) {
            int libraryY = pageY;
            int libraryH = pageH;
            int listPaneX = pageX;
            int listPaneW = Math.max(160, (pageW - 6) * 58 / 100);
            listPaneW = Math.min(listPaneW, pageW - 140);
            int actionPaneX = listPaneX + listPaneW + 6;
            int actionPaneW = Math.max(128, pageW - listPaneW - 6);

            drawSectionFrame(ctx, listPaneX, libraryY, listPaneW, libraryH,
                    favoritesOnly ? "收藏歌曲" : (librarySubView == LibrarySubView.PLAYLIST_LIST ? "歌单列表" : (queueView ? "待播放列表" : "歌曲列表")));
            drawSectionFrame(ctx, actionPaneX, libraryY, actionPaneW, libraryH,
                    librarySubView == LibrarySubView.PLAYLIST_LIST ? "歌单操作" : (queueView ? "队列操作" : "歌曲操作"));

            String hint = librarySubView == LibrarySubView.PLAYLIST_LIST
                    ? "单击选中，双击进入"
                    : (queueView ? "播放 / 移出 / 清空" : "播放 / 重命名 / 删除");
            ctx.drawText(textRenderer, Text.literal(hint), actionPaneX + 6, libraryY + 18, COLOR_TEXT_DIM, false);
            if (librarySubView == LibrarySubView.PLAYLIST_SONGS) {
                String summary = buildSearchSummaryText();
                ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(summary, actionPaneW - 12)), actionPaneX + 6,
                        libraryY + 30, COLOR_TEXT_DIM, false);
            }
        } else if (currentPage == UiPage.SEARCH) {
            NeteaseAudioSourceConfig cfg = NeteaseAudioSourceConfig.get();
            boolean account = cfg.isAccountBridge();
            int pathColor = account ? ConsoleTheme.PATH_DIRECT : ConsoleTheme.PATH_REMOTE;
            String pathLabel = account ? "网易账号直连" : "远程中转";
            drawSectionFrame(ctx, pageX, pageY, pageW, pageH, "搜索 · " + pathLabel);
            ctx.fill(pageX + pageW - 8, pageY + 2, pageX + pageW - 2, pageY + 12, pathColor);
            String searchHint;
            if (onlineSearching) {
                searchHint = "正在搜索…";
            } else if (!onlineSearchKeyword.isBlank()) {
                searchHint = "\"" + trim(onlineSearchKeyword, 12) + "\"  "
                        + onlineSearchResults.size() + "/" + Math.max(onlineSearchTotal, onlineSearchResults.size())
                        + (onlineSearchHasMore ? " · 可加载更多" : "");
            } else {
                searchHint = "输入关键词后回车 · 双击结果直接播放 · Esc 退出控制台";
            }
            ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(searchHint, pageW - 20)),
                    pageX + 8, pageY + pageH - 14, COLOR_TEXT_DIM, false);
        } else if (currentPage == UiPage.IMPORT) {
            drawSectionFrame(ctx, pageX, pageY, pageW, pageH, "导入");
            ctx.drawText(textRenderer, Text.literal("粘贴网易云链接或本地路径，导入后到曲库管理"),
                    pageX + 8, pageY + pageH - 28, COLOR_TEXT_DIM, false);
            ctx.drawText(textRenderer, Text.literal("搜歌请用侧栏「搜索」页"),
                    pageX + 8, pageY + pageH - 14, COLOR_TEXT_DIM, false);
        } else if (currentPage == UiPage.STAGE) {
            drawSectionFrame(ctx, pageX, pageY, pageW, pageH, "舞台巨幕");
            MusicConsoleBlockEntity stageBeInfo = handler.getBlockEntity();
            int origins = stageBeInfo != null ? stageBeInfo.getManagedScreenOriginCount() : 0;
            int blocks = stageBeInfo != null ? stageBeInfo.getManagedScreenCount() : 0;
            String discovery = "发现 " + origins + " 个巨幕 / " + blocks + " 块";
            ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(discovery, pageW - 16)),
                    pageX + 8, pageY + pageH - 40, ConsoleTheme.CYAN, false);
            ctx.drawText(textRenderer, Text.literal("「远程操控」= 同一浏览器（登录/静音/点击巨幕页）"),
                    pageX + 8, pageY + pageH - 28, COLOR_TEXT_DIM, false);
            ctx.drawText(textRenderer, Text.literal("采用当前页 → 推送到巨幕 · Esc 返回不断开会话"),
                    pageX + 8, pageY + pageH - 16, COLOR_TEXT_DIM, false);
        } else if (currentPage == UiPage.SOURCE) {
            drawSectionFrame(ctx, pageX, pageY, pageW, pageH, "音源双路径");

            boolean account = sourceMode == NeteaseSourceMode.ACCOUNT_BRIDGE;
            int pathColor = account ? ConsoleTheme.PATH_DIRECT : ConsoleTheme.PATH_REMOTE;
            String pathLabel = account ? "路径B · 网易账号直连" : "路径A · 自定义中转";
            ctx.drawText(textRenderer, Text.literal(pathLabel), pageX + 8, pageY + pageH - 28, pathColor, false);

            String hint = account
                    ? "Cookie 只发往网易；扫码即可，无需 Node/中转"
                    : "仅访问下方 API（匿名 standard），不带 Cookie";
            ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(hint, pageW - 16)),
                    pageX + 8, pageY + pageH - 16, COLOR_TEXT_DIM, false);

            NeteaseAudioSourceConfig cfg = NeteaseAudioSourceConfig.get();
            String accountLine = NeteaseAccountPresentation.accountLine(
                    cfg.isAccountBridge(), cfg.hasCookie(), NeteaseAccountProfile.get().summaryLine());
            int accountColor = cfg.isAccountBridge() && cfg.hasCookie()
                    ? ConsoleTheme.ACCENT
                    : (cfg.isAccountBridge() ? ConsoleTheme.WARN : ConsoleTheme.TEXT_DIM);
            ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(accountLine, pageW - 16)),
                    pageX + 8, pageY + pageH - 52, accountColor, false);

            if (sourceStatusMessage != null && !sourceStatusMessage.isBlank()) {
                ctx.drawText(textRenderer,
                        Text.literal(trimToPixelWidth(sourceStatusMessage, pageW - 16)),
                        pageX + 8, pageY + pageH - 64, sourceStatusColor, false);
            }
        }

        // 侧栏底部：音响数
        int speakers = getSpeakerCount();
        String connectedText = "音响 " + speakers;
        ctx.drawText(textRenderer, Text.literal(connectedText), left + 10, top + guiH - 16, COLOR_TEXT_DIM, false);

        String topStatusText;
        int topStatusColor;
        if (be != null && be.hasControllerConflict()) {
            topStatusText = be.getControllerConflictMessage();
            topStatusColor = COLOR_ERROR;
        } else if (loading) {
            topStatusText = "正在解析…";
            topStatusColor = COLOR_WARN;
        } else if (statusTicks > 0) {
            topStatusText = statusText;
            topStatusColor = COLOR_TEXT;
        } else {
            topStatusText = speakers > 0 ? "就绪" : "未连音响";
            topStatusColor = speakers > 0 ? COLOR_ACCENT : COLOR_WARN;
        }

        int maxStatusWidth = Math.max(60, contentW / 2);
        String statusDisplay = trimToPixelWidth(topStatusText, maxStatusWidth);
        int statusX = contentX + contentW - textRenderer.getWidth(statusDisplay);
        ctx.drawText(textRenderer, Text.literal(statusDisplay), statusX, top + 8, topStatusColor, false);

        drawPersistentPlayer(ctx, layout, left, top, guiW, guiH, be, mouseX, mouseY);
    }

    @Override
    public void render(DrawContext ctx, int mouseX, int mouseY, float delta) {
        drawBackground(ctx, delta, mouseX, mouseY);

        // 不调用 super.render，避免原版容器绘制干扰
        for (Element child : children()) {
            if (child instanceof ClickableWidget widget) {
                widget.render(ctx, mouseX, mouseY, delta);
            }
        }
        MusicConsoleLayout layout = MusicConsoleLayout.calculate(width, height, queueDrawerOpen);
        if (layout.queueDrawerWidth() > 0) {
            int left = (width - layout.windowWidth()) / 2;
            int top = Math.max(4, (height - layout.windowHeight()) / 2);
            drawQueueDrawer(ctx, layout, left, top, layout.windowWidth());
        }
    }

    private void drawPersistentPlayer(DrawContext ctx, MusicConsoleLayout layout, int left, int top,
            int guiW, int guiH, MusicConsoleBlockEntity be, int mouseX, int mouseY) {
        int y = top + layout.playerTop();
        int h = layout.playerBarHeight();
        ctx.fill(left, y, left + guiW, top + guiH, 0xFF18181C);
        ctx.fill(left, y, left + guiW, y + 1, ConsoleTheme.BORDER);

        WorldSong song = currentPlatformSong();
        int art = Math.max(36, h - 12);
        int artX = left + 8;
        int artY = y + (h - art) / 2;
        drawAlbumArt(ctx, song != null ? song.albumPic() : "", artX, artY, art);

        String songName = song != null && !song.name().isBlank() ? song.name() : currentSongName(be);
        String artist = song != null && !song.artist().isBlank() ? song.artist() : "未在播放";
        int metaX = artX + art + 8;
        int metaW = layout.compact() ? 72 : 130;
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(songName, metaW)), metaX, y + 12,
                ConsoleTheme.TEXT, false);
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(artist, metaW)), metaX, y + 26,
                ConsoleTheme.TEXT_DIM, false);

        MusicPlayerControlsLayout controls = MusicPlayerControlsLayout.calculate(
                left, y, guiW, h, layout.compact());
        boolean controlsEnabled = handler.getConsolePos() != null;
        drawPlayerButton(ctx, controls.previous(), false,
                controls.previous().contains(mouseX, mouseY), controlsEnabled);
        drawPlayerButton(ctx, controls.playPause(), true,
                controls.playPause().contains(mouseX, mouseY), controlsEnabled);
        drawPlayerButton(ctx, controls.next(), false,
                controls.next().contains(mouseX, mouseY), controlsEnabled);
        int iconColor = controlsEnabled ? ConsoleTheme.TEXT : ConsoleTheme.TEXT_MUTED;
        drawPreviousIcon(ctx, controls.previous(), iconColor);
        if (be != null && be.isPlaying()) {
            drawPauseIcon(ctx, controls.playPause(), ConsoleTheme.TEXT);
        } else {
            drawPlayIcon(ctx, controls.playPause(), ConsoleTheme.TEXT);
        }
        drawNextIcon(ctx, controls.next(), iconColor);

        boolean favorite = song != null && isFavorite(song.id());
        drawPlayerButton(ctx, controls.favorite(), false,
                controls.favorite().contains(mouseX, mouseY), controlsEnabled && song != null);
        String favoriteLabel = favorite ? (layout.compact() ? "♥" : "♥ 已收藏")
                : (layout.compact() ? "♡" : "♡ 收藏");
        ctx.drawCenteredTextWithShadow(textRenderer, favoriteLabel,
                controls.favorite().centerX(), controls.favorite().centerY() - 4,
                favorite ? ConsoleTheme.FAVORITE : ConsoleTheme.TEXT_DIM);

        List<MusicPlayerPresentation.QueueRow> queueRows = currentQueueRows();
        drawPlayerButton(ctx, controls.queue(), false,
                controls.queue().contains(mouseX, mouseY) || queueDrawerOpen, true);
        String queueLabel = "队列 " + queueRows.size();
        ctx.drawCenteredTextWithShadow(textRenderer, queueLabel,
                controls.queue().centerX(), controls.queue().centerY() - 4,
                queueDrawerOpen ? ConsoleTheme.ACCENT : ConsoleTheme.TEXT);

        int duration = resolvePlayerDurationMs(be);
        int progress = progressDragging && progressDragMs >= 0
                ? progressDragMs
                : (be != null ? be.getDisplayPlayProgress() : 0);
        Rect progressRect = controls.progress();
        progressBarX = progressRect.x();
        progressBarWidth = progressRect.width();
        progressBarY = progressRect.y();
        progressBarHeight = progressRect.height();
        ctx.fill(progressBarX, progressBarY, progressBarX + progressBarWidth,
                progressBarY + progressBarHeight, ConsoleTheme.PROGRESS_BG);
        if (duration > 0) {
            int fill = (int) Math.min(progressBarWidth, progressBarWidth * (progress / (double) duration));
            ctx.fill(progressBarX, progressBarY, progressBarX + fill,
                    progressBarY + progressBarHeight, ConsoleTheme.PROGRESS_FILL);
            int knobX = progressBarX + Math.max(0, Math.min(progressBarWidth, fill));
            ctx.fill(knobX - 1, progressBarY - 2, knobX + 2,
                    progressBarY + progressBarHeight + 2, ConsoleTheme.TEXT);
        }
        if (!layout.compact()) {
            String elapsed = formatTime(Math.max(0, progress));
            String total = duration > 0 ? formatTime(duration) : "--:--";
            ctx.drawText(textRenderer, Text.literal(elapsed), progressBarX - 34, progressBarY - 4,
                    ConsoleTheme.TEXT_DIM, false);
            ctx.drawText(textRenderer, Text.literal(total), progressBarX + progressBarWidth + 6,
                    progressBarY - 4, ConsoleTheme.TEXT_DIM, false);
        }

        if (!layout.compact()) {
            PlaybackMode mode = currentPlaybackMode();
            int rightMetaX = controls.queue().x() - 78;
            ctx.drawText(textRenderer, Text.literal(modeLabel(mode)), rightMetaX, y + 12,
                    mode == PlaybackMode.SEQUENTIAL ? ConsoleTheme.TEXT_DIM : ConsoleTheme.ACCENT, false);
            ctx.drawText(textRenderer, Text.literal("音量 " + (be != null ? be.getMasterVolume() : 0) + "%"),
                    rightMetaX, y + 27, ConsoleTheme.TEXT_DIM, false);
        }
    }

    private void drawPlayerButton(DrawContext ctx, Rect bounds, boolean primary, boolean hovered, boolean enabled) {
        int fill = !enabled
                ? ConsoleTheme.PLAYER_BUTTON_DISABLED
                : (primary
                        ? (hovered ? ConsoleTheme.PLAYER_PRIMARY_HOVER : ConsoleTheme.PLAYER_PRIMARY)
                        : (hovered ? ConsoleTheme.PLAYER_BUTTON_HOVER : ConsoleTheme.PLAYER_BUTTON));
        ctx.fill(bounds.x(), bounds.y(), bounds.right(), bounds.bottom(), fill);
        ctx.drawBorder(bounds.x(), bounds.y(), bounds.width(), bounds.height(),
                hovered && enabled ? ConsoleTheme.ACCENT : ConsoleTheme.BORDER);
    }

    private void drawPlayIcon(DrawContext ctx, Rect bounds, int color) {
        drawPixelTriangle(ctx, bounds.centerX(), bounds.centerY(), true, color);
    }

    private void drawPauseIcon(DrawContext ctx, Rect bounds, int color) {
        int x = bounds.centerX();
        int y = bounds.centerY();
        ctx.fill(x - 5, y - 6, x - 2, y + 6, color);
        ctx.fill(x + 2, y - 6, x + 5, y + 6, color);
    }

    private void drawPreviousIcon(DrawContext ctx, Rect bounds, int color) {
        int x = bounds.centerX();
        int y = bounds.centerY();
        ctx.fill(x - 6, y - 6, x - 4, y + 7, color);
        drawPixelTriangle(ctx, x + 1, y, false, color);
    }

    private void drawNextIcon(DrawContext ctx, Rect bounds, int color) {
        int x = bounds.centerX();
        int y = bounds.centerY();
        drawPixelTriangle(ctx, x - 1, y, true, color);
        ctx.fill(x + 4, y - 6, x + 6, y + 7, color);
    }

    private void drawPixelTriangle(DrawContext ctx, int centerX, int centerY, boolean right, int color) {
        for (int column = 0; column < 6; column++) {
            int height = right ? 13 - column * 2 : 3 + column * 2;
            int x = centerX - 3 + column;
            ctx.fill(x, centerY - height / 2, x + 1, centerY + (height + 1) / 2, color);
        }
    }

    private void drawQueueDrawer(DrawContext ctx, MusicConsoleLayout layout, int left, int top, int guiW) {
        List<MusicPlayerPresentation.QueueRow> rows = currentQueueRows();
        int drawerW = layout.queueDrawerWidth();
        int x = left + guiW - drawerW;
        int y = top + 22;
        int bottom = top + layout.playerTop() - 4;
        ctx.fill(x, y, left + guiW, bottom, 0xFA1D1D21);
        ctx.drawBorder(x, y, drawerW, bottom - y, ConsoleTheme.BORDER);
        ctx.drawText(textRenderer, Text.literal("播放队列"), x + 10, y + 10, ConsoleTheme.TEXT, false);
        ctx.drawText(textRenderer, Text.literal("清空后续"), x + drawerW - 58, y + 10, ConsoleTheme.TEXT_DIM, false);
        if (rows.isEmpty()) {
            ctx.drawCenteredTextWithShadow(textRenderer, "队列为空", x + drawerW / 2, y + 54, ConsoleTheme.TEXT_MUTED);
            return;
        }
        int rowY = y + 30;
        int maxRows = Math.max(1, (bottom - rowY - 4) / 25);
        for (int i = 0; i < rows.size() && i < maxRows; i++) {
            MusicPlayerPresentation.QueueRow entry = rows.get(i);
            boolean current = entry.current();
            int ry = rowY + i * 25;
            if (current) {
                ctx.fill(x + 5, ry, x + drawerW - 5, ry + 23, ConsoleTheme.ROW_SELECTED);
            }
            WorldSong song = findPlatformSong(entry.songId());
            String name = song != null && !song.name().isBlank() ? song.name() : entry.songId();
            ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(name, drawerW - 72)), x + 10, ry + 7,
                    current ? ConsoleTheme.TEXT : ConsoleTheme.TEXT_DIM, false);
            if (!current && entry.editable()) {
                ctx.drawText(textRenderer, Text.literal("↑  ↓  ×"), x + drawerW - 52, ry + 7,
                        ConsoleTheme.TEXT_MUTED, false);
            }
        }
    }

    private List<MusicPlayerPresentation.QueueRow> currentQueueRows() {
        ConsoleQueueStatePacket state = handler.getQueueState();
        return MusicPlayerPresentation.queueRows(
                state != null ? state.entries() : List.of(),
                state != null ? state.currentEntryId() : 0L,
                handler.getPlayQueue(),
                handler.getCurrentQueueIndex());
    }

    private WorldSong currentPlatformSong() {
        ConsoleQueueStatePacket queue = handler.getQueueState();
        if (queue != null) {
            for (var entry : queue.entries()) {
                if (entry.entryId() == queue.currentEntryId()) {
                    return findPlatformSong(entry.songId());
                }
            }
        }
        List<String> fallbackQueue = handler.getPlayQueue();
        int index = handler.getCurrentQueueIndex();
        if (fallbackQueue != null && index >= 0 && index < fallbackQueue.size()) {
            return findPlatformSong(fallbackQueue.get(index));
        }
        return null;
    }

    private void drawAlbumArt(DrawContext ctx, String url, int x, int y, int size) {
        ctx.fill(x, y, x + size, y + size, 0xFF2D2D33);
        AlbumArtCache.CachedTexture artwork = AlbumArtCache.getInstance().getOrLoad(url);
        if (artwork != null) {
            ctx.drawTexture(RenderLayer::getGuiTextured, artwork.id(), x, y, 0f, 0f,
                    size, size, artwork.width(), artwork.height());
            return;
        }
        ctx.fill(x + 4, y + 4, x + size - 4, y + size - 4, ConsoleTheme.ACCENT_SOFT);
        ctx.drawCenteredTextWithShadow(textRenderer, "♪", x + size / 2, y + size / 2 - 4, ConsoleTheme.TEXT_DIM);
    }

    private WorldSong findPlatformSong(String songId) {
        WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
        if (snapshot == null || songId == null) {
            return null;
        }
        for (WorldSong song : snapshot.songs()) {
            if (songId.equals(song.id())) {
                return song;
            }
        }
        return null;
    }

    private boolean isFavorite(String songId) {
        WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
        return snapshot != null && snapshot.favoriteSongIds().contains(songId);
    }

    private PlaybackMode currentPlaybackMode() {
        ConsoleQueueStatePacket queue = handler.getQueueState();
        return queue != null ? queue.mode() : PlaybackMode.REPEAT_ALL;
    }

    private String modeLabel(PlaybackMode mode) {
        return switch (mode) {
            case SEQUENTIAL -> "顺序";
            case REPEAT_ALL -> "列表循环";
            case REPEAT_ONE -> "单曲循环";
            case SHUFFLE -> "随机";
        };
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && beginProgressDrag(mouseX, mouseY)) {
            return true;
        }
        if (button == 0 && handlePersistentPlayerClick(mouseX, mouseY)) {
            return true;
        }
        if (button == 0 && handleQueueDrawerClick(mouseX, mouseY)) {
            return true;
        }

        if (currentPage == UiPage.LIBRARY
                && librarySubView == LibrarySubView.PLAYLIST_LIST
                && playlistListWidget != null
                && playlistListWidget.visible
                && playlistListWidget.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (currentPage == UiPage.LIBRARY
                && librarySubView == LibrarySubView.PLAYLIST_SONGS
                && songListWidget != null
                && songListWidget.visible
                && songListWidget.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (currentPage == UiPage.SEARCH
                && onlineSearchListWidget != null
                && onlineSearchListWidget.visible
                && onlineSearchListWidget.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (currentPage == UiPage.LIBRARY
                && librarySubView == LibrarySubView.PLAYLIST_LIST
                && playlistListWidget != null
                && playlistListWidget.visible
                && playlistListWidget.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) {
            return true;
        }
        if (currentPage == UiPage.LIBRARY
                && librarySubView == LibrarySubView.PLAYLIST_SONGS
                && songListWidget != null
                && songListWidget.visible
                && songListWidget.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) {
            return true;
        }
        if (currentPage == UiPage.SEARCH
                && onlineSearchListWidget != null
                && onlineSearchListWidget.visible
                && onlineSearchListWidget.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount)) {
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, horizontalAmount, verticalAmount);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double deltaX, double deltaY) {
        if (progressDragging && button == 0) {
            MusicConsoleBlockEntity be = handler.getBlockEntity();
            int durationMs = resolvePlayerDurationMs(be);
            if (durationMs > 0) {
                updateProgressDrag(mouseX, durationMs);
            }
            return true;
        }

        return super.mouseDragged(mouseX, mouseY, button, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (progressDragging && button == 0) {
            commitProgressSeek();
            progressDragging = false;
            return true;
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    private boolean handlePersistentPlayerClick(double mouseX, double mouseY) {
        MusicConsoleLayout layout = MusicConsoleLayout.calculate(width, height, queueDrawerOpen);
        int left = (width - layout.windowWidth()) / 2;
        int top = Math.max(4, (height - layout.windowHeight()) / 2);
        int y = top + layout.playerTop();
        if (mouseY < y || mouseY > top + layout.windowHeight()) {
            return false;
        }

        MusicPlayerControlsLayout controls = MusicPlayerControlsLayout.calculate(
                left, y, layout.windowWidth(), layout.playerBarHeight(), layout.compact());
        if (controls.queue().contains(mouseX, mouseY)) {
            if (layout.compact()) {
                queueView = true;
                librarySubView = LibrarySubView.PLAYLIST_SONGS;
                switchPage(UiPage.LIBRARY);
                refreshVisibleLists();
            } else {
                queueDrawerOpen = !queueDrawerOpen;
            }
            return true;
        }

        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            return true;
        }
        if (controls.previous().contains(mouseX, mouseY)) {
            handlePrevious();
            return true;
        }
        if (controls.playPause().contains(mouseX, mouseY)) {
            handlePlayPause();
            return true;
        }
        if (controls.next().contains(mouseX, mouseY)) {
            handleNext();
            return true;
        }

        WorldSong current = currentPlatformSong();
        if (current != null && controls.favorite().contains(mouseX, mouseY)) {
            WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
            long revision = snapshot != null ? snapshot.revision() : -1L;
            WorldLibraryCommandPacket.send(new WorldLibraryCommandPacket(
                    consolePos, WorldLibraryCommandPacket.Action.SET_FAVORITE,
                    revision, current.id(), "", !isFavorite(current.id())));
            return true;
        }

        Rect modeRect = new Rect(controls.queue().x() - 78, y + 8, 70, 30);
        if (!layout.compact() && modeRect.contains(mouseX, mouseY)) {
            PlaybackMode nextMode = switch (currentPlaybackMode()) {
                case SEQUENTIAL -> PlaybackMode.REPEAT_ALL;
                case REPEAT_ALL -> PlaybackMode.REPEAT_ONE;
                case REPEAT_ONE -> PlaybackMode.SHUFFLE;
                case SHUFFLE -> PlaybackMode.SEQUENTIAL;
            };
            ConsoleQueueCommandPacket.send(new ConsoleQueueCommandPacket(
                    consolePos, ConsoleQueueCommandPacket.Action.SET_MODE, -1L, 0L, 0,
                    "", nextMode, List.of()));
            showStatus("播放模式: " + modeLabel(nextMode));
            return true;
        }
        return mouseY >= y;
    }

    private boolean handleQueueDrawerClick(double mouseX, double mouseY) {
        MusicConsoleLayout layout = MusicConsoleLayout.calculate(width, height, queueDrawerOpen);
        if (layout.queueDrawerWidth() <= 0) {
            return false;
        }
        int left = (width - layout.windowWidth()) / 2;
        int top = Math.max(4, (height - layout.windowHeight()) / 2);
        int right = left + layout.windowWidth();
        int x = right - layout.queueDrawerWidth();
        int y = top + 22;
        int bottom = top + layout.playerTop() - 4;
        if (mouseX < x || mouseX > right || mouseY < y || mouseY > bottom) {
            return false;
        }
        ConsoleQueueStatePacket state = handler.getQueueState();
        List<MusicPlayerPresentation.QueueRow> rows = currentQueueRows();
        if (mouseY <= y + 28 && mouseX >= right - 72 && state != null) {
            ConsoleQueueCommandPacket.send(new ConsoleQueueCommandPacket(
                    handler.getConsolePos(), ConsoleQueueCommandPacket.Action.CLEAR_UP_NEXT,
                    state.revision(), 0L, 0, "", state.mode(), List.of()));
            return true;
        }
        int index = ((int) mouseY - (y + 30)) / 25;
        if (index < 0 || index >= rows.size() || mouseX < right - 58) {
            return true;
        }
        MusicPlayerPresentation.QueueRow entry = rows.get(index);
        if (!entry.editable() || entry.current() || state == null) {
            return true;
        }
        ConsoleQueueCommandPacket.Action action;
        int target = index;
        if (mouseX < right - 38) {
            action = ConsoleQueueCommandPacket.Action.MOVE_ENTRY;
            target = index - 1;
        } else if (mouseX < right - 20) {
            action = ConsoleQueueCommandPacket.Action.MOVE_ENTRY;
            target = index + 1;
        } else {
            action = ConsoleQueueCommandPacket.Action.REMOVE_ENTRY;
        }
        ConsoleQueueCommandPacket.send(new ConsoleQueueCommandPacket(
                handler.getConsolePos(), action, state.revision(), entry.entryId(), target,
                entry.songId(), state.mode(), List.of()));
        return true;
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        // 先让聚焦的文本框处理（含输入字母 e）
        Element focused = getFocused();
        if (focused != null && focused.keyPressed(keyCode, scanCode, modifiers)) {
            return true;
        }

        if (currentPage == UiPage.SEARCH
                && onlineSearchField != null
                && onlineSearchField.isFocused()
                && (keyCode == 257 || keyCode == 335)) {
            submitOnlineSearch(false);
            return true;
        }
        if (currentPage == UiPage.LIBRARY
                && librarySubView == LibrarySubView.PLAYLIST_SONGS
                && songSearchField != null
                && songSearchField.isFocused()
                && (keyCode == 257 || keyCode == 335)) {
            submitSongSearch();
            return true;
        }
        if (currentPage == UiPage.LIBRARY
                && librarySubView == LibrarySubView.PLAYLIST_SONGS
                && !queueView
                && renameField != null
                && renameField.isFocused()
                && (keyCode == 257 || keyCode == 335)) {
            handleRenameSelectedSong();
            return true;
        }

        // 屏蔽物品栏快捷键（默认 E），防止搜索时误关控制台；用 Esc 退出
        if (client != null && client.options.inventoryKey.matchesKey(keyCode, scanCode)) {
            return true;
        }
        if (keyCode == org.lwjgl.glfw.GLFW.GLFW_KEY_E) {
            return true;
        }

        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private void submitOnlineSearch(boolean loadMore) {
        String keyword = onlineSearchField != null ? onlineSearchField.getText() : "";
        keyword = keyword != null ? keyword.trim() : "";
        if (keyword.isEmpty()) {
            showStatus("请输入搜索关键词");
            return;
        }
        if (onlineSearching) {
            showStatus("搜索进行中…");
            return;
        }
        if (loadMore && !onlineSearchHasMore) {
            showStatus("没有更多结果");
            return;
        }

        if (!loadMore) {
            onlineSearchKeyword = keyword;
            onlineSearchOffset = 0;
            onlineSearchResults.clear();
            onlineSearchTotal = 0;
            onlineSearchHasMore = false;
            if (onlineSearchListWidget != null) {
                onlineSearchListWidget.updateSongs(onlineSearchResults);
            }
        } else if (!keyword.equals(onlineSearchKeyword) && !onlineSearchKeyword.isBlank()) {
            // 加载更多沿用上次关键词
            keyword = onlineSearchKeyword;
            if (onlineSearchField != null) {
                onlineSearchField.setText(keyword);
            }
        } else {
            onlineSearchKeyword = keyword;
        }

        final String query = onlineSearchKeyword;
        final int offset = loadMore ? onlineSearchOffset : 0;
        final boolean append = loadMore;
        NeteaseSourceMode mode = NeteaseAudioSourceConfig.get().getMode();
        String pathHint = mode == NeteaseSourceMode.ACCOUNT_BRIDGE ? "网易账号直连" : "中转API";

        onlineSearching = true;
        loading = true;
        showStatus("搜索中 (" + pathHint + ")…");

        if (onlineSearchTask != null && !onlineSearchTask.isDone()) {
            onlineSearchTask.cancel(true);
        }

        onlineSearchTask = NeteaseMusicAPI.searchSongsAsync(query, ONLINE_SEARCH_PAGE_SIZE, offset)
                .orTimeout(20, TimeUnit.SECONDS)
                .whenComplete((result, error) -> {
                    if (client == null) {
                        onlineSearching = false;
                        loading = false;
                        return;
                    }
                    client.execute(() -> {
                        onlineSearching = false;
                        loading = false;
                        onlineSearchTask = null;
                        if (error != null) {
                            Throwable cause = unwrap(error);
                            if (cause instanceof CancellationException) {
                                showStatus("搜索已取消");
                                return;
                            }
                            String msg = cause != null && cause.getMessage() != null
                                    ? cause.getMessage()
                                    : "搜索失败";
                            showStatus(trim("搜索失败: " + msg.replace('\n', ' '), 28));
                            return;
                        }
                        if (result == null) {
                            showStatus("搜索无结果");
                            return;
                        }
                        if (!append) {
                            onlineSearchResults.clear();
                        }
                        if (result.songs != null) {
                            for (NeteaseMusicAPI.SongInfo song : result.songs) {
                                if (song == null || song.id == null || song.id.isBlank()) {
                                    continue;
                                }
                                boolean exists = false;
                                for (NeteaseMusicAPI.SongInfo existing : onlineSearchResults) {
                                    if (song.id.equals(existing.id)) {
                                        exists = true;
                                        break;
                                    }
                                }
                                if (!exists) {
                                    onlineSearchResults.add(song);
                                }
                            }
                        }
                        onlineSearchTotal = Math.max(result.totalCount, onlineSearchResults.size());
                        onlineSearchOffset = onlineSearchResults.size();
                        onlineSearchHasMore = result.hasMore
                                && onlineSearchResults.size() < Math.max(result.totalCount, onlineSearchResults.size() + 1);
                        // 本页不足一页则没有更多
                        if (result.songs == null || result.songs.size() < ONLINE_SEARCH_PAGE_SIZE) {
                            onlineSearchHasMore = false;
                        }
                        if (onlineSearchListWidget != null) {
                            onlineSearchListWidget.updateSongs(onlineSearchResults);
                        }
                        if (onlineSearchResults.isEmpty()) {
                            showStatus("无结果: " + trim(query, 12) + " [" + pathHint + "]");
                        } else {
                            showStatus("找到 " + onlineSearchResults.size()
                                    + (onlineSearchTotal > onlineSearchResults.size()
                                    ? "/" + onlineSearchTotal : "")
                                    + " 首 [" + pathHint + "]");
                        }
                    });
                });
    }

    private void clearOnlineSearch() {
        if (onlineSearchTask != null && !onlineSearchTask.isDone()) {
            onlineSearchTask.cancel(true);
        }
        onlineSearchTask = null;
        onlineSearching = false;
        onlineSearchKeyword = "";
        onlineSearchOffset = 0;
        onlineSearchTotal = 0;
        onlineSearchHasMore = false;
        onlineSearchResults.clear();
        if (onlineSearchField != null) {
            onlineSearchField.setText("");
        }
        if (onlineSearchListWidget != null) {
            onlineSearchListWidget.updateSongs(onlineSearchResults);
        }
        showStatus("已清空搜索结果");
    }

    private NeteaseMusicAPI.SongInfo getSelectedOnlineSearchSong() {
        if (onlineSearchListWidget == null) {
            return null;
        }
        int idx = onlineSearchListWidget.getSelectedIndex();
        if (idx < 0 || idx >= onlineSearchResults.size()) {
            return null;
        }
        return onlineSearchResults.get(idx);
    }

    /** 搜索结果一键播放（自动入库 + 立即开播） */
    private void playOnlineSearchSelection() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        NeteaseMusicAPI.SongInfo song = getSelectedOnlineSearchSong();
        if (song == null || song.id == null || song.id.isBlank()) {
            showStatus("请选择一首搜索结果");
            return;
        }
        if (song.playUrl == null || song.playUrl.isBlank()
                || song.playUrl.contains("music.126.net")
                || song.playUrl.contains("jdymusic")) {
            song.playUrl = NeteaseMusicAPI.buildOuterPlayUrl(song.id);
        }
        int selectedIndex = onlineSearchListWidget != null ? onlineSearchListWidget.getSelectedIndex() : 0;
        ConsoleQueueCommandPacket.send(ConsoleQueueCommandPacket.playContext(
                consolePos, toWorldSongs(onlineSearchResults), selectedIndex));
        showStatus("正在播放: " + trim(song.getDisplayName(), 16));
    }

    private void importOnlineSearchSelection() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        NeteaseMusicAPI.SongInfo song = getSelectedOnlineSearchSong();
        if (song == null || song.id == null || song.id.isBlank()) {
            showStatus("请选择一首搜索结果");
            return;
        }
        if (song.playUrl == null || song.playUrl.isBlank()
                || song.playUrl.contains("music.126.net")
                || song.playUrl.contains("jdymusic")) {
            song.playUrl = NeteaseMusicAPI.buildOuterPlayUrl(song.id);
        }
        AddSongPacket.send(consolePos, song, false);
        showStatus("已加入曲库: " + trim(song.getDisplayName(), 16));
    }

    private void submitSongSearch() {
        String keyword = songSearchField != null ? songSearchField.getText() : "";
        submittedSongSearchKeyword = normalizeSearchQuery(keyword);
        songSearchSubmitted = !submittedSongSearchKeyword.isEmpty();
        if (songSearchField != null && !submittedSongSearchKeyword.equals(songSearchField.getText())) {
            songSearchField.setText(submittedSongSearchKeyword);
            songSearchField.setCursorToEnd(false);
        }
        refreshVisibleSongList();
        refreshSongActionButtonsState();
        if (!songSearchSubmitted) {
            showStatus("已清空搜索");
            return;
        }

        int resultCount = getActiveSongList().size();
        int totalCount = getRawActiveSongList().size();
        if (resultCount <= 0) {
            showStatus("无结果: " + trim(submittedSongSearchKeyword, 12));
        } else {
            showStatus("已搜索: " + trim(submittedSongSearchKeyword, 12) + " (" + resultCount + "/" + totalCount + ")");
        }
    }

    private void clearSongSearch() {
        submittedSongSearchKeyword = "";
        songSearchSubmitted = false;
        if (songSearchField != null) {
            songSearchField.setText("");
        }
        refreshVisibleSongList();
        refreshSongActionButtonsState();
        showStatus("已取消搜索筛选");
    }

    private void drawNowPlayingDetails(DrawContext ctx, int x, int y, int maxWidth, int maxHeight,
            MusicConsoleBlockEntity be) {
        WorldSong song = currentPlatformSong();
        int artSize = Math.max(48, Math.min(72, maxHeight));
        drawAlbumArt(ctx, song != null ? song.albumPic() : "", x, y, artSize);
        int metaX = x + artSize + 12;
        int metaWidth = Math.max(48, maxWidth - artSize - 12);
        String songName = song != null && !song.name().isBlank() ? song.name() : currentSongName(be);
        String artist = song != null && !song.artist().isBlank() ? song.artist() : "未知歌手";
        String album = song != null && !song.album().isBlank() ? song.album() : "未知专辑";
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(songName, metaWidth)),
                metaX, y + 2, COLOR_TEXT, false);
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(artist, metaWidth)),
                metaX, y + 18, COLOR_TEXT_DIM, false);
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth("专辑 · " + album, metaWidth)),
                metaX, y + 32, ConsoleTheme.TEXT_MUTED, false);

        if (be == null) {
            if (handler.isRemoteControl()) {
                ctx.drawText(textRenderer, Text.literal("远程控制中 · 目标区块未加载"),
                        metaX, y + 48, COLOR_ACCENT, false);
            } else {
                ctx.drawText(textRenderer, Text.literal("控制台离线"), metaX, y + 48, COLOR_WARN, false);
            }
            return;
        }

        boolean buffering = be.isInSyncWindow();
        boolean conflict = be.hasControllerConflict();
        boolean loading = be.isLoadingSong();
        String state = conflict
                ? "冲突"
                : (loading
                        ? "加载中"
                        : (buffering
                                ? "缓冲中"
                                : (be.isPlaying() ? "播放中" : (be.canResumePlayback() ? "已暂停" : "待机"))));
        int stateColor = conflict
                ? COLOR_ERROR
                : (loading || buffering
                        ? COLOR_WARN
                        : (be.isPlaying() ? COLOR_ACCENT : (be.canResumePlayback() ? COLOR_WARN : COLOR_TEXT_DIM)));
        int durationMs = resolvePlayerDurationMs(be);
        int liveProgressMs = be.getDisplayPlayProgress();
        int progressMs = (progressDragging && progressDragMs >= 0) ? progressDragMs : liveProgressMs;
        NeteaseAudioSourceConfig cfg = NeteaseAudioSourceConfig.get();
        String quality = NeteaseAccountPresentation.qualityLabel(
                PlaybackQualityState.getDisplay(), cfg.isAccountBridge(), cfg.hasCookie());
        String stateLine = "状态: " + state + " · 音质 " + quality;
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(stateLine, metaWidth)),
                metaX, y + 48, stateColor, false);
        String accountLine = NeteaseAccountPresentation.accountLine(
                cfg.isAccountBridge(), cfg.hasCookie(), NeteaseAccountProfile.get().summaryLine());
        int accountColor = cfg.isAccountBridge() && cfg.hasCookie()
                ? ConsoleTheme.ACCENT
                : (cfg.isAccountBridge() ? ConsoleTheme.WARN : COLOR_TEXT_DIM);
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(accountLine, metaWidth)),
                metaX, y + 64, accountColor, false);
        String timeAndSpeakers = formatProgressText(progressMs, durationMs)
                + " · 音响 " + be.getTotalSpeakerCount();
        ctx.drawText(textRenderer, Text.literal(trimToPixelWidth(timeAndSpeakers, metaWidth)),
                metaX, y + 80, COLOR_TEXT_DIM, false);
    }

    private void importNetease() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        String url = neteaseField != null ? neteaseField.getText().trim() : "";
        if (url.isEmpty()) {
            showStatus("请输入网易云链接");
            return;
        }

        if (loading && importTask != null && !importTask.isDone()) {
            importTask.cancel(true);
            showStatus("已取消上次解析，重新尝试");
        }

        if (looksLikeNeteasePlaylistInput(url)) {
            loading = true;
            ImportNeteasePlaylistPacket.send(consolePos, url);
            if (neteaseField != null) {
                neteaseField.setText("");
            }
            showStatus("已提交歌单导入请求");
            return;
        }

        NeteaseMusicAPI.SongInfo directSong = tryBuildDirectAudioSong(url);
        if (directSong != null) {
            loading = true;
            showStatus("直链检测中...");

            CompletableFuture<Long> directDurationTask = NeteaseMusicAPI.probeAudioDurationAsync(directSong.playUrl)
                    .orTimeout(10, TimeUnit.SECONDS);
            importTask = directDurationTask;

            directDurationTask.whenComplete((duration, error) -> {
                if (client == null) {
                    loading = false;
                    return;
                }

                client.execute(() -> {
                    loading = false;
                    importTask = null;

                    if (error != null) {
                        Throwable cause = unwrap(error);
                        if (cause instanceof CancellationException) {
                            showStatus("解析已取消");
                            return;
                        }
                        if (isExpiredDirectLinkError(cause)) {
                            showStatus("链接已失效");
                            return;
                        }
                        if (cause instanceof TimeoutException) {
                            showStatus("时长探测超时，按未知时长导入");
                        } else {
                            showStatus("时长探测失败，按未知时长导入");
                        }
                    } else if (duration != null && duration > 0) {
                        directSong.duration = duration;
                    }

                    AddSongPacket.send(consolePos, directSong);
                    if (neteaseField != null) {
                        neteaseField.setText("");
                    }

                    if (directSong.duration > 0) {
                        int ms = (int) Math.min(Integer.MAX_VALUE, directSong.duration);
                        showStatus("直链已导入，时长 " + formatTime(ms));
                    } else {
                        showStatus("直链已导入，时长未知");
                    }
                });
            });
            return;
        }

        loading = true;
        showStatus("开始解析");

        CompletableFuture<NeteaseMusicAPI.SongInfo> neteaseTask = NeteaseMusicAPI.validateAndFetchSongAsync(url)
                .orTimeout(20, TimeUnit.SECONDS);
        importTask = neteaseTask;

        neteaseTask.whenComplete((info, error) -> {
            if (client == null) {
                loading = false;
                return;
            }

            client.execute(() -> {
                loading = false;
                importTask = null;

                if (error != null) {
                    Throwable cause = unwrap(error);
                    showStatus(buildImportErrorMessage(cause));
                    return;
                }

                if (info == null) {
                    showStatus("链接无效");
                    return;
                }

                AddSongPacket.send(consolePos, info);
                if (neteaseField != null) {
                    neteaseField.setText("");
                }
                showStatus("已发送，等待同步");
            });
        });
    }

    private void importLocal() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        String path = localField != null ? localField.getText().trim() : "";
        if (path.isEmpty()) {
            showStatus("请输入本地路径");
            return;
        }

        String lower = path.toLowerCase();
        if (!lower.endsWith(".mp3") && !lower.endsWith(".wav") && !lower.endsWith(".ogg")
                && !lower.endsWith(".flac") && !lower.endsWith(".aac") && !lower.endsWith(".m4a")) {
            showStatus("仅支持 MP3/WAV/OGG/FLAC/AAC/M4A");
            return;
        }

        NeteaseMusicAPI.SongInfo info = new NeteaseMusicAPI.SongInfo();
        info.id = "local_" + System.currentTimeMillis();
        info.name = new File(path).getName();
        info.artist = "本地文件";
        info.album = "";
        info.playUrl = path;
        info.duration = 0;

        AddSongPacket.send(consolePos, info);
        if (localField != null) {
            localField.setText("");
        }
        showStatus("已发送，等待同步");
    }

    private void handlePlayPause() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            return;
        }
        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.TOGGLE_PLAY_PAUSE);
        showStatus("控制指令已发送");
    }

    private void handleNext() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            return;
        }
        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.NEXT);
        showStatus("下一首");
    }

    private void handlePrevious() {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            return;
        }
        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.PREVIOUS);
        showStatus("上一首");
    }

    private void onSelectSong(int index) {
        List<NeteaseMusicAPI.SongInfo> activeSongs = getActiveSongList();
        if (index < 0 || index >= activeSongs.size()) {
            return;
        }

        NeteaseMusicAPI.SongInfo song = activeSongs.get(index);
        if (!queueView && song != null && song.id != null && !song.id.isBlank()) {
            selectedSongIds.clear();
            selectedSongIds.add(song.id);
        }
        if (!queueView && renameField != null) {
            renameField.setText(song.name != null ? song.name : "");
            renameField.setCursorToEnd(false);
        }
        showStatus("已选中: " + trim(song.name != null ? song.name : "未知歌曲", 10));
        refreshSongActionButtonsState();
    }

    private void handlePlaySelectedSong() {
        if (songListWidget == null) {
            return;
        }

        if (queueView) {
            handlePlaySelectedFromQueue();
            return;
        }

        NeteaseMusicAPI.SongInfo song = getSelectedSongFromVisibleList();
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        if (song == null) {
            showStatus("请先选择歌曲");
            return;
        }

        if (song == null || song.id == null || song.id.isBlank()) {
            showStatus("歌曲数据无效");
            return;
        }

        List<NeteaseMusicAPI.SongInfo> visibleSongs = getActiveSongList();
        int selectedIndex = Math.max(0, visibleSongs.indexOf(song));
        ConsoleQueueCommandPacket.send(ConsoleQueueCommandPacket.playContext(
                consolePos, toWorldSongs(visibleSongs), selectedIndex));
        showStatus("正在播放: " + trim(song.name != null ? song.name : "未知歌曲", 10));
    }

    private void handlePlaySelectedFromQueue() {
        if (songListWidget == null) {
            return;
        }

        NeteaseMusicAPI.SongInfo song = getSelectedSongFromVisibleList();
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        if (song == null) {
            showStatus("请先选择待播歌曲");
            return;
        }

        if (song == null || song.id == null || song.id.isBlank()) {
            showStatus("队列歌曲数据无效");
            return;
        }

        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.PLAY_SONG, song.id);
        showStatus("队列播放: " + trim(song.name != null ? song.name : "未知歌曲", 10));
    }

    private void handleRenameSelectedSong() {
        if (songListWidget == null) {
            return;
        }

        if (queueView) {
            handleRemoveQueueSelected();
            return;
        }

        if (selectedSongIds.size() > 1) {
            showStatus("重命名仅支持单首，请先单选");
            return;
        }
        NeteaseMusicAPI.SongInfo song = getSelectedSongFromVisibleList();
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        if (song == null) {
            showStatus("请先选择歌曲");
            return;
        }

        if (song == null || song.id == null || song.id.isBlank()) {
            showStatus("歌曲数据无效");
            return;
        }

        String newName = renameField != null ? renameField.getText().trim() : "";
        if (newName.isEmpty()) {
            showStatus("请输入新名称");
            return;
        }

        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.RENAME_SONG, song.id, newName);
        showStatus("重命名请求已发送");
    }

    private void handleAddOrClearQueue() {
        if (songListWidget == null) {
            return;
        }

        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        if (queueView) {
            ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.CLEAR_QUEUE);
            showStatus("清空队列请求已发送");
            return;
        }

        if (!selectedSongIds.isEmpty()) {
            int added = 0;
            for (String id : selectedSongIds) {
                if (id == null || id.isBlank()) {
                    continue;
                }
                ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.ADD_TO_QUEUE, id);
                added++;
            }
            if (added > 0) {
                showStatus(added > 1 ? ("已加入队列 " + added + " 首") : "已加入待播放列表");
                return;
            }
        }

        NeteaseMusicAPI.SongInfo song = getSelectedSongFromVisibleList();
        if (song == null) {
            showStatus("请先选择歌曲");
            return;
        }
        if (song == null || song.id == null || song.id.isBlank()) {
            showStatus("歌曲数据无效");
            return;
        }

        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.ADD_TO_QUEUE, song.id);
        showStatus("已加入待播放列表");
    }

    private void toggleSelectedFavorite() {
        NeteaseMusicAPI.SongInfo song = getSelectedSongFromVisibleList();
        WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
        if (song == null || song.id == null || song.id.isBlank() || snapshot == null) {
            showStatus("请先选择歌曲");
            return;
        }
        boolean favorite = snapshot.favoriteSongIds().contains(song.id);
        WorldLibraryCommandPacket.send(new WorldLibraryCommandPacket(
                handler.getConsolePos(), WorldLibraryCommandPacket.Action.SET_FAVORITE,
                snapshot.revision(), song.id, "", !favorite));
        showStatus(favorite ? "已取消收藏" : "已收藏并加入曲库");
    }

    private void handleRemoveQueueSelected() {
        if (songListWidget == null) {
            return;
        }

        int visibleIndex = songListWidget.getSelectedIndex();
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        if (visibleIndex < 0 || visibleIndex >= getActiveSongList().size()) {
            showStatus("请先选择待播歌曲");
            return;
        }

        int rawIndex = resolveQueueRawIndexFromVisibleIndex(visibleIndex);
        if (rawIndex < 0 || rawIndex >= queueSongs.size()) {
            showStatus("待播索引已变化，请重试");
            refreshVisibleSongList();
            refreshSongActionButtonsState();
            return;
        }

        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.REMOVE_FROM_QUEUE, "",
                Integer.toString(rawIndex));
        showStatus("已移出待播放列表");
    }

    private void handleDeleteSelectedSong() {
        if (songListWidget == null) {
            return;
        }

        if (queueView) {
            handleRemoveQueueSelected();
            return;
        }

        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        // 收集待删 id：优先 multi-select，否则当前高亮行
        LinkedHashSet<String> toDelete = new LinkedHashSet<>();
        if (!selectedSongIds.isEmpty()) {
            toDelete.addAll(selectedSongIds);
        } else {
            NeteaseMusicAPI.SongInfo one = getSelectedSongFromVisibleList();
            if (one != null && one.id != null && !one.id.isBlank()) {
                toDelete.add(one.id);
            }
        }
        if (toDelete.isEmpty()) {
            onDeleteSong(songListWidget.getSelectedIndex());
            return;
        }

        int deleted = 0;
        for (String id : toDelete) {
            NeteaseMusicAPI.SongInfo song = findSongById(listSongs, id);
            if (song != null) {
                AudioPlayer.deleteCachedSongFiles(song.id, song.playUrl);
            }
            ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.REMOVE_SONG, id);
            deleted++;
        }
        selectedSongIds.clear();
        showStatus(deleted > 1 ? ("已删除 " + deleted + " 首") : "已删除选中歌曲");
        RequestSongListPacket.send(consolePos);
    }

    private void onDeleteSong(int index) {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        List<NeteaseMusicAPI.SongInfo> activeSongs = getActiveSongList();
        if (index < 0 || index >= activeSongs.size()) {
            showStatus("请先选择歌曲");
            return;
        }

        NeteaseMusicAPI.SongInfo song = activeSongs.get(index);
        if (song == null || song.id == null || song.id.isEmpty()) {
            showStatus("歌曲数据无效");
            return;
        }

        int deletedCacheFiles = AudioPlayer.deleteCachedSongFiles(song.id, song.playUrl);

        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.REMOVE_SONG, song.id);
        if (deletedCacheFiles > 0) {
            showStatus("删除请求已发送，已清理缓存 " + deletedCacheFiles + " 个");
        } else {
            showStatus("删除请求已发送: " + trim(song.name, 8));
        }
    }

    private void setMasterVolume(int volume) {
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            return;
        }

        MusicConsoleBlockEntity be = handler.getBlockEntity();

        int clamped = Math.max(0, Math.min(100, volume));
        if (be != null) {
            be.setMasterVolume(clamped);
        }
        SetMasterVolumePacket.send(consolePos, clamped);
    }

    private int getMasterVolume() {
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        return be != null ? be.getMasterVolume() : 100;
    }

    private int getSpeakerCount() {
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        return be != null ? be.getTotalSpeakerCount() : 0;
    }

    private void syncSongsFromBlockEntity() {
        invalidateActiveSearchIndex();
        listSongs.clear();
        queueSongs.clear();
        playlistEntries.clear();
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        if (be != null) {
            for (MusicConsoleBlockEntity.Playlist playlist : be.getPlaylistsSnapshot()) {
                if (playlist == null) {
                    continue;
                }
                playlistEntries.add(new SongListUpdatePacket.PlaylistEntry(
                        playlist.playlistId(),
                        playlist.name() != null ? playlist.name() : "",
                        playlist.source() != null ? playlist.source() : "local",
                        playlist.trackSongIds() != null
                                ? new ArrayList<>(playlist.trackSongIds())
                                : new ArrayList<>()));
            }
            currentPlaylistId = be.getCurrentPlaylistId();
            currentPlaylistName = be.getCurrentPlaylistName();
            for (String songId : be.getImportedSongs()) {
                NeteaseMusicAPI.SongInfo info = be.getSongInfo(songId);
                if (info != null) {
                    listSongs.add(info);
                }
            }
            for (String queueSongId : be.getPlayQueue()) {
                NeteaseMusicAPI.SongInfo info = be.getSongInfo(queueSongId);
                if (info != null) {
                    queueSongs.add(info);
                } else {
                    queueSongs.add(buildFallbackQueueSong(queueSongId));
                }
            }
            normalizePlaylistSelection();
            pruneSelectedSongIds();
            refreshVisibleLists();
            return;
        }

        // 客户端BlockEntity暂不可用时，回退使用ScreenHandler缓存数据
        playlistEntries.addAll(handler.getPlaylists());
        currentPlaylistId = handler.getCurrentPlaylistId();
        currentPlaylistName = handler.getCurrentPlaylistName();

        for (SongListUpdatePacket.SongEntry entry : handler.getImportedSongs()) {
            NeteaseMusicAPI.SongInfo info = new NeteaseMusicAPI.SongInfo();
            info.id = entry.id();
            info.name = entry.name();
            info.artist = entry.artist();
            info.album = entry.album();
            info.playUrl = entry.playUrl();
            info.duration = entry.duration();
            listSongs.add(info);
        }

        for (String queueSongId : handler.getPlayQueue()) {
            NeteaseMusicAPI.SongInfo info = findSongById(listSongs, queueSongId);
            if (info != null) {
                queueSongs.add(info);
            } else {
                queueSongs.add(buildFallbackQueueSong(queueSongId));
            }
        }

        normalizePlaylistSelection();
        pruneSelectedSongIds();
        refreshVisibleLists();
    }

    private void refreshVisibleLists() {
        if (playlistListWidget != null) {
            playlistListWidget.updatePlaylists(playlistEntries);
            playlistListWidget.setSelectedPlaylistId(selectedPlaylistId);
        }
        refreshVisibleSongList();
    }

    private List<NeteaseMusicAPI.SongInfo> getRawActiveSongList() {
        if (queueView) {
            return queueSongs;
        }
        if (favoritesOnly) {
            WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
            if (snapshot == null || snapshot.favoriteSongIds().isEmpty()) {
                return List.of();
            }
            ArrayList<NeteaseMusicAPI.SongInfo> favorites = new ArrayList<>();
            for (String songId : snapshot.favoriteSongIds()) {
                NeteaseMusicAPI.SongInfo song = findSongById(listSongs, songId);
                if (song != null) {
                    favorites.add(song);
                }
            }
            return favorites;
        }
        // 按当前选中/正在查看的歌单过滤，避免两个歌单的歌曲互串显示
        return filterSongsForPlaylist(listSongs, resolveActivePlaylistId());
    }

    private String resolveActivePlaylistId() {
        if (selectedPlaylistId != null && !selectedPlaylistId.isBlank()) {
            return selectedPlaylistId;
        }
        if (currentPlaylistId != null && !currentPlaylistId.isBlank()) {
            return currentPlaylistId;
        }
        return "";
    }

    /**
     * 只返回指定歌单内的歌曲，并按歌单 trackSongIds 顺序排列。
     * 无 track 元数据时回退为整库（兼容旧包），避免空白。
     */
    private List<NeteaseMusicAPI.SongInfo> filterSongsForPlaylist(
            List<NeteaseMusicAPI.SongInfo> library,
            String playlistId) {
        if (library == null || library.isEmpty()) {
            return List.of();
        }
        if (playlistId == null || playlistId.isBlank()) {
            return library;
        }

        SongListUpdatePacket.PlaylistEntry target = null;
        for (SongListUpdatePacket.PlaylistEntry entry : playlistEntries) {
            if (entry != null && playlistId.equals(entry.playlistId())) {
                target = entry;
                break;
            }
        }
        if (target == null) {
            return List.of();
        }

        List<String> trackIds = target.trackSongIds();
        // 旧协议/缺字段：没有曲目列表时不能瞎显示整库（会串歌），仅「单曲」允许回退整库
        if (trackIds == null || trackIds.isEmpty()) {
            if (SINGLES_PLAYLIST_ID.equals(playlistId) && target.trackCount() <= 0) {
                return library;
            }
            // trackCount>0 但 ids 为空 = 同步不完整，宁缺勿错
            if (target.trackCount() > 0) {
                return List.of();
            }
            return List.of();
        }

        Map<String, NeteaseMusicAPI.SongInfo> byId = new HashMap<>();
        for (NeteaseMusicAPI.SongInfo song : library) {
            if (song != null && song.id != null && !song.id.isBlank()) {
                byId.putIfAbsent(song.id, song);
            }
        }

        List<NeteaseMusicAPI.SongInfo> filtered = new ArrayList<>(trackIds.size());
        Set<String> seen = new HashSet<>();
        for (String trackId : trackIds) {
            if (trackId == null || trackId.isBlank() || !seen.add(trackId)) {
                continue;
            }
            NeteaseMusicAPI.SongInfo song = byId.get(trackId);
            if (song != null) {
                filtered.add(song);
            }
        }
        return filtered;
    }

    private List<NeteaseMusicAPI.SongInfo> getActiveSongList() {
        List<NeteaseMusicAPI.SongInfo> source = getRawActiveSongList();
        if (!songSearchSubmitted || submittedSongSearchKeyword.isBlank()) {
            return source;
        }

        List<String> tokens = splitSearchTokens(submittedSongSearchKeyword);
        if (tokens.isEmpty()) {
            return source;
        }

        ensureActiveSearchIndex();
        List<SearchMatch> matches = new ArrayList<>();
        for (SearchIndexEntry entry : activeSearchIndexEntries) {
            int score = computeSearchScore(entry, tokens);
            if (score > 0) {
                matches.add(new SearchMatch(entry.song, score, entry.originalIndex));
            }
        }

        matches.sort((a, b) -> {
            int scoreCmp = Integer.compare(b.score, a.score);
            if (scoreCmp != 0) {
                return scoreCmp;
            }
            return Integer.compare(a.originalIndex, b.originalIndex);
        });

        List<NeteaseMusicAPI.SongInfo> ranked = new ArrayList<>();
        for (SearchMatch match : matches) {
            ranked.add(match.song);
        }
        return ranked;
    }

    private NeteaseMusicAPI.SongInfo getSelectedSongFromVisibleList() {
        if (songListWidget == null) {
            return null;
        }

        List<NeteaseMusicAPI.SongInfo> activeSongs = getActiveSongList();
        int selectedIndex = songListWidget.getSelectedIndex();
        if (selectedIndex >= 0 && selectedIndex < activeSongs.size()) {
            return activeSongs.get(selectedIndex);
        }

        if (!queueView && selectedSongIds.size() == 1) {
            String selectedId = selectedSongIds.iterator().next();
            for (NeteaseMusicAPI.SongInfo song : activeSongs) {
                if (song != null && selectedId.equals(song.id)) {
                    return song;
                }
            }
        }
        return null;
    }

    private int resolveQueueRawIndexFromVisibleIndex(int visibleIndex) {
        List<NeteaseMusicAPI.SongInfo> activeSongs = getActiveSongList();
        if (visibleIndex < 0 || visibleIndex >= activeSongs.size()) {
            return -1;
        }
        NeteaseMusicAPI.SongInfo selectedSong = activeSongs.get(visibleIndex);
        for (int i = 0; i < queueSongs.size(); i++) {
            NeteaseMusicAPI.SongInfo song = queueSongs.get(i);
            if (song == selectedSong) {
                return i;
            }
        }

        if (selectedSong != null && selectedSong.id != null && !selectedSong.id.isBlank()) {
            for (int i = 0; i < queueSongs.size(); i++) {
                NeteaseMusicAPI.SongInfo song = queueSongs.get(i);
                if (song != null && selectedSong.id.equals(song.id)) {
                    return i;
                }
            }
        }
        return -1;
    }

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

    private void ensureActiveSearchIndex() {
        List<NeteaseMusicAPI.SongInfo> source = getRawActiveSongList();
        String modeKey = queueView ? "queue" : "list";
        if (!queueView && selectedPlaylistId != null && !selectedPlaylistId.isBlank()) {
            modeKey += "|" + selectedPlaylistId;
        }

        if (!activeSearchIndexDirty
                && modeKey.equals(activeSearchIndexModeKey)
                && activeSearchIndexSourceSnapshot.size() == source.size()
                && isSearchSourceStable(source)) {
            return;
        }

        rebuildActiveSearchIndex(source, modeKey);
    }

    private boolean isSearchSourceStable(List<NeteaseMusicAPI.SongInfo> source) {
        for (int i = 0; i < source.size(); i++) {
            NeteaseMusicAPI.SongInfo current = source.get(i);
            NeteaseMusicAPI.SongInfo previous = activeSearchIndexSourceSnapshot.get(i);
            if (current == previous) {
                continue;
            }
            String currentId = current != null ? current.id : null;
            String previousId = previous != null ? previous.id : null;
            if (currentId == null || previousId == null || !currentId.equals(previousId)) {
                return false;
            }
            String currentName = current != null ? current.name : "";
            String previousName = previous != null ? previous.name : "";
            if (!normalizeSearchQuery(currentName).equals(normalizeSearchQuery(previousName))) {
                return false;
            }
        }
        return true;
    }

    private void rebuildActiveSearchIndex(List<NeteaseMusicAPI.SongInfo> source, String modeKey) {
        activeSearchIndexEntries.clear();
        activeSearchIndexSourceSnapshot.clear();
        if (source != null) {
            for (int i = 0; i < source.size(); i++) {
                NeteaseMusicAPI.SongInfo song = source.get(i);
                activeSearchIndexSourceSnapshot.add(song);
                activeSearchIndexEntries.add(buildSearchIndexEntry(song, i));
            }
        }
        activeSearchIndexModeKey = modeKey;
        activeSearchIndexDirty = false;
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

    private void invalidateActiveSearchIndex() {
        activeSearchIndexDirty = true;
    }

    private void refreshVisibleSongList() {
        if (songListWidget != null) {
            List<NeteaseMusicAPI.SongInfo> activeSongs = getActiveSongList();
            if (!queueView) {
                pruneSelectedSongIdsByVisibleSongs(activeSongs);
            }
            songListWidget.updateSongs(activeSongs);
            songListWidget.setSelectedBySongIds(selectedSongIds);
        }
    }

    private void toggleListMode() {
        if (librarySubView != LibrarySubView.PLAYLIST_SONGS) {
            return;
        }
        queueView = !queueView;
        invalidateActiveSearchIndex();
        if (queueView) {
            selectedSongIds.clear();
        }
        refreshVisibleSongList();
        refreshSongActionButtonsState();
        showStatus(queueView ? "已切换到待播放列表" : "已切换到已导入音乐");
    }

    private void normalizePlaylistSelection() {
        if (playlistEntries.isEmpty()) {
            selectedPlaylistId = "";
            selectedPlaylistIndex = -1;
            return;
        }

        if (currentPlaylistId != null && !currentPlaylistId.isBlank()) {
            currentPlaylistName = resolvePlaylistName(currentPlaylistId, currentPlaylistName);
        }

        for (int i = 0; i < playlistEntries.size(); i++) {
            SongListUpdatePacket.PlaylistEntry entry = playlistEntries.get(i);
            if (entry != null && entry.playlistId().equals(selectedPlaylistId)) {
                selectedPlaylistIndex = i;
                return;
            }
        }

        if (currentPlaylistId != null && !currentPlaylistId.isBlank()) {
            for (int i = 0; i < playlistEntries.size(); i++) {
                SongListUpdatePacket.PlaylistEntry entry = playlistEntries.get(i);
                if (entry != null && entry.playlistId().equals(currentPlaylistId)) {
                    selectedPlaylistId = currentPlaylistId;
                    selectedPlaylistIndex = i;
                    return;
                }
            }
        }

        SongListUpdatePacket.PlaylistEntry first = playlistEntries.get(0);
        selectedPlaylistId = first.playlistId();
        selectedPlaylistIndex = 0;
    }

    private String resolvePlaylistName(String playlistId, String fallback) {
        if (playlistId == null || playlistId.isBlank()) {
            return fallback != null ? fallback : "";
        }
        for (SongListUpdatePacket.PlaylistEntry entry : playlistEntries) {
            if (entry != null && playlistId.equals(entry.playlistId())) {
                return entry.name();
            }
        }
        return fallback != null ? fallback : "";
    }

    private void switchToPlaylistListView() {
        librarySubView = LibrarySubView.PLAYLIST_LIST;
        queueView = false;
        invalidateActiveSearchIndex();
        selectedSongIds.clear();
        refreshSongActionButtonsState();
    }

    private void openSelectedPlaylist() {
        if (selectedPlaylistId == null || selectedPlaylistId.isBlank()) {
            showStatus("请先选择歌单");
            return;
        }
        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }
        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.SET_CURRENT_PLAYLIST, selectedPlaylistId);
        currentPlaylistId = selectedPlaylistId;
        currentPlaylistName = resolvePlaylistName(selectedPlaylistId, currentPlaylistName);
        librarySubView = LibrarySubView.PLAYLIST_SONGS;
        queueView = false;
        invalidateActiveSearchIndex();
        selectedSongIds.clear();
        // 立刻按新歌单过滤曲目，不依赖下一次网络包
        refreshVisibleLists();
        refreshSongActionButtonsState();
        int count = getRawActiveSongList().size();
        showStatus("已切换歌单: " + trim(currentPlaylistName, 10) + " (" + count + " 首)");
    }

    private void deleteSelectedPlaylist() {
        if (librarySubView != LibrarySubView.PLAYLIST_LIST) {
            return;
        }
        if (selectedPlaylistId == null || selectedPlaylistId.isBlank()) {
            showStatus("请先选择歌单");
            return;
        }
        if (SINGLES_PLAYLIST_ID.equals(selectedPlaylistId)) {
            showStatus("默认单曲歌单不允许删除");
            return;
        }

        BlockPos consolePos = handler.getConsolePos();
        if (consolePos == null) {
            showStatus("控制台不可用");
            return;
        }

        String deletingName = resolvePlaylistName(selectedPlaylistId, selectedPlaylistId);
        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.REMOVE_PLAYLIST, selectedPlaylistId);
        showStatus("删除歌单请求已发送: " + trim(deletingName, 12));
    }

    private void selectAllSongsInCurrentPlaylist() {
        if (librarySubView != LibrarySubView.PLAYLIST_SONGS || queueView) {
            return;
        }
        selectedSongIds.clear();
        for (NeteaseMusicAPI.SongInfo song : getActiveSongList()) {
            if (song != null && song.id != null && !song.id.isBlank()) {
                selectedSongIds.add(song.id);
            }
        }
        if (songListWidget != null) {
            songListWidget.setSelectedBySongIds(selectedSongIds);
        }
        refreshSongActionButtonsState();
        showStatus(selectedSongIds.isEmpty() ? "当前歌单没有可选歌曲" : "已全选当前歌单歌曲");
    }

    private void pruneSelectedSongIds() {
        if (selectedSongIds.isEmpty()) {
            return;
        }
        LinkedHashSet<String> existing = new LinkedHashSet<>();
        for (NeteaseMusicAPI.SongInfo song : listSongs) {
            if (song != null && song.id != null && !song.id.isBlank()) {
                existing.add(song.id);
            }
        }
        selectedSongIds.retainAll(existing);
        if (songListWidget != null) {
            songListWidget.setSelectedBySongIds(selectedSongIds);
        }
    }

    private void pruneSelectedSongIdsByVisibleSongs(List<NeteaseMusicAPI.SongInfo> visibleSongs) {
        if (selectedSongIds.isEmpty()) {
            return;
        }

        LinkedHashSet<String> visible = new LinkedHashSet<>();
        if (visibleSongs != null) {
            for (NeteaseMusicAPI.SongInfo song : visibleSongs) {
                if (song != null && song.id != null && !song.id.isBlank()) {
                    visible.add(song.id);
                }
            }
        }

        selectedSongIds.retainAll(visible);
        if (selectedSongIds.size() != 1 && renameField != null && !renameField.getText().isEmpty()) {
            renameField.setText("");
        }
    }

    private NeteaseMusicAPI.SongInfo findSongById(List<NeteaseMusicAPI.SongInfo> songs, String songId) {
        if (songId == null || songId.isBlank() || songs == null) {
            return null;
        }

        for (NeteaseMusicAPI.SongInfo song : songs) {
            if (song != null && songId.equals(song.id)) {
                return song;
            }
        }

        return null;
    }

    private NeteaseMusicAPI.SongInfo buildFallbackQueueSong(String songId) {
        NeteaseMusicAPI.SongInfo fallback = new NeteaseMusicAPI.SongInfo();
        fallback.id = songId;
        fallback.name = songId != null && !songId.isBlank() ? songId : "未知歌曲";
        fallback.artist = "未知歌手";
        fallback.album = "";
        fallback.playUrl = "";
        fallback.duration = 0;
        return fallback;
    }

    private List<WorldSong> toWorldSongs(List<NeteaseMusicAPI.SongInfo> songs) {
        if (songs == null || songs.isEmpty()) {
            return List.of();
        }
        ArrayList<WorldSong> result = new ArrayList<>(songs.size());
        for (NeteaseMusicAPI.SongInfo song : songs) {
            WorldSong converted = WorldSong.fromSongInfo(song);
            if (converted != null && converted.isValid()) {
                result.add(converted);
            }
        }
        return result;
    }

    private Text getSwitchListModeButtonText() {
        return Text.literal(queueView ? "切换到已导入音乐" : "切换到待播放列表");
    }

    private String getConsoleDisplayTitle() {
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        if (be != null) {
            return be.getConsoleDisplayName();
        }

        String fallback = title != null ? title.getString() : "音乐控制台";
        if (fallback == null || fallback.isBlank()) {
            fallback = "音乐控制台";
        }
        return fallback;
    }

    private String currentSongName(MusicConsoleBlockEntity be) {
        if (be != null && be.isLoadingSong()) {
            String loading = be.getLoadingSongName();
            if (loading != null && !loading.isBlank()) {
                return loading;
            }
        }

        // 1) ScreenHandler 的权威队列同步（SongListUpdatePacket）
        String fromHandler = resolveSongNameFromHandler();
        if (fromHandler != null) {
            return fromHandler;
        }

        // 2) 客户端 BE 队列 + 曲库缓存
        if (be != null) {
            int idx = be.getCurrentQueueIndex();
            if (idx >= 0 && idx < be.getPlayQueue().size()) {
                String songId = be.getPlayQueue().get(idx);
                NeteaseMusicAPI.SongInfo info = be.getSongInfo(songId);
                if (info != null && info.name != null && !info.name.isEmpty()) {
                    return info.name;
                }
                // 曲库列表里再找一遍（handler/本地缓存）
                NeteaseMusicAPI.SongInfo listed = findSongById(listSongs, songId);
                if (listed != null && listed.name != null && !listed.name.isEmpty()) {
                    return listed.name;
                }
            }

            String source = be.getSourceUrl();
            if (source != null && !source.isEmpty()) {
                String extracted = extractReadableNameFromSourceUrl(source);
                if (extracted != null && !extracted.isBlank()) {
                    return extracted;
                }
                return fallbackSourceDisplayName(source);
            }
        }

        return "暂无歌曲";
    }

    private String resolveSongNameFromHandler() {
        int idx = handler.getCurrentQueueIndex();
        List<String> queue = handler.getPlayQueue();
        if (idx < 0 || queue == null || idx >= queue.size()) {
            return null;
        }
        String songId = queue.get(idx);
        if (songId == null || songId.isBlank()) {
            return null;
        }
        for (SongListUpdatePacket.SongEntry entry : handler.getImportedSongs()) {
            if (entry != null && songId.equals(entry.id()) && entry.name() != null && !entry.name().isBlank()) {
                return entry.name();
            }
        }
        NeteaseMusicAPI.SongInfo listed = findSongById(listSongs, songId);
        if (listed != null && listed.name != null && !listed.name.isEmpty()) {
            return listed.name;
        }
        NeteaseMusicAPI.SongInfo queued = findSongById(queueSongs, songId);
        if (queued != null && queued.name != null && !queued.name.isEmpty()) {
            return queued.name;
        }
        return null;
    }

    private int resolveCurrentSongDurationMs(MusicConsoleBlockEntity be) {
        int idx = handler.getCurrentQueueIndex();
        List<String> queue = handler.getPlayQueue();
        String songId = null;
        if (idx >= 0 && queue != null && idx < queue.size()) {
            songId = queue.get(idx);
        } else if (be != null) {
            idx = be.getCurrentQueueIndex();
            if (idx >= 0 && idx < be.getPlayQueue().size()) {
                songId = be.getPlayQueue().get(idx);
            }
        }
        if (songId == null || songId.isBlank()) {
            return 0;
        }
        for (SongListUpdatePacket.SongEntry entry : handler.getImportedSongs()) {
            if (entry != null && songId.equals(entry.id()) && entry.duration() > 0L) {
                long d = entry.duration();
                // SongInfo.duration 可能是秒或毫秒，与曲库展示一致做粗判
                return d > 10_000L ? (int) Math.min(Integer.MAX_VALUE, d) : (int) Math.min(Integer.MAX_VALUE, d * 1000L);
            }
        }
        if (be != null) {
            NeteaseMusicAPI.SongInfo info = be.getSongInfo(songId);
            if (info != null && info.duration > 0L) {
                long d = info.duration;
                return d > 10_000L ? (int) Math.min(Integer.MAX_VALUE, d) : (int) Math.min(Integer.MAX_VALUE, d * 1000L);
            }
        }
        return 0;
    }

    private int resolvePlayerDurationMs(MusicConsoleBlockEntity be) {
        WorldSong current = currentPlatformSong();
        long metadataDuration = current != null ? current.duration() : 0L;
        if (metadataDuration <= 0L) {
            metadataDuration = resolveCurrentSongDurationMs(be);
        }
        return MusicPlayerPresentation.resolveDurationMs(
                be != null ? be.getTotalDuration() : 0,
                metadataDuration);
    }

    private String extractReadableNameFromSourceUrl(String sourceUrl) {
        if (sourceUrl == null || sourceUrl.isBlank()) {
            return null;
        }

        String normalized = sourceUrl.trim();
        int queryIndex = normalized.indexOf('?');
        if (queryIndex >= 0) {
            normalized = normalized.substring(0, queryIndex);
        }
        int fragmentIndex = normalized.indexOf('#');
        if (fragmentIndex >= 0) {
            normalized = normalized.substring(0, fragmentIndex);
        }

        int slash = Math.max(normalized.lastIndexOf('/'), normalized.lastIndexOf('\\'));
        String name = slash >= 0 && slash < normalized.length() - 1
                ? normalized.substring(slash + 1)
                : normalized;
        if (name.isBlank()) {
            return null;
        }

        String decoded;
        try {
            decoded = URLDecoder.decode(name, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            decoded = name;
        }

        String withoutExt = decoded.replaceFirst("(?i)\\.(mp3|wav|ogg|flac|aac|m4a|wma)$", "");
        String candidate = withoutExt.trim();
        if (candidate.isEmpty()) {
            return null;
        }
        if (isLikelyRandomSourceToken(candidate)) {
            return null;
        }
        return candidate;
    }

    private boolean isLikelyRandomSourceToken(String value) {
        String compact = value.replace("-", "").replace("_", "");
        if (compact.length() < 24) {
            return false;
        }
        if (!compact.matches("[A-Za-z0-9]+")) {
            return false;
        }
        return !value.contains(" ")
                && value.chars().noneMatch(ch -> Character.UnicodeScript.of(ch) == Character.UnicodeScript.HAN);
    }

    private String fallbackSourceDisplayName(String sourceUrl) {
        if (sourceUrl == null || sourceUrl.isBlank()) {
            return "暂无歌曲";
        }
        String lower = sourceUrl.toLowerCase(Locale.ROOT);
        if (lower.contains("music.163.com") || lower.contains("music.126.net") || lower.contains("163cn.tv")) {
            return "网易云歌曲（等待元数据）";
        }
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            return "网络歌曲（等待元数据）";
        }
        return "本地音频";
    }

    private String formatProgressText(int progressMs, int durationMs) {
        if (durationMs <= 0) {
            return formatTime(progressMs) + " / --:--";
        }
        int safeProgress = Math.max(0, Math.min(progressMs, durationMs));
        return formatTime(safeProgress) + " / " + formatTime(durationMs);
    }

    private boolean beginProgressDrag(double mouseX, double mouseY) {
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        int durationMs = resolvePlayerDurationMs(be);
        if (durationMs <= 0) {
            return false;
        }

        if (progressBarWidth <= 0 || progressBarHeight <= 0) {
            return false;
        }

        if (mouseX < progressBarX || mouseX > progressBarX + progressBarWidth
                || mouseY < progressBarY - 2 || mouseY > progressBarY + progressBarHeight + 2) {
            return false;
        }

        progressDragging = true;
        updateProgressDrag(mouseX, durationMs);
        return true;
    }

    private void updateProgressDrag(double mouseX, int durationMs) {
        if (durationMs <= 0 || progressBarWidth <= 0) {
            progressDragMs = 0;
            return;
        }

        double ratio = (mouseX - progressBarX) / progressBarWidth;
        ratio = Math.max(0.0, Math.min(1.0, ratio));
        progressDragMs = (int) Math.round(ratio * durationMs);
    }

    private void commitProgressSeek() {
        int targetMs = Math.max(0, progressDragMs);
        progressDragMs = -1;

        BlockPos consolePos = handler.getConsolePos();
        MusicConsoleBlockEntity be = handler.getBlockEntity();
        if (consolePos == null || be == null || resolvePlayerDurationMs(be) <= 0) {
            return;
        }

        int liveProgress = be.getDisplayPlayProgress();
        if (Math.abs(targetMs - liveProgress) < 150) {
            return;
        }

        ConsoleControlPacket.send(consolePos, ConsoleControlPacket.Action.SEEK, "", Integer.toString(targetMs));
        showStatus("跳转到: " + formatTime(targetMs));
    }

    private String formatTime(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        int min = totalSec / 60;
        int sec = totalSec % 60;
        return String.format("%02d:%02d", min, sec);
    }

    private boolean looksLikeNeteasePlaylistInput(String input) {
        if (input == null || input.isBlank()) {
            return false;
        }
        String candidate = extractPrimaryUrl(input);
        if (candidate == null || candidate.isBlank()) {
            return false;
        }
        String normalized = candidate.toLowerCase(Locale.ROOT);
        if (!(normalized.contains("music.163.com")
                || normalized.contains("163cn.tv")
                || normalized.contains("y.music.163.com"))) {
            return false;
        }
        return NETEASE_PLAYLIST_HINT_PATTERN.matcher(normalized).find();
    }

    private NeteaseMusicAPI.SongInfo tryBuildDirectAudioSong(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }

        String candidateUrl = extractPrimaryUrl(url);
        if (candidateUrl == null || !DIRECT_AUDIO_URL_PATTERN.matcher(candidateUrl).matches()) {
            return null;
        }

        URI uri;
        try {
            uri = URI.create(candidateUrl);
        } catch (Exception e) {
            return null;
        }

        String host = uri.getHost();
        if (host == null || host.isBlank()) {
            return null;
        }

        String hostLower = host.toLowerCase(Locale.ROOT);
        boolean isNeteaseDomain = hostLower.contains("music.163.com")
                || hostLower.contains("music.126.net")
                || hostLower.equals("163cn.tv");
        if (isNeteaseDomain && NETEASE_SONG_ID_HINT_PATTERN.matcher(candidateUrl).find()) {
            // 标准网易歌曲页 / outer-url(id=...) 仍走 NeteaseMusicAPI，保留歌名和歌手元数据。
            return null;
        }

        String path = uri.getPath() != null ? uri.getPath() : "";
        String fileName = path;
        int slash = fileName.lastIndexOf('/');
        if (slash >= 0 && slash < fileName.length() - 1) {
            fileName = fileName.substring(slash + 1);
        }
        if (fileName.isBlank()) {
            fileName = "网络歌曲";
        } else {
            fileName = URLDecoder.decode(fileName, StandardCharsets.UTF_8);
        }

        NeteaseMusicAPI.SongInfo song = new NeteaseMusicAPI.SongInfo();
        song.id = "url_" + Integer.toUnsignedString(candidateUrl.hashCode()) + "_" + System.currentTimeMillis();
        song.name = fileName;
        song.artist = isNeteaseDomain ? "网易云音乐" : "网络直链";
        song.album = host;
        song.playUrl = candidateUrl;
        song.duration = 0;
        return song;
    }

    private String extractPrimaryUrl(String input) {
        if (input == null || input.isBlank()) {
            return null;
        }

        String trimmed = input.trim();
        if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            return trimTrailingPunctuation(trimmed);
        }

        var matcher = URL_IN_TEXT_PATTERN.matcher(trimmed);
        if (!matcher.find()) {
            return null;
        }

        return trimTrailingPunctuation(matcher.group(1));
    }

    private String trimTrailingPunctuation(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }

        return url.replaceAll("[)）】】,，。！!？?;；]+$", "");
    }

    private String trim(String text, int maxLen) {
        if (text == null) {
            return "";
        }
        if (text.length() <= maxLen) {
            return text;
        }
        return text.substring(0, maxLen - 1) + "...";
    }

    private String trimToPixelWidth(String text, int maxWidth) {
        if (text == null || text.isEmpty() || maxWidth <= 0) {
            return "";
        }

        if (textRenderer.getWidth(text) <= maxWidth) {
            return text;
        }

        String ellipsis = "...";
        int ellipsisWidth = textRenderer.getWidth(ellipsis);
        if (ellipsisWidth >= maxWidth) {
            return ellipsis;
        }

        int end = text.length();
        while (end > 0) {
            String candidate = text.substring(0, end) + ellipsis;
            if (textRenderer.getWidth(candidate) <= maxWidth) {
                return candidate;
            }
            end--;
        }

        return ellipsis;
    }

    private void showStatus(String text) {
        this.statusText = text;
        this.statusTicks = 45;
    }

    private String buildSearchSummaryText() {
        if (!songSearchSubmitted || submittedSongSearchKeyword.isBlank()) {
            return "输入关键词后回车或点⌕搜索";
        }

        int filtered = getActiveSongList().size();
        int total = getRawActiveSongList().size();
        return "搜索 \"" + submittedSongSearchKeyword + "\"  命中 " + filtered + "/" + total;
    }

    private void refreshSongActionButtonsState() {
        if (songListWidget == null) {
            return;
        }

        boolean libraryPage = currentPage == UiPage.LIBRARY;
        boolean playlistListView = libraryPage && librarySubView == LibrarySubView.PLAYLIST_LIST;
        boolean playlistSongsView = libraryPage && librarySubView == LibrarySubView.PLAYLIST_SONGS;
        boolean songsMode = playlistSongsView && !queueView;
        int selected = songListWidget.getSelectedIndex();
        List<NeteaseMusicAPI.SongInfo> activeSongs = getActiveSongList();
        boolean active = selected >= 0 && selected < activeSongs.size();
        boolean hasSongSelection = songsMode && (!selectedSongIds.isEmpty() || active);

        if (playlistListWidget != null) {
            playlistListWidget.visible = playlistListView;
            playlistListWidget.active = playlistListView;
            playlistListWidget.setSelectedPlaylistId(selectedPlaylistId);
        }

        songListWidget.visible = playlistSongsView;
        songListWidget.active = playlistSongsView;
        if (playlistSongsView) {
            songListWidget.setSelectedBySongIds(selectedSongIds);
        }

        if (switchListModeBtn != null) {
            switchListModeBtn.visible = playlistSongsView;
            switchListModeBtn.active = playlistSongsView;
            switchListModeBtn.setMessage(getSwitchListModeButtonText());
        }
        if (backToPlaylistsBtn != null) {
            backToPlaylistsBtn.visible = playlistSongsView;
            backToPlaylistsBtn.active = playlistSongsView;
        }
        if (enterPlaylistBtn != null) {
            enterPlaylistBtn.visible = playlistListView;
            enterPlaylistBtn.active = playlistListView && selectedPlaylistIndex >= 0;
        }
        if (deletePlaylistBtn != null) {
            deletePlaylistBtn.visible = playlistListView;
            deletePlaylistBtn.active = playlistListView
                    && selectedPlaylistIndex >= 0
                    && selectedPlaylistId != null
                    && !selectedPlaylistId.isBlank()
                    && !SINGLES_PLAYLIST_ID.equals(selectedPlaylistId);
        }
        if (selectAllBtn != null) {
            selectAllBtn.visible = songsMode;
            selectAllBtn.active = songsMode && !activeSongs.isEmpty();
        }

        if (playSelectedBtn != null) {
            playSelectedBtn.visible = playlistSongsView;
            playSelectedBtn.active = playlistSongsView && active;
            playSelectedBtn.setMessage(Text.literal("播放"));
        }
        if (renameSongBtn != null) {
            renameSongBtn.visible = playlistSongsView;
            renameSongBtn.active = playlistSongsView && active;
            renameSongBtn.setMessage(Text.literal(queueView ? "移出队列" : "重命名"));
        }
        if (deleteSongBtn != null) {
            deleteSongBtn.visible = songsMode;
            // 高亮行或 multi-select 任一即可删
            boolean canDelete = songsMode && (hasSongSelection
                    || (songListWidget != null && songListWidget.getSelectedIndex() >= 0));
            deleteSongBtn.active = canDelete;
        }
        if (addToQueueBtn != null) {
            addToQueueBtn.visible = playlistSongsView;
            addToQueueBtn.active = playlistSongsView && (queueView || hasSongSelection);
            addToQueueBtn.setMessage(Text.literal(queueView ? "清空后续" : "加入队列"));
        }
        if (favoriteSongBtn != null) {
            favoriteSongBtn.visible = songsMode;
            favoriteSongBtn.active = songsMode && active;
            NeteaseMusicAPI.SongInfo selectedSong = active ? getSelectedSongFromVisibleList() : null;
            boolean favorite = selectedSong != null && isFavorite(selectedSong.id);
            favoriteSongBtn.setMessage(Text.literal(favorite ? "♥ 已收藏" : "♡ 收藏"));
        }
        if (renameField != null) {
            boolean renameVisible = songsMode;
            renameField.visible = renameVisible;
            renameField.setEditable(renameVisible && active);
            if (!renameVisible && renameField.isFocused()) {
                renameField.setFocused(false);
            }
            if ((!renameVisible || !active) && !renameField.getText().isEmpty()) {
                renameField.setText("");
            }
        }
        if (songSearchField != null) {
            boolean searchVisible = playlistSongsView;
            songSearchField.visible = searchVisible;
            songSearchField.setEditable(searchVisible);
            if (!searchVisible && songSearchField.isFocused()) {
                songSearchField.setFocused(false);
            }
        }
        if (songSearchBtn != null) {
            songSearchBtn.visible = playlistSongsView;
            songSearchBtn.active = playlistSongsView;
        }
        if (clearSongSearchBtn != null) {
            boolean hasTyped = songSearchField != null && !songSearchField.getText().trim().isEmpty();
            clearSongSearchBtn.visible = playlistSongsView;
            clearSongSearchBtn.active = playlistSongsView && (songSearchSubmitted || hasTyped);
        }
    }

    @Override
    public void removed() {
        persistPageMemory();
        if (importTask != null && !importTask.isDone()) {
            importTask.cancel(true);
        }
        if (onlineSearchTask != null && !onlineSearchTask.isDone()) {
            onlineSearchTask.cancel(true);
        }
        onlineSearching = false;
        loading = false;
        progressDragging = false;
        progressDragMs = -1;
        super.removed();
    }

    private Throwable unwrap(Throwable throwable) {
        Throwable current = throwable;
        while (current instanceof CompletionException && current.getCause() != null) {
            current = current.getCause();
        }
        return current;
    }

    private String buildImportErrorMessage(Throwable cause) {
        if (cause instanceof TimeoutException) {
            return "解析超时，请重试";
        }
        if (cause instanceof CancellationException) {
            return "解析已取消";
        }
        if (cause instanceof NeteaseMusicAPI.UnplayableTrackException) {
            String message = cause.getMessage();
            if (message != null && message.contains("404")) {
                return "该歌曲当前不可播放（外链404）";
            }
            return "该歌曲当前不可播放";
        }
        if (isExpiredDirectLinkError(cause)) {
            return "链接已失效";
        }
        if (cause == null) {
            return "导入失败";
        }

        String message = cause.getMessage();
        if (message == null || message.isBlank()) {
            return "导入失败: " + cause.getClass().getSimpleName();
        }

        return "导入失败: " + trim(message.replace('\n', ' ').replace('\r', ' '), 18);
    }

    private boolean isExpiredDirectLinkError(Throwable cause) {
        Throwable current = cause;
        while (current != null) {
            if (current instanceof NeteaseMusicAPI.DirectLinkExpiredException) {
                return true;
            }

            String message = current.getMessage();
            if (message != null) {
                String normalized = message.toUpperCase(Locale.ROOT);
                if (normalized.contains("HTTP 403") || normalized.contains("403 FORBIDDEN")) {
                    return true;
                }
            }

            current = current.getCause();
        }
        return false;
    }

    public void onPlaylistImportProgress(com.example.network.PlaylistImportProgressPacket packet) {
        if (packet == null) {
            return;
        }

        String phase = packet.phase() != null ? packet.phase().toLowerCase(Locale.ROOT) : "";
        boolean done = phase.contains("done") || phase.contains("success") || phase.contains("finish")
                || phase.contains("complete") || phase.contains("fail") || phase.contains("error");
        loading = !done;

        int total = Math.max(packet.total(), packet.success() + packet.failed());
        if (!done) {
            showStatus("歌单导入中: " + packet.success() + "/" + Math.max(1, total));
            return;
        }

        if (packet.failed() > 0) {
            showStatus("歌单导入完成: 成功 " + packet.success() + "，失败 " + packet.failed());
        } else {
            showStatus("歌单导入完成: " + Math.max(packet.success(), packet.total()));
        }
        RequestSongListPacket.send(handler.getConsolePos());
    }

    public void onSongListUpdate(SongListUpdatePacket packet) {
        if (packet == null || !packet.consolePos().equals(handler.getConsolePos())) {
            return;
        }

        invalidateActiveSearchIndex();
        listSongs.clear();
        queueSongs.clear();
        playlistEntries.clear();

        if (packet.playlists() != null) {
            playlistEntries.addAll(packet.playlists());
        }
        currentPlaylistId = packet.currentPlaylistId();
        currentPlaylistName = packet.currentPlaylistName();

        for (SongListUpdatePacket.SongEntry entry : packet.importedSongs()) {
            NeteaseMusicAPI.SongInfo info = new NeteaseMusicAPI.SongInfo();
            info.id = entry.id();
            info.name = entry.name();
            info.artist = entry.artist();
            info.album = entry.album();
            info.playUrl = entry.playUrl();
            info.duration = entry.duration();
            listSongs.add(info);
        }

        for (String queueSongId : packet.playQueue()) {
            NeteaseMusicAPI.SongInfo info = findSongById(listSongs, queueSongId);
            if (info != null) {
                queueSongs.add(info);
            } else {
                queueSongs.add(buildFallbackQueueSong(queueSongId));
            }
        }

        normalizePlaylistSelection();
        pruneSelectedSongIds();
        refreshVisibleLists();
        refreshSongActionButtonsState();

        if (currentPage == UiPage.LIBRARY) {
            if (librarySubView == LibrarySubView.PLAYLIST_LIST) {
                showStatus("歌单列表已更新");
            } else {
                showStatus(queueView ? "待播放列表已更新" : "当前歌单已更新");
            }
        }
    }

    public void onPlatformStateUpdated() {
        WorldLibrarySnapshotPacket snapshot = handler.getWorldLibrarySnapshot();
        if (snapshot == null) {
            return;
        }
        invalidateActiveSearchIndex();
        Map<String, WorldSong> songsById = new HashMap<>();
        for (WorldSong song : snapshot.songs()) {
            songsById.put(song.id(), song);
        }
        listSongs.clear();
        for (String songId : snapshot.librarySongIds()) {
            WorldSong song = songsById.get(songId);
            if (song != null) {
                listSongs.add(song.toSongInfo());
            }
        }
        playlistEntries.clear();
        for (var playlist : snapshot.playlists()) {
            playlistEntries.add(new SongListUpdatePacket.PlaylistEntry(
                    playlist.playlistId(), playlist.name(), playlist.source(), playlist.trackSongIds()));
        }

        ConsoleQueueStatePacket queue = handler.getQueueState();
        if (queue != null) {
            queueSongs.clear();
            for (var entry : queue.entries()) {
                WorldSong song = songsById.get(entry.songId());
                queueSongs.add(song != null ? song.toSongInfo() : buildFallbackQueueSong(entry.songId()));
            }
        }
        normalizePlaylistSelection();
        pruneSelectedSongIds();
        refreshVisibleLists();
        refreshSongActionButtonsState();
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return true;
    }

    @Override
    public boolean shouldPause() {
        return false;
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

    private static final class SearchMatch {
        private final NeteaseMusicAPI.SongInfo song;
        private final int score;
        private final int originalIndex;

        private SearchMatch(NeteaseMusicAPI.SongInfo song, int score, int originalIndex) {
            this.song = song;
            this.score = score;
            this.originalIndex = originalIndex;
        }
    }

    private class SongListWidget extends ClickableWidget {
        private final List<NeteaseMusicAPI.SongInfo> songs = new ArrayList<>();
        private int scrollOffset = 0;
        private int selectedIndex = -1;
        private SongListInteractionMode interactionMode = SongListInteractionMode.LIBRARY;

        SongListWidget(int x, int y, int width, int height, List<NeteaseMusicAPI.SongInfo> initialSongs) {
            super(x, y, width, height, Text.literal("音乐列表"));
            updateSongs(initialSongs);
        }

        void setInteractionMode(SongListInteractionMode mode) {
            this.interactionMode = mode != null ? mode : SongListInteractionMode.LIBRARY;
        }

        void updateSongs(List<NeteaseMusicAPI.SongInfo> source) {
            String previousSelectedId = null;
            if (selectedIndex >= 0 && selectedIndex < songs.size()) {
                NeteaseMusicAPI.SongInfo previousSong = songs.get(selectedIndex);
                if (previousSong != null && previousSong.id != null && !previousSong.id.isBlank()) {
                    previousSelectedId = previousSong.id;
                }
            }

            songs.clear();
            if (source != null) {
                songs.addAll(source);
            }

            selectedIndex = -1;
            if (previousSelectedId != null) {
                for (int i = 0; i < songs.size(); i++) {
                    NeteaseMusicAPI.SongInfo song = songs.get(i);
                    if (song != null && previousSelectedId.equals(song.id)) {
                        selectedIndex = i;
                        break;
                    }
                }
            }

            int maxScroll = Math.max(0, songs.size() - visibleRows());
            scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));
            // 列表内容重建时：仅当选中项完全不可见才轻量校正，不强制“钉住”选中行
            ensureSelectionVisibleIfOffscreen(false);
        }

        /**
         * 同步选中高亮索引。注意：由 tick 高频调用，绝不能改 scrollOffset，
         * 否则选中后无法把列表滚到选中项之外（会每帧被拉回）。
         */
        void setSelectedBySongIds(Set<String> selectedIds) {
            if (queueView || selectedIds == null || selectedIds.isEmpty()) {
                return;
            }
            for (int i = 0; i < songs.size(); i++) {
                NeteaseMusicAPI.SongInfo song = songs.get(i);
                if (song != null && song.id != null && selectedIds.contains(song.id)) {
                    selectedIndex = i;
                    return;
                }
            }
        }

        /** 用户点击选中时，若该项在视口外则滚入视口（不在 tick 里调用）。 */
        void ensureSelectionVisibleIfOffscreen(boolean forceBringIntoView) {
            if (selectedIndex < 0 || selectedIndex >= songs.size()) {
                return;
            }
            int rows = visibleRows();
            int maxScroll = Math.max(0, songs.size() - rows);
            if (forceBringIntoView) {
                if (selectedIndex < scrollOffset) {
                    scrollOffset = selectedIndex;
                } else if (selectedIndex >= scrollOffset + rows) {
                    scrollOffset = Math.max(0, selectedIndex - rows + 1);
                }
            } else {
                // 仅裁剪 scrollOffset 合法范围；不因选中项在视口上方而强制回滚
                scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));
            }
        }

        int getSelectedIndex() {
            return selectedIndex;
        }

        @Override
        protected void renderWidget(DrawContext ctx, int mouseX, int mouseY, float delta) {
            ctx.fill(getX() + 1, getY() + 1, getX() + getWidth() - 1, getY() + getHeight() - 1, 0x33000000);

            if (songs.isEmpty()) {
                String empty = interactionMode == SongListInteractionMode.ONLINE_SEARCH
                        ? (onlineSearching ? "搜索中…" : "输入关键词搜索网易云")
                        : "暂无音乐";
                ctx.drawText(textRenderer, Text.literal(empty), getX() + 8, getY() + 8, COLOR_TEXT_DIM, false);
                return;
            }

            int rowH = 24;
            int rows = visibleRows();
            int contentWidth = Math.max(10, getWidth() - 12);
            int nameMax = Math.max(6, contentWidth / 7);
            int metaMax = Math.max(8, contentWidth / 7);
            for (int i = 0; i < rows && (scrollOffset + i) < songs.size(); i++) {
                int idx = scrollOffset + i;
                NeteaseMusicAPI.SongInfo song = songs.get(idx);
                int y = getY() + 4 + i * rowH;

                boolean selected = idx == selectedIndex;
                if (interactionMode == SongListInteractionMode.LIBRARY
                        && !queueView && song != null && song.id != null) {
                    selected = selected || selectedSongIds.contains(song.id);
                }
                boolean hovered = mouseX >= getX() + 2 && mouseX <= getX() + getWidth() - 4
                        && mouseY >= y - 1 && mouseY <= y + rowH - 2;

                if (selected || hovered) {
                    ctx.fill(getX() + 2, y - 1, getX() + getWidth() - 3, y + rowH - 2,
                            selected ? 0x554ADE80 : 0x334ADE80);
                }

                drawAlbumArt(ctx, song.albumPic, getX() + 5, y + 1, 20);
                String name = song.name != null ? song.name : "未知";
                String meta = buildSongMeta(song);
                ctx.drawText(textRenderer, Text.literal(trim(name, nameMax)), getX() + 30, y + 2, COLOR_TEXT, false);
                ctx.drawText(textRenderer, Text.literal(trim(meta, metaMax)), getX() + 30, y + 13, COLOR_TEXT_DIM,
                        false);
            }

            if (songs.size() > rows) {
                int barH = getHeight() - 8;
                int thumbH = Math.max(10, barH * rows / songs.size());
                int maxScroll = songs.size() - rows;
                int thumbY = getY() + 4 + (barH - thumbH) * scrollOffset / maxScroll;
                int barX = getX() + getWidth() - 4;
                ctx.fill(barX, getY() + 4, barX + 2, getY() + 4 + barH, SCROLLBAR_BG);
                ctx.fill(barX, thumbY, barX + 2, thumbY + thumbH, SCROLLBAR_THUMB);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!isMouseOver(mouseX, mouseY)) {
                return false;
            }
            if (button != 0) {
                return false;
            }

            int rowH = 24;
            int rows = visibleRows();
            for (int i = 0; i < rows && (scrollOffset + i) < songs.size(); i++) {
                int idx = scrollOffset + i;
                int y = getY() + 4 + i * rowH;
                if (mouseY >= y - 1 && mouseY <= y + rowH - 2) {
                    NeteaseMusicAPI.SongInfo song = songs.get(idx);
                    String songId = (song != null && song.id != null && !song.id.isBlank())
                            ? song.id
                            : ("idx_" + idx);
                    String clickKey = (interactionMode == SongListInteractionMode.ONLINE_SEARCH
                            ? "online:"
                            : (queueView ? "q:" : "s:")) + songId;
                    long now = System.currentTimeMillis();
                    boolean isDoubleClick = clickKey.equals(lastClickedSongKey) && (now - lastSongClickMs) <= 250L;

                    selectedIndex = idx;
                    if (interactionMode == SongListInteractionMode.LIBRARY) {
                        onSelectSong(idx);
                    }
                    // 点击行本就在视口内，无需强制滚动
                    lastClickedSongKey = clickKey;
                    lastSongClickMs = now;

                    if (isDoubleClick) {
                        if (interactionMode == SongListInteractionMode.ONLINE_SEARCH) {
                            playOnlineSearchSelection();
                        } else {
                            handlePlaySelectedSong();
                        }
                    }
                    return true;
                }
            }

            return false;
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
            if (!isMouseOver(mouseX, mouseY)) {
                return false;
            }

            int maxScroll = Math.max(0, songs.size() - visibleRows());
            if (maxScroll <= 0) {
                return true;
            }
            // 支持滚轮步进；选中高亮与滚动解耦，允许把选中项滚出视口
            int delta = verticalAmount > 0 ? -1 : (verticalAmount < 0 ? 1 : 0);
            if (delta != 0) {
                // 加速：一次滚多行更跟手（幅度随滚轮，至少 1）
                int steps = Math.max(1, (int) Math.round(Math.abs(verticalAmount)));
                scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset + delta * steps));
            }
            return true;
        }

        @Override
        protected void appendClickableNarrations(
                net.minecraft.client.gui.screen.narration.NarrationMessageBuilder builder) {
        }

        private int visibleRows() {
            return Math.max(1, (getHeight() - 8) / 24);
        }
    }

    private class PlaylistListWidget extends ClickableWidget {
        private final List<SongListUpdatePacket.PlaylistEntry> playlists = new ArrayList<>();
        private int scrollOffset = 0;
        private int selectedIndex = -1;

        PlaylistListWidget(int x, int y, int width, int height,
                List<SongListUpdatePacket.PlaylistEntry> initialEntries) {
            super(x, y, width, height, Text.literal("歌单列表"));
            updatePlaylists(initialEntries);
        }

        void updatePlaylists(List<SongListUpdatePacket.PlaylistEntry> source) {
            playlists.clear();
            if (source != null) {
                playlists.addAll(source);
            }
            int maxScroll = Math.max(0, playlists.size() - visibleRows());
            scrollOffset = Math.max(0, Math.min(scrollOffset, maxScroll));
            if (selectedIndex >= playlists.size()) {
                selectedIndex = playlists.isEmpty() ? -1 : playlists.size() - 1;
            }
        }

        /**
         * 同步歌单选中索引。tick 高频调用，禁止改 scrollOffset（否则无法滚离选中项）。
         */
        void setSelectedPlaylistId(String playlistId) {
            if (playlistId == null || playlistId.isBlank()) {
                if (selectedIndex < 0 && !playlists.isEmpty()) {
                    selectedIndex = 0;
                }
                return;
            }
            for (int i = 0; i < playlists.size(); i++) {
                SongListUpdatePacket.PlaylistEntry entry = playlists.get(i);
                if (entry != null && playlistId.equals(entry.playlistId())) {
                    selectedIndex = i;
                    return;
                }
            }
        }

        @Override
        protected void renderWidget(DrawContext ctx, int mouseX, int mouseY, float delta) {
            ctx.fill(getX() + 1, getY() + 1, getX() + getWidth() - 1, getY() + getHeight() - 1, 0x33000000);

            if (playlists.isEmpty()) {
                ctx.drawText(textRenderer, Text.literal("暂无歌单"), getX() + 8, getY() + 8, COLOR_TEXT_DIM, false);
                return;
            }

            int rowH = 24;
            int rows = visibleRows();
            for (int i = 0; i < rows && (scrollOffset + i) < playlists.size(); i++) {
                int idx = scrollOffset + i;
                SongListUpdatePacket.PlaylistEntry playlist = playlists.get(idx);
                int y = getY() + 4 + i * rowH;

                boolean selected = idx == selectedIndex;
                boolean hovered = mouseX >= getX() + 2 && mouseX <= getX() + getWidth() - 4
                        && mouseY >= y - 1 && mouseY <= y + rowH - 2;

                if (selected || hovered) {
                    ctx.fill(getX() + 2, y - 1, getX() + getWidth() - 3, y + rowH - 2,
                            selected ? 0x554ADE80 : 0x334ADE80);
                }

                String name = playlist != null && playlist.name() != null && !playlist.name().isBlank()
                        ? playlist.name()
                        : "未命名歌单";
                String source = playlist != null && playlist.source() != null ? playlist.source() : "local";
                int trackCount = playlist != null ? Math.max(0, playlist.trackCount()) : 0;
                boolean current = playlist != null
                        && currentPlaylistId != null
                        && !currentPlaylistId.isBlank()
                        && currentPlaylistId.equals(playlist.playlistId());

                String title = trimToPixelWidth(name, Math.max(10, getWidth() - 22));
                String meta = trimToPixelWidth("[" + source + "] " + trackCount + " 首" + (current ? "  当前" : ""),
                        Math.max(10, getWidth() - 12));
                ctx.drawText(textRenderer, Text.literal(title), getX() + 6, y + 2, COLOR_TEXT, false);
                ctx.drawText(textRenderer, Text.literal(meta), getX() + 6, y + 13, COLOR_TEXT_DIM, false);
            }

            if (playlists.size() > rows) {
                int barH = getHeight() - 8;
                int thumbH = Math.max(10, barH * rows / playlists.size());
                int maxScroll = playlists.size() - rows;
                int thumbY = getY() + 4 + (barH - thumbH) * scrollOffset / maxScroll;
                int barX = getX() + getWidth() - 4;
                ctx.fill(barX, getY() + 4, barX + 2, getY() + 4 + barH, SCROLLBAR_BG);
                ctx.fill(barX, thumbY, barX + 2, thumbY + thumbH, SCROLLBAR_THUMB);
            }
        }

        @Override
        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            if (!isMouseOver(mouseX, mouseY)) {
                return false;
            }

            int rowH = 24;
            int rows = visibleRows();
            for (int i = 0; i < rows && (scrollOffset + i) < playlists.size(); i++) {
                int idx = scrollOffset + i;
                int y = getY() + 4 + i * rowH;
                if (mouseY >= y - 1 && mouseY <= y + rowH - 2) {
                    SongListUpdatePacket.PlaylistEntry entry = playlists.get(idx);
                    if (entry == null || entry.playlistId() == null || entry.playlistId().isBlank()) {
                        return true;
                    }

                    long now = System.currentTimeMillis();
                    boolean sameItem = entry.playlistId().equals(lastClickedPlaylistId);
                    boolean isDoubleClick = sameItem && (now - lastPlaylistClickMs) <= 250L;

                    selectedIndex = idx;
                    selectedPlaylistIndex = idx;
                    selectedPlaylistId = entry.playlistId();
                    lastClickedPlaylistId = entry.playlistId();
                    lastPlaylistClickMs = now;

                    if (isDoubleClick) {
                        openSelectedPlaylist();
                    } else {
                        showStatus("已选中歌单: " + trim(entry.name() != null ? entry.name() : entry.playlistId(), 12));
                    }
                    return true;
                }
            }

            return false;
        }

        @Override
        public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
            if (!isMouseOver(mouseX, mouseY)) {
                return false;
            }

            int maxScroll = Math.max(0, playlists.size() - visibleRows());
            if (maxScroll <= 0) {
                return true;
            }
            int delta = verticalAmount > 0 ? -1 : (verticalAmount < 0 ? 1 : 0);
            if (delta != 0) {
                int steps = Math.max(1, (int) Math.round(Math.abs(verticalAmount)));
                scrollOffset = Math.max(0, Math.min(maxScroll, scrollOffset + delta * steps));
            }
            return true;
        }

        @Override
        protected void appendClickableNarrations(
                net.minecraft.client.gui.screen.narration.NarrationMessageBuilder builder) {
        }

        private int visibleRows() {
            return Math.max(1, (getHeight() - 8) / 24);
        }
    }

    private String buildSongMeta(NeteaseMusicAPI.SongInfo song) {
        String sourceLabel = detectSongSource(song);
        String artist = (song.artist != null && !song.artist.isBlank()) ? song.artist : "未知歌手";
        String durationText = "--:--";
        if (song.duration > 0) {
            durationText = formatTime((int) Math.min(Integer.MAX_VALUE, song.duration));
        }

        if (song.album != null && !song.album.isBlank()) {
            return sourceLabel + " · " + artist + " · " + trim(song.album, 8) + " · " + durationText;
        }

        return sourceLabel + " · " + artist + " · " + durationText;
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
