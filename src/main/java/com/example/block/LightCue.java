package com.example.block;

/** One persistent fixture program. Only the edited parameter changes across a mixed selection. */
public record LightCue(int rgb, int level, int group, int motion, int seconds, boolean follows,
                       int rank, int permutation, int ordering, int sequence, long show) {
    public LightCue(int rgb,int level,int group,int motion,int seconds,boolean follows,
                    int rank,int permutation,int ordering,int sequence) {
        this(rgb,level,group,motion,seconds,follows,rank,permutation,ordering,sequence,0);
    }
    // The original 64-bit program and base-five sequence stay readable by existing worlds.
    public int band() { return (int)show & 7; }
    public int palette() { return (int)(show >>> 3)&3; }
    public int bpm() { return (int)(show >>> 5)&255; }
    public int count() { return 1+((int)(show >>> 13)&511); }
    public boolean chasing() { return follows && band()==4; }
    public int beatIndex() { return (int)(show >>> 22)&511; }
    public boolean dark() { return (show & (1L<<31)) != 0; }
    public boolean restoreLit() { return (show & Long.MIN_VALUE) != 0; }
    public int aim() { return (int)(show >>> 32)&0x3ffffff; }
    public static int focus(int x,int y,int z,boolean track) {
        return (track ? 2 : 1)<<24 | (x&255)<<16 | (y&255)<<8 | z&255;
    }
    public static int dx(int aim) { return (byte)(aim>>16); }
    public static int dy(int aim) { return (byte)(aim>>8); }
    public static int dz(int aim) { return (byte)aim; }
    public static final int PERFORMER = 3<<24;
    public static final int VOCAL = 5;
    public static boolean tracking(int aim) { return (aim>>>24)==2; }
    public LightCue withShow(long bits) {
        return new LightCue(rgb, level, group, motion, seconds, follows, rank, permutation, ordering, sequence,bits);
    }

    public LightCue blackout(boolean active,boolean lit) {
        if (active==dark()) return this;
        return withShow(active ? show | (1L<<31) | (lit ? Long.MIN_VALUE : 0) : show & ~((1L<<31)|Long.MIN_VALUE));
    }

    public LightCue beatPosition(int index,int n) {
        return withShow(show & ~(0x3ffffL<<13) | (chasing() ? (long)(n-1)<<13 | (long)index<<22 : 0));
    }

    public double cycle() { return bpm()==0 ? seconds : 240.0/bpm(); }

    public static final LightCue DEFAULT = new LightCue(0xffefd1, 100, 0, 0, 6, false, 0, 228, 0, 0);
    public enum Edit { ON, OFF, ROTATE, COLOR, LEVEL, GROUP, MOTION, PERIOD, MUSIC, ORDER, GROUP_ORDER, STEP, PRESET, TILT, LOOP, WHITE, BAND, PALETTE, AIM, TEMPO, DARK, STORE, RECALL, DELETE }

    public LightCue {
        if ((show & 7)>VOCAL) show &= ~7L;
        if ((show & 24)==24) show &= ~24L;
        int target=(int)(show>>>32)&0x7fffffff;
        if (target!=PERFORMER && ((target>>>24)>2 || (target>>>24)==0 || Math.abs(dx(target))>48 || Math.abs(dy(target))>48 || Math.abs(dz(target))>48))
            show &= 0x80000000ffffffffL;
        sequence = Math.clamp(sequence, 0, 625);
        rank = Math.clamp(rank, 0, 511);
        permutation &= 255;
        ordering = Math.clamp(ordering, 0, 4);
        rgb &= 0xffffff;
        level = Math.clamp(level, 0, 100);
        group = Math.clamp(group, 0, 4);
        motion = Math.clamp(motion, 0, 4);
        seconds = Math.clamp(seconds, 2, 32);
    }

    // Base five, one digit per step. Zero denotes a single looping motion.
    public int step(int slot) {
        if (sequence==0) return motion;
        return (sequence-1) / weight(slot) % 5;
    }

    private static int weight(int slot) {
        return switch(slot) { case 1 -> 5; case 2 -> 25; case 3 -> 125; default -> 1; };
    }

    public LightCue edit(Edit edit, int n) {
        int steps = edit==Edit.MOTION ? 0 : sequence;
        if (edit==Edit.STEP && n>=0 && n<20) {
            int slot=n/5;
            if (steps==0) steps=1+motion*156;
            steps+=(n%5-step(slot))*weight(slot);
        }
        long extra=switch(edit) {
            case BAND -> show & ~7L | Math.clamp(n,0,VOCAL);
            case PALETTE -> show & ~24L | (long)Math.clamp(n,0,2)<<3;
            case COLOR -> show & ~24L;
            case PERIOD -> show & ~(255L<<5);
            case TEMPO -> show & ~(255L<<5) | (long)(n==0 ? 0 : Math.clamp(n,40,240))<<5;
            case AIM -> show & 0x80000000ffffffffL | (long)(n&0x7fffffff)<<32;
            case ROTATE,TILT -> show & 0x80000000ffffffffL;
            case ON,OFF -> show & ~((1L<<31)|Long.MIN_VALUE);
            default -> show;
        };
        return new LightCue(edit == Edit.COLOR ? n : rgb, edit == Edit.LEVEL ? n : level,
                edit == Edit.GROUP ? n : group, edit == Edit.MOTION ? n : motion,
                edit == Edit.PERIOD ? n : seconds, edit == Edit.MUSIC ? n != 0 : edit == Edit.BAND || follows, rank, permutation, ordering, steps, extra);
    }

    public LightCue loop(int saved) {
        int steps=sequence!=0 ? sequence : saved>0 && saved<=625 ? saved : 1+motion*156;
        return unpack(pack(),steps).withShow(show);
    }

    public static int tilt(int degrees) {
        return switch (degrees) { case 15, 40, 60 -> degrees; default -> 23; };
    }

    public LightCue preset(int value, int side) {
        int id=value >>> 24;
        boolean left=side==1;
        int color=switch(id) {
            case 1 -> left ? 0x55cbff : 0x758aff;
            case 2 -> left ? 0xff6554 : 0xffc658;
            case 3 -> left ? 0x40f3fc : 0xd361ff;
            case 4 -> left ? value&0xffffff : ((value&0xffffff)>>>8 | (value&255)<<16);
            default -> left ? 0xffdaa1 : 0xffb676;
        };
        int movement=switch(id) { case 1,4 -> 1; case 2 -> 4; case 3 -> 3; default -> 0; };
        return new LightCue(color,id==0 ? 70 : 100,side,movement,id==2 ? 2 : id==3 ? 4 : 6,
                false,0,228,4,0,id==4 ? side<<3 : 0);
    }

    public LightCue ordered(int number, int groupSequence, int method) {
        return new LightCue(rgb, level, group, motion, seconds, follows, number, groupSequence, method, sequence,show);
    }

    public long pack() {
        return rgb | (long)level << 24 | (long)group << 31 | (long)motion << 34
                | (long)seconds << 37 | (follows ? 1L << 43 : 0)
                | (long)rank << 44 | (long)permutation << 53 | (long)ordering << 61;
    }

    public static LightCue unpack(long bits, int sequence) {
        return new LightCue((int)bits, (int)(bits>>24)&127, (int)(bits>>31)&7,
                (int)(bits>>34)&7, (int)(bits>>37)&63, (bits & (1L<<43)) != 0,
                (int)(bits>>44)&511, (int)(bits>>53)&255, (int)(bits>>>61)&7,sequence);
    }

    public record Frame(int rgb, float gain, float pan) {}

    public Frame frame(double time, float music) {
        if (sequence==0) return sample(time,music,motion);
        double t=time/cycle();
        int slot=(int)Math.floor(t)%4;
        Frame main=sample(time,music,step(slot));
        double u=(t-Math.floor(t))/.14;
        if (u>=1) return main;
        Frame previous=sample(time,music,step((slot+3)%4));
        float a=(float)(u*u*(3-2*u));
        return new Frame(rgb,previous.gain+(main.gain-previous.gain)*a,previous.pan+(main.pan-previous.pan)*a);
    }

    private Frame sample(double time, float music, int motion) {
        double phase = time * 2 * Math.PI / cycle();
        double wave = phase - rank * (2 * Math.PI / 512);
        double pan = switch (motion) {
            case 2 -> 26 * Math.sin(phase);
            case 3 -> 26 * Math.sin(wave);
            default -> 0;
        };
        double envelope = switch (motion) {
            case 1 -> .64 - .36 * Math.cos(phase);
            case 4 -> .13 + .87 * Math.pow(.5 + .5 * Math.cos(wave), 3);
            default -> 1;
        };
        if (follows) envelope *= .22 + .78 * Math.clamp(music, 0f, 1f);
        return new Frame(rgb, (float)(level * .01 * envelope), (float)pan);
    }
}
