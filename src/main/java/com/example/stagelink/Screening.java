package com.example.stagelink;

import net.minecraft.util.math.BlockPos;

import java.util.*;
import java.util.stream.Collectors;

/** Bounded signaling fields. Room identifiers and routing metadata never enter world saves. */
final class Screening {
    static final int CAPACITY = 8, LIMIT = 360;
    static final String KEYFRAME = "keyframe";
    static final UUID ZERO = new UUID(0, 0);
    static final int[] KBPS = {48, 450, 1500, 2500, 4000};
    static final String[] QUALITY = {"仅声音", "480p · 15", "720p · 30", "1080p · 30", "1080p · 60"};

    static int quality(String raw) {
        return raw.length() == 1 && raw.charAt(0) >= '0' && raw.charAt(0) <= '4' ? raw.charAt(0) - '0' : -1;
    }

    /** One upstream encoder per room. A burst of joins should produce one refresh. */
    static final class Keyframes {
        static final long INTERVAL_NS = 600_000_000L;
        private boolean sent;
        private long last;

        boolean request(long nowNs) {
            if (sent && nowNs-last < INTERVAL_NS) return false;
            last = nowNs;
            sent = true;
            return true;
        }
    }

    /** One viewer's share of the existing three requests per video lease.
     * When signalling itself took two game ticks, overlap the return trip to
     * the host with local negotiation on an explicitly resumed picture. */
    static final class Refresh {
        private int sent;
        private long last;
        private boolean pending;

        void reset() { sent=0; pending=false; }

        boolean lead(long sentAt,long now) {
            return sent==0 && sentAt!=0 && now-sentAt>=100_000_000L && take(now,true);
        }

        // Do not consume the first post-DTLS fallback during the room's
        // cooldown. The client can deliver it at the next eligible tick
        // only if the new video still hasn't submitted a frame.
        boolean take(long now,boolean requested) {
            if (sent>=3) return false;
            pending |= requested;
            if (!pending || sent>0 && now-last<Keyframes.INTERVAL_NS) return false;
            sent++;
            last=now;
            pending=false;
            return true;
        }
    }

    /** WHEP can lose the video answer while its separate audio connection
     * remains healthy. Retry only that subscription, once per visible join. */
    static final class VideoWait {
        static final long TIMEOUT_NS=8_000_000_000L;
        private long start;
        private boolean running,retried,failed;

        boolean failed() { return failed; }

        void reset() { running=retried=failed=false; }

        boolean retry(long now,boolean visible,boolean decoded) {
            if (decoded) reset();
            if (!visible || decoded || failed) {
                running=false;
                return false;
            }
            if (!running) {
                running=true;
                start=now;
                return false;
            }
            if (now-start<TIMEOUT_NS) return false;
            if (retried) {
                failed=true;
                return false;
            }
            start=now;
            retried=true;
            return true;
        }
    }

    record Notice(BlockPos console, String host, int quality, int viewers, int cap, boolean sound) {
        Notice(BlockPos pos,String host,int quality,int viewers,int cap) { this(pos,host,quality,viewers,cap,true); }
        boolean relay() { return cap>CAPACITY; }
        String trustKey() { return host+(relay() ? "#relay" : "#direct"); }
        // Invitations refresh their audience count while a dialog is open. Nothing
        // else about the offer may change behind an operator's consent.
        boolean sameOffer(Notice current) {
            return current!=null && console.equals(current.console) && host.equals(current.host)
                    && quality==current.quality && cap==current.cap && sound==current.sound;
        }
        int choice(int want) {
            if (want == 0 && sound) return 0;
            return relay() ? quality : Math.clamp(want,1,quality);
        }
        int[] options() {
            if (relay()) return sound ? new int[]{0,quality} : new int[]{quality};
            return java.util.stream.IntStream.rangeClosed(sound?0:1,quality).toArray();
        }
        String privacy() {
            return relay() ? "服主转播服务可接收音画。切后台暂停画面。" : "可能直连并互见 IP。走远或切后台暂停画面。";
        }
        String encode() { return console.asLong()+"|"+host+"|"+quality+"|"+viewers+"|"+cap+(sound?"":"|silent"); }

        static Notice read(String raw) {
            var f = raw.split("\\|", -1);
            if (!(f.length == 5 || f.length == 6 && "silent".equals(f[5])) || !f[1].matches("[a-zA-Z0-9_]{1,16}")) throw new IllegalArgumentException();
            var result = new Notice(BlockPos.fromLong(Long.parseLong(f[0])),f[1],Integer.parseInt(f[2]),
                    Integer.parseInt(f[3]),Integer.parseInt(f[4]),f.length==5);
            if (result.quality < 1 || result.quality > 4 || result.viewers < 0 || result.viewers > result.cap
                    || result.cap < 1 || result.cap > 100) throw new IllegalArgumentException();
            return result;
        }
    }

    record Patch(BlockPos console, int volume, Set<BlockPos> screens, Set<BlockPos> speakers) {
        Patch {
            if (volume < 0 || volume > 100 || screens.size() > LIMIT || speakers.size() > LIMIT)
                throw new IllegalArgumentException();
            screens = Set.copyOf(screens);
            speakers = Set.copyOf(speakers);
        }
        private static String positions(Set<BlockPos> points) {
            return points.stream().mapToLong(BlockPos::asLong).sorted().mapToObj(Long::toString)
                    .collect(Collectors.joining(","));
        }

        private static Set<BlockPos> parse(String text) {
            if (text.isEmpty()) return Set.of();
            var tokens = text.split(",", -1);
            if (tokens.length > LIMIT) throw new IllegalArgumentException();
            var result = new HashSet<BlockPos>();
            for (var token : tokens) result.add(BlockPos.fromLong(Long.parseLong(token)));
            return result;
        }

        String encode() { return console.asLong()+"|"+volume+"|"+positions(screens)+"|"+positions(speakers); }

        static Patch read(String raw) {
            var f = raw.split("\\|", -1);
            if (f.length != 4) throw new IllegalArgumentException();
            return new Patch(BlockPos.fromLong(Long.parseLong(f[0])),Integer.parseInt(f[1]),parse(f[2]),parse(f[3]));
        }
    }
}
