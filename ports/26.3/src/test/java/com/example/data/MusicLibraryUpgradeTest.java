package com.example.data;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.storage.SavedDataStorage;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class MusicLibraryUpgradeTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @BeforeClass
    public static void bootstrap() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    public void migratesOldFilenameAndRetainsSongsFavoritesPlaylistOrderAndRevision() throws IOException {
        Path folder = temp.newFolder("data").toPath();
        WorldMusicLibraryState old = new WorldMusicLibraryState();
        old.upsertCatalogSong(new WorldSong("a", "Song A", "Artist", "", "https://example.test/a", 30L, ""));
        old.upsertCatalogSong(new WorldSong("b", "Song B", "Artist", "", "https://example.test/b", 45L, ""));
        old.setFavorite("a", true);
        old.putPlaylist(new WorldPlaylist("p", "List", "local", List.of("b", "a"), ""));
        CompoundTag container = new CompoundTag();
        container.put("data", old.save(new CompoundTag(), null));
        Path legacyFile = folder.resolve("miningqwq_music_library.dat");
        NbtIo.writeCompressed(container, legacyFile);
        byte[] original = Files.readAllBytes(legacyFile);

        try (SavedDataStorage storage = new SavedDataStorage(folder, null, RegistryAccess.EMPTY)) {
            WorldMusicLibraryState imported = WorldMusicLibraryState.getOrMigrate(storage, folder);
            assertSame(imported, WorldMusicLibraryState.getOrMigrate(storage, folder));
            assertTrue(imported.isDirty());
            storage.saveAndJoin();
        }
        Path modern = folder.resolve("miningqwq/music_library.dat");
        CompoundTag saved = NbtIo.readCompressed(modern, NbtAccounter.unlimitedHeap());
        WorldMusicLibraryState decoded = WorldMusicLibraryState.TYPE.codec()
                .parse(NbtOps.INSTANCE, saved.getCompound("data").orElseThrow()).getOrThrow();
        assertEquals(old.getRevision(), decoded.getRevision());
        assertEquals(old.getSong("a"), decoded.getSong("a"));
        assertTrue(decoded.isFavorite("a"));
        assertEquals(List.of("b", "a"), decoded.getPlaylist("p").trackSongIds());
        assertArrayEquals(original, Files.readAllBytes(legacyFile));
    }

    @Test
    public void rejectsDamagedLegacyPayloadWithoutWritingAnEmptyReplacement() throws IOException {
        Path folder = temp.newFolder("damaged").toPath();
        NbtIo.writeCompressed(new CompoundTag(), folder.resolve("miningqwq_music_library.dat"));
        try (SavedDataStorage storage = new SavedDataStorage(folder, null, RegistryAccess.EMPTY)) {
            assertThrows(IllegalStateException.class, () -> WorldMusicLibraryState.getOrMigrate(storage, folder));
            storage.saveAndJoin();
        }
        assertFalse(Files.exists(folder.resolve("miningqwq/music_library.dat")));
    }
}
