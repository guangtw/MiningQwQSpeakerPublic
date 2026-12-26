package com.example.data;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.world.PersistentState;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Server-authoritative music catalog and library shared by every dimension in one save. */
public final class WorldMusicLibraryState extends PersistentState {
    public static final String STORAGE_KEY = "miningqwq_music_library";
    public static final int CURRENT_SCHEMA_VERSION = 1;
    public static final Type<WorldMusicLibraryState> TYPE = new Type<>(
            WorldMusicLibraryState::new,
            WorldMusicLibraryState::fromNbt,
            null);

    private int schemaVersion = CURRENT_SCHEMA_VERSION;
    private long revision;
    private boolean legacyConfigImported;
    private final LinkedHashMap<String, WorldSong> songs = new LinkedHashMap<>();
    private final LinkedHashSet<String> librarySongIds = new LinkedHashSet<>();
    private final LinkedHashSet<String> favoriteSongIds = new LinkedHashSet<>();
    private final LinkedHashMap<String, WorldPlaylist> playlists = new LinkedHashMap<>();
    private final LinkedHashSet<String> migratedConsoleKeys = new LinkedHashSet<>();

    public static WorldMusicLibraryState get(ServerWorld world) {
        if (world == null || world.getServer() == null) {
            throw new IllegalArgumentException("Server world is required");
        }
        ServerWorld overworld = world.getServer().getOverworld();
        return overworld.getPersistentStateManager().getOrCreate(TYPE, STORAGE_KEY);
    }

    public static WorldMusicLibraryState fromNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup lookup) {
        WorldMusicLibraryState state = new WorldMusicLibraryState();
        state.schemaVersion = nbt.contains("SchemaVersion") ? nbt.getInt("SchemaVersion") : 1;
        state.revision = Math.max(0L, nbt.getLong("Revision"));
        state.legacyConfigImported = nbt.getBoolean("LegacyConfigImported");

        boolean repaired = false;
        NbtList songList = nbt.getList("Songs", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < songList.size(); i++) {
            NbtCompound entry = songList.getCompound(i);
            WorldSong song = readSong(entry);
            if (song.isValid()) {
                state.songs.put(song.id(), song);
                repaired |= song.playUrl().isEmpty() && !entry.getString("PlayUrl").isBlank()
                        || song.albumPic().isEmpty() && !entry.getString("AlbumPic").isBlank();
            }
        }
        state.librarySongIds.addAll(readStrings(nbt, "LibrarySongIds"));
        state.favoriteSongIds.addAll(readStrings(nbt, "FavoriteSongIds"));
        state.favoriteSongIds.retainAll(state.songs.keySet());
        state.librarySongIds.retainAll(state.songs.keySet());

        NbtList playlistList = nbt.getList("Playlists", NbtElement.COMPOUND_TYPE);
        for (int i = 0; i < playlistList.size(); i++) {
            NbtCompound entry = playlistList.getCompound(i);
            WorldPlaylist playlist = new WorldPlaylist(
                    entry.getString("PlaylistId"),
                    entry.getString("Name"),
                    entry.getString("Source"),
                    readStrings(entry, "TrackSongIds"),
                    entry.getString("CoverUrl"));
            if (playlist.isValid()) {
                state.playlists.put(playlist.playlistId(), playlist);
                repaired |= playlist.coverUrl().isEmpty() && !entry.getString("CoverUrl").isBlank();
            }
        }
        state.migratedConsoleKeys.addAll(readStrings(nbt, "MigratedConsoles"));
        // Let the next normal save replace removed temporary links even if nobody
        // edits the catalog. Never trigger a rewrite of an unknown future schema.
        state.setDirty(repaired && state.schemaVersion == CURRENT_SCHEMA_VERSION);
        return state;
    }

    @Override
    public NbtCompound writeNbt(NbtCompound nbt, RegistryWrapper.WrapperLookup lookup) {
        nbt.putInt("SchemaVersion", schemaVersion);
        nbt.putLong("Revision", revision);
        nbt.putBoolean("LegacyConfigImported", legacyConfigImported);

        NbtList songList = new NbtList();
        for (WorldSong song : songs.values()) {
            songList.add(writeSong(song));
        }
        nbt.put("Songs", songList);
        nbt.put("LibrarySongIds", writeStrings(librarySongIds));
        nbt.put("FavoriteSongIds", writeStrings(favoriteSongIds));

        NbtList playlistList = new NbtList();
        for (WorldPlaylist playlist : playlists.values()) {
            NbtCompound entry = new NbtCompound();
            entry.putString("PlaylistId", playlist.playlistId());
            entry.putString("Name", playlist.name());
            entry.putString("Source", playlist.source());
            entry.put("TrackSongIds", writeStrings(playlist.trackSongIds()));
            entry.putString("CoverUrl", playlist.coverUrl());
            playlistList.add(entry);
        }
        nbt.put("Playlists", playlistList);
        nbt.put("MigratedConsoles", writeStrings(migratedConsoleKeys));
        return nbt;
    }

    public boolean upsertCatalogSong(WorldSong song) {
        if (song == null || !song.isValid() || (songs.size() >= CatalogFields.SONGS && !songs.containsKey(song.id()))) {
            return false;
        }
        WorldSong merged = mergeSong(songs.get(song.id()), song);
        if (merged.equals(songs.get(song.id()))) {
            return false;
        }
        songs.put(song.id(), merged);
        changed();
        return true;
    }

    public boolean addToLibrary(String songId) {
        String id = CatalogFields.id(songId);
        if (!songs.containsKey(id) || !librarySongIds.add(id)) {
            return false;
        }
        changed();
        return true;
    }

    public boolean setFavorite(String songId, boolean favorite) {
        String id = CatalogFields.id(songId);
        if (!songs.containsKey(id)) {
            return false;
        }
        boolean changed = favorite ? favoriteSongIds.add(id) : favoriteSongIds.remove(id);
        if (!changed) {
            return false;
        }
        if (favorite) {
            librarySongIds.add(id);
        }
        changed();
        return true;
    }

    public boolean putPlaylist(WorldPlaylist playlist) {
        if (playlist == null || !playlist.isValid() || (playlists.size() >= CatalogFields.PLAYLISTS && !playlists.containsKey(playlist.playlistId()))) {
            return false;
        }
        if (playlist.equals(playlists.get(playlist.playlistId()))) {
            return false;
        }
        playlists.put(playlist.playlistId(), playlist);
        changed();
        return true;
    }

    /** Remove membership only. Songs can still be referenced by other lists, favourites and queues. */
    public boolean removeFromPlaylist(String playlistId, java.util.Set<String> ids) {
        var list=getPlaylist(playlistId);
        if (list==null || ids.isEmpty()) return false;
        var keep=list.trackSongIds().stream().filter(id->!ids.contains(id)).toList();
        return putPlaylist(new WorldPlaylist(list.playlistId(),list.name(),list.source(),keep,list.coverUrl()));
    }

    public boolean renameSong(String songId, String newName) {
        String id = CatalogFields.id(songId);
        String name = clean(newName);
        WorldSong current = songs.get(id);
        if (current == null || name.isBlank() || name.equals(current.name())) {
            return false;
        }
        songs.put(id, new WorldSong(current.id(), name, current.artist(), current.album(),
                current.playUrl(), current.duration(), current.albumPic()));
        changed();
        return true;
    }

    public boolean removeSong(String songId) {
        String id = CatalogFields.id(songId);
        if (id.isBlank() || songs.remove(id) == null) {
            return false;
        }
        librarySongIds.remove(id);
        favoriteSongIds.remove(id);
        for (Map.Entry<String, WorldPlaylist> entry : new ArrayList<>(playlists.entrySet())) {
            WorldPlaylist playlist = entry.getValue();
            if (!playlist.trackSongIds().contains(id)) {
                continue;
            }
            ArrayList<String> tracks = new ArrayList<>(playlist.trackSongIds());
            tracks.removeIf(id::equals);
            playlists.put(entry.getKey(), new WorldPlaylist(
                    playlist.playlistId(), playlist.name(), playlist.source(), tracks, playlist.coverUrl()));
        }
        changed();
        return true;
    }

    public boolean removePlaylist(String playlistId) {
        if (playlists.remove(clean(playlistId)) == null) {
            return false;
        }
        changed();
        return true;
    }

    public boolean mergeLegacyConsole(String consoleKey,
            Collection<WorldSong> legacySongs,
            Collection<String> legacyLibraryIds,
            Collection<WorldPlaylist> legacyPlaylists) {
        String key = clean(consoleKey);
        if (key.isBlank() || migratedConsoleKeys.contains(key)) {
            return false;
        }
        if (legacySongs != null) {
            for (WorldSong song : legacySongs) {
                upsertCatalogSong(song);
            }
        }
        if (legacyLibraryIds != null) {
            for (String id : legacyLibraryIds) {
                addToLibrary(id);
            }
        }
        if (legacyPlaylists != null) {
            for (WorldPlaylist playlist : legacyPlaylists) {
                putPlaylist(playlist);
            }
        }
        migratedConsoleKeys.add(key);
        changed();
        return true;
    }

    public WorldSong getSong(String songId) {
        return songs.get(clean(songId));
    }

    public WorldPlaylist getPlaylist(String playlistId) {
        return playlists.get(clean(playlistId));
    }

    public boolean isInLibrary(String songId) {
        return librarySongIds.contains(clean(songId));
    }

    public boolean isFavorite(String songId) {
        return favoriteSongIds.contains(clean(songId));
    }

    public boolean hasMigratedConsole(String consoleKey) {
        return migratedConsoleKeys.contains(clean(consoleKey));
    }

    public Map<String, WorldSong> songsSnapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(songs));
    }

    public Set<String> librarySongIdsSnapshot() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(librarySongIds));
    }

    public Set<String> favoriteSongIdsSnapshot() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(favoriteSongIds));
    }

    public List<WorldPlaylist> playlistsSnapshot() {
        return List.copyOf(playlists.values());
    }

    public long getRevision() {
        return revision;
    }

    public boolean isLegacyConfigImported() {
        return legacyConfigImported;
    }

    public void markLegacyConfigImported() {
        if (!legacyConfigImported) {
            legacyConfigImported = true;
            changed();
        }
    }

    private void changed() {
        revision++;
        markDirty();
    }

    private static WorldSong mergeSong(WorldSong existing, WorldSong incoming) {
        if (existing == null) {
            return incoming;
        }
        return new WorldSong(
                incoming.id(),
                prefer(incoming.name(), existing.name()),
                prefer(incoming.artist(), existing.artist()),
                prefer(incoming.album(), existing.album()),
                prefer(incoming.playUrl(), existing.playUrl()),
                incoming.duration() > 0 ? incoming.duration() : existing.duration(),
                prefer(incoming.albumPic(), existing.albumPic()));
    }

    private static NbtCompound writeSong(WorldSong song) {
        NbtCompound entry = new NbtCompound();
        entry.putString("Id", song.id());
        entry.putString("Name", song.name());
        entry.putString("Artist", song.artist());
        entry.putString("Album", song.album());
        entry.putString("PlayUrl", song.playUrl());
        entry.putLong("Duration", song.duration());
        entry.putString("AlbumPic", song.albumPic());
        return entry;
    }

    private static WorldSong readSong(NbtCompound entry) {
        return new WorldSong(
                entry.getString("Id"),
                entry.getString("Name"),
                entry.getString("Artist"),
                entry.getString("Album"),
                entry.getString("PlayUrl"),
                entry.getLong("Duration"),
                entry.getString("AlbumPic"));
    }

    private static NbtList writeStrings(Collection<String> values) {
        NbtList list = new NbtList();
        if (values != null) {
            for (String value : values) {
                String cleanValue = clean(value);
                if (!cleanValue.isBlank()) {
                    list.add(NbtString.of(cleanValue));
                }
            }
        }
        return list;
    }

    private static List<String> readStrings(NbtCompound nbt, String key) {
        NbtList list = nbt.getList(key, NbtElement.STRING_TYPE);
        ArrayList<String> values = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            String value = clean(list.getString(i));
            if (!value.isBlank()) {
                values.add("MigratedConsoles".equals(key) ? value : CatalogFields.id(value));
            }
        }
        return values;
    }

    private static String prefer(String preferred, String fallback) {
        return preferred == null || preferred.isBlank() ? clean(fallback) : preferred;
    }

    private static String clean(String value) {
        return value == null ? "" : value.trim();
    }
}
