package com.example.network;

import com.example.MiningQwQMod;

/**
 * 网络包注册中心 - 简化版
 * 
 * 负责注册所有客户端-服务器通信的网络包
 */
public class ModPackets {

    public static void register() {
        MiningQwQMod.LOGGER.info("Registering network packets...");

        // 歌曲管理包
        AddSongPacket.register();
        com.example.stagelink.StageSignal.register();
        SongListUpdatePacket.register();
        WorldLibrarySnapshotPacket.register();
        ConsoleQueueStatePacket.register();
        StageRigPacket.register();
        StageArtPacket.register();
        LampEditPacket.register();
        WorldLibraryRequestPacket.register();
        WorldLibraryCommandPacket.register();
        ConsoleQueueCommandPacket.register();
        PlaylistImportProgressPacket.register();
        RequestSongListPacket.register();
        ImportNeteasePlaylistPacket.register();

        // 设置包
        SaveSettingsPacket.register();
        SetMasterVolumePacket.register();
        ConsoleControlPacket.register();
        OpenRemoteConsolePacket.register();
        RemoteConsoleListPacket.register();

        // 播放状态包（统一时间轴）
        AudioStatePacket.register();

        // 多音箱播放包（核心声场功能）
        SpeakerPlayPacket.register();
        StopSpeakerPacket.register();
        UpdateSpeakerSettingsPacket.register();

        // 共享播放直链（一人登录 VIP，同场玩家同音质）
        SharedPlayUrlPacket.register();

        // 网页屏幕包
        SetWebScreenUrlPacket.register();
        ScreenInputPacket.register();
        ScreenMediaDiscoveredPacket.register();

        // 巨幕歌词同步（S2C 元数据 + LRC 正文）
        StageLyricsSyncPacket.register();
        StagePlaybackReportPacket.register();
        StagePlaybackSyncPacket.register();

        MiningQwQMod.LOGGER.info("Network packets registered!");
    }
}
