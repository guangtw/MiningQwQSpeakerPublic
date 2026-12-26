package com.example.stagelink;

import java.util.ArrayDeque;
import java.util.UUID;

/** Server thread, per sender. The game may deliver several client ticks
 * together after a stall. Carry a short tail to the next interval without
 * increasing the 48-fragment limit or charging for the same song twice. */
final class SongRelayWindow {
    enum Action { SEND, HELD, REJECT }
    private static final int LIMIT=48, MAX_HELD=24;
    private int forwarded;
    private final ArrayDeque<StageParcel> pending=new ArrayDeque<>();

    Action admit(StageParcel data) {
        if (data.voice()) return Action.REJECT;
        if (forwarded<LIMIT && pending.isEmpty()) {
            forwarded++;
            return Action.SEND;
        }
        if (pending.size()>=MAX_HELD) return Action.REJECT;
        pending.addLast(data);
        return Action.HELD;
    }

    void reset() { forwarded=0; }

    StageParcel poll() {
        if (forwarded>=LIMIT || pending.isEmpty()) return null;
        forwarded++;
        return pending.removeFirst();
    }

    void cancel(UUID session) {
        pending.removeIf(packet->packet.session().equals(session));
    }
}
