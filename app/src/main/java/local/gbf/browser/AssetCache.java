package local.gbf.browser;

import java.io.File;
import java.io.IOException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import java.util.concurrent.atomic.AtomicLong;

import okhttp3.Cache;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.ForwardingSource;
import okio.Okio;

/** One client and one disk journal for the process. No cookies or redirects. */
final class AssetCache {
    static final long MIB = 1024L * 1024;
    enum Capacity {
        SMALL(256), MEDIUM(512), LARGE(1024), XL(2048), XXL(4096);
        final int mib;
        Capacity(int mib) { this.mib = mib; }
        long bytes() { return mib * MIB; }
        String label() { return mib >= 1024 ? (mib / 1024) + " GiB" : mib + " MiB"; }
        static Capacity fromMiB(int value) {
            for (Capacity item : values()) if (item.mib == value) return item;
            return SMALL;
        }
    }
    final Cache disk;
    final ImagePool images = new ImagePool();
    private final OkHttpClient client;
    final AtomicInteger local = new AtomicInteger();
    final AtomicInteger revalidated = new AtomicInteger();
    final AtomicInteger network = new AtomicInteger();
    final AtomicInteger fallback = new AtomicInteger();
    final AtomicInteger subresources = new AtomicInteger(), assets = new AtomicInteger();
    final AtomicInteger english = new AtomicInteger(), japanese = new AtomicInteger();
    final AtomicInteger otherCdn = new AtomicInteger();
    final AtomicInteger webError = new AtomicInteger(), webHttp = new AtomicInteger();
    final AtomicInteger invalid = new AtomicInteger(), io = new AtomicInteger();
    final AtomicInteger rejected = new AtomicInteger(), bypass = new AtomicInteger();
    final AtomicInteger refresh = new AtomicInteger();
    final AtomicInteger conditional = new AtomicInteger(), sameTag = new AtomicInteger();
    final AtomicInteger queryDownloads = new AtomicInteger(), defaultLifetime = new AtomicInteger();
    final AtomicLong localNs = new AtomicLong(), remoteNs = new AtomicLong();
    private final AtomicIntegerArray skipped = new AtomicIntegerArray(AssetPolicy.Skip.values().length);
    private static final int LIMIT = 4 * 1024 * 1024;
    private final Semaphore available = new Semaphore(4 * LIMIT);

    void skip(AssetPolicy.Skip reason) { skipped.incrementAndGet(reason.ordinal()); }
    int count(AssetPolicy.Skip reason) { return skipped.get(reason.ordinal()); }

    Capacity capacity() {
        return Capacity.fromMiB((int) (disk.maxSize() / MIB));
    }

    void resize(Capacity size) {
        // OkHttp 4.12 exposes resizing only on the underlying synchronized DiskLruCache.
        // Keep the journal and all in-flight readers open. Recheck this adapter on upgrade.
        disk.getCache$okhttp().setMaxSize(size.bytes());
    }

    AssetCache(File directory) { this(directory, Capacity.SMALL); }

    AssetCache(File directory, Capacity capacity) {
        disk = new Cache(directory, capacity.bytes());
        client = new OkHttpClient.Builder()
                .cache(disk)
                .connectTimeout(5, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .callTimeout(25, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .addNetworkInterceptor(chain -> {
                    Response response = chain.proceed(chain.request());
                    // Reject before OkHttp can commit an error document or a private response.
                    if (response.code() != 304 && !AssetPolicy.usable(response))
                        return response.newBuilder().header("Cache-Control", "no-store").build();
                    // Inspect new images before OkHttp can commit a truncated file to disk.
                    if (response.code() == 200 && isImage(response)) {
                        if (response.header("Content-Encoding") != null || !reserve(response)) {
                            response.close();
                            throw new Bypass();
                        }
                        try {
                            validate(response.body());
                        } catch (IOException | RuntimeException e) {
                            response.close();
                            throw e;
                        } finally { available.release(cost(response)); }
                        if (AssetPolicy.needsImageLifetime(response)) {
                            response = response.newBuilder()
                                    .header("Cache-Control", AssetPolicy.IMAGE_TTL.toString()).build();
                            defaultLifetime.incrementAndGet();
                        }
                    }
                    // Some CDN responses reflect the origin without specifying Vary.
                    return response.newBuilder().addHeader("Vary", "Origin").build();
                }).build();
    }

    private static final class BadImage extends IOException {}
    private static final class Bypass extends IOException {}

    private static boolean isImage(Response response) {
        return "image".equals(response.body().contentType().type());
    }

    private static int cost(Response r) {
        long length = r.body().contentLength();
        return length < 0 ? LIMIT : (int) Math.min(LIMIT, Math.max(8192L, length));
    }

    private boolean reserve(Response r) {
        return r.body().contentLength() <= LIMIT && available.tryAcquire(cost(r));
    }

    private static boolean matches(Buffer b, long offset, int... bytes) {
        if (offset < 0 || offset + bytes.length > b.size()) return false;
        for (int i = 0; i < bytes.length; i++)
            if ((b.getByte(offset + i) & 255) != bytes[i]) return false;
        return true;
    }

    // Do not decode bitmaps on the WebView I/O thread. Check framing and actual EOF.
    private static void validate(ResponseBody body) throws IOException {
        BufferedSource src = body.source();
        long length = body.contentLength();
        if (src.request((length < 0 ? LIMIT : length) + 1)) {
            if (length < 0) throw new Bypass();
            throw new BadImage();
        }
        Buffer b = src.getBuffer();
        long n = b.size();
        if (n < 12 || (length >= 0 && length != n)) throw new BadImage();
        boolean valid;
        switch (body.contentType().subtype()) {
            case "png":
                valid = n >= 45 && matches(b, 0, 137,80,78,71,13,10,26,10)
                        && matches(b, 12, 73,72,68,82)
                        && matches(b, n-12, 0,0,0,0,73,69,78,68,174,66,96,130);
                break;
            case "jpeg": case "jpg":
                valid = matches(b, 0, 255,216,255) && matches(b, n-2, 255,217);
                break;
            case "gif":
                valid = matches(b, 0, 71,73,70,56) && matches(b, n-1, 59);
                break;
            case "webp":
                valid = matches(b, 0, 82,73,70,70) && matches(b, 8, 87,69,66,80)
                        && matches(b, 4, (int)(n-8)&255, (int)(n-8)>>8&255, (int)(n-8)>>16&255, 0);
                break;
            case "avif": valid = matches(b, 4, 102,116,121,112); break;
            default: throw new Bypass();
        }
        if (!valid) throw new BadImage();
    }

    // Keep the budget until Chromium closes the stream, including on cancelled navigations.
    private Response completeImage(Response r) throws IOException {
        if (!reserve(r)) throw new Bypass();
        int bytes = cost(r);
        try {
            ResponseBody body = r.body();
            // The network interceptor already validated a 200 before disk admission.
            // Still drain through OkHttp to commit the cache write before delivery.
            if (r.networkResponse() == null || r.networkResponse().code() != 200) validate(body);
            ForwardingSource held = new ForwardingSource(body.source()) {
                private boolean closed;
                @Override public synchronized void close() throws IOException {
                    if (closed) return;
                    closed = true;
                    try { super.close(); } finally { available.release(bytes); }
                }
            };
            BufferedSource ready = Okio.buffer(held);
            if (ready.request(LIMIT + 1L)) throw new Bypass();
            return r.newBuilder().body(ResponseBody.create(ready, body.contentType(),
                    body.contentLength())).build();
        } catch (IOException | RuntimeException e) {
            available.release(bytes);
            throw e;
        }
    }

    // On success the caller owns the stream. A bad old entry gets one fresh request.
    Response open(Request request) {
        if (request.cacheControl().noCache() || request.cacheControl().maxAgeSeconds() == 0)
        {
            refresh.incrementAndGet();
            images.invalidate(request);
            try { return open(request,true); }
            finally { images.invalidate(request); }
        }
        if (request.url().encodedPath().matches(".*[.](png|jpe?g|webp|gif|avif)"))
            return images.load(request, () -> open(request,true));
        return open(request, true);
    }

    Response diskOnly(Request q) {
        String policy = q.header("Cache-Control");
        Request probe = q.newBuilder().header("Cache-Control",
                policy == null ? "only-if-cached" : policy+", only-if-cached").build();
        Response r = null;
        try {
            r = client.newCall(probe).execute();
            if (AssetPolicy.usable(r) && isImage(r) && r.header("Content-Encoding")==null)
                return completeImage(r);
        } catch (IOException | RuntimeException ignored) {
            // A foreground read can repair a damaged entry.
        }
        if (r != null) r.close();
        return null;
    }

    void clear() throws IOException {
        images.clear();
        try { disk.evictAll(); } finally { images.clear(); }
    }

    // Count successful opens, never record URLs, validator values or request headers.
    // Timings stop at stream hand-off. Only images have been fully buffered at this point.
    private void record(Response response, long elapsedNs) {
        Response net = response.networkResponse();
        if (net == null) {
            local.incrementAndGet();
            localNs.addAndGet(elapsedNs);
            return;
        }
        remoteNs.addAndGet(elapsedNs);
        if (net.code() == 304) {
            revalidated.incrementAndGet();
            return;
        }
        network.incrementAndGet();
        String tag = net.request().header("If-None-Match");
        if (tag != null || net.request().header("If-Modified-Since") != null)
            conditional.incrementAndGet();
        if (tag != null && tag.equals(net.header("ETag"))) sameTag.incrementAndGet();
        if (net.request().url().encodedQuery() != null) queryDownloads.incrementAndGet();
    }

    private Response open(Request request, boolean repair) {
        long started = System.nanoTime();
        Response response = null;
        try {
            response = client.newCall(request).execute();
            if (AssetPolicy.usable(response) && response.header("Content-Encoding") == null) {
                if (isImage(response)) response = completeImage(response);
                record(response, System.nanoTime() - started);
                return response;
            }
            rejected.incrementAndGet();
        } catch (Bypass limit) {
            bypass.incrementAndGet();
        } catch (IOException e) {
            if (e instanceof BadImage) invalid.incrementAndGet();
            else io.incrementAndGet();
            if (repair && response != null && response.cacheResponse() != null) {
                response.close();
                return open(request.newBuilder().header("Cache-Control", "no-cache").build(), false);
            }
        } catch (RuntimeException ignored) {
            io.incrementAndGet();
        }
        if (response != null) response.close();
        fallback.incrementAndGet();
        return null;
    }
}
