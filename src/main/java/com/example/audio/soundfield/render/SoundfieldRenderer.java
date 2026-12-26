package com.example.audio.soundfield.render;

import com.example.audio.soundfield.ListenerState;
import com.example.audio.soundfield.SoundfieldConfig;
import com.example.audio.soundfield.dsp.LinkedPeakLimiter;
import com.example.audio.soundfield.dsp.LookaheadLimiter;
import com.example.audio.soundfield.dsp.SoftClipLimiter;
import com.example.audio.soundfield.propagation.RoomEstimate;
import net.minecraft.util.math.BlockPos;

import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** One listener and output device. Each concert retains its programme-dependent filters and history. */
public final class SoundfieldRenderer {
    public static final class PcmBus {
        public final byte[] pcm;
        public final Set<BlockPos> voices;
        public final long id;
        public final BlockPos owner;

        public PcmBus(byte[] pcm, Set<BlockPos> voices) {
            this(pcm, voices, 0L, null);
        }
        public PcmBus(byte[] pcm, Set<BlockPos> voices, long id) {
            this(pcm, voices, id, null);
        }
        public PcmBus(byte[] pcm, Set<BlockPos> voices, long id, BlockPos owner) {
            this.pcm = pcm;
            this.voices = voices;
            this.id = id;
            this.owner = owner;
        }

        private Object key() {
            if (id != 0)
                return id;
            if (owner != null)
                return owner;
            if (voices != null && !voices.isEmpty())
                return voices.stream().min(Comparator.comparingLong(BlockPos::asLong)).orElseThrow();
            return 0L;
        }
    }

    private final ParameterBank bank;
    private final SoundfieldConfig config;
    private final Map<Object, ConcertFieldRenderer> fields = new LinkedHashMap<>();
    private LookaheadLimiter linkedAhead;
    private final LinkedPeakLimiter outputLimiter = new LinkedPeakLimiter();
    private final SoftClipLimiter clip = new SoftClipLimiter(0.96f, 0.998f);
    private final float[] left = new float[2048], right = new float[2048], wet = new float[2048],
                          stereo = new float[2];
    private float rate;
    private int channels, frames;
    private volatile ConcertFieldRenderer debugField;
    private volatile RoomEstimate room = RoomEstimate.outdoorish();
    private volatile float directRms, excitationRms, lateRms, slapRms;

    public SoundfieldRenderer(SoundfieldConfig config, ParameterBank bank) {
        this.config = config == null ? SoundfieldConfig.defaults() : config;
        this.bank = bank == null ? new ParameterBank() : bank;
    }

    public synchronized void open(float sampleRate, int sourceChannels) {
        open(sampleRate, sourceChannels, false, false);
    }
    public synchronized void open(
            float sampleRate, int sourceChannels, boolean javaSoundOutput, boolean softwareReverb) {
        close();
        rate = sampleRate > 0 ? sampleRate : 44100;
        channels = Math.max(1, sourceChannels);
        if (config.naturalTuning) {
            // One millisecond shared by mains, bass and reflections, never two serial delays on LFE.
            linkedAhead = new LookaheadLimiter(Math.round(rate * 0.001f));
            linkedAhead.configure(rate, 0.90f, 0.955f, 0.20f, 75f);
        }
        outputLimiter.configure(rate, 0.96f, 0.998f, 0.2f, 45f);
    }

    public synchronized void close() {
        fields.clear();
        debugField = null;
        rate = 0;
        clearWetReverbState();
    }

    public synchronized void clearWetReverbState() {
        for (var field : fields.values()) field.clearWetReverbState();
        outputLimiter.reset();
        if (linkedAhead != null) linkedAhead.reset();
        Arrays.fill(left, 0);
        Arrays.fill(right, 0);
        Arrays.fill(wet, 0);
        directRms = excitationRms = lateRms = slapRms = 0;
        frames = 0;
    }

    public void process(byte[] pcm, int frames) {
        process(pcm, frames, null);
    }
    public void process(byte[] pcm, int frames, ListenerState listener) {
        if (pcm != null)
            processBuses(List.of(new PcmBus(pcm, null)), frames, listener);
    }

    private static int route(ParameterBank.RadiatorParams p, List<PcmBus> buses) {
        int fallback = -1;
        for (int i = 0; i < buses.size(); i++) {
            var bus = buses.get(i);
            if (bus == null || bus.pcm == null
                    || (p.owner != null && bus.owner != null && !p.owner.equals(bus.owner)))
                continue;
            if (bus.voices != null && bus.voices.contains(p.pos))
                return i;
            if (bus.voices == null && fallback < 0)
                fallback = i;
        }
        return fallback;
    }

    public synchronized void processBuses(List<PcmBus> buses, int requested, ListenerState listener) {
        if (rate <= 0 || buses == null || requested <= 0)
            return;
        frames = Math.min(requested, left.length);
        Arrays.fill(left, 0, frames, 0);
        Arrays.fill(right, 0, frames, 0);
        Arrays.fill(wet, 0, frames, 0);
        var snapshot = bank.read();
        room = snapshot.room;
        for (var field : fields.values()) {
            field.routed.clear();
            field.pcm = null;
        }
        ConcertFieldRenderer[] destinations = new ConcertFieldRenderer[buses.size()];
        for (var p : snapshot.radiators) {
            if (p == null || p.pos == null || !p.active)
                continue;
            int i = route(p, buses);
            if (i < 0)
                continue;
            var bus = buses.get(i);
            if (destinations[i] == null)
                destinations[i] = fieldFor(bus);
            destinations[i].routed.add(p);
        }
        // A full-mix input also advances room smoothing before the first cabinet appears.
        if (buses.size() == 1 && buses.getFirst() != null && buses.getFirst().voices == null
                && destinations[0] == null)
            fieldFor(buses.getFirst());

        float direct = 0, excitation = 0, late = 0, slap = 0, strongest = -1;
        ConcertFieldRenderer dominant = null;
        var entries = fields.values().iterator();
        while (entries.hasNext()) {
            var field = entries.next();
            // Keep a departing concert's last sampled decay while its stored energy drains.
            if (!field.routed.isEmpty())
                field.decayRoom = field.routed.getFirst().coupledRoom;
            RoomEstimate response = field.decayRoom == null ? room : field.decayRoom;
            if (field.pcm != null) {
                field.tailFrames = (int) (rate * (0.65f + Math.clamp(response.rt60, 1.6f, 6.8f)));
            } else if (field.tailFrames <= 0) {
                entries.remove();
                continue;
            } else {
                field.tailFrames -= frames;
            }
            field.render(response, frames, listener);
            for (int i = 0; i < frames; i++) {
                left[i] += field.dryL()[i];
                right[i] += field.dryR()[i];
                wet[i] += field.wetSend()[i];
            }
            float d = field.debugDirectRms(), e = field.debugRoomExcitationRms();
            float l = field.debugLateRoomRms(), s = field.debugSlapRms();
            direct += d * d;
            excitation += e * e;
            late += l * l;
            slap += s * s;
            if (d + l > strongest) {
                dominant = field;
                strongest = d + l;
            }
        }
        debugField = dominant;
        directRms = (float) Math.sqrt(direct);
        excitationRms = (float) Math.sqrt(excitation);
        lateRms = (float) Math.sqrt(late);
        slapRms = (float) Math.sqrt(slap);
        float master = Math.clamp(config.masterGain, 0.2f, 2f);
        for (int i = 0; i < frames; i++) {
            if (config.naturalTuning) linkedAhead.processStereo(left[i] * master, right[i] * master, stereo);
            else outputLimiter.process(left[i] * master, right[i] * master, stereo);
            left[i] = clip.process(stereo[0]);
            right[i] = clip.process(stereo[1]);
            wet[i] = clip.process(wet[i] * master);
        }
    }

    private ConcertFieldRenderer fieldFor(PcmBus bus) {
        var field = fields.computeIfAbsent(bus.key(), k -> new ConcertFieldRenderer(config, rate, channels));
        field.pcm = bus.pcm;
        return field;
    }

    public int lastProcessFrames() {
        return frames;
    }
    public float[] dryL() {
        return left;
    }
    public float[] dryR() {
        return right;
    }
    public float[] wetSend() {
        return wet;
    }
    public RoomEstimate debugRoom() {
        return room;
    }
    public float debugWet() {
        var f = debugField;
        return f == null ? 0f : f.debugWet();
    }
    public float debugDiscreteReflectionDepth() {
        var f = debugField;
        return f == null ? 0f : f.debugDiscreteReflectionDepth();
    }
    public float debugRoomPresenceGain() {
        var f = debugField;
        return f == null ? 1f : f.debugRoomPresenceGain();
    }
    public boolean debugOutdoorDry() {
        var f = debugField;
        return f != null && f.debugOutdoorDry();
    }
    public float debugDirectRms() {
        return directRms;
    }
    public float debugRoomExcitationRms() {
        return excitationRms;
    }
    public float debugLateRoomRms() {
        return lateRms;
    }
    public float debugSlapRms() {
        return slapRms;
    }
}
