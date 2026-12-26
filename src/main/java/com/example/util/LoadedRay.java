package com.example.util;

/** Bounds a block raycast to a continuous run of loaded chunk columns. A
 * missing column between two loaded endpoints must also stop the query. */
public final class LoadedRay {
    @FunctionalInterface public interface Columns { boolean has(int x,int z); }
    // Vanilla block traversal expands both endpoints by this fraction.
    private static final double EXTENSION=1.0e-7;
    private static final int MAX_STEPS=256;

    private LoadedRay() {}

    private static int chunk(double position) { return (int)Math.floor(position/16); }

    private static double boundary(double origin,double delta,int current,int last) {
        if (current==last) return Double.POSITIVE_INFINITY;
        double edge=(current+(delta>0 ? 1.0 : 0.0))*16;
        return (edge-origin)/delta;
    }

    /** Returns one for the original, unchanged ray. Keep the final expanded
     * sample inside the last known column, even far from the world origin. */
    public static double fraction(double x,double z,double toX,double toZ,Columns loaded) {
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(toX) || !Double.isFinite(toZ))
            return 0;
        double dx=toX-x,dz=toZ-z;
        if (!Double.isFinite(dx) || !Double.isFinite(dz)) return 0;
        int col=chunk(x-dx*EXTENSION),row=chunk(z-dz*EXTENSION);
        int endX=chunk(toX+dx*EXTENSION),endZ=chunk(toZ+dz*EXTENSION);
        if (!loaded.has(col,row)) return 0;
        if (col==endX && row==endZ) return 1;
        int stepX=Integer.compare(endX,col),stepZ=Integer.compare(endZ,row);
        for (int i=0;i<MAX_STEPS;i++) {
            double tx=boundary(x,dx,col,endX),tz=boundary(z,dz,row,endZ);
            double next=Math.min(tx,tz);
            boolean corner=Math.abs(tx-tz)<1.0e-10;
            // Block traversal may briefly enter either adjacent cell at a corner.
            boolean sideMissing=corner && (!loaded.has(col+stepX,row) || !loaded.has(col,row+stepZ));
            if (corner || tx<tz) col+=stepX;
            if (corner || tz<tx) row+=stepZ;
            if (sideMissing || !loaded.has(col,row) || i==MAX_STEPS-1) {
                double component=corner ? Math.min(Math.abs(dx),Math.abs(dz)) : Math.abs(tx<tz?dx:dz);
                return Math.clamp(next-2*EXTENSION-1e-6/component,0,1);
            }
            if (col==endX && row==endZ) return 1;
        }
        return 0;
    }
}
