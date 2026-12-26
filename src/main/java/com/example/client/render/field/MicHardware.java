package com.example.client.render.field;

import com.example.block.MusicConsoleBlockEntity;
import com.example.stagelink.MicClient;
import com.example.stagelink.MicMeter;
import com.example.util.LoadedWorldAccess;
import net.minecraft.block.entity.BlockEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.ObjIntConsumer;
import java.util.function.UnaryOperator;

/** Use authored faces for both the lamps and the motorised controls, including the raked plate. */
final class MicHardware<T> {
    private static final float S = (float)Math.sin(.119);
    private static final float C = (float)Math.cos(.119);
    private static final int MINT = 0x87ffe0, AMBER = 0xffbd62, RED = 0xff6651;
    private static final Direction[] SIDES = Direction.values();
    private static final Map<BlockEntity,Binding> bindings = new WeakHashMap<>();
    private record Binding(BlockPos pos, long checked) {}

    /** Render-thread lookup only near a visible unit. A binding never retains the world or a console. */
    static MicMeter sample(BlockEntity entity) {
        var world = entity.getWorld();
        if (world == null) return MicMeter.IDLE;
        long now = System.nanoTime();
        var binding = bindings.get(entity);
        if (binding == null || now - binding.checked > 500_000_000L) {
            binding = new Binding(null, now);
            for (var side : SIDES) {
                var pos = entity.getPos().offset(side);
                if (LoadedWorldAccess.getBlockEntity(world, pos) instanceof MusicConsoleBlockEntity c && !c.isRemoved()) {
                    binding = new Binding(pos, now);
                    break;
                }
            }
            bindings.put(entity, binding);
        }
        return binding.pos != null && LoadedWorldAccess.getBlockEntity(world, binding.pos) instanceof MusicConsoleBlockEntity c
                && !c.isRemoved() ? MicClient.meters(c) : MicMeter.IDLE;
    }

    static boolean panel(String name) {
        return name.equals("block/mic_receiver") || name.equals("block/mic_mixer");
    }

    /** The middle mesh keeps the fine control faces by identity. Discard these tags after resource reload. */
    static final class Parts<T> {
        private final Map<T,Integer> roles = new IdentityHashMap<>();
        private int channel = -1;
        private int role = -1;

        void box(String name) {
            role = switch (name) {
                case "fader stem" -> ++channel;
                case "fader sled", "finger saddle", "grip rib", "unity stripe" -> channel;
                case "RF AF ladder", "VU segment" -> 5;
                case "switch inlay", "pilot lens" -> 6;
                default -> -1;
            };
        }

        void face(T face, boolean front) {
            if (role >= 0 && (role < 5 || front)) roles.put(face, role);
        }

        MicHardware<T> assemble(String id, List<T> faces, BiConsumer<String,List<T>> register, UnaryOperator<T> lift) {
            boolean mixer = id.endsWith("/mic_mixer");
            var strips = new ArrayList<List<T>>();
            for (int i = 0; i < 5; i++) strips.add(new ArrayList<>());
            var fixed = new ArrayList<T>();
            var leds = new ArrayList<T>();
            var keys = new ArrayList<T>();
            for (var q : faces) {
                int part = roles.getOrDefault(q, -1);
                if (part >= 0 && part < 5) strips.get(part).add(q);
                else {
                    fixed.add(q);
                    if (part == 5) leds.add(lift.apply(q));
                    if (part == 6) keys.add(lift.apply(q));
                }
            }
            // Incomplete or replaced assets keep the unmodified product mesh.
            if (fixed.isEmpty() || leds.size() != (mixer ? 20 : 56) || keys.size() != (mixer ? 10 : 4)) return null;
            String body = id;
            List<String> sliders = new ArrayList<>();
            if (mixer) {
                if (channel != 4 || strips.stream().anyMatch(List::isEmpty)) return null;
                body = "deck/" + id;
                register.accept(body, List.copyOf(fixed));
                for (int i = 0; i < strips.size(); i++) {
                    String part = "slider" + i + "/" + id;
                    register.accept(part, List.copyOf(strips.get(i)));
                    sliders.add(part);
                }
            }
            return new MicHardware<>(body, List.copyOf(sliders), List.copyOf(leds), List.copyOf(keys));
        }
    }

    private final String body;
    private final List<String> sliders;
    private final List<T> leds, keys;

    private MicHardware(String body, List<String> sliders, List<T> leds, List<T> keys) {
        this.body = body;
        this.sliders = sliders;
        this.leds = leds;
        this.keys = keys;
    }

    interface Draw { void submit(String mesh, float y, float z); }

    void draw(MicMeter state, Draw draw) {
        draw.submit(body, 0, 0);
        for (int i = 0; i < sliders.size(); i++) {
            // Travel between the two end stops, along the local Y axis of the inclined face.
            float shift = (1.805f + state.gain(i) * .04315f - 6.12f) / 16f;
            draw.submit(sliders.get(i), S * shift, C * shift);
        }
    }

    boolean illuminated(MicMeter state) {
        if (state.inputs() != 0) return true;
        if (!sliders.isEmpty()) for (int i = 0; i < 5; i++) if (state.gain(i) == 0) return true;
        return false;
    }

    void lights(MicMeter state, ObjIntConsumer<T> emit) {
        if (sliders.isEmpty()) {
            for (int i = 0; i < 4; i++) if (state.connected(i)) {
                emit.accept(keys.get(i), MINT);
                int level = state.level(i);
                for (int row = 0; row < 2; row++) {
                    // Upper bar shows raw input, lower bar shows the routed channel.
                    int count = count(row == 1 ? level : level * state.gain(i) / 100, 7);
                    for (int k = 0; k < count; k++) emit.accept(leds.get(i*14+k*2+row), pigment(k, 7));
                }
            }
        } else {
            for (int i = 0; i < 5; i++) {
                if (state.connected(i)) emit.accept(keys.get(2*i), MINT);
                if (state.gain(i) == 0) emit.accept(keys.get(2*i+1), RED);
            }
            for (int row = 0; row < 2; row++) {
                int count = count(state.bus(row == 1), 10);
                for (int k = 0; k < count; k++) emit.accept(leds.get(row*10+k), pigment(k, 10));
            }
        }
    }

    private static int pigment(int k, int length) {
        return k == length - 1 ? RED : k >= length - 3 ? AMBER : MINT;
    }

    private static int count(int level, int bars) {
        return Math.round((float)Math.sqrt(level * .01f) * bars);
    }
}
