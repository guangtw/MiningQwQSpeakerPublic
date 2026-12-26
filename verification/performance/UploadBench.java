import com.example.client.render.BrowserPixelUpload;
import de.keksuccino.rinku.RinkuRenderer;

import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Locale;
import java.util.Random;

/** Standalone 26.3 CPU comparison. No game, GPU, network or user media. */
public final class UploadBench {
    private static Method reference;

    public static void main(String[] args) throws Exception {
        reference=RinkuRenderer.class.getDeclaredMethod("convertBgraToRgba",
                ByteBuffer.class,int.class,int.class,int.class,int.class,int.class,ByteBuffer.class);
        reference.setAccessible(true);
        System.out.println("width,height,method,count,median_us,p95_us,p99_us");
        for (int w:new int[]{848,1280,1920}) compare(w,w*9/16);
    }

    private static void compare(int width,int height) throws Exception {
        int length=4*width*height;
        var pixels=ByteBuffer.allocateDirect(length);
        var original=ByteBuffer.allocateDirect(length);
        var packed=ByteBuffer.allocateDirect(length);
        var rng=new Random(42);
        while (pixels.hasRemaining()) pixels.putInt(rng.nextInt());
        pixels.clear();
        long[][] timings=new long[2][120];
        for (int i=-60;i<120;i++) {
            // Alternate the order. Mutate a different source pixel every iteration.
            pixels.putInt(4*rng.nextInt(width*height),rng.nextInt());
            for (int step=0;step<2;step++) {
                int side=(step+i)&1;
                long begin=System.nanoTime();
                if (side==0) {
                    if (reference.invoke(null,pixels,width,0,0,width,height,original)!=original)
                        throw new AssertionError("Expected output reuse");
                } else if (!BrowserPixelUpload.copyRows(pixels,width,0,0,width,height,packed))
                    throw new AssertionError("Bulk path unavailable");
                if (i>=0) timings[side][i]=System.nanoTime()-begin;
            }
            // Compare outside the timed region, including output positions and limits.
            if (original.position()!=packed.position() || original.limit()!=packed.limit() || original.mismatch(packed)!=-1)
                throw new AssertionError("Different pixel bytes");
        }
        for(int i=0;i<2;i++) {
            var t=timings[i];
            Arrays.sort(t);
            System.out.printf(Locale.ROOT,"%d,%d,%s,%d,%.3f,%.3f,%.3f%n",width,height,
                    i==0?"rinku":"bulk",t.length,(t[59]+t[60])/2000.,t[113]/1000.,t[118]/1000.);
        }
    }
}
