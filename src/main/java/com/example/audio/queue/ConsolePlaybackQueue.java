package com.example.audio.queue;

import net.minecraft.nbt.NbtCompound;
import net.minecraft.nbt.NbtElement;
import net.minecraft.nbt.NbtList;
import net.minecraft.nbt.NbtString;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/** Mutable, independently testable playback queue owned by one music console. */
public final class ConsolePlaybackQueue {
    private final Random random;
    private final ArrayList<QueueEntry> entries = new ArrayList<>();
    private final ArrayList<Long> history = new ArrayList<>();
    private long nextEntryId = 1L;
    private long revision;
    private int currentIndex = -1;
    private PlaybackMode mode = PlaybackMode.REPEAT_ALL;

    public ConsolePlaybackQueue(long randomSeed) {
        this.random = new Random(randomSeed);
    }

    public void replaceContext(List<String> songIds, int selectedIndex) {
        entries.clear();
        history.clear();
        if (songIds != null) {
            for (String songId : songIds) {
                if (entries.size() >= 4096) break;
                addEntry(songId, entries.size());
            }
        }
        currentIndex = entries.isEmpty() ? -1 : Math.max(0, Math.min(selectedIndex, entries.size() - 1));
        if (mode == PlaybackMode.SHUFFLE && currentIndex >= 0) {
            shuffleAroundCurrent();
        }
        changed();
    }

    public QueueEntry insertNext(String songId) {
        int index = currentIndex >= 0 ? currentIndex + 1 : 0;
        if (entries.size() >= 4096) return null;
        QueueEntry entry = addEntry(songId, index);
        if (currentIndex < 0) {
            currentIndex = 0;
        }
        changed();
        return entry;
    }

    public QueueEntry append(String songId) {
        if (entries.size() >= 4096) return null;
        QueueEntry entry = addEntry(songId, entries.size());
        if (currentIndex < 0) {
            currentIndex = 0;
        }
        changed();
        return entry;
    }

    public QueueEntry insertAt(String songId, int index) {
        int bounded = Math.max(0, Math.min(index, entries.size()));
        if (entries.size() >= 4096) return null;
        QueueEntry entry = addEntry(songId, bounded);
        if (currentIndex < 0) {
            currentIndex = 0;
        } else if (bounded <= currentIndex) {
            currentIndex++;
        }
        changed();
        return entry;
    }

    public QueueEntry selectIndex(int index) {
        if (index < 0 || index >= entries.size()) {
            return null;
        }
        if (currentIndex != index) {
            rememberCurrent();
            currentIndex = index;
            changed();
        }
        return current();
    }

    public QueueEntry jump(long entryId, long expectedRevision) {
        return expectedRevision == revision ? selectIndex(indexOf(entryId)) : null;
    }

    public boolean removeSongs(java.util.Set<String> ids) {
        int before = currentIndex;
        for (int i = 0; i < before; i++) {
            if (ids.contains(entries.get(i).songId())) currentIndex--;
        }
        if (!entries.removeIf(entry -> ids.contains(entry.songId()))) return false;
        currentIndex = Math.min(currentIndex, entries.size() - 1);
        changed();
        return true;
    }

    public boolean moveEntry(long entryId, int targetIndex, long expectedRevision) {
        if (expectedRevision != revision) {
            return false;
        }
        int from = indexOf(entryId);
        if (from <= currentIndex || targetIndex <= currentIndex || from < 0 || entries.size() < 2) {
            return false;
        }
        int bounded = Math.max(currentIndex + 1, Math.min(targetIndex, entries.size() - 1));
        if (from == bounded) {
            return true;
        }
        QueueEntry entry = entries.remove(from);
        entries.add(bounded, entry);
        changed();
        return true;
    }

    public boolean removeEntry(long entryId, long expectedRevision) {
        if (expectedRevision != revision) {
            return false;
        }
        int index = indexOf(entryId);
        if (index <= currentIndex || index < 0) {
            return false;
        }
        entries.remove(index);
        changed();
        return true;
    }

    public boolean clearUpNext(long expectedRevision) {
        if (expectedRevision != revision || currentIndex < 0 || currentIndex >= entries.size() - 1) {
            return false;
        }
        entries.subList(currentIndex + 1, entries.size()).clear();
        changed();
        return true;
    }

    public QueueEntry nextManual() {
        if (entries.isEmpty()) {
            return null;
        }
        if (currentIndex < 0) {
            currentIndex = 0;
            changed();
            return current();
        }
        if (currentIndex + 1 < entries.size()) {
            rememberCurrent();
            currentIndex++;
            changed();
            return current();
        }
        if (mode == PlaybackMode.REPEAT_ALL) {
            rememberCurrent();
            currentIndex = 0;
            changed();
            return current();
        }
        if (mode == PlaybackMode.SHUFFLE) {
            return startNextShuffleCycle();
        }
        return null;
    }

    public QueueEntry previousManual() {
        if (entries.isEmpty() || currentIndex < 0) {
            return null;
        }
        while (mode == PlaybackMode.SHUFFLE && !history.isEmpty()) {
            long previousId = history.remove(history.size() - 1);
            int index = indexOf(previousId);
            if (index >= 0) {
                currentIndex = index;
                changed();
                return current();
            }
        }
        if (currentIndex > 0) {
            currentIndex--;
            changed();
            return current();
        }
        if (mode == PlaybackMode.REPEAT_ALL) {
            currentIndex = entries.size() - 1;
            changed();
            return current();
        }
        return null;
    }

    public QueueEntry onTrackCompleted() {
        if (mode == PlaybackMode.REPEAT_ONE) {
            return current();
        }
        return nextManual();
    }

    public void setMode(PlaybackMode newMode) {
        PlaybackMode safeMode = newMode != null ? newMode : PlaybackMode.REPEAT_ALL;
        if (mode == safeMode) {
            return;
        }
        mode = safeMode;
        history.clear();
        if (mode == PlaybackMode.SHUFFLE && currentIndex >= 0) {
            shuffleAroundCurrent();
        }
        changed();
    }

    public QueueEntry current() {
        return currentIndex >= 0 && currentIndex < entries.size() ? entries.get(currentIndex) : null;
    }

    public List<QueueEntry> entries() {
        return List.copyOf(entries);
    }

    public List<String> songIds() {
        ArrayList<String> ids = new ArrayList<>(entries.size());
        for (QueueEntry entry : entries) {
            ids.add(entry.songId());
        }
        return List.copyOf(ids);
    }

    public int currentIndex() {
        return currentIndex;
    }

    public long revision() {
        return revision;
    }

    public PlaybackMode mode() {
        return mode;
    }

    public NbtCompound writeNbt(NbtCompound nbt) {
        NbtList entryList = new NbtList();
        for (QueueEntry entry : entries) {
            NbtCompound encoded = new NbtCompound();
            encoded.putLong("EntryId", entry.entryId());
            encoded.putString("SongId", entry.songId());
            entryList.add(encoded);
        }
        nbt.put("Entries", entryList);
        nbt.putInt("CurrentIndex", currentIndex);
        nbt.putLong("NextEntryId", nextEntryId);
        nbt.putLong("Revision", revision);
        nbt.putString("Mode", mode.name());
        NbtList historyList = new NbtList();
        for (Long id : history) {
            historyList.add(NbtString.of(Long.toString(id)));
        }
        nbt.put("History", historyList);
        return nbt;
    }

    public static ConsolePlaybackQueue fromNbt(NbtCompound nbt, long randomSeed) {
        ConsolePlaybackQueue queue = new ConsolePlaybackQueue(randomSeed);
        NbtList entryList = nbt.getList("Entries", NbtElement.COMPOUND_TYPE);
        long maxId = 0L;
        for (int i = 0; i < Math.min(4096, entryList.size()); i++) {
            NbtCompound encoded = entryList.getCompound(i);
            long id = encoded.getLong("EntryId");
            String songId = encoded.getString("SongId");
            if (id > 0L && !songId.isBlank()) {
                queue.entries.add(new QueueEntry(id, songId));
                maxId = Math.max(maxId, id);
            }
        }
        queue.currentIndex = queue.entries.isEmpty()
                ? -1
                : Math.max(0, Math.min(nbt.getInt("CurrentIndex"), queue.entries.size() - 1));
        queue.nextEntryId = Math.max(maxId + 1L, nbt.getLong("NextEntryId"));
        queue.revision = Math.max(0L, nbt.getLong("Revision"));
        queue.mode = PlaybackMode.fromString(nbt.getString("Mode"), PlaybackMode.REPEAT_ALL);
        NbtList historyList = nbt.getList("History", NbtElement.STRING_TYPE);
        for (int i = Math.max(0, historyList.size() - 256); i < historyList.size(); i++) {
            try {
                long id = Long.parseLong(historyList.getString(i));
                if (queue.indexOf(id) >= 0) {
                    queue.history.add(id);
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return queue;
    }

    private QueueEntry addEntry(String songId, int index) {
        QueueEntry entry = new QueueEntry(nextEntryId++, songId);
        entries.add(Math.max(0, Math.min(index, entries.size())), entry);
        return entry;
    }

    private int indexOf(long entryId) {
        for (int i = 0; i < entries.size(); i++) {
            if (entries.get(i).entryId() == entryId) {
                return i;
            }
        }
        return -1;
    }

    private void rememberCurrent() {
        QueueEntry current = current();
        if (current != null) {
            if (history.size() >= 256) history.remove(0);
            history.add(current.entryId());
        }
    }

    private void shuffleAroundCurrent() {
        QueueEntry selected = current();
        if (selected == null) {
            return;
        }
        ArrayList<QueueEntry> remaining = new ArrayList<>(entries);
        remaining.remove(selected);
        Collections.shuffle(remaining, random);
        entries.clear();
        entries.add(selected);
        entries.addAll(remaining);
        currentIndex = 0;
    }

    private QueueEntry startNextShuffleCycle() {
        QueueEntry last = current();
        if (last == null || entries.size() == 1) {
            return last;
        }
        rememberCurrent();
        ArrayList<QueueEntry> nextCycle = new ArrayList<>(entries);
        nextCycle.remove(last);
        Collections.shuffle(nextCycle, random);
        entries.clear();
        entries.add(last);
        entries.addAll(nextCycle);
        currentIndex = 1;
        changed();
        return current();
    }

    private void changed() {
        revision++;
    }
}
