package com.example.network;

import java.util.HashMap;
import org.junit.Test;

import static com.example.network.ConsoleAccessControl.reserve;
import static org.junit.Assert.*;

public class ConsoleAccessRateTest {
    private final HashMap<String,Long> times=new HashMap<>();

    @Test public void twoBunchedEditsBorrowOnlyOneFutureSlot() {
        assertTrue(reserve(times,"show",50,true,0));
        assertTrue(reserve(times,"show",50,true,0));
        assertFalse(reserve(times,"show",50,true,0));
        assertFalse(reserve(times,"show",50,true,49_999_999));
        assertTrue(reserve(times,"show",50,true,50_000_000));
        assertFalse(reserve(times,"show",50,true,50_000_001));
        assertTrue(reserve(times,"show",50,true,50_000_000_000L));
        assertTrue(reserve(times,"show",50,true,50_000_000_001L));
        assertFalse(reserve(times,"show",50,true,50_000_000_002L));
    }

    @Test public void allOtherControlsKeepTheirStrictInterval() {
        assertTrue(reserve(times,"show",50,true,-1));
        assertTrue(reserve(times,"read",150,false,-1));
        assertFalse(reserve(times,"read",150,false,0));
        assertFalse(reserve(times,"read",150,false,149_999_998));
        assertTrue(reserve(times,"read",150,false,149_999_999));
        assertTrue(reserve(times,"other",150,false,149_999_999));
    }

    @Test public void sustainedRateDoesNotDoubleOrGrowAfterClockWrap() {
        long start=Long.MAX_VALUE-200_000_000L;
        int accepted=0;
        for(int ms=0;ms<60_000;ms++) {
            if (reserve(times,"show",50,true,start+ms*1_000_000L)) accepted++;
        }
        assertEquals(1+60*20,accepted);
    }
}
