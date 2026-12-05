package com.example.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class ClientPerformanceModeTest {

    @Test
    public void qualityModePreservesConfiguredSoundfieldBudgetAndUses1080p() {
        ClientPerformanceMode mode = ClientPerformanceMode.QUALITY;

        assertEquals(300, mode.rayCount(300));
        assertEquals(5, mode.maxBounce(5));
        assertEquals(64, mode.maxDistance(64));
        assertEquals(500L, mode.environmentUpdateIntervalMs(500L));
        assertEquals(32, mode.maxRadiators(32));
        assertEquals(1920, mode.browserWidth());
        assertEquals(1080, mode.browserHeight());
        assertEquals(64, mode.webScreenRenderDistance());
    }

    @Test
    public void balancedModeReducesMainThreadWorldWorkWithoutAnAggressiveQualityCut() {
        ClientPerformanceMode mode = ClientPerformanceMode.BALANCED;

        assertEquals(220, mode.rayCount(300));
        assertEquals(5, mode.maxBounce(5));
        assertEquals(64, mode.maxDistance(64));
        assertEquals(650L, mode.environmentUpdateIntervalMs(500L));
        assertEquals(32, mode.maxRadiators(32));
        assertEquals(1920, mode.browserWidth());
        assertEquals(1080, mode.browserHeight());
        assertEquals(64, mode.webScreenRenderDistance());
    }

    @Test
    public void performanceModeKeepsThePreviouslyAcceptedBudget() {
        ClientPerformanceMode mode = ClientPerformanceMode.PERFORMANCE;

        assertEquals(160, mode.rayCount(300));
        assertEquals(4, mode.maxBounce(5));
        assertEquals(56, mode.maxDistance(64));
        assertEquals(800L, mode.environmentUpdateIntervalMs(500L));
        assertEquals(32, mode.maxRadiators(32));
        assertEquals(1600, mode.browserWidth());
        assertEquals(900, mode.browserHeight());
        assertEquals(48, mode.webScreenRenderDistance());
    }

    @Test
    public void performanceModeNeverRaisesAnAlreadyLowerCustomBudget() {
        ClientPerformanceMode mode = ClientPerformanceMode.PERFORMANCE;

        assertEquals(40, mode.rayCount(40));
        assertEquals(2, mode.maxBounce(2));
        assertEquals(24, mode.maxDistance(24));
        assertEquals(1500L, mode.environmentUpdateIntervalMs(1500L));
        assertEquals(8, mode.maxRadiators(8));
    }

    @Test
    public void ultraPerformanceModeIsAggressiveButNeverDropsRadiatorsOrDspVoices() {
        ClientPerformanceMode mode = ClientPerformanceMode.ULTRA;

        assertEquals(96, mode.rayCount(300));
        assertEquals(3, mode.maxBounce(5));
        assertEquals(48, mode.maxDistance(64));
        assertEquals(1200L, mode.environmentUpdateIntervalMs(500L));
        assertEquals(32, mode.maxRadiators(32));
        assertEquals(1280, mode.browserWidth());
        assertEquals(720, mode.browserHeight());
        assertEquals(32, mode.webScreenRenderDistance());
    }

    @Test
    public void nextCyclesThroughAllFourModes() {
        assertEquals(ClientPerformanceMode.BALANCED, ClientPerformanceMode.QUALITY.next());
        assertEquals(ClientPerformanceMode.PERFORMANCE, ClientPerformanceMode.BALANCED.next());
        assertEquals(ClientPerformanceMode.ULTRA, ClientPerformanceMode.PERFORMANCE.next());
        assertEquals(ClientPerformanceMode.QUALITY, ClientPerformanceMode.ULTRA.next());
    }
}
