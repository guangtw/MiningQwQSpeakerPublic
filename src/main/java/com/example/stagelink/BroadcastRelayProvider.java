package com.example.stagelink;

import com.google.gson.Gson;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Per-stage WHIP / WHEP signaling broker. Only the server knows the endpoint and credentials.
 * Neither audio nor video traverses this code. One upstream, individually detachable viewer tracks.
 */
final class BroadcastRelayProvider {
    enum Track { PUBLISH, AUDIO, VIDEO }
    record Description(String type, String sdp, String viewId) {
        String answer(String body) {
            return JSON.toJson(new Description("answer",body,viewId));
        }
    }
    private static final Gson JSON = new Gson();
    private static final int MAX = 16_384;
    private final URI base;
    private final String auth;
    private final RelayNegotiations negotiations;
    final int capacity;

    private BroadcastRelayProvider(URI base, String auth, int capacity) {
        this.base = base;
        this.auth = auth;
        this.capacity = capacity;
        negotiations = new RelayNegotiations(capacity,StageServices.IO);
    }

    static BroadcastRelayProvider create(Properties config) {
        if (!config.containsKey("relay.baseUrl")) return null;
        try {
            URI base = StageServices.endpoint(StageServices.value(config,"relay.baseUrl"));
            String user = StageServices.value(config,"relay.user");
            String password = StageServices.value(config,"relay.password");
            String token = StageServices.value(config,"relay.bearer");
            String auth;
            if (!token.isEmpty() && token.matches("[a-zA-Z0-9._~+/-]{1,2048}={0,2}")) auth = "Bearer "+token;
            else if (!user.isBlank() && !user.contains(":") && !password.isBlank())
                auth = "Basic "+Base64.getEncoder().encodeToString((user+":"+password).getBytes(UTF_8));
            else return null;
            int cap = Integer.parseInt(config.getProperty("relay.capacity","50").trim());
            return cap < 9 || cap > 100 ? null : new BroadcastRelayProvider(base,auth,cap);
        } catch (IllegalArgumentException invalid) { return null; }
    }

    static Description offer(String request, Track track) {
        var d = JSON.fromJson(request, Description.class);
        if (d==null || !"offer".equals(d.type) || d.sdp==null || !d.sdp.startsWith("v=0\r\n")
                || d.sdp.getBytes(UTF_8).length>MAX || d.sdp.indexOf('\0')>=0)
            throw new IllegalArgumentException();
        // Older viewers omit this field. It is never sent to MediaMTX, the
        // host or a different seat, and cannot contain a URL or a credential.
        if (d.viewId!=null && (track!=Track.VIDEO || !d.viewId.matches("v([1-9][0-9]{0,9})?")))
            throw new IllegalArgumentException();
        int audio=0, video=0;
        for (String line : d.sdp.split("\\r?\\n")) {
            if (!line.startsWith("m=")) continue;
            if (line.startsWith("m=audio ")) audio++;
            else if (line.startsWith("m=video ")) video++;
            else throw new IllegalArgumentException();
        }
        if (audio>1 || video>1 || (track==Track.AUDIO ? audio!=1 || video!=0 :
                video!=1 || track==Track.VIDEO && audio!=0)) throw new IllegalArgumentException();
        return d;
    }

    private HttpURLConnection connection(URI url, String method) throws IOException {
        var c = (HttpURLConnection)url.toURL().openConnection();
        c.setRequestMethod(method);
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(2500);
        c.setReadTimeout(4500);
        c.setUseCaches(false);
        c.setRequestProperty("Authorization",auth);
        return c;
    }

    /** Never follow redirects. Limit DELETE to a single session beneath this exact endpoint. */
    static URI sessionUrl(URI request, String location) {
        if (location == null) return null;
        URI session = request.resolve(location);
        if (!request.getScheme().equals(session.getScheme()) ||
                !request.getRawAuthority().equals(session.getRawAuthority()) ||
                session.getRawQuery()!=null || session.getRawFragment()!=null ||
                !session.getRawPath().startsWith(request.getRawPath()+"/") ||
                !session.getRawPath().substring(request.getRawPath().length()+1).matches("[a-zA-Z0-9_-]{1,160}"))
            return null;
        return session;
    }

    final class Lease implements AutoCloseable {
        private final AtomicBoolean closed = new AtomicBoolean();
        private URI session;
        private synchronized void bind(URI url) {
            if (closed.get()) release(url);
            else session = url;
        }
        private void release(URI url) {
            if (url == null) return;
            StageServices.IO.execute(()->{
                try {
                    var c = connection(url,"DELETE");
                    try { c.getResponseCode(); }
                    finally { c.disconnect(); }
                } catch (IOException ignored) { /* RTP inactivity also expires the session. */ }
            });
        }
        @Override public synchronized void close() {
            if (!closed.compareAndSet(false,true)) return;
            release(session);
            session = null;
        }
    }

    private String post(URI url, Description offer, Lease lease) throws IOException {
        var c = connection(url,"POST");
        try {
            c.setRequestProperty("Content-Type","application/sdp");
            c.setRequestProperty("Accept","application/sdp");
            byte[] body = offer.sdp.getBytes(UTF_8);
            c.setDoOutput(true);
            c.setFixedLengthStreamingMode(body.length);
            try (var out = c.getOutputStream()) { out.write(body); }
            if (c.getResponseCode()!=201) throw new IOException();
            URI session = sessionUrl(url,c.getHeaderField("Location"));
            if (session==null) throw new IOException();
            lease.bind(session);
            if (c.getContentType()==null || !c.getContentType().startsWith("application/sdp")) throw new IOException();
            try (var in = c.getInputStream()) {
                String answer = new String(in.readNBytes(MAX+1),UTF_8);
                if (!answer.startsWith("v=0\r\n")) throw new IOException();
                String encoded = offer.answer(answer);
                if (encoded.getBytes(UTF_8).length>MAX-2) throw new IOException();
                return encoded;
            }
        } finally { c.disconnect(); }
    }

    Lease exchange(UUID stream, Track track, String request, Consumer<String> result) {
        var services = StageServices.get();
        if (services==null || services.relay!=this) return null;
        var lease = new Lease();
        var uri = URI.create(base+"/mq-"+stream+(track==Track.PUBLISH?"/whip":"/whep"));
        java.util.function.BooleanSupplier cancelled = () ->
                lease.closed.get() || StageServices.get()!=services || services.relay!=this;
        Consumer<String> deliver = answer -> {
            if (cancelled.getAsBoolean()) { lease.close(); return; }
            services.main.execute(() -> {
                if (cancelled.getAsBoolean()) lease.close();
                else result.accept(answer);
            });
        };
        boolean accepted=negotiations.submit(cancelled, () -> {
            String answer;
            try { answer = post(uri,offer(request,track),lease); }
            catch (IOException | RuntimeException failure) { answer = ""; }
            deliver.accept(answer);
        }, () -> deliver.accept(""));
        return accepted ? lease : null;
    }
}
