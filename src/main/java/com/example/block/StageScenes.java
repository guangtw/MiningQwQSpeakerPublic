package com.example.block;

import com.example.network.StageRigPacket.Lamp;
import com.example.screen.ScreenDisplayMode;
import com.example.util.SafeUrlPolicy;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.io.*;
import java.util.*;

/** Four console-local looks. Keep snapshots out of the normal block update packet. */
public final class StageScenes {
    private final String[] slots = {"","","",""};
    public record Look(ScreenDisplayMode display, boolean lyrics, String page, String audio, int volume,
                       Map<BlockPos,Lamp> fixtures) {}

    public int mask() {
        int result=0;
        for(int i=0;i<4;i++) if (!slots[i].isEmpty()) result|=1<<i;
        return result;
    }

    public void write(java.util.function.BiConsumer<String,String> put) {
        for(int i=0;i<4;i++) if(!slots[i].isEmpty()) put.accept("ShowLook"+i, slots[i]);
    }

    public void load(java.util.function.Function<String,String> get) {
        for(int i=0;i<4;i++) {
            String value=get.apply("ShowLook"+i);
            slots[i]=value!=null && value.length()<=60000 ? value : "";
            if (slots[i].isEmpty()) continue;
            // A v1 snapshot is a Base64 envelope, not a safe storage boundary.
            // Preserve good envelopes byte-for-byte and repair only unsafe links.
            Look look=recall(i);
            if (look==null) {
                clear(i);
                continue;
            }
            String page=SafeUrlPolicy.screen(look.page(),4096,true);
            String audio=SafeUrlPolicy.screen(look.audio(),4096,false);
            if ((!page.equals(look.page()) || !audio.equals(look.audio()))
                    && !store(i,look.display(),look.lyrics(),page,audio,look.volume(),List.copyOf(look.fixtures().values()))) {
                clear(i);
            }
        }
    }

    public void clear(int slot) { slots[slot]=""; }

    public boolean store(int slot,ScreenDisplayMode mode,boolean lyrics,String page,String audio,int volume,List<Lamp> lamps) {
        if (slot<0 || slot>=slots.length || lamps.size()>512 || page.length()>4096 || audio.length()>4096
                || volume<0 || volume>100) return false;
        var bytes=new ByteArrayOutputStream();
        try (var data=new DataOutputStream(bytes)) {
            data.writeByte(1);
            data.writeUTF(mode.name());
            data.writeBoolean(lyrics);
            data.writeUTF(SafeUrlPolicy.screen(page,4096,true));
            data.writeUTF(SafeUrlPolicy.screen(audio,4096,false));
            data.writeByte(volume);
            data.writeShort(lamps.size());
            for(var lamp:lamps) {
                data.writeLong(lamp.pos().asLong());
                data.writeBoolean(lamp.lit());
                data.writeByte(lamp.facing().ordinal());
                data.writeByte(lamp.pitch());
                data.writeLong(lamp.cue().pack());
                data.writeShort(lamp.cue().sequence());
                data.writeLong(lamp.cue().show());
            }
            slots[slot]=Base64.getEncoder().encodeToString(bytes.toByteArray());
            return true;
        } catch (IOException invalid) { return false; }
    }

    public Look recall(int slot) {
        if(slot<0 || slot>=4 || slots[slot].isEmpty()) return null;
        try (var in=new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(slots[slot])))) {
            if (in.readUnsignedByte()!=1) return null;
            var mode=ScreenDisplayMode.valueOf(in.readUTF());
            boolean lyrics=in.readBoolean();
            String page=in.readUTF(), audio=in.readUTF();
            int volume=in.readUnsignedByte(), count=in.readUnsignedShort();
            if (volume>100 || count>512 || page.length()>4096 || audio.length()>4096) return null;
            var map=new LinkedHashMap<BlockPos,Lamp>();
            var directions=Direction.values();
            for(int i=0;i<count;i++) {
                BlockPos pos=BlockPos.fromLong(in.readLong());
                boolean lit=in.readBoolean();
                int facing=in.readUnsignedByte(), tilt=in.readUnsignedByte();
                if (facing>=directions.length || directions[facing].getOffsetY()!=0) return null;
                var program=LightCue.unpack(in.readLong(),in.readUnsignedShort()).withShow(in.readLong());
                map.put(pos,new Lamp(pos,lit,directions[facing],program,LightCue.tilt(tilt)));
            }
            if (map.size()!=count || in.available()!=0) return null;
            return new Look(mode,lyrics,page,audio,volume,Collections.unmodifiableMap(map));
        } catch (IllegalArgumentException | IOException invalid) { return null; }
    }
}
