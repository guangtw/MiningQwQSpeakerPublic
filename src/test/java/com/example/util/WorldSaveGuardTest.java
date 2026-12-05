package com.example.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class WorldSaveGuardTest {

    @Test
    public void failedShutdownClosesWindowButKeepsWritesSuppressedUntilRestart() throws Exception {
        var type = com.example.mixin.MinecraftServerSaveMixin.class;
        var mixin = type.getDeclaredConstructor().newInstance();
        var injected = new IllegalStateException("simulated shutdown failure");
        var wrapper = type.getDeclaredMethod("miningqwq$wrapShutdown",
                com.llamalad7.mixinextras.injector.wrapoperation.Operation.class);
        wrapper.setAccessible(true);
        com.llamalad7.mixinextras.injector.wrapoperation.Operation<Void> failing = args -> {
            assertTrue(SaveSafety.isInWorldSaveWindow());
            throw injected;
        };
        try {
            wrapper.invoke(mixin, failing);
            fail("shutdown failure must propagate");
        } catch (java.lang.reflect.InvocationTargetException e) {
            org.junit.Assert.assertSame(injected, e.getCause());
        }
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertFalse(SaveSafety.isDirtyWriteAllowed(null));
        SaveSafety.suppressDirtyWrites(false);
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Before
    public void setUp() {
        SaveSafety.resetForTests();
    }

    @After
    public void tearDown() {
        SaveSafety.resetForTests();
    }

    @Test
    public void run_propagatesResult() {
        Integer result = WorldSaveGuard.call("saveAll", () -> {
            assertTrue(SaveSafety.isInWorldSaveWindow());
            return 7;
        });
        assertEquals(Integer.valueOf(7), result);
        assertFalse(SaveSafety.isInWorldSaveWindow());
    }

    @Test
    public void run_onException_stillExitsWindow() {
        try {
            WorldSaveGuard.run("saveAll", () -> {
                throw new RuntimeException("boom");
            });
            fail("expected exception");
        } catch (RuntimeException e) {
            assertEquals("boom", e.getMessage());
        }
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Test
    public void call_onException_stillExits() {
        try {
            WorldSaveGuard.call("saveAll", () -> {
                throw new IllegalStateException("io");
            });
            fail("expected exception");
        } catch (IllegalStateException e) {
            assertEquals("io", e.getMessage());
        }
        assertFalse(SaveSafety.isInWorldSaveWindow());
    }
}
