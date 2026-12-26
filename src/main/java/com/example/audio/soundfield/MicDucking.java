package com.example.audio.soundfield;

/** Persistent desk sidechain presets. The IDs are also used on the wire. */
public enum MicDucking {
    SPEECH(0, .39f), SINGING(1, .71f), OFF(2, 1f);

    public final int id;
    final float floor;

    MicDucking(int id, float floor) {
        this.id = id;
        this.floor = floor;
    }

    public static MicDucking fromId(int id) {
        return switch (id) {
            case 1 -> SINGING;
            case 2 -> OFF;
            default -> SPEECH;
        };
    }

    public MicDucking next() { return fromId(id + 1); }
}
