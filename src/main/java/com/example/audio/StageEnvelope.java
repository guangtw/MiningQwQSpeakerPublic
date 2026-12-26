package com.example.audio;

import java.util.concurrent.ConcurrentHashMap;

/** Read-only tap on the console master, before spatialization. No per-buffer allocations. */
public final class StageEnvelope {
    private static final ConcurrentHashMap<Long, StageEnvelope> ACTIVE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, StageEnvelope> FILM = new ConcurrentHashMap<>();
    // Chromium exposes a single shared output. Route it only to its current venue.
    private static volatile Long webOwner;
    private static volatile Long webKey;

    public static void routeWeb(Long owner, Long sessionKey) {
        webOwner = null;
        webKey = sessionKey;
        webOwner = owner;
    }

    private final Long key;
    private double bass, mean = .04;
    private final Split left = new Split(), right = new Split();
    private final double[] means = {.04,.04,.04};
    private final float[] bands = new float[3];
    private double elapsed, lastOnset = -1, floor = .02, previous;
    private volatile long beats;
    private volatile float attack;

    // Cascaded single poles, maintained per channel to keep anti-phase content visible.
    private static final class Split {
        double low1,low2, top1,top2, mid1,mid2, high1,high2;
        double low,mid,high;
        void add(double x,double a,double b) {
            low1+=a*(x-low1);
            low2+=a*(low1-low2);
            top1+=a*(x-top1);
            double hp=x-top1;
            top2+=a*(hp-top2);
            hp-=top2;
            mid1+=b*(hp-mid1);
            mid2+=b*(mid1-mid2);
            low+=low2*low2;
            mid+=mid2*mid2;
            high1+=b*(x-high1);
            double treble=x-high1;
            high2+=b*(treble-high2);
            high+=(treble-high2)*(treble-high2);
        }
        void clear() { low=mid=high=0; }
    }
    private volatile long updated;
    private volatile float peak;
    private boolean registered;

    private final ConcurrentHashMap<Long, StageEnvelope> destination;
    public StageEnvelope(long key) { this(key, false); }
    public StageEnvelope(long key, boolean film) {
        this.key = key;
        destination = film ? FILM : ACTIVE;
    }

    public synchronized void feed(byte[] stereo, int frames, float rate) {
        if (frames <= 0 || frames > stereo.length/4 || !Float.isFinite(rate) || rate <= 0) return;
        left.clear();
        right.clear();
        double a = 1-Math.exp(-2*Math.PI*155/rate);
        double b = 1-Math.exp(-2*Math.PI*2600/rate);
        if (!registered) {
            destination.put(key, this);
            registered = true;
        }
        double alpha = 1 - Math.exp(-2 * Math.PI * 155 / rate), energy = 0;
        for (int i = 0; i < frames*4; i += 4) {
            int l = (stereo[i+1]<<8) | (stereo[i]&255);
            int r = (stereo[i+3]<<8) | (stereo[i+2]&255);
            left.add(l/32768.0,a,b);
            right.add(r/32768.0,a,b);
            double sample = (l+r)/65536.0;
            bass += alpha * (sample - bass);
            energy += bass*bass + .06*sample*sample;
        }
        double rms = Math.sqrt(energy / frames);
        double seconds = frames / (double)rate;
        mean += (rms - mean) * (1-Math.exp(-seconds/1.2));
        float pulse = (float)Math.clamp((rms-.4*mean) / (.014+1.24*mean), 0, 1);
        peak = Math.max(pulse, peak * (float)Math.exp(-seconds/.15));
        double low = Math.sqrt((left.low+right.low)/frames*.5);
        update(0,low,seconds);
        update(1,Math.sqrt((left.mid+right.mid)/frames*.5),seconds);
        update(2,Math.sqrt((left.high+right.high)/frames*.5),seconds);
        elapsed+=seconds;
        if (low>.026 && low>floor*1.65 && low>previous*1.2 && elapsed-lastOnset>.19) {
            beats++;
            attack=1;
            lastOnset=elapsed;
        } else attack *= (float)Math.exp(-seconds/.14);
        floor+=(low-floor)*(1-Math.exp(-seconds/.38));
        previous=low;
        updated = System.nanoTime();
    }

    private void update(int i,double value,double dt) {
        means[i]+=(value-means[i])*(1-Math.exp(-dt/1.3));
        float target=(float)Math.clamp((value-.24*means[i])/(.036+means[i]),0,1);
        bands[i]=Math.max(target,bands[i]*(float)Math.exp(-dt/.13));
    }

    private static StageEnvelope find(long source) {
        StageEnvelope screening = FILM.get(source);
        if (screening != null) return screening;
        Long owner=webOwner, session=webKey;
        StageEnvelope meter = owner != null && owner == source && session != null ? ACTIVE.get(session) : null;
        if (meter == null) meter=ACTIVE.get(source);
        return meter;
    }

    public static long beats(long source) {
        var meter=find(source);
        return meter==null ? 0 : meter.beats;
    }

    public static float read(long source) { return read(source,0); }

    public static float read(long source,int band) {
        StageEnvelope meter=find(source);
        if (meter == null) return 0;
        double age = (System.nanoTime()-meter.updated)*1e-9;
        float pulse=switch(band) {
            case 1,2,3 -> meter.bands[band-1];
            case 4 -> meter.attack;
            default -> meter.peak;
        };
        return pulse * (float)Math.exp(-Math.max(0,age-.06)/.16);
    }

    public synchronized void close() {
        destination.remove(key, this);
        registered = true;
    }
}
