package com.omestrem.livetv.providers;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Optional Romanian IPTV-org streams, merged into—not replacing—the TV guide. */
public final class IptvOrgCatalog {
    private static final String PLAYLIST = "https://iptv-org.github.io/iptv/countries/ro.m3u";
    private static final String PREFS = "ome_stream_iptv_org";
    private static final long MAX_AGE = 6 * 60 * 60 * 1000L;
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final Pattern ATTR = Pattern.compile("([a-z-]+)=\"([^\"]*)\"");
    private static volatile JSONArray snapshot = new JSONArray();
    private static volatile long loadedAt;
    private static boolean refreshing;

    private IptvOrgCatalog() {}

    /**
     * Canalele aduse din lista iptv-org, asa cum sunt in memorie.
     *
     * Lista se aduce in fundal si se tine in preferinte, deci la prima pornire
     * poate fi goala. [Catalog] o cere la fiecare incarcare si se reincarca
     * singur cand sosesc date noi (vezi [#laIncarcare]).
     */
    public static JSONArray canale() { return snapshot; }

    /** Chemat o data, dupa fiecare aducere reusita a listei. */
    public static void laIncarcare(Runnable actiune) { dupaIncarcare = actiune; }

    private static volatile Runnable dupaIncarcare;

    public static void initialize(Context context) {
        Context app = context.getApplicationContext();
        SharedPreferences prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (snapshot.length() == 0) try {
            snapshot = new JSONArray(prefs.getString("channels", "[]"));
            loadedAt = prefs.getLong("loadedAt", 0);
        } catch (Exception ignored) {}
        refresh(app);
    }

    static void channels(Context context, String category, String query,
                         Callback callback) {
        WORK.execute(() -> {
            AntenaLiveCatalog.ensure(context);
            if (snapshot.length() == 0) fetch(context.getApplicationContext());
            MAIN.post(() -> deliver(category, query, callback));
        });
    }

    static JSONArray channelOrder(String category, String query) {
        return filter(AntenaLiveCatalog.merge(
                merge(RdsLiveCatalog.channels("", ""), snapshot), true), category, query);
    }

    static JSONArray withSources(JSONArray existing) {
        return AntenaLiveCatalog.merge(merge(existing, snapshot), false);
    }

    static JSONObject playable(String id) {
        JSONArray list = snapshot;
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null || !id.equals(item.optString("id"))) continue;
            return playable(item.optJSONArray("iptvOrgStreams"), 0);
        }
        return null;
    }

    static JSONObject playable(JSONArray streams, int index) {
        JSONObject source = streams == null ? null : streams.optJSONObject(index);
        if (source == null || !validStream(source.optString("url"))) return null;
        try {
            return new JSONObject().put("url", source.optString("url"))
                    .put("provider", "IPTV-org")
                    .put("headers", source.optJSONObject("headers") == null
                            ? new JSONObject() : source.optJSONObject("headers"));
        } catch (Exception ignored) { return null; }
    }

    static JSONArray merge(JSONArray original, JSONArray iptv) {
        JSONArray merged = new JSONArray();
        Map<String, Integer> positions = new HashMap<>();
        for (int i = 0; i < original.length(); i++) {
            JSONObject channel = original.optJSONObject(i);
            if (channel == null) continue;
            try {
                JSONObject copy = new JSONObject(channel.toString());
                positions.putIfAbsent(key(copy.optString("name")), merged.length());
                merged.put(copy);
            } catch (Exception ignored) {}
        }
        for (int i = 0; i < iptv.length(); i++) {
            JSONObject channel = iptv.optJSONObject(i);
            if (channel == null) continue;
            String key = key(channel.optString("name"));
            try {
                Integer match = positions.get(key);
                if (match != null) {
                    JSONObject existing = merged.getJSONObject(match);
                    JSONArray result = existing.optJSONArray("iptvOrgStreams");
                    if (result == null) result = new JSONArray();
                    JSONArray incoming = channel.optJSONArray("iptvOrgStreams");
                    Set<String> seen = new HashSet<>();
                    for (int j = 0; j < result.length(); j++)
                        seen.add(result.optJSONObject(j).optString("url"));
                    if (incoming != null) for (int j = 0; j < incoming.length(); j++) {
                        JSONObject stream = incoming.optJSONObject(j);
                        if (stream != null && seen.add(stream.optString("url"))) result.put(stream);
                    }
                    existing.put("iptvOrgStreams", result);
                    if (existing.optString("epgId").isEmpty()
                            && !channel.optString("epgId").isEmpty())
                        existing.put("epgId", channel.optString("epgId"));
                    if (existing.optString("logo").isEmpty()
                            && !channel.optString("logo").isEmpty())
                        existing.put("logo", channel.optString("logo"));
                } else if ("voyosport1".equals(key)
                        && "sport".equals(channel.optString("category"))) {
                    // This Romanian channel is absent from the bundled guide.
                    merged.put(new JSONObject(channel.toString()));
                }
            } catch (Exception ignored) {}
        }
        return merged;
    }

    static JSONArray parse(String playlist) {
        JSONArray channels = new JSONArray();
        Map<String, JSONObject> byName = new HashMap<>();
        String name = "", category = "diverse", logo = "", quality = "", epgId = "";
        JSONObject headers = new JSONObject();
        for (String raw : playlist.split("\\r?\\n")) {
            String line = raw.trim();
            if (line.startsWith("#EXTINF:")) {
                int comma = line.lastIndexOf(',');
                name = comma < 0 ? "" : cleanName(line.substring(comma + 1));
                category = genre(attr(line, "group-title"));
                logo = attr(line, "tvg-logo");
                epgId = attr(line, "tvg-id");
                if (!logo.startsWith("https://")) logo = "";
                Matcher q = Pattern.compile("\\((\\d{3,4}[pi])\\)").matcher(line);
                quality = q.find() ? q.group(1) : "";
                headers = new JSONObject();
                String referrer = attr(line, "http-referrer");
                String agent = attr(line, "http-user-agent");
                try {
                    if (referrer.startsWith("https://")) headers.put("Referer", referrer);
                    if (!agent.isEmpty()) headers.put("User-Agent", agent);
                } catch (Exception ignored) {}
            } else if (line.startsWith("#EXTVLCOPT:http-referrer=")) {
                String value = line.substring("#EXTVLCOPT:http-referrer=".length());
                if (value.startsWith("https://")) try { headers.put("Referer", value); }
                catch (Exception ignored) {}
            } else if (line.startsWith("#EXTVLCOPT:http-user-agent=")) {
                String value = line.substring("#EXTVLCOPT:http-user-agent=".length());
                if (!value.isEmpty()) try { headers.put("User-Agent", value); }
                catch (Exception ignored) {}
            } else if (validStream(line) && !name.isEmpty()) {
                String key = key(name);
                if (key.isEmpty()) continue;
                try {
                    JSONObject channel = byName.get(key);
                    if (channel == null) {
                        channel = new JSONObject().put("id", "iptvorg:" + key)
                                .put("name", name).put("category", category)
                                .put("epgId", epgId)
                                .put("logo", logo).put("provider", "IPTV-org")
                                .put("iptvOrgStreams", new JSONArray());
                        byName.put(key, channel);
                        channels.put(channel);
                    }
                    JSONArray streams = channel.getJSONArray("iptvOrgStreams");
                    boolean duplicate = false;
                    for (int i = 0; i < streams.length(); i++)
                        if (line.equals(streams.getJSONObject(i).optString("url"))) duplicate = true;
                    if (!duplicate) streams.put(new JSONObject().put("url", line)
                            .put("quality", quality).put("headers", headers));
                } catch (Exception ignored) {}
            }
        }
        return channels;
    }

    private static void deliver(String category, String query, Callback callback) {
        try {
            JSONArray items = channelOrder(category, query);
            callback.done(new JSONObject().put("items", items), null);
        } catch (Exception error) { callback.done(null, error); }
    }

    private static JSONArray filter(JSONArray list, String category, String query) {
        JSONArray result = new JSONArray();
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < list.length(); i++) {
            JSONObject item = list.optJSONObject(i);
            if (item == null) continue;
            if (category != null && !category.isEmpty()
                    && !RdsLiveCatalog.CATEGORY.equals(category)
                    && !category.equals(item.optString("category"))) continue;
            if (!item.optString("name").toLowerCase(Locale.ROOT).contains(needle)) continue;
            result.put(item);
        }
        return result;
    }

    private static synchronized void refresh(Context context) {
        if (refreshing || snapshot.length() > 0
                && System.currentTimeMillis() - loadedAt < MAX_AGE) return;
        refreshing = true;
        WORK.execute(() -> {
            fetch(context);
            synchronized (IptvOrgCatalog.class) { refreshing = false; }
        });
    }

    /** Aduce catalogul si intoarce cate canale au iesit (folosit de ecranul de proba). */
    public static int fetchSincron(Context context) {
        fetch(context.getApplicationContext());
        return snapshot.length();
    }

    private static void fetch(Context context) {
        HttpURLConnection connection = null;
        try {
            connection = (HttpURLConnection) new URL(PLAYLIST).openConnection();
            connection.setConnectTimeout(8_000);
            connection.setReadTimeout(12_000);
            connection.setRequestProperty("User-Agent", "OME Stream IPTV Catalog/1");
            if (connection.getResponseCode() != 200) return;
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    output.write(buffer, 0, count);
                    if (output.size() > 1024 * 1024) return;
                }
            }
            JSONArray parsed = parse(output.toString(StandardCharsets.UTF_8.name()));
            if (parsed.length() == 0) return;
            snapshot = parsed;
            loadedAt = System.currentTimeMillis();
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString("channels", parsed.toString()).putLong("loadedAt", loadedAt).apply();
            Runnable actiune = dupaIncarcare;
            if (actiune != null) actiune.run();
        } catch (Exception ignored) {
            // Keep the last successful catalog; existing TV Live sources remain intact.
        } finally {
            if (connection != null) connection.disconnect();
        }
    }

    private static String attr(String line, String key) {
        Matcher m = ATTR.matcher(line);
        while (m.find()) if (key.equals(m.group(1))) return m.group(2);
        return "";
    }

    private static String cleanName(String value) {
        return value.replaceAll("\\s*\\[[^]]*]", "")
                .replaceAll("(?i)\\s*\\((?:\\d{3,4}[pi]|Romania|România|United States|Bulgaria|Hungary)\\)", "")
                .replaceAll("(?i)\\s+(?:Romania|România|HD|FHD|SD)$", "").trim();
    }

    public static String key(String value) {
        String text = Normalizer.normalize(cleanName(value), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT)
                .replaceAll("(?i)\\b(?:fhd|uhd|hd|sd|romania|ro)\\b", "")
                .replaceAll("[^a-z0-9]", "");
        if (text.endsWith("tv") && text.length() > 5) text = text.substring(0, text.length() - 2);
        return text;
    }

    private static String genre(String value) {
        String group = value.toLowerCase(Locale.ROOT);
        if (group.contains("news")) return "stiri";
        if (group.contains("sport")) return "sport";
        if (group.contains("movie") || group.contains("classic")) return "filme";
        if (group.contains("kids")) return "copii";
        if (group.contains("documentary")) return "documentare";
        if (group.contains("music")) return "muzica";
        if (group.contains("religious")) return "religioase";
        if (group.contains("regional") || group.contains("local")) return "regionale";
        if (group.contains("general") || group.contains("entertainment")) return "generaliste";
        return "diverse";
    }

    private static boolean validStream(String address) {
        try {
            URL url = new URL(address);
            String host = url.getHost().toLowerCase(Locale.ROOT);
            return ("https".equals(url.getProtocol()) || "http".equals(url.getProtocol()))
                    && url.getUserInfo() == null && !host.isEmpty()
                    && !host.equals("localhost") && !host.startsWith("127.")
                    && !host.startsWith("10.") && !host.startsWith("192.168.")
                    && !host.startsWith("169.254.");
        } catch (Exception ignored) { return false; }
    }
}
