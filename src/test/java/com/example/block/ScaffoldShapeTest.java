package com.example.block;

import org.junit.Test;
import java.util.EnumSet;
import static org.junit.Assert.*;

public class ScaffoldShapeTest {
    @Test public void everyNeighbourMaskKeepsAllSocketsAndVerticalJoints() {
        var seen = EnumSet.noneOf(ScaffoldShape.class);
        for (int mask = 0; mask < 64; mask++) {
            boolean up = (mask & 16) != 0, down = (mask & 32) != 0;
            ScaffoldShape shape = ScaffoldShape.resolve((mask&1)!=0, (mask&2)!=0,
                    (mask&4)!=0, (mask&8)!=0, up, down);
            seen.add(shape);
            int horizontal = mask & 15;
            if (horizontal == 0) assertEquals(ScaffoldShape.VERTICAL, shape);
            else if (!up && !down && Integer.bitCount(horizontal) == 1) {
                assertEquals(horizontal < 4 ? ScaffoldShape.NS : ScaffoldShape.EW, shape);
            } else {
                for (int i=0; i<4; i++) {
                    assertEquals((horizontal & (1 << i)) != 0, shape.sockets().indexOf("nsew".charAt(i)) >= 0);
                }
                if (up || down) assertFalse(shape == ScaffoldShape.NS || shape == ScaffoldShape.EW);
            }
        }
        assertEquals(EnumSet.allOf(ScaffoldShape.class), seen);
    }
}
