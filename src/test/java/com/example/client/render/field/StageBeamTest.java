package com.example.client.render.field;

import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;

import static org.junit.Assert.*;

public class StageBeamTest {
    private static final int CYAN = 0x40ccff;

    private static StageBeam shaft(float gain, boolean pool) {
        return new StageBeam(8, 1, 0, 0, true, false, pool, gain, CYAN, 0);
    }

    @Test public void shaftKeepsCueColorAndContinuousFalloffWithoutOpaqueEdges() {
        var alpha = new HashSet<Integer>();
        var full = new ArrayList<Integer>();
        var dim = new ArrayList<Integer>();
        shaft(1, false).draw((x,y,z,c) -> {
            assertEquals(CYAN, c & 0xffffff);
            assertTrue(Float.isFinite(x) && Float.isFinite(y) && Float.isFinite(z));
            full.add(c >>> 24);
            alpha.add(c >>> 24);
        });
        shaft(.5f, false).draw((x,y,z,c) -> dim.add(c >>> 24));
        assertTrue(alpha.contains(0));
        assertFalse(alpha.contains(255));
        assertTrue(alpha.size() > 16);
        assertEquals(full.size(), dim.size());
        for (int i = 0; i < full.size(); i++) assertEquals(full.get(i) * .5, dim.get(i), 1);
    }

    @Test public void projectedPoolIsFlatAndRequiresAReceiver() {
        var shaft = new ArrayList<Float>();
        var lit = new ArrayList<Float>();
        shaft(1, false).draw((x,y,z,c) -> shaft.add(y));
        shaft(1, true).draw((x,y,z,c) -> lit.add(y));
        assertTrue(lit.size() > shaft.size());
        assertEquals(shaft, lit.subList(0, shaft.size()));
        for (float y : lit.subList(shaft.size(), lit.size()))
            assertEquals(.45 - Math.sin(Math.toRadians(23)) * 8 + .006, y, 1e-5);
    }

    @Test public void allNineCoresCoincideWithTheTiltedLensArray() {
        double angle=Math.toRadians(23);
        var cells=new HashSet<Integer>();
        new StageBeam(8, 1, 0, 1, false, false, false, 1, CYAN, 0).draw((x,y,z,c) -> {
            if ((c >>> 24) != 255) return;
            double u=16*x-8, dy=16*y-7.2, dz=16*z-8;
            double v=dy*Math.cos(angle)-dz*Math.sin(angle);
            assertEquals(5.44, -dy*Math.sin(angle)-dz*Math.cos(angle), 1e-5);
            int col=(int)Math.round(u/2.75), row=(int)Math.round(v/2.75);
            assertEquals(col*2.75, u, 1e-5);
            assertEquals(row*2.75, v, 1e-5);
            assertTrue(Math.abs(col)<=1 && Math.abs(row)<=1);
            cells.add(3*row+col);
        });
        assertEquals(9,cells.size());
    }

    @Test public void obstructionAtLensLeavesNoShaftOrSpot() {
        var blocked = new StageBeam(.33f, 1, 0, 0, true, false, true, 1, CYAN, 0);
        blocked.draw((x,y,z,c) -> fail("geometry escaped the lens"));
    }

    @Test public void zoomAndUncertainProjectionsAlwaysRetainFullOptics() {
        assertTrue(StageBeam.compact(343,38));
        assertFalse(StageBeam.compact(1600,38));
        assertFalse(StageBeam.compact(170,10));
        assertFalse(StageBeam.compact(0,60));
        assertFalse(StageBeam.compact(Double.NaN,60));
        assertFalse(StageBeam.compact(343,Double.POSITIVE_INFINITY));
        assertFalse(StageBeam.compact(343,-38));
    }

    private record Point(float x,float y,float z,int color) {
        int alpha() { return color>>>24; }
    }

    private static ArrayList<Point> points(StageBeam beam) {
        var points=new ArrayList<Point>();
        beam.draw((x,y,z,c)->points.add(new Point(x,y,z,c)));
        return points;
    }

    // Integrate the interpolated alpha of each face-on triangle in the submitted stream.
    private static double flux(ArrayList<Point> vertices) {
        double sum=0;
        for (int i=0;i<vertices.size();i+=4) for(int j=1;j<=2;j++) {
            var a=vertices.get(i);
            var b=vertices.get(i+j);
            var c=vertices.get(i+j+1);
            double area=Math.abs((b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x))*.5;
            sum+=area*(a.alpha()+b.alpha()+c.alpha())/3;
        }
        return sum;
    }

    @Test public void distantLensesKeepNineCoresAndIntegratedBrightnessWithHalfTheVertices() {
        for(float gain:new float[]{.1f,.48f,1}) {
            var near=points(new StageBeam(0,1,0,1,false,false,false,gain,CYAN,0,1,0,0,false));
            var far=points(new StageBeam(0,1,0,1,false,false,false,gain,CYAN,0,1,0,0,true));
            assertTrue(far.size()*2<near.size());
            var centers=new HashSet<Point>();
            for (var p:far) {
                assertEquals(CYAN,p.color&0xffffff);
                if (p.alpha()==Math.round(255*gain)) centers.add(p);
            }
            assertEquals(9,centers.size());
            assertTrue(near.containsAll(centers));
            assertEquals(1,flux(far)/flux(near),.012);
        }
    }

    @Test public void lensDetailCannotChangeAnyShaftOrReceiverVertex() {
        for(boolean floor:new boolean[]{true,false}) {
            var near=points(new StageBeam(9,.8f,.6f,.5f,floor,!floor,true,.9f,CYAN,0,.8f,.6f,.2f,false));
            var far=points(new StageBeam(9,.8f,.6f,.5f,floor,!floor,true,.9f,CYAN,0,.8f,.6f,.2f,true));
            assertEquals(2064+1024+768,near.size());
            assertEquals(960+1024+768,far.size());
            assertEquals(near.subList(2064,near.size()),far.subList(960,far.size()));
        }
    }
}
