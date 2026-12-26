package com.example.client.render;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;

/** Contiguous CEF rows only. RenderPearl expects RGBA8. Leave the caller's
 * validation, allocation and partial rectangle paths in place for other layouts. */
public final class BrowserPixelUpload {
    private static final int TILE=8192;
    private static final ThreadLocal<int[]> TILES=ThreadLocal.withInitial(()->new int[TILE]);
    private static final boolean DISABLED=Boolean.getBoolean("miningqwq.disableBulkUpload");

    private BrowserPixelUpload() {}

    public static boolean copyRows(ByteBuffer bgra,int stride,int x,int y,int width,int height,ByteBuffer rgba) {
        if (DISABLED || x!=0 || y<0 || width!=stride || width<=0 || height<=0 || bgra==null || rgba==null
                || bgra==rgba || !bgra.isDirect() || !rgba.isDirect() || rgba.isReadOnly()) return false;
        long count=(long)width*height;
        if (count<TILE || count>rgba.capacity()/4 || ((long)y+height)*width>bgra.capacity()/4) return false;
        int start=y*width, end=start+(int)count;
        var source=bgra.duplicate().clear().order(ByteOrder.LITTLE_ENDIAN).asIntBuffer();
        source.limit(end).position(start);
        rgba.clear().limit((int)count*4).order(ByteOrder.LITTLE_ENDIAN);
        var target=rgba.asIntBuffer();
        int[] pixels=TILES.get();
        try {
            while (source.hasRemaining()) {
                int size=Math.min(TILE,source.remaining());
                source.get(pixels,0,size);
                for (int i=0;i<size;i++) {
                    int argb=pixels[i];
                    pixels[i]=(argb&0xff00ff00) | Integer.rotateLeft(argb&0x00ff00ff,16);
                }
                target.put(pixels,0,size);
            }
        } finally {
            // The scratch array may outlive the browser and the game world.
            Arrays.fill(pixels,0);
        }
        return true;
    }
}
