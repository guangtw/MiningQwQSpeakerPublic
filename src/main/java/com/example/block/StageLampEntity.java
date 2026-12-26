package com.example.block;

import net.minecraft.block.BlockState;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.listener.ClientPlayPacketListener;
import net.minecraft.network.packet.Packet;
import net.minecraft.network.packet.s2c.play.BlockEntityUpdateS2CPacket;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.util.math.BlockPos;

/** Settings sync on edit and chunk watch. No server tick or animation packets. */
public final class StageLampEntity extends BlockEntity {
    private LightCue cue = LightCue.DEFAULT;
    private long source;
    private int savedSteps, pitch=23;
    private long whiteUntil, fadeEnd;
    private LightCue previous = LightCue.DEFAULT;
    private boolean previousLit;
    private int previousTilt, previousFace;

    public boolean fading() { return fadeEnd>world.getTime(); }
    public long fadeEnd() { return fadeEnd; }
    public LightCue previous() { return previous; }
    public int previousTilt() { return previousTilt; }
    public int previousFace() { return previousFace; }
    public boolean previousLit() { return previousLit; }

    public void transition(LightCue program,long owner,int angle,boolean lit,net.minecraft.util.math.Direction face) {
        previous=cue;
        previousTilt=pitch;
        previousFace=face.ordinal();
        previousLit=lit;
        fadeEnd=world.getTime()+20;
        whiteUntil=0;
        if (cue.sequence()!=0) savedSteps=cue.sequence();
        pitch=LightCue.tilt(angle);
        cue=program;
        source=owner;
        markDirty();
        world.updateListeners(pos, getCachedState(), getCachedState(), 2);
    }

    public void restore(LightCue program,int saved,int tilt) {
        savedSteps=Math.clamp(saved,0,625);
        pitch=LightCue.tilt(tilt);
        apply(program,Long.MIN_VALUE);
    }

    public int pitch() { return pitch; }
    public boolean white() { return whiteUntil>world.getTime(); }
    public void white(boolean active) {
        whiteUntil=active ? world.getTime()+15 : 0;
        world.updateListeners(pos, getCachedState(), getCachedState(), 2);
    }

    public LightCue edit(LightCue.Edit edit, int value) {
        if (edit==LightCue.Edit.TILT && pitch!=LightCue.tilt(value)) {
            pitch=LightCue.tilt(value);
            markDirty();
            world.updateListeners(pos, getCachedState(), getCachedState(), 2);
        }
        return edit==LightCue.Edit.LOOP ? cue.loop(savedSteps) : cue.edit(edit,value);
    }


    public StageLampEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.STAGE_LAMP_ENTITY, pos, state);
    }

    @Override public void markDirty() {
        if (com.example.util.SaveSafety.isDirtyWriteAllowed(world)) super.markDirty();
    }

    public LightCue cue() { return cue; }
    public long source() { return source; }
    public void apply(LightCue value, long owner) {
        if (cue.equals(value) && source == owner) return;
        if (cue.sequence()!=0) savedSteps=cue.sequence();
        fadeEnd=0;
        cue = value;
        source = owner;
        markDirty();
        world.updateListeners(pos, getCachedState(), getCachedState(), 2);
    }

    @Override protected void writeNbt(NbtCompound data, RegistryWrapper.WrapperLookup lookup) {
        super.writeNbt(data, lookup);
        data.putLong("Show",cue.show());
        data.putLong("Program", cue.pack());
        data.putInt("Sequence", cue.sequence());
        data.putLong("Console", source);
        data.putInt("Pitch",pitch);
        data.putInt("SavedSteps",savedSteps);
    }

    @Override protected void readNbt(NbtCompound data, RegistryWrapper.WrapperLookup lookup) {
        super.readNbt(data, lookup);
        cue = data.contains("Program") ? LightCue.unpack(data.getLong("Program"), data.getInt("Sequence")) : LightCue.DEFAULT;
        cue=cue.withShow(data.getLong("Show"));
        fadeEnd=data.getLong("FadeEnd");
        if (fadeEnd!=0) {
            previous=LightCue.unpack(data.getLong("Before"),data.getInt("BeforeSeq")).withShow(data.getLong("BeforeShow"));
            previousLit=data.getInt("BeforeLit")==1;
            previousTilt=LightCue.tilt(data.getInt("BeforeTilt"));
            previousFace=Math.clamp(data.getInt("BeforeFace"),0,5);
        }
        savedSteps=data.getInt("SavedSteps");
        pitch=LightCue.tilt(data.getInt("Pitch"));
        whiteUntil=data.getLong("WhiteUntil");
        source = data.getLong("Console");
    }

    @Override public Packet<ClientPlayPacketListener> toUpdatePacket() {
        return BlockEntityUpdateS2CPacket.create(this);
    }

    @Override public NbtCompound toInitialChunkDataNbt(RegistryWrapper.WrapperLookup lookup) {
        var tag=createNbt(lookup);
        tag.putLong("WhiteUntil",whiteUntil);
        if (fadeEnd!=0 && fading()) {
            tag.putLong("FadeEnd",fadeEnd);
            tag.putLong("Before",previous.pack());
            tag.putInt("BeforeSeq",previous.sequence());
            tag.putLong("BeforeShow",previous.show());
            tag.putInt("BeforeLit",previousLit ? 1 : 0);
            tag.putInt("BeforeTilt",previousTilt);
            tag.putInt("BeforeFace",previousFace);
        }
        return tag;
    }
}
