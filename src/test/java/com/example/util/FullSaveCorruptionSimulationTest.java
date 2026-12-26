package com.example.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * 全量环境模拟：复现单机「播放 → ESC 存盘 → 客户端先关 GLFW → 集成服 Saving worlds」
 * 的因果链，不启动 Minecraft / LWJGL。
 * <p>
 * 对应真实崩溃：crash-2026-08-07_23.57.32-server.txt。
 * 设计背景、禁止项（如 flush 时强存 ProtoChunk）、验证协议见
 * {@code docs/save-corruption-lessons.md}。
 */
public class FullSaveCorruptionSimulationTest {

    /** Simulated region write log: each entry is a "chunk" id that was successfully flushed. */
    private final List<String> flushedChunks = new ArrayList<>();
    private final AtomicInteger blockedDirtyAttempts = new AtomicInteger();
    private final AtomicInteger allowedDirtyAttempts = new AtomicInteger();
    private final AtomicBoolean glfwAlive = new AtomicBoolean(true);
    private final AtomicLong measuringClock = new AtomicLong(1_000_000_000L);

    @Before
    public void setUp() {
        SaveSafety.resetForTests();
        SafeTimeSource.resetForTests();
        flushedChunks.clear();
        blockedDirtyAttempts.set(0);
        allowedDirtyAttempts.set(0);
        glfwAlive.set(true);
        measuringClock.set(1_000_000_000L);
    }

    @After
    public void tearDown() {
        SaveSafety.resetForTests();
        SafeTimeSource.resetForTests();
    }

    /** Vanilla-like clock: throws NPE when GLFW is torn down (exact historical failure mode). */
    private long vanillaMeasuringNano() {
        if (!glfwAlive.get()) {
            throw new NullPointerException("simulated GLFW.glfwGetTime after teardown");
        }
        return measuringClock.addAndGet(16_666_667L); // ~60Hz tick
    }

    private long safeNano() {
        return SafeTimeSource.measureNano(this::vanillaMeasuringNano);
    }

    /**
     * Simulated BE markDirty: only records a dirty chunk if SaveSafety allows.
     * During save window / suppress, dirty is dropped (matches our BE overrides).
     */
    private void simulatedMarkDirty(String chunkId) {
        if (!SaveSafety.isDirtyWriteAllowed(null)) {
            blockedDirtyAttempts.incrementAndGet();
            return;
        }
        allowedDirtyAttempts.incrementAndGet();
        // In real MC this queues the chunk; we just note intent.
        // Actual flush only happens inside saveAll simulation.
    }

    private void simulatedSaveAll(String reason, List<String> dirtyQueue) {
        WorldSaveGuard.run(reason, () -> {
            // Inside save: measuring clock is used (as MinecraftServer does)
            long t0 = safeNano();
            assertTrue(t0 > 0);

            // Concurrent audio threads may still try markDirty — must be blocked
            for (int i = 0; i < 8; i++) {
                simulatedMarkDirty("speaker-hot-" + i);
            }
            assertFalse(SaveSafety.isDirtyWriteAllowed(null));

            // Flush whatever was already dirty before the window
            for (String id : dirtyQueue) {
                long t = safeNano(); // would NPE without SafeTimeSource after GLFW death
                assertTrue(t > 0);
                flushedChunks.add(id);
            }
            dirtyQueue.clear();
        });
    }

    @Test
    public void scenario_playEscSave_clientStops_serverSaveSurvivesGlfwDeath() {
        List<String> dirty = new ArrayList<>();

        // --- Phase 1: world open, place / configure speakers (durable dirty OK) ---
        for (int i = 0; i < 7; i++) {
            simulatedMarkDirty("speaker-cfg-" + i);
            dirty.add("speaker-cfg-" + i);
        }
        simulatedMarkDirty("console-cfg");
        dirty.add("console-cfg");
        assertEquals(8, allowedDirtyAttempts.get());
        assertEquals(0, blockedDirtyAttempts.get());

        // --- Phase 2: start playback — runtime paths must NOT enqueue dirty ---
        // (mirrors schedulePlayback / syncPlayState without markDirty)
        for (int tick = 0; tick < 40; tick++) {
            safeNano(); // server tick clock
            // progress sync: no markDirty
        }
        assertEquals(8, allowedDirtyAttempts.get());

        // --- Phase 3: ESC "Saving and pausing" while still playing ---
        simulatedSaveAll("saveAll-esc-1", new ArrayList<>(dirty));
        // dirty list was copied; original still has items for next save in real game,
        // but after first save chunks are clean. Clear our model:
        dirty.clear();
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(flushedChunks.size() >= 8);

        // Mid-session: user changes volume (durable) then more ESC saves
        simulatedMarkDirty("speaker-cfg-0");
        dirty.add("speaker-cfg-0");
        simulatedSaveAll("saveAll-esc-2", dirty);
        assertTrue(dirty.isEmpty());

        // --- Phase 4: user quits — client teardown kills GLFW first ---
        SaveSafety.suppressDirtyWrites(true); // ClientPlayConnectionEvents.DISCONNECT
        glfwAlive.set(false); // Render thread: Stopping! GLFW dead

        // Integrated server still ticks once — MUST NOT throw
        long tickAfterDeath = safeNano();
        assertTrue(tickAfterDeath > 0);
        assertTrue(SafeTimeSource.wasFallbackUsed());

        // Runtime cleanup tries markDirty — blocked
        simulatedMarkDirty("console-shutdown");
        assertTrue(blockedDirtyAttempts.get() > 0);

        // --- Phase 5: Saving worlds (historical NPE site) ---
        List<String> shutdownDirty = new ArrayList<>();
        // chunks that were dirty before suppress
        shutdownDirty.add("level-dat");
        shutdownDirty.add("playerdata");
        try {
            simulatedSaveAll("saveAll-shutdown", shutdownDirty);
        } catch (NullPointerException e) {
            fail("save must not die on glfwGetTime NPE: " + e);
        }

        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue("level.dat must flush", flushedChunks.contains("level-dat"));
        assertTrue("playerdata must flush", flushedChunks.contains("playerdata"));
        assertTrue(SafeTimeSource.wasFallbackUsed());
    }

    @Test
    public void scenario_concurrentAudioThreadsDuringSave_noDirtyLeak() throws Exception {
        List<String> dirty = new ArrayList<>();
        dirty.add("chunk-A");
        dirty.add("chunk-B");

        int workers = 12;
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(workers);
        AtomicInteger failures = new AtomicInteger();

        for (int w = 0; w < workers; w++) {
            final int id = w;
            pool.submit(() -> {
                try {
                    start.await(5, TimeUnit.SECONDS);
                    for (int i = 0; i < 200; i++) {
                        // half use dead clock path
                        if (i == 50) {
                            glfwAlive.set(false);
                        }
                        long t = safeNano();
                        if (t <= 0) {
                            failures.incrementAndGet();
                        }
                        simulatedMarkDirty("audio-worker-" + id);
                    }
                } catch (Throwable t) {
                    failures.incrementAndGet();
                } finally {
                    done.countDown();
                }
            });
        }

        // Main "server" thread runs save while workers hammer
        Thread server = new Thread(() -> {
            try {
                start.await(5, TimeUnit.SECONDS);
                Thread.sleep(5);
                simulatedSaveAll("saveAll-race", dirty);
            } catch (Throwable t) {
                failures.incrementAndGet();
            }
        }, "sim-server");

        server.start();
        start.countDown();
        assertTrue(done.await(15, TimeUnit.SECONDS));
        server.join(10_000);
        pool.shutdownNow();

        assertEquals("no worker/server failures", 0, failures.get());
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(blockedDirtyAttempts.get() > 0);
        assertTrue(flushedChunks.contains("chunk-A"));
        assertTrue(flushedChunks.contains("chunk-B"));
    }

    @Test
    public void scenario_saveAllThrowsMidway_windowStillClosed() {
        try {
            WorldSaveGuard.run("saveAll-io-fail", () -> {
                assertTrue(SaveSafety.isInWorldSaveWindow());
                // simulate IO error after partial write
                flushedChunks.add("partial-chunk");
                throw new IllegalStateException("disk full");
            });
            fail("expected exception");
        } catch (IllegalStateException expected) {
            // ok
        }
        assertFalse("depth leak would block all future dirty writes forever",
                SaveSafety.isInWorldSaveWindow());
        // After failed save, suppress is NOT auto-set; gameplay dirty allowed again
        // (real MC would crash or recover; we only require depth cleanup)
        SaveSafety.suppressDirtyWrites(false);
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Test
    public void scenario_rapidQuitWithoutPlay_stillSafe() {
        // loadfail-style: join then quit in ~1s
        safeNano();
        SaveSafety.suppressDirtyWrites(true);
        glfwAlive.set(false);
        for (int i = 0; i < 20; i++) {
            assertTrue(safeNano() > 0);
        }
        List<String> d = new ArrayList<>();
        d.add("spawn-chunks");
        simulatedSaveAll("saveAll-rapid-quit", d);
        assertTrue(flushedChunks.contains("spawn-chunks"));
    }

    @Test
    public void sourceContract_speakerRuntimePathsDoNotCallMarkDirty() throws IOException {
        Path speaker = Path.of("src/main/java/com/example/block/SpeakerBlockEntity.java");
        assertTrue("SpeakerBlockEntity source must exist", Files.isRegularFile(speaker));
        String src = Files.readString(speaker, StandardCharsets.UTF_8);

        // Extract method bodies roughly by name and assert no markDirty inside runtime methods
        assertMethodHasNoMarkDirty(src, "schedulePlayback");
        assertMethodHasNoMarkDirty(src, "startScheduledPlayback");
        assertMethodHasNoMarkDirty(src, "onPlaybackComplete");
        assertMethodHasNoMarkDirty(src, "stopPlayback");
        assertMethodHasNoMarkDirty(src, "syncPlayStateFromServer");
        assertMethodHasNoMarkDirty(src, "setPlaying");
        assertMethodHasNoMarkDirty(src, "setPlayProgress");
        assertMethodHasNoMarkDirty(src, "setTotalDuration");
    }

    @Test
    public void sourceContract_consoleRuntimeSettersDoNotMarkDirty() throws IOException {
        Path console = Path.of("src/main/java/com/example/block/MusicConsoleBlockEntity.java");
        assertTrue(Files.isRegularFile(console));
        String src = Files.readString(console, StandardCharsets.UTF_8);
        assertMethodHasNoMarkDirty(src, "setPlaying");
        assertMethodHasNoMarkDirty(src, "setPlayProgress");
        assertMethodHasNoMarkDirty(src, "silenceForShutdown");
        assertMethodHasNoMarkDirty(src, "syncPlayStateToAllSpeakers");
    }

    @Test
    public void sourceContract_consoleWriteNbtDoesNotDumpSongInfoCache() throws IOException {
        Path console = Path.of("src/main/java/com/example/block/MusicConsoleBlockEntity.java");
        String src = Files.readString(console, StandardCharsets.UTF_8);
        int writeIdx = src.indexOf("protected void writeNbt");
        assertTrue(writeIdx > 0);
        int nextMethod = src.indexOf("public void readNbt", writeIdx);
        assertTrue(nextMethod > writeIdx);
        String writeBody = src.substring(writeIdx, nextMethod);
        // Must not call saveSongInfoCache (full dump); empty list only.
        assertFalse("writeNbt must not dump full SongInfoCache (long-session 炸档 amplifier)",
                writeBody.contains("saveSongInfoCache("));
        assertTrue("writeNbt should still touch SongInfoCache key (empty list for compat)",
                writeBody.contains("SongInfoCache"));
    }

    @Test
    public void scenario_longSessionRepeatedDirty_withSlimPayload() {
        // Model long session: many song switches dirty the console, each flush is small.
        List<String> dirty = new ArrayList<>();
        int songSwitches = 80;
        for (int i = 0; i < songSwitches; i++) {
            // durable dirty (song change) — allowed outside save window
            simulatedMarkDirty("console");
            if (!dirty.contains("console")) {
                dirty.add("console");
            }
            // periodic ESC autosave
            if (i % 10 == 9) {
                simulatedSaveAll("saveAll-esc-long-" + i, dirty);
                dirty.clear();
            }
        }
        // final quit: glfw death + save
        SaveSafety.suppressDirtyWrites(true);
        glfwAlive.set(false);
        dirty.add("console");
        dirty.add("level-dat");
        simulatedSaveAll("saveAll-long-quit", dirty);
        assertTrue(flushedChunks.contains("level-dat"));
        assertTrue(SafeTimeSource.wasFallbackUsed());
        assertFalse(SaveSafety.isInWorldSaveWindow());
    }

    @Test
    public void jarPackaging_mixinsPresent() throws IOException {
        String packagedJar = System.getProperty("miningqwq.packagedJar");
        assertNotNull("Gradle must provide the remapped mod JAR", packagedJar);
        Path jar = Path.of(packagedJar);
        try (var zf = new java.util.zip.ZipFile(jar.toFile())) {
            assertTrue(zf.getEntry("miningqwq.mixins.json") != null);
            assertTrue(zf.getEntry("com/example/mixin/UtilTimeSafetyMixin.class") != null);
            assertTrue(zf.getEntry("com/example/mixin/MinecraftServerSaveMixin.class") != null);
            assertEquals(System.getProperty("miningqwq.editionRoot") == null,
                    zf.getEntry("com/example/mixin/IntegratedServerSaveFlushMixin.class") != null);
            assertTrue(zf.getEntry("com/example/util/SafeTimeSource.class") != null);
            assertTrue(zf.getEntry("com/example/util/SaveSafety.class") != null);
        }
    }

    /** Very small method-body scanner: from method name to next method-ish line. */
    private static void assertMethodHasNoMarkDirty(String src, String methodName) {
        int idx = src.indexOf(methodName + "(");
        assertTrue("method not found: " + methodName, idx >= 0);
        // find opening brace of method
        int brace = src.indexOf('{', idx);
        assertTrue(brace > idx);
        int depth = 0;
        int end = brace;
        for (int i = brace; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    end = i;
                    break;
                }
            }
        }
        String body = src.substring(brace, end + 1);
        assertFalse(
                "method " + methodName + " must not call markDirty() (runtime dirty risk):\n" + body,
                body.contains("markDirty()"));
    }
}
