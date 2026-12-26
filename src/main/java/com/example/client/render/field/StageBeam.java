package com.example.client.render.field;

import net.minecraft.client.world.ClientWorld;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.RaycastContext;

/** Camera-facing integral of a soft conical shaft. All vertices are local to the north-facing fixture.
 * World queries are confined to extraction. The submit callback sees only an immutable snapshot. */
record StageBeam(float length, float lateral, float vertical, float axialView, boolean floor, boolean wall,
                 boolean pool, float strength, int rgb, float pan, float C, float S, float skew) {
    StageBeam(float length,float lateral,float vertical,float view,boolean floor,boolean wall,
            boolean pool,float strength,int rgb,float pan) {
        this(length,lateral,vertical,view,floor,wall,pool,strength,rgb,pan,
                (float)Math.cos(Math.toRadians(23)),(float)Math.sin(Math.toRadians(23)),0);
    }

    // Pose the bracket and optical assembly separately. All tilt values share the same GPU meshes.
    static org.joml.Matrix4f bracket(Direction mount) {
        var pose=new org.joml.Matrix4f().translation(.5f,Y,.5f);
        if (mount==Direction.DOWN) pose.rotateZ((float)Math.PI).scale(1,Y/(1-Y),1);
        else if (mount!=Direction.UP) pose.rotateY((float)Math.atan2(mount.getOffsetX(),mount.getOffsetZ()))
                .rotateX((float)Math.PI/2).scale(1,.5f/(1-Y),1);
        return pose.translate(-.5f,-Y,-.5f);
    }

    static org.joml.Matrix4f head(float pitch) {
        return new org.joml.Matrix4f().translation(.5f,Y,.5f)
                .rotateX((float)Math.toRadians(23-pitch)).translate(-.5f,-Y,-.5f);
    }

    private static final float SPREAD = .116f;
    private static final float Y = 7.2f/16, MOUTH = 5.44f/16, REACH = 28;
    // scripts/mq_field/spot.py places the nine convex crowns just behind this plane.
    private static final float PITCH = 2.75f/16, OPTIC = 1.09f/16;
    private static final float[] LENS_ALPHA = {255, 212, 112, 0};
    private static final int SECTORS = 24;
    private static final float[] COS = new float[SECTORS+1], SIN = new float[SECTORS+1];
    private static final float[] FALLOFF = {1f,.94f,.76f,.52f,.29f,.13f,.046f,.012f,0};
    static {
        for (int i=0;i<=SECTORS;i++) {
            COS[i]=(float)Math.cos(i*Math.PI*2/SECTORS);
            SIN[i]=(float)Math.sin(i*Math.PI*2/SECTORS);
        }
    }

    static String mesh(BlockPos pos, Vec3d eye) {
        return eye.squaredDistanceTo(pos.getX()+.5,pos.getY()+.5,pos.getZ()+.5) > 144
                ? "far/block/stage_lamp" : "block/stage_lamp";
    }

    static StageBeam sample(ClientWorld world, BlockPos pos, Direction facing, Vec3d eye) {
        var lamp = com.example.util.LoadedWorldAccess.getBlockEntity(world,pos) instanceof com.example.block.StageLampEntity entity ? entity : null;
        double time = (world.getTime() + MinecraftClient.getInstance().getRenderTickCounter().getTickDelta(false)) / 20.0;
        var pose=MovingHead.solve(world,pos,facing,lamp,time);
        var frame=pose.frame();
        float tilt=pose.tilt();
        float C=(float)Math.cos(Math.toRadians(tilt)), S=(float)Math.sin(Math.toRadians(tilt));
        // A dark moving head still points at the performer, without a beam or raycast.
        if (frame.gain() <= 0) return new StageBeam(0,0,0,0,false,false,false,0,frame.rgb(),frame.pan(),C,S,0);
        double angle = Math.toRadians(frame.pan());
        int dx=facing.getOffsetX(), dz=facing.getOffsetZ();
        double fx=dx*Math.cos(angle)+dz*Math.sin(angle), fz=dz*Math.cos(angle)-dx*Math.sin(angle);
        Vec3d center=new Vec3d(pos.getX()+.5,pos.getY()+Y,pos.getZ()+.5);
        var v=eye.subtract(center);
        double distance=v.length();
        if (distance>72) return null;
        double x=-fz*v.x+fx*v.z, z=-fx*v.x-fz*v.z;
        double y=C*v.y-S*z, along=-S*v.y-C*z;
        double norm=Math.hypot(x,y);
        // The section's horizontal axis is perpendicular to the sightline and beam axis.
        float lateral=norm<1e-6 ? 1 : (float)(-y/norm);
        float vertical=norm<1e-6 ? 0 : (float)(x/norm);
        Vec3d axis=new Vec3d(fx*C,-S,fz*C);
        var camera=MinecraftClient.getInstance().getCameraEntity();
        if (camera==null) return null;
        var hit=world.raycast(new RaycastContext(center.add(axis.multiply(Math.min(.51/(C*Math.max(Math.abs(fx),Math.abs(fz))),(S>0 ? Y+.01 : 1.01-Y)/Math.abs(S)))),center.add(axis.multiply(REACH)),
                RaycastContext.ShapeType.COLLIDER, RaycastContext.FluidHandling.NONE, camera));
        boolean blocked=hit.getType()==HitResult.Type.BLOCK;
        float length=blocked ? (float)center.distanceTo(hit.getPos()) : REACH;
        boolean floor=blocked && Math.abs(S)>.12 && hit.getSide()==(S>0 ? Direction.UP : Direction.DOWN);
        int nx=hit.getSide().getOffsetX(),nz=hit.getSide().getOffsetZ();
        double dot=nx*fx+nz*fz;
        boolean wall=blocked && dot<-.3 && C>.2;
        float shear=wall?(float)((-fz*nx+fx*nz)/dot):0;
        boolean pool=floor || wall;
        // Sample four supports at the edge. A single prop or a thin topping should not cancel the pool.
        if (pool && length>4) {
            int r=Math.max(1,(int)Math.round(radius(length)*.65));
            int supported=0;
            if(wall) { dx=-nx; dz=-nz; }
            for(int i=-1;i<=1;i+=2) for(int j=-1;j<=1;j+=2) {
                var p=hit.getBlockPos().add(-dz*i*r+(floor ? dx*j*r : 0),floor ? 0 : j*r,dx*i*r+(floor ? dz*j*r : 0));
                if (world.isChunkLoaded(p) && (!world.getBlockState(p).isAir()
                        || !world.getBlockState(p.offset(hit.getSide().getOpposite())).isAir())) supported++;
            }
            pool=supported>=2;
        }
        float view=(float)(along/Math.max(1e-5,distance));
        return new StageBeam(length,lateral,vertical,view,floor,wall,pool,frame.gain()*(float)Math.min(1,(72-distance)/18),frame.rgb(),frame.pan(),C,S,shear);
    }

    float tiltDegrees() { return (float)Math.toDegrees(Math.atan2(S,C)); }

    interface Vertex { void point(float x,float y,float z,int color); }
    private static float radius(float t) { return .285f+SPREAD*(t-MOUTH); }
    private int color(float intensity) {
        return (Math.clamp(Math.round(strength*intensity),0,255)<<24) | rgb;
    }

    void draw(Vertex out) {
        if (strength<=0) return;
        if (axialView>0) {
            float view = Math.min(1, axialView*2.5f);
            for (int row=-1; row<=1; row++) for (int col=-1; col<=1; col++) {
                emitter(out, col*PITCH, row*PITCH, view);
            }
            disk(out, false, .54f, 56*axialView);
        }
        if (length<=MOUTH+.01f) return;
        float from=0;
        for(int i=1;i<=16;i++) {
            float t=i/16f, to=t*t*(3-2*t);
            for (int n=-8;n<8;n++) {
                shaft(out,from,n);
                shaft(out,to,n);
                shaft(out,to,n+1);
                shaft(out,from,n+1);
            }
            from=to;
        }
        if (pool) disk(out,true,radius(length)*.82f,142/(1+.08f*length));
    }

    private void emitter(Vertex out, float x, float y, float view) {
        // Twelve sectors per cell share the pool's trigonometry table.
        for (int k=0; k<3; k++) for (int a=0; a<SECTORS; a+=2) {
            lensPoint(out, x, y, view, k, a);
            lensPoint(out, x, y, view, k+1, a);
            lensPoint(out, x, y, view, k+1, a+2);
            lensPoint(out, x, y, view, k, a+2);
        }
    }

    private void lensPoint(Vertex out, float cx, float cy, float view, int k, int a) {
        float x=cx+COS[a]*k*OPTIC/3, y=cy-SIN[a]*k*OPTIC/3;
        out.point(.5f+x, Y-S*MOUTH+C*y, .5f-C*MOUTH-S*y, color(view*LENS_ALPHA[k]));
    }

    private void shaft(Vertex out,float fraction,int n) {
        // Intersect each generator of the widening cone with the receiving plane.
        // Clamping all edges to the centre-ray length leaves a straight cut across the pool.
        float slope = n/8f*(floor ? vertical*C/S : wall ? (-vertical*S-lateral*skew)/C : 0);
        float end = length + slope * radius(length) / (1 - SPREAD * slope);
        float span = Math.clamp(end - MOUTH,0,REACH - MOUTH);
        float d = fraction * span, t = MOUTH + d;
        float off=n*radius(t)/8, x=lateral*off, y=vertical*off;
        float fade=Math.clamp((REACH-t)/4,0,1);
        float edge=Math.clamp((span-d)/Math.max(.12f,1.25f*radius(t)),0,1);
        // Merge at the face without a hot centre stripe across the middle optic.
        float merge=Math.clamp(d/.38f,0,1);
        float opacity=(36+85/(1+2*d))*(.18f+.82f*merge*(2-merge))*fade*edge*edge*(3-2*edge)/(1+.082f*d);
        out.point(.5f+x,Y-S*t+C*y,.5f-C*t-S*y,color(opacity*FALLOFF[Math.abs(n)]));
    }

    private void disk(Vertex out,boolean surface,float radius,float peak) {
        for (int k=0;k<8;k++) for(int a=0;a<SECTORS;a++) {
            ring(out,surface,radius,peak,k,a);
            ring(out,surface,radius,peak,k+1,a);
            ring(out,surface,radius,peak,k+1,a+1);
            ring(out,surface,radius,peak,k,a+1);
        }
    }

    private void ring(Vertex out,boolean surface,float r,float peak,int k,int a) {
        float x=COS[a]*k*r/8, y=SIN[a]*k*r/8*(surface && floor ? 1 : -1);
        int argb=color(peak*FALLOFF[k]);
        if (!surface) out.point(.5f+x,Y-S*MOUTH+C*y,.5f-C*MOUTH-S*y,argb);
        else if (floor) out.point(.5f+x,Y-S*length+Math.copySign(.006f,S),.5f-C*length-y/S,argb);
        else out.point(.5f+x,Y-S*length+(y+S*x*skew)/C,.5f-C*length+x*skew+.006f,argb);
    }
}
