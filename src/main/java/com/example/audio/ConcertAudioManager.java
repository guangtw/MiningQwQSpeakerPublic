package com.example.audio;

import com.example.util.MediaDiagnostics;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.SpeakerBlockEntity;
import com.example.util.LoadedWorldAccess;
import com.example.network.SpeakerPlayPacket;
import com.example.network.StopSpeakerPacket;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 音乐会音频管理器 - 中央控制，服务器权威
 * 
 * 职责：
 * 1. 管理所有活跃的音乐控制台
 * 2. 协调多音箱同步播放
 * 3. 计算声场效果（距离衰减、延迟）
 * 4. 简化状态同步
 * 
 * 不使用真实DSP，所有效果都是感知级的。
 */
public class ConcertAudioManager {

    private static final Logger LOGGER = LoggerFactory.getLogger(ConcertAudioManager.class);
    // 活跃控制台映射：世界维度 -> 控制台位置列表
    private static final Map<RegistryKey<World>, Set<BlockPos>> activeConsoles = new ConcurrentHashMap<>();

    // 自动连接音箱索引：世界维度 -> 音箱位置列表
    private static final Map<RegistryKey<World>, Set<BlockPos>> registeredSpeakers = new ConcurrentHashMap<>();

    // BlockEntity 装载回调只入队；热加入必须等正常 server tick，禁止在 chunk future 内扫描世界。
    private static final Set<DeviceAddress> pendingSpeakerAttachments = ConcurrentHashMap.newKeySet();

    // 共享直链有真实读取者：播放前补发 + 玩家加入补发；不持久化、不保存 Cookie。
    private static final SharedPlayUrlRelay sharedPlayUrls = new SharedPlayUrlRelay(SharedPlayUrlCache.TTL_MS);

    private record DeviceAddress(RegistryKey<World> worldKey, BlockPos pos) {
    }

    /** Opt-in is per connection. A provider only learns the requested song ID. */
    public static void volunteer(java.util.UUID player) {
        sharedPlayUrls.volunteer(player);
    }

    public static void withdrawSharedPlayUrls(MinecraftServer server,java.util.UUID player) {
        for (String id:sharedPlayUrls.withdraw(player))
            sendShared(server,com.example.network.SharedPlayUrlPacket.forget(id));
    }

    public static void acceptSharedPlayUrl(MinecraftServer server,java.util.UUID player,
            com.example.network.SharedPlayUrlPacket packet) {
        String id=packet.songId();
        if (!id.matches("[0-9]{1,64}")) return;
        if (packet.playUrl().isEmpty()) {
            if (sharedPlayUrls.decline(player,id)) sendShared(server,com.example.network.SharedPlayUrlPacket.forget(id));
            return;
        }
        if (!packet.level().matches("[A-Za-z0-9_-]{0,32}") || packet.br()<0) return;
        var accepted=sharedPlayUrls.answer(player,id,packet.playUrl(),packet.level(),packet.br(),System.currentTimeMillis());
        if (accepted!=null) sendShared(server,packet);
    }

    private static void sendShared(MinecraftServer server,com.example.network.SharedPlayUrlPacket packet) {
        if (server==null || server.getPlayerManager()==null) return;
        for (var player:server.getPlayerManager().getPlayerList()) {
            if (net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.canSend(player,packet.getId()))
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player,packet);
        }
    }

    // 服务器实例
    private static MinecraftServer server;
    private static final Map<UUID, SpeakerDeliveryTracker<RegistryKey<World>, BlockPos>> listeners = new HashMap<>();
    private static final int LISTENER_UPDATE_TICKS = 5;

    /** 在起始区块准备前重置上一局运行态。 */
    public static void onServerStarting(MinecraftServer minecraftServer) {
        com.example.util.SaveSafety.suppressDirtyWrites(false);
        server = minecraftServer;
        activeConsoles.clear();
        registeredSpeakers.clear();
        pendingSpeakerAttachments.clear();
        sharedPlayUrls.clear();
        listeners.clear();
        LOGGER.info("[ConcertAudioManager] Server starting");
    }

    /** 服务器完成启动时调用；不得清除起始区块准备阶段已经注册的 BE。 */
    public static void onServerStarted(MinecraftServer minecraftServer) {
        server = minecraftServer;
        LOGGER.info("[ConcertAudioManager] Server started");
    }

    /**
     * 服务器停止时调用。
     * 只用静默清理：禁止 stopPlayback 发包/markDirty，避免与「Saving worlds」抢写 chunk。
     */
    public static void onServerStopping(MinecraftServer minecraftServer) {
        // 最先掐断 markDirty，再清运行时态（防止 silence 路径间接脏写）
        com.example.util.SaveSafety.suppressDirtyWrites(true);
        try {
            for (Map.Entry<RegistryKey<World>, Set<BlockPos>> entry : activeConsoles.entrySet()) {
                ServerWorld world = minecraftServer != null ? minecraftServer.getWorld(entry.getKey()) : null;
                if (world == null) {
                    continue;
                }
                for (BlockPos pos : new ArrayList<>(entry.getValue())) {
                    MusicConsoleBlockEntity console = LoadedWorldAccess.getBlockEntity(
                            world, pos, MusicConsoleBlockEntity.class);
                    if (console != null) {
                        console.silenceForShutdown();
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.error("[ConcertAudioManager] shutdown silence failed: " + MediaDiagnostics.failure(t));
        }
        // 音箱只清内存播放态，绝不 markDirty / 发包
        try {
            for (Map.Entry<RegistryKey<World>, Set<BlockPos>> entry : registeredSpeakers.entrySet()) {
                ServerWorld world = minecraftServer != null ? minecraftServer.getWorld(entry.getKey()) : null;
                if (world == null) {
                    continue;
                }
                for (BlockPos pos : new ArrayList<>(entry.getValue())) {
                    SpeakerBlockEntity speaker = LoadedWorldAccess.getBlockEntity(
                            world, pos, SpeakerBlockEntity.class);
                    if (speaker != null) {
                        speaker.syncPlayStateFromServer(false, 0, speaker.getTotalDuration(), 0L);
                    }
                }
            }
        } catch (Throwable t) {
            LOGGER.error("[ConcertAudioManager] speaker silence failed: " + MediaDiagnostics.failure(t));
        }
        activeConsoles.clear();
        registeredSpeakers.clear();
        pendingSpeakerAttachments.clear();
        sharedPlayUrls.clear();
        listeners.clear();
        server = null;
        LOGGER.info("[ConcertAudioManager] Server stopping");
    }

    /**
     * 每tick更新
     */
    public static void tick(MinecraftServer minecraftServer) {
        // 退档 / saveAll 存盘窗口：立刻停音频逻辑，禁止触碰 BE
        if (com.example.util.SaveSafety.shouldHaltGameplaySystems(minecraftServer)) {
            return;
        }
        processPendingSpeakerAttachments();
        updateAllConsoles();
        updateAllSpeakers();
        if (minecraftServer.getTicks() % LISTENER_UPDATE_TICKS == 0) {
            reconcileListeners(minecraftServer);
        }
    }

    public static void onPlayerJoined(ServerPlayerEntity player) {
        if (player == null || player.getServerWorld() == null) {
            return;
        }

        ServerWorld world = player.getServerWorld();
        Set<BlockPos> consoles = activeConsoles.get(world.getRegistryKey());
        listeners.remove(player.getUuid());
        if (consoles == null || consoles.isEmpty()) {
            return;
        }

        for (BlockPos consolePos : new ArrayList<>(consoles)) {
            MusicConsoleBlockEntity console = LoadedWorldAccess.getBlockEntity(
                    world, consolePos, MusicConsoleBlockEntity.class);
            if (console == null || console.isRemoved()) {
                consoles.remove(consolePos);
                continue;
            }
            if (console.isPlaying()) {
                // 共享直链可能在一首长音频播放期间过期。玩家中途加入时重新准备一次，
                // 避免其只拿到外链/试听地址，随后虽收到扬声器状态却始终无法出声。
                prepareSharedPlayUrlForListener(world, console.getSourceUrl(), player);
            }
            console.syncPlaybackToPlayer(player);
        }
    }

    /** Play packets carry positions without a dimension. Stop old voices before sending any destination voice. */
    public static SpeakerDeliveryTracker<RegistryKey<World>, BlockPos> listenerFor(ServerPlayerEntity player) {
        var listener = listeners.computeIfAbsent(player.getUuid(), ignored -> new SpeakerDeliveryTracker<>());
        for (BlockPos oldSpeaker : listener.enterDimension(player.getWorld().getRegistryKey())) {
            StopSpeakerPacket.sendToPlayer(player, oldSpeaker);
        }
        return listener;
    }

    private static void reconcileListeners(MinecraftServer server) {
        Set<UUID> online = new HashSet<>();
        for (ServerWorld world : server.getWorlds()) {
            if (world.getPlayers().isEmpty()) continue;
            Map<BlockPos, MusicConsoleBlockEntity> playingConsoles = new HashMap<>();
            for (MusicConsoleBlockEntity console : getLoadedConsoles(world)) {
                if (console.isPlaying()) playingConsoles.put(console.getPos(), console);
            }
            List<SpeakerBlockEntity> speakers = playingConsoles.isEmpty() ? List.of() : getLoadedSpeakers(world);
            for (ServerPlayerEntity player : world.getPlayers()) {
                online.add(player.getUuid());
                if (!ServerPlayNetworking.canSend(player, SpeakerPlayPacket.PACKET_ID)) continue;
                var listener = listenerFor(player);
                Set<BlockPos> visible = new HashSet<>();
                Map<MusicConsoleBlockEntity, List<SpeakerBlockEntity>> missing = new HashMap<>();
                for (SpeakerBlockEntity speaker : speakers) {
                    MusicConsoleBlockEntity owner = playingConsoles.get(speaker.getConsolePos());
                    if (owner == null || (!speaker.isPlaying() && !speaker.isScheduled())
                            || !SpeakerPlayPacket.isWithinDeliveryRadius(player, speaker.getPos())) {
                        continue;
                    }
                    visible.add(speaker.getPos());
                    if (!listener.hasVoice(speaker.getPos(), owner.getPos(), owner.getActivePlaybackSyncEpoch())) {
                        missing.computeIfAbsent(owner, ignored -> new ArrayList<>()).add(speaker);
                    }
                }
                for (BlockPos oldSpeaker : listener.removeAbsent(visible)) {
                    StopSpeakerPacket.sendToPlayer(player, oldSpeaker);
                }
                for (var entry : missing.entrySet()) {
                    MusicConsoleBlockEntity console = entry.getKey();
                    if (!listener.hasConsole(console.getPos(), console.getActivePlaybackSyncEpoch())) {
                        prepareSharedPlayUrlForListener(world, console.getSourceUrl(), player);
                    }
                    console.syncSpeakersToPlayer(player, entry.getValue());
                }
            }
        }
        listeners.keySet().retainAll(online);
    }

    /**
     * 播放/恢复前优先补发已知直链；没有可用条目时请求同服账号客户端解析。
     */
    public static void prepareSharedPlayUrlForPlayback(ServerWorld world, String sourceUrl) {
        prepareSharedPlayUrlForListener(world, sourceUrl, null);
    }

    private static void prepareSharedPlayUrlForListener(ServerWorld world, String sourceUrl, ServerPlayerEntity listener) {
        if (world == null || sourceUrl == null || sourceUrl.isBlank()) {
            return;
        }
        if (!sourceUrl.matches("[0-9]{1,64}") && !com.example.util.SafeUrlPolicy.musicLink(sourceUrl)) return;
        String songId = NeteaseMusicAPI.extractSongIdFromUrl(sourceUrl);
        if ((songId == null || songId.isBlank()) && sourceUrl.matches("^\\d{6,}$")) {
            songId = sourceUrl.trim();
        }
        if (songId == null || songId.isBlank()) {
            return;
        }

        SharedPlayUrlRelay.Entry retained = sharedPlayUrls.get(songId, System.currentTimeMillis());
        if (retained != null) {
            com.example.network.SharedPlayUrlPacket packet = new com.example.network.SharedPlayUrlPacket(
                    retained.songId(), retained.url(), retained.level(), retained.br());
            if (listener != null) {
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(listener, packet);
                return;
            }
            for (ServerPlayerEntity player : world.getPlayers()) {
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(player, packet);
            }
            return;
        }

        MinecraftServer currentServer = world.getServer();
        if (currentServer == null || currentServer.getPlayerManager() == null) {
            return;
        }
        long now=System.currentTimeMillis();
        var provider=sharedPlayUrls.request(songId,now);
        if (provider==null) {
            if (listener!=null && sharedPlayUrls.waiting(songId,now))
                net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking.send(listener,
                        com.example.network.SharedPlayUrlPacket.waitFor(songId));
            return;
        }
        var player=currentServer.getPlayerManager().getPlayer(provider);
        if (player==null) {
            withdrawSharedPlayUrls(currentServer,provider);
            return;
        }
        sendShared(currentServer,com.example.network.SharedPlayUrlPacket.waitFor(songId));
        com.example.network.SharedPlayUrlPacket.request(player,songId);
    }

    /**
     * 注册控制台为活跃状态
     */
    public static void registerConsole(MusicConsoleBlockEntity console) {
        if (console == null || console.getWorld() == null || console.getWorld().isClient())
            return;

        RegistryKey<World> worldKey = console.getWorld().getRegistryKey();
        activeConsoles.computeIfAbsent(worldKey, k -> ConcurrentHashMap.newKeySet())
                .add(console.getPos().toImmutable());
    }

    /**
     * 注销控制台
     */
    public static void unregisterConsole(MusicConsoleBlockEntity console) {
        if (console == null || console.getWorld() == null)
            return;

        RegistryKey<World> worldKey = console.getWorld().getRegistryKey();
        Set<BlockPos> consoles = activeConsoles.get(worldKey);
        if (consoles != null) {
            consoles.remove(console.getPos());
            if (consoles.isEmpty()) {
                activeConsoles.remove(worldKey);
            }
        }
    }

    /**
     * 自动注册音箱
     */
    public static void registerSpeaker(SpeakerBlockEntity speaker) {
        if (speaker == null || speaker.getWorld() == null || speaker.getWorld().isClient()) {
            return;
        }

        RegistryKey<World> worldKey = speaker.getWorld().getRegistryKey();
        Set<BlockPos> indexedSpeakers = registeredSpeakers.computeIfAbsent(worldKey,
                k -> ConcurrentHashMap.newKeySet());
        BlockPos speakerPos = speaker.getPos().toImmutable();
        boolean isNewSpeaker = indexedSpeakers.add(speakerPos);

        // 同一音箱在 setWorld/cancelRemoval 等生命周期里会重复注册，
        // 仅首次加入索引时尝试热加入，避免重复下发同一轮播放包。
        if (!isNewSpeaker) {
            return;
        }

        // 即使已有玩家，也只在下一次正常 tick 处理；当前调用可能正处于 chunk future 完成阶段。
        if (speaker.getWorld() instanceof ServerWorld serverWorld && !serverWorld.getPlayers().isEmpty()) {
            pendingSpeakerAttachments.add(new DeviceAddress(worldKey, speakerPos));
        }
    }

    /**
     * 自动注销音箱
     */
    public static void unregisterSpeaker(SpeakerBlockEntity speaker) {
        if (speaker == null || speaker.getWorld() == null || speaker.getWorld().isClient()) {
            return;
        }

        RegistryKey<World> worldKey = speaker.getWorld().getRegistryKey();
        Set<BlockPos> speakers = registeredSpeakers.get(worldKey);
        if (speakers != null) {
            speakers.remove(speaker.getPos());
            if (speakers.isEmpty()) {
                registeredSpeakers.remove(worldKey);
            }
        }
        pendingSpeakerAttachments.remove(new DeviceAddress(worldKey, speaker.getPos()));
    }

    private static void processPendingSpeakerAttachments() {
        MinecraftServer currentServer = server;
        if (currentServer == null || pendingSpeakerAttachments.isEmpty()) {
            return;
        }
        for (DeviceAddress address : new ArrayList<>(pendingSpeakerAttachments)) {
            pendingSpeakerAttachments.remove(address);
            ServerWorld world = currentServer.getWorld(address.worldKey());
            if (world == null) {
                continue;
            }
            SpeakerBlockEntity speaker = LoadedWorldAccess.getBlockEntity(
                    world, address.pos(), SpeakerBlockEntity.class);
            if (speaker != null && !speaker.isRemoved()) {
                tryAttachSpeakerToActiveConsole(speaker);
            }
        }
    }

    /**
     * 更新所有活跃控制台
     */
    private static void updateAllConsoles() {
        MinecraftServer currentServer = server;
        if (currentServer == null) {
            return;
        }
        for (Map.Entry<RegistryKey<World>, Set<BlockPos>> entry : activeConsoles.entrySet()) {
            ServerWorld world = currentServer.getWorld(entry.getKey());
            Set<BlockPos> consoleSet = entry.getValue();
            if (world == null) {
                activeConsoles.remove(entry.getKey(), consoleSet);
                continue;
            }
            for (BlockPos pos : new ArrayList<>(consoleSet)) {
                MusicConsoleBlockEntity console = LoadedWorldAccess.getBlockEntity(
                        world, pos, MusicConsoleBlockEntity.class);
                if (console != null && !console.isRemoved()) {
                    console.serverTick();
                } else {
                    consoleSet.remove(pos);
                }
            }
        }
    }

    private static void updateAllSpeakers() {
        MinecraftServer currentServer = server;
        if (currentServer == null) {
            return;
        }
        for (Map.Entry<RegistryKey<World>, Set<BlockPos>> entry : registeredSpeakers.entrySet()) {
            ServerWorld world = currentServer.getWorld(entry.getKey());
            Set<BlockPos> speakerSet = entry.getValue();
            if (world == null) {
                registeredSpeakers.remove(entry.getKey(), speakerSet);
                continue;
            }
            for (BlockPos pos : new ArrayList<>(speakerSet)) {
                SpeakerBlockEntity speaker = LoadedWorldAccess.getBlockEntity(
                        world, pos, SpeakerBlockEntity.class);
                if (speaker != null && !speaker.isRemoved()) {
                    speaker.serverTick();
                } else {
                    speakerSet.remove(pos);
                }
            }
        }
    }

    private static void tryAttachSpeakerToActiveConsole(SpeakerBlockEntity speaker) {
        if (!(speaker.getWorld() instanceof ServerWorld world)) {
            return;
        }

        List<MusicConsoleBlockEntity> consoles = getLoadedConsoles(world);
        if (consoles.isEmpty()) {
            return;
        }

        List<SpeakerConsoleBinder.Candidate> candidates = new ArrayList<>();
        for (MusicConsoleBlockEntity console : consoles) {
            if (console == null || console.isRemoved()) {
                continue;
            }
            candidates.add(new SpeakerConsoleBinder.Candidate(
                    console.getPos(), console.binderPlacementOrder()));
        }

        BlockPos ownerPos = SpeakerConsoleBinder.pickNearestSpeaker(speaker.getPos(), candidates);
        if (ownerPos == null) {
            return;
        }
        MusicConsoleBlockEntity nearestConsole = LoadedWorldAccess.getBlockEntity(
                world, ownerPos, MusicConsoleBlockEntity.class);
        if (nearestConsole == null
                || !nearestConsole.isPlaying()
                || nearestConsole.getCurrentAudioSource().isEmpty()
                || nearestConsole.getSourceUrl().isEmpty()) {
            return;
        }

        if (nearestConsole.tryAttachSpeakerDuringPlayback(speaker)) {
            LOGGER.info("[ConcertAudioManager] 新音箱热加入播放: speaker=" + speaker.getPos() +
                    " console=" + nearestConsole.getPos());
        }
    }

    public static List<SpeakerBlockEntity> getLoadedSpeakers(World world) {
        List<SpeakerBlockEntity> result = new ArrayList<>();
        if (world == null || world.isClient()) {
            return result;
        }

        RegistryKey<World> worldKey = world.getRegistryKey();
        Set<BlockPos> indexed = registeredSpeakers.computeIfAbsent(worldKey, k -> ConcurrentHashMap.newKeySet());
        if (indexed.isEmpty()) {
            return result;
        }

        Set<BlockPos> acceptedLineArrayRoots = new HashSet<>();
        List<BlockPos> stale = new ArrayList<>();
        for (BlockPos speakerPos : indexed) {
            SpeakerBlockEntity speaker = LoadedWorldAccess.getBlockEntity(
                    world, speakerPos, SpeakerBlockEntity.class);
            if (speaker != null && !speaker.isRemoved()) {
                if (!speaker.isLineArrayType()) {
                    result.add(speaker);
                    continue;
                }

                BlockPos rootPos = speaker.getLineArrayRootPos();
                if (!acceptedLineArrayRoots.add(rootPos)) {
                    continue;
                }

                SpeakerBlockEntity root = LoadedWorldAccess.getBlockEntity(
                        world, rootPos, SpeakerBlockEntity.class);
                if (root != null && !root.isRemoved()) {
                    result.add(root);
                }
            } else {
                stale.add(speakerPos);
            }
        }

        if (!stale.isEmpty()) {
            indexed.removeAll(stale);
        }

        return result;
    }

    /**
     * 获取范围内控制台数量（音箱UI状态显示）
     */
    public static int getConsolesAround(World world, BlockPos center, int range) {
        if (world == null) {
            return 0;
        }
        Set<BlockPos> consoles = activeConsoles.get(world.getRegistryKey());
        if (consoles == null || consoles.isEmpty()) {
            return 0;
        }

        long rangeSq = (long) range * range;
        int count = 0;
        List<BlockPos> stale = new ArrayList<>();
        for (BlockPos consolePos : new ArrayList<>(consoles)) {
            MusicConsoleBlockEntity console = LoadedWorldAccess.getBlockEntity(
                    world, consolePos, MusicConsoleBlockEntity.class);
            if (console == null || console.isRemoved()) {
                stale.add(consolePos);
            } else if (center.getSquaredDistance(consolePos) <= rangeSq) {
                count++;
            }
        }
        consoles.removeAll(stale);
        return count;
    }

    /**
     * 获取当前世界中已加载的控制台实例。
     */
    public static List<MusicConsoleBlockEntity> getLoadedConsoles(World world) {
        if (world == null || world.isClient()) {
            return Collections.emptyList();
        }

        RegistryKey<World> worldKey = world.getRegistryKey();
        Set<BlockPos> indexed = activeConsoles.computeIfAbsent(worldKey, k -> ConcurrentHashMap.newKeySet());
        if (indexed.isEmpty()) {
            return Collections.emptyList();
        }

        List<MusicConsoleBlockEntity> consoles = new ArrayList<>();
        List<BlockPos> stale = new ArrayList<>();
        for (BlockPos consolePos : indexed) {
            MusicConsoleBlockEntity console = LoadedWorldAccess.getBlockEntity(
                    world, consolePos, MusicConsoleBlockEntity.class);
            if (console != null && !console.isRemoved()) {
                consoles.add(console);
            } else {
                stale.add(consolePos);
            }
        }

        if (!stale.isEmpty()) {
            indexed.removeAll(stale);
        }

        return consoles;
    }
}
