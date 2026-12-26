package com.example.stagelink;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.function.Consumer;

/** Session-local preflight for current, queued and requested tracks. Only the
 * verification itself runs on a worker. All decisions stay on the client thread. */
final class AssetChecks {
    enum State { VERIFIED, MISSING, UNREADABLE }
    record Result(Asset key, State state, boolean wanted, List<UUID> queries) {}
    interface Inspector { void verify(Asset key) throws IOException; }
    private static final class Pending {
        boolean wanted, started;
        final Set<UUID> queries=new LinkedHashSet<>();
    }

    private final Map<Asset,Pending> pending=new LinkedHashMap<>();
    private final Inspector inspector;
    private final Executor io, client;
    private final Consumer<Result> complete;
    private int running;

    AssetChecks(Inspector inspector, Executor io, Executor client, Consumer<Result> complete) {
        this.inspector=inspector;
        this.io=io;
        this.client=client;
        this.complete=complete;
    }

    void request(Asset key) {
        if (!pending.containsKey(key) && pending.size()>=64) return;
        pending.computeIfAbsent(key,ignored->new Pending()).wanted=true;
        pump();
    }

    void query(Asset key, UUID id) {
        // Reserve capacity for the listener's own 32 requests.
        if (!pending.containsKey(key) && pending.size()>=32) return;
        var job=pending.computeIfAbsent(key,ignored->new Pending());
        if (job.queries.size()<128) job.queries.add(id);
        pump();
    }

    void close(UUID id) {
        pending.values().removeIf(job->job.queries.remove(id) && !job.wanted && job.queries.isEmpty());
    }

    void clear() {
        // Keep counting active workers until they return. Discard their results
        // even if the user opts back in and requests the same track meanwhile.
        pending.clear();
    }

    private void pump() {
        if (running>=4) return;
        for (var entry:pending.entrySet()) {
            var job=entry.getValue();
            if (job.started) continue;
            var key=entry.getKey();
            job.started=true;
            running++;
            io.execute(()->{
                State state=inspect(key);
                client.execute(()->finish(key,job,state));
            });
            return;
        }
    }

    private State inspect(Asset key) {
        try {
            inspector.verify(key);
            return State.VERIFIED;
        } catch (NoSuchFileException | Asset.InvalidContent missing) {
            return State.MISSING;
        } catch (IOException | RuntimeException unavailable) {
            return State.UNREADABLE;
        }
    }

    private void finish(Asset key,Pending job,State state) {
        running--;
        if (pending.remove(key,job))
            complete.accept(new Result(key,state,job.wanted,List.copyOf(job.queries)));
        pump();
    }
}
