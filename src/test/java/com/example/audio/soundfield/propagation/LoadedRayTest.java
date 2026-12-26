package com.example.audio.soundfield.propagation;

import com.example.util.LoadedRay;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static com.example.util.LoadedRay.fraction;
import static org.junit.Assert.*;

public class LoadedRayTest {
    @Test public void preserveEveryFullyLoadedRayAndQueryTheLocalColumnOnce() {
        var reads=new AtomicInteger();
        assertEquals(1,fraction(-6,-10,-7,-10,(x,z)->{
            assertEquals(-1,x);
            assertEquals(-1,z);
            reads.incrementAndGet();
            return true;
        }),0);
        assertEquals(1,reads.get());
        assertEquals(1,fraction(-32,16,32,64,(x,z)->true),0);
        assertEquals(1,fraction(7,4,7,4,(x,z)->true),0);
        assertEquals(0,fraction(7,4,7,4,(x,z)->false),0);
    }

    @Test public void anUnloadedGapStopsTheRayBeforeASecondLoadedIsland() {
        for (int sign:new int[]{-1,1}) {
            double t=fraction(sign*.5,-.5,sign*48.5,-.5,(x,z)->{
                assertEquals(-1,z);
                assertTrue(sign>0 ? x<=1 : x>=-2);
                return x!=(sign>0?1:-2);
            });
            double distance=.5+t*48;
            assertTrue(distance>15.999 && distance*(1+1e-7)<16);
        }
    }

    @Test public void conservativeCornersAndBoundaryEndpointsIncludeVanillaExpansion() {
        for (int x=0;x<=1;x++) for(int z=0;z<=1;z++) {
            int missingX=x,missingZ=z;
            double t=fraction(8,8,24,24,(cx,cz)->cx!=missingX || cz!=missingZ);
            if (x+z==0) assertEquals(0,t,0);
            else assertTrue(t>.499 && t<.5);
        }
        assertEquals(0,fraction(0,5,8,5,(x,z)->x>=0),0);
        double t=fraction(8,2,16,2,(x,z)->x==0);
        assertTrue(t>.999 && t*(1+1e-7)<1);
    }

    @Test public void noRayCanCrossTheFirstAbsentColumnEvenAtTheWorldEdge() {
        var random=new Random(8192);
        for(int n=0;n<3000;n++) {
            int axis=n%2;
            int sign=(n&2)==0?1:-1;
            int cell=((n&4)==0?1:-1)*1_874_980;
            double along=cell*16+random.nextDouble()*15.9+.05;
            double across=random.nextDouble()*2000-1000;
            double length=sign*(100+random.nextDouble()*90);
            double drift=random.nextDouble()*150-75;
            int missing=cell+sign*(1+random.nextInt(5));
            LoadedRay.Columns loaded=(x,z)->(axis==0?x:z)!=missing;
            double t=axis==0 ? fraction(along,across,along+length,across+drift,loaded) :
                    fraction(across,along,across+drift,along+length,loaded);
            double edge=(missing+(sign<0?1:0))*16.;
            double remaining=sign*(edge-(along+length*t*(1+1e-7)));
            assertTrue("missed boundary by "+remaining,remaining>0 && remaining<.001);
        }
    }

    @Test public void malformedAndExtremeRaysHaveBoundedWork() {
        var reads=new AtomicInteger();
        LoadedRay.Columns counter=(x,z)->{ reads.incrementAndGet(); return true; };
        assertEquals(0,fraction(Double.NaN,1,5,2,counter),0);
        assertEquals(0,fraction(0,0,Double.POSITIVE_INFINITY,0,counter),0);
        assertEquals(0,reads.get());
        assertTrue(fraction(-10_000_000,0,10_000_000,0,counter)<1);
        assertTrue(reads.get()<=257);
    }
}
