// SPDX-License-Identifier: Apache-2.0
package kiosk.plugins.gphotos;

import java.io.IOException;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads an Immich shared link from a self-hosted Immich server, through the same API as Immich's own shared album
 * page: the link's details, then the album's timeline one month at a time. That works on Immich 2 and 3, where
 * albums no longer list their photos directly. Photos come from Immich's preview images, 1440 pixels on the long side
 * unless the server is set otherwise. Servers on the home network may use plain http, since many run without
 * certificates.
 */
final class Immich {
    private static final Pattern LINK = Pattern.compile("^/share/([A-Za-z0-9_-]{16,128})/?$");
    private static final int MAX_BUCKETS = 2400;
    private static final int MAX_JSON_BYTES = 32 * 1024 * 1024;
    private static final int MAX_IMAGE_BYTES = 20 * 1024 * 1024;

    private final Http http;

    Immich(Http http) { this.http = http; }

    /** Whether the link looks like http(s)://SERVER/share/KEY. */
    static boolean handles(String link) {
        try {
            URI uri = new URI(link);
            return uri.getRawQuery() == null && uri.getPath() != null && LINK.matcher(uri.getPath()).matches();
        } catch (URISyntaxException bad) {
            return false;
        }
    }

    /** The server address and share key from a link. Plain http is accepted only for a server on the home network. */
    static String[] parts(String link) {
        URI uri;
        try {
            uri = new URI(link);
        } catch (URISyntaxException bad) {
            throw new IllegalArgumentException("Not a link: " + link);
        }
        Matcher matcher = LINK.matcher(uri.getPath() == null ? "" : uri.getPath());
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
        if (uri.getHost() == null || uri.getRawQuery() != null || !matcher.matches()) {
            throw new IllegalArgumentException("For Immich, share the album with a link and paste it, such as https://immich.example/share/KEY");
        }
        if (scheme.equals("http") && !Http.isLocal(uri.getHost())) {
            throw new IllegalArgumentException("Plain http Immich links only work for servers on your home network. Use the server's https address");
        }
        if (!scheme.equals("https") && !scheme.equals("http")) {
            throw new IllegalArgumentException("For Immich, share the album with a link and paste it, such as https://immich.example/share/KEY");
        }
        return new String[] {scheme + "://" + uri.getRawAuthority(), matcher.group(1)};
    }

    /** Every photo in the shared album, or in a link to single photos. Videos, trashed and hidden items are left out. */
    List<Album.Photo> load(String link) throws IOException {
        String[] parts = parts(link);
        String base = parts[0], key = parts[1];
        Map<?, ?> me = OneDrive.map(json(base + "/api/shared-links/me?key=" + encode(key), "shared link"));
        String albumId = OneDrive.string(OneDrive.map(me.get("album")).get("id"));
        List<Album.Photo> photos = new ArrayList<>();
        if (albumId.isEmpty()) {
            // A link to chosen photos rather than an album lists them itself.
            Object assets = me.get("assets");
            if (assets instanceof List) for (Object asset : (List<?>) assets) addAsset(photos, OneDrive.map(asset), base, key);
        } else {
            String album = "albumId=" + encode(albumId) + "&key=" + encode(key);
            // Servers before Immich 1.136 need the bucket size, and later ones refuse it.
            String size = "";
            Http.Response first = http.request(base + "/api/timeline/buckets?" + album, null, null,
                Collections.<String, String>emptyMap(), MAX_JSON_BYTES);
            if (first.status == 400) {
                size = "&size=MONTH";
                first = http.request(base + "/api/timeline/buckets?" + album + size, null, null,
                    Collections.<String, String>emptyMap(), MAX_JSON_BYTES);
            }
            Object buckets = parse(first, "album");
            if (buckets instanceof List) {
                int count = 0;
                for (Object bucket : (List<?>) buckets) {
                    if (Thread.currentThread().isInterrupted()) throw new IOException("Interrupted");
                    if (++count > MAX_BUCKETS) break;
                    String month = OneDrive.string(OneDrive.map(bucket).get("timeBucket"));
                    if (month.isEmpty()) continue;
                    Object assets = json(base + "/api/timeline/bucket?" + album + size + "&timeBucket=" + encode(month), "album");
                    addBucket(photos, OneDrive.map(assets), base, key);
                }
            }
        }
        if (photos.isEmpty()) throw new IOException("No photos found in that Immich shared link");
        return photos;
    }

    /**
     * Photos from one month of the timeline. Immich sends it as columns: one list per field, such as id, isImage
     * and ratio, with one entry per item.
     */
    static void addBucket(List<Album.Photo> photos, Map<?, ?> bucket, String base, String key) {
        List<?> ids = list(bucket.get("id"));
        for (int i = 0; i < ids.size(); i++) {
            String id = OneDrive.string(ids.get(i));
            if (id.isEmpty()) continue;
            if (!Boolean.TRUE.equals(at(bucket, "isImage", i)) || Boolean.TRUE.equals(at(bucket, "isTrashed", i))) continue;
            String visibility = OneDrive.string(at(bucket, "visibility", i));
            if (visibility.equals("hidden") || visibility.equals("locked")) continue;
            // The ratio is width over height as shown, already turned upright, and enough for choosing a fit.
            Object ratio = at(bucket, "ratio", i);
            int width = 0, height = 0;
            if (ratio instanceof Number && ((Number) ratio).doubleValue() > 0) {
                height = 1000;
                width = Math.max(1, (int) Math.round(((Number) ratio).doubleValue() * 1000));
            }
            long taken = localTime(OneDrive.string(at(bucket, "fileCreatedAt", i)), at(bucket, "localOffsetHours", i));
            photos.add(photo(base, key, id, width, height, taken));
        }
    }

    /** A photo from a full asset record, as links to chosen photos list them. */
    static void addAsset(List<Album.Photo> photos, Map<?, ?> asset, String base, String key) {
        String id = OneDrive.string(asset.get("id"));
        if (id.isEmpty() || !"IMAGE".equals(asset.get("type")) || Boolean.TRUE.equals(asset.get("isTrashed"))) return;
        String visibility = OneDrive.string(asset.get("visibility"));
        if (visibility.equals("hidden") || visibility.equals("locked")) return;
        Map<?, ?> exif = OneDrive.map(asset.get("exifInfo"));
        int width = OneDrive.integer(exif.get("exifImageWidth")), height = OneDrive.integer(exif.get("exifImageHeight"));
        // Orientations 5 to 8 turn the photo a quarter. Immich's previews are already upright.
        String orientation = OneDrive.string(exif.get("orientation"));
        if (orientation.matches("[5-8]")) { int swap = width; width = height; height = swap; }
        long taken = Sources.isoTime(OneDrive.string(exif.get("dateTimeOriginal")));
        if (taken == 0) taken = Sources.isoTime(OneDrive.string(asset.get("fileCreatedAt")));
        photos.add(photo(base, key, id, width, height, taken));
    }

    private static Album.Photo photo(String base, String key, String id, int width, int height, long taken) {
        String preview = base + "/api/assets/" + encode(id) + "/thumbnail?size=preview&key=" + encode(key);
        return new Album.Photo(Album.Source.IMMICH, "im:" + base + "/" + id, preview, "", width, height, taken);
    }

    /** Immich's preview image. A removed link or photo reloads the album, which then explains what went wrong. */
    byte[] fetch(Album.Photo photo, int width, int height) throws IOException {
        Http.Response response = http.request(photo.url, null, null, Collections.<String, String>emptyMap(), MAX_IMAGE_BYTES);
        if (response.status == 401 || response.status == 403 || response.status == 404) {
            throw new Sources.Expired("Immich photo download returned HTTP " + response.status);
        }
        if (response.status != 200) throw new IOException("Immich photo download returned HTTP " + response.status);
        return response.body;
    }

    /**
     * Epoch milliseconds from Immich's local time of day, such as 2020-03-03T10:00:00, and its offset from UTC in
     * hours, or 0 when unknown.
     */
    static long localTime(String local, Object offsetHours) {
        long time = Sources.isoTime(local);
        if (time == 0) return 0;
        double offset = offsetHours instanceof Number ? ((Number) offsetHours).doubleValue() : 0;
        return time - Math.round(offset * 3_600_000);
    }

    private Object json(String url, String what) throws IOException {
        return parse(http.request(url, null, null, Collections.<String, String>emptyMap(), MAX_JSON_BYTES), what);
    }

    private static Object parse(Http.Response response, String what) throws IOException {
        if (response.status == 401 || response.status == 403) {
            throw new IOException("Immich refused the " + what + ". The link may be removed, expired or password protected. "
                + "Share the album with a link without a password");
        }
        if (response.status == 404) throw new IOException("No Immich shared link at that address. Check the link and server");
        if (response.status != 200) throw new IOException("Immich returned HTTP " + response.status);
        try {
            return Json.parse(response.text());
        } catch (IllegalArgumentException bad) {
            throw new IOException("Unexpected Immich response. Check that the link points to an Immich server", bad);
        }
    }

    private static List<?> list(Object value) { return value instanceof List ? (List<?>) value : Collections.emptyList(); }

    private static Object at(Map<?, ?> columns, String field, int index) {
        List<?> column = list(columns.get(field));
        return index < column.size() ? column.get(index) : null;
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }
}
