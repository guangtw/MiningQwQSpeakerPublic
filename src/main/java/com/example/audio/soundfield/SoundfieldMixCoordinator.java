package com.example.audio.soundfield;

import com.example.audio.soundfield.render.SoundfieldRenderer;
import net.minecraft.util.math.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded, independently clocked stereo PCM queues feeding one output-rate renderer. */
public final class SoundfieldMixCoordinator {
    private static final int FILTER_TAPS = 32;
    private static final int FILTER_PHASES = 256;
    private static final float FADE_SECONDS = 0.005f;

    public static final class Handle {
        private final long id;
        private final BlockPos owner;
        private final float sourceRate;
        private volatile MicDucking ducking = MicDucking.SPEECH;

        public void setDucking(MicDucking mode) { ducking = java.util.Objects.requireNonNull(mode); }

        private Handle(long id, BlockPos owner, float sourceRate) {
            this.id = id;
            this.owner = owner;
            this.sourceRate = sourceRate;
        }

        public long id() { return id; }
        public BlockPos owner() { return owner; }
        public float sourceRate() { return sourceRate; }
    }

    private static final class Bus {
        final Handle handle;
        final float[] left;
        final float[] right;
        float[][] filter;
        double step;
        long first;
        long next;
        double cursor;
        boolean paused, microphone, screening;
        float screenBlend;
        boolean projected;
        float duckGain=1, floor=MicDucking.SPEECH.floor;
        int hold;
        Set<BlockPos> voices = Set.of();
        int fadeInRemaining;
        int fadeOutRemaining;
        float lastL;
        float lastR;
        float recoveryL;
        float recoveryR;

        Bus(Handle handle, float outputRate, int capacity) {
            this.handle = handle;
            configure(outputRate);
            int sourceCapacity = Math.max(16, (int) Math.ceil(capacity * step));
            this.left = new float[sourceCapacity];
            this.right = new float[sourceCapacity];
        }

        void configure(float outputRate) {
            this.step = handle.sourceRate / outputRate;
            this.filter = Math.abs(step - 1.0) < 1e-6 ? null : filterTable(handle.sourceRate, outputRate);
            this.fadeInRemaining = Math.max(1, Math.round(outputRate * FADE_SECONDS));
        }
    }

    private volatile float outputRate;
    private int capacity;
    private int fadeFrames;
    private boolean rendered;
    private final Map<Long, Bus> buses = new LinkedHashMap<>();
    private final Map<BlockPos, Long> owners = new HashMap<>();
    private long nextId;

    public SoundfieldMixCoordinator(float outputRate, int capacityFrames) {
        if (!Float.isFinite(outputRate) || outputRate <= 0 || capacityFrames < 16) {
            throw new IllegalArgumentException("Invalid mix format or queue capacity");
        }
        this.outputRate = outputRate;
        this.capacity = capacityFrames;
        this.fadeFrames = Math.max(1, Math.round(outputRate * FADE_SECONDS));
    }

    interface RateProbe { float choose(float preferred); }

    /** Output worker only. JavaSound may block in a native provider. Never hold
     * the input lock during the probe. Queues store source frames, so fallback
     * before the first render changes the resampler, not submitted samples. */
    boolean prepareOutput(RateProbe probe) {
        return configureDevice(probe, false);
    }

    /** Called by the same worker after the previous device has detached. */
    boolean restoreOutput(RateProbe probe) {
        return configureDevice(probe, true);
    }

    private boolean configureDevice(RateProbe probe, boolean restoring) {
        float rate = probe.choose(outputRate);
        synchronized (this) {
            if (buses.isEmpty()) return false;
            if (rate == outputRate && !restoring) return true;
            if (!Float.isFinite(rate) || rate <= 0) throw new IllegalArgumentException("Invalid device rate");
            if (rendered && !restoring) throw new IllegalStateException("Cannot retime a running mix");
            capacity = Math.max(16, Math.round(capacity * (rate / outputRate)));
            fadeFrames = Math.max(1, Math.round(rate * FADE_SECONDS));
            for (Bus bus : buses.values()) {
                if (rate != outputRate) bus.configure(rate);
                if (restoring) {
                    // Source cursors stay in their own sample rates. Do not
                    // interpolate a new device from an old speaker's tail.
                    bus.hold = Math.round(bus.hold * (rate / outputRate));
                    bus.lastL = bus.lastR = bus.recoveryL = bus.recoveryR = 0f;
                    bus.fadeOutRemaining = 0;
                    bus.fadeInRemaining = fadeFrames;
                }
            }
            outputRate = rate;
            return true;
        }
    }

    public synchronized Handle open(BlockPos owner, float sourceRate) {
        if (owner == null || !Float.isFinite(sourceRate) || sourceRate <= 0) {
            throw new IllegalArgumentException("Invalid session owner or sample rate");
        }
        Long old = owners.remove(owner);
        if (old != null) buses.remove(old);
        Handle handle = new Handle(++nextId, owner.toImmutable(), sourceRate);
        buses.put(handle.id, new Bus(handle, outputRate, capacity));
        owners.put(handle.owner, handle.id);
        return handle;
    }

    public synchronized Handle openMicrophone(BlockPos owner) {
        Handle handle=new Handle(++nextId,owner.toImmutable(),48000);
        var bus=new Bus(handle,outputRate,capacity);
        bus.microphone=true;
        buses.put(handle.id,bus);
        return handle;
    }

    /** A live film can take the program feed without invalidating the music decoder's handle. */
    public synchronized Handle openScreening(BlockPos owner) {
        var handle = new Handle(++nextId, owner.toImmutable(), 48000);
        var bus = new Bus(handle, outputRate, capacity);
        bus.screening = true;
        buses.values().removeIf(old -> old.screening && old.handle.owner.equals(owner));
        buses.put(handle.id, bus);
        return handle;
    }

    synchronized int pendingMs(Handle handle) {
        Bus bus = valid(handle);
        return bus == null ? -1 : Math.max(0, (int)Math.round((bus.next - bus.cursor) * 1000 / handle.sourceRate));
    }

    public synchronized int activeCount() { return buses.size(); }
    public float outputRate() { return outputRate; }

    synchronized Set<BlockPos> playingOwners() {
        var playing = new java.util.HashSet<BlockPos>();
        for (var bus : buses.values())
            if (!bus.paused)
                playing.add(bus.handle.owner);
        return playing;
    }

    public synchronized void submit(Handle handle, byte[] pcm, int frames, Set<BlockPos> voices) {
        Bus bus = valid(handle);
        if (bus == null || bus.paused || pcm == null || voices == null || voices.isEmpty()) return;
        bus.voices = Set.copyOf(voices);
        int count = Math.min(Math.max(0, frames), pcm.length / 4);
        int sourceCapacity = bus.left.length;
        for (int i = 0; i < count; i++) {
            int off = i * 4;
            int slot = (int) (bus.next % sourceCapacity);
            bus.left[slot] = (short) ((pcm[off] & 255) | (pcm[off + 1] << 8)) / 32768f;
            bus.right[slot] = (short) ((pcm[off + 2] & 255) | (pcm[off + 3] << 8)) / 32768f;
            bus.next++;
        }
        if (bus.next - bus.first > sourceCapacity) {
            bus.first = bus.next - sourceCapacity;
            if (bus.cursor < bus.first) {
                bus.cursor = bus.first;
                bus.fadeInRemaining = fadeFrames;
                bus.recoveryL = bus.lastL;
                bus.recoveryR = bus.lastR;
            }
        }
    }

    public synchronized void pause(Handle handle) {
        Bus bus = valid(handle);
        if (bus == null) return;
        bus.paused = true;
        bus.first = bus.next;
        bus.cursor = bus.next;
        bus.voices = Set.of();
        bus.lastL = bus.lastR = 0f;
        bus.recoveryL = bus.recoveryR = 0f;
        bus.fadeOutRemaining = 0;
    }

    public synchronized void resume(Handle handle) {
        Bus bus = valid(handle);
        if (bus == null) return;
        bus.paused = false;
        bus.fadeInRemaining = fadeFrames;
    }

    public synchronized void close(Handle handle) {
        Bus bus = valid(handle);
        if (bus == null) return;
        buses.remove(handle.id);
        owners.remove(handle.owner, handle.id);
    }

    public synchronized void clear() {
        buses.clear();
        owners.clear();
    }

    public synchronized boolean hasBufferedAudio(int frames) {
        for (Bus bus : buses.values()) {
            if (!bus.paused && !bus.voices.isEmpty() && bus.next - bus.cursor >= frames * bus.step + FILTER_TAPS) {
                return true;
            }
        }
        return false;
    }

    public synchronized List<SoundfieldRenderer.PcmBus> render(int frames) {
        if (frames <= 0) return List.of();
        rendered = true;
        List<SoundfieldRenderer.PcmBus> result = new ArrayList<>(buses.size());
        for (Bus bus : buses.values()) {
            if (bus.paused || bus.voices.isEmpty()) continue;
            bus.projected = false;
            byte[] pcm = new byte[frames * 4];
            for (int i = 0; i < frames; i++) {
                float l;
                float r;
                if (available(bus)) {
                    if (bus.filter == null) {
                        int slot = (int) ((long) bus.cursor % bus.left.length);
                        l = bus.left[slot];
                        r = bus.right[slot];
                    } else {
                        long center = (long) Math.floor(bus.cursor);
                        int phase = Math.min(FILTER_PHASES - 1,
                                (int) ((bus.cursor - center) * FILTER_PHASES));
                        float[] weights = bus.filter[phase];
                        l = r = 0f;
                        for (int tap = 0; tap < FILTER_TAPS; tap++) {
                            long source = (long) center + tap - FILTER_TAPS / 2 + 1;
                            if (source < bus.first || source >= bus.next) continue;
                            int slot = (int) (source % bus.left.length);
                            l += bus.left[slot] * weights[tap];
                            r += bus.right[slot] * weights[tap];
                        }
                    }
                    bus.cursor += bus.step;
                    bus.first = Math.max(bus.first, (long) bus.cursor - FILTER_TAPS);
                    if (bus.fadeOutRemaining > 0) {
                        float tail = bus.fadeOutRemaining / (float) fadeFrames;
                        bus.recoveryL = bus.lastL * tail;
                        bus.recoveryR = bus.lastR * tail;
                        bus.fadeOutRemaining = 0;
                        bus.fadeInRemaining = fadeFrames;
                    }
                    if (bus.fadeInRemaining > 0) {
                        float gain = 1f - bus.fadeInRemaining / (float) fadeFrames;
                        l = bus.recoveryL * (1f - gain) + l * gain;
                        r = bus.recoveryR * (1f - gain) + r * gain;
                        bus.fadeInRemaining--;
                    }
                    bus.lastL = l;
                    bus.lastR = r;
                } else {
                    if (bus.fadeOutRemaining == 0) bus.fadeOutRemaining = fadeFrames;
                    float gain = --bus.fadeOutRemaining / (float) fadeFrames;
                    l = bus.lastL * gain;
                    r = bus.lastR * gain;
                    if (bus.fadeOutRemaining == 0) {
                        bus.lastL = bus.lastR = 0f;
                    }
                }
                put16(pcm, i * 4, l);
                put16(pcm, i * 4 + 2, r);
            }
            result.add(new SoundfieldRenderer.PcmBus(pcm, bus.voices, bus.handle.id, bus.handle.owner));
        }
        // Both transports keep their own playback cursor. Only the projected soundtrack
        // takes the program output at this desk, before voice ducking and ray tracing.
        for (int i = result.size() - 1; i >= 0; --i) {
            var film = result.get(i);
            if (!buses.get(film.id).screening) continue;
            var musicId = owners.get(film.owner);
            if (musicId == null) continue;
            for (var program : result) {
                if (program.id != musicId) continue;
                buses.get(musicId).projected = true;
                crossfade(buses.get(musicId), program.pcm, film.pcm, frames);
                result.remove(i);
                break;
            }
        }
        // Each cabinet has one physical feed. Add the independent voice queues
        // before routing, so the same traced paths serve music and speech.
        Map<BlockPos,List<SoundfieldRenderer.PcmBus>> live=null;
        for (var input:result) {
            if(!buses.get(input.id).microphone) continue;
            if(live==null) live=new LinkedHashMap<>();
            live.computeIfAbsent(input.owner,key->new ArrayList<>()).add(input);
        }
        for(int i=result.size()-1;i>=0;i--) {
            var feed=result.get(i);
            var state=buses.get(feed.id);
            if(state.microphone) { result.remove(i); continue; }
            if (!state.projected && state.screenBlend > 0) crossfade(state, feed.pcm, null, frames);
            var voices=live==null ? null : live.remove(feed.owner);
            if(voices!=null || state.hold!=0 || state.duckGain!=1)
                result.set(i,combine(feed,state,voices==null ? List.of() : voices,frames));
        }
        if(live!=null) for(var voices:live.values())
            result.add(combine(voices.getFirst(),null,voices,frames));
        return result;
    }

    private void crossfade(Bus program, byte[] pcm, byte[] film, int frames) {
        float step = 1f / (.028f * outputRate);
        for (int i = 0; i < frames; i++) {
            program.screenBlend = film == null ? Math.max(0, program.screenBlend - step)
                    : Math.min(1, program.screenBlend + step);
            float a = program.screenBlend;
            if (a == 0) break;
            for (int j = 4 * i; j < 4 * i + 4; j += 2) {
                float mix = (1 - a) * sample(pcm, j) + (film == null ? 0f : a * sample(film, j));
                put16(pcm, j, mix);
            }
        }
    }

    private SoundfieldRenderer.PcmBus combine(SoundfieldRenderer.PcmBus feed, Bus master,
                                               List<SoundfieldRenderer.PcmBus> inputs,int frames) {
        var positions=new java.util.HashSet<>(feed.voices);
        float floor = 1f;
        for(var voice:inputs) {
            positions.addAll(voice.voices);
            floor = Math.min(floor, buses.get(voice.id).handle.ducking.floor);
        }
        if (master!=null && !inputs.isEmpty()) {
            master.floor = floor;
            if (floor==1f) master.hold=0;
        }
        byte[] pcm=master==null ? new byte[frames*4] : feed.pcm;
        float attack=(float)(1-Math.exp(-1/(outputRate*.014)));
        float recovery=(float)(1-Math.exp(-1/(outputRate*.32)));
        for(int i=0;i<frames;i++) {
            float mono=0, peak=0;
            for(int n=0;n<inputs.size();n++) {
                float v=sample(inputs.get(n).pcm,4*i);
                mono+=v;
                peak=Math.max(peak,Math.abs(v));
            }
            float gain=1;
            if(master!=null) {
                if(peak>.024f && master.floor<1f) master.hold=(int)(outputRate*.16f);
                if(master.hold>0) {
                    master.hold--;
                    master.duckGain+=(master.floor-master.duckGain)*(master.floor<master.duckGain ? attack : recovery);
                } else {
                    master.duckGain+=(1-master.duckGain)*recovery;
                    if(master.duckGain>.999f) master.duckGain=1;
                }
                gain=master.duckGain;
            }
            if(mono==0 && gain==1) continue;
            for(int j=i*4;j<i*4+4;j+=2) {
                float x=sample(pcm,j)*gain+mono;
                if(Math.abs(x)>.85f) x=Math.copySign(.85f+.15f*(float)Math.tanh((Math.abs(x)-.85f)/.15f),x);
                put16(pcm,j,x);
            }
        }
        return new SoundfieldRenderer.PcmBus(pcm,Set.copyOf(positions),feed.id,feed.owner);
    }

    private static float sample(byte[] pcm,int at) {
        return ((pcm[at+1]<<8)|(pcm[at]&255))/32768f;
    }

    private boolean available(Bus bus) {
        long center = (long) bus.cursor;
        return center >= bus.first && center + (bus.filter == null ? 0 : FILTER_TAPS / 2) < bus.next;
    }

    private Bus valid(Handle handle) {
        if (handle == null) return null;
        Bus bus = buses.get(handle.id);
        return bus != null && bus.handle == handle ? bus : null;
    }

    private static void put16(byte[] target, int offset, float sample) {
        short value = (short) Math.round(Math.max(-1f, Math.min(1f, sample)) * 32767f);
        target[offset] = (byte) value;
        target[offset + 1] = (byte) (value >>> 8);
    }

    private static float[][] filterTable(float inputRate, float outputRate) {
        float[][] table = new float[FILTER_PHASES][FILTER_TAPS];
        double cutoff = 0.45 * Math.min(1.0, outputRate / inputRate);
        double denominator = bessel0(8.0);
        for (int phase = 0; phase < FILTER_PHASES; phase++) {
            double fraction = phase / (double) FILTER_PHASES;
            double sum = 0;
            for (int tap = 0; tap < FILTER_TAPS; tap++) {
                double x = tap - FILTER_TAPS / 2.0 + 1.0 - fraction;
                double u = 2.0 * tap / (FILTER_TAPS - 1.0) - 1.0;
                double window = bessel0(8.0 * Math.sqrt(1.0 - u * u)) / denominator;
                double argument = 2.0 * Math.PI * cutoff * x;
                double sinc = Math.abs(argument) < 1e-12 ? 1.0 : Math.sin(argument) / argument;
                double coefficient = 2.0 * cutoff * sinc * window;
                table[phase][tap] = (float) coefficient;
                sum += coefficient;
            }
            for (int tap = 0; tap < FILTER_TAPS; tap++) table[phase][tap] /= (float) sum;
        }
        return table;
    }

    private static double bessel0(double x) {
        double term = 1.0;
        double sum = 1.0;
        for (int k = 1; k < 24; k++) {
            term *= x * x / (4.0 * k * k);
            sum += term;
            if (term < 1e-12) break;
        }
        return sum;
    }
}
