package com.example.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockEntityDataPacket;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/** Settings sync on edit and chunk watch. No server tick or animation packets. */
public final class StageLampEntity extends BlockEntity {
    private LightCue cue = LightCue.DEFAULT;
    private long source;
    private int savedSteps, pitch=23;
    private long whiteUntil, fadeEnd;
    private LightCue previous = LightCue.DEFAULT;
    private boolean previousLit;
    private int previousTilt, previousFace;

    public boolean fading() { return fadeEnd>level.getGameTime(); }
    public long fadeEnd() { return fadeEnd; }
    public LightCue previous() { return previous; }
    public int previousTilt() { return previousTilt; }
    public int previousFace() { return previousFace; }
    public boolean previousLit() { return previousLit; }

    public void transition(LightCue program,long owner,int angle,boolean lit,net.minecraft.core.Direction face) {
        previous=cue;
        previousTilt=pitch;
        previousFace=face.ordinal();
        previousLit=lit;
        fadeEnd=level.getGameTime()+20;
        whiteUntil=0;
        if (cue.sequence()!=0) savedSteps=cue.sequence();
        pitch=LightCue.tilt(angle);
        cue=program;
        source=owner;
        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
    }

    public void restore(LightCue program,int saved,int tilt) {
        savedSteps=Math.clamp(saved,0,625);
        pitch=LightCue.tilt(tilt);
        apply(program,Long.MIN_VALUE);
    }

    public int pitch() { return pitch; }
    public boolean white() { return whiteUntil>level.getGameTime(); }
    public void white(boolean active) {
        whiteUntil=active ? level.getGameTime()+15 : 0;
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
    }

    public LightCue edit(LightCue.Edit edit, int value) {
        if (edit==LightCue.Edit.TILT && pitch!=LightCue.tilt(value)) {
            pitch=LightCue.tilt(value);
            setChanged();
            level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
        }
        return edit==LightCue.Edit.LOOP ? cue.loop(savedSteps) : cue.edit(edit,value);
    }


    public StageLampEntity(BlockPos pos, BlockState state) {
        super(ModBlocks.STAGE_LAMP_ENTITY, pos, state);
    }

    @Override public void setChanged() {
        if (com.example.util.SaveSafety.isDirtyWriteAllowed(level)) super.setChanged();
    }

    public LightCue cue() { return cue; }
    public long source() { return source; }
    public void apply(LightCue value, long owner) {
        if (cue.equals(value) && source == owner) return;
        if (cue.sequence()!=0) savedSteps=cue.sequence();
        fadeEnd=0;
        cue = value;
        source = owner;
        setChanged();
        level.sendBlockUpdated(worldPosition, getBlockState(), getBlockState(), 2);
    }

    @Override protected void saveAdditional(net.minecraft.world.level.storage.ValueOutput data) {
        super.saveAdditional(data);
        data.putLong("Show",cue.show());
        data.putLong("Program", cue.pack());
        data.putInt("Sequence", cue.sequence());
        data.putLong("Console", source);
        data.putInt("Pitch",pitch);
        data.putInt("SavedSteps",savedSteps);
    }

    @Override protected void loadAdditional(net.minecraft.world.level.storage.ValueInput data) {
        super.loadAdditional(data);
        cue = LightCue.unpack(data.getLongOr("Program", LightCue.DEFAULT.pack()), data.getIntOr("Sequence", 0));
        cue=cue.withShow(data.getLongOr("Show",0));
        fadeEnd=data.getLongOr("FadeEnd",0);
        if (fadeEnd!=0) {
            previous=LightCue.unpack(data.getLongOr("Before",0),data.getIntOr("BeforeSeq",0)).withShow(data.getLongOr("BeforeShow",0));
            previousLit=data.getIntOr("BeforeLit",0)==1;
            previousTilt=LightCue.tilt(data.getIntOr("BeforeTilt",0));
            previousFace=Math.clamp(data.getIntOr("BeforeFace",0),0,5);
        }
        savedSteps=data.getIntOr("SavedSteps",0);
        pitch=LightCue.tilt(data.getIntOr("Pitch",23));
        whiteUntil=data.getLongOr("WhiteUntil",0L);
        source = data.getLongOr("Console", 0L);
    }

    @Override public Packet<ClientGamePacketListener> getUpdatePacket() {
        return ClientboundBlockEntityDataPacket.create(this);
    }

    @Override public CompoundTag getUpdateTag(HolderLookup.Provider lookup) {
        var tag=saveWithoutMetadata(lookup);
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
