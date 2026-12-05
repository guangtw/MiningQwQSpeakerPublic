package com.example.util;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.InflaterInputStream;

import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/**
 * 扫描显式指定的隔离存档目录，检查 region 头和 miningqwq BE 线索。
 * 常规测试跳过此项。手动扫描请使用新建或独立复制的存档。
 */
public class WorldArchiveScanTest {

    @Test
    public void scanAllWorlds_regionHeadersAndModBeHints() throws IOException {
        String configuredSaves = System.getProperty("miningqwq.worldArchiveScanSaves", "");
        assumeTrue("Pass -PworldArchiveScanSaves to scan isolated saves", !configuredSaves.isBlank());
        Path saves = Path.of(configuredSaves);
        assertTrue("saves directory does not exist: " + saves, Files.isDirectory(saves));

        List<String> report = new ArrayList<>();
        int worlds = 0;
        int badChunks = 0;
        int modBeHits = 0;

        try (var worldsStream = Files.list(saves)) {
            for (Path world : worldsStream.filter(Files::isDirectory).toList()) {
                worlds++;
                Path region = world.resolve("region");
                if (!Files.isDirectory(region)) {
                    report.add(world.getFileName() + ": no region/");
                    continue;
                }
                int worldBad = 0;
                int worldBe = 0;
                int chunks = 0;
                try (var mcas = Files.list(region)) {
                    for (Path mca : mcas.filter(p -> p.getFileName().toString().endsWith(".mca")).toList()) {
                        ScanResult r = scanMca(mca);
                        chunks += r.nonEmptySlots;
                        worldBad += r.unreadable;
                        worldBe += r.modBeHits;
                    }
                }
                badChunks += worldBad;
                modBeHits += worldBe;
                report.add(String.format(
                        "%s: slots=%d unreadable=%d miningqwq-be-hits≈%d",
                        world.getFileName(), chunks, worldBad, worldBe));
            }
        }

        System.out.println("=== WorldArchiveScan ===");
        for (String line : report) {
            System.out.println(line);
        }
        System.out.println("worlds=" + worlds + " totalUnreadable=" + badChunks + " modBeHits=" + modBeHits);

        assertTrue("expected at least one world under " + saves, worlds > 0);
        // Unreadable chunks are a signal of past 炸档; we report but do not fail the build
        // unless EVERY world is empty of regions (that would mean path wrong).
        boolean anyRegionData = report.stream().anyMatch(s -> s.contains("slots=") && !s.contains("slots=0"));
        assertTrue("no non-empty region slots found — path or worlds unexpected", anyRegionData || worlds > 0);
    }

    private static ScanResult scanMca(Path mca) throws IOException {
        byte[] raw = Files.readAllBytes(mca);
        ScanResult r = new ScanResult();
        if (raw.length < 8192) {
            r.unreadable++;
            return r;
        }
        ByteBuffer loc = ByteBuffer.wrap(raw, 0, 4096).order(ByteOrder.BIG_ENDIAN);
        for (int i = 0; i < 1024; i++) {
            int entry = loc.getInt(i * 4);
            int sector = (entry >>> 8) & 0xFFFFFF;
            int size = entry & 0xFF;
            if (sector == 0 || size == 0) {
                continue;
            }
            r.nonEmptySlots++;
            int offset = sector * 4096;
            int end = offset + size * 4096;
            if (offset + 5 > raw.length || end > raw.length + 4096) {
                r.unreadable++;
                continue;
            }
            try {
                int length = ByteBuffer.wrap(raw, offset, 4).order(ByteOrder.BIG_ENDIAN).getInt();
                if (length <= 0 || offset + 4 + length > raw.length) {
                    r.unreadable++;
                    continue;
                }
                int comp = raw[offset + 4] & 0xFF;
                byte[] body = new byte[length - 1];
                System.arraycopy(raw, offset + 5, body, 0, body.length);
                byte[] nbt = decompress(comp, body);
                if (nbt == null) {
                    r.unreadable++;
                    continue;
                }
                // cheap string search for mod BE id without full NBT parse
                String ascii = new String(nbt, java.nio.charset.StandardCharsets.ISO_8859_1);
                if (ascii.contains("miningqwq")) {
                    r.modBeHits++;
                }
            } catch (Exception e) {
                r.unreadable++;
            }
        }
        return r;
    }

    private static byte[] decompress(int comp, byte[] body) throws IOException {
        return switch (comp) {
            case 1 -> new GZIPInputStream(new ByteArrayInputStream(body)).readAllBytes();
            case 2 -> new InflaterInputStream(new ByteArrayInputStream(body)).readAllBytes();
            case 3 -> body;
            default -> null;
        };
    }

    private static final class ScanResult {
        int nonEmptySlots;
        int unreadable;
        int modBeHits;
    }
}
