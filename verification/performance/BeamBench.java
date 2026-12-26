package com.example.client.render.field;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Random;

/** CPU geometry and vertex-stream size only, without a world, GPU or shader pack.
 * Compile once against each revision's 1.21.4 main runtime classpath. */
public final class BeamBench implements StageBeam.Vertex {
    private final ByteBuffer vertices=ByteBuffer.allocateDirect(512*4096*16).order(ByteOrder.LITTLE_ENDIAN);

    public void point(float x,float y,float z,int argb) {
        vertices.putFloat(x).putFloat(y).putFloat(z).putInt(argb);
    }

    private String checksum() throws Exception {
        var hash=MessageDigest.getInstance("SHA-256");
        hash.update(vertices.duplicate().flip());
        return HexFormat.of().formatHex(hash.digest());
    }

    private static StageBeam[] scene(int count,String mode) throws Exception {
        var scene=new StageBeam[count];
        var random=new Random(0x4d51);
        // Selection happens before timing. Older revisions have no distant lens mode.
        var constructor=Arrays.stream(StageBeam.class.getDeclaredConstructors())
                .filter(c->c.getParameterCount()==StageBeam.class.getRecordComponents().length)
                .findFirst().orElseThrow();
        for(int i=0;i<count;i++) {
            double angle=random.nextDouble()*2*Math.PI, tilt=.25+.8*random.nextDouble();
            float x=(float)Math.cos(angle), y=(float)Math.sin(angle);
            boolean floor=i%3==0, wall=i%3==1;
            float view=mode.equals("shaft")?-.25f:.1f+.9f*random.nextFloat();
            Object[] args={.6f+random.nextFloat()*27.4f,x,y,view,floor,wall,
                    !mode.equals("shaft") && (floor||wall),.2f+random.nextFloat()*.8f,
                    random.nextInt(1<<24),0f,(float)Math.cos(tilt),(float)Math.sin(tilt),
                    wall?random.nextFloat()-.5f:0f};
            if (constructor.getParameterCount()==14) {
                args=Arrays.copyOf(args,14);
                args[13]=mode.equals("far");
            } else if (constructor.getParameterCount()!=13) throw new IllegalStateException("Unknown StageBeam layout");
            scene[i]=(StageBeam)constructor.newInstance(args);
        }
        return scene;
    }

    private void run(int count,String mode,int iterations) throws Exception {
        var scene=scene(count,mode);
        long[] times=new long[iterations];
        for(int n=-Math.max(20,iterations/2);n<iterations;n++) {
            vertices.clear();
            long start=System.nanoTime();
            for(var beam:scene) beam.draw(this);
            long elapsed=System.nanoTime()-start;
            if (n>=0) times[n]=elapsed;
        }
        Arrays.sort(times);
        System.out.printf(Locale.ROOT,"%s,%d,%d,%d,%d,%.3f,%.3f,%.3f,%s%n",mode,count,
                iterations,vertices.position()/16,vertices.position(),
                times[times.length/2]/1e6,times[(int)Math.ceil(.95*times.length)-1]/1e6,
                times[(int)Math.ceil(.99*times.length)-1]/1e6,checksum());
    }

    public static void main(String[] args) throws Exception {
        var bench=new BeamBench();
        System.out.println("detail,lamps,samples,vertices,bytes,median_ms,p95_ms,p99_ms,sha256");
        for (int count:new int[]{16,128,512}) {
            for (String mode:new String[]{"shaft","near","far"})
                bench.run(count,mode,args.length==0?101:Integer.parseInt(args[0]));
        }
    }
}
