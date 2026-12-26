package com.example.audio.soundfield.propagation;

import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import org.junit.BeforeClass;
import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;

import static org.junit.Assert.*;

/** One score, source, listener and gain. Only ray intersections and materials vary. */
public class GeometryListeningTest {
    private static final int RATE=48000, FRAMES=480, BLOCKS=650, STOP=400;
    private static final Vec3d SOURCE=new Vec3d(-2,0,7);
    private static final SoundfieldConfig CONFIG=SoundfieldConfig.defaults(true);

    @BeforeClass public static void init() { TracedDecayTest.init(); }

    // Finite patches allow ledges, columns and asymmetric rock faces. These exist
    // only in the fixture. There is no scene name or hand-set decay in the solver.
    private record Surface(Direction normal, Vec3d min, Vec3d max) {
        double intersect(Vec3d from, Vec3d motion) {
            var axis=normal.getAxis();
            int sign=normal.getDirection().offset();
            double speed=motion.getComponentAlongAxis(axis);
            if (speed*sign>=0) return Double.POSITIVE_INFINITY;
            double plane=(sign>0 ? max : min).getComponentAlongAxis(axis);
            double t=(plane-from.getComponentAlongAxis(axis))/speed;
            if (t<=0 || t>1) return Double.POSITIVE_INFINITY;
            Vec3d hit=from.add(motion.multiply(t));
            double epsilon=1e-7;
            if (hit.x<min.x-epsilon || hit.x>max.x+epsilon || hit.y<min.y-epsilon ||
                    hit.y>max.y+epsilon || hit.z<min.z-epsilon || hit.z>max.z+epsilon)
                return Double.POSITIVE_INFINITY;
            return t;
        }
    }

    private static final class Geometry implements RayEnvironment {
        final List<Surface> faces=new ArrayList<>();
        final AcousticMaterial surface;

        Geometry(String block) {
            surface=MaterialTable.ofNames(block,"");
            faces.add(new Surface(Direction.UP,new Vec3d(-128,-2,-128),new Vec3d(128,-2,128)));
        }

        Geometry enclose(int halfWidth,int height,int halfDepth) {
            int x=halfWidth, z=halfDepth, y=height-2;
            solid(-x-1,-2,-z,-x,y,z);
            solid(x,-2,-z,x+1,y,z);
            solid(-x,y,-z,x,y+1,z);
            solid(-x,-2,-z-1,x,y,-z);
            return solid(-x,-2,z,x,y,z+1);
        }

        Geometry solid(int x1,int y1,int z1,int x2,int y2,int z2) {
            for (Direction n:Direction.values())
                faces.add(new Surface(n,new Vec3d(x1,y1,z1),new Vec3d(x2,y2,z2)));
            return this;
        }

        @Override public boolean isReady() { return true; }
        @Override public boolean inFluidAt(Vec3d pos) { return false; }
        @Override public AcousticMaterial materialAt(BlockPos pos) { return surface; }

        @Override public BlockHitResult clipBlocks(Vec3d from, Vec3d to, WorldProbe.ShapeMode mode) {
            Vec3d motion=to.subtract(from);
            double t=Double.POSITIVE_INFINITY;
            Direction normal=null;
            for (Surface face:faces) {
                double at=face.intersect(from,motion);
                if (at<t) { normal=face.normal; t=at; }
            }
            if (normal==null) return BlockHitResult.createMissed(to,Direction.UP,BlockPos.ofFloored(to));
            Vec3d hit=from.lerp(to,t);
            return new BlockHitResult(hit,normal,BlockPos.ofFloored(hit),false);
        }

        @Override public boolean visibleFromSurface(HitPoint hit, Vec3d source) {
            Direction n=hit.face;
            Vec3d start=new Vec3d(hit.x+n.getOffsetX()*.01,hit.y+n.getOffsetY()*.01,hit.z+n.getOffsetZ()*.01);
            return clipBlocks(start,source,WorldProbe.ShapeMode.COLLISION).getType()==HitResult.Type.MISS;
        }
    }

    private static byte[][] score() {
        double[] notes={293.66,369.99,440,554.37,493.88,440,369.99,329.63,293.66,220};
        var output=new byte[BLOCKS][FRAMES*4];
        var noise=new Random(1321);
        for (int b=0; b<STOP; b++) {
            var block=ByteBuffer.wrap(output[b]).order(ByteOrder.LITTLE_ENDIAN);
            for (int i=0; i<FRAMES; i++) {
                double t=((b%40)*FRAMES+i)/(double)RATE;
                double a=t*2*Math.PI*notes[b/40];
                double fade=Math.min(1,t*1200)*Math.min(1,(.4-t)*150);
                double string=(Math.sin(a)+.37*Math.sin(2*a)+.17*Math.sin(3*a)+.08*Math.sin(8*a))*Math.exp(-6*t);
                double bass=Math.sin(a*.25)*Math.exp(-7*t);
                double attack=(noise.nextDouble()-.5)*Math.exp(-90*t);
                short sample=(short)Math.round(9800*fade*(string+.72*bass+attack));
                block.putShort(sample).putShort(sample);
            }
        }
        return output;
    }

    private record Reading(double tailEnergy, float rt60, float meanFreePath, int paths) {}

    private static Reading render(Geometry geometry, byte[][] score, String output) throws Exception {
        var trace=new ListenerPathTracer(CONFIG).traceFull(geometry,0,0,0);
        var room=trace.room;
        var source=new ParameterBank.RadiatorParams();
        source.pos=BlockPos.ofFloored(SOURCE);
        source.active=true;
        source.worldX=SOURCE.x;
        source.worldY=SOURCE.y;
        source.worldZ=SOURCE.z;
        source.range=64;
        source.volume01=1;
        source.wallReturns=WallReturnSolver.solve(geometry,WallReturnSolver.discover(trace.hits),
                Vec3d.ZERO,SOURCE,.52f,false);
        source.reverbSend=DirectPathSolver.tracedSend(DirectPathSolver.sourcePaths(trace.hits,64),geometry,SOURCE);
        var bank=new ParameterBank();
        bank.publish(room,new ParameterBank.RadiatorParams[]{source});
        var renderer=new SoundfieldRenderer(CONFIG,bank);
        var ear=new ListenerState();
        ear.set(0,0,0,0,0);
        var capture=ByteBuffer.allocate(score.length*FRAMES*4).order(ByteOrder.LITTLE_ENDIAN);
        double peak=0, tail=0;
        byte[] zero=new byte[FRAMES*4];
        renderer.open(RATE,2,false,true);
        try {
            for (int b=0;b<70;b++) renderer.process(zero,FRAMES,ear);
            for (int b=0;b<score.length;b++) {
                renderer.process(score[b],FRAMES,ear);
                for (int i=0;i<FRAMES;i++) {
                    float l=renderer.dryL()[i], r=renderer.dryR()[i];
                    peak=Math.max(peak,Math.max(Math.abs(l),Math.abs(r)));
                    if (b>=STOP+35) tail+=l*l+r*r;
                    capture.putShort((short)Math.round(l*32767)).putShort((short)Math.round(r*32767));
                }
            }
        } finally { renderer.close(); }
        assertTrue("invalid or clipped stereo output "+peak,peak>.01 && peak<1);
        assertTrue(Double.isFinite(tail));
        String folder=System.getenv("MQ_AUDIO_CAPTURE");
        if (folder!=null && !folder.isBlank()) {
            var dir=Files.createDirectories(Path.of(folder,"geometry"));
            Files.write(dir.resolve(output+".pcm"),capture.array());
            Files.writeString(dir.resolve(output+".csv"),String.format(Locale.ROOT,
                    "hits,firstOrderPaths,meanFreePathM,earlyDelayMs,rt60Sec,reverbSend,peak,tailEnergy%n"+
                    "%d,%d,%.6f,%.6f,%.6f,%.9f,%.9f,%.12g%n",trace.hits.size(),source.wallReturns.size(),
                    room.meanFreePath,room.earlyRefDelaySec*1000,room.rt60,source.reverbSend,peak,tail));
        }
        return new Reading(tail,room.rt60,room.meanFreePath,source.wallReturns.size());
    }

    @Test public void sameScoreRevealsMaterialAndGeometryWithoutRoomPresets() throws Exception {
        var clip=score();
        var outside=render(new Geometry("bricks"),clip,"open");
        var hall=render(new Geometry("bricks").enclose(9,10,14),clip,"hall");
        var lined=render(new Geometry("white_wool").enclose(9,10,14),clip,"lined");
        var rock=render(new Geometry("deepslate").enclose(15,19,23)
                .solid(-15,-2,-23,-8,12,-4).solid(8,-2,3,15,9,16)
                .solid(-15,10,-5,-2,17,12).solid(4,13,-22,15,17,16),clip,"rock");
        assertEquals(hall.meanFreePath,lined.meanFreePath,0);
        assertTrue(hall.paths>outside.paths && rock.paths>outside.paths);
        assertTrue(hall.rt60>lined.rt60 && rock.meanFreePath>hall.meanFreePath);
        assertTrue("outdoor late tail "+outside.tailEnergy,outside.tailEnergy<1e-10);
        assertTrue("material did not attenuate the tail",hall.tailEnergy>10*lined.tailEnergy);
        assertTrue("rock geometry did not lengthen the tail",rock.tailEnergy>hall.tailEnergy);
    }
}
