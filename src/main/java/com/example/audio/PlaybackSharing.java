package com.example.audio;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Voluntary account lookups for one play connection. No saved preference, URL,
 * account data or session token. A ticket is valid by identity, not by song ID.
 */
public final class PlaybackSharing {
    public static final PlaybackSharing CLIENT = new PlaybackSharing();
    private final Map<String,Ticket> pending = new HashMap<>();
    private final ArrayDeque<Long> starts = new ArrayDeque<>();
    private Runnable revoked;

    public static final class Ticket {
        private final String song;
        private final long started;
        private Ticket(String song, long now) { this.song=song; started=now; }
        public String song() { return song; }
    }

    public synchronized boolean enabled() { return revoked!=null; }

    public synchronized boolean enable(Runnable onRevoked) {
        if (enabled()) return false;
        revoked=Objects.requireNonNull(onRevoked);
        return true;
    }

    /** Drop jobs before notifying the server. Disconnect never writes into a replacement connection. */
    public void stop(boolean notifyServer) {
        Runnable previous;
        synchronized (this) {
            previous=revoked;
            revoked=null;
            pending.clear();
            starts.clear();
        }
        if (notifyServer && previous!=null) previous.run();
    }

    /** Bound both outstanding work and repeated lookups on a fast or hostile server. */
    public synchronized Ticket request(String song, long now) {
        if (!enabled() || song==null || !song.matches("[0-9]{1,64}")) return null;
        while (!starts.isEmpty() && now-starts.getFirst()>=60_000L) starts.removeFirst();
        pending.values().removeIf(t -> now-t.started>=15_000L);
        if (starts.size()>=16 || pending.containsKey(song)) return null;
        Ticket ticket=new Ticket(song,now);
        starts.addLast(now);
        pending.put(song,ticket);
        return ticket;
    }

    public synchronized boolean current(Ticket ticket, long now) {
        return ticket!=null && enabled() && pending.get(ticket.song)==ticket
                && now>=ticket.started && now-ticket.started<15_000L;
    }

    /** On the client thread, just before sending. Never consume a newer request for the same song. */
    public synchronized boolean finish(Ticket ticket, long now) {
        boolean valid=current(ticket,now);
        if (ticket!=null) pending.remove(ticket.song,ticket);
        return valid;
    }
}
