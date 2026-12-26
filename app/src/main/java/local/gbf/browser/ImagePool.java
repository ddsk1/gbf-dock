package local.gbf.browser;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okhttp3.MediaType;
import okhttp3.internal.cache.CacheStrategy;
import okio.ByteString;

/** Anonymous images only. Never hold the monitor during I/O or follower waits. */
final class ImagePool {
    private static final long M = AssetCache.MIB;
    final long budget = Math.min(128*M, Runtime.getRuntime().maxMemory()/8);
    final AtomicInteger hits = new AtomicInteger(), joined = new AtomicInteger(), warmed = new AtomicInteger();
    private final LinkedHashMap<String,Entry> cold = new LinkedHashMap<>(32,.75f,true);
    private final LinkedHashMap<String,Entry> hot = new LinkedHashMap<>(32,.75f,true);
    private final Map<String,CompletableFuture<Entry>> flights = new HashMap<>();
    private final LinkedHashMap<String,Request> recent = new LinkedHashMap<>(32,.75f,true);
    private long used, protectedBytes;
    private int generation;
    private boolean paused;

    private static final class Entry {
        final Response meta;
        final ByteString data;
        final MediaType type;
        final long cost;
        Entry(Response r) {
            meta = r.newBuilder().body(null).networkResponse(null).cacheResponse(null)
                    .priorResponse(null).build();
            type = r.body().contentType();
            data = r.body().source().getBuffer().snapshot();
            cost = Math.max(8192, data.size()) + 4096L;
        }
        // Same freshness, Age, validators and request max-age as pinned OkHttp 4.12.
        boolean fresh(Request q) {
            CacheStrategy s = new CacheStrategy.Factory(System.currentTimeMillis(), q, meta).compute();
            return s.getNetworkRequest() == null && s.getCacheResponse() != null;
        }
        Response copy(Request q) {
            return meta.newBuilder().request(q).body(ResponseBody.create(type,data)).build();
        }
    }

    private static String key(Request q) {
        StringBuilder key = new StringBuilder().append(q.url()).append('\n');
        for (int i=0; i<q.headers().size(); i++)
            key.append(q.headers().name(i)).append('=').append(q.headers().value(i)).append('\n');
        return key.toString();
    }

    private synchronized Entry lookup(String k, Request q) {
        Entry e = hot.get(k);
        if (e == null) e = cold.remove(k);
        else if (!e.fresh(q)) {
            hot.remove(k);
            protectedBytes -= e.cost;
            used -= e.cost;
            return null;
        } else return e;
        if (e == null) return null;
        if (!e.fresh(q)) { used -= e.cost; return null; }
        hot.put(k,e);
        protectedBytes += e.cost;
        while (protectedBytes > budget*4/5) {
            String oldest = hot.keySet().iterator().next();
            Entry demoted = hot.remove(oldest);
            protectedBytes -= demoted.cost;
            cold.put(oldest,demoted);
        }
        return e;
    }

    private void insert(String k, Entry e) {
        cold.put(k,e);
        used += e.cost;
        while (used > budget) used -= cold.remove(cold.keySet().iterator().next()).cost;
    }

    Response load(Request q, java.util.function.Supplier<Response> fetch) {
        String k = key(q);
        CompletableFuture<Entry> flight;
        boolean leader = false;
        synchronized (this) {
            Entry e = lookup(k,q);
            if (e != null) {
                recent.put(k,q);
                if (recent.size()>128) recent.remove(recent.keySet().iterator().next());
                hits.incrementAndGet();
                return e.copy(q);
            }
            flight = flights.get(k);
            if (!paused && flight == null) {
                flight = new CompletableFuture<>();
                flights.put(k,flight);
                leader = true;
            }
        }
        if (flight == null) return fetch.get();
        if (!leader) {
            try {
                Entry e = flight.get(1500,TimeUnit.MILLISECONDS);
                if (e != null && e.fresh(q)) {
                    joined.incrementAndGet();
                    return e.copy(q);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return null;
            } catch (ExecutionException | TimeoutException ignored) {}
            return fetch.get();
        }
        Entry result = null;
        try {
            Response r = fetch.get();
            if (r != null) {
                Entry candidate = capture(q,r);
                synchronized (this) {
                    if (candidate != null && flights.get(k)==flight) {
                        insert(k,candidate);
                        result = candidate;
                    }
                }
            }
            return r;
        } finally {
            synchronized (this) { flights.remove(k,flight); }
            flight.complete(result);
        }
    }

    private Entry capture(Request q, Response r) {
        if (!"image".equals(r.body().contentType().type()) || r.cacheControl().noCache()
                || r.header("Pragma") != null || r.headers().byteCount()>8192) return null;
        for (String vary : r.headers("Vary"))
            for (String name : vary.split(","))
                if (!name.trim().matches("(?i)Origin|Accept|Accept-Encoding|Accept-Language|User-Agent|Referer"))
                    return null;
        long n = r.body().source().getBuffer().size();
        if (n<12 || n>Math.min(2*M,budget/8)) return null;
        Entry e = new Entry(r);
        return e.fresh(q) ? e : null;
    }

    synchronized void invalidate(Request q) {
        generation++;
        String prefix = q.url()+"\n";
        flights.keySet().removeIf(k -> k.startsWith(prefix));
        recent.keySet().removeIf(k -> k.startsWith(prefix));
        for (String k : new ArrayList<>(hot.keySet()))
            if (k.startsWith(prefix)) {
                long n = hot.remove(k).cost;
                used -= n;
                protectedBytes -= n;
            }
        for (String k : new ArrayList<>(cold.keySet()))
            if (k.startsWith(prefix)) used -= cold.remove(k).cost;
    }

    synchronized void clear() { reset(paused,true); }
    synchronized long bytes() { return used; }
    synchronized void reset(boolean background, boolean forget) {
        generation++;
        paused = background;
        cold.clear();
        hot.clear();
        flights.clear();
        used = protectedBytes = 0;
        if (forget) recent.clear();
    }

    synchronized Runnable resume(AssetCache owner) {
        paused = false;
        int epoch = generation;
        List<Request> list = new ArrayList<>(recent.values());
        Collections.reverse(list);
        return () -> {
            long remaining = Math.min(16*M,budget/4);
            for (Request q : list) {
                String k = key(q);
                synchronized (this) {
                    if (generation != epoch || remaining <= 0) return;
                    if (hot.containsKey(k) || cold.containsKey(k) || flights.containsKey(k)) continue;
                }
                try (Response r = owner.diskOnly(q)) {
                    if (r == null) continue;
                    Entry e = capture(q,r);
                    synchronized (this) {
                        if (generation != epoch) return;
                        if (e == null || e.cost>remaining || used+e.cost>budget
                                || hot.containsKey(k) || cold.containsKey(k) || flights.containsKey(k)) continue;
                        insert(k,e);
                        warmed.incrementAndGet();
                        remaining -= e.cost;
                    }
                }
            }
        };
    }
}
