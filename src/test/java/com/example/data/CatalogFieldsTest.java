package com.example.data;

import org.junit.Test;
import static org.junit.Assert.*;

public class CatalogFieldsTest {
    @Test public void legacyIdsKeepDistinctReferencesAndSignedUrlsAreNotTruncated() {
        String prefix = "x".repeat(500);
        WorldSong song = new WorldSong(prefix, prefix, "x".repeat(255) + "😀", "", prefix.repeat(10), 1, "");
        assertEquals(256, song.name().length());
        assertEquals(255, song.artist().length());
        assertEquals("", song.playUrl());
        assertNotEquals(song.id(), CatalogFields.id(prefix + "2"));
        assertEquals(song.id(), new com.example.audio.queue.QueueEntry(1, prefix).songId());
    }

    @Test public void legacyNbtAndLongIncomingFieldsCanStillBeEncoded() {
        String longField = "旧".repeat(500);
        var buf = new net.minecraft.network.PacketByteBuf(io.netty.buffer.Unpooled.buffer());
        try {
            var pos = new net.minecraft.util.math.BlockPos(3, 4, 5);
            for (String id : new String[]{"42", longField}) {
                buf.writeBlockPos(pos);
                buf.writeString(id);
                for (int i=0; i<4; i++) buf.writeString(longField);
                buf.writeLong(123L);
                buf.writeString(longField);
                buf.writeBoolean(false);
                var request = com.example.network.AddSongPacket.read(buf);
                assertEquals(256, request.songName().length());
                assertEquals(id.length() > 256 ? "" : id, request.songId());
            }
            var nbt = new net.minecraft.nbt.NbtCompound();
            var songs = new net.minecraft.nbt.NbtList();
            var song = new net.minecraft.nbt.NbtCompound();
            song.putString("Id", longField);
            song.putString("Name", longField);
            songs.add(song);
            nbt.put("Songs", songs);
            var state = WorldMusicLibraryState.fromNbt(nbt, null);
            var snapshot = com.example.network.WorldLibrarySnapshotPacket.fromState(pos, state);
            snapshot.write(buf);
            var decoded = com.example.network.WorldLibrarySnapshotPacket.read(buf);
            assertEquals(CatalogFields.id(longField), decoded.songs().getFirst().id());
            assertEquals(256, decoded.songs().getFirst().name().length());
            assertEquals(0, buf.readableBytes());
        } finally {
            buf.release();
        }
    }

    @Test public void commonSaveMixinHasNoIntegratedServerDependency() throws Exception {
        var path = java.nio.file.Path.of("src/main/java/com/example/mixin/MinecraftServerSaveMixin.java");
        assertFalse(java.nio.file.Files.readString(path).contains("IntegratedServer"));
    }
}
