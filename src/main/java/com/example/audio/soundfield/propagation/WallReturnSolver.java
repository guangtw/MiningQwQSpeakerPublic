package com.example.audio.soundfield.propagation;

import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import java.util.ArrayList;
import java.util.List;

/** First-order image sources on six locally observed planes. Both legs must be unobstructed. */
public final class WallReturnSolver {
    private WallReturnSolver() {}

    public record Plane(Vec3d point, Direction normal) {}
    public record Return(int face, double x, double y, double z, float seconds, float amplitude, float treble) {}

    /** Choose the most frequently observed plane for each normal across the full ray field.
     * A cabinet or a thin pillar directly on an axial ray should not hide a large rear wall. */
    public static List<Plane> discover(List<HitPoint> hits) {
        record PlaneKey(Direction face, long coordinate) {}
        var counts = new java.util.HashMap<PlaneKey,Integer>();
        int[] bestCount = new int[6];
        Plane[] best = new Plane[6];
        for (HitPoint h : hits) {
            if (h.round != 0) continue;
            Direction n = h.face;
            double coordinate = h.x*n.getOffsetX() + h.y*n.getOffsetY() + h.z*n.getOffsetZ();
            PlaneKey key = new PlaneKey(n, Math.round(coordinate*256.0));
            int count = counts.merge(key,1,Integer::sum);
            int face=n.ordinal();
            if (count > bestCount[face]) {
                bestCount[face]=count;
                best[face]=new Plane(new Vec3d(h.x,h.y,h.z),n);
            }
        }
        List<Plane> planes=new ArrayList<>(6);
        for (Plane plane : best) if (plane != null) planes.add(plane);
        return planes;
    }

    public static Vec3d specularPoint(Plane plane, Vec3d ear, Vec3d source) {
        Direction face = plane.normal();
        Vec3d n = new Vec3d(face.getOffsetX(), face.getOffsetY(), face.getOffsetZ());
        double srcHeight = source.subtract(plane.point()).dotProduct(n);
        double earHeight = ear.subtract(plane.point()).dotProduct(n);
        if (srcHeight <= 0.02 || earHeight <= 0.02) return null;
        Vec3d image = source.subtract(n.multiply(2.0 * srcHeight));
        return ear.lerp(image, earHeight / (earHeight + srcHeight));
    }

    public static List<Return> solve(RayEnvironment world, List<Plane> planes, Vec3d ear, Vec3d source,
                                     float support, boolean submerged) {
        if (planes.isEmpty() || support <= 0f || world == null) return List.of();
        List<Return> returns = new ArrayList<>(6);
        double direct = ear.distanceTo(source);
        for (Plane plane : planes) {
            Vec3d point = specularPoint(plane, ear, source);
            if (point == null) continue;
            Direction face = plane.normal();
            Vec3d behind = point.add(-0.02*face.getOffsetX(), -0.02*face.getOffsetY(), -0.02*face.getOffsetZ());
            BlockHitResult hit = world.clipBlocks(ear, behind, WorldProbe.ShapeMode.COLLISION);
            if (hit.getType() != HitResult.Type.BLOCK || hit.getSide() != face
                    || hit.getPos().squaredDistanceTo(point) > 0.0025) continue;
            AcousticMaterial material = world.materialAt(hit.getBlockPos());
            HitPoint surface = new HitPoint(0,point.x,point.y,point.z,0,0,material,face);
            if (!world.visibleFromSurface(surface, source)) continue;
            double length = source.distanceTo(point) + ear.distanceTo(point);
            double delay = (length - direct) / (submerged ? 1500.0 : 340.0);
            if (delay < 0.001 || delay > 0.38) continue;
            double reflected = Math.sqrt((1.0 - material.absorption()) * (1.0 - 0.65 * material.roughness()));
            float amplitude = (float)(0.66 * support * reflected * 8.0 / (8.0 + 0.65 * length));
            float treble = (float)Math.clamp(material.hfReflect() * Math.exp(-length * 0.003),0.12,0.94);
            returns.add(new Return(face.ordinal(), point.x, point.y, point.z, (float)delay, amplitude, treble));
        }
        return List.copyOf(returns);
    }
}
