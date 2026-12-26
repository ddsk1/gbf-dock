package local.gbf.browser;

import com.sun.net.httpserver.HttpServer;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.*;

public final class CacheTest {
    private static int checks;
    private static final String HOST = "https://prd-game-a-granbluefantasy.akamaized.net";
    private static final String ASSET = HOST + "/assets/img/a.png";
    private static final String ORIGIN = "https://game.granbluefantasy.jp";
    private static final Map<String,String> WEB = Collections.singletonMap("Origin", ORIGIN);
    private static final byte[] PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

    private static void check(boolean ok, String name) {
        if (!ok) throw new AssertionError(name);
        checks++;
    }

    private static Request request(String u) {
        return AssetPolicy.candidate(u, "GET", false, WEB);
    }

    private static void policy() {
        check(AssetPolicy.gamePage(ORIGIN + "/#mypage"), "game");
        check(!AssetPolicy.gamePage(ORIGIN + ".invalid/"), "foreign page");
        check(request(ASSET) != null, "png");
        for (String root : Arrays.asList("/assets/", "/assets_en/", "/assets_jp/")) {
            check(AssetPolicy.resourcePath(root + "img/sp/icon.png"), "intercept " + root);
            Request image = request(HOST + root + "img/sp/icon.png");
            check(image != null && image.url().encodedPath().equals(root + "img/sp/icon.png"),
                    "preserve language in cache key " + root);
            check(request(HOST + root + "1797852322/js/main.js").cacheControl()
                    .maxAgeSeconds() == -1, "versioned script " + root);
            check(request(HOST + root + "img/sp/icon.png?token=123") == null, "private " + root);
        }
        check(!AssetPolicy.resourcePath("/assets_en_extra/a.png")
                && request(HOST + "/assets_en_extra/a.png") == null, "unknown language");
        check(!AssetPolicy.resourcePath(null), "opaque URL");
        check(request(ASSET + "?") != null, "empty query");
        check(AssetPolicy.candidate(ASSET, "GET", false, Collections.singletonMap(
                "Cache-Control","no-store")) == null, "do not cache no-store requests");
        check(AssetPolicy.candidate(ASSET, "GET", false, Collections.singletonMap(
                "Cache-Control","max-age=0")).cacheControl().maxAgeSeconds() == 0, "recheck on reload");
        for (String name : Arrays.asList("Pragma", "Cache-Control"))
            check(AssetPolicy.candidate(ASSET, "GET", false, Collections.singletonMap(
                    name,"no-cache")).cacheControl().noCache(), "force network " + name);
        check(request(HOST + "/assets/1797852322/js/vendor/core-js-bundle@3.42.0/minified.js")
                != null, "version directory");
        check(!request(ASSET + "?v=1").url().equals(request(ASSET + "?v=2").url()), "version");
        check(request(ASSET + "#frag").url().equals(request(ASSET).url()), "fragment");
        for (String url : Arrays.asList(ASSET.replace("https", "http"), HOST + ".invalid/assets/a.png",
                HOST + ":8080/assets/a.png", HOST + "@example.com/assets/a.png",
                HOST + "/assets/../assets/a.png", HOST + "/assets/%2e%2e/img/a.png",
                HOST + "/assets/resources/native/modified_list.txt", HOST + "/assets/attack.json",
                HOST + "/rest/user.png", HOST + "/assets/a.html", ASSET + "?token=123",
                ASSET + "?v=1&uid=123", ORIGIN + "/assets/img/a.png", ORIGIN + "/rest/raid",
                "https://gbf.game.mbga.jp/assets/a.js", "https://gbf-cache.local/clear?confirm=1"))
            check(request(url) == null, url);
        for (String name : Arrays.asList("Range","Cookie","AUTHORIZATION","if-range","If-None-Match",
                "Origin", "Referer", "Cache-Control", "Pragma"))
            check(AssetPolicy.candidate(ASSET, "GET", false, Collections.singletonMap(name, "x"))
                    == null, name);
        check(AssetPolicy.candidate(ASSET, "POST", false, WEB) == null, "post");
        check(AssetPolicy.candidate(ASSET, "GET", true, WEB) == null, "main frame");
        Map<String,String> h = new HashMap<>(WEB);
        h.put("X-User-Token", "secret");
        h.put("Referer", ORIGIN + "/login?token=secret");
        Request r = AssetPolicy.candidate(ASSET, "GET", false, h);
        check(r.header("X-User-Token") == null && (ORIGIN + "/").equals(r.header("Referer")), "privacy");
    }

    private static String read(AssetCache cache, Request request) throws Exception {
        try (Response r = cache.open(request)) {
            if (r == null) return null;
            check(ORIGIN.equals(r.header("Access-Control-Allow-Origin")), "CORS");
            byte[] bytes = r.body().bytes();
            check(Arrays.equals(bytes, PNG), "whole image");
            return Base64.getEncoder().encodeToString(bytes);
        }
    }

    private static void local(File dir) throws Exception {
        AtomicInteger requests = new AtomicInteger();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/", e -> {
            requests.incrementAndGet();
            String path = e.getRequestURI().getPath();
            if (path.contains("parallel")) {
                try { Thread.sleep(250); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
            e.getResponseHeaders().set("Cache-Control", path.contains("stale") ? "max-age=0"
                    : path.contains("private") ? "private, max-age=3600"
                    : path.contains("deny") ? "no-store" : "public, max-age=3600");
            e.getResponseHeaders().set("Content-Type", path.contains("error") ? "text/html" : "image/png");
            e.getResponseHeaders().set("ETag", "\"test\"");
            // The CDN often sends validators but no explicit lifetime, and can answer
            // If-None-Match with another 200 carrying the same validator.
            if (path.contains("cdn")) {
                e.getResponseHeaders().remove("Cache-Control");
                e.getResponseHeaders().set("Last-Modified", "Thu, 01 Jan 2015 00:00:00 GMT");
                if (path.contains("expired"))
                    e.getResponseHeaders().set("Expires", "Thu, 01 Jan 2015 00:00:00 GMT");
                if (path.contains("pragma")) e.getResponseHeaders().set("Pragma", "no-cache");
                if (path.contains("aged")) e.getResponseHeaders().set("Age", "3601");
                if (path.contains("no-validator")) {
                    e.getResponseHeaders().remove("Last-Modified");
                    e.getResponseHeaders().remove("ETag");
                }
                if (path.contains("short")) e.getResponseHeaders().set("Cache-Control", "max-age=60");
                if (path.contains("no-cache")) e.getResponseHeaders().set("Cache-Control", "no-cache");
                if (path.contains("script")) e.getResponseHeaders().set("Content-Type", "application/javascript");
            }
            e.getResponseHeaders().set("Access-Control-Allow-Origin",
                    path.contains("cors") ? "https://example.org" : ORIGIN);
            if (path.contains("cookie")) e.getResponseHeaders().set("Set-Cookie", "sid=test");
            if (path.contains("redirect")) e.getResponseHeaders().set("Location", "/assets/a.png");
            byte[] data = path.contains("broken") ? Arrays.copyOf(PNG, PNG.length-4)
                    : path.contains("html") ? "<html>try later</html>".getBytes("UTF-8")
                    : path.contains("big") ? new byte[4*1024*1024+1] : PNG;
            if (!path.contains("cdn") && "\"test\"".equals(e.getRequestHeaders().getFirst("If-None-Match")))
                e.sendResponseHeaders(304,-1);
            else {
                e.sendResponseHeaders(path.contains("redirect") ? 302 : 200,
                        path.contains("chunked") ? 0 : data.length);
                try { e.getResponseBody().write(data); } catch (IOException clientClosed) {}
            }
            e.close();
        });
        server.start();
        AssetCache cache = new AssetCache(dir);
        try {
            String root = "http://127.0.0.1:" + server.getAddress().getPort();
            // Inject loopback only after the production policy has built a request.
            Request first = request(ASSET + "?v=1").newBuilder().url(root + "/assets/a.png?v=1").build();
            String body = read(cache, first);
            check(body != null && requests.get() == 1, "single cold download");
            check(body.equals(read(cache, first)) && requests.get() == 1 && cache.images.hits.get() == 1,
                    "warm read needs no network");
            check(cache.disk.maxSize() == 256L * 1024 * 1024, "default capacity");
            check(AssetCache.Capacity.fromMiB(-1) == AssetCache.Capacity.SMALL, "invalid preference");
            check(AssetCache.Capacity.XXL.bytes() == 4294967296L, "4 GiB has no integer overflow");
            long before = cache.disk.size();
            Cache journal = cache.disk;
            try (Response inFlight = cache.open(first)) {
                for (AssetCache.Capacity c : AssetCache.Capacity.values()) {
                    cache.resize(c);
                    check(cache.disk == journal && cache.disk.maxSize() == c.bytes()
                            && cache.capacity() == c, "live size " + c.label());
                }
                check(inFlight != null && Arrays.equals(inFlight.body().bytes(), PNG),
                        "resize preserves in-flight readers");
            }
            cache.resize(AssetCache.Capacity.LARGE);
            check(cache.disk.size() == before && requests.get() == 1, "no allocation or redownload");
            cache.disk.close();
            cache = new AssetCache(dir, AssetCache.Capacity.fromMiB(1024));
            check(cache.disk.maxSize() == 1073741824L, "restored limit at startup");
            check(body.equals(read(cache, first)) && requests.get() == 1, "restart");
            Request second = first.newBuilder().url(root + "/assets/a.png?v=2").build();
            check(read(cache, second) != null && requests.get() == 2, "version reload");
            cache.clear();
            check(cache.disk.size() == 0, "clear");
            check(body.equals(read(cache, first)) && requests.get() == 3, "fetch after clear");
            Request stale = first.newBuilder().url(root + "/assets/stale.png").build();
            check(read(cache, stale).equals(read(cache, stale)) && cache.revalidated.get() == 1, "304");
            for (String kind : Arrays.asList("deny","private","cookie","error","redirect",
                    "cors","broken","html","broken-chunked","big")) {
                Request rejected = first.newBuilder().url(root + "/assets/" + kind + ".png").build();
                int n = requests.get();
                check(read(cache, rejected) == null && read(cache, rejected) == null
                        && requests.get() == n + 2, "do not cache or follow " + kind);
            }
            check(cache.invalid.get() == 6 && cache.bypass.get() == 2, "image rejection categories");
            Request chunked = first.newBuilder().url(root + "/assets/chunked.png").build();
            check(body.equals(read(cache, chunked)), "unknown length EOF");
            int n = requests.get();
            check(body.equals(read(cache, first.newBuilder().header("Cache-Control", "no-cache").build()))
                    && requests.get() == n + 1, "refresh reaches network");
            cache.disk.close();
            // Reproduce a damaged old body without changing its length or the cache metadata.
            File target = new File(dir, Cache.key(first.url()) + ".1");
            check(target.isFile(), "old body available");
            byte[] damaged = PNG.clone();
            damaged[damaged.length-1] = 0;
            Files.write(target.toPath(), damaged);
            cache = new AssetCache(dir);
            n = requests.get();
            check(body.equals(read(cache, first)) && cache.invalid.get() == 1
                    && requests.get() == n+1, "repair damaged disk entry");
            check(body.equals(read(cache, first)) && body.equals(read(cache, chunked))
                    && requests.get() == n+1, "repair persisted with adjacent file untouched");
            try (Response r = cache.open(second)) {
                check(r != null && cache.disk.writeSuccessCount() == 2, "committed before delivery");
            }
            Request cdn = first.newBuilder().url(root + "/assets_en/cdn.png?v=1").build();
            n = requests.get();
            check(body.equals(read(cache, cdn)) && cache.defaultLifetime.get() == 1,
                    "CDN response without explicit lifetime");
            cache.disk.close();
            cache = new AssetCache(dir);
            check(body.equals(read(cache, cdn)) && requests.get() == n+1 && cache.local.get() == 1,
                    "reuse image with query and no expiry after process restart");
            Request empty = cdn.newBuilder().url(root + "/assets_en/cdn.png?").build();
            check(body.equals(read(cache, empty)) && body.equals(read(cache, empty))
                    && requests.get() == n+2, "empty query is independently reusable");
            check(body.equals(read(cache, cdn.newBuilder().url(root + "/assets_en/cdn.png?v=2").build()))
                    && requests.get() == n+3, "a new version still downloads");
            check(body.equals(read(cache, cdn.newBuilder().header("Cache-Control", "max-age=0").build()))
                    && cache.conditional.get() == 1 && cache.sameTag.get() == 1
                    && cache.queryDownloads.get() == 3 && requests.get() == n+4,
                    "explicit recheck can return same-tag 200");
            check(body.equals(read(cache, cdn.newBuilder().header("Cache-Control", "no-cache").build()))
                    && requests.get() == n+5, "hard reload still downloads");
            for (String kind : Arrays.asList("cdn-expired","cdn-pragma","cdn-aged","cdn-no-validator",
                    "cdn-no-cache","stale")) {
                Request verify = cdn.newBuilder().url(root + "/assets_en/" + kind + ".png?v=1").build();
                n = requests.get();
                check(body.equals(read(cache, verify)) && body.equals(read(cache, verify))
                        && requests.get() == n+2, "respect validator and freshness rules: " + kind);
            }
            Request script = cdn.newBuilder().url(root + "/assets_en/cdn-script.js?v=1").build();
            n = requests.get();
            check(body.equals(read(cache, script)) && body.equals(read(cache, script))
                    && requests.get() == n+2, "do not extend freshness of scripts");
            Request shortLife = cdn.newBuilder().url(root + "/assets_en/cdn-short.png?v=1").build();
            try (Response cached = cache.open(cdn); Response shortResponse = cache.open(shortLife)) {
                check(cached != null && cached.cacheControl().maxAgeSeconds() == 3600,
                        "bounded one-hour fallback");
                check(shortResponse != null && shortResponse.cacheControl().maxAgeSeconds() == 60,
                        "do not extend server max-age");
            }
            cache.clear();
            final AssetCache active = cache;
            Request parallel = first.newBuilder().url(root + "/assets/parallel.png").build();
            n = requests.get();
            java.util.concurrent.ExecutorService workers = java.util.concurrent.Executors.newFixedThreadPool(8);
            try {
                java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(8);
                java.util.List<java.util.concurrent.Future<String>> reads = new java.util.ArrayList<>();
                for (int i=0; i<8; i++) reads.add(workers.submit(() -> {
                    start.await(5, java.util.concurrent.TimeUnit.SECONDS);
                    return read(active,parallel);
                }));
                for (java.util.concurrent.Future<String> f : reads)
                    check(body.equals(f.get(5,java.util.concurrent.TimeUnit.SECONDS)), "independent reader");
                check(requests.get()==n+1 && cache.images.joined.get()>0,"one download across readers");
            } finally { workers.shutdownNow(); }
            check(body.equals(read(cache,parallel)), "promote hot image");
            cache.images.reset(true,false);
            check(cache.images.bytes()==0,"background releases RAM");
            cache.images.resume(cache).run();
            int hits = cache.images.hits.get();
            check(cache.images.warmed.get()==1 && body.equals(read(cache,parallel))
                    && cache.images.hits.get()==hits+1 && requests.get()==n+1,"disk-only warmup");
            cache.images.reset(true,false);
            cache.disk.evictAll();
            cache.images.resume(cache).run();
            check(cache.images.bytes()==0 && requests.get()==n+1,"warm miss never downloads");
            System.out.println("Loopback: cold 1, warm +0, restart +0, version +1, clear +1, 304 OK");
        } finally {
            server.stop(0);
            cache.disk.delete();
        }
    }

    private static void live(File dir, String url) throws Exception {
        AssetCache cache = new AssetCache(dir);
        Request r = Objects.requireNonNull(request(url));
        try {
            byte[] data = null;
            for (int i=0; i<2; i++) {
                try (Response response = cache.open(r)) {
                    check(response != null, "CDN declined");
                    byte[] bytes = response.body().bytes();
                    check(bytes.length > 0 && (i == 0 || Arrays.equals(data, bytes)), "bytes");
                    data = bytes;
                    String query = r.url().encodedQuery();
                    System.out.printf("CDN %s query=%s %s %d bytes, network=%d disk=%d revalidated=%d%n",
                            r.url().encodedPath(), query == null ? "none" : query.isEmpty() ? "empty" : "version",
                            response.body().contentType(), data.length,
                            cache.network.get(), cache.local.get(), cache.revalidated.get());
                }
            }
        } finally { cache.disk.delete(); }
    }

    public static void main(String[] args) throws Exception {
        policy();
        File dir = Files.createTempDirectory("gbf-cache-test").toFile();
        try {
            local(dir);
            for (String arg : args) live(dir, arg);
            System.out.println("Passed " + checks + " checks.");
        } finally { Files.deleteIfExists(dir.toPath()); }
    }
}
