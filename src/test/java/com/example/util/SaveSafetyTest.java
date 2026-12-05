package com.example.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Simulates save-window / shutdown dirty-write gating without Minecraft server.
 * {@link SaveSafety#isDirtyWriteAllowed} with {@code world == null} only checks
 * suppress + save depth — enough to prove markDirty must no-op during those windows.
 */
public class SaveSafetyTest {

    @Before
    public void setUp() {
        SaveSafety.resetForTests();
    }

    @After
    public void tearDown() {
        SaveSafety.resetForTests();
    }

    @Test
    public void enterExit_depthNested() {
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));

        SaveSafety.enterWorldSave("test-outer");
        assertTrue(SaveSafety.isInWorldSaveWindow());
        assertFalse(SaveSafety.isDirtyWriteAllowed(null));

        SaveSafety.enterWorldSave("test-inner");
        assertTrue(SaveSafety.isInWorldSaveWindow());
        assertFalse(SaveSafety.isDirtyWriteAllowed(null));

        SaveSafety.exitWorldSave("test-inner");
        assertTrue(SaveSafety.isInWorldSaveWindow());
        assertFalse(SaveSafety.isDirtyWriteAllowed(null));

        SaveSafety.exitWorldSave("test-outer");
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Test
    public void enterThenThrow_finallyClears() {
        try {
            WorldSaveGuard.run("simulated-saveAll", () -> {
                assertTrue(SaveSafety.isInWorldSaveWindow());
                assertFalse(SaveSafety.isDirtyWriteAllowed(null));
                throw new IllegalStateException("chunk IO failed mid-save");
            });
        } catch (IllegalStateException expected) {
            // expected
        }
        assertFalse("depth must clear after exception", SaveSafety.isInWorldSaveWindow());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Test
    public void suppressBlocksDirty() {
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
        SaveSafety.suppressDirtyWrites(true);
        assertTrue(SaveSafety.isSuppressing());
        assertFalse(SaveSafety.isDirtyWriteAllowed(null));
        assertTrue(SaveSafety.shouldHaltGameplaySystems(null));

        SaveSafety.suppressDirtyWrites(false);
        assertFalse(SaveSafety.isSuppressing());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Test
    public void shouldHaltDuringSaveOrSuppress() {
        assertTrue(SaveSafety.shouldHaltGameplaySystems(null));

        SaveSafety.resetForTests();
        // null server always halt (no live server)
        assertTrue(SaveSafety.shouldHaltGameplaySystems(null));

        SaveSafety.enterWorldSave("tick-halt");
        assertTrue(SaveSafety.shouldHaltGameplaySystems(null));
        SaveSafety.exitWorldSave("tick-halt");
    }

    @Test
    public void resetForTests_isolation() {
        SaveSafety.suppressDirtyWrites(true);
        SaveSafety.enterWorldSave("leak");
        SaveSafety.resetForTests();
        assertFalse(SaveSafety.isSuppressing());
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }

    @Test
    public void exitBelowZero_clamps() {
        SaveSafety.exitWorldSave("orphan");
        assertFalse(SaveSafety.isInWorldSaveWindow());
        assertTrue(SaveSafety.isDirtyWriteAllowed(null));
    }
}
