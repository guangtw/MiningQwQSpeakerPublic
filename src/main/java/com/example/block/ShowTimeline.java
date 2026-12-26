package com.example.block;

import java.io.*;
import java.util.*;

/**
 * A saved show contains only local references and faders. No media URLs, devices, grants,
 * player IDs or running clock are persisted. Evaluating a scene is independent of tick rate.
 */
public final class ShowTimeline {
    public static final int LIMIT = 96, MAX_MS = 6 * 3600_000, STEP = 100;
    public static final String KEY = "StageTimeline";
    public enum Lane { SONG, LIGHT, FILM, MIX }
    public enum Mode { STOPPED, PAUSED, PLAYING }

    public record Cue(int at, Lane lane, String value) {
        public Cue {
            if (at < 0 || at >= MAX_MS || at % STEP != 0 || lane == null || value == null)
                throw new IllegalArgumentException("Invalid cue");
            boolean valid = switch (lane) {
                case SONG -> value.isEmpty() || value.matches("[A-Za-z0-9_.-]{1,112}");
                case LIGHT -> value.matches("[0-3]");
                case FILM -> value.equals("play") || value.equals("hold") || value.equals("out");
                case MIX -> value.matches("(?:100|[0-9]{1,2})(?:,(?:100|[0-9]{1,2})){3}");
            };
            if (!valid) throw new IllegalArgumentException("Invalid show value");
        }
        public int[] gains() {
            if (lane != Lane.MIX) throw new IllegalStateException();
            return Arrays.stream(value.split(",")).mapToInt(Integer::parseInt).toArray();
        }
    }

    public record Video(String action, int position) {
        public static final Video OUT = new Video("out",0);
    }

    public record Program(int duration, boolean loop, List<Cue> cues) {
        public static final Program EMPTY = new Program(180_000, false, List.of());

        public Program {
            if (duration < 1000 || duration > MAX_MS || duration % STEP != 0 || cues.size() > LIMIT)
                throw new IllegalArgumentException("Invalid show length");
            cues = cues.stream().sorted(Comparator.comparingInt(Cue::at).thenComparing(Cue::lane)).toList();
            Cue previous = null;
            for (var cue : cues) {
                if (cue.at >= duration || previous != null && previous.at == cue.at && previous.lane == cue.lane)
                    throw new IllegalArgumentException("Conflicting cue");
                previous = cue;
            }
        }

        public boolean uses(Lane lane) { return cues.stream().anyMatch(c -> c.lane == lane); }

        public Cue latest(Lane lane, int at) {
            for (int i = cues.size()-1; i >= 0; i--) {
                var c = cues.get(i);
                if (c.lane == lane && c.at <= at) return c;
            }
            return null;
        }

        /** "play" starts the authorized clip, "hold" freezes it, the next "play" resumes. */
        public Video video(int at, boolean running) {
            int offset=0, start=-1;
            boolean on=false;
            for (var c:cues) {
                if (c.at>at) break;
                if (c.lane!=Lane.FILM) continue;
                if (start>=0) offset+=c.at-start;
                start=-1;
                if (c.value.equals("out")) { on=false; offset=0; }
                else if (c.value.equals("play")) { on=true; start=c.at; }
            }
            if (!on) return Video.OUT;
            return new Video(start>=0 && running ? "play" : "hold",offset+(start>=0 ? at-start : 0));
        }

        public Program put(Cue cue) {
            var next = new ArrayList<>(cues);
            next.removeIf(c -> c.at == cue.at && c.lane == cue.lane);
            next.add(cue);
            return new Program(duration, loop, next);
        }

        public Program remove(int index) {
            var next = new ArrayList<>(cues);
            next.remove(index);
            return new Program(duration, loop, next);
        }

        public Program move(int index, int at) {
            var c = cues.get(index);
            var next = new ArrayList<>(cues);
            next.set(index, new Cue(at, c.lane, c.value));
            // A move onto another cue is an error, never an implicit delete.
            return new Program(duration, loop, next);
        }

        public Program resize(int time) { return new Program(time,loop,cues); }
        public Program toggleLoop() { return new Program(duration,!loop,cues); }

        /** At most 96 x (4+1+2+112) + 7 bytes, including the version marker. */
        public String encode() {
            var bytes = new ByteArrayOutputStream();
            try (var out = new DataOutputStream(bytes)) {
                out.writeByte(1);
                out.writeInt(duration);
                out.writeBoolean(loop);
                out.writeByte(cues.size());
                for (var c : cues) {
                    out.writeInt(c.at);
                    out.writeByte(c.lane.ordinal());
                    out.writeUTF(c.value);
                }
            } catch (IOException e) { throw new AssertionError(e); }
            return Base64.getEncoder().encodeToString(bytes.toByteArray());
        }

        public static Program decode(String raw) {
            if (raw == null || raw.isEmpty()) return EMPTY;
            if (raw.length() > 15300) throw new IllegalArgumentException("Show too large");
            try (var in = new DataInputStream(new ByteArrayInputStream(Base64.getDecoder().decode(raw)))) {
                if (in.readUnsignedByte() != 1) throw new IllegalArgumentException();
                int duration = in.readInt(), loop = in.readUnsignedByte(), count = in.readUnsignedByte();
                if (loop > 1 || count > LIMIT) throw new IllegalArgumentException();
                var cues = new ArrayList<Cue>(count);
                for (int i = 0; i < count; i++) {
                    int at = in.readInt(), lane = in.readUnsignedByte();
                    if (lane >= Lane.values().length) throw new IllegalArgumentException();
                    cues.add(new Cue(at,Lane.values()[lane],in.readUTF()));
                }
                if (in.read() != -1) throw new IllegalArgumentException("Trailing show data");
                return new Program(duration,loop == 1,cues);
            } catch (IOException e) { throw new IllegalArgumentException(e); }
        }
    }

    public record Frame(int position, long lap, boolean finished) {}

    /** The anchor is server wall time at the given playhead, even when starting in the future. */
    public record Transport(Mode mode, int base, long anchor) {
        public static final Transport STOP = new Transport(Mode.STOPPED,0,0);

        public Transport {
            if (mode == null || base < 0 || base > MAX_MS || anchor < 0) throw new IllegalArgumentException();
        }

        public Frame frame(int duration, boolean loop, long now) {
            if (duration < 1000 || duration > MAX_MS || base > duration) throw new IllegalArgumentException();
            long delta = mode == Mode.PLAYING && now > anchor ? now-anchor : 0;
            if (loop) {
                long pos = base + delta % duration;
                return new Frame((int)(pos % duration),delta/duration + pos/duration,false);
            }
            return delta >= duration-base ? new Frame(duration,0,true) : new Frame((int)delta+base,0,false);
        }

        public Frame frame(Program score, long now) { return frame(score.duration, score.loop, now); }
    }

    private Program program = Program.EMPTY;
    private long revision;
    private String encoded = "";

    public Program program() { return program; }
    public String encoded() { return encoded; }
    public long revision() { return revision; }
    public void replace(Program next) {
        if (program.equals(next)) return;
        encoded = Program.EMPTY.equals(next) ? "" : next.encode();
        program = next;
        revision++;
    }
    public void save(java.util.function.BiConsumer<String,String> put) {
        if (!encoded.isEmpty()) put.accept(KEY,encoded);
    }
    public void load(java.util.function.Function<String,String> get) {
        try { replace(Program.decode(get.apply(KEY))); }
        catch (IllegalArgumentException invalid) { replace(Program.EMPTY); }
    }
}
