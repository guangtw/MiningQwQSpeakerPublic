package com.example.audio.soundfield.propagation;

import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.render.ParameterBank;
import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.fabricmc.loader.impl.FabricLoaderImpl;
import net.fabricmc.loader.impl.game.minecraft.MinecraftGameProvider;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import java.nio.file.Path;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

public class TracedDecayTest {
    @BeforeClass public static void init() {
        FabricLoaderImpl.INSTANCE.setGameProvider(new MinecraftGameProvider() {
            @Override public Path getLaunchDirectory() { return Path.of("build","test-game").toAbsolutePath(); }
        });
    }

    /** Test-only plane intersections. Materials, reflection solver and ray bounces are production code. */
    public record Box(double x, double y, double z, double opening, String block) implements RayEnvironment {
        @Override public boolean isReady() { return true; }
        @Override public boolean inFluidAt(Vec3d pos) { return false; }
        @Override public AcousticMaterial materialAt(BlockPos pos) { return MaterialTable.ofNames(block, ""); }
        @Override public boolean visibleFromSurface(HitPoint surface, Vec3d source) { return true; }

        @Override public BlockHitResult clipBlocks(Vec3d from, Vec3d to, WorldProbe.ShapeMode mode) {
            Vec3d delta = to.subtract(from);
            double t = Double.POSITIVE_INFINITY;
            Direction normal = null;
            for (Direction d : Direction.values()) {
                var axis = d.getAxis();
                double limit = axis == Direction.Axis.X ? x : axis == Direction.Axis.Y ? y : z;
                double speed = delta.getComponentAlongAxis(axis);
                int sign = d.getDirection().offset();
                if (speed * sign >= 0) continue;
                double time = (-sign * limit - from.getComponentAlongAxis(axis)) / speed;
                if (time > 0 && time <= 1 && time < t) {
                    t = time;
                    normal = d;
                }
            }
            if (normal != null) {
                var hit = from.lerp(to,t);
                if (normal == Direction.UP || opening == 0 || (opening < 1 && hit.y < y * (1-2*opening)))
                    return new BlockHitResult(hit,normal,BlockPos.ofFloored(hit),false);
            }
            return BlockHitResult.createMissed(to,Direction.UP,BlockPos.ofFloored(to));
        }

        public ListenerPathTracer.TraceResult trace(boolean natural) {
            return new ListenerPathTracer(SoundfieldConfig.defaults(natural)).traceFull(this,0,0,0);
        }
    }

    public static float send(Box box, ListenerPathTracer.TraceResult trace, Vec3d source) {
        return DirectPathSolver.tracedSend(DirectPathSolver.sourcePaths(trace.hits,64),box,source);
    }

    @Test public void onlyChangingTheLiningChangesEnergyAndDecay() {
        var stone = new Box(9,5,14,0,"stone").trace(true).room;
        var wood = new Box(9,5,14,0,"oak_planks").trace(true).room;
        var wool = new Box(9,5,14,0,"white_wool").trace(true).room;
        assertEquals(stone.meanFreePath,wool.meanFreePath,0);
        assertTrue(stone.rt60 > wood.rt60 && wood.rt60 > wool.rt60);
        assertTrue(stone.lateRefGain > 3 * wool.lateRefGain);
        assertTrue(stone.lateTrebleSurvival > wool.lateTrebleSurvival);
    }

    @Test public void anOpeningLosesEnergyAndAnIsolatedPlaneHasNoLateTail() {
        float previous = Float.POSITIVE_INFINITY;
        for (double gap : new double[]{0, .25, .5, .75, 1}) {
            var trace = new Box(9,5,14,gap,"stone").trace(true);
            assertTrue(trace.room.lateRefGain < previous);
            previous = trace.room.lateRefGain;
            if (gap == 1) {
                assertEquals(0,previous,0);
                assertTrue(trace.room.earlyRefGain > 0);
                assertEquals(1, WallReturnSolver.discover(trace.hits).size());
            }
        }
    }

    @Test public void aDistantSinglePlaneCannotCreateAnEnclosedTail() {
        var ground = new Box(45,25,45,1,"stone").trace(true).room;
        assertEquals(0,ground.lateRefGain,0);
    }

    @Test public void aHigherBounceBudgetDoesNotDarkenTheSameSecondOrderReturn() {
        var box = new Box(5,4,6,0,"bricks");
        var tracer = new ListenerPathTracer(SoundfieldConfig.defaults());
        var two = tracer.traceFull(box,0,0,0,null,false,80,2,64).room;
        var five = tracer.traceFull(box,0,0,0,null,false,80,5,64).room;
        assertEquals(two.lateTrebleSurvival,five.lateTrebleSurvival,.0001f);
        assertEquals(two.lateRefGain,five.lateRefGain,.0001f);
    }

    @Test public void measuredTailsReachTheStereoOutputAndLargeArraysStayBounded() {
        double open = tail(new Box(9,5,14,1,"bricks"),1);
        double wool = tail(new Box(9,5,14,0,"white_wool"),1);
        double brick = tail(new Box(9,5,14,0,"bricks"),1);
        double rock = tail(new Box(15,10,23,0,"deepslate"),1);
        assertTrue(open < 1e-12 && brick > 1e-10 && brick > 100*wool && rock > brick);
        assertTrue(tail(new Box(9,5,14,0,"stone"),32) > 1e-10);
    }

    private static double tail(Box box, int count) {
        var tr = box.trace(true);
        var planes = WallReturnSolver.discover(tr.hits);
        var voices = new ParameterBank.RadiatorParams[count];
        for (int i=0; i<count; i++) {
            var p = voices[i] = new ParameterBank.RadiatorParams();
            p.pos = new BlockPos(i%7-3,0,7+i/7);
            p.active = true;
            p.worldX = p.pos.getX();
            p.worldZ = p.pos.getZ();
            p.range = 64;
            p.volume01 = 1;
            var source = new Vec3d(p.worldX,0,p.worldZ);
            p.wallReturns = WallReturnSolver.solve(box,planes,Vec3d.ZERO,source,.52f,false);
            p.reverbSend = send(box,tr,source);
        }
        var bank = new ParameterBank();
        bank.publish(tr.room,voices);
        var renderer = new SoundfieldRenderer(SoundfieldConfig.defaults(),bank);
        var ear = new ListenerState();
        byte[] block = new byte[480*4];
        renderer.open(48000,2,false,true);
        double energy = 0, peak = 0;
        try {
            for (int b=0; b<145; b++) {
                for (int i=0; i<480; i++) {
                    short s = (short)(b>=25 && b<40 ? 28000*Math.sin(.065*(480*b+i)) : 0);
                    block[4*i] = block[4*i+2] = (byte)s;
                    block[4*i+1] = block[4*i+3] = (byte)(s>>8);
                }
                ear.set(0,0,0,count>1 ? 3*b : 0,0);
                renderer.process(block,480,ear);
                for (int i=0; i<480; i++) {
                    float l=renderer.dryL()[i], r=renderer.dryR()[i];
                    peak = Math.max(peak,Math.max(Math.abs(l),Math.abs(r)));
                    if (b>=110) energy += l*l+r*r;
                }
            }
        } finally { renderer.close(); }
        assertTrue("stereo peak "+peak,peak>0.01 && peak<=1);
        return energy;
    }

    @Test public void scalingGeometryMovesTheWallAndExtendsDecay() {
        var near = new Box(4,3,6,0,"oak_planks").trace(true).room;
        var far = new Box(8,6,12,0,"oak_planks").trace(true).room;
        assertEquals(near.earlyRefDelaySec * 2,far.earlyRefDelaySec,0.0001);
        assertTrue(far.rt60 > near.rt60 * 1.5f);
    }
}
