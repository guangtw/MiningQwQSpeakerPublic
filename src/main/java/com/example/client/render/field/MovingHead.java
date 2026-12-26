package com.example.client.render.field;

import com.example.block.LightCue;
import com.example.block.StageLampBlock;
import com.example.block.StageLampEntity;
import com.example.client.StageColors;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.WeakHashMap;

/** Pan and tilt are solved around the same optical pivot as the hardware mesh. */
final class MovingHead {
    record Pose(LightCue.Frame frame,float tilt) {}
    private static final WeakHashMap<StageLampEntity,Tracker> tracking=new WeakHashMap<>();
    private static final class Tracker {
        double time,pan,tilt;
        int aim;
    }

    static double wrap(double deg) { return deg-360*Math.floor((deg+180)/360); }

    private record Angles(double pan,double tilt) {}

    private static Angles aim(ClientWorld world,BlockPos pos,long owner,Direction facing,int aim,double time) {
        BlockPos focus=BlockPos.fromLong(owner).add(LightCue.dx(aim),LightCue.dy(aim),LightCue.dz(aim));
        double x=focus.getX()+.5,y=focus.getY()+.5,z=focus.getZ()+.5;
        if (aim==LightCue.PERFORMER) {
            int actor=com.example.stagelink.MicClient.performer(owner);
            if (actor>=0 && world.getEntityById(actor) instanceof net.minecraft.entity.player.PlayerEntity player
                    && player.isAlive() && !player.isSpectator()) {
                var point=player.getLerpedPos((float)(time*20-Math.floor(time*20)));
                x=point.x; y=point.y+player.getHeight()*.72; z=point.z;
            }
        } else if (LightCue.tracking(aim)) {
            double best=16*16;
            int id=Integer.MAX_VALUE;
            for (var player:world.getPlayers()) {
                if (player.isSpectator() || !player.isAlive()) continue;
                double distance=player.squaredDistanceTo(focus.getX()+.5,focus.getY()+.5,focus.getZ()+.5);
                if (distance>best || distance==best && player.getId()>=id) continue;
                id=player.getId();
                best=distance;
                var point=player.getLerpedPos((float)(time*20-Math.floor(time*20)));
                x=point.x; y=point.y+player.getHeight()*.72; z=point.z;
            }
        }
        double dx=x-pos.getX()-.5,dz=z-pos.getZ()-.5;
        double yaw=Math.toDegrees(Math.atan2(dx,dz)-Math.atan2(facing.getOffsetX(),facing.getOffsetZ()));
        double pitch=Math.toDegrees(Math.atan2(pos.getY()+.45-y,Math.hypot(dx,dz)));
        return new Angles(yaw,Math.clamp(pitch,-89,89));
    }

    static Pose solve(ClientWorld world,BlockPos pos,Direction facing,StageLampEntity lamp,double time) {
        if (lamp==null) return new Pose(LightCue.DEFAULT.frame(time,0),23);
        boolean ground=lamp.getCachedState().get(StageLampBlock.MOUNT)==Direction.DOWN;
        LightCue cue=lamp.cue();
        long owner=lamp.source();
        var frame=StageColors.frame(owner,cue,time);
        float tilt=ground ? -lamp.pitch() : lamp.pitch();
        float pan=frame.pan(), gain=lamp.getCachedState().get(StageLampBlock.LIT) ? frame.gain() : 0;
        int color=frame.rgb();
        if (cue.aim()==LightCue.PERFORMER && com.example.stagelink.MicClient.performer(owner)<0) gain*=.08f;
        if (cue.aim()!=0 && owner!=Long.MIN_VALUE) {
            var target=aim(world,pos,owner,facing,cue.aim(),time);
            var tracker=tracking.computeIfAbsent(lamp,ignored->new Tracker());
            double dt=time-tracker.time;
            double weight=dt<0 || dt>.6 || tracker.aim!=cue.aim() ? 1 : 1-Math.exp(-dt*12);
            tracker.pan=wrap(tracker.pan+wrap(target.pan-tracker.pan)*weight);
            tracker.tilt+=(target.tilt-tracker.tilt)*weight;
            tracker.time=time;
            tracker.aim=cue.aim();
            pan=(float)tracker.pan;
            tilt=(float)tracker.tilt;
        }
        if (lamp.fading()) {
            float a=Math.clamp((float)(1+time-lamp.fadeEnd()/20.0),0,1);
            a=a*a*(3-2*a);
            var old=StageColors.frame(owner,lamp.previous(),time);
            Direction before=Direction.values()[lamp.previousFace()];
            double shift=Math.toDegrees(Math.atan2(before.getOffsetX(),before.getOffsetZ())-
                    Math.atan2(facing.getOffsetX(),facing.getOffsetZ()));
            float start=(float)(old.pan()+shift);
            float startTilt=(ground ? -1 : 1)*lamp.previousTilt();
            if (lamp.previous().aim()!=0 && owner!=Long.MIN_VALUE) {
                var prior=aim(world,pos,owner,facing,lamp.previous().aim(),time);
                start=(float)prior.pan();
                startTilt=(float)prior.tilt();
            }
            pan=start+(float)wrap(pan-start)*a;
            tilt=tilt*a+startTilt*(1-a);
            gain=gain*a+(lamp.previousLit() ? old.gain()*(1-a) : 0);
            color=StageColors.blend(old.rgb(),color,a);
        }
        if (lamp.white()) { color=0xfff4dd; gain=1; }
        return new Pose(new LightCue.Frame(color,gain,pan),tilt);
    }
}
