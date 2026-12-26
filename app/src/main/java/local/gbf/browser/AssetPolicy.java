package local.gbf.browser;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import okhttp3.CacheControl;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.Response;

/** Only anonymous, full-file requests for the game's static CDN belong in this cache. */
final class AssetPolicy {
    static final String HOME = "https://game.granbluefantasy.jp/";
    private static final Pattern CDN = Pattern.compile(
            "prd-game-a[1-5]?-(?:granbluefantasy|gbf)\\.akamaized\\.net");
    private static final String ROOT = "/assets(?:_en|_jp)?/";
    private static final Pattern ASSET = Pattern.compile(ROOT
            + "[A-Za-z0-9_/+.@~-]+\\.(?:png|jpe?g|webp|gif|avif|mp3|ogg|wav|m4a|js|css|woff2?)");
    // Bypass unknown parameters, including signed or session-specific URLs.
    private static final Pattern VERSION = Pattern.compile(
            "(?:(?:v|ver|version|t|_)=)?[0-9a-fA-F._-]{1,64}");
    private static final Pattern VERSION_DIR = Pattern.compile(ROOT + "[0-9]{8,}/.+");
    private static final Pattern RESOURCE_ROOT = Pattern.compile(ROOT);
    static final CacheControl IMAGE_TTL =
            new CacheControl.Builder().maxAge(1, TimeUnit.HOURS).build();
    static boolean resourcePath(String path) {
        return path != null && RESOURCE_ROOT.matcher(path).lookingAt();
    }
    enum Skip { PAGE, HOST, PATH, HEADERS, CONDITIONAL, RANGE, SOURCE, CACHE_POLICY }

    static boolean gamePage(String url) {
        if (url == null) return false;
        HttpUrl u = HttpUrl.parse(url);
        return u != null && u.isHttps() && u.port() == 443 && u.username().isEmpty()
                && u.password().isEmpty() && (u.host().equals("game.granbluefantasy.jp")
                || u.host().equals("gbf.game.mbga.jp"));
    }

    static Request candidate(String url, String method, boolean mainFrame, Map<String,String> headers) {
        return candidate(url, method, mainFrame, headers, reason -> {});
    }

    private static Request skip(Consumer<Skip> record, Skip reason) {
        record.accept(reason);
        return null;
    }

    static Request candidate(String url, String method, boolean mainFrame,
                             Map<String,String> headers, Consumer<Skip> record) {
        if (mainFrame || !"GET".equals(method) || !url.startsWith("https://prd-game-a")
                || url.length() > 2048) return skip(record, Skip.HOST);
        if (url.contains("\\") || url.contains("..") || url.contains("%")
                || url.contains("@") && url.indexOf('@') < url.indexOf('/', 8))
            return skip(record, Skip.PATH);
        HttpUrl u = HttpUrl.parse(url);
        if (u == null || !u.isHttps() || u.port() != 443 || !CDN.matcher(u.host()).matches()
                || !u.username().isEmpty() || !u.password().isEmpty()) return skip(record, Skip.HOST);
        if (!ASSET.matcher(u.encodedPath()).matches() || (u.encodedQuery() != null
                && !u.encodedQuery().isEmpty() && !VERSION.matcher(u.encodedQuery()).matches()))
            return skip(record, Skip.PATH);

        Request.Builder b = new Request.Builder().url(u.newBuilder().fragment(null).build());
        boolean refresh = false, recheck = false;
        for (Map.Entry<String,String> entry : headers.entrySet()) {
            String value = entry.getValue();
            switch (entry.getKey().toLowerCase(Locale.ROOT)) {
                case "authorization": case "proxy-authorization": case "cookie":
                    return skip(record, Skip.HEADERS);
                case "range": case "if-range":
                    return skip(record, Skip.RANGE);
                case "if-match": case "if-none-match": case "if-modified-since":
                case "if-unmodified-since":
                    return skip(record, Skip.CONDITIONAL);
                case "cache-control": case "pragma":
                    if ("no-cache".equalsIgnoreCase(value.trim())) refresh = true;
                    else if ("cache-control".equalsIgnoreCase(entry.getKey())
                            && "max-age=0".equalsIgnoreCase(value.trim())) recheck = true;
                    else return skip(record, Skip.CACHE_POLICY);
                    break;
                case "origin":
                    if (!gamePage(value)) return skip(record, Skip.SOURCE);
                    b.header("Origin", value);
                    break;
                case "referer":
                    if (!gamePage(value)) return skip(record, Skip.SOURCE);
                    b.header("Referer", HttpUrl.get(value).resolve("/").toString());
                    break;
                case "accept": case "user-agent": case "accept-language":
                    b.header(entry.getKey(), value);
                    break;
                default: // Never pass through custom headers or credentials.
            }
        }
        // Limit heuristic freshness for images whose URL stays the same across game releases.
        if (refresh) b.cacheControl(new CacheControl.Builder().noCache().build());
        else if (recheck) b.cacheControl(new CacheControl.Builder().maxAge(0, TimeUnit.SECONDS).build());
        else if (!VERSION_DIR.matcher(u.encodedPath()).matches())
            b.cacheControl(IMAGE_TTL);
        return b.build();
    }

    // OkHttp 4.12 skips Last-Modified heuristics on URLs with a query (even "?").
    // A request max-age only caps freshness. Supply a lifetime on the validated 200
    // itself, keeping the exact URL, validators and any server policy intact.
    static boolean needsImageLifetime(Response r) {
        return r.request().url().encodedQuery() != null
                && r.header("Cache-Control") == null && r.header("Pragma") == null
                && r.header("Expires") == null
                && (r.header("ETag") != null || r.header("Last-Modified") != null);
    }

    static boolean usable(Response r) {
        if (r.code() != 200 || r.body() == null || r.body().contentLength() == 0
                || r.header("Set-Cookie") != null || r.header("Content-Range") != null
                || r.header("Content-Disposition") != null || r.cacheControl().isPrivate()
                || r.cacheControl().noStore()) return false;
        MediaType mime = r.body().contentType();
        if (mime == null) return false;
        String origin = r.request().header("Origin");
        String allowed = r.header("Access-Control-Allow-Origin");
        if (origin != null && !"*".equals(allowed) && !origin.equals(allowed)) return false;
        String path = r.request().url().encodedPath();
        switch (path.substring(path.lastIndexOf('.') + 1)) {
            case "js":
                return ("application".equals(mime.type()) || "text".equals(mime.type()))
                        && "javascript".equals(mime.subtype());
            case "css": return "text".equals(mime.type()) && "css".equals(mime.subtype());
            case "mp3": case "m4a": case "ogg": case "wav": return "audio".equals(mime.type());
            case "woff": case "woff2": return "font".equals(mime.type());
            default: return "image".equals(mime.type()) && !"svg+xml".equals(mime.subtype());
        }
    }

    private AssetPolicy() {}
}
