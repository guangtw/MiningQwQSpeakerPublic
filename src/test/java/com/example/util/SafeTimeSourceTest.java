package com.example.util;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Simulates the 2026-08-07 integrated-server crash path:
 * original measuring clock throws NPE (as {@code GLFW.glfwGetTime} does after teardown)
 * and must not propagate — save/tick must keep a JVM clock.
 */
public class SafeTimeSourceTest {

    @Before
    public void setUp() {
        SafeTimeSource.resetForTests();
    }

    @After
    public void tearDown() {
        SafeTimeSource.resetForTests();
    }

    @Test
    public void originalReturnsValue_passthrough() {
        long v = SafeTimeSource.measureNano(() -> 123456789L);
        assertEquals(123456789L, v);
        assertTrue(SafeTimeSource.wasWrapperTouched());
        assertFalse(SafeTimeSource.wasFallbackUsed());
    }

    @Test
    public void originalThrowsNpe_fallsBackToJvmNano() {
        // Repro: crash-2026-08-07_23.57.32-server.txt — NPE at GLFW.glfwGetTime
        long v = SafeTimeSource.measureNano(() -> {
            throw new NullPointerException("simulated glfwGetTime after GLFW teardown");
        });
        assertTrue("fallback nano must be positive", v > 0L);
        assertTrue(SafeTimeSource.wasWrapperTouched());
        assertTrue(SafeTimeSource.wasFallbackUsed());
    }

    @Test
    public void originalThrowsError_fallsBack() {
        long v = SafeTimeSource.measureNano(() -> {
            throw new LinkageError("native lib gone");
        });
        assertTrue(v > 0L);
        assertTrue(SafeTimeSource.wasFallbackUsed());
    }

    @Test
    public void measureMs_onFailure_nonNegative() {
        long v = SafeTimeSource.measureMs(() -> {
            throw new NullPointerException("glfw dead");
        });
        assertTrue(v >= 0L);
        assertTrue(SafeTimeSource.wasFallbackUsed());
    }

    @Test
    public void measureMs_passthrough() {
        assertEquals(42L, SafeTimeSource.measureMs(() -> 42L));
        assertFalse(SafeTimeSource.wasFallbackUsed());
    }

    @Test
    public void nullSupplier_fallsBack() {
        long v = SafeTimeSource.measureNano(null);
        assertTrue(v > 0L);
        assertTrue(SafeTimeSource.wasFallbackUsed());
    }
}
