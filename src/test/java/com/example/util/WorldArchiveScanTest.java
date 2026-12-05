package com.example.util;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.NbtInt;
import net.minecraft.nbt.NbtSizeTracker;
import net.minecraft.world.storage.ChunkCompressionFormat;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/** Read-only verification of the terrain region files in an isolated saves directory. */
public class WorldArchiveScanTest {
    private static final int SECTOR = 4096;
    private static final Pattern REGION_FILE = Pattern.compile("r\\.(-?\\d+)\\.(-?\\d+)\\.mca");
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void scansReadableTerrainInIsolatedWorlds() throws IOException {
        String saves = System.getProperty("miningqwq.worldArchiveScanSaves", "");
        assumeTrue("Supply an isolated saves directory to scan", !saves.isBlank());
        assertTrue("No readable terrain chunks in " + saves, scanSaves(Path.of(saves)) > 0);
    }

    private static int scanSaves(Path saves) throws IOException {
        List<Path> regions = new ArrayList<>();
        try (Stream<Path> worlds = Files.list(saves)) {
            for (Path world : worlds.filter(Files::isDirectory).toList()) {
                for (String path : List.of("region", "DIM-1/region", "DIM1/region")) {
                    if (Files.isDirectory(world.resolve(path))) regions.add(world.resolve(path));
                }
                Path dimensions = world.resolve("dimensions");
                if (Files.isDirectory(dimensions)) {
                    try (Stream<Path> dirs = Files.walk(dimensions)) {
                        regions.addAll(dirs.filter(p -> p.endsWith("region") && Files.isDirectory(p)).toList());
                    }
                }
            }
        }
        int total = 0;
        for (Path region : regions) {
            int chunks = 0;
            try (Stream<Path> files = Files.list(region)) {
                for (Path file : files.filter(p -> REGION_FILE.matcher(p.getFileName().toString()).matches()).toList()) {
                    chunks += scanRegion(file);
                }
            }
            System.out.println(saves.relativize(region) + ": " + chunks + " readable terrain chunks");
            total += chunks;
        }
        return total;
    }

    private static int scanRegion(Path path) throws IOException {
        var name = REGION_FILE.matcher(path.getFileName().toString());
        if (!name.matches()) throw new IOException("Unexpected region filename: " + path);
        int rx = Integer.parseInt(name.group(1)), rz = Integer.parseInt(name.group(2));
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            if (file.length() < 2 * SECTOR) throw new IOException("Incomplete region header: " + path);
            BitSet allocated = new BitSet();
            allocated.set(0, 2);
            int chunks = 0;
            for (int i = 0; i < 1024; i++) {
                file.seek(i * 4L);
                int entry = file.readInt();
                if (entry == 0) continue;
                int start = entry >>> 8, count = entry & 255;
                int used = allocated.nextSetBit(start);
                long offset = (long) start * SECTOR;
                try {
                    if (start < 2 || count == 0 || (used >= 0 && used < start + count)
                            || offset + 5 > file.length()) throw new IOException("Invalid sector allocation");
                    allocated.set(start, start + count);
                    file.seek(offset);
                    int length = file.readInt();
                    int marker = file.readUnsignedByte();
                    if (length < 1 || length > count * SECTOR - 4 || offset + 4 + length > file.length()) {
                        throw new IOException("Invalid payload length: " + length);
                    }
                    var codec = ChunkCompressionFormat.get(marker & 127);
                    if (codec == null) throw new IOException("Unknown chunk compression: " + marker);
                    int x = rx * 32 + (i % 32), z = rz * 32 + (i / 32);
                    InputStream payload;
                    if ((marker & 128) != 0) {
                        if (length != 1) throw new IOException("Invalid external chunk stub");
                        payload = Files.newInputStream(path.resolveSibling("c." + x + "." + z + ".mcc"));
                    } else {
                        byte[] bytes = new byte[length - 1];
                        file.readFully(bytes);
                        payload = new ByteArrayInputStream(bytes);
                    }
                    try (payload; var decoded = new DataInputStream(codec.wrap(payload))) {
                        var nbt = NbtIo.readCompound(decoded, NbtSizeTracker.of(64L * 1024 * 1024));
                        if (!nbt.contains("sections") || !NbtInt.of(x).equals(nbt.get("xPos"))
                                || !NbtInt.of(z).equals(nbt.get("zPos"))) {
                            throw new IOException("Missing terrain sections or wrong coordinates for " + x + ", " + z);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    throw new IOException(path + " slot " + i, e);
                }
                chunks++;
            }
            return chunks;
        }
    }

    @Test
    public void emptyRegionAndTruncatedSectorCannotCertifyANewLayoutSave() throws IOException {
        Path saves = temp.newFolder().toPath();
        Path region = Files.createDirectories(saves.resolve("world/dimensions/minecraft/overworld/region"));
        Path file = region.resolve("r.0.0.mca");
        byte[] data = new byte[2 * SECTOR];
        Files.write(file, data);
        assertEquals(0, scanSaves(saves));
        data[2] = 2;
        data[3] = 1;
        Files.write(file, data);
        assertThrows(IOException.class, () -> scanSaves(saves));
    }
}
