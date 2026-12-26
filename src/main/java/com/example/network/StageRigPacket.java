package com.example.network;

import com.example.MiningQwQMod;
import com.example.block.ModBlocks;
import com.example.block.LightCue;
import com.example.block.StageLampEntity;
import com.example.block.MusicConsoleBlockEntity;
import com.example.block.StageLampBlock;
import com.example.screen.ScreenDisplayMode;
import com.example.util.LoadedWorldAccess;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.block.Block;
import net.minecraft.network.PacketByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Server snapshot. A command can only address fixtures in this same bounded, loaded set. */
public record StageRigPacket(BlockPos pos, String name, int speakers, int screens, boolean conflict,
                             ScreenDisplayMode display, boolean lyrics, String url, String audio,
                             List<Lamp> lamps, boolean truncated, boolean playing, int progress, int duration,
                             int volume, List<BlockPos> boxes, List<BlockPos> displays, int looks) implements CustomPayload {
    public StageRigPacket {
        url = com.example.util.SafeUrlPolicy.screen(url,4096,true);
        audio = com.example.util.SafeUrlPolicy.screen(audio,4096,false);
    }
    public StageRigPacket(BlockPos pos, String name, int speakers, int screens, boolean conflict,
                          ScreenDisplayMode display, boolean lyrics, String url, String audio,
                          List<Lamp> lamps, boolean truncated, boolean playing, int progress, int duration,
                          int volume, List<BlockPos> boxes, List<BlockPos> displays) {
        this(pos,name,speakers,screens,conflict,display,lyrics,url,audio,lamps,truncated,playing,progress,duration,volume,boxes,displays,0);
    }
    public record Lamp(BlockPos pos, boolean lit, Direction facing, LightCue cue, int pitch) {
        public Lamp(BlockPos pos, boolean lit, Direction facing, LightCue cue) { this(pos,lit,facing,cue,23); }
    }
    public static final int RANGE = 48;
    private static final int LIMIT = 512;
    public static final Id<StageRigPacket> PACKET_ID = new Id<>(Identifier.of(MiningQwQMod.MOD_ID, "stage_rig"));
    public static final PacketCodec<PacketByteBuf, StageRigPacket> CODEC = PacketCodec.of(
            StageRigPacket::write, StageRigPacket::read);

    public static void register() { PayloadTypeRegistry.playS2C().register(PACKET_ID, CODEC); }
    @Override public Id<? extends CustomPayload> getId() { return PACKET_ID; }

    private void write(PacketByteBuf buf) {
        buf.writeBlockPos(pos);
        buf.writeString(name);
        buf.writeInt(speakers);
        buf.writeInt(screens);
        buf.writeBoolean(conflict);
        buf.writeEnumConstant(display);
        buf.writeBoolean(lyrics);
        buf.writeString(url);
        buf.writeString(audio);
        buf.writeBoolean(truncated);
        buf.writeBoolean(playing);
        buf.writeInt(progress);
        buf.writeInt(duration);
        buf.writeInt(volume);
        buf.writeInt(looks);
        for (var points:List.of(boxes,displays)) {
            buf.writeInt(points.size());
            for (var point:points) buf.writeBlockPos(point);
        }
        buf.writeInt(lamps.size());
        for (Lamp lamp : lamps) {
            buf.writeBlockPos(lamp.pos());
            buf.writeBoolean(lamp.lit());
            buf.writeEnumConstant(lamp.facing());
            buf.writeLong(lamp.cue().pack());
            buf.writeInt(lamp.cue().sequence());
            buf.writeInt(lamp.pitch());
            buf.writeLong(lamp.cue().show());
        }
    }

    private static List<BlockPos> points(PacketByteBuf buf) {
        int size=buf.readInt();
        if (size<0 || size>LIMIT) throw new IllegalArgumentException("Invalid landmark count");
        List<BlockPos> points=new ArrayList<>(size);
        while (size-->0) points.add(buf.readBlockPos());
        return List.copyOf(points);
    }

    private static StageRigPacket read(PacketByteBuf buf) {
        var pos = buf.readBlockPos();
        var name = buf.readString();
        int speakers = buf.readInt(), screens = buf.readInt();
        boolean conflict = buf.readBoolean();
        var display = buf.readEnumConstant(ScreenDisplayMode.class);
        boolean lyrics = buf.readBoolean();
        String url = buf.readString(), audio = buf.readString();
        boolean truncated = buf.readBoolean();
        boolean playing=buf.readBoolean();
        int progress=buf.readInt(), duration=buf.readInt(), volume=buf.readInt();
        int looks=buf.readInt();
        var boxes=points(buf);
        var displays=points(buf);
        int count = buf.readInt();
        if (count < 0 || count > LIMIT) throw new IllegalArgumentException("Invalid fixture count");
        List<Lamp> lamps = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            var at=buf.readBlockPos();
            boolean lit=buf.readBoolean();
            var facing=buf.readEnumConstant(Direction.class);
            var program=LightCue.unpack(buf.readLong(),buf.readInt());
            int pitch=buf.readInt();
            lamps.add(new Lamp(at,lit,facing,program.withShow(buf.readLong()),pitch));
        }
        return new StageRigPacket(pos, name, speakers, screens, conflict, display, lyrics, url, audio, lamps, truncated,
                playing,progress,duration,volume,boxes,displays,looks);
    }

    static StageRigPacket standby(MusicConsoleBlockEntity console) {
        com.example.stagelink.MicDirectory.standby(console);
        return capture(console,null,true);
    }

    public static StageRigPacket capture(MusicConsoleBlockEntity console, LampEditPacket edit) {
        return capture(console,edit,false);
    }

    private static StageRigPacket capture(MusicConsoleBlockEntity console,LampEditPacket edit,boolean standby) {
        var world = console.getWorld();
        var p = console.getPos();
        var owns = console.lampOwnership();
        List<Lamp> lamps = new ArrayList<>();
        boolean truncated = false;
        scan:
        for (int cx = (p.getX()-RANGE)>>4; cx <= (p.getX()+RANGE)>>4; cx++) {
            for (int cz = (p.getZ()-RANGE)>>4; cz <= (p.getZ()+RANGE)>>4; cz++) {
                var chunk = LoadedWorldAccess.getChunk(world, cx, cz);
                if (chunk == null) continue;
                var sections = chunk.getSectionArray();
                for (int k = 0; k < sections.length; k++) {
                    int bottom = chunk.sectionIndexToCoord(k) << 4;
                    if (bottom > p.getY()+RANGE || bottom+15 < p.getY()-RANGE) continue;
                    var section = sections[k];
                    if (!section.hasAny(state -> state.isOf(ModBlocks.STAGE_LAMP_BLOCK))) continue;
                    for (int y=0;y<16;y++) for (int z=0;z<16;z++) for (int x=0;x<16;x++) {
                        var state = section.getBlockState(x,y,z);
                        if (!state.isOf(ModBlocks.STAGE_LAMP_BLOCK)) continue;
                        var at = new BlockPos(cx*16+x, bottom+y, cz*16+z);
                        if (p.getSquaredDistance(at) > RANGE*RANGE || !owns.test(at)) continue;
                        if (standby && state.get(StageLampBlock.LIT)) {
                            state=state.with(StageLampBlock.LIT,false);
                            world.setBlockState(at,state,Block.NOTIFY_ALL);
                        }
                        if (lamps.size() == LIMIT) { truncated = true; if (standby) continue; break scan; }
                        var lamp = chunk.getBlockEntity(at) instanceof StageLampEntity fixture ? fixture : null;
                        var cue = lamp == null ? LightCue.DEFAULT : lamp.cue();
                        if (lamp!=null && standby) {
                            lamp.white(false);
                            cue=cue.blackout(false,false);
                            lamp.apply(cue,p.asLong());
                        }
                        if (edit != null && edit.targets().contains(at) && lamp != null && edit.edit()!=LightCue.Edit.PRESET) {
                            if (edit.edit()==LightCue.Edit.WHITE) lamp.white(edit.value()!=0);
                            boolean restore=cue.dark() ? cue.restoreLit() : state.get(StageLampBlock.LIT);
                            cue = edit.edit()==LightCue.Edit.DARK
                                    ? cue.blackout(edit.value()!=0,restore)
                                    : lamp.edit(edit.edit(), edit.value());
                            var next = switch (edit.edit()) {
                                case DARK -> state.with(StageLampBlock.LIT,edit.value()==0 && restore);
                                case ON, OFF -> state.with(StageLampBlock.LIT, edit.edit() == LightCue.Edit.ON);
                                case ROTATE -> state.with(StageLampBlock.FACING,
                                        state.get(StageLampBlock.FACING).rotateYClockwise());
                                case LEVEL -> state.with(StageLampBlock.LEVEL, (cue.level()*15 + 99)/100);
                                default -> state;
                            };
                            if (next != state && world.setBlockState(at, next, Block.NOTIFY_ALL)) state = next;
                            if (edit.edit()!=LightCue.Edit.WHITE) lamp.apply(cue, p.asLong());
                        }
                        lamps.add(new Lamp(at, state.get(StageLampBlock.LIT), state.get(StageLampBlock.FACING), cue, lamp==null ? 23 : lamp.pitch()));
                    }
                }
            }
        }
        if (edit!=null && edit.edit()==LightCue.Edit.PRESET) {
            lamps=LightOrder.preset(lamps,edit);
            for (Lamp l:lamps) if (edit.targets().contains(l.pos()) &&
                    LoadedWorldAccess.getBlockEntity(world,l.pos()) instanceof StageLampEntity lamp) {
                var state=world.getBlockState(l.pos());
                var next=state.with(StageLampBlock.LIT,true).with(StageLampBlock.LEVEL,(l.cue().level()*15+99)/100);
                if (state!=next) world.setBlockState(l.pos(),next,Block.NOTIFY_ALL);
                lamp.apply(l.cue(),p.asLong());
            }
        }
        if (edit != null && lamps.stream().anyMatch(l -> edit.targets().contains(l.pos()))
                && (edit.edit()==LightCue.Edit.BAND || edit.edit()==LightCue.Edit.MUSIC || edit.edit()==LightCue.Edit.MOTION || edit.edit()==LightCue.Edit.STEP || edit.edit()==LightCue.Edit.GROUP || edit.edit()==LightCue.Edit.ORDER
                || edit.edit()==LightCue.Edit.GROUP_ORDER)) {
            lamps=LightOrder.arrange(lamps, edit);
            for (Lamp l : lamps) {
                if (LoadedWorldAccess.getBlockEntity(world,l.pos()) instanceof StageLampEntity lamp)
                    lamp.apply(l.cue(),p.asLong());
            }
        }
        if (edit!=null && LampEditPacket.scene(edit.edit()) && edit.value()>=0 && edit.value()<4) {
            int slot=edit.value();
            var scenes=console.scenes();
            if (edit.edit()==LightCue.Edit.STORE && !truncated) {
                if (scenes.store(slot,console.getScreenDisplayMode(),console.isStageLyricsMode(),console.getStageScreenUrl(),
                        console.independentStageAudio(),console.getMasterVolume(),lamps)) console.markDirty();
            } else if (edit.edit()==LightCue.Edit.DELETE) {
                scenes.clear(slot);
                console.markDirty();
            } else if (edit.edit()==LightCue.Edit.RECALL) {
                var look=scenes.recall(slot);
                if (look!=null && console.recallLook(look)) {
                    restoreLights(console,lamps,look.fixtures());
                }
            }
        }
        lamps.sort(Comparator.comparingDouble(l -> p.getSquaredDistance(l.pos())));
        return new StageRigPacket(p, console.getConsoleDisplayName(), console.getTotalSpeakerCount(),
                console.getManagedScreenOriginCount(), console.hasControllerConflict(), console.getScreenDisplayMode(),
                console.isStageLyricsMode(), console.getStageScreenUrl(), console.independentStageAudio(), lamps, truncated,
                console.isPlaying(), console.getDisplayPlayProgress(), console.getTotalDuration(), console.getMasterVolume(),
                console.speakerLandmarks(),console.screenLandmarks(),console.scenes().mask());
    }

    /** Shows recall the lighting track in isolation, leaving the screen and program bus alone. */
    public static void showLights(MusicConsoleBlockEntity console, java.util.Map<BlockPos,Lamp> snapshot) {
        var owns = console.lampOwnership();
        var world = console.getWorld();
        var p = console.getPos();
        var current = new ArrayList<Lamp>();
        for (var pos : snapshot.keySet()) {
            if (p.getSquaredDistance(pos)>RANGE*RANGE || !owns.test(pos) ||
                    !(LoadedWorldAccess.getBlockEntity(world,pos) instanceof StageLampEntity lamp)) continue;
            var state = lamp.getCachedState();
            current.add(new Lamp(pos,state.get(StageLampBlock.LIT),state.get(StageLampBlock.FACING),
                    lamp.cue(),lamp.pitch()));
        }
        restoreLights(console,current,snapshot);
    }

    private static void restoreLights(MusicConsoleBlockEntity console,List<Lamp> lamps,
                                      java.util.Map<BlockPos,Lamp> snapshot) {
        var world=console.getWorld();
        var p=console.getPos();
        for (int i=0;i<lamps.size();i++) {
            var previous=lamps.get(i);
            var wanted=snapshot.get(previous.pos());
            if (wanted==null || !(LoadedWorldAccess.getBlockEntity(world,wanted.pos()) instanceof StageLampEntity fixture)) continue;
            var state=fixture.getCachedState();
            var next=state.with(StageLampBlock.LIT,wanted.lit()).with(StageLampBlock.FACING,wanted.facing())
                    .with(StageLampBlock.LEVEL,(wanted.cue().level()*15+99)/100);
            if (state!=next && !world.setBlockState(wanted.pos(),next,Block.NOTIFY_ALL)) continue;
            fixture.transition(wanted.cue(),p.asLong(),wanted.pitch(),previous.lit(),previous.facing());
            lamps.set(i,wanted);
        }
    }
}
