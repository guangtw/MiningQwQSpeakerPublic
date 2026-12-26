package com.example.client.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Random;

import org.junit.Test;
import static org.junit.Assert.*;

public class BrowserPixelUploadTest {
    @Test public void fullRowsMatchTheBundledRinkuIncludingOffsetOddWidthAndAlpha() throws Exception {
        var reference=de.keksuccino.rinku.RinkuRenderer.class.getDeclaredMethod("convertBgraToRgba",
                ByteBuffer.class,int.class,int.class,int.class,int.class,int.class,ByteBuffer.class);
        reference.setAccessible(true);
        var random=new Random(73);
        for (int w:new int[]{848,901,1280,1920}) {
            int y=w%3, h=w*9/16, bytes=4*w*h;
            var source=ByteBuffer.allocateDirect((y+h+1)*w*4);
            while (source.hasRemaining()) source.putInt(random.nextInt());
            source.limit(source.capacity()-7).position(9);
            var input=source.asReadOnlyBuffer();
            var expected=(ByteBuffer)reference.invoke(null,input,w,0,y,w,h,null);
            var actual=ByteBuffer.allocateDirect(bytes+17).position(3);
            assertTrue(BrowserPixelUpload.copyRows(input,w,0,y,w,h,actual));
            assertEquals(9,input.position());
            assertEquals(source.capacity()-7,input.limit());
            assertEquals(ByteOrder.BIG_ENDIAN,input.order());
            assertEquals(ByteOrder.LITTLE_ENDIAN,actual.order());
            assertEquals(bytes,actual.limit());
            assertEquals(0,actual.position());
            assertEquals("width "+w,-1,expected.mismatch(actual));
        }
    }

    @Test public void allocationsRectanglesAndInvalidBoundsStayWithTheOriginalConverter() {
        var source=ByteBuffer.allocateDirect(4*128*128);
        var destination=ByteBuffer.allocateDirect(source.capacity()).position(37);
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,0,128,128,null));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,0,128,128,source));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,0,128,128,destination.asReadOnlyBuffer()));
        assertFalse(BrowserPixelUpload.copyRows(source,128,2,0,126,128,destination));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,0,44,128,destination));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,1,128,128,destination));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,-1,128,65,destination));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,0,128,1,destination));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,Integer.MAX_VALUE,128,Integer.MAX_VALUE,destination));
        assertFalse(BrowserPixelUpload.copyRows(source,128,0,0,128,128,ByteBuffer.allocateDirect(65535)));
        assertEquals(37,destination.position());
        assertEquals(-1,source.mismatch(destination.duplicate().clear()));
    }
}
